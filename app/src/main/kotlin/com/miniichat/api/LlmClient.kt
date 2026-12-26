package com.miniichat.api

import com.miniichat.data.AppSettings
import com.miniichat.data.ProviderConfig
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.timeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.get
import io.ktor.client.request.headers
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readUTF8Line
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Serializable
data class ChatPart(
    val type: String,                 // "text" | "image_url" | "input_audio"
    val text: String? = null,
    @SerialName("image_url") val imageUrl: ImageUrl? = null,
    @SerialName("input_audio") val inputAudio: InputAudio? = null
) {
    @Serializable
    data class ImageUrl(val url: String, val detail: String? = null)

    /** OpenAI-style audio input part (gpt-4o-audio, Gemini OpenAI shim, …). */
    @Serializable
    data class InputAudio(val data: String, val format: String = "wav")
}

/**
 * A chat message that can either carry plain text (string content) or a
 * multipart payload (text + image parts). We serialize manually to keep
 * compatibility with both OpenAI-style string content and array-of-parts.
 */
data class ChatMessage(
    val role: String,
    val content: String,
    val parts: List<ChatPart>? = null,
    /** Assistant turn that asked for tools (OpenAI "tool_calls"). */
    val toolCalls: List<ToolCall>? = null,
    /** role "tool": answer to this call id. */
    val toolCallId: String? = null
) {
    fun isMultipart(): Boolean = !parts.isNullOrEmpty()
}

/** A function call requested by the model; [arguments] is the raw JSON string. */
data class ToolCall(val id: String, val name: String, val arguments: String)

/** What a streamed answer can contain: text, or (at the end) the tools the model wants to call. */
sealed interface LlmEvent {
    data class Text(val text: String) : LlmEvent
    data class ToolCalls(val calls: List<ToolCall>) : LlmEvent
}

@Serializable
private data class ChatChunk(
    val choices: List<Choice> = emptyList()
) {
    @Serializable
    data class Choice(
        val delta: Delta? = null,
        val message: ResponseMessage? = null,
        @SerialName("finish_reason") val finishReason: String? = null
    )
    @Serializable
    data class Delta(val content: String? = null, val role: String? = null)
    @Serializable
    data class ResponseMessage(val role: String = "assistant", val content: String = "")
}

@Serializable
private data class ChatResponse(
    val choices: List<ChatChunk.Choice> = emptyList()
)

@Serializable
private data class ModelEntry(val id: String)

@Serializable
private data class ModelsResponse(val data: List<ModelEntry> = emptyList())

class LlmClient {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    private val client = HttpClient(OkHttp) {
        install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        install(HttpTimeout) {
            requestTimeoutMillis = 60_000   // model list; chat requests have no overall limit (see CHAT_SILENCE_MS)
            connectTimeoutMillis = 30_000
            socketTimeoutMillis = 60_000
        }
    }

    private fun chatEndpoint(baseUrl: String) = "${baseUrl.trimEnd('/')}/chat/completions"
    private fun modelsEndpoint(baseUrl: String) = "${baseUrl.trimEnd('/')}/models"

    private fun buildRequestBody(
        provider: ProviderConfig,
        modelId: String,
        messages: List<ChatMessage>,
        stream: Boolean,
        temperature: Float?,
        tools: kotlinx.serialization.json.JsonArray? = null
    ): String {
        val msgsJson = kotlinx.serialization.json.buildJsonArray {
            for (m in messages) {
                add(kotlinx.serialization.json.buildJsonObject {
                    put("role", m.role)
                    m.toolCallId?.let { put("tool_call_id", it) }
                    m.toolCalls?.takeIf { it.isNotEmpty() }?.let { calls ->
                        put("tool_calls", kotlinx.serialization.json.buildJsonArray {
                            calls.forEach { c -> add(buildJsonObject {
                                put("id", c.id); put("type", "function")
                                put("function", buildJsonObject { put("name", c.name); put("arguments", c.arguments.ifBlank { "{}" }) })
                            }) }
                        })
                    }
                    if (m.isMultipart()) {
                        put("content", kotlinx.serialization.json.buildJsonArray {
                            for (part in m.parts!!) {
                                add(json.encodeToJsonElement(ChatPart.serializer(), part))
                            }
                        })
                    } else {
                        put("content", m.content)
                    }
                })
            }
        }
        val obj = buildJsonObject {
            put("model", modelId)
            put("stream", stream)
            if (temperature != null) put("temperature", temperature)
            put("messages", msgsJson)
            if (!tools.isNullOrEmpty()) put("tools", tools)
            for ((k, v) in provider.extraBody) {
                if (k.isBlank()) continue
                if (k == "temperature" && temperature == null) continue
                put(k, coerceToJson(v))
            }
        }
        return json.encodeToString(JsonObject.serializer(), obj)
    }

