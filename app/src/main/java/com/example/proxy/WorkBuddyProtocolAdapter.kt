package com.example.proxy

import com.squareup.moshi.Moshi
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.util.UUID

enum class ClientApiDialect {
    OPENAI_CHAT,
    ANTHROPIC_MESSAGES,
    OPENAI_RESPONSES,
    PASSTHROUGH
}

data class AdaptedChatRequest(
    val dialect: ClientApiDialect,
    val clientWantsStream: Boolean,
    val requestedModel: String,
    val upstreamBody: ByteArray,
    val targetPath: String
)

data class AggregatedChatCompletion(
    val id: String,
    val model: String,
    val created: Long,
    val content: String,
    val reasoningContent: String,
    val toolCalls: List<Map<String, Any?>>,
    val finishReason: String,
    val usage: Map<String, Any?>?
)

/**
 * Protocol adapter aligned with WorkBuddy2API-Android / workbuddy2api-panel:
 * - Forces `stream: true` upstream (WorkBuddy rejects or breaks on `stream: false`)
 * - Normalizes `developer` role -> `system`
 * - Guarantees leading `system` message (avoids WorkBuddy error 11128)
 * - Backfills `reasoning_content` on assistant messages for multi-turn compatibility
 * - Maps `max_completion_tokens` -> `max_tokens` and strips unsupported SDK parameters
 * - Aggregates SSE chunks into OpenAI Chat Completions JSON when client requests non-streaming
 * - Adapts Anthropic `/v1/messages` and OpenAI `/v1/responses` to `/v2/chat/completions`
 */
object WorkBuddyProtocolAdapter {
    private val moshi = Moshi.Builder().build()
    private val anyAdapter = moshi.adapter(Any::class.java)

    private const val DEFAULT_SYSTEM_PROMPT = "You are a helpful AI assistant."

    fun detectDialect(path: String): ClientApiDialect {
        val clean = path.trimEnd('/')
        return when {
            clean == "/v1/messages" || clean == "/messages" -> ClientApiDialect.ANTHROPIC_MESSAGES
            clean == "/v1/responses" || clean == "/responses" -> ClientApiDialect.OPENAI_RESPONSES
            clean == "/v1/chat/completions" ||
                clean == "/v2/chat/completions" ||
                clean == "/chat/completions" -> ClientApiDialect.OPENAI_CHAT
            else -> ClientApiDialect.PASSTHROUGH
        }
    }

    fun adaptRequest(
        method: String,
        incomingPath: String,
        query: String?,
        rawBody: ByteArray,
        rewriteV1ToV2: Boolean
    ): AdaptedChatRequest {
        val dialect = if (method.equals("POST", ignoreCase = true)) {
            detectDialect(incomingPath)
        } else {
            ClientApiDialect.PASSTHROUGH
        }

        if (dialect == ClientApiDialect.PASSTHROUGH || rawBody.isEmpty()) {
            val mapped = mapPassthroughPath(incomingPath, query, rewriteV1ToV2)
            return AdaptedChatRequest(
                dialect = ClientApiDialect.PASSTHROUGH,
                clientWantsStream = false,
                requestedModel = "",
                upstreamBody = rawBody,
                targetPath = mapped
            )
        }

        val chatPath = if (rewriteV1ToV2) "/v2/chat/completions" else "/v1/chat/completions"
        val targetPath = if (!query.isNullOrBlank()) "$chatPath?$query" else chatPath

        return try {
            val text = rawBody.toString(Charsets.UTF_8)
            val rootRaw = anyAdapter.fromJson(text) as? Map<*, *>
                ?: return AdaptedChatRequest(dialect, false, "", rawBody, targetPath)
            val src = rootRaw.entries.associate { (k, v) -> k.toString() to v }

            when (dialect) {
                ClientApiDialect.OPENAI_CHAT -> adaptOpenAiChat(src, targetPath)
                ClientApiDialect.ANTHROPIC_MESSAGES -> adaptAnthropicMessages(src, targetPath)
                ClientApiDialect.OPENAI_RESPONSES -> adaptOpenAiResponses(src, targetPath)
                ClientApiDialect.PASSTHROUGH -> AdaptedChatRequest(dialect, false, "", rawBody, targetPath)
            }
        } catch (_: Exception) {
            AdaptedChatRequest(dialect, false, "", rawBody, targetPath)
        }
    }

