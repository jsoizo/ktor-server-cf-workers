package com.jsoizo.ktor.server.cfworkers

import io.ktor.server.application.Application
import io.ktor.server.engine.BaseApplicationCall
import kotlin.coroutines.CoroutineContext

internal class WorkersApplicationCall(
    application: Application,
    workersRequest: WorkersHttpRequest,
    context: WorkersCallContext?,
    maxResponseBodyBytes: Int,
    override val coroutineContext: CoroutineContext,
) : BaseApplicationCall(application) {
    override val request: WorkersApplicationRequest = WorkersApplicationRequest(this, workersRequest)
    override val response: WorkersApplicationResponse = WorkersApplicationResponse(this, maxResponseBodyBytes)

    init {
        putResponseAttribute()
        if (context != null) attributes.put(WorkersCallContextKey, context)
    }
}
