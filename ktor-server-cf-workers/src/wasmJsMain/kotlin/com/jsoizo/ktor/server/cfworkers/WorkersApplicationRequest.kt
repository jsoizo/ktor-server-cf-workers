package com.jsoizo.ktor.server.cfworkers

import io.ktor.http.Headers
import io.ktor.http.HttpMethod
import io.ktor.http.Parameters
import io.ktor.http.RequestConnectionPoint
import io.ktor.http.headers
import io.ktor.http.parseQueryString
import io.ktor.http.withEmptyStringForValuelessKeys
import io.ktor.server.engine.BaseApplicationRequest
import io.ktor.server.request.RequestCookies
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.InternalAPI

internal class WorkersApplicationRequest(call: WorkersApplicationCall, private val workersRequest: WorkersHttpRequest) :
    BaseApplicationRequest(call) {
    override val engineHeaders: Headers = headers {
        workersRequest.headers.forEach { (name, value) -> append(name, value) }
    }

    override val engineReceiveChannel: ByteReadChannel = ByteReadChannel(workersRequest.body)

    override val rawQueryParameters: Parameters by lazy(LazyThreadSafetyMode.NONE) {
        parseQueryString(workersRequest.rawQuery, decode = false)
    }

    @OptIn(InternalAPI::class)
    override val queryParameters: Parameters by lazy(LazyThreadSafetyMode.NONE) {
        parseQueryString(workersRequest.rawQuery, decode = true).withEmptyStringForValuelessKeys()
    }

    override val cookies: RequestCookies = RequestCookies(this)

    override val local: RequestConnectionPoint = WorkersConnectionPoint(workersRequest)

    private class WorkersConnectionPoint(private val request: WorkersHttpRequest) : RequestConnectionPoint {

        override val scheme: String get() = request.scheme
        override val version: String get() = "HTTP/1.1"
        override val uri: String
            get() = if (request.rawQuery.isEmpty()) request.path else "${request.path}?${request.rawQuery}"
        override val method: HttpMethod get() = HttpMethod.parse(request.method)

        override val localHost: String get() = request.host
        override val localPort: Int get() = request.port
        override val localAddress: String get() = localHost
        override val serverHost: String get() = localHost
        override val serverPort: Int get() = localPort
        override val remoteHost: String get() = request.remoteAddress ?: "unknown"
        override val remotePort: Int get() = 0
        override val remoteAddress: String get() = request.remoteAddress ?: "unknown"

        @Deprecated("Use localHost or serverHost instead", level = DeprecationLevel.ERROR)
        override val host: String get() = serverHost

        @Deprecated("Use localPort or serverPort instead", level = DeprecationLevel.ERROR)
        override val port: Int get() = serverPort

        override fun toString(): String = "WorkersConnectionPoint(uri=$uri, method=$method, remoteAddress=$remoteAddress)"
    }
}

