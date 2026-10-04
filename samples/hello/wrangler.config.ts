import { defineWranglerConfig } from "wrangler/experimental-config";

export default defineWranglerConfig({
	build: {
		command: "../../gradlew -p ../.. :hello:prepareWorker",
	},
	types: {
		generate: false,
	},
});
