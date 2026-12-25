package com.rijiian.daybrief

import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Handshake
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress
import java.util.Calendar
import java.util.concurrent.TimeUnit

object GrokBrief {
    const val defaultPrompt = """你是这个人的日记编辑。材料在附件文本里，每行以时间开头，并标了「看到」「写下」「搜索」「在播」或「打开」。这些已经去掉了按钮和重复，但仍然可能有碎片。

写成一份中文简报，遵守这些规则：
1. 先把同一件事并成一个主题。主题可以是一篇文章、一段聊天、一条视频、一次搜索，或他写下的一件事。不要按应用名罗列，不要写用了多久。
2. 主题按它第一次出现的时间排列。每个主题用一行小标题，小标题里写上大致时间。
3. 小标题下面用一段话，按时间把这件事说完：先看到什么，后来又出现什么，他写下或发出了什么。抓住谁、什么事、最有分量的一句原话、文章或视频到底在讲什么。材料里的「停留N秒」是他在这一屏停了多久，停得越久越说明他在意，优先写这些；只有一两秒的扫过可以不写。
4. 只写材料里有的。看不懂的碎片、广告和「跳过」丢掉，不要编。材料按小时分段时，每一个有内容的小时都要写到，白天不能整段空着，不要只写凌晨和夜里。
5. 密码、验证码、银行卡号不要出现。
6. 不要用项目符号，不要写「第1条」。主题之间空一行。
7. 最后单独一行，以「如果只留一句：」开头，只留今天最值得记住的一件事。不要先说打算怎么写，第一句就进入这一天。"""

    private val jsonType = "application/json; charset=utf-8".toMediaType()
    private val http = OkHttpClient.Builder()
        .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
        .connectTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    fun write(key: String, events: List<Ev>, now: Long, step: (String) -> Unit, promptTemplate: String = defaultPrompt): String {
        val packed = pack(events)
        step("第 1 步 · 筛选材料\n原始 ${packed.raw} 条。去掉按钮、重复滚动和过短的碎片后，留下 ${packed.kept} 条、${packed.text.length} 个字。")
        if (packed.text.length < 30) throw IllegalStateException("这一天筛完后没有值得提交的内容")
        val date = Times.dateLabel(now)
        val day = Times.dayKey(now)
        val system = promptTemplate.trim().ifBlank { defaultPrompt }
        val covered = coverHours(packed.text)
        val prompt = "日期：$date\n\n材料已按小时标成【08:00】这样的段，从早到晚排好。每一个有内容的小时都要在简报里出现，白天不能整段空着。直接写简报，不要先说准备核对或打算怎么写，不要停在预告。"
        val head = covered.take(800)
        step("第 2 步 · 打包文件\nrijiian-$day.txt\n${packed.kept} 条收成 ${covered.length} 字，覆盖 ${hourList(covered)}。\n原文 ${packed.text.length} 字，太长时模型会丢掉中间，所以每个小时只留停得最久的几条。\n\n这次提交的提示词：\n$system\n\n附带说明：\n$prompt\n\n文件开头：\n$head")
        val text = call(key.trim(), system, prompt, covered, "rijiian-$day.txt", step).trim()
        if (unfinished(text, false)) throw IllegalStateException("Grok 只写了 ${text.length} 个字就停了，简报没有写完")
        val body = if (text.startsWith("日笺")) text else "日笺 · $date\n\n$text"
        val done = if (body.contains("由 Grok")) body else "$body\n\n—— 由 Grok 根据这台手机上的记录写成"
        step("第 5 步 · 结果\n$done")
        return done
    }

    private class Packed(val text: String, val raw: Int, val kept: Int)

    private class Line(val ts: Long, val label: String, val kind: String, var text: String, val dwell: Int)

    private val chrome = setOf(
        "首页", "发现", "推荐", "消息", "我的", "关注", "朋友", "取消", "确定", "返回", "分享",
        "评论", "点赞", "搜索", "更多", "设置", "允许", "拒绝", "发送", "拍摄", "直播", "商城",
        "精选", "主页", "Home", "转发", "收藏", "私信", "粉丝", "展开", "全文", "关闭",
    )

