package com.jsoizo.ktor.server.cfworkers

import io.ktor.events.Events
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationEnvironment
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.BaseApplicationEngine
import io.ktor.server.engine.EngineConnectorConfig
import io.ktor.server.engine.defaultEnginePipeline
import io.ktor.util.pipeline.execute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.completeWith
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext

/** Passive, socketless Ktor engine driven by the Workers fetch handler. */
public class WorkersApplicationEngine(
    environment: ApplicationEnvironment,
    monitor: Events,
    public val configuration: Configuration,
    private val applicationProvider: () -> Application,
) : BaseApplicationEngine(
    environment,
    monitor,
    developmentMode = false,
    pipeline = defaultEnginePipeline(environment.config, developmentMode = false),
) {
    public class Configuration : ApplicationEngine.Configuration() {
        /** Maximum buffered incoming body. An oversized request receives 413. */
        public var maxRequestBodyBytes: Int = 1024 * 1024

        /** Maximum buffered outgoing body. Exceeding this rejects the fetch Promise. */
        public var maxResponseBodyBytes: Int = 8 * 1024 * 1024
    }

    // Freeze limits when constructing the engine so one call cannot change another call's limits.
    internal val requestBodyLimit = configuration.maxRequestBodyBytes.also { require(it >= 0) }
    private val responseBodyLimit = configuration.maxResponseBodyBytes.also { require(it >= 0) }

    override fun start(wait: Boolean): ApplicationEngine {
        resolvedConnectorsDeferred.complete(emptyList<EngineConnectorConfig>())
        return this
    }

    override fun stop(gracePeriodMillis: Long, timeoutMillis: Long) {
        // EmbeddedServer owns the application lifecycle; this engine has no listener to stop.
    }

    internal suspend fun handle(
        request: WorkersHttpRequest,
        context: WorkersCallContext? = null,
    ): WorkersHttpResponse {
        if (request.body.size > requestBodyLimit) return payloadTooLarge()
        val caller = currentCoroutineContext()
        val callJob = SupervisorJob()
        val forwardCancellation = caller[Job]?.invokeOnCompletion { callJob.cancel() }
        val callContext = caller.minusKey(Job) + callJob + CoroutineExceptionHandler { _, error ->
            environment.log.error("Unhandled exception in a coroutine launched by a call", error)
        }
        try {
            val call = WorkersApplicationCall(applicationProvider(), request, context, responseBodyLimit, callContext)
            val executed = CompletableDeferred<Unit>()
            CoroutineScope(callContext).launch {
                // Return when the pipeline finishes, without waiting for call.launch children.
                supervisorScope { executed.completeWith(runCatching { pipeline.execute(call) }) }
            }.invokeOnCompletion { cause ->
                if (cause != null) executed.completeExceptionally(cause)
            }
            try {
                executed.await()
            } catch (error: CancellationException) {
                callJob.cancel()
                withContext(NonCancellable) { executed.join() }
                throw error
            }
            call.response.failureAfterCommit?.let { throw it }
            return call.response.toWorkersResponse()
        } finally {
            forwardCancellation?.dispose()
            callJob.cancel()
        }
    }
}

internal fun payloadTooLarge(): WorkersHttpResponse = WorkersHttpResponse(
    status = 413,
    headers = listOf("Content-Type" to "text/plain; charset=UTF-8"),
    body = "Payload Too Large".encodeToByteArray(),
)
