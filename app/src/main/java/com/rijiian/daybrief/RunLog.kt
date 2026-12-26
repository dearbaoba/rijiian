package com.rijiian.daybrief

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object RunLog {
    private lateinit var file: File
    private val lock = Any()
    @Volatile private var ready = false

    fun init(ctx: Context) {
        if (ready) return
        synchronized(lock) {
            if (ready) return
            file = File(ctx.applicationContext.filesDir, "run.log")
            ready = true
            line("启动 日笺")
        }
    }

    fun line(message: String) {
        if (!ready) return
        val stamp = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
        val row = "$stamp $message\n"
        synchronized(lock) {
            try {
                file.appendText(row)
                if (file.length() > 400_000) {
                    val tail = file.readText().takeLast(250_000)
                    file.writeText(tail)
                }
            } catch (_: Exception) {
            }
        }
    }

    fun text(): String {
        if (!ready) return ""
        return synchronized(lock) {
            try {
                if (file.exists()) file.readText() else ""
            } catch (_: Exception) {
                ""
            }
        }
    }

    fun network(ctx: Context): String {
        return try {
            val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return "无网络服务"
            val net = cm.activeNetwork ?: return "没有正在用的网络"
            val caps = cm.getNetworkCapabilities(net) ?: return "读不到网络能力"
            val parts = ArrayList<String>()
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) parts.add("wifi")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) parts.add("蜂窝")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) parts.add("vpn")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) parts.add("以太网")
            if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) parts.add("有互联网")
            if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) parts.add("已验证")
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) parts.add("走代理或vpn")
            parts.joinToString(" ").ifBlank { "未知" }
        } catch (e: Exception) {
            "网络信息失败 ${e.javaClass.simpleName}"
        }
    }

    fun chain(error: Throwable): String {
        val bits = ArrayList<String>()
        var current: Throwable? = error
        var n = 0
        while (current != null && n < 5) {
            bits.add("${current.javaClass.simpleName}: ${current.message}")
            current = current.cause
            n++
        }
        return bits.joinToString(" <- ")
    }
}
