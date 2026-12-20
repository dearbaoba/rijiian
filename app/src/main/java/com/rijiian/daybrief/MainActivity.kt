package com.rijiian.daybrief

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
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
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider

class MainActivity : AppCompatActivity() {
    private val prefs by lazy { Prefs(this) }
    private var selectedDay: String? = null
    private var currentBody: String = ""
    private var traceText: String = ""
    private val briefAdapter = BriefAdapter()
    private val logAdapter = LogAdapter()
    private val tick = Runnable {
        reload()
        if (!isDestroyed) tickAgain()
    }
    private val briefWatch: (String) -> Unit = { full ->
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            applyTrace(full)
            if (!BriefJob.running && BriefJob.finishedDay != null) {
                selectedDay = BriefJob.finishedDay
                reload()
            }
        }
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
        findViewById<View>(R.id.btn_generate).setOnClickListener { pickDay() }
        findViewById<View>(R.id.btn_pick).setOnClickListener { pickDay() }
        findViewById<View>(R.id.btn_share).setOnClickListener { share() }
        findViewById<View>(R.id.btn_toggle).setOnClickListener { toggle() }
        findViewById<View>(R.id.btn_apps).setOnClickListener { pickApps() }
        findViewById<View>(R.id.btn_swipe_apps).setOnClickListener { pickSwipeApps() }
        findViewById<View>(R.id.btn_usage).setOnClickListener { open(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
        findViewById<View>(R.id.btn_a11y).setOnClickListener { open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        findViewById<View>(R.id.btn_play).setOnClickListener { open(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")) }
        findViewById<View>(R.id.btn_notif).setOnClickListener { askNotif() }
        findViewById<View>(R.id.btn_bat).setOnClickListener { askBattery() }
        findViewById<View>(R.id.btn_details).setOnClickListener {
            open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
        findViewById<View>(R.id.btn_clear).setOnClickListener { confirmClear() }
        findViewById<View>(R.id.btn_log).setOnClickListener { exportLog() }

        if (!prefs.introDone) findViewById<View>(R.id.intro).visibility = View.VISIBLE
        findViewById<TextView>(R.id.header_date).text = Times.dateLabel(System.currentTimeMillis())
        val ver = try {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0.0"
        } catch (_: Exception) {
            "1.0.0"
        }
        findViewById<TextView>(R.id.version_label).text = "日笺 $ver · 生成简报时才把当天记录发给 Grok"
        findViewById<TextView>(R.id.settings_note).text =
            "无障碍用来读屏幕上的文章、聊天、输入和字幕。通知使用权用来知道正在放什么歌、什么视频。听得见但屏幕上没有字的声音，记不下来。\n\n" +
                "填了 API 密钥之后，点生成简报才会把这一天的记录发给 Grok。切到后台也会继续写。不生成的时候不上传。密钥只留在这台手机上。停得越久的内容，越当作你在意的事。\n\n" +
                "微信里的关广告和原图，在下面两个开关里分别打开。\n\n" +
                "如果无障碍里点不开日笺：系统设置 → 应用 → 日笺 → 右上角 ⋮ → 允许受限制的设置，然后再回来打开。\n\n" +
                "华为、小米、OPPO 还会在电池里把后台杀掉。请到应用信息里把日笺设成不限制或允许后台活动，否则过几天就停了。"
        val keyBox = findViewById<EditText>(R.id.grok_key)
        if (prefs.grokKey.isNotEmpty()) keyBox.setText(prefs.grokKey)
        findViewById<View>(R.id.btn_grok_save).setOnClickListener {
            prefs.grokKey = keyBox.text?.toString().orEmpty()
            toast(if (prefs.grokKey.isEmpty()) "已清空，简报改回手机本地写" else "密钥已保存在这台手机上")
        }
        findViewById<View>(R.id.btn_grok_sub).setOnClickListener {
            open(Intent(Intent.ACTION_VIEW, Uri.parse("https://console.x.ai/team/default/billing")))
        }
        val promptBox = findViewById<EditText>(R.id.grok_prompt)
        promptBox.setText(prefs.grokPrompt.ifBlank { GrokBrief.defaultPrompt })
        findViewById<View>(R.id.btn_prompt_save).setOnClickListener {
            val text = promptBox.text?.toString()?.trim().orEmpty()
            if (text.isEmpty() || text == GrokBrief.defaultPrompt) {
                prefs.grokPrompt = ""
                promptBox.setText(GrokBrief.defaultPrompt)
                toast("之后按默认提示词提交")
            } else {
                prefs.grokPrompt = text
                toast("已保存。之后的简报按这份提示词提交")
            }
        }
        findViewById<View>(R.id.btn_prompt_reset).setOnClickListener {
            prefs.grokPrompt = ""
            promptBox.setText(GrokBrief.defaultPrompt)
            toast("已恢复默认提示词")
        }
        showPage(R.id.nav_today)
    }

    override fun onResume() {
        super.onResume()
        if (prefs.monitoring) MonitorService.start(this)
        BriefJob.listen(briefWatch)
        reload()
        tickAgain()
    }

    override fun onPause() {
        BriefJob.unlisten(briefWatch)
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
        findViewById<TextView>(R.id.today_next).text = "有记录的日期都可以随时生成简报，不会每天提醒。"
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
        showTrace()
        briefAdapter.selected = selectedDay
        briefAdapter.items = rows
        briefAdapter.notifyDataSetChanged()
    }

    private fun showBody(text: String) {
        currentBody = text
        findViewById<TextView>(R.id.brief_body).text = text
    }

    private fun applyTrace(full: String) {
        traceText = full
        val title = full.split("\n\n").lastOrNull()?.lineSequence()?.firstOrNull { it.isNotBlank() }.orEmpty()
        findViewById<TextView>(R.id.brief_step).apply {
            visibility = if (title.isBlank()) View.GONE else View.VISIBLE
            text = title
        }
        showTrace()
    }

    private fun showTrace() {
        val trace = findViewById<TextView>(R.id.brief_trace)
        if (traceText.isBlank()) {
            trace.visibility = View.GONE
            trace.text = ""
        } else {
            trace.visibility = View.VISIBLE
            trace.text = traceText
        }
    }

    private fun bindLog(events: List<Ev>) {
        val rows = events.asReversed().mapNotNull { timelineRow(it) }.take(300)
        findViewById<TextView>(R.id.log_empty).visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        logAdapter.rows = rows
        logAdapter.notifyDataSetChanged()
    }

    private fun timelineRow(e: Ev): Triple<String, String, String>? {
        if (e.pkg.isNotBlank() && Apps.isIgnored(e.pkg)) return null
        val title = e.label.ifBlank { e.pkg.substringAfterLast('.') }.ifBlank { "手机" }
        val detail = when (e.kind) {
            "read" -> {
                val text = ScreenText.meaningful(e.detail) ?: return null
                "屏幕上：「${text.take(280)}」"
            }
            "type" -> {
                val text = e.detail.trim()
                if (text.toIntOrNull() != null || text.length < 2) return null
                "写下「${text.take(200)}」"
            }
            "search" -> {
                val text = e.detail.trim()
                if (text.length < 2) return null
                "搜索「${text.take(120)}」"
            }
            "media" -> {
                val text = e.detail.trim()
                if (text.length < 2) return null
                "在播放「${text.take(120)}」"
            }
            else -> return null
        }
        return Triple(Times.hm(e.ts), title, detail)
    }

    private fun bindSettings() {
        val on = prefs.monitoring
        val toggle = findViewById<MaterialButton>(R.id.btn_toggle)
        toggle.text = if (on) "停止记录" else "开始全天记录"
        findViewById<TextView>(R.id.monitor_hint).text = if (on) {
            "正在记。通知栏里能看到日笺。想看哪一天，就自己选日期生成简报。"
        } else {
            "还没开始。权限没开齐也能先记一部分，但简报会缺时长或页面。"
        }
        findViewById<TextView>(R.id.perm_usage).text = mark("使用情况访问", Perms.hasUsage(this), "每个应用用了多久")
        findViewById<TextView>(R.id.perm_a11y).text = mark("无障碍", Perms.hasA11y(this), "屏幕上的文章、聊天、输入、字幕")
        findViewById<TextView>(R.id.perm_play).text = mark("通知使用权", Perms.hasListener(this), "正在播放的歌名和视频名")
        findViewById<TextView>(R.id.perm_notif).text = mark("通知", Perms.hasNotif(this), "显示正在记录")
        findViewById<TextView>(R.id.perm_bat).text = mark("电池不限制", Perms.ignoringBattery(this), "避免记录被中途杀掉")
        val sw = findViewById<MaterialSwitch>(R.id.switch_swipe)
        sw.setOnCheckedChangeListener(null)
        sw.isChecked = prefs.autoSwipe
        sw.setOnCheckedChangeListener { _, checked -> prefs.autoSwipe = checked }
        val ad = findViewById<MaterialSwitch>(R.id.switch_wechat_ad)
        ad.setOnCheckedChangeListener(null)
        ad.isChecked = prefs.wechatAd
        ad.setOnCheckedChangeListener { _, checked -> prefs.wechatAd = checked }
        val original = findViewById<MaterialSwitch>(R.id.switch_wechat_original)
        original.setOnCheckedChangeListener(null)
        original.isChecked = prefs.wechatOriginal
        original.setOnCheckedChangeListener { _, checked -> prefs.wechatOriginal = checked }
        val gap = findViewById<Slider>(R.id.swipe_gap)
        val gapLabel = findViewById<TextView>(R.id.swipe_gap_label)
        gap.value = prefs.swipeGapSec.toFloat()
        gapLabel.text = "间隔 ${prefs.swipeGapSec} 秒"
        gap.clearOnChangeListeners()
        gap.addOnChangeListener { _, value, fromUser ->
            val sec = value.toInt().coerceIn(1, 15)
            gapLabel.text = "间隔 $sec 秒"
            if (fromUser) prefs.swipeGapSec = sec
        }
        val step = findViewById<Slider>(R.id.swipe_step)
        val stepLabel = findViewById<TextView>(R.id.swipe_step_label)
        step.value = prefs.swipeStepPct.toFloat()
        stepLabel.text = "步长 ${prefs.swipeStepPct}%"
        step.clearOnChangeListeners()
        step.addOnChangeListener { _, value, fromUser ->
            val pct = value.toInt().coerceIn(8, 45)
            stepLabel.text = "步长 $pct%"
            if (fromUser) prefs.swipeStepPct = pct
        }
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
            askNotif()
            toast("开始记录")
        }
        reload()
    }

    private fun pickDay() {
        Thread {
            val days = Store.recordedDays()
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (days.isEmpty()) {
                    toast("还没有记录")
                    return@runOnUiThread
                }
                val labels = days.map { d ->
                    val name = Times.prettyDay(d)
                    if (d == Times.dayKey()) "$name · 今天" else name
                }.toTypedArray()
                MaterialAlertDialogBuilder(this)
                    .setTitle("生成哪一天")
                    .setItems(labels) { _, which -> generate(days[which]) }
                    .setNegativeButton("取消", null)
                    .show()
            }
        }.start()
    }

    private fun generate(day: String) {
        findViewById<com.google.android.material.bottomnavigation.BottomNavigationView>(R.id.nav).selectedItemId = R.id.nav_brief
        if (BriefJob.running) {
            toast("上一份还在写，切到后台也会继续")
            return
        }
        MonitorService.generate(this, day)
        toast("已在后台写 ${Times.prettyDay(day)}，可以先离开")
    }

    private fun exportLog() {
        val body = RunLog.text().ifBlank { "还没有运行日志。先生成一次简报再导出。" }
        val dir = java.io.File(cacheDir, "logs")
        dir.mkdirs()
        val file = java.io.File(dir, "rijiian-log.txt")
        file.writeText(body)
        val uri = androidx.core.content.FileProvider.getUriForFile(this, "com.rijiian.daybrief.files", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "日笺运行日志")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = android.content.ClipData.newRawUri("log", uri)
        }
        startActivity(Intent.createChooser(send, "导出运行日志"))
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
            .setMessage("轨迹和已经生成的简报都会删掉，不能恢复。记录过的应用名单会留着。")
            .setNegativeButton("取消", null)
            .setPositiveButton("清空") { _, _ ->
                Store.clearBlocking()
                selectedDay = null
                currentBody = ""
                reload()
            }
            .show()
    }

    private fun pickApps() {
        val apps = Store.knownApps()
        if (apps.isEmpty()) {
            toast("还没有记录过应用。用过的应用会出现在这里。")
            return
        }
        val pad = (16 * resources.displayMetrics.density).toInt()
        val box = android.widget.ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        box.addView(col)
        val note = TextView(this).apply {
            text = "打开的会计入记录。关掉的不再记，轨迹里也不会再出现。"
            setTextColor(getColor(R.color.muted))
            textSize = 13f
            setPadding(0, 0, 0, pad)
        }
        col.addView(note)
        for (app in apps) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, pad / 3, 0, pad / 3)
            }
            val name = TextView(this).apply {
                text = app.label
                textSize = 15f
                setTextColor(getColor(R.color.fg))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val sw = MaterialSwitch(this).apply {
                isChecked = app.allow
                setOnCheckedChangeListener { _, checked -> Store.setContentAllowed(app.pkg, checked) }
            }
            row.addView(name)
            row.addView(sw)
            col.addView(row)
        }
        val maxH = (resources.displayMetrics.heightPixels * 0.62f).toInt()
        box.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxH)
        MaterialAlertDialogBuilder(this)
            .setTitle("纳入屏幕记录的应用")
            .setView(box)
            .setPositiveButton("完成", null)
            .show()
    }

    private fun pickSwipeApps() {
        val apps = SwipeApps.installed(this)
        if (apps.isEmpty()) {
            toast("这台手机上还没发现浏览器、短视频、阅读或 X")
            return
        }
        val off = prefs.swipeOff
        val pad = (16 * resources.displayMetrics.density).toInt()
        val box = android.widget.ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        box.addView(col)
        val note = TextView(this).apply {
            text = "只列出能自动上滑的应用。打开才会接着滑，关掉的不再滑。"
            setTextColor(getColor(R.color.muted))
            textSize = 13f
            setPadding(0, 0, 0, pad)
        }
        col.addView(note)
        for ((pkg, label) in apps) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, pad / 3, 0, pad / 3)
            }
            val name = TextView(this).apply {
                text = label
                textSize = 15f
                setTextColor(getColor(R.color.fg))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val sw = MaterialSwitch(this).apply {
                isChecked = pkg !in off
                setOnCheckedChangeListener { _, checked ->
                    val next = prefs.swipeOff.toMutableSet()
                    if (checked) next.remove(pkg) else next.add(pkg)
                    prefs.swipeOff = next
                }
            }
            row.addView(name)
            row.addView(sw)
            col.addView(row)
        }
        val maxH = (resources.displayMetrics.heightPixels * 0.62f).toInt()
        box.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxH)
        MaterialAlertDialogBuilder(this)
            .setTitle("启用自动上滑的应用")
            .setView(box)
            .setPositiveButton("完成", null)
            .show()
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
            holder.min.text = "已写好"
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
