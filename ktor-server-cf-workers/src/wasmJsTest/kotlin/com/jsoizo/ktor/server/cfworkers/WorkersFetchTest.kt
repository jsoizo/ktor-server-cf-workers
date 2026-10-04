@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package com.jsoizo.ktor.server.cfworkers

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.head
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.async
import kotlinx.coroutines.await
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlin.js.JsAny
import kotlin.js.JsString
import kotlin.js.Promise
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue

class WorkersFetchTest {
    private var server: WorkersServer? = null

    @AfterTest
    fun tearDown() = runTest { server?.stop() }

    private suspend fun start(
        configure: WorkersApplicationEngine.Configuration.() -> Unit = {},
        module: Application.() -> Unit,
    ) = workersServer(configure = configure, module = module)
        .also { server = it }.engine

    @Test
    fun runtimeRequestAndResponseKeepBinaryBytes() = runTest {
        val engine = start {
            routing { post("/") { call.respondBytes(call.receive<ByteArray>()) } }
        }
        val request = binaryRequest()
        val response = engine.fetch(request, env("one"), context()).await()
        assertEquals(200, status(response))
        val bytes = responseBytes(response).await()
        assertContentEquals(byteArrayOf(0, 1, 127, -128, -1), ByteArray(bytesLength(bytes)) { byteValue(bytes, it).toByte() })
    }

    @Test
    fun readsRuntimeHeadersQueryCookiesAndConnectingIp() = runTest {
        val engine = start {
            routing {
                get("/") {
                    call.respondText("${call.request.headers["X-ID"]}:${call.request.queryParameters["q"]}:${call.request.cookies["a"]}:${call.request.local.remoteAddress}")
                }
            }
        }
        val response = engine.fetch(headerRequest(), env("one"), context()).await()
        assertEquals("7:a b:8:192.0.2.1", responseText(response).await().toString())
    }

    @Test
    fun unknownRouteReturnsReal404Response() = runTest {
        val engine = start { routing { get("/") { call.respondText("ok") } } }
        assertEquals(404, status(engine.fetch(request("GET", "/missing"), env("one"), context()).await()))
    }

    @Test
    fun appFailureReturnsReal500Response() = runTest {
        val engine = start { routing { get("/") { error("boom") } } }
        assertEquals(500, status(engine.fetch(request(), env("one"), context()).await()))
    }

    @Test
    fun setCookieValuesSurviveResponseConversion() = runTest {
        val engine = start {
            routing {
                get("/") {
                    call.response.cookies.append("a", "1")
                    call.response.cookies.append("b", "2")
                    call.respond(HttpStatusCode.NoContent)
                }
            }
        }
        val response = engine.fetch(request(), env("one"), context()).await()
        assertEquals(2, cookieCount(response))
        assertTrue(hasNullBody(response))
    }

    @Test
    fun headReturnsNullBodyWithContentLength() = runTest {
        val engine = start { routing { head("/") { call.respondText("hello") } } }
        val response = engine.fetch(request("HEAD"), env("one"), context()).await()
        assertTrue(hasNullBody(response))
        assertEquals("5", responseHeader(response, "Content-Length"))
    }

    @Test
    fun bodylessStatusesAreAcceptedByResponseConstructor() = runTest {
        for (code in listOf(204, 205, 304)) {
            val response = encodeResponse(WorkersHttpResponse(code, emptyList(), ByteArray(1)))
            assertEquals(code, status(response))
            assertTrue(hasNullBody(response))
        }
    }

    @Test
    fun countsStreamingBodyWithoutContentLengthAndCancelsOnOverflow() = runTest {
        var invoked = false
        val engine = start(configure = { maxRequestBodyBytes = 3 }) {
            routing { post("/") { invoked = true; call.respondText("ok") } }
        }
        val incoming = streamRequest(4)
        val response = engine.fetch(incoming, env("one"), context()).await()
        assertEquals(413, status(response))
        assertTrue(!invoked)
        assertTrue(streamCancelled(incoming))
    }

    @Test
    fun acceptsStreamingBodyAtExactLimit() = runTest {
        val engine = start(configure = { maxRequestBodyBytes = 3 }) {
            routing { post("/") { call.respondBytes(call.receive<ByteArray>()) } }
        }
        val response = engine.fetch(streamRequest(3), env("one"), context()).await()
        assertEquals(200, status(response))
        assertEquals(3, bytesLength(responseBytes(response).await()))
    }

    @Test
    fun streamReadFailureRejectsFetch() = runTest {
        val engine = start { routing { post("/") { call.respondText("unreachable") } } }
        assertFails { engine.fetch(failingRequest(), env("one"), context()).await() }
    }

