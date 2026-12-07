# aRDP 改変作業メモ

目的: aRDP を改変し、ペン操作・多段 SSH（鍵認証）・シンプルな構成にする。
利用環境: Galaxy Tab S9+（ペン + キーボード）、折り畳みスマホ（無線キーボード + マウス）。

## ビルド環境のセットアップ（Windows）

1. `git clone -c core.symlinks=true --recurse-submodules <fork> D:\dev\aRDP`（開発者モードをオン）
2. Git Bash で `./setup-deps.sh`（事前ビルド済みライブラリの取得と下記の修正をまとめて実行）
3. Android Studio (Rabbit) で開き、Sync → `aRDP-app` を run
4. `git config core.autocrlf false`（改行コードの差分ノイズ対策）

注意: `remoteClientLib/jni/libs/deps/` は git 管理外。`download-prebuilt-dependencies.sh` を再実行すると
その中の修正は消えるため、必ず `setup-deps.sh` を使うこと。

## ビルドを通すために入れた変更

| # | 場所 | 内容 | git |
|---|---|---|---|
| 1 | `common/build.gradle`, `bVNC/build.gradle` | sqlcipher を `common/aars` の .aar（clone に含まれない）から Maven Central の `net.zetetic:android-database-sqlcipher:4.5.4@aar` に変更 | 追跡される |
| 2 | ルート `build.gradle` | Kotlin の JVM ターゲットを 21 に固定（Gradle を動かす JDK が 24 だと Java 21 と不一致になるため） | 追跡される |
| 3 | `deps/.../freeRDPCore/build.gradle` | `proguard-android.txt` → `proguard-android-optimize.txt`（AGP 9 対応） | 管理外（setup-deps.sh） |
| 4 | `deps/.../BookmarkBase.java` | パッチ 19（glyph cache）を適用。事前ビルド版 FreeRDP の Java が古く `setGlyphCache` が無かった | 管理外（setup-deps.sh） |

## 未適用のパッチ（事前ビルド版 FreeRDP に対して）

05（gfx progressive）、16（セキュリティネゴシエーション）、20（glyph cache 切替）、21（H.264 判定タイムアウト）。
いずれも `LibFreeRDP.java` のみの変更。ネイティブ（.so）との整合が取れない可能性があるため保留。
接続不具合や ANR が出たら、まずこれらを疑う。

## 無改変での動作確認で分かっている問題

- SSH 鍵: OpenSSH 新形式の ed25519 鍵を import できない（PKCS8 の ECDSA を要求される）
- 多段 SSH（踏み台経由）に未対応（見込み。ソースで要確認）
- Galaxy Tab: ペンが画面に触れる前のホバーでカーソルが動き、意図しない操作になる

## 改変の予定順

1. ペンのホバー無視（`TOOL_TYPE_STYLUS` の `ACTION_HOVER_*` を無視、接触時にカーソルを移動してクリック）+ ペンボタンで右クリック
2. SSH 層の調査 → ed25519/OpenSSH 形式対応と多段 SSH（`direct-tcpip` の連鎖）
3. 不要モジュール（bVNC / aSPICE / Opaque 等）の整理、接続設定のシンプル化
