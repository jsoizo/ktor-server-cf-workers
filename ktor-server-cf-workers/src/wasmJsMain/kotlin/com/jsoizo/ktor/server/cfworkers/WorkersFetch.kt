@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package com.jsoizo.ktor.server.cfworkers

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.await
import kotlinx.coroutines.promise
import kotlin.js.JsAny
import kotlin.js.Promise

/**
 * Adapt a Runtime API Request to Ktor and return a Runtime API Response.
 * Unconfined avoids batching independent Workers request contexts on the shared default dispatcher.
 */
public fun WorkersApplicationEngine.fetch(
    request: JsAny,
    env: JsAny,
    ctx: JsAny,
): Promise<JsAny> = CoroutineScope(Dispatchers.Unconfined).promise {
    val buffered = readRequestBody(request, requestBodyLimit).await()
    if (buffered.tooLarge) {
        encodeResponse(payloadTooLarge(), requestMethod(request) == "HEAD")
    } else {
        val headers = snapshotHeaders(request)
        val incoming = WorkersHttpRequest(
            method = requestMethod(request),
            url = requestUrl(request),
            headers = List(headerCount(headers)) { headerName(headers, it) to headerValue(headers, it) },
            body = ByteArray(byteLength(buffered.bytes)) { byteAt(buffered.bytes, it).toByte() },
            remoteAddress = connectingIp(request),
        )
        encodeResponse(handle(incoming, WorkersCallContext(request, env, ctx)), incoming.method == "HEAD")
    }
}

internal fun encodeResponse(response: WorkersHttpResponse, head: Boolean = false): JsAny {
    val headers = newHeaders()
    response.headers.forEach { (name, value) -> appendHeader(headers, name, value) }
    val body = if (head || response.status in setOf(204, 205, 304)) null else {
        newBytes(response.body.size).also { bytes ->
            response.body.forEachIndexed { index, value -> setByte(bytes, index, value.toInt() and 0xff) }
        }
    }
    return newResponse(body, response.status, headers)
}

private external interface BufferedBody : JsAny {
    val tooLarge: Boolean
    val bytes: JsAny
}

@JsFun("""async (request, limit) => {
    if (!request.body) return { tooLarge: false, bytes: new Uint8Array(0) };
    const reader = request.body.getReader();
    const chunks = [];
    let size = 0;
    try {
        while (true) {
            const { done, value } = await reader.read();
            if (done) break;
            size += value.byteLength;
            if (size > limit) {
                await reader.cancel();
                return { tooLarge: true, bytes: new Uint8Array(0) };
            }
            chunks.push(value);
        }
        const bytes = new Uint8Array(size);
        let offset = 0;
        for (const chunk of chunks) {
            bytes.set(chunk, offset);
            offset += chunk.byteLength;
        }
        return { tooLarge: false, bytes };
    } finally {
        reader.releaseLock();
    }
}""")
private external fun readRequestBody(request: JsAny, limit: Int): Promise<BufferedBody>

@JsFun("request => request.method")
private external fun requestMethod(request: JsAny): String
@JsFun("request => request.url")
private external fun requestUrl(request: JsAny): String
@JsFun("request => request.headers.get('CF-Connecting-IP')")
private external fun connectingIp(request: JsAny): String?
@JsFun("request => Array.from(request.headers.entries())")
private external fun snapshotHeaders(request: JsAny): JsAny
@JsFun("headers => headers.length")
private external fun headerCount(headers: JsAny): Int
@JsFun("(headers, index) => headers[index][0]")
private external fun headerName(headers: JsAny, index: Int): String
@JsFun("(headers, index) => headers[index][1]")
private external fun headerValue(headers: JsAny, index: Int): String
@JsFun("bytes => bytes.byteLength")
private external fun byteLength(bytes: JsAny): Int
@JsFun("(bytes, index) => bytes[index]")
private external fun byteAt(bytes: JsAny, index: Int): Int
@JsFun("() => new Headers()")
private external fun newHeaders(): JsAny
@JsFun("(headers, name, value) => headers.append(name, value)")
private external fun appendHeader(headers: JsAny, name: String, value: String)
@JsFun("length => new Uint8Array(length)")
private external fun newBytes(length: Int): JsAny
@JsFun("(bytes, index, value) => { bytes[index] = value; }")
private external fun setByte(bytes: JsAny, index: Int, value: Int)
@JsFun("(body, status, headers) => new Response(body, { status, headers })")
private external fun newResponse(body: JsAny?, status: Int, headers: JsAny): JsAny
