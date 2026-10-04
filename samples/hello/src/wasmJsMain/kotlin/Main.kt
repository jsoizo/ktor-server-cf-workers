@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class, kotlin.js.ExperimentalJsExport::class)

import com.jsoizo.ktor.server.cfworkers.workersServer
import com.jsoizo.ktor.server.cfworkers.fetch
import com.jsoizo.ktor.server.cfworkers.workers
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytesWriter
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.head
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlin.js.JsAny
import kotlin.js.JsExport
import kotlin.js.Promise
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.await
import kotlinx.coroutines.promise

// Initialize inside the first fetch context, where application modules may use Runtime APIs.
private val server by lazy {
    CoroutineScope(Dispatchers.Unconfined).async {
        workersServer {
            routing {
                get("/") { call.respondText("Hello from Ktor/Wasm on Workers!") }
                head("/") { call.respondText("Hello from Ktor/Wasm on Workers!") }
                get("/hello/{name}") {
                    call.respondText("Hello, ${call.parameters["name"]}!")
                }
                post("/echo") {
                    call.respondBytes(call.receive<ByteArray>(), ContentType.Application.OctetStream)
                }
                get("/cookies") {
                    call.response.cookies.append("a", "1")
                    call.response.cookies.append("b", "2")
                    call.respondText("cookies")
                }
                get("/empty/{status}") {
                    val status = call.parameters["status"]?.toIntOrNull()
                    if (status in listOf(204, 205, 304)) call.respond(HttpStatusCode.fromValue(status!!))
                    else call.respond(HttpStatusCode.BadRequest)
                }
                get("/error") { error("sample application failure") }
                get("/writer") {
                    call.respondBytesWriter(ContentType.Application.OctetStream) {
                        repeat(256) { writeFully(ByteArray(8192) { 42 }) }
                    }
                }
                get("/slow/{id}") {
                    delay(20)
                    call.respondText(call.parameters["id"]!!)
                }
                get("/query") { call.respondText(call.request.queryParameters.getAll("q").orEmpty().joinToString("|")) }
                get("/binding") {
                    val configured = call.workers.binding("GREETING") != null
                    call.respondText("GREETING configured: $configured")
                }
            }
        }
    }
}

@JsExport
fun fetch(request: JsAny, env: JsAny, ctx: JsAny): Promise<JsAny> = CoroutineScope(Dispatchers.Unconfined).promise {
    server.await().engine.fetch(request, env, ctx).await()
}

fun main() = Unit
