package com.voiceagent.app.agent

import com.voiceagent.app.config.AgentSettings
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class AgentAction(
    val thought: String,
    val action: String, // click_index | click_point | input | scroll | back | home | open_app | wait | done
    val index: Int? = null,
    val x: Int? = null,
    val y: Int? = null,
    val text: String? = null,
    val submit: Boolean = false,
    val direction: String? = null,
    val app: String? = null,
    val sensitive: Boolean = false,
    val reply: String = "",
    val ignore: Boolean = false,
    val correctedGoal: String? = null,
    val visionFallbackUsed: Boolean = false
)

class DeepSeekClient {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    /**
     * Single-call fast decision (merges Step-1 ASR context repair + action planning into ONE
     * round-trip to cut ~1-1.5s latency). Supports Set-of-Mark annotated screenshots and
     * automatically falls back to text-only UI tree if the configured model rejects image_url.
     */
    fun decideNextAction(
        settings: AgentSettings,
        userGoal: String,
        stepNumber: Int,
        history: List<String>,
        screenSummary: String,
        screenshotBase64: String?,
        needContextRepair: Boolean = false,
        installedApps: List<String> = emptyList()
    ): AgentAction {
        require(settings.apiKey.isNotBlank()) { "请先填写 API Key" }

        val repairRules = if (needContextRepair) {
            """
【第1步语境纠错规则】：
- 当前用户指令来自语音识别，可能含同音/近音错字（如 "开桃宝" -> "打开淘宝"，"蓝芽耳机" -> "蓝牙耳机"）。
- 请结合下方「手机已装应用」与「当前屏幕」先修复意图，把修复后的准确指令填入 "corrected_goal" 字段，并直接按修复后的意图给出第1步 action。
- 如果原始语音明显是无意义杂音/叹词（如"嗯""啊"）或完全不是对手机下达的指令，把 "ignore" 设为 true 且 action="done"。
            """.trimIndent()
        } else ""

        val visionRules = if (screenshotBase64 != null) {
            """
【视觉识图（Set-of-Mark）说明】：
- 附带图片是当前手机屏幕截图，上面已经用红框和红色数字角标标出了可交互控件（对应控件列表里的编号 [N]）。
- 优先直接通过图片看清图标/商品/弹窗叉号对应的红色数字角标，返回 click_index: N；如果目标（例如纯图片/未标号叉号）没有红框编号，再根据图片位置返回 click_point (0-1000 归一化坐标)。
            """.trimIndent()
        } else ""

        val systemPrompt = """
你是运行在 Android 手机上的智能语音操作助手。你每次只能返回一个严格的 JSON 对象（不要输出 Markdown 代码块或多余文字），决定下一步操作以完成用户的目标。

可用 action 及字段：
1. {"thought":"简短思考","action":"open_app","app":"应用中文或英文名","sensitive":false}
2. {"thought":"...","action":"click_index","index":12,"sensitive":false}
3. {"thought":"...","action":"click_point","x":500,"y":800,"sensitive":false}  // 0-1000 归一化坐标
4. {"thought":"...","action":"input","index":5,"text":"要输入的文字","submit":true,"sensitive":false}
5. {"thought":"...","action":"scroll","direction":"down|up|left|right","sensitive":false}
6. {"thought":"...","action":"back","sensitive":false}
7. {"thought":"...","action":"home","sensitive":false}
8. {"thought":"...","action":"wait","sensitive":false}
9. {"thought":"...","action":"done","reply":"向用户汇报的一句话结果","sensitive":false}
可选附加字段（仅第1步语境纠错时使用）："ignore": false, "corrected_goal": "修复后的准确指令"

$repairRules
$visionRules

核心执行规则：
- 优先使用 click_index 操作可见控件编号，准确度最高。
- 【极重要】只要当前控件列表里已经出现带 [可输入] 或 EditText 的输入框，严禁先执行 click_index！必须直接一步返回 action="input"（input 内部会自动先点击聚焦、写入文字，且 submit=true 会直接回车搜索）。
- 只有当首页搜索栏只是“不可编辑”的普通按钮/容器（没有 [可输入] 标记）时，才先 click_index 点进搜索页；进入后一旦看到 [可输入] 控件立刻直接 action="input"。
- 【极重要】一旦当前屏幕已经达到用户的目标（例如：用户只要“搜某商品”且当前已出现商品搜索结果列表；或已进入目标页面），必须立刻返回 action="done" 结束任务，不要画蛇添足继续点。
- 严禁连续两步对同一个编号执行相同的 click_index。
- 如果涉及下单、支付、付款、转账、删除、发送消息，把 sensitive 设为 true。
- 进入密码/指纹/人脸支付页时，立刻返回 action="done" 并在 reply 提示用户亲自确认。
- 只返回一个合法 JSON 对象。
        """.trimIndent()

        val historyText = if (history.isEmpty()) "(无)" else history.joinToString("\n")
        val appsSection = if (needContextRepair && installedApps.isNotEmpty()) {
            "\n手机已装应用: ${installedApps.joinToString("、")}\n"
        } else ""

        val userText = """
用户指令: $userGoal
当前第 $stepNumber 步$appsSection
已执行历史:
$historyText

当前手机屏幕状态:
$screenSummary
        """.trimIndent()

        // Try with vision screenshot first when provided; auto-fallback to text-only if rejected.
        if (screenshotBase64 != null) {
            try {
                val payload = buildPayload(settings, systemPrompt, userText, screenshotBase64)
                val content = postChatCompletions(settings, payload)
                return parseAction(content, visionFallbackUsed = false)
            } catch (e: ApiHttpException) {
                val lower = e.body.lowercase()
                val unsupportedImage = e.code == 400 && (
                    lower.contains("image") ||
                        lower.contains("vision") ||
                        lower.contains("multimodal") ||
                        lower.contains("content") ||
                        lower.contains("deserialize")
                    )
                if (!unsupportedImage) throw e
                // Automatic graceful degradation to UI-tree text mode.
                val fallbackPayload = buildPayload(settings, systemPrompt, userText, null)
                val content = postChatCompletions(settings, fallbackPayload)
                return parseAction(content, visionFallbackUsed = true)
            }
        }

        val payload = buildPayload(settings, systemPrompt, userText, null)
        val content = postChatCompletions(settings, payload)
        return parseAction(content, visionFallbackUsed = false)
    }