    private fun mapPassthroughPath(incomingPath: String, query: String?, rewriteV1ToV2: Boolean): String {
        val cleanPath = if (incomingPath.startsWith("/")) incomingPath else "/$incomingPath"
        val rewritten = if (rewriteV1ToV2) {
            when {
                cleanPath == "/v1/chat/completions" || cleanPath == "/chat/completions" -> "/v2/chat/completions"
                cleanPath == "/v1/completions" || cleanPath == "/completions" -> "/v2/completions"
                cleanPath == "/v1/models" || cleanPath == "/models" -> "/v2/models"
                cleanPath.startsWith("/v1/models/") -> "/v2/models/" + cleanPath.removePrefix("/v1/models/")
                else -> cleanPath
            }
        } else {
            cleanPath
        }
        return if (!query.isNullOrBlank()) "$rewritten?$query" else rewritten
    }

    private fun adaptOpenAiChat(src: Map<String, Any?>, targetPath: String): AdaptedChatRequest {
        val clientWantsStream = (src["stream"] as? Boolean) ?: false
        val model = (src["model"]?.toString()?.trim()).orEmpty().ifBlank { "auto" }
        val payload = LinkedHashMap<String, Any?>()
        for ((k, v) in src) {
            if (k in STRIPPED_BODY_KEYS) continue
            payload[k] = v
        }
        payload["model"] = model
        // WorkBuddy upstream strictly requires stream=true; proxy aggregates when client wants JSON.
        payload["stream"] = true

        // Map newer max_completion_tokens -> max_tokens if max_tokens is absent
        if (!payload.containsKey("max_tokens") && src.containsKey("max_completion_tokens")) {
            payload["max_tokens"] = src["max_completion_tokens"]
        }

        val rawMsgs = src["messages"] as? List<*> ?: emptyList<Any>()
        payload["messages"] = normalizeMessages(rawMsgs)

        val json = anyAdapter.toJson(payload)
        return AdaptedChatRequest(
            dialect = ClientApiDialect.OPENAI_CHAT,
            clientWantsStream = clientWantsStream,
            requestedModel = model,
            upstreamBody = json.toByteArray(Charsets.UTF_8),
            targetPath = targetPath
        )
    }

