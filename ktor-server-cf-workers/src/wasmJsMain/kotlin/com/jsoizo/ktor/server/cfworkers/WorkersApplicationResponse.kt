package com.jsoizo.ktor.server.cfworkers

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.server.engine.BaseApplicationResponse
import io.ktor.server.response.ResponseHeaders
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.readBuffer
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.io.readByteArray

internal class WorkersApplicationResponse(
    private val workersCall: WorkersApplicationCall,
    private val maxBodyBytes: Int,
) : BaseApplicationResponse(workersCall) {
    private val headerList = mutableListOf<Pair<String, String>>()
    private var body: ByteArray = ByteArray(0)
    var failureAfterCommit: Throwable? = null
        private set

    override val headers: ResponseHeaders = object : ResponseHeaders() {
        override val managedByEngineHeaders: Set<String> = setOf(HttpHeaders.TransferEncoding, HttpHeaders.Connection)
        override fun engineAppendHeader(name: String, value: String) { headerList += name to value }
        override fun getEngineHeaderNames(): List<String> = headerList.map { it.first }.distinctBy { it.lowercase() }
        override fun getEngineHeaderValues(name: String): List<String> =
            headerList.filter { it.first.equals(name, ignoreCase = true) }.map { it.second }
    }

    override fun setStatus(statusCode: HttpStatusCode) = Unit

    override suspend fun respondOutgoingContent(content: OutgoingContent) {
        try {
            super.respondOutgoingContent(content)
        } catch (error: Throwable) {
            if (isCommitted) failureAfterCommit = error
            throw error
        }
    }

    override suspend fun respondFromBytes(bytes: ByteArray) {
        if (bytes.size > maxBodyBytes) throw ResponseBodyTooLargeException(maxBodyBytes)
        ensureContentLength(bytes)
        body = bytes
    }

    private fun ensureContentLength(bytes: ByteArray) {
        val length = headers[HttpHeaders.ContentLength]?.toLongOrNull() ?: return
        when {
            length < bytes.size -> throw BodyLengthIsTooLong(length)
            length > bytes.size -> throw BodyLengthIsTooSmall(length, bytes.size.toLong())
        }
    }

    override suspend fun respondNoContent(content: OutgoingContent.NoContent) = Unit

    private suspend fun collect(channel: ByteReadChannel): ByteArray {
        // Read at most the limit plus one byte to detect overflow without buffering an unbounded stream.
        val bytes = channel.readBuffer(maxBodyBytes.toLong() + 1).readByteArray()
        if (bytes.size > maxBodyBytes) throw ResponseBodyTooLargeException(maxBodyBytes)
        channel.closedCause?.let { throw it }
        return bytes
    }

    override suspend fun respondFromChannel(readChannel: ByteReadChannel) {
        respondFromBytes(collect(readChannel))
    }

    override suspend fun respondWriteChannelContent(content: OutgoingContent.WriteChannelContent) {
        val bytes = coroutineScope {
            val channel = ByteChannel()
            val reader = async { collect(channel) }
            try {
                content.writeTo(channel)
                channel.flushAndClose()
                reader.await()
            } finally {
                channel.cancel(null)
            }
        }
        respondFromBytes(bytes)
    }

    override suspend fun responseChannel(): ByteWriteChannel =
        throw UnsupportedOperationException("The Workers engine buffers responses without a socket")

    override suspend fun respondUpgrade(upgrade: OutgoingContent.ProtocolUpgrade): Unit =
        throw UnsupportedOperationException("Protocol upgrade is not supported by this experiment")

    fun toWorkersResponse(): WorkersHttpResponse {
        val status = status()?.value ?: 200
        require(status in 200..599) { "Workers Response requires a final HTTP status" }
        val connectionTokens = headerList.filter { it.first.equals("Connection", true) }
            .flatMap { it.second.split(',') }.map { it.trim().lowercase() }.toSet()
        val noBody = workersCall.request.local.method == HttpMethod.Head || status in setOf(204, 205, 304)
        return WorkersHttpResponse(
            status,
            headerList.filter { it.first.lowercase() !in HopByHopHeaders + connectionTokens },
            if (noBody) ByteArray(0) else body,
        )
    }
}
