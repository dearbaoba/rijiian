package com.rijiian.daybrief

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.concurrent.TimeUnit

object GrokBrief {
    private val jsonType = "application/json; charset=utf-8".toMediaType()
    private val http = OkHttpClient.Builder()
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    fun write(key: String, events: List<Ev>, now: Long, step: (String) -> Unit): String {
        val notes = pack(events)
        step("第 1 步 · 整理材料\n从这一天的记录里抽出 ${notes.length} 个字，准备提交。")
        if (notes.length < 30) throw IllegalStateException("这一天没有足够的屏幕文字，Grok 没法写")
        val date = Times.dateLabel(now)
        val system = "你在根据一个人当天手机上真实出现过的文字，写一篇中文生活简报。只写材料里有的事，不要编造，不要写每个应用用了多久，不要列条目。保留值得记住的原话、文章大意、视频、聊天和输入。材料里如果还有密码、验证码或银行卡号，不要写出来。用几段话写成日记。最后单独一行，以「如果只留一句：」开头。"
        val user = "日期：$date\n\n材料：\n$notes"
        step("第 2 步 · 提交的内容\n$user")
        val text = call(key.trim(), system, user, step).trim()
        if (text.length < 20) throw IllegalStateException("Grok 没有返回正文")
        val body = if (text.startsWith("日笺")) text else "日笺 · $date\n\n$text"
        val done = if (body.contains("由 Grok")) body else "$body\n\n—— 由 Grok 根据这台手机上的记录写成"
        step("第 5 步 · 结果\n$done")
        return done
    }

    private fun pack(events: List<Ev>): String {
        val sb = StringBuilder()
        for (e in events) {
            if (e.kind == "session") continue
            val bit = (e.detail.ifBlank { e.title }).replace("\n", " ").trim()
            if (bit.length < 2) continue
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(hm(e.ts))
            sb.append(' ')
            sb.append(e.label.ifBlank { "手机" })
            sb.append(' ')
            sb.append(bit.take(500))
            if (sb.length > 12_000) break
        }
        return sb.toString()
    }

    private fun hm(ts: Long): String {
        val c = Calendar.getInstance()
        c.timeInMillis = ts
        return "%02d:%02d".format(c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE))
    }

    private fun call(key: String, system: String, user: String, step: (String) -> Unit): String {
        val responses = JSONObject()
            .put("model", "grok-4.7")
            .put("store", false)
            .put(
                "input",
                JSONArray()
                    .put(JSONObject().put("role", "system").put("content", system))
                    .put(JSONObject().put("role", "user").put("content", user)),
            )
        step("第 3 步 · 正在提交\n地址 https://api.grok.com/v1/responses\n模型 grok-4.7\n使用 HTTP/1.1，材料已发出，正在等回应。")
        val first = request("https://api.grok.com/v1/responses", key, responses, step)
        step("第 3 步 · 第一处回应\nHTTP ${first.code}\n${preview(first.body)}")
        if (first.code in 200..299) {
            val text = pullResponses(first.body)
            step("第 4 步 · 正在读正文\n从回应里取出 ${text.length} 个字。")
            return text
        }
        val chat = JSONObject()
            .put("model", "grok-4.7")
            .put(
                "messages",
                JSONArray()
                    .put(JSONObject().put("role", "system").put("content", system))
                    .put(JSONObject().put("role", "user").put("content", user)),
            )
        step("第 3 步 · 改走备用地址\n第一处没有写成。正在提交 https://api.x.ai/v1/chat/completions")
        val second = request("https://api.x.ai/v1/chat/completions", key, chat, step)
        step("第 3 步 · 备用地址回应\nHTTP ${second.code}\n${preview(second.body)}")
        if (second.code in 200..299) {
            val text = pullChat(second.body)
            step("第 4 步 · 正在读正文\n从回应里取出 ${text.length} 个字。")
            return text
        }
        throw IllegalStateException(explain(if (second.code > 0) second else first))
    }

    private fun preview(body: String): String {
        val shown = body.replace("\n", " ").trim()
        if (shown.isEmpty()) return "没有返回文字。"
        return if (shown.length <= 500) shown else shown.take(500) + "…"
    }

    private data class Reply(val code: Int, val body: String)

    private fun request(url: String, key: String, payload: JSONObject, step: (String) -> Unit): Reply {
        var last = Reply(0, "网络失败")
        repeat(2) { attempt ->
            if (attempt > 0) step("第 3 步 · 再试一次\n上次连接被中途断开，正在重发。")
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $key")
                .header("Accept", "application/json")
                .header("User-Agent", "Rijian/1.0.15")
                .post(payload.toString().toRequestBody(jsonType))
                .build()
            try {
                http.newCall(req).execute().use { resp ->
                    return Reply(resp.code, resp.body?.string().orEmpty())
                }
            } catch (e: Exception) {
                last = Reply(0, e.message ?: "网络失败")
            }
        }
        return last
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
