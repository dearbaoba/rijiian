package com.rijiian.daybrief

import android.content.Context
import android.content.pm.PackageManager
import java.util.Calendar
import java.util.Locale

data class Ev(
    val ts: Long,
    val kind: String,
    val pkg: String,
    val label: String,
    val title: String,
    val detail: String,
)

object Times {
    fun startOfDay(ts: Long = System.currentTimeMillis()): Long {
        val c = Calendar.getInstance()
        c.timeInMillis = ts
        c.set(Calendar.HOUR_OF_DAY, 0)
        c.set(Calendar.MINUTE, 0)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        return c.timeInMillis
    }

    fun startOfDayKey(day: String): Long {
        val p = day.split("-")
        val c = Calendar.getInstance()
        c.clear()
        if (p.size != 3) return startOfDay()
        c.set(p[0].toInt(), p[1].toInt() - 1, p[2].toInt(), 0, 0, 0)
        c.set(Calendar.MILLISECOND, 0)
        return c.timeInMillis
    }

    fun nextDay(day: String): String {
        val c = Calendar.getInstance()
        c.timeInMillis = startOfDayKey(day)
        c.add(Calendar.DAY_OF_YEAR, 1)
        return dayKey(c.timeInMillis)
    }

    fun dayKey(ts: Long = System.currentTimeMillis()): String {
        val c = Calendar.getInstance()
        c.timeInMillis = ts
        return String.format(
            Locale.CHINA,
            "%04d-%02d-%02d",
            c.get(Calendar.YEAR),
            c.get(Calendar.MONTH) + 1,
            c.get(Calendar.DAY_OF_MONTH),
        )
    }

    fun dateLabel(ts: Long): String {
        val c = Calendar.getInstance()
        c.timeInMillis = ts
        val week = arrayOf("日", "一", "二", "三", "四", "五", "六")[c.get(Calendar.DAY_OF_WEEK) - 1]
        return "${c.get(Calendar.MONTH) + 1}月${c.get(Calendar.DAY_OF_MONTH)}日 周$week"
    }

    fun prettyDay(day: String): String {
        val p = day.split("-")
        if (p.size != 3) return day
        return "${p[1].toInt()}月${p[2].toInt()}日"
    }

    fun hm(ts: Long): String {
        val c = Calendar.getInstance()
        c.timeInMillis = ts
        return String.format(Locale.CHINA, "%d:%02d", c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE))
    }

    fun hour(ts: Long): Int {
        val c = Calendar.getInstance()
        c.timeInMillis = ts
        return c.get(Calendar.HOUR_OF_DAY)
    }

    fun durText(min: Int): String {
        if (min <= 0) return "不到1分钟"
        if (min < 60) return "${min}分钟"
        val h = min / 60
        val m = min % 60
        return if (m == 0) "${h}小时" else "${h}小时${m}分钟"
    }

    fun clock(h: Int, m: Int): String = String.format(Locale.CHINA, "%02d:%02d", h, m)
}

object Redact {
    private val email = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private val longNum = Regex("\\d[\\d -]{10,}\\d")
    private val secret = Regex("密码|口令|passwd|password|验证码|校验码|银行卡|cvv|pin码", RegexOption.IGNORE_CASE)

    fun sensitive(password: Boolean, hint: String): Boolean {
        if (password) return true
        return secret.containsMatchIn(hint)
    }

    fun clean(raw: String): String = passage(raw, 40)

    fun passage(raw: String, n: Int): String {
        var s = raw.replace(Regex("\\s+"), " ").trim()
        if (s.isEmpty()) return ""
        if (sensitive(false, s)) return ""
        s = email.replace(s, "邮箱")
        s = longNum.replace(s, "****")
        return clip(s, n)
    }

    fun page(raw: String, n: Int): String {
        val kept = ArrayList<String>()
        for (line in raw.split('\n')) {
            var s = line.replace(Regex("\\s+"), " ").trim()
            if (s.isEmpty() || sensitive(false, s)) continue
            s = email.replace(s, "邮箱")
            s = longNum.replace(s, "****")
            kept.add(s)
        }
        return clip(kept.joinToString("\n"), n)
    }

