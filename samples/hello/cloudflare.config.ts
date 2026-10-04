import { bindings, defineConfig } from "cf/config";

export default defineConfig({
    worker: {
        name: "ktor-server-cf-workers-experiment",
        compatibilityDate: "2026-07-01",
        entrypoint: "build/worker/worker.mjs",
        workersDev: true,
        previewUrls: false,
        env: {
            GREETING: bindings.text("hello"),
        },
    },
});
