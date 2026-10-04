@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package com.jsoizo.ktor.server.cfworkers

import io.ktor.server.application.ApplicationCall
import io.ktor.util.AttributeKey
import kotlin.js.JsAny
import kotlin.js.Promise

/** Runtime objects belong to one request and are never stored as a global current context. */
public class WorkersCallContext(
    public val request: JsAny,
    public val env: JsAny,
    public val executionContext: JsAny,
) {
    /** Register an independent Promise; call.launch children are cancelled after the response. */
    public fun <T : JsAny?> waitUntil(promise: Promise<T>) {
        registerWaitUntil(executionContext, promise)
    }

    public fun passThroughOnException() { passThrough(executionContext) }

    /** Raw bindings, such as KV or D1. Cast to a matching external interface before calling them. */
    public fun binding(name: String): JsAny? = getBinding(env, name)
}

internal val WorkersCallContextKey = AttributeKey<WorkersCallContext>("WorkersCallContext")

public val ApplicationCall.workers: WorkersCallContext
    get() = attributes[WorkersCallContextKey]

public val ApplicationCall.workersOrNull: WorkersCallContext?
    get() = attributes.getOrNull(WorkersCallContextKey)

@JsFun("(ctx, promise) => ctx.waitUntil(promise)")
private external fun registerWaitUntil(ctx: JsAny, promise: JsAny)

@JsFun("ctx => ctx.passThroughOnException()")
private external fun passThrough(ctx: JsAny)

@JsFun("(env, name) => env[name] ?? null")
private external fun getBinding(env: JsAny, name: String): JsAny?
