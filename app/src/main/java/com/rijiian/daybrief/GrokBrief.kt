package com.rijiian.daybrief

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar

object GrokBrief {
    fun write(key: String, events: List<Ev>, now: Long): String {
        val notes = pack(events)
        if (notes.length < 30) throw IllegalStateException("这一天没有足够的屏幕文字，Grok 没法写")
        val date = Times.dateLabel(now)
        val system = "你在根据一个人当天手机上真实出现过的文字，写一篇中文生活简报。只写材料里有的事，不要编造，不要写每个应用用了多久，不要列条目。保留值得记住的原话、文章大意、视频、聊天和输入。材料里如果还有密码、验证码或银行卡号，不要写出来。用几段话写成日记。最后单独一行，以「如果只留一句：」开头。"
        val user = "日期：$date\n\n材料：\n$notes"
        val text = call(key.trim(), system, user).trim()
        if (text.length < 20) throw IllegalStateException("Grok 没有返回正文")
        val body = if (text.startsWith("日笺")) text else "日笺 · $date\n\n$text"
        return if (body.contains("由 Grok")) body else "$body\n\n—— 由 Grok 根据这台手机上的记录写成"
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

    private fun call(key: String, system: String, user: String): String {
        val responses = JSONObject()
            .put("model", "grok-4.7")
            .put("store", false)
            .put(
                "input",
                JSONArray()
                    .put(JSONObject().put("role", "system").put("content", system))
                    .put(JSONObject().put("role", "user").put("content", user)),
            )
        val first = request("https://api.grok.com/v1/responses", key, responses)
        if (first.code in 200..299) return pullResponses(first.body)
        val chat = JSONObject()
            .put("model", "grok-4.7")
            .put(
                "messages",
                JSONArray()
                    .put(JSONObject().put("role", "system").put("content", system))
                    .put(JSONObject().put("role", "user").put("content", user)),
            )
        val second = request("https://api.x.ai/v1/chat/completions", key, chat)
        if (second.code in 200..299) return pullChat(second.body)
        throw IllegalStateException(explain(if (second.code > 0) second else first))
    }

    private data class Reply(val code: Int, val body: String)

    private fun request(url: String, key: String, payload: JSONObject): Reply {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 20_000
            readTimeout = 90_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Authorization", "Bearer $key")
        }
        return try {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use(BufferedReader::readText).orEmpty()
            Reply(code, body)
        } catch (e: Exception) {
            Reply(0, e.message ?: "网络失败")
        } finally {
            conn.disconnect()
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
        if (reply.code == 0) return "连不上 Grok：${reply.body.take(80)}"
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
