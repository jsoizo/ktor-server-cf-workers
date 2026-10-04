package com.jsoizo.ktor.server.cfworkers

import io.ktor.http.Url

/** HTTP values decoded from a Workers Request, without an event JSON or a base64 body. */
internal class WorkersHttpRequest(
    val method: String,
    url: String,
    val headers: List<Pair<String, String>> = emptyList(),
    val body: ByteArray = ByteArray(0),
    val remoteAddress: String? = null,
) {
    private val parsed = Url(url)
    val scheme: String = parsed.protocol.name
    val host: String = parsed.host
    val port: Int = parsed.port
    val path: String = parsed.encodedPath.ifEmpty { "/" }
    val rawQuery: String = parsed.encodedQuery

    init {
        require(scheme == "http" || scheme == "https") { "Only HTTP request URLs are supported" }
        require(host.isNotEmpty()) { "An absolute HTTP URL is required" }
    }
}

internal class WorkersHttpResponse(
    val status: Int,
    val headers: List<Pair<String, String>>,
    val body: ByteArray,
)

/** A buffered response exceeded the configured limit; the fetch Promise is rejected. */
public class ResponseBodyTooLargeException(public val limit: Int) :
    IllegalStateException("Response body exceeds $limit bytes")

internal val HopByHopHeaders = setOf(
    "connection", "keep-alive", "proxy-authenticate", "proxy-authorization",
    "te", "trailer", "transfer-encoding", "upgrade",
)