    fun clip(s: String, n: Int): String = if (s.length <= n) s else s.take(n) + "…"
}

object Apps {
    private val known = mapOf(
        "com.tencent.mm" to "微信",
        "com.tencent.mobileqq" to "QQ",
        "com.ss.android.ugc.aweme" to "抖音",
        "com.smile.gifmaker" to "快手",
        "com.taobao.taobao" to "淘宝",
        "com.xunmeng.pinduoduo" to "拼多多",
        "com.eg.android.AlipayGphone" to "支付宝",
        "com.android.chrome" to "浏览器",
        "com.tencent.mtt" to "QQ浏览器",
        "com.baidu.searchbox" to "百度",
        "com.autonavi.minimap" to "高德地图",
        "com.baidu.BaiduMap" to "百度地图",
        "com.sankuai.meituan" to "美团",
        "com.sdu.didi.psnger" to "滴滴",
        "com.xingin.xhs" to "小红书",
        "com.sina.weibo" to "微博",
        "com.alibaba.android.rimet" to "钉钉",
        "com.tencent.wework" to "企业微信",
        "com.netease.cloudmusic" to "网易云音乐",
        "com.tencent.qqmusic" to "QQ音乐",
        "tv.danmaku.bili" to "哔哩哔哩",
        "com.ss.android.article.news" to "今日头条",
        "com.kingsoft.moffice_pro" to "WPS",
        "cn.wps.moffice_eng" to "WPS",
        "com.huawei.browser" to "浏览器",
        "com.android.mms" to "短信",
        "com.android.camera" to "相机",
        "com.huawei.camera" to "相机",
    )

    private val labels = HashMap<String, String>()

    fun isIme(pkg: String): Boolean {
        if (pkg.isBlank()) return false
        val p = pkg.lowercase(Locale.ROOT)
        return p.contains("inputmethod") || p.contains(".ime") || p.endsWith(".keyboard")
    }

    fun isLauncher(pkg: String): Boolean {
        if (pkg.isBlank()) return false
        val p = pkg.lowercase(Locale.ROOT)
        return p.contains("launcher") || p.endsWith(".home") || p == "com.miui.home" || p.contains("quickstep")
    }

    fun isIgnored(pkg: String): Boolean {
        if (pkg.isBlank() || pkg == "com.rijiian.daybrief") return true
        if (pkg == "android" || pkg == "com.android.systemui") return true
        if (isIme(pkg) || isLauncher(pkg)) return true
        return false
    }

    fun label(ctx: Context, pkg: String): String {
        if (pkg.isBlank()) return ""
        labels[pkg]?.let { return it }
        known[pkg]?.let {
            labels[pkg] = it
            return it
        }
        val name = try {
            val pm = ctx.packageManager
            val info = pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(info)?.toString()?.takeIf { it.isNotBlank() }
        } catch (_: PackageManager.NameNotFoundException) {
            null
        } catch (_: Exception) {
            null
        } ?: pkg.substringAfterLast('.')
        labels[pkg] = name
        return name
    }

    fun category(pkg: String, label: String): String {
        val s = (pkg + " " + label).lowercase(Locale.ROOT)
        return when {
            s.contains("mms") || s.contains("短信") || s.contains("mm") && s.contains("tencent") -> "chat"
            label in setOf("微信", "QQ", "企业微信", "钉钉", "短信", "微博") -> "chat"
            label in setOf("抖音", "快手", "哔哩哔哩", "小红书", "今日头条") -> "video"
            label.contains("地图") || s.contains("map") || label == "滴滴" -> "map"
            label in setOf("淘宝", "拼多多", "美团", "支付宝") -> "shop"
            label in setOf("WPS", "钉钉") || s.contains("office") || s.contains("docs") -> "work"
            label.contains("浏览器") || s.contains("chrome") || s.contains("browser") -> "browser"
            label.contains("音乐") || s.contains("music") -> "music"
            label.contains("相机") || label.contains("相册") || s.contains("gallery") || s.contains("photo") -> "photo"
            else -> "other"
        }
    }
}

