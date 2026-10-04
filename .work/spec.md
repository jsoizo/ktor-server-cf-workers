# Workers / Kotlin Native 実験仕様（方針見直し中）

## 最新の制約

ユーザーの指定により Kotlin/Native を必須とする。以下の Kotlin/JS 案は撤回し、実装しない。

Workers は V8 isolate 上の実行環境であり、Linux の実行ファイルを起動するホストではない。Kotlin/Native の公式ターゲットにも Workers 向けのターゲットはない。Wasm を扱えることは Kotlin/Native バイナリを実行できることを意味しない。

Native を維持する代案は、Cloudflare Containers 内で Linux 向け Native バイナリとして Ktor CIO サーバを起動し、Worker から転送する構成。この場合、アプリケーションは Workers isolate 内ではなく Container 内で動く。ユーザーにこの範囲の変更を確認中。回答前に Containers 前提の実装は行わない。

参考:
- https://kotlinlang.org/docs/native-target-support.html
- https://developers.cloudflare.com/workers/reference/how-workers-works/
- https://developers.cloudflare.com/containers/
- https://developers.cloudflare.com/containers/get-started/

## 撤回した初期案

2026-10-05 時点。Lambda 実装の「受信イベントごとに Ktor パイプラインを実行する」構造を採用する。Workers はプロセス起動型の環境ではないため、Kotlin/Native の ELF バイナリを配置する方式は採用しない。「ネイティブな HTTP」は Workers の Request / Response を直接扱う意味で実現する。

Ktor 3.6.0 の Maven メタデータには JS と wasmJs の server-core が存在する。最初の実装は Kotlin/JS の ES modules とし、JVM、Node HTTP サーバ、待ち受けソケットを使わず Workers の fetch ハンドラから呼び出す。wasmJs は別途、生成されるローダーと静的 Wasm import の統合を確認する必要があるため、この実験では未実装とする。

## API と動作

- `CloudflareWorkers` は Ktor の ApplicationEngineFactory。既存の routing / receive / respond / プラグインを使う。
- `WorkersApplicationEngine.fetch(request, env, ctx)` は Promise<Response> を返す。
- Application は isolate 内で再利用し、リクエスト・レスポンス・env・ctx は呼び出しごとに保持する。グローバルに現在の呼び出しを置かない。
- `call.workers` から生の Request、env、ctx にアクセスできる。背景処理は明示的に ctx.waitUntil に登録する。
- Request body はバイナリとして読み込む。上限は既定 1 MiB。Content-Length だけには頼らずストリームを数えて超過時に 413 を返す。
- Response body はメモリに集める。テキスト・バイナリ・ReadChannelContent・WriteChannelContent に対応する。真のストリーミング、WebSocket、SSE は対象外。
- URL のパス・クエリを保ち、ヘッダーは Ktor Headers に変換する。レスポンスの Set-Cookie は append して複数保持する。
- HEAD および 204 / 205 / 304 のレスポンスは null body にする。
- 通常のアプリ例外は Ktor の例外処理に任せる。commit 後の失敗は Promise の reject とし、切れた本文を正常なレスポンスとして返さない。
- call.launch の子処理はレスポンス完成後にキャンセルする。waitUntil 用 Promise はこのスコープから独立して作ること。

## 検証

Gradle でライブラリとサンプルをコンパイルする。Wrangler / workerd のローカル実行で GET、POST バイナリ、404、500、HEAD、Cookie、並行呼び出しを確認する。クラウドへのデプロイと npm / Maven 公開は実施しない。

## 根拠

- https://developers.cloudflare.com/workers/runtime-apis/handlers/fetch/ : Module Worker は fetch から Response を返す。
- https://developers.cloudflare.com/workers/runtime-apis/webassembly/ : Wasm は利用可能だがスレッドは使えず、WASI は実験的。
- https://developers.cloudflare.com/workers/platform/limits/ : isolate メモリは 128 MB。本文を無制限に集める実装は避ける。
- https://kotlinlang.org/docs/wasm-configuration.html : wasmJs は WasmGC と例外処理のランタイム対応が必要。
- https://repo.maven.apache.org/maven2/io/ktor/ktor-server-core/3.6.0/ktor-server-core-3.6.0.module

## 制約

コンセプト実装であり、本番向けのメモリ管理、リクエスト切断通知、CF 固有 binding の型付きラッパー、デプロイ検証は含めない。受信上限だけでは複数同時リクエストや大きなレスポンスの合計メモリ使用量は制限できない。
