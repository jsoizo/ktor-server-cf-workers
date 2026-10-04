# Cloudflare Workers 向け Ktor エンジンの実験仕様

2026-10-05。ユーザー指定により、Kotlin/Native を先に検討し、Workers 単体で実行できない場合は Kotlin/Wasm を採用する。Containers は使わない。初期コミットの Kotlin/JS 案は撤回した。

## 実行方式

Workers は V8 isolate で動き、Kotlin/Native が生成する Linux / macOS 向け実行ファイルを起動する API は公開されていない。Kotlin/Native の公式ターゲットにも Workers は含まれない。ApplicationEngine を自作しても、バイナリを実行する経路は増えないため、Native 方式の実装は見送る。

代わりに Kotlin `wasmJs` を使う。Ktor 3.6.0 の server-core は wasmJs を公開している。アプリ、ルーティング、カスタムエンジンは Wasm にコンパイルし、Workers の Request / Response / ExecutionContext には Kotlin/Wasm の JS interop で接続する。Kotlin/JS ターゲット、Node HTTP サーバ、JVM、Containers は使わない。Node はビルドツールとローカルテストの実行に使う。デプロイした Worker は Node 互換モードを使わない。

Workers ではバイト列からの Wasm コンパイルを実行時に行えない。ビルド時に Kotlin の生成ローダーを Workers 用に変換し、静的 import した WebAssembly.Module を `WebAssembly.instantiate(module, imports)` に渡す。コンパイラの生成物の形が想定と異なる場合はビルドを失敗させる。Node / browser 用のローダーをそのままデプロイしない。

## ライブラリ API

- `workersServer(config, configure, module)`: ファイルからの設定読み込みや Node の終了フックを使わず、Application を起動する。Ktor のライフサイクルイベントを通知する。
- `CloudflareWorkers`: Ktor の ApplicationEngineFactory。
- `WorkersApplicationEngine.handle(request)`: HTTP モデルを受け取り、Ktor を一度実行してモデルを返す suspend 関数。Lambda 版の BaseApplicationEngine / BaseApplicationCall / Request / Response の構造を参考にする。
- `WorkersApplicationEngine.fetch(request, env, ctx)`: Runtime APIs のオブジェクトを受け取り、Promise<Response> を返す Wasm 専用アダプター。
- `call.workers`: その呼び出しの Request、env、ctx にアクセスする。`waitUntil` と `passThroughOnException` を明示的に呼べる。CF binding 全種類の型付きラッパーは作らない。
- サーバの Application は isolate 内で再利用する。現在の Request / env / ctx をグローバル変数に置かない。初回 fetch の中でサーバを初期化し、グローバル初期化中の I/O を避ける。

起動と fetch の Promise は `Dispatchers.Unconfined` で開始する。Workers では共有 `Dispatchers.Default` が複数リクエストの処理をまとめて進めると、最後のリクエストが応答不能としてキャンセルされた。Miniflare の並行リクエストで再発を確認する。アプリが明示的に Default へ切り替える場合の動作は保証しない。

## HTTP の扱い

- URL の percent-encoded path と query を保持する。query / Cookie は Ktor の標準 API で読める。
- 本文は bytes で扱い、base64 や JSON イベントへの変換を挟まない。
- Request body は ReadableStream を読み、実測で既定 1 MiB に制限する。Content-Length だけには頼らない。超過時は 413。
- Response body はバッファリングし、既定 8 MiB に制限する。ByteArrayContent / ReadChannelContent / WriteChannelContent / NoContent を扱う。channel writer と reader は並行に動かし、大きな本文で詰まらないようにする。
- Header は名前の大小文字を区別しない。Set-Cookie は複数の値を保持して Response Headers に append する。
- HEAD と 204 / 205 / 304 は本文を返さない。HTTP の hop-by-hop header は Workers に渡さない。
- 接続情報は URL と CF-Connecting-IP から取得する。元のクライアントの HTTP バージョン・ポートは不明として扱う。X-Forwarded-* を無条件には信頼しない。
- 404 とアプリ例外は Ktor の標準エンジンパイプラインで処理する。開発モードのスタックトレースページは無効化する。commit 後の本文生成失敗は例外として呼び出し元へ返す。
- call.launch の子処理はレスポンス完成時にキャンセルする。背景処理は独立した Promise を作って waitUntil に登録する。自動で waitUntil に移すことはしない。

## 検証と完了条件

ライブラリとサンプルの wasmJs コンパイル、Wasm 上のユニットテスト、Workers 用のローダー変換を確認する。テストは HTTP の入出力、バイナリ、Cookie、HEAD、404 / 500、channel、本文上限、呼び出しの分離とキャンセルを対象とする。追加指示により、Miniflare / workerd で生成物を実行し、成功したら cf CLI で実際の Cloudflare にデプロイして HTTP を確認する。リソースの構成は `samples/hello/cloudflare.config.ts` に残す。既存の同名 Worker を上書きしない。作業の区切りごとにコミットする。

## 対象外と制約

WebSocket / ProtocolUpgrade、SSE、レスポンスの真のストリーミング、Durable Objects の RPC サーバ、Node 互換モードは対象外。本文上限は isolate 全体の 128 MB を保証するものではない。複数同時呼び出し、Wasm と JS 間のコピー、アプリ独自のメモリ使用量は別途考慮が必要。Kotlin/Wasm の WasmGC・例外処理と Workers の互換性、配布サイズ、起動時間は実環境での追加確認事項とする。

## 根拠

- [Runtime APIs](https://developers.cloudflare.com/workers/runtime-apis/): Request / Response / Streams と Wasm 連携。
- [Fetch handler](https://developers.cloudflare.com/workers/runtime-apis/handlers/fetch/): Module Worker の入口と env / ctx。
- [Wasm](https://developers.cloudflare.com/workers/runtime-apis/webassembly/): 事前コンパイルしたモジュールのみ、スレッドなし、WASI は実験的。
- [Wasm in JavaScript](https://developers.cloudflare.com/workers/runtime-apis/webassembly/javascript/): `.wasm` を静的 import して instantiate。
- [Limits](https://developers.cloudflare.com/workers/platform/limits/): isolate メモリ上限。
- [Kotlin/Native targets](https://kotlinlang.org/docs/native-target-support.html): Native が生成する実行ファイルの対象。
- [Kotlin/Wasm configuration](https://kotlinlang.org/docs/wasm-configuration.html): WasmGC、例外処理、生成される ES module。
- [Kotlin/Wasm JS interop](https://kotlinlang.org/docs/wasm-js-interop.html): external 宣言と JsAny。
- [Ktor 3.6.0 metadata](https://repo.maven.apache.org/maven2/io/ktor/ktor-server-core/3.6.0/ktor-server-core-3.6.0.module): wasmJs の server-core。
- 参照実装: `/Users/jun/Projects/jun/ktor-server-lambda`。