    private fun adaptAnthropicMessages(src: Map<String, Any?>, targetPath: String): AdaptedChatRequest {
        val clientWantsStream = (src["stream"] as? Boolean) ?: false
        val model = (src["model"]?.toString()?.trim()).orEmpty().ifBlank { "auto" }
        val messages = mutableListOf<Map<String, Any?>>()

        val systemText = extractTextFromAnthropicContent(src["system"])
        messages.add(mapOf("role" to "system", "content" to systemText.ifBlank { DEFAULT_SYSTEM_PROMPT }))

        val rawMessages = src["messages"] as? List<*> ?: emptyList<Any>()
        for (entry in rawMessages) {
            val m = entry as? Map<*, *> ?: continue
            val role = m["role"]?.toString()?.lowercase().orEmpty()
            val content = m["content"]
            if (content is List<*>) {
                val textParts = mutableListOf<String>()
                val toolCalls = mutableListOf<Map<String, Any?>>()
                val thinkingParts = mutableListOf<String>()
                for (blockRaw in content) {
                    val b = blockRaw as? Map<*, *> ?: continue
                    when (b["type"]?.toString()) {
                        "text" -> b["text"]?.toString()?.let { textParts.add(it) }
                        "thinking" -> b["thinking"]?.toString()?.let { thinkingParts.add(it) }
                        "tool_use" -> {
                            val id = b["id"]?.toString().orEmpty().ifBlank { "call_${UUID.randomUUID().toString().take(8)}" }
                            val name = b["name"]?.toString().orEmpty()
                            val inputJson = anyAdapter.toJson(b["input"] ?: emptyMap<String, Any?>())
                            toolCalls.add(
                                mapOf(
                                    "id" to id,
                                    "type" to "function",
                                    "function" to mapOf("name" to name, "arguments" to inputJson)
                                )
                            )
                        }
                        "tool_result" -> {
                            val toolUseId = b["tool_use_id"]?.toString().orEmpty()
                            val toolText = extractTextFromAnthropicContent(b["content"])
                            messages.add(
                                mapOf(
                                    "role" to "tool",
                                    "tool_call_id" to toolUseId,
                                    "content" to toolText
                                )
                            )
                        }
                    }
                }
                if (role == "assistant") {
                    if (textParts.isNotEmpty() || toolCalls.isNotEmpty() || thinkingParts.isNotEmpty()) {
                        val out = LinkedHashMap<String, Any?>()
                        out["role"] = "assistant"
                        out["content"] = textParts.joinToString("\n")
                        out["reasoning_content"] = thinkingParts.joinToString("\n")
                        if (toolCalls.isNotEmpty()) out["tool_calls"] = toolCalls
                        messages.add(out)
                    }
                } else if (role == "user" && textParts.isNotEmpty()) {
                    messages.add(mapOf("role" to "user", "content" to textParts.joinToString("\n")))
                }
            } else {
                messages.add(mapOf("role" to if (role == "assistant") "assistant" else "user", "content" to (content?.toString() ?: "")))
            }
        }

        val payload = LinkedHashMap<String, Any?>()
        payload["model"] = model
        payload["stream"] = true
        payload["messages"] = messages
        src["max_tokens"]?.let { payload["max_tokens"] = it }
        src["temperature"]?.let { payload["temperature"] = it }
        src["top_p"]?.let { payload["top_p"] = it }
        (src["stop_sequences"] as? List<*>)?.takeIf { it.isNotEmpty() }?.let { payload["stop"] = it }
        (src["tools"] as? List<*>)?.takeIf { it.isNotEmpty() }?.let { rawTools ->
            val converted = rawTools.mapNotNull { t ->
                val tm = t as? Map<*, *> ?: return@mapNotNull null
                val name = tm["name"]?.toString()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                mapOf(
                    "type" to "function",
                    "function" to mapOf(
                        "name" to name,
                        "description" to (tm["description"]?.toString() ?: ""),
                        "parameters" to (tm["input_schema"] ?: mapOf("type" to "object", "properties" to emptyMap<String, Any?>()))
                    )
                )
            }
            if (converted.isNotEmpty()) payload["tools"] = converted
        }

        return AdaptedChatRequest(
            dialect = ClientApiDialect.ANTHROPIC_MESSAGES,
            clientWantsStream = clientWantsStream,
            requestedModel = model,
            upstreamBody = anyAdapter.toJson(payload).toByteArray(Charsets.UTF_8),
            targetPath = targetPath
        )
    }

