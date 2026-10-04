@file:OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)

plugins { kotlin("multiplatform") }
kotlin {
    wasmJs {
        outputModuleName = "hello"
        nodejs()
        binaries.executable()
    }
    sourceSets {
        wasmJsMain.dependencies { implementation(project(":ktor-server-cf-workers")) }
    }
}

tasks.register<Exec>("prepareWorker") {
    group = "distribution"
    description = "Packages the Wasm application with a static-import loader for Cloudflare Workers."
    dependsOn("wasmJsProductionExecutableCompileSync")
    val input = layout.buildDirectory.dir("compileSync/wasmJs/main/productionExecutable/kotlin")
    val output = layout.buildDirectory.dir("worker")
    inputs.dir(input)
    inputs.file(rootProject.file("tools/prepare-worker.mjs"))
    outputs.dir(output)
    commandLine("node", rootProject.file("tools/prepare-worker.mjs"), input.get().asFile, output.get().asFile, "hello")
}
