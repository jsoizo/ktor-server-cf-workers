package com.jsoizo.ktor.server.cfworkers

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.server.application.Application
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.request.receive
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondBytesWriter
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.head
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class WorkersApplicationEngineTest {
    private var server: EmbeddedServer<WorkersApplicationEngine, WorkersApplicationEngine.Configuration>? = null

    @AfterTest
    fun tearDown() { server?.stop() }

    private suspend fun start(
        configure: WorkersApplicationEngine.Configuration.() -> Unit = {},
        module: Application.() -> Unit,
    ): WorkersApplicationEngine = embeddedServer(CloudflareWorkers, configure = configure, module = module)
        .also { server = it; it.startSuspend(wait = false) }.engine

    @Test
    fun routesEncodedPathQueryHeadersCookiesAndBody() = runTest {
        val engine = start {
            routing {
                post("/echo/{name}") {
                    call.respondText(listOf(
                        call.parameters["name"],
                        call.request.queryParameters.getAll("q")?.joinToString("|"),
                        call.request.queryParameters["flag"],
                        call.request.headers["x-id"],
                        call.request.cookies["a"],
                        call.receiveText(),
                    ).joinToString(":"))
                }
            }
        }
        val response = engine.handle(WorkersHttpRequest(
            "POST", "https://example.com/echo/a%20b?q=1&q=2&flag",
            listOf("X-ID" to "7", "Cookie" to "a=8"), "hello".encodeToByteArray(),
        ))
        assertEquals(200, response.status)
        assertEquals("a b:1|2::7:8:hello", response.body.decodeToString())
    }

    @Test
    fun keepsBinaryBodyWithoutTextEncoding() = runTest {
        val bytes = byteArrayOf(0, 1, 127, -128, -1)
        val engine = start {
            routing { post("/") { call.respondBytes(call.receive<ByteArray>(), ContentType.Application.OctetStream) } }
        }
        assertContentEquals(bytes, engine.handle(WorkersHttpRequest("POST", "https://example.com/", body = bytes)).body)
    }

    @Test
    fun unmatchedRouteReturns404() = runTest {
        val engine = start { routing { get("/") { call.respondText("ok") } } }
        assertEquals(404, engine.handle(request("/missing")).status)
    }

    @Test
    fun exceptionsUseKtorStatusMapping() = runTest {
        val engine = start {
            routing {
                get("/error") { error("boom") }
                get("/bad-request") { throw BadRequestException("bad input") }
            }
        }
        assertEquals(500, engine.handle(request("/error")).status)
        assertEquals(400, engine.handle(request("/bad-request")).status)
    }

    @Test
    fun keepsSeparateSetCookieValues() = runTest {
        val engine = start {
            routing {
                get("/") {
                    call.response.cookies.append("a", "1")
                    call.response.cookies.append("b", "2")
                    call.respond(HttpStatusCode.NoContent)
                }
            }
        }
        val response = engine.handle(request())
        assertEquals(204, response.status)
        assertEquals(2, response.headers.count { it.first.equals("Set-Cookie", true) })
        assertTrue(response.body.isEmpty())
    }

    @Test
    fun headKeepsContentLengthAndDropsBody() = runTest {
        val engine = start { routing { head("/") { call.respondText("hello") } } }
        val response = engine.handle(WorkersHttpRequest("HEAD", "https://example.com/"))
        assertTrue(response.body.isEmpty())
        assertEquals("5", response.headers.single { it.first.equals("Content-Length", true) }.second)
    }

    @Test
    fun dropsBodiesForBodylessStatuses() = runTest {
        val engine = start {
            routing { get("/{status}") { call.respondText("ignored", status = HttpStatusCode.fromValue(call.parameters["status"]!!.toInt())) } }
        }
        for (status in listOf(204, 205, 304)) {
            val response = engine.handle(request("/$status"))
            assertEquals(status, response.status)
            assertTrue(response.body.isEmpty())
        }
    }

    @Test
    fun collectsWriterBeyondChannelBuffer() = runTest {
        val bytes = ByteArray(2 * 1024 * 1024) { (it % 251).toByte() }
        val engine = start {
            routing { get("/") { call.respondBytesWriter { writeFully(bytes) } } }
        }
        assertContentEquals(bytes, engine.handle(request()).body)
    }

    @Test
    fun collectsReadChannel() = runTest {
        val engine = start {
            routing {
                get("/") {
                    call.respond(object : OutgoingContent.ReadChannelContent() {
                        override fun readFrom() = ByteReadChannel("from channel")
                    })
                }
            }
        }
        assertEquals("from channel", engine.handle(request()).body.decodeToString())
    }

    @Test
    fun writerFailureAfterCommitRejectsResponse() = runTest {
        val engine = start {
            routing { get("/") { call.respondBytesWriter { writeFully(byteArrayOf(1)); error("partial") } } }
        }
        assertFailsWith<IllegalStateException> { engine.handle(request()) }
    }

    @Test
    fun rejectsWrongContentLengthForBytesAndWriter() = runTest {
        val engine = start {
            routing {
                get("/bytes") {
                    call.respond(object : OutgoingContent.ByteArrayContent() {
                        override val contentLength = 10L
                        override fun bytes() = byteArrayOf(1)
                    })
                }
                get("/writer") { call.respondBytesWriter(contentLength = 10) { writeFully(byteArrayOf(1)) } }
            }
        }
        assertFails { engine.handle(request("/bytes")) }
        assertFails { engine.handle(request("/writer")) }
    }

    @Test
    fun requestLimitIsCheckedBeforeApplicationRuns() = runTest {
        var invoked = false
        val engine = start(configure = { maxRequestBodyBytes = 2 }) {
            routing { post("/") { invoked = true; call.respondText("ok") } }
        }
        assertEquals(413, engine.handle(WorkersHttpRequest("POST", "https://example.com/", body = ByteArray(3))).status)
        assertTrue(!invoked)
        assertEquals(200, engine.handle(WorkersHttpRequest("POST", "https://example.com/", body = ByteArray(2))).status)
    }

    @Test
    fun responseLimitStopsBytesReadChannelAndWriter() = runTest {
        val engine = start(configure = { maxResponseBodyBytes = 2 }) {
            routing {
                get("/bytes") { call.respondBytes(ByteArray(3)) }
                get("/channel") {
                    call.respond(object : OutgoingContent.ReadChannelContent() {
                        override fun readFrom() = ByteReadChannel(ByteArray(3))
                    })
                }
                get("/writer") { call.respondBytesWriter { repeat(100) { writeFully(ByteArray(8192)) } } }
                get("/exact") { call.respondBytes(ByteArray(2)) }
            }
        }
        for (path in listOf("/bytes", "/channel", "/writer")) {
            assertFailsWith<ResponseBodyTooLargeException> { engine.handle(request(path)) }
        }
        assertContentEquals(ByteArray(2), engine.handle(request("/exact")).body)
    }

    @Test
    fun usesUrlAuthorityAndExplicitRemoteAddress() = runTest {
        val engine = start {
            routing {
                get("/") {
                    val local = call.request.local
                    call.respondText("${local.scheme} ${local.serverHost} ${local.serverPort} ${local.remoteAddress} ${local.remotePort}")
                }
            }
        }
        val response = engine.handle(WorkersHttpRequest("GET", "http://[::1]:8080/", listOf("Host" to "untrusted"), remoteAddress = "192.0.2.1"))
        assertEquals("http [::1] 8080 192.0.2.1 0", response.body.decodeToString())
    }

    @Test
    fun overlappingCallsKeepTheirOwnRequestState() = runTest {
        val ready = CompletableDeferred<Unit>()
        val engine = start {
            routing {
                get("/{id}") {
                    val id = call.parameters["id"]!!
                    if (id == "first") { ready.complete(Unit); delay(50) } else ready.await()
                    call.respondText("$id:${call.request.headers["x-id"]}")
                }
            }
        }
        coroutineScope {
            val first = async { engine.handle(WorkersHttpRequest("GET", "https://example.com/first", listOf("x-id" to "1"))) }
            val second = async { engine.handle(WorkersHttpRequest("GET", "https://example.com/second", listOf("x-id" to "2"))) }
            assertEquals("first:1", first.await().body.decodeToString())
            assertEquals("second:2", second.await().body.decodeToString())
        }
    }

    @Test
    fun callChildrenAreCancelledWithoutDelayingResponse() = runTest {
        val child = CompletableDeferred<Job>()
        val engine = start {
            routing { get("/") { child.complete(call.launch { awaitCancellation() }); call.respondText("done") } }
        }
        assertEquals("done", engine.handle(request()).body.decodeToString())
        assertTrue(child.await().isCancelled)
    }

    @Test
    fun alreadyCancelledCallerDoesNotHang() = runTest {
        val engine = start { routing { get("/") { call.respondText("ok") } } }
        val caller = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            cancel()
            engine.handle(request())
        }
        caller.join()
        assertTrue(caller.isCancelled)
    }

    private fun request(path: String = "/") = WorkersHttpRequest("GET", "https://example.com$path")
}