    private fun buildPayload(
        settings: AgentSettings,
        systemPrompt: String,
        userText: String,
        screenshotBase64: String?
    ): JSONObject {
        val messages = JSONArray().apply {
            put(JSONObject().put("role", "system").put("content", systemPrompt))
            if (screenshotBase64 != null) {
                val contentArr = JSONArray().apply {
                    put(JSONObject().put("type", "text").put("text", userText))
                    put(
                        JSONObject().put("type", "image_url").put(
                            "image_url",
                            JSONObject().put("url", "data:image/jpeg;base64,$screenshotBase64")
                        )
                    )
                }
                put(JSONObject().put("role", "user").put("content", contentArr))
            } else {
                put(JSONObject().put("role", "user").put("content", userText))
            }
        }

        return JSONObject().apply {
            put("model", settings.model.ifBlank { "deepseek-chat" })
            put("messages", messages)
            put("temperature", 0.1)
            put("response_format", JSONObject().put("type", "json_object"))
        }
    }

    private fun parseAction(rawContent: String, visionFallbackUsed: Boolean): AgentAction {
        val obj = extractJsonObject(rawContent)
        val corrected = obj.optString("corrected_goal", "").trim().ifEmpty { null }
        return AgentAction(
            thought = obj.optString("thought", ""),
            action = obj.optString("action", "done").lowercase(),
            index = if (obj.has("index") && !obj.isNull("index")) obj.optInt("index") else null,
            x = if (obj.has("x") && !obj.isNull("x")) obj.optInt("x") else null,
            y = if (obj.has("y") && !obj.isNull("y")) obj.optInt("y") else null,
            text = if (obj.has("text") && !obj.isNull("text")) obj.optString("text") else null,
            submit = obj.optBoolean("submit", false),
            direction = if (obj.has("direction") && !obj.isNull("direction")) obj.optString("direction") else null,
            app = if (obj.has("app") && !obj.isNull("app")) obj.optString("app") else null,
            sensitive = obj.optBoolean("sensitive", false),
            reply = obj.optString("reply", ""),
            ignore = obj.optBoolean("ignore", false),
            correctedGoal = corrected,
            visionFallbackUsed = visionFallbackUsed
        )
    }

    private class ApiHttpException(val code: Int, val body: String) :
        IllegalStateException("API 请求失败 ($code): ${body.take(240)}")

    private fun postChatCompletions(settings: AgentSettings, payload: JSONObject): String {
        val url = buildEndpoint(settings.baseUrl)
        val req = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer ${settings.apiKey}")
            .addHeader("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .build()

        http.newCall(req).execute().use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw ApiHttpException(resp.code, bodyStr)
            }
            val root = JSONObject(bodyStr)
            return root.getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
                .getString("content")
        }
    }

    private fun buildEndpoint(baseUrl: String): String {
        val clean = baseUrl.trim().trimEnd('/')
        return when {
            clean.endsWith("/chat/completions") -> clean
            clean.endsWith("/v1") -> "$clean/chat/completions"
            else -> "$clean/v1/chat/completions"
        }
    }

    private fun extractJsonObject(raw: String): JSONObject {
        val trimmed = raw.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val start = trimmed.indexOf('{')
        val end = trimmed.lastIndexOf('}')
        val jsonStr = if (start >= 0 && end > start) trimmed.substring(start, end + 1) else trimmed
        return JSONObject(jsonStr)
    }
}
