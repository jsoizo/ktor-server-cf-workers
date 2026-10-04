# 既存エンジンと Runtime API の比較

2026-10-05。Ktor 3.6.0 の公開ソースと Cloudflare の Runtime API を確認した。

| 方式 | Ktor で再利用できるもの | Workers との接続 | 判断 |
| --- | --- | --- | --- |
| Kotlin/Native + 自作 ApplicationEngine | Native の server-core とルーティング | 実行ファイルを起動する API がない | Workers 単体では採用できない |
| Wasm + CIO | CIO の HTTP パーサーとエンジン | TCP bind / accept が必要 | Workers の net.Server 非対応により、そのまま使えない |
| Wasm + TestApplicationEngine | ソケットなしのテストエンジン | テスト用 HTTP クライアントを経由するアダプターが必要 | 実験は可能だが、テスト用途の例外処理・ライフサイクルまで依存する |
| Wasm + 自作 ApplicationEngine | BaseApplicationEngine、Ktor の標準パイプライン、routing / plugin | fetch の Request / Response を直接変換 | 今回の実装方式 |

`node:http.createServer` を Workers で使えることと、TCP の待ち受けができることは別。Workers の `httpServerHandler` はポート番号をルーティングキーとして Node HTTP インターフェースに接続する。CIO の web 実装は `node:net.createServer()` と `listen()` を呼び、TCP 接続から HTTP を解析するため、このインターフェースには直接接続できない。

カスタムエンジンでも routing / receive / respond を再実装する必要はない。Workers の Request を BaseApplicationRequest に渡し、BaseApplicationResponse で本文を集める。受信イベントごとに Ktor パイプラインを一度実行する部分は Lambda 版と同じ構造になる。違いは JSON / base64 のイベントコーデックと Lambda Runtime API のポーリングが不要なこと。

## 調査資料

- [Workers net](https://developers.cloudflare.com/workers/runtime-apis/nodejs/net/): net.Server は非対応。
- [Workers http](https://developers.cloudflare.com/workers/runtime-apis/nodejs/http/): Node HTTP の listen のポートはルーティングキー。
- [Ktor network 3.6.0 sources](https://repo.maven.apache.org/maven2/io/ktor/ktor-network/3.6.0/ktor-network-3.6.0-sources.jar): `webMain/io/ktor/network/sockets/SocketEngine.tcp.web.kt` の `nodeNet.createServer` と `server.listen`。
- [Ktor CIO 3.6.0 sources](https://repo.maven.apache.org/maven2/io/ktor/ktor-server-cio/3.6.0/ktor-server-cio-3.6.0-sources.jar): `commonMain/io/ktor/server/cio/backend/HttpServer.kt` の bind / accept。
- [Ktor test-host 3.6.0 sources](https://repo.maven.apache.org/maven2/io/ktor/ktor-server-test-host/3.6.0/ktor-server-test-host-3.6.0-sources.jar): TestApplicationEngine の内部 handleRequest とテスト用エラー処理。
