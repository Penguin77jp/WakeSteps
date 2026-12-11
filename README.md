# WakeSteps

Androidの起床アラーム、朝の外歩き、運動の記録をまとめるアプリです。

## インストールと更新

[GitHub Releases](https://github.com/Penguin77jp/WakeSteps/releases/latest) から `WakeSteps.apk` をダウンロードして開きます。既存のWakeStepsから引き継ぐ場合は、そのまま上書きインストールしてください。同じ署名でインストールされたWakeStepsなら端末の記録と設定を引き継げます。

GitHubからインストールしたアプリは、起動時に新しいバージョンを確認します。新しいAPKのダウンロードと検証が終わると、Androidのインストール画面を開きます。初回はAndroidでWakeStepsからのインストールを許可し、更新のたびにインストールを確定します。設定画面から手動で更新を確認することもできます。

## APKの配布

`main` にプッシュすると、[GitHub Actions](.github/workflows/apk.yml) が単体テストを実行し、署名済みAPKをGitHub Releasesに公開します。アプリのバージョンコードとリリースタグはActionsの実行番号から作られます。

署名にはリポジトリのActionsシークレット `WAKESTEPS_KEYSTORE_BASE64` と `WAKESTEPS_KEYSTORE_PASSWORD`、照合には変数 `WAKESTEPS_SIGNER_SHA256` を使います。鍵はPKCS#12形式で、エイリアスは `wakesteps` です。既存端末を上書き更新するには同じ署名鍵を使い続けます。

## 音楽の同期

再配布できない曲を使えるよう、曲はリポジトリにもAPKにも入れません。PC（Windows、同じLAN）から端末へコピーします。同期したあとは、PCが切れていても鳴ります。

1. PCの `tools/music_sync.bat` をダブルクリックします（Python 3.9以上。標準ライブラリだけで動きます）。リポジトリ直下の `music` の下に `静か` と `通常` ができるので（`music/` は Git に入りません）、曲（mp3 / ogg / wav / m4a / flac / aac / opus）を入れます。`静か` は二度寝の優しい確認、`通常` は起床アラームで鳴ります。
2. 画面に出た4桁の番号を控え、スマホの設定の「音楽」カードで「音楽を同期」を選びます。PCが見つからないときは、PCのIPアドレスを直接入れられます。番号が必要なのは初回だけです。
3. `music_sync` の起動中にWindowsのファイアウォールが確認を出したら、プライベートネットワークの許可を選びます。

通信は暗号化されません。自宅の信頼できるWi-Fiで使ってください。1曲50MB、合計200曲・500MBまでです。PCのテストは `python -m unittest tools/test_music_sync.py` で動かせます。

スプレッドシートとの連携は [Apps Scriptのセットアップ](backend/README.md) を参照してください。