    private fun pack(events: List<Ev>): Packed {
        var raw = 0
        val lines = ArrayList<Line>()
        for (e in events.sortedBy { it.ts }) {
            if (e.kind !in setOf("read", "type", "search", "media", "window")) continue
            val rawText = (if (e.kind == "window") e.title else e.detail.ifBlank { e.title })
                .replace(Regex("\\s+"), " ")
                .trim()
            if (rawText.isEmpty()) continue
            raw++
            if (e.kind == "read" && rawText.contains("广告") && rawText.contains("跳过")) continue
            val dwell = if (e.kind == "read") e.title.toIntOrNull() ?: 0 else 0
            if (e.kind == "read" && dwell in 1..2) continue
            val text = clean(e.kind, rawText, e.label) ?: continue
            val recent = lines.lastOrNull { it.label == (e.label.ifBlank { "手机" }) && e.ts - it.ts < 20 * 60_000 }
            if (recent != null && sameMatter(recent.text, text)) {
                if (text.length > recent.text.length && recent.kind == e.kind) recent.text = text
                continue
            }
            if (lines.any { it.text == text }) continue
            lines.add(Line(e.ts, e.label.ifBlank { "手机" }, e.kind, text, dwell))
        }
        val body = lines.sortedBy { it.ts }.joinToString("\n") {
            val stay = if (it.dwell > 0) " 停留${it.dwell}秒" else ""
            "${hm(it.ts)} ${tag(it.kind)} ${it.label}$stay ${it.text}"
        }
        return Packed(body, raw, lines.size)
    }

    private fun coverHours(text: String): String {
        val rows = text.lines().filter { it.length >= 6 && it[2] == ':' }
        if (rows.isEmpty() || text.length < 12_000) return text
        val byHour = rows.groupBy { it.take(2).toIntOrNull() ?: -1 }
        val out = ArrayList<String>()
        for (hour in 0..23) {
            val items = byHour[hour] ?: continue
            val picked = ArrayList<String>()
            var budget = 1_800
            for (line in items.sortedByDescending { dwellOf(it) * 1_000 + it.length }) {
                if (picked.isNotEmpty() && budget <= 0) break
                picked.add(line)
                budget -= line.length
            }
            out.add("【%02d:00】".format(hour))
            out.addAll(picked.sorted())
        }
        return if (out.isEmpty()) text else out.joinToString("\n")
    }

    private fun dwellOf(line: String): Int {
        val mark = "停留"
        val at = line.indexOf(mark)
        if (at < 0) return 0
        val tail = line.substring(at + mark.length)
        val n = tail.takeWhile { it.isDigit() }
        return n.toIntOrNull() ?: 0
    }

    private fun hourList(text: String): String {
        val hours = Regex("【(\\d{2}):00】").findAll(text).map { it.groupValues[1] + "点" }.toList()
        return if (hours.isEmpty()) "全天" else hours.joinToString("、")
    }

    private fun clean(kind: String, text: String, label: String): String? {
        if (text in chrome || text == label) return null
        if (kind == "type" && text.toIntOrNull() != null) return null
        if (kind == "window" && (text.length !in 4..36 || chrome.any { text == it })) return null
        val han = text.count { it.code in 0x4E00..0x9FFF }
        if (kind != "media" && han < 2 && text.length < 12) return null
        if (text.length < 4) return null
        if (text.length < 18 && chrome.any { text.contains(it) }) return null
        return if (text.length > 4_000) text.take(4_000) + "…" else text
    }

    private fun sameMatter(a: String, b: String): Boolean {
        if (a == b) return true
        val left = a.take(24)
        val right = b.take(24)
        if (left.length >= 12 && (a.contains(right) || b.contains(left))) return true
        return false
    }

    private fun tag(kind: String) = when (kind) {
        "type" -> "写下"
        "search" -> "搜索"
        "media" -> "在播"
        "window" -> "打开"
        else -> "看到"
    }