    private fun adaptOpenAiResponses(src: Map<String, Any?>, targetPath: String): AdaptedChatRequest {
        val clientWantsStream = (src["stream"] as? Boolean) ?: false
        val model = (src["model"]?.toString()?.trim()).orEmpty().ifBlank { "auto" }
        val messages = mutableListOf<Map<String, Any?>>()
        val instructions = src["instructions"]?.toString()?.trim().orEmpty()
        messages.add(mapOf("role" to "system", "content" to instructions.ifBlank { DEFAULT_SYSTEM_PROMPT }))

        when (val input = src["input"]) {
            is String -> if (input.isNotEmpty()) messages.add(mapOf("role" to "user", "content" to input))
            is List<*> -> {
                for (itemRaw in input) {
                    val item = itemRaw as? Map<*, *> ?: continue
                    val role = item["role"]?.toString()?.lowercase()?.let { if (it == "developer") "system" else it } ?: "user"
                    val content = extractTextFromAnthropicContent(item["content"])
                    messages.add(mapOf("role" to role, "content" to content))
                }
            }
        }

        val payload = LinkedHashMap<String, Any?>()
        payload["model"] = model
        payload["stream"] = true
        payload["messages"] = normalizeMessages(messages)
        src["max_output_tokens"]?.let { payload["max_tokens"] = it }
        src["temperature"]?.let { payload["temperature"] = it }
        src["top_p"]?.let { payload["top_p"] = it }

        return AdaptedChatRequest(
            dialect = ClientApiDialect.OPENAI_RESPONSES,
            clientWantsStream = clientWantsStream,
            requestedModel = model,
            upstreamBody = anyAdapter.toJson(payload).toByteArray(Charsets.UTF_8),
            targetPath = targetPath
        )
    }

    fun normalizeMessages(rawMessages: List<*>): List<Map<String, Any?>> {
        val systemParts = mutableListOf<String>()
        val nonSystem = mutableListOf<Map<String, Any?>>()

        for (entry in rawMessages) {
            val m = entry as? Map<*, *> ?: continue
            val copy = LinkedHashMap<String, Any?>()
            for ((k, v) in m) copy[k.toString()] = v

            val rawRole = copy["role"]?.toString()?.lowercase().orEmpty()
            val mappedRole = if (rawRole == "developer") "system" else rawRole.ifBlank { "user" }

            if (mappedRole == "system") {
                val sysText = extractTextFromAnthropicContent(copy["content"]).trim()
                if (sysText.isNotEmpty()) {
                    systemParts.add(sysText)
                }
                continue
            }

            copy["role"] = mappedRole
            // Only backfill reasoning_content when tool_calls are present so non-reasoning models don't reject plain turns
            if (mappedRole == "assistant" && copy.containsKey("tool_calls") && !copy.containsKey("reasoning_content")) {
                copy["reasoning_content"] = ""
            }
            nonSystem.add(copy)
        }

        val mergedSystem = if (systemParts.isNotEmpty()) {
            systemParts.joinToString("\n\n")
        } else {
            DEFAULT_SYSTEM_PROMPT
        }
        return buildList {
            // WorkBuddy returns error 11128 if the first message is not role="system"
            add(mapOf("role" to "system", "content" to mergedSystem))
            addAll(nonSystem)
        }
    }

