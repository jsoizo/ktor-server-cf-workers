package com.jsoizo.ktor.server.cfworkers

import io.ktor.events.Events
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationEnvironment
import io.ktor.server.engine.ApplicationEngineFactory

/** Passive factory: runs no invocation loop; the caller drives [WorkersApplicationEngine.handle]. */
public object CloudflareWorkers : ApplicationEngineFactory<WorkersApplicationEngine, WorkersApplicationEngine.Configuration> {
    override fun configuration(configure: WorkersApplicationEngine.Configuration.() -> Unit): WorkersApplicationEngine.Configuration =
        WorkersApplicationEngine.Configuration().apply(configure)

    override fun create(
        environment: ApplicationEnvironment,
        monitor: Events,
        developmentMode: Boolean,
        configuration: WorkersApplicationEngine.Configuration,
        applicationProvider: () -> Application,
    ): WorkersApplicationEngine = WorkersApplicationEngine(environment, monitor, configuration, applicationProvider)
}