    @Test
    fun exposesBindingsAndExecutionContextForTheCurrentCall() = runTest {
        val work = resolvedPromise()
        val ctx = context()
        val originalRequest = request()
        val engine = start {
            routing {
                get("/") {
                    assertTrue(call.workers.request === originalRequest)
                    assertEquals("value", call.workers.binding("VALUE").toString())
                    assertEquals(null, call.workers.binding("MISSING"))
                    call.workers.waitUntil(work)
                    call.workers.passThroughOnException()
                    call.respondText("ok")
                }
            }
        }
        assertEquals(200, status(engine.fetch(originalRequest, env("value"), ctx).await()))
        assertEquals(1, promiseCount(ctx))
        assertTrue(passThroughEnabled(ctx))
        assertTrue(registeredPromiseIs(ctx, work))
    }

    @Test
    fun concurrentFetchCallsKeepDifferentBindings() = runTest {
        val engine = start {
            routing {
                get("/") {
                    val value = call.workers.binding("VALUE").toString()
                    delay(10)
                    call.respondText("$value:${call.workers.binding("VALUE")}")
                }
            }
        }
        coroutineScope {
            val one = async { engine.fetch(request(), env("one"), context()).await() }
            val two = async { engine.fetch(request(), env("two"), context()).await() }
            assertEquals("one:one", responseText(one.await()).await().toString())
            assertEquals("two:two", responseText(two.await()).await().toString())
        }
    }
}

@JsFun("(method, path) => new Request('https://example.com' + path, { method })")
private external fun runtimeRequest(method: String, path: String): JsAny

private fun request(method: String = "GET", path: String = "/"): JsAny = runtimeRequest(method, path)
@JsFun("() => new Request('https://example.com/', { method: 'POST', body: new Uint8Array([0, 1, 127, 128, 255]) })")
private external fun binaryRequest(): JsAny
@JsFun("() => new Request('https://example.com/?q=a%20b', { headers: { 'X-ID': '7', 'Cookie': 'a=8', 'CF-Connecting-IP': '192.0.2.1' } })")
private external fun headerRequest(): JsAny
@JsFun("""size => {
    const state = { cancelled: false };
    let sent = false;
    const body = new ReadableStream({
        pull(controller) {
            if (!sent) { sent = true; controller.enqueue(new Uint8Array(size)); }
            else controller.close();
        },
        cancel() { state.cancelled = true; }
    }, { highWaterMark: 0 });
    const request = new Request('https://example.com/', { method: 'POST', body, duplex: 'half' });
    request.testState = state;
    return request;
}""")
private external fun streamRequest(size: Int): JsAny
@JsFun("request => request.testState.cancelled")
private external fun streamCancelled(request: JsAny): Boolean
@JsFun("() => new Request('https://example.com/', { method: 'POST', body: new ReadableStream({ start(controller) { controller.error(new Error('read failure')); } }), duplex: 'half' })")
private external fun failingRequest(): JsAny
@JsFun("value => ({ VALUE: value })")
private external fun env(value: String): JsAny
@JsFun("() => ({ promises: [], passedThrough: false, waitUntil(promise) { this.promises.push(promise); }, passThroughOnException() { this.passedThrough = true; } })")
private external fun context(): JsAny
@JsFun("response => response.status")
private external fun status(response: JsAny): Int
@JsFun("response => response.text()")
private external fun responseText(response: JsAny): Promise<JsString>
@JsFun("async response => new Uint8Array(await response.arrayBuffer())")
private external fun responseBytes(response: JsAny): Promise<JsAny>
@JsFun("bytes => bytes.byteLength")
private external fun bytesLength(bytes: JsAny): Int
@JsFun("(bytes, index) => bytes[index]")
private external fun byteValue(bytes: JsAny, index: Int): Int
@JsFun("response => response.headers.getSetCookie().length")
private external fun cookieCount(response: JsAny): Int
@JsFun("response => response.body === null")
private external fun hasNullBody(response: JsAny): Boolean
@JsFun("(response, name) => response.headers.get(name)")
private external fun responseHeader(response: JsAny, name: String): String?
@JsFun("() => Promise.resolve('done')")
private external fun resolvedPromise(): Promise<JsAny>
@JsFun("ctx => ctx.promises.length")
private external fun promiseCount(ctx: JsAny): Int
@JsFun("ctx => ctx.passedThrough")
private external fun passThroughEnabled(ctx: JsAny): Boolean
@JsFun("(ctx, promise) => ctx.promises[0] === promise")
private external fun registeredPromiseIs(ctx: JsAny, promise: JsAny): Boolean