    suspend fun listModels(provider: ProviderConfig): List<String> {
        val resp = client.get(modelsEndpoint(provider.baseUrl)) {
            headers {
                if (provider.apiKey.isNotBlank()) {
                    append(HttpHeaders.Authorization, "Bearer ${provider.apiKey}")
                }
                for ((k, v) in provider.customHeaders) {
                    if (k.isBlank()) continue
                    append(k, v)
                }
            }
        }
        if (!resp.status.isSuccess()) {
            val err = runCatching { resp.bodyAsText() }.getOrDefault("")
            throw RuntimeException("HTTP ${resp.status.value}: ${err.take(300)}")
        }
        val text = resp.bodyAsText()
        val parsed = runCatching {
            json.decodeFromString(ModelsResponse.serializer(), text)
        }.getOrNull()
        if (parsed != null && parsed.data.isNotEmpty()) {
            return parsed.data.map { it.id }.distinct().sorted()
        }
        val ids = Regex("\"id\"\\s*:\\s*\"([^\"]+)\"").findAll(text).map { it.groupValues[1] }.toList()
        return ids.distinct().sorted()
    }

    /** Single non-streaming completion (wiki librarian, dictation pre-processing). */
    suspend fun complete(
        provider: ProviderConfig,
        settings: AppSettings,
        modelId: String,
        messages: List<ChatMessage>,
        temperature: Float? = null,
        onTemperatureRejected: () -> Unit = {}
    ): String {
        val sb = StringBuilder()
        chatStream(provider, settings.copy(stream = false), modelId, messages, temperature, onTemperatureRejected)
            .collect { sb.append(it) }
        return sb.toString()
    }

    /**
     * @param temperature value to send, or null to leave the field out (model default).
     *   Resolve it with [ModelCaps.effectiveTemperature] first.
     * @param onTemperatureRejected called when the server answered 400 because of the temperature;
     *   the request is then repeated once without it (nothing was generated yet), and the caller
     *   should remember the model so it isn't sent again.
     */
    fun chatStream(
        provider: ProviderConfig,
        settings: AppSettings,
        modelId: String,
        messages: List<ChatMessage>,
        temperature: Float? = null,
        onTemperatureRejected: () -> Unit = {}
    ): Flow<String> = flow {
        chatEvents(provider, settings, modelId, messages, temperature, null, onTemperatureRejected).collect { e ->
            if (e is LlmEvent.Text) emit(e.text)
        }
    }