class Prefs(ctx: Context) {
    private val p = ctx.applicationContext.getSharedPreferences("rijiian", Context.MODE_PRIVATE)

    var monitoring: Boolean
        get() = p.getBoolean("monitoring", false)
        set(v) { p.edit().putBoolean("monitoring", v).apply() }

    var introDone: Boolean
        get() = p.getBoolean("intro", false)
        set(v) { p.edit().putBoolean("intro", v).apply() }

    var hour: Int
        get() = p.getInt("hour", 21)
        set(v) { p.edit().putInt("hour", v).apply() }

    var minute: Int
        get() = p.getInt("minute", 30)
        set(v) { p.edit().putInt("minute", v).apply() }

    var lastUsageScan: Long
        get() = p.getLong("scan", 0L)
        set(v) { p.edit().putLong("scan", v).apply() }

    var autoSwipe: Boolean
        get() = p.getBoolean("autoswipe", false)
        set(v) { p.edit().putBoolean("autoswipe", v).apply() }

    var wechatAd: Boolean
        get() = p.getBoolean("wechat_ad", true)
        set(v) { p.edit().putBoolean("wechat_ad", v).apply() }

    var swipeGapSec: Int
        get() = p.getInt("swipe_gap", 5).coerceIn(1, 15)
        set(v) { p.edit().putInt("swipe_gap", v.coerceIn(1, 15)).apply() }

    var swipeStepPct: Int
        get() = p.getInt("swipe_step", 20).coerceIn(8, 45)
        set(v) { p.edit().putInt("swipe_step", v.coerceIn(8, 45)).apply() }

    var swipeOff: Set<String>
        get() = p.getStringSet("swipe_off", emptySet())?.toSet() ?: emptySet()
        set(v) { p.edit().putStringSet("swipe_off", v.toHashSet()).apply() }

    var grokKey: String
        get() = p.getString("grok_key", "") ?: ""
        set(v) { p.edit().putString("grok_key", v.trim()).apply() }

    var grokPrompt: String
        get() = p.getString("grok_prompt", "") ?: ""
        set(v) { p.edit().putString("grok_prompt", v).apply() }
}

object ScreenText {
    private val chrome = setOf(
        "首页", "发现", "推荐", "消息", "我的", "关注", "朋友", "取消", "确定", "返回", "分享",
        "评论", "点赞", "搜索", "更多", "设置", "允许", "拒绝", "发送", "拍摄", "直播", "商城",
        "精选", "主页", "Home", "暂停", "播放", "加关注", "已关注", "进度条", "转发", "收藏",
        "私信", "粉丝", "展开", "全文", "关闭",
    )
    private val noise = Regex("^(暂停|播放|进度条.*|加关注|已关注|关注|点赞\\d*|评论\\d*|转发|收藏|分享|直播|发送|更多|首页|推荐|\\d{1,3}%|0秒|\\d{1,2}:\\d{2})$")

    fun keepLine(t: String): Boolean {
        if (t.length !in 2..240) return false
        if (t in chrome || noise.matches(t)) return false
        if (t.matches(Regex(".{0,8}(按钮|图片|链接|复选框|开关)"))) return false
        if (t.count { it.isDigit() } > t.length * 0.7) return false
        val han = t.count { it.code in 0x4E00..0x9FFF }
        val letters = t.count { it.isLetter() }
        if (han < 2 && letters < 3) return false
        return true
    }

    /** 去掉按钮和进度条之后，还剩下能当屏幕内容的文字才返回。 */
    fun meaningful(raw: String): String? {
        val kept = raw.lineSequence()
            .map { it.replace(Regex("\\s+"), " ").trim() }
            .filter { keepLine(it) }
            .distinct()
            .toList()
        if (kept.isEmpty()) return null
        val text = kept.joinToString("\n")
        val han = text.count { it.code in 0x4E00..0x9FFF }
        val letters = text.count { it.isLetter() }
        if (han < 2 && letters < 8) return null
        return text
    }
}
