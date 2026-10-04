# 検証結果

2026-10-05。macOS arm64、JDK 25、Node.js 25.2.1 で実行した。

## 実行した確認

| コマンド | 結果 |
| --- | --- |
| `./gradlew :ktor-server-cf-workers:wasmJsNodeTest` | 29 件成功。エンジン 17 件、Runtime API アダプター 12 件 |
| `node --test tools/prepare-worker.test.mjs` | ローダー変換の 4 件成功 |
| `npm test` | 上記に加え、production Wasm のビルドと Miniflare / workerd の 11 件成功 |
| `npm run build`（samples/hello） | cf CLI から Wrangler と Gradle を呼び出して成功 |
| `npm exec -- cf deploy --dry-run`（samples/hello） | 静的 Wasm を含むアップロード生成物の作成に成功 |
| `npm exec -- cf deploy --message 'Ktor Wasm Runtime API experiment verified in Miniflare'`（samples/hello） | 新規 Worker のデプロイに成功 |
| `node integration-test/cloudflare-smoke.mjs https://ktor-server-cf-workers-experiment.jskmt.workers.dev` | 実環境の HTTP 確認に成功 |

Miniflare はモックの HTTP サーバではなく workerd で production の生成物を実行する。クラウド確認は GET、URL のデコード、複数 query、バイナリ POST、HEAD、204 / 205 / 304、複数 Cookie、404 / 500、binding、1 MiB 超過時の 413、2 MiB の channel writer、10 件の並行リクエストを含む。

クラウドの並行リクエストは同じ isolate に届く保証がない。同一 Miniflare の並行テストも通しているが、負荷試験や長時間の安定性確認はしていない。`/error` は意図的に 500 を返す検証用ルート。

## 実行時に見つかった問題と修正

1. Kotlin の生成ローダーが Node の require 初期化と `node:*` の import を含んでいた。Workers 用の変換で除去し、想定外の生成形式ではビルドを失敗させるようにした。
2. Kotlin の文字列補助モジュールが実行時に `new WebAssembly.Module(bytes)` を呼んでいた。補助 Wasm 2 個をファイルに抽出し、メイン Wasm とともに静的 import するようにした。
3. 標準 `embeddedServer` の起動で、設定ファイルの読み込みと Node プロセスの終了フックが使われた。`workersServer` で明示した ApplicationEnvironment を使い、モジュールと Ktor のライフサイクルイベントを起動するようにした。
4. 共有 `Dispatchers.Default` で 10 件の fetch を同時に実行すると、最後のリクエストが workerd に応答不能としてキャンセルされた。起動と fetch の Promise を `Dispatchers.Unconfined` で開始して解消した。この修正を Miniflare の並行テストで確認した。
5. cf CLI は sample の package.json に宣言した Wrangler のローカルインストールを要求した。npm workspace の hoist を使わず、root と sample にそれぞれ lockfile と依存関係を持たせた。

## 作成したクラウドリソース

- Worker: `ktor-server-cf-workers-experiment`
- URL: https://ktor-server-cf-workers-experiment.jskmt.workers.dev
- Version: `a47f3fbc-582a-4c5b-bcfd-fe25cc0fa33c`
- 宣言: `samples/hello/cloudflare.config.ts`
- binding: `GREETING` の文字列のみ。KV、R2、D1、Durable Objects、Containers は作成していない。
- CLI の報告値: upload 2240.38 KiB、gzip 613.23 KiB、Worker startup 7 ms。継続的な性能を表す値ではない。

作成前に `cf workers scripts search --name ktor-server-cf-workers-experiment` が空の配列を返すことを確認した。ユーザーが後で触れるよう、Worker は残している。再デプロイは同じ構成で `npm run deploy`。不要になったら以下で削除できる（今回この削除は実行していない）。

```sh
cd samples/hello
npm exec -- cf workers delete ktor-server-cf-workers-experiment
```

## 残る制約

Native の実行はできない。Wasm + Runtime APIs での動作を確認した。HTTP 本文はバッファリングし、ストリーミング、WebSocket、SSE は未対応。Ktor のすべての plugin、アプリからの明示的な dispatcher 変更、アプリ独自のファイル・Node API 使用は検証対象外。Kotlin、Ktor、cf、Miniflare の更新時には同じ確認をやり直す必要がある。
