package com.rijiian.daybrief

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat

class MainActivity : AppCompatActivity() {
    private val prefs by lazy { Prefs(this) }
    private var selectedDay: String? = null
    private var currentBody: String = ""
    private val briefAdapter = BriefAdapter()
    private val logAdapter = LogAdapter()
    private val tick = Runnable {
        reload()
        if (!isDestroyed) tickAgain()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        findViewById<RecyclerView>(R.id.brief_list).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = briefAdapter
        }
        findViewById<RecyclerView>(R.id.log_list).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = logAdapter
        }
        briefAdapter.onPick = { row ->
            selectedDay = row.day
            showBody(row.body)
            briefAdapter.selected = row.day
            briefAdapter.notifyDataSetChanged()
        }

        val nav = findViewById<com.google.android.material.bottomnavigation.BottomNavigationView>(R.id.nav)
        nav.setOnItemSelectedListener {
            showPage(it.itemId)
            true
        }

        findViewById<View>(R.id.btn_intro).setOnClickListener {
            prefs.introDone = true
            findViewById<View>(R.id.intro).visibility = View.GONE
            nav.selectedItemId = R.id.nav_set
            askNotif()
        }
        findViewById<View>(R.id.btn_generate).setOnClickListener { generate() }
        findViewById<View>(R.id.btn_share).setOnClickListener { share() }
        findViewById<View>(R.id.btn_toggle).setOnClickListener { toggle() }
        findViewById<View>(R.id.btn_usage).setOnClickListener { open(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
        findViewById<View>(R.id.btn_a11y).setOnClickListener { open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        findViewById<View>(R.id.btn_notif).setOnClickListener { askNotif() }
        findViewById<View>(R.id.btn_bat).setOnClickListener { askBattery() }
        findViewById<View>(R.id.btn_alarm).setOnClickListener { askAlarm() }
        findViewById<View>(R.id.btn_time).setOnClickListener { pickTime() }
        findViewById<View>(R.id.btn_details).setOnClickListener {
            open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
        findViewById<View>(R.id.btn_clear).setOnClickListener { confirmClear() }

        if (!prefs.introDone) findViewById<View>(R.id.intro).visibility = View.VISIBLE
        findViewById<TextView>(R.id.header_date).text = Times.dateLabel(System.currentTimeMillis())
        val ver = try {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0.0"
        } catch (_: Exception) {
            "1.0.0"
        }
        findViewById<TextView>(R.id.version_label).text = "日笺 $ver · 没有网络权限，记录只在这台手机上"
        findViewById<TextView>(R.id.settings_note).text =
            "只开「使用情况访问」也能写出时长简报。再开「无障碍」，简报里才会有页面标题、点击和搜索。\n\n" +
                "如果无障碍里点不开日笺：系统设置 → 应用 → 日笺 → 右上角 ⋮ → 允许受限制的设置，然后再回来打开。\n\n" +
                "华为、小米、OPPO 还会在电池里把后台杀掉。请到应用信息里把日笺设成不限制或允许后台活动，否则过几天就停了。"
        showPage(R.id.nav_today)
    }

    override fun onResume() {
        super.onResume()
        if (prefs.monitoring) {
            MonitorService.start(this)
            Scheduler.schedule(this)
        }
        reload()
        tickAgain()
    }

    override fun onPause() {
        super.onPause()
        window.decorView.removeCallbacks(tick)
    }

    private fun tickAgain() {
        window.decorView.postDelayed(tick, 20_000)
    }

    private fun showPage(id: Int) {
        findViewById<View>(R.id.page_today).visibility = if (id == R.id.nav_today) View.VISIBLE else View.GONE
        findViewById<View>(R.id.page_brief).visibility = if (id == R.id.nav_brief) View.VISIBLE else View.GONE
        findViewById<View>(R.id.page_log).visibility = if (id == R.id.nav_log) View.VISIBLE else View.GONE
        findViewById<View>(R.id.page_settings).visibility = if (id == R.id.nav_set) View.VISIBLE else View.GONE
    }

    private fun reload() {
        Thread {
            val now = System.currentTimeMillis()
            val events = Store.events(Times.startOfDay(now), now + 1)
            val stats = BriefingEngine.stats(events, now)
            val briefs = Store.briefs()
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                bindToday(stats)
                bindBriefs(briefs)
                bindLog(events)
                bindSettings()
            }
        }.start()
    }

    private fun bindToday(stats: Stats) {
        findViewById<TextView>(R.id.today_time).text = Times.durText(stats.screenMin)
        findViewById<TextView>(R.id.today_meta).text = "解锁 ${stats.unlocks} 次 · ${stats.appCount} 个应用"
        findViewById<TextView>(R.id.today_next).text = "每天 ${Times.clock(prefs.hour, prefs.minute)} 自动写一份。不想等就点下面。"
        val empty = findViewById<TextView>(R.id.today_empty)
        val bars = findViewById<LinearLayout>(R.id.today_bars)
        bars.removeAllViews()
        if (stats.top.isEmpty()) {
            empty.visibility = View.VISIBLE
        } else {
            empty.visibility = View.GONE
            val max = stats.top.first().second.coerceAtLeast(1)
            for ((name, min) in stats.top) addBar(bars, name, min, max)
        }
        val status = findViewById<TextView>(R.id.header_status)
        if (prefs.monitoring) {
            status.text = "记录中"
            status.setTextColor(getColor(R.color.cinnabar))
        } else {
            status.text = "未开始"
            status.setTextColor(getColor(R.color.muted))
        }
    }

    private fun addBar(parent: LinearLayout, name: String, min: Int, max: Int) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }
        val label = TextView(this).apply {
            text = name
            setTextColor(getColor(R.color.fg))
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(dp(88), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val pct = (min.toFloat() / max).coerceIn(0.08f, 1f)
        val track = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = 1f
            layoutParams = LinearLayout.LayoutParams(0, dp(8), 1f)
        }
        val fill = View(this).apply {
            setBackgroundColor(getColor(R.color.cinnabar))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, pct)
        }
        val rest = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f - pct)
        }
        track.addView(fill)
        track.addView(rest)
        val time = TextView(this).apply {
            text = Times.durText(min)
            setTextColor(getColor(R.color.muted))
            textSize = 13f
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(dp(72), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        row.addView(label)
        row.addView(track)
        row.addView(time)
        parent.addView(row)
    }

    private fun bindBriefs(rows: List<BriefRow>) {
        val empty = findViewById<TextView>(R.id.brief_empty)
        val body = findViewById<TextView>(R.id.brief_body)
        val share = findViewById<View>(R.id.btn_share)
        val history = findViewById<TextView>(R.id.history_label)
        if (rows.isEmpty()) {
            empty.visibility = View.VISIBLE
            body.text = ""
            currentBody = ""
            share.visibility = View.GONE
            history.visibility = View.GONE
            briefAdapter.items = emptyList()
            briefAdapter.notifyDataSetChanged()
            return
        }
        empty.visibility = View.GONE
        share.visibility = View.VISIBLE
        history.visibility = if (rows.size > 1) View.VISIBLE else View.GONE
        if (selectedDay == null || rows.none { it.day == selectedDay }) selectedDay = rows.first().day
        val shown = rows.first { it.day == selectedDay }
        showBody(shown.body)
        briefAdapter.selected = selectedDay
        briefAdapter.items = rows
        briefAdapter.notifyDataSetChanged()
    }

    private fun showBody(text: String) {
        currentBody = text
        findViewById<TextView>(R.id.brief_body).text = text
    }

    private fun bindLog(events: List<Ev>) {
        val rows = events.asReversed().filter { e ->
            e.kind in setOf("fg", "window", "click", "search", "type", "unlock", "screen_on", "screen_off") &&
                (e.pkg.isBlank() || !Apps.isIgnored(e.pkg) || e.kind == "fg")
        }.take(300).map { e ->
            val title = when (e.kind) {
                "unlock" -> "解锁"
                "screen_on" -> "亮屏"
                "screen_off" -> "灭屏"
                else -> e.label.ifBlank { e.pkg.substringAfterLast('.') }
            }
            val detail = when (e.kind) {
                "fg" -> if (e.title.isNotBlank()) "打开 · ${e.title}" else "打开"
                "window" -> if (e.title.isNotBlank()) "看到「${e.title}」" else "界面有变化"
                "click" -> "点击「${e.detail}」"
                "search" -> "搜索「${e.detail}」"
                "type" -> "输入了文字"
                "unlock" -> "解开了锁屏"
                "screen_on" -> "屏幕亮起"
                "screen_off" -> "屏幕熄灭"
                else -> e.detail
            }
            Triple(Times.hm(e.ts), title, detail)
        }
        findViewById<TextView>(R.id.log_empty).visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        logAdapter.rows = rows
        logAdapter.notifyDataSetChanged()
    }

    private fun bindSettings() {
        val on = prefs.monitoring
        val toggle = findViewById<MaterialButton>(R.id.btn_toggle)
        toggle.text = if (on) "停止记录" else "开始全天记录"
        findViewById<TextView>(R.id.monitor_hint).text = if (on) {
            "正在记。通知栏里能看到日笺，晚上 ${Times.clock(prefs.hour, prefs.minute)} 写简报。"
        } else {
            "还没开始。权限没开齐也能先记一部分，但简报会缺时长或页面。"
        }
        findViewById<TextView>(R.id.perm_usage).text = mark("使用情况访问", Perms.hasUsage(this), "每个应用用了多久")
        findViewById<TextView>(R.id.perm_a11y).text = mark("无障碍", Perms.hasA11y(this), "页面标题、点击、搜索")
        findViewById<TextView>(R.id.perm_notif).text = mark("通知", Perms.hasNotif(this), "显示正在记录，并送来简报")
        findViewById<TextView>(R.id.perm_bat).text = mark("电池不限制", Perms.ignoringBattery(this), "避免记录被中途杀掉")
        val alarmBtn = findViewById<View>(R.id.btn_alarm)
        val alarmLabel = findViewById<TextView>(R.id.perm_alarm)
        if (Build.VERSION.SDK_INT >= 31) {
            val am = getSystemService(AlarmManager::class.java)
            val ok = am?.canScheduleExactAlarms() == true
            alarmLabel.visibility = View.VISIBLE
            alarmBtn.visibility = View.VISIBLE
            alarmLabel.text = mark("准时提醒", ok, "让简报尽量卡在设定的分钟")
        } else {
            alarmLabel.visibility = View.GONE
            alarmBtn.visibility = View.GONE
        }
        findViewById<TextView>(R.id.time_label).text = "当前是每天 ${Times.clock(prefs.hour, prefs.minute)}"
    }

    private fun mark(name: String, ok: Boolean, why: String): String {
        val state = if (ok) "已开启" else "未开启"
        return "$name · $state\n$why"
    }

    private fun toggle() {
        if (prefs.monitoring) {
            prefs.monitoring = false
            Scheduler.cancel(this)
            MonitorService.stop(this)
            toast("已停止")
        } else {
            prefs.monitoring = true
            prefs.introDone = true
            findViewById<View>(R.id.intro).visibility = View.GONE
            MonitorService.start(this)
            Scheduler.schedule(this)
            askNotif()
            toast("开始记录")
        }
        reload()
    }

    private fun generate() {
        toast("正在整理今天")
        Thread {
            val composed = Briefings.generate(this)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                selectedDay = Times.dayKey()
                showBody(composed.body)
                findViewById<com.google.android.material.bottomnavigation.BottomNavigationView>(R.id.nav).selectedItemId = R.id.nav_brief
                reload()
            }
        }.start()
    }

    private fun share() {
        if (currentBody.isBlank()) {
            toast("还没有简报")
            return
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, currentBody)
        }
        startActivity(Intent.createChooser(send, "分享简报"))
    }

    private fun confirmClear() {
        MaterialAlertDialogBuilder(this)
            .setTitle("清空这台手机上的记录？")
            .setMessage("轨迹和已经生成的简报都会删掉，不能恢复。")
            .setNegativeButton("取消", null)
            .setPositiveButton("清空") { _, _ ->
                Store.clearBlocking()
                selectedDay = null
                currentBody = ""
                reload()
            }
            .show()
    }

    private fun pickTime() {
        val picker = MaterialTimePicker.Builder()
            .setTimeFormat(TimeFormat.CLOCK_24H)
            .setHour(prefs.hour)
            .setMinute(prefs.minute)
            .setTitleText("每天生成简报")
            .build()
        picker.addOnPositiveButtonClickListener {
            prefs.hour = picker.hour
            prefs.minute = picker.minute
            if (prefs.monitoring) Scheduler.schedule(this)
            bindSettings()
            findViewById<TextView>(R.id.today_next).text = "每天 ${Times.clock(prefs.hour, prefs.minute)} 自动写一份。不想等就点下面。"
        }
        picker.show(supportFragmentManager, "time")
    }

    private fun askNotif() {
        if (Build.VERSION.SDK_INT >= 33 && !Perms.hasNotif(this)) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 41)
        }
    }

    @SuppressLint("BatteryLife")
    private fun askBattery() {
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
            startActivity(intent)
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (_: Exception) {
                toast("请到系统电池设置里把日笺设为不限制")
            }
        }
    }

    private fun askAlarm() {
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM))
            } catch (_: Exception) {
                toast("请到系统里允许日笺的闹钟和提醒")
            }
        }
    }

    private fun open(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: Exception) {
            toast("这台手机没有打开对应的设置页")
        }
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private class BriefAdapter : RecyclerView.Adapter<BriefAdapter.Holder>() {
        var items: List<BriefRow> = emptyList()
        var selected: String? = null
        var onPick: (BriefRow) -> Unit = {}

        class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val card: View = view.findViewById(R.id.brief_card)
            val day: TextView = view.findViewById(R.id.brief_day)
            val min: TextView = view.findViewById(R.id.brief_min)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_brief, parent, false)
            return Holder(view)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val row = items[position]
            holder.day.text = Times.prettyDay(row.day)
            holder.min.text = "屏幕 ${Times.durText(row.screenMin)}"
            holder.card.setBackgroundResource(if (row.day == selected) R.drawable.bg_card_on else R.drawable.bg_card)
            holder.itemView.setOnClickListener { onPick(row) }
        }
    }

    private class LogAdapter : RecyclerView.Adapter<LogAdapter.Holder>() {
        var rows: List<Triple<String, String, String>> = emptyList()

        class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val time: TextView = view.findViewById(R.id.row_time)
            val title: TextView = view.findViewById(R.id.row_title)
            val detail: TextView = view.findViewById(R.id.row_detail)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_row, parent, false)
            return Holder(view)
        }

        override fun getItemCount(): Int = rows.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val (time, title, detail) = rows[position]
            holder.time.text = time
            holder.title.text = title
            holder.detail.text = detail
        }
    }
}
