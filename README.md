# ktor-server-cf-workers

Cloudflare Workers の fetch handler から Ktor アプリを動かす実験です。アプリとカスタム `ApplicationEngine` を **Kotlin/Wasm (`wasmJs`)** にコンパイルし、Workers の Request / Response に接続します。Containers は使いません。

Kotlin/Native の実行ファイルは Workers 単体では起動できないため、許可された代替案の Wasm を採用しました。CIO は TCP の待ち受けを使うので、今回はソケットを開かないエンジンを実装しています。構造は [ktor-server-lambda](../ktor-server-lambda) を参考にしました。

## ローカルで試す

JDK 17 以上と、TypeScript の型を除去して実行できる Node.js 22.18 以上が必要です。動作確認には JDK 25 / Node.js 25.2.1 を使いました。

```sh
npm ci
npm --prefix samples/hello ci
npm test
```

Wasm 上のユニットテスト、ローダー変換のテスト、Miniflare / workerd での HTTP テストを実行します。Cloudflare の認証やクラウドリソースは不要です。`npm run build` で `samples/hello/build/worker/` にデプロイ可能な生成物ができます。

## アプリの実装

[サンプル](samples/hello/src/wasmJsMain/kotlin/Main.kt) に起動と fetch の入口があります。

- `workersServer { routing { … } }` でアプリを起動し、isolate 内で再利用します。設定は `ApplicationConfig` を直接渡します。
- `engine.fetch(request, env, ctx)` が `Promise<Response>` を返します。Ktor の `receive` / `respond` / routing が使えます。
- `call.workers` で元の Request、binding、ExecutionContext にアクセスできます。`waitUntil` と `passThroughOnException` も呼べます。

起動は初回 fetch の中で行います。サンプルの `Dispatchers.Unconfined` を維持してください。共有 `Dispatchers.Default` を使うと、Workers の並行リクエストが応答不能としてキャンセルされるケースを Miniflare で確認しました。

## Cloudflare で試す

[samples/hello/cloudflare.config.ts](samples/hello/cloudflare.config.ts) に Worker 名、互換日付、入口、binding を宣言しています。[wrangler.config.ts](samples/hello/wrangler.config.ts) にビルド手順があります。cf CLI / Wrangler はバージョンを固定し、lockfile をコミットしています。

```sh
cd samples/hello
npm exec -- cf auth login
npm exec -- cf deploy --dry-run
npm run deploy
```

今回作成した Worker と検証結果は [.work/verification.md](.work/verification.md) に記録しています。不要になったら `cf workers delete ktor-server-cf-workers-experiment` で削除できます。

初回作成前は `cf workers scripts search --name ktor-server-cf-workers-experiment` で同名 Worker がないことを確認してください。別の環境では構成内の名前を変更してください。既存の Worker と同名ならデプロイで更新されます。

実環境の確認は URL を明示して実行します。

```sh
node integration-test/cloudflare-smoke.mjs https://<worker>.workers.dev
```

## 実験の範囲

受信本文は既定 1 MiB、応答本文は既定 8 MiB までバッファリングします。`workersServer(configure = { … })` の `maxRequestBodyBytes` / `maxResponseBodyBytes` で変更できます。バイナリ、複数の Cookie、HEAD、204 / 205 / 304、404 / 500、channel writer と並行リクエストを検証しています。

WebSocket、SSE、レスポンスのストリーミング、Node 互換モードは対象外です。コンパイラの生成ローダーを変換するため、Kotlin の更新時には変換処理と実行テストの確認が必要です。本番用ライブラリとしての互換性や負荷耐性は保証していません。

詳細は [.work/spec.md](.work/spec.md)、[方式の比較](.work/approaches.md)、[検証結果](.work/verification.md) にあります。
