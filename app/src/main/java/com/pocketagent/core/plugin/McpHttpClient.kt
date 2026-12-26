package com.pocketagent.core.plugin

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pure-Kotlin MCP (Model Context Protocol) HTTP client supporting:
 * - Streamable HTTP (2025-03-26): POST JSON-RPC with JSON or SSE responses & Mcp-Session-Id.
 * - Legacy HTTP+SSE (2024-11-05): GET SSE stream + endpoint event + POST messages.
 */
class McpHttpClient(
    private val httpClient: OkHttpClient,
    private val requestTimeoutMs: Long = 25_000L
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val nextId = AtomicInteger(1)

    suspend fun listTools(
        server: McpServerPlugin,
        authSecret: String?
    ): Result<List<McpToolSchema>> = withContext(Dispatchers.IO) {
        val url = validateEndpointUrl(server.endpointUrl).getOrElse {
            return@withContext Result.failure(it)
        }
        val headers = buildHeaders(server, authSecret)
        val result = runCatching {
            val responseObj = when (server.transport) {
                McpTransport.STREAMABLE_HTTP -> executeStreamableSession(
                    url = url,
                    headers = headers,
                    method = "tools/list",
                    params = buildJsonObject {}
                )
                McpTransport.SSE -> executeLegacySseSession(
                    sseUrl = url,
                    headers = headers,
                    method = "tools/list",
                    params = buildJsonObject {}
                )
            }
            parseToolsList(responseObj)
        }
        result.recoverCatching { err ->
            throw IllegalStateException(sanitize(err.message ?: "MCP 同步工具失败", authSecret), err)
        }
    }

    suspend fun callTool(
        server: McpServerPlugin,
        authSecret: String?,
        toolName: String,
        arguments: JsonObject
    ): Result<String> = withContext(Dispatchers.IO) {
        val url = validateEndpointUrl(server.endpointUrl).getOrElse {
            return@withContext Result.failure(it)
        }
        val headers = buildHeaders(server, authSecret)
        val params = buildJsonObject {
            put("name", toolName)
            put("arguments", arguments)
        }
        val result = runCatching {
            val responseObj = when (server.transport) {
                McpTransport.STREAMABLE_HTTP -> executeStreamableSession(
                    url = url,
                    headers = headers,
                    method = "tools/call",
                    params = params
                )
                McpTransport.SSE -> executeLegacySseSession(
                    sseUrl = url,
                    headers = headers,
                    method = "tools/call",
                    params = params
                )
            }
            val (isError, text) = parseToolCallResult(responseObj)
            if (isError) error(text.ifBlank { "MCP 工具返回错误" })
            text
        }
        result.recoverCatching { err ->
            throw IllegalStateException(sanitize(err.message ?: "MCP 工具调用失败", authSecret), err)
        }
    }

    private suspend fun executeStreamableSession(
        url: String,
        headers: Map<String, String>,
        method: String,
        params: JsonObject
    ): JsonObject {
        val initId = nextId.getAndIncrement()
        val initPayload = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", initId)
            put("method", "initialize")
            put("params", buildInitializeParams())
        }

        var sessionId: String? = null
        val initReq = Request.Builder()
            .url(url)
            .header("Accept", "application/json, text/event-stream")
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            .post(initPayload.toString().toRequestBody(jsonMediaType))
            .build()

        val initHttpStatus = httpClient.newCall(initReq).execute().use { resp ->
            if (resp.code == 404 || resp.code == 405 || resp.code == 406) {
                return@use resp.code
            }
            if (!resp.isSuccessful) {
                val snippet = resp.body?.string()?.take(240).orEmpty()
                error("HTTP ${resp.code}: $snippet")
            }
            sessionId = resp.header("Mcp-Session-Id")?.takeIf { it.isNotBlank() }
                ?: resp.header("mcp-session-id")?.takeIf { it.isNotBlank() }
            val initObj = readRpcResponse(resp, initId)
            throwIfRpcError(initObj)
            resp.code
        }

        if (initHttpStatus == 404 || initHttpStatus == 405 || initHttpStatus == 406) {
            return executeLegacySseSession(url, headers, method, params)
        }

        // Fire notifications/initialized (best-effort; some servers return 202/204/empty)
        runCatching {
            val notifyBody = buildJsonObject {
                put("jsonrpc", "2.0")
                put("method", "notifications/initialized")
            }
            val notifyReq = Request.Builder()
                .url(url)
                .header("Accept", "application/json, text/event-stream")
                .apply {
                    headers.forEach { (k, v) -> header(k, v) }
                    if (sessionId != null) header("Mcp-Session-Id", sessionId!!)
                }
                .post(notifyBody.toString().toRequestBody(jsonMediaType))
                .build()
            httpClient.newCall(notifyReq).execute().close()
        }

        val callId = nextId.getAndIncrement()
        val callPayload = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", callId)
            put("method", method)
            put("params", params)
        }
        val callReq = Request.Builder()
            .url(url)
            .header("Accept", "application/json, text/event-stream")
            .apply {
                headers.forEach { (k, v) -> header(k, v) }
                if (sessionId != null) header("Mcp-Session-Id", sessionId!!)
            }
            .post(callPayload.toString().toRequestBody(jsonMediaType))
            .build()

        return httpClient.newCall(callReq).execute().use { resp ->
            if (!resp.isSuccessful) {
                val snippet = resp.body?.string()?.take(240).orEmpty()
                error("HTTP ${resp.code}: $snippet")
            }
            val obj = readRpcResponse(resp, callId)
            throwIfRpcError(obj)
            obj
        }
    }

    private suspend fun executeLegacySseSession(
        sseUrl: String,
        headers: Map<String, String>,
        method: String,
        params: JsonObject
    ): JsonObject = withTimeout(requestTimeoutMs) {
        val postUrlDeferred = CompletableDeferred<String>()
        val pending = ConcurrentHashMap<Int, CompletableDeferred<JsonObject>>()
        val sseFailed = CompletableDeferred<Throwable>()

        val sseReq = Request.Builder()
            .url(sseUrl)
            .header("Accept", "text/event-stream")
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            .build()

        val listener = object : EventSourceListener() {
            override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                val payload = data.trim()
                if (payload.isEmpty()) return
                if (type?.trim()?.equals("endpoint", ignoreCase = true) == true) {
                    val cleanedPayload = if (payload.length >= 2 && payload.startsWith("\"") && payload.endsWith("\"")) {
                        payload.substring(1, payload.lastIndex).trim()
                    } else {
                        payload
                    }
                    val resolved = runCatching {
                        URI(sseUrl).resolve(cleanedPayload).toString()
                    }.getOrDefault(cleanedPayload)
                    postUrlDeferred.complete(resolved)
                    return
                }
                val obj = runCatching { json.parseToJsonElement(payload).jsonObject }.getOrNull() ?: return
                val rpcId = obj["id"]?.jsonPrimitive?.intOrNull ?: return
                pending.remove(rpcId)?.complete(obj)
            }

            override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                val err = if (response != null) {
                    val bodySnippet = runCatching { response.body?.string()?.take(240) }.getOrNull().orEmpty()
                    IllegalStateException("SSE HTTP ${response.code}: $bodySnippet")
                } else {
                    t ?: IllegalStateException("SSE 连接失败")
                }
                sseFailed.complete(err)
                postUrlDeferred.completeExceptionally(err)
                pending.values.forEach { it.completeExceptionally(err) }
                pending.clear()
            }

            override fun onClosed(eventSource: EventSource) {
                val err = IllegalStateException("SSE 连接提前关闭")
                postUrlDeferred.completeExceptionally(err)
                pending.values.forEach { it.completeExceptionally(err) }
                pending.clear()
            }
        }

        val eventSource = EventSources.createFactory(httpClient).newEventSource(sseReq, listener)
        try {
            val postUrl = postUrlDeferred.await()

            suspend fun sendAndAwait(rpcMethod: String, rpcParams: JsonObject): JsonObject {
                val reqId = nextId.getAndIncrement()
                val deferred = CompletableDeferred<JsonObject>()
                pending[reqId] = deferred
                val bodyObj = buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", reqId)
                    put("method", rpcMethod)
                    put("params", rpcParams)
                }
                val postReq = Request.Builder()
                    .url(postUrl)
                    .apply { headers.forEach { (k, v) -> header(k, v) } }
                    .post(bodyObj.toString().toRequestBody(jsonMediaType))
                    .build()
                httpClient.newCall(postReq).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        pending.remove(reqId)
                        val snippet = resp.body?.string()?.take(240).orEmpty()
                        error("HTTP ${resp.code}: $snippet")
                    }
                    // Some hybrid servers reply inline with JSON instead of pushing onto SSE
                    val contentType = resp.header("Content-Type").orEmpty().lowercase()
                    if (contentType.contains("application/json")) {
                        val raw = resp.body?.string().orEmpty()
                        if (raw.isNotBlank()) {
                            val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
                            if (obj != null && (obj.containsKey("result") || obj.containsKey("error"))) {
                                pending.remove(reqId)
                                return obj
                            }
                        }
                    }
                }
                return deferred.await()
            }

            val initResp = sendAndAwait("initialize", buildInitializeParams())
            throwIfRpcError(initResp)

            runCatching {
                val notifyObj = buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("method", "notifications/initialized")
                }
                val notifyReq = Request.Builder()
                    .url(postUrl)
                    .apply { headers.forEach { (k, v) -> header(k, v) } }
                    .post(notifyObj.toString().toRequestBody(jsonMediaType))
                    .build()
                httpClient.newCall(notifyReq).execute().close()
            }

            val callResp = sendAndAwait(method, params)
            throwIfRpcError(callResp)
            callResp
        } finally {
            eventSource.cancel()
        }
    }

    private fun readRpcResponse(response: Response, expectedId: Int): JsonObject {
        val contentType = response.header("Content-Type").orEmpty().lowercase()
        val body = response.body ?: error("MCP 响应体为空")
        if (contentType.contains("text/event-stream")) {
            val reader = BufferedReader(InputStreamReader(body.byteStream(), Charsets.UTF_8))
            val dataLines = mutableListOf<String>()
            var lastJson: JsonObject? = null
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isBlank()) {
                    if (dataLines.isNotEmpty()) {
                        val payload = dataLines.joinToString("\n").trim()
                        dataLines.clear()
                        val obj = runCatching { json.parseToJsonElement(payload).jsonObject }.getOrNull()
                        if (obj != null) {
                            lastJson = obj
                            if (obj["id"]?.jsonPrimitive?.intOrNull == expectedId) {
                                return obj
                            }
                        }
                    }
                } else if (line.startsWith("data:")) {
                    dataLines += line.removePrefix("data:").trimStart()
                }
            }
            if (dataLines.isNotEmpty()) {
                val payload = dataLines.joinToString("\n").trim()
                val obj = runCatching { json.parseToJsonElement(payload).jsonObject }.getOrNull()
                if (obj != null) return obj
            }
            return lastJson ?: error("MCP SSE 流未返回有效 JSON-RPC 响应")
        }
        val raw = body.string().trim()
        if (raw.isEmpty()) error("MCP 返回了空响应")
        return json.parseToJsonElement(raw).jsonObject
    }

    private fun throwIfRpcError(obj: JsonObject) {
        val errObj = obj["error"] as? JsonObject ?: return
        val msg = errObj["message"]?.jsonPrimitive?.contentOrNull ?: errObj.toString()
        val code = errObj["code"]?.jsonPrimitive?.intOrNull
        if (code != null) error("MCP 错误 ($code): $msg") else error("MCP 错误: $msg")
    }

    private fun parseToolsList(obj: JsonObject): List<McpToolSchema> {
        val resultObj = obj["result"] as? JsonObject ?: return emptyList()
        val toolsArray = resultObj["tools"] as? JsonArray ?: return emptyList()
        return toolsArray.mapNotNull { el ->
            val t = el as? JsonObject ?: return@mapNotNull null
            val name = t["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (name.isEmpty()) return@mapNotNull null
            val desc = t["description"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val schema = t["inputSchema"]?.toString()
                ?.takeIf { it.isNotBlank() }
                ?: """{"type":"object","properties":{}}"""
            McpToolSchema(name = name, description = desc, inputSchemaJson = schema)
        }
    }

    private fun parseToolCallResult(obj: JsonObject): Pair<Boolean, String> {
        val resultObj = obj["result"] as? JsonObject ?: return false to obj.toString()
        val isError = resultObj["isError"]?.jsonPrimitive?.booleanOrNull == true
        val contentArr = resultObj["content"] as? JsonArray
        if (contentArr == null || contentArr.isEmpty()) {
            return isError to resultObj.toString()
        }
        val parts = contentArr.mapNotNull { item ->
            val itemObj = item as? JsonObject ?: return@mapNotNull item.toString()
            when (itemObj["type"]?.jsonPrimitive?.contentOrNull) {
                "text" -> itemObj["text"]?.jsonPrimitive?.contentOrNull
                "resource" -> {
                    val resObj = itemObj["resource"] as? JsonObject
                    resObj?.get("text")?.jsonPrimitive?.contentOrNull ?: itemObj.toString()
                }
                "image" -> "[图片数据已省略，mimeType=${itemObj["mimeType"]?.jsonPrimitive?.contentOrNull.orEmpty()}]"
                else -> itemObj["text"]?.jsonPrimitive?.contentOrNull ?: itemObj.toString()
            }
        }
        return isError to parts.joinToString("\n")
    }

    private fun buildInitializeParams(): JsonObject = buildJsonObject {
        put("protocolVersion", PROTOCOL_VERSION)
        put("capabilities", buildJsonObject {})
        put(
            "clientInfo",
            buildJsonObject {
                put("name", "PocketAgent")
                put("version", "0.1.0")
            }
        )
    }

    private fun buildHeaders(server: McpServerPlugin, authSecret: String?): Map<String, String> {
        val headers = linkedMapOf<String, String>()
        if (server.extraHeadersJson.isNotBlank()) {
            val extraObj = runCatching { json.parseToJsonElement(server.extraHeadersJson).jsonObject }.getOrNull()
            extraObj?.forEach { (k, v) ->
                val value = (v as? JsonPrimitive)?.contentOrNull
                if (k.isNotBlank() && !value.isNullOrBlank()) {
                    headers[k.trim()] = value.trim()
                }
            }
        }
        val secret = authSecret?.trim()
        val headerName = server.authHeaderName.trim().ifEmpty { "Authorization" }
        if (!secret.isNullOrEmpty()) {
            val headerValue = if (headerName.equals("Authorization", ignoreCase = true) && !secret.contains(' ')) {
                "Bearer $secret"
            } else {
                secret
            }
            headers[headerName] = headerValue
        }
        return headers
    }

    private fun validateEndpointUrl(raw: String): Result<String> {
        val trimmed = raw.trim()
        val lower = trimmed.lowercase()
        return if (lower.startsWith("http://") || lower.startsWith("https://")) {
            Result.success(trimmed)
        } else {
            Result.failure(IllegalArgumentException("MCP 地址必须以 http:// 或 https:// 开头"))
        }
    }

    private fun sanitize(raw: String, secret: String?): String {
        val s = secret?.trim()?.takeIf { it.length >= 6 } ?: return raw
        return raw.replace(s, "***")
    }

    companion object {
        const val PROTOCOL_VERSION = "2025-03-26"
    }
}