    private fun hm(ts: Long): String {
        val c = Calendar.getInstance()
        c.timeInMillis = ts
        return "%02d:%02d".format(c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE))
    }

    private fun call(key: String, system: String, prompt: String, material: String, filename: String, step: (String) -> Unit): String {
        val fileId = upload(key, filename, material, step)
        try {
            val first = ask(key, system, prompt, material, fileId, step)
            if (!unfinished(first.text, first.cut)) return first.text
            step("第 4 步 · 没有写完\n只收到 ${first.text.length} 个字，还不是简报。正在要求直接写完。")
            val againPrompt = "$prompt\n\n上一次只回了预告就结束。不要预告，不要说准备核对。从最早的时段开始写简报，把这一天写完。"
            val second = ask(key, system, againPrompt, material, fileId, step)
            if (unfinished(second.text, second.cut)) {
                throw IllegalStateException("Grok 只写了 ${second.text.length} 个字就停了，简报没有写完")
            }
            return second.text
        } finally {
            if (fileId != null) deleteFile(key, fileId)
        }
    }

    private fun unfinished(text: String, cut: Boolean): Boolean {
        val body = text.trim()
        if (body.length < 120) return true
        if (cut && body.length < 800) return true
        val lines = body.lineSequence().count { it.isNotBlank() }
        val planning = (body.contains("我先") || body.contains("先把")) &&
            (body.contains("再写") || body.contains("写成简报") || body.contains("再按时间"))
        return planning && lines < 6
    }

    private class Asked(val text: String, val cut: Boolean)

    private fun ask(key: String, system: String, prompt: String, material: String, fileId: String?, step: (String) -> Unit): Asked {
        val responses = payload(system, prompt, material, fileId)
        step(
            if (fileId == null) "第 3 步 · 正在提交\n文件没传上，改为把全文和提示词放在同一次请求里。\n地址 https://api.grok.com/v1/responses"
            else "第 3 步 · 正在提交\n文件 $fileId 和提示词同一次交给 Grok。\n地址 https://api.grok.com/v1/responses\n模型 grok-4.7",
        )
        RunLog.line("提交 responses 材料 ${material.length} 字 文件 ${fileId ?: "无"} 密钥长度 ${key.length} 是xai密钥 ${key.startsWith("xai-")}")
        val first = request("https://api.grok.com/v1/responses", key, responses, step)
        step("第 3 步 · 第一处回应\nHTTP ${first.code}\n${preview(first.body)}")
        if (first.code in 200..299) {
            val text = if (first.streamed) first.body else pullResponses(first.body)
            step("第 4 步 · 正在读正文\n从回应里取出 ${text.length} 个字。")
            return Asked(text, first.cut)
        }
        val chat = chatPayload(system, "$prompt\n\n$material")
        step("第 3 步 · 改走备用地址\n第一处没有写成。正在把全文和提示词提交到 https://api.x.ai/v1/chat/completions")
        val second = request("https://api.x.ai/v1/chat/completions", key, chat, step)
        step("第 3 步 · 备用地址回应\nHTTP ${second.code}\n${preview(second.body)}")
        if (second.code in 200..299) {
            val text = if (second.streamed) second.body else pullChat(second.body)
            step("第 4 步 · 正在读正文\n从回应里取出 ${text.length} 个字。")
            return Asked(text, second.cut)
        }
        throw IllegalStateException(explain(if (second.code > 0) second else first))
    }

    private fun chatPayload(system: String, user: String): JSONObject {
        return JSONObject()
            .put("model", "grok-4.7")
            .put("stream", true)
            .put("reasoning_effort", "low")
            .put("max_completion_tokens", 8000)
            .put(
                "messages",
                JSONArray()
                    .put(JSONObject().put("role", "system").put("content", system))
                    .put(JSONObject().put("role", "user").put("content", user)),
            )
    }

    private fun payload(system: String, prompt: String, material: String, fileId: String?): JSONObject {
        val user = if (fileId == null) {
            JSONObject().put("role", "user").put("content", "$prompt\n\n材料如下：\n$material")
        } else {
            JSONObject().put("role", "user").put(
                "content",
                JSONArray()
                    .put(JSONObject().put("type", "input_text").put("text", prompt))
                    .put(JSONObject().put("type", "input_file").put("file_id", fileId)),
            )
        }
        return JSONObject()
            .put("model", "grok-4.7")
            .put("store", false)
            .put("stream", true)
            .put("reasoning_effort", "low")
            .put("max_output_tokens", 8000)
            .put(
                "input",
                JSONArray()
                    .put(JSONObject().put("role", "system").put("content", system))
                    .put(user),
            )
    }

    private fun upload(key: String, filename: String, material: String, step: (String) -> Unit): String? {
        val bytes = material.toByteArray(Charsets.UTF_8)
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("purpose", "assistants")
            .addFormDataPart("file", filename, bytes.toRequestBody("text/plain; charset=utf-8".toMediaType()))
            .build()
        val req = Request.Builder()
            .url("https://api.grok.com/v1/files")
            .header("Authorization", "Bearer $key")
            .header("User-Agent", "Rijian/1.0.31")
            .post(body)
            .build()
        step("第 2 步 · 上传文件\n$filename ，${bytes.size} 字节。")
        RunLog.line("上传文件 $filename ${bytes.size} 字节")
        return try {
            http.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                RunLog.line("上传回应 HTTP ${resp.code} ${raw.replace("\n", " ").take(180)}")
                if (resp.code !in 200..299) {
                    step("第 2 步 · 上传没有成功\nHTTP ${resp.code}\n${preview(raw)}")
                    return null
                }
                val id = JSONObject(raw).optString("id")
                if (id.isBlank()) {
                    step("第 2 步 · 上传没有返回文件编号")
                    null
                } else {
                    step("第 2 步 · 文件已上传\n$id")
                    id
                }
            }
        } catch (e: Exception) {
            RunLog.line("上传失败 ${RunLog.chain(e)}")
            step("第 2 步 · 上传失败\n${e.message}")
            null
        }
    }

    private fun deleteFile(key: String, fileId: String) {
        val req = Request.Builder()
            .url("https://api.grok.com/v1/files/$fileId")
            .header("Authorization", "Bearer $key")
            .delete()
            .build()
        try {
            http.newCall(req).execute().use { resp ->
                RunLog.line("删除文件 $fileId HTTP ${resp.code}")
            }
        } catch (e: Exception) {
            RunLog.line("删除文件失败 ${RunLog.chain(e)}")
        }
    }

    private fun preview(body: String): String {
        val shown = body.replace("\n", " ").trim()
        if (shown.isEmpty()) return "没有返回文字。"
        return if (shown.length <= 500) shown else shown.take(500) + "…"
    }

    private data class Reply(val code: Int, val body: String, val streamed: Boolean = false, val cut: Boolean = false)

    private fun request(url: String, key: String, payload: JSONObject, step: (String) -> Unit): Reply {
        var last = Reply(0, "网络失败")
        val bytes = payload.toString().toByteArray(Charsets.UTF_8)
        repeat(2) { attempt ->
            if (attempt > 0) step("第 3 步 · 再试一次\n上次连接被中途断开，正在重发。")
            val started = System.currentTimeMillis()
            RunLog.line("请求 第${attempt + 1}次 $url 正文 ${bytes.size} 字节 流式")
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $key")
                .header("Accept", "text/event-stream, application/json")
                .header("User-Agent", "Rijian/1.0.21")
                .post(bytes.toRequestBody(jsonType))
                .build()
            val client = http.newBuilder().eventListener(NetTrace(url)).build()
            try {
                client.newCall(req).execute().use { resp ->
                    val type = resp.header("content-type").orEmpty()
                    val streamed = type.contains("event-stream")
                    val read = if (resp.code in 200..299 && streamed) {
                        readStream(resp, step, started)
                    } else {
                        Streamed(resp.body?.string().orEmpty(), false)
                    }
                    val body = read.text
                    val cost = System.currentTimeMillis() - started
                    RunLog.line("收到 HTTP ${resp.code} ${resp.protocol} ${cost}ms 正文 ${body.length} 字节 流式 $streamed 截断 ${read.cut}")
                    if (resp.code !in 200..299) {
                        RunLog.line("错误正文 ${body.replace("\n", " ").take(240)}")
                    }
                    return Reply(resp.code, body, streamed, read.cut)
                }
            } catch (e: Exception) {
                val cost = System.currentTimeMillis() - started
                last = Reply(0, e.message ?: "网络失败")
                RunLog.line("失败 ${cost}ms ${RunLog.chain(e)}")
            }
        }
        return last
    }

    private class Streamed(val text: String, val cut: Boolean)

    private fun readStream(resp: Response, step: (String) -> Unit, started: Long): Streamed {
        val source = resp.body?.source() ?: return Streamed("", false)
        val text = StringBuilder()
        var pieces = 0
        var sawLine = false
        var cut = false
        while (!source.exhausted()) {
            val line = source.readUtf8Line() ?: break
            if (!sawLine) {
                sawLine = true
                val wait = System.currentTimeMillis() - started
                RunLog.line("流开始 ${wait}ms ${line.take(120)}")
                step("第 4 步 · 开始收到正文\n连接还在，正在往下写。")
            }
            if (!line.startsWith("data:")) continue
            val data = line.substring(5).trim()
            if (data.isEmpty() || data == "[DONE]") continue
            val before = text.length
            if (appendPiece(text, data)) cut = true
            if (text.length > before) pieces++
        }
        RunLog.line("流结束 片段 $pieces 字 ${text.length} 截断 $cut")
        return Streamed(text.toString(), cut)
    }

    private fun appendPiece(text: StringBuilder, data: String): Boolean {
        val obj = try {
            JSONObject(data)
        } catch (_: Exception) {
            return false
        }
        val type = obj.optString("type")
        if (type == "response.completed") {
            val response = obj.optJSONObject("response") ?: return false
            val full = response.optString("output_text").ifBlank { pullResponses(response.toString()) }
            if (full.length > text.length) {
                text.setLength(0)
                text.append(full)
            }
            val reason = response.optJSONObject("incomplete_details")?.optString("reason").orEmpty()
            return reason == "max_output_tokens" || response.optString("status") == "incomplete"
        }
        if (type.contains("output_text.delta") || type == "response.output_text.delta") {
            text.append(obj.optString("delta"))
            return false
        }
        if (type.contains("reasoning")) return false
        val choice = obj.optJSONArray("choices")?.optJSONObject(0) ?: return false
        val delta = choice.optJSONObject("delta")?.optString("content").orEmpty()
        if (delta.isNotEmpty()) text.append(delta)
        return choice.optString("finish_reason") == "length"
    }

    private class NetTrace(private val url: String) : EventListener() {
        private val started = System.nanoTime()

        private fun ms() = (System.nanoTime() - started) / 1_000_000

        override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) {
            val ips = inetAddressList.joinToString { it.hostAddress ?: "?" }
            RunLog.line("dns ${ms()}ms $domainName -> $ips")
        }

        override fun connectFailed(call: Call, inetSocketAddress: java.net.InetSocketAddress, proxy: java.net.Proxy, protocol: Protocol?, ioe: IOException) {
            RunLog.line("连接失败 ${ms()}ms ${inetSocketAddress.address?.hostAddress}:${inetSocketAddress.port} 代理 ${proxy.type()} ${RunLog.chain(ioe)}")
        }

        override fun secureConnectEnd(call: Call, handshake: Handshake?) {
            if (handshake == null) return
            RunLog.line("tls ${ms()}ms ${handshake.tlsVersion} ${handshake.cipherSuite}")
        }

        override fun responseHeadersEnd(call: Call, response: Response) {
            RunLog.line(
                "响应头 ${ms()}ms HTTP ${response.code} ${response.protocol} " +
                    "server=${response.header("server")} " +
                    "length=${response.header("content-length")} " +
                    "type=${response.header("content-type")}",
            )
        }

        override fun responseFailed(call: Call, ioe: IOException) {
            RunLog.line("读回应失败 ${ms()}ms $url ${RunLog.chain(ioe)}")
        }

        override fun callFailed(call: Call, ioe: IOException) {
            RunLog.line("整次失败 ${ms()}ms $url ${RunLog.chain(ioe)}")
        }
    }

    private fun pullResponses(body: String): String {
        val root = JSONObject(body)
        val direct = root.optString("output_text")
        if (direct.isNotBlank()) return direct
        val out = root.optJSONArray("output") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until out.length()) {
            val item = out.optJSONObject(i) ?: continue
            if (item.optString("type") == "reasoning") continue
            val content = item.optJSONArray("content") ?: continue
            for (j in 0 until content.length()) {
                val text = content.optJSONObject(j)?.optString("text").orEmpty()
                if (text.isNotBlank()) sb.append(text)
            }
        }
        return sb.toString()
    }

    private fun pullChat(body: String): String {
        val choices = JSONObject(body).optJSONArray("choices") ?: return ""
        return choices.optJSONObject(0)?.optJSONObject("message")?.optString("content").orEmpty()
    }

    private fun explain(reply: Reply): String {
        if (reply.code == 0) {
            return "连不上 Grok，连接被中途断开。这个手机现在的网络访问不了 Grok，请换一个能打开 grok.com 的网络再生成。"
        }
        if (reply.code == 401 || reply.code == 403) return "密钥无效。SuperGrok 订阅不能代替 API 密钥。"
        val msg = try {
            JSONObject(reply.body).optJSONObject("error")?.optString("message").orEmpty()
        } catch (_: Exception) {
            ""
        }
        val detail = msg.ifBlank { reply.body }.take(80)
        return "Grok 返回 ${reply.code}${if (detail.isBlank()) "" else "：$detail"}"
    }
}
