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
