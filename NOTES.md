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

## 改変ログ

### ペンのホバーでカーソルが動く問題（`TouchInputHandlerGeneric.handleMouseActions`）
- 原因: 画面に触れる前の `ACTION_HOVER_MOVE`（ツール種別 `TOOL_TYPE_STYLUS`）が、そのままリモートのポインタ移動として処理されていた。
  指（`TOOL_TYPE_FINGER`）のホバーは `RemoteClientsInputListener.onGenericMotionEvent` で除外済みだったが、ペンは除外されていなかった。
- 変更: ペンのホバーで側面ボタンが押されていない間は、ポインタを動かさずイベントを消費する。
  側面ボタン押下中は従来どおり右クリック（PRIMARY）/ 中クリック（SECONDARY）。ボタンを離した時点で `releaseButton` を送る。
- ペン先の接触は従来どおり touch ハンドラ側（タッチパッド風/直接タップ）で処理される。

### ed25519 / OpenSSH 形式の鍵 import（`pubkeyGenerator/.../PubkeyUtils.java`）
- 原因: SSH ライブラリ（sshlib 2.2.23）は ed25519 と `BEGIN OPENSSH PRIVATE KEY`（bcrypt 暗号化含む）に対応済みだが、
  アプリ側の `importPem` が OpenSSH 形式の生バイト列を PKCS#8 として `recoverKeyPair`（RSA/DSA/ECDSA のみ）に渡して失敗していた。
- 変更:
  - `importPem`: OpenSSH 形式なら `PEMDecoder.decode(ps, passphrase)` が返す `KeyPair` をそのまま使う。
  - `recoverKeyPair`: RSA → DSA → Ed25519 → ECDSA の順に試す。Ed25519 は PKCS#8（seed 32 バイト）から復元し、
    公開鍵は Tink（sshlib 同梱）の `Ed25519Sign.KeyPair.newKeyPairFromSeed` で seed から導出。
  - `convertToOpenSSHFormat`: `ssh-ed25519 ...` の公開鍵文字列を出せるようにした。
- 保存形式は従来どおり（秘密鍵 = PKCS#8 の Base64、パスフレーズ有りなら暗号化）。DB スキーマ変更なし。
- 確認項目: (1) ed25519 鍵の import 成功、(2) パスフレーズ付き鍵、(3) アプリ再起動後の再接続、(4) 公開鍵表示/コピー。

## Change log: 2-hop SSH (jump host + final SSH server)
- Data: new DB column `SSHJUMP` (TEXT, JSON) -> DB version 642 (`DBV_2_2_6`). JSON keys: enabled, server, port, user, privKey, pubKey, passphrase, keepPassphrase, hostKey.
  `Connection.get/setSshJump`, `AbstractConnectionBean`, `ConnectionSettings` (stub), `Database.onUpgrade`.
- Logic: `SSHJumpHop.kt` (new): hop1 connect -> host key TOFU dialog -> ed25519 key auth -> local forward 127.0.0.1:23000+ -> final SSH server.
  `SSHConnection.initializeSSHTunnel()` connects the final SSH server via that local port when the jump is enabled. `terminateSSHTunnel()` closes both.
- Handler: `RemoteClientLibConstants.DIALOG_SSH_JUMP_CERT(53)` / `GET_SSH_JUMP_PASSPHRASE(54)` handled in `RemoteCanvasHandler`.
- UI: jump host block (checkbox, server, port, user, key import) added to all 6 `main*.xml` layouts; handled in `MainConfiguration` (key import reuses `GeneratePubkeyActivity`, request code 9001).
- Not yet verified on device. Settings export/import of SSHJUMP and secret handling still TODO.

## Change log: module cleanup (step 1)
- Removed Gradle modules: bVNC-app, freebVNC-app, aSPICE-app, freeaSPICE-app, CustomVnc-app, Opaque-app, freeaRDP-app (settings.gradle now: bVNC, aRDP-app, remoteClientLib, common, pubkeyGenerator, freeRDPCore).
- Removed from bVNC library: Remote{Vnc,Spice,Ovirt,Proxmox,Opaque}Connection, bVNC/aSPICE/CustomVnc activities, AutoXCustomize/ImportTlsCa/Repeater dialogs, RemoteSpice*/RemoteVncKeyboard, dummy packages.
  `RemoteConnectionFactory` now always builds `RemoteRdpConnection`; `Utils.getConnectionSetupClass` returns `aRDP`.
- Still present (entangled with shared code, needs compile feedback): RfbProto/tigervnc/SecureVNC*, RfbConnectable, Decoder, Opaque/oVirt/Proxmox clients, ConnectionSetupActivity, AdvancedSettingsActivity, 50 translated values-* dirs.
