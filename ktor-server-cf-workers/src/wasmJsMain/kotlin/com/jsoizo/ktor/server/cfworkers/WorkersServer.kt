package com.jsoizo.ktor.server.cfworkers

import io.ktor.events.Events
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationEnvironment
import io.ktor.server.application.ApplicationModulesLoaded
import io.ktor.server.application.ApplicationStarted
import io.ktor.server.application.ApplicationStarting
import io.ktor.server.application.serverConfig
import io.ktor.server.config.ApplicationConfig
import io.ktor.server.config.MapApplicationConfig
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.util.logging.KtorSimpleLogger
import io.ktor.util.logging.Logger
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** A Ktor application with Workers-compatible startup and explicit shutdown. */
public class WorkersServer internal constructor(
    private val server: EmbeddedServer<WorkersApplicationEngine, WorkersApplicationEngine.Configuration>,
) {
    public val engine: WorkersApplicationEngine get() = server.engine
    public val application: Application get() = server.application

    /** For tests or an explicitly managed host; Workers provides no process shutdown signal. */
    public suspend fun stop() { server.stopSuspend() }
}

/**
 * Start inside a fetch handler. Unlike EmbeddedServer.startSuspend, this never loads config files or
 * registers Node process signal handlers. Keep the result in the isolate and reuse it across calls.
 */
public suspend fun workersServer(
    config: ApplicationConfig = MapApplicationConfig(),
    logger: Logger = KtorSimpleLogger("ktor-workers"),
    configure: WorkersApplicationEngine.Configuration.() -> Unit = {},
    module: suspend Application.() -> Unit,
): WorkersServer {
    // The default ApplicationEnvironmentBuilder loads config from the filesystem on Wasm/Node.
    val environment = object : ApplicationEnvironment {
        override val config: ApplicationConfig = config
        override val log: Logger = logger
        @Suppress("OVERRIDE_DEPRECATION")
        override val monitor: Events = Events()
    }
    val server = embeddedServer(CloudflareWorkers, serverConfig(environment) {
        developmentMode = false
        watchPaths = emptyList()
    }, configure)
    try {
        server.monitor.raise(ApplicationStarting, server.application)
        server.application.module()
        server.monitor.raise(ApplicationModulesLoaded, server.application)
        server.engine.start(wait = false)
        server.monitor.raise(ApplicationStarted, server.application)
        return WorkersServer(server)
    } catch (error: Throwable) {
        withContext(NonCancellable) { server.stopSuspend() }
        throw error
    }
}