    /**
     * Like [chatStream], with optional OpenAI-style [tools]. Text arrives as [LlmEvent.Text]; if the model
     * asks for tools, one [LlmEvent.ToolCalls] comes at the end. Servers/models that refuse the tools
     * parameter get the request again without it ([onToolsRejected]).
     */
    fun chatEvents(
        provider: ProviderConfig,
        settings: AppSettings,
        modelId: String,
        messages: List<ChatMessage>,
        temperature: Float? = null,
        tools: kotlinx.serialization.json.JsonArray? = null,
        onTemperatureRejected: () -> Unit = {},
        onToolsRejected: () -> Unit = {}
    ): Flow<LlmEvent> = flow {
        if (com.miniichat.llm.LocalLlm.isLocalProvider(provider)) {
            com.miniichat.llm.LocalLlm.chat(modelId, messages.filter { it.role != "tool" && it.toolCalls == null }, temperature, settings)
                .collect { emit(LlmEvent.Text(it)) }
            return@flow
        }
        var temp = temperature
        var toolList = tools?.takeIf { it.isNotEmpty() }
        while (true) {
            val bodyText = buildRequestBody(
                provider = provider,
                modelId = modelId,
                messages = messages,
                stream = settings.stream,
                temperature = temp,
                tools = toolList
            )
            var retry = false
            client.preparePost(chatEndpoint(provider.baseUrl)) {
                // a long answer may take as long as it takes; only silence ends the request
                timeout {
                    requestTimeoutMillis = HttpTimeout.INFINITE_TIMEOUT_MS
                    socketTimeoutMillis = CHAT_SILENCE_MS
                }
                contentType(ContentType.Application.Json)
                headers {
                    if (provider.apiKey.isNotBlank()) {
                        append(HttpHeaders.Authorization, "Bearer ${provider.apiKey}")
                    }
                    append(HttpHeaders.Accept, if (settings.stream) "text/event-stream" else "application/json")
                    for ((k, v) in provider.customHeaders) {
                        if (k.isBlank()) continue
                        append(k, v)
                    }
                }
                setBody(bodyText)
            }.execute { response ->
                if (!response.status.isSuccess()) {
                    val errBody = runCatching { response.bodyAsText() }.getOrDefault("")
                    if (temp != null && ModelCaps.isTemperatureRejection(response.status.value, errBody)) {
                        retry = true; temp = null; onTemperatureRejected()
                        return@execute
                    }
                    if (toolList != null && response.status.value in 400..422 && errBody.contains("tool", ignoreCase = true)) {
                        retry = true; toolList = null; onToolsRejected()
                        return@execute
                    }
                    throw RuntimeException("HTTP ${response.status.value}: ${errBody.take(500)}")
                }
                val calls = ToolCallCollector()
                if (settings.stream) {
                    val channel: ByteReadChannel = response.bodyAsChannel()
                    while (true) {
                        val line = channel.readUTF8Line() ?: break
                        if (line.isEmpty()) continue
                        if (!line.startsWith("data:")) continue
                        val payload = line.removePrefix("data:").trim()
                        if (payload == "[DONE]") break
                        if (payload.isEmpty()) continue
                        val obj = runCatching { json.parseToJsonElement(payload) as JsonObject }.getOrNull() ?: continue
                        errorIn(obj)?.let { throw RuntimeException(it) }
                        val choice = (obj["choices"] as? kotlinx.serialization.json.JsonArray)?.firstOrNull() as? JsonObject ?: continue
                        val delta = choice["delta"] as? JsonObject ?: choice["message"] as? JsonObject ?: continue
                        val text = (delta["content"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                        if (!text.isNullOrEmpty()) emit(LlmEvent.Text(text))
                        (delta["tool_calls"] as? kotlinx.serialization.json.JsonArray)?.let { calls.add(it) }
                    }
                } else {
                    val obj = runCatching { json.parseToJsonElement(response.bodyAsText()) as JsonObject }.getOrNull()
                    obj?.let { errorIn(it) }?.let { throw RuntimeException(it) }
                    val msg = ((obj?.get("choices") as? kotlinx.serialization.json.JsonArray)?.firstOrNull() as? JsonObject)
                        ?.get("message") as? JsonObject
                    val text = (msg?.get("content") as? JsonPrimitive)?.takeIf { it.isString }?.content
                    if (!text.isNullOrEmpty()) emit(LlmEvent.Text(text))
                    (msg?.get("tool_calls") as? kotlinx.serialization.json.JsonArray)?.let { calls.add(it) }
                }
                val done = calls.result()
                if (done.isNotEmpty()) emit(LlmEvent.ToolCalls(done))
            }
            if (!retry) break
        }
    }
}

/** Longest wait for the next piece of an answer; reasoning models can be silent for minutes. */
private const val CHAT_SILENCE_MS = 5 * 60_000L

private val JSON_NUMBER = Regex("-?(0|[1-9]\\d*)(\\.\\d+)?([eE][+-]?\\d+)?")

/** Value of an extra request field: number, true/false, or else text. Whole numbers stay whole ("5", not "5.0"). */
internal fun coerceToJson(v: String): JsonPrimitive = when {
    v.equals("true", true) -> JsonPrimitive(true)
    v.equals("false", true) -> JsonPrimitive(false)
    JSON_NUMBER.matches(v) -> v.toLongOrNull()?.let { JsonPrimitive(it) } ?: JsonPrimitive(v.toDouble())
    else -> JsonPrimitive(v)
}

/** Message of an error that arrives with HTTP 200, in the stream or instead of the answer; null if there is none. */
internal fun errorIn(obj: JsonObject): String? = when (val e = obj["error"]) {
    null, kotlinx.serialization.json.JsonNull -> null
    is JsonObject -> (e["message"] as? JsonPrimitive)?.content ?: e.toString().take(500)
    is JsonPrimitive -> e.content
    else -> e.toString().take(500)
}?.takeIf { it.isNotBlank() }

/** Joins streamed tool-call fragments (by index) into complete calls. */
internal class ToolCallCollector {
    private class Acc(var id: String = "", var name: String = "", val args: StringBuilder = StringBuilder())
    private val byIndex = sortedMapOf<Int, Acc>()

    fun add(arr: kotlinx.serialization.json.JsonArray) {
        arr.forEachIndexed { pos, e ->
            val o = e as? JsonObject ?: return@forEachIndexed
            val idx = (o["index"] as? JsonPrimitive)?.content?.toIntOrNull() ?: pos
            val acc = byIndex.getOrPut(idx) { Acc() }
            (o["id"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() && it != "null" }?.let { acc.id = it }
            val f = o["function"] as? JsonObject ?: return@forEachIndexed
            (f["name"] as? JsonPrimitive)?.content?.takeIf { it != "null" }?.let { if (acc.name.isEmpty()) acc.name = it else if (!acc.name.endsWith(it)) acc.name += it }
            (f["arguments"] as? JsonPrimitive)?.content?.takeIf { it != "null" }?.let { acc.args.append(it) }
        }
    }

    fun result(): List<ToolCall> = byIndex.entries.filter { it.value.name.isNotBlank() }.map { (i, a) ->
        ToolCall(a.id.ifBlank { "call_$i" }, a.name, a.args.toString())
    }
}
