@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class, kotlin.js.ExperimentalJsExport::class)

import com.jsoizo.ktor.server.cfworkers.CloudflareWorkers
import com.jsoizo.ktor.server.cfworkers.fetch
import com.jsoizo.ktor.server.cfworkers.workers
import io.ktor.http.ContentType
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.receive
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlin.js.JsAny
import kotlin.js.JsExport
import kotlin.js.Promise
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.await
import kotlinx.coroutines.promise

// Initialize inside the first fetch context, where application modules may use Runtime APIs.
private val server by lazy {
    CoroutineScope(Dispatchers.Default).async {
    embeddedServer(CloudflareWorkers) {
        routing {
            get("/") { call.respondText("Hello from Ktor/Wasm on Workers!") }
            get("/hello/{name}") {
                call.respondText("Hello, ${call.parameters["name"]}!")
            }
            post("/echo") {
                call.respondBytes(call.receive<ByteArray>(), ContentType.Application.OctetStream)
            }
            get("/binding") {
                val configured = call.workers.binding("GREETING") != null
                call.respondText("GREETING configured: $configured")
            }
        }
    }.apply { startSuspend(wait = false) }
    }
}

@JsExport
fun fetch(request: JsAny, env: JsAny, ctx: JsAny): Promise<JsAny> = CoroutineScope(Dispatchers.Default).promise {
    server.await().engine.fetch(request, env, ctx).await()
}

fun main() = Unit