    /**
     * Detects error payloads returned inside HTTP 200 JSON or SSE error frames.
     */
    fun extractEmbeddedError(bodyText: String): String? {
        val trimmed = bodyText.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("{")) {
            return parseErrorMap(trimmed)
        }
        var hasContent = false
        var firstErr: String? = null
        for (rawLine in trimmed.lineSequence()) {
            val line = rawLine.trim()
            if (!line.startsWith("data:")) continue
            val data = line.removePrefix("data:").trim()
            if (data.isEmpty() || data == "[DONE]") continue
            if (data.contains("\"choices\"")) {
                hasContent = true
            } else if (firstErr == null && data.startsWith("{")) {
                firstErr = parseErrorMap(data)
            }
        }
        return if (!hasContent) firstErr else null
    }

    private fun parseErrorMap(json: String): String? {
        return try {
            val map = anyAdapter.fromJson(json) as? Map<*, *> ?: return null
            if (map.containsKey("choices")) return null
            val codeNum = when (val c = map["code"]) {
                is Number -> c.toInt()
                is String -> c.toIntOrNull()
                else -> null
            }
            val errObj = map["error"]
            if (codeNum != null && codeNum != 0 && codeNum != 200) {
                val msg = (map["message"] ?: map["msg"] ?: "").toString().take(200)
                return "code=$codeNum ${msg.ifBlank { "" }}".trim()
            }
            if (errObj is Map<*, *>) {
                val msg = (errObj["message"] ?: errObj["code"] ?: "error").toString().take(200)
                return msg
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    fun aggregateSseStream(sseText: String, fallbackModel: String): AggregatedChatCompletion {
        val contentBuf = StringBuilder()
        val reasoningBuf = StringBuilder()
        val toolCallBuilders = LinkedHashMap<Int, ToolCallAcc>()
        var id = "chatcmpl-${UUID.randomUUID().toString().replace("-", "").take(24)}"
        var model = fallbackModel.ifBlank { "auto" }
        var created = System.currentTimeMillis() / 1000L
        var finishReason = "stop"
        var usage: Map<String, Any?>? = null

        for (rawLine in sseText.lineSequence()) {
            val line = rawLine.trim()
            if (!line.startsWith("data:")) continue
            val data = line.removePrefix("data:").trim()
            if (data.isEmpty() || data == "[DONE]") continue
            val obj = try {
                anyAdapter.fromJson(data) as? Map<*, *>
            } catch (_: Exception) {
                null
            } ?: continue

            obj["id"]?.toString()?.takeIf { it.isNotBlank() }?.let { id = it }
            obj["model"]?.toString()?.takeIf { it.isNotBlank() }?.let { model = it }
            (obj["created"] as? Number)?.toLong()?.let { created = it }
            (obj["usage"] as? Map<*, *>)?.let { u ->
                usage = u.entries.associate { (k, v) -> k.toString() to v }
            }

            val choices = obj["choices"] as? List<*> ?: continue
            val first = choices.firstOrNull() as? Map<*, *> ?: continue
            (first["finish_reason"]?.toString())?.takeIf { it.isNotBlank() && it != "null" }?.let { finishReason = it }

            val delta = (first["delta"] as? Map<*, *>) ?: (first["message"] as? Map<*, *>) ?: continue
            delta["content"]?.toString()?.let { contentBuf.append(it) }
            delta["reasoning_content"]?.toString()?.let { reasoningBuf.append(it) }

            val tcs = delta["tool_calls"] as? List<*>
            if (tcs != null) {
                for ((fallbackIdx, tcRaw) in tcs.withIndex()) {
                    val tc = tcRaw as? Map<*, *> ?: continue
                    val idx = (tc["index"] as? Number)?.toInt() ?: fallbackIdx
                    val acc = toolCallBuilders.getOrPut(idx) { ToolCallAcc() }
                    tc["id"]?.toString()?.takeIf { it.isNotBlank() }?.let { acc.id = it }
                    tc["type"]?.toString()?.takeIf { it.isNotBlank() }?.let { acc.type = it }
                    val fn = tc["function"] as? Map<*, *>
                    if (fn != null) {
                        fn["name"]?.toString()?.takeIf { it.isNotEmpty() }?.let { acc.name.append(it) }
                        fn["arguments"]?.toString()?.let { acc.arguments.append(it) }
                    }
                }
            }
        }

        val toolCalls = toolCallBuilders.values.map { it.toMap() }
        if (toolCalls.isNotEmpty() && finishReason == "stop") {
            finishReason = "tool_calls"
        }

        return AggregatedChatCompletion(
            id = id,
            model = model,
            created = created,
            content = contentBuf.toString(),
            reasoningContent = reasoningBuf.toString(),
            toolCalls = toolCalls,
            finishReason = finishReason,
            usage = usage
        )
    }

    fun toOpenAiChatJson(agg: AggregatedChatCompletion): String {
        val message = LinkedHashMap<String, Any?>()
        message["role"] = "assistant"
        message["content"] = if (agg.content.isEmpty() && agg.toolCalls.isNotEmpty()) null else agg.content
        if (agg.reasoningContent.isNotEmpty()) {
            message["reasoning_content"] = agg.reasoningContent
        }
        if (agg.toolCalls.isNotEmpty()) {
            message["tool_calls"] = agg.toolCalls
        }
        val body = LinkedHashMap<String, Any?>()
        body["id"] = agg.id
        body["object"] = "chat.completion"
        body["created"] = agg.created
        body["model"] = agg.model
        body["choices"] = listOf(
            mapOf(
                "index" to 0,
                "message" to message,
                "finish_reason" to agg.finishReason
            )
        )
        body["usage"] = agg.usage ?: mapOf(
            "prompt_tokens" to 0,
            "completion_tokens" to 0,
            "total_tokens" to 0
        )
        return anyAdapter.toJson(body)
    }

    fun toAnthropicMessageJson(agg: AggregatedChatCompletion): String {
        val contentBlocks = mutableListOf<Map<String, Any?>>()
        if (agg.reasoningContent.isNotEmpty()) {
            contentBlocks.add(mapOf("type" to "thinking", "thinking" to agg.reasoningContent))
        }
        if (agg.content.isNotEmpty() || (contentBlocks.isEmpty() && agg.toolCalls.isEmpty())) {
            contentBlocks.add(mapOf("type" to "text", "text" to agg.content))
        }
        for (tc in agg.toolCalls) {
            val fn = tc["function"] as? Map<*, *>
            val rawArgs = fn?.get("arguments")?.toString().orEmpty()
            val inputObj = runCatching { anyAdapter.fromJson(rawArgs) }.getOrNull() ?: emptyMap<String, Any?>()
            contentBlocks.add(
                mapOf(
                    "type" to "tool_use",
                    "id" to (tc["id"]?.toString() ?: "toolu_${UUID.randomUUID().toString().take(8)}"),
                    "name" to (fn?.get("name")?.toString() ?: ""),
                    "input" to inputObj
                )
            )
        }
        val stopReason = when (agg.finishReason) {
            "tool_calls" -> "tool_use"
            "length" -> "max_tokens"
            else -> "end_turn"
        }
        val promptTok = (agg.usage?.get("prompt_tokens") as? Number)?.toInt() ?: 0
        val compTok = (agg.usage?.get("completion_tokens") as? Number)?.toInt() ?: 0
        return anyAdapter.toJson(
            mapOf(
                "id" to "msg_${agg.id.removePrefix("chatcmpl-")}",
                "type" to "message",
                "role" to "assistant",
                "model" to agg.model,
                "content" to contentBlocks,
                "stop_reason" to stopReason,
                "stop_sequence" to null,
                "usage" to mapOf("input_tokens" to promptTok, "output_tokens" to compTok)
            )
        )
    }

    fun toOpenAiResponsesJson(agg: AggregatedChatCompletion): String {
        val promptTok = (agg.usage?.get("prompt_tokens") as? Number)?.toInt() ?: 0
        val compTok = (agg.usage?.get("completion_tokens") as? Number)?.toInt() ?: 0
        return anyAdapter.toJson(
            mapOf(
                "id" to "resp_${agg.id.removePrefix("chatcmpl-")}",
                "object" to "response",
                "created_at" to agg.created,
                "status" to "completed",
                "model" to agg.model,
                "output" to listOf(
                    mapOf(
                        "type" to "message",
                        "id" to "msg_${UUID.randomUUID().toString().take(8)}",
                        "status" to "completed",
                        "role" to "assistant",
                        "content" to listOf(
                            mapOf("type" to "output_text", "text" to agg.content, "annotations" to emptyList<Any>())
                        )
                    )
                ),
                "output_text" to agg.content,
                "usage" to mapOf(
                    "input_tokens" to promptTok,
                    "output_tokens" to compTok,
                    "total_tokens" to (promptTok + compTok)
                )
            )
        )
    }

    /**
     * Streams an upstream OpenAI SSE response translated into Anthropic Messages SSE events.
     */
    fun streamOpenAiSseAsAnthropic(
        output: OutputStream,
        inputStream: InputStream?,
        model: String
    ) {
        val msgId = "msg_${UUID.randomUUID().toString().replace("-", "").take(20)}"
        val headers = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: text/event-stream; charset=utf-8\r\n")
            append("Cache-Control: no-cache\r\n")
            append("Connection: close\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("\r\n")
        }
        output.write(headers.toByteArray(Charsets.UTF_8))

        fun sendEvent(event: String, payload: Map<String, Any?>) {
            val chunk = "event: $event\ndata: ${anyAdapter.toJson(payload)}\n\n"
            output.write(chunk.toByteArray(Charsets.UTF_8))
            output.flush()
        }

        sendEvent(
            "message_start",
            mapOf(
                "type" to "message_start",
                "message" to mapOf(
                    "id" to msgId,
                    "type" to "message",
                    "role" to "assistant",
                    "model" to model,
                    "content" to emptyList<Any>(),
                    "stop_reason" to null,
                    "usage" to mapOf("input_tokens" to 0, "output_tokens" to 0)
                )
            )
        )
        sendEvent(
            "content_block_start",
            mapOf("type" to "content_block_start", "index" to 0, "content_block" to mapOf("type" to "text", "text" to ""))
        )

        var finishReason = "end_turn"
        var outTokens = 0
        if (inputStream != null) {
            val reader = BufferedReader(InputStreamReader(inputStream, Charsets.UTF_8))
            while (true) {
                val line = reader.readLine() ?: break
                val trimmed = line.trim()
                if (!trimmed.startsWith("data:")) continue
                val data = trimmed.removePrefix("data:").trim()
                if (data.isEmpty() || data == "[DONE]") continue
                val obj = runCatching { anyAdapter.fromJson(data) as? Map<*, *> }.getOrNull() ?: continue
                ((obj["usage"] as? Map<*, *>)?.get("completion_tokens") as? Number)?.toInt()?.let { outTokens = it }
                val first = (obj["choices"] as? List<*>)?.firstOrNull() as? Map<*, *> ?: continue
                first["finish_reason"]?.toString()?.takeIf { it.isNotBlank() && it != "null" }?.let { fr ->
                    finishReason = when (fr) {
                        "length" -> "max_tokens"
                        "tool_calls" -> "tool_use"
                        else -> "end_turn"
                    }
                }
                val delta = first["delta"] as? Map<*, *> ?: continue
                val text = delta["content"]?.toString()
                if (!text.isNullOrEmpty()) {
                    sendEvent(
                        "content_block_delta",
                        mapOf("type" to "content_block_delta", "index" to 0, "delta" to mapOf("type" to "text_delta", "text" to text))
                    )
                }
            }
        }

        sendEvent("content_block_stop", mapOf("type" to "content_block_stop", "index" to 0))
        sendEvent(
            "message_delta",
            mapOf("type" to "message_delta", "delta" to mapOf("stop_reason" to finishReason), "usage" to mapOf("output_tokens" to outTokens))
        )
        sendEvent("message_stop", mapOf("type" to "message_stop"))
    }

    private fun extractTextFromAnthropicContent(content: Any?): String {
        return when (content) {
            is String -> content
            is List<*> -> content.mapNotNull { item ->
                when (item) {
                    is String -> item
                    is Map<*, *> -> item["text"]?.toString()
                    else -> null
                }
            }.joinToString("\n")
            else -> ""
        }
    }

    private class ToolCallAcc(
        var id: String = "call_${UUID.randomUUID().toString().take(8)}",
        var type: String = "function",
        val name: StringBuilder = StringBuilder(),
        val arguments: StringBuilder = StringBuilder()
    ) {
        fun toMap(): Map<String, Any?> = mapOf(
            "id" to id,
            "type" to type,
            "function" to mapOf(
                "name" to name.toString(),
                "arguments" to arguments.toString().ifBlank { "{}" }
            )
        )
    }

    private val STRIPPED_BODY_KEYS = setOf(
        "store",
        "stream_options",
        "max_completion_tokens",
        "metadata",
        "service_tier",
        "prompt_cache_key",
        "safety_identifier",
        "verbosity",
        "logprobs",
        "top_logprobs",
        "logit_bias",
        "n",
        "user",
        "parallel_tool_calls",
        "include_reasoning"
    )
}
