# WakeSteps

Androidの起床アラーム、朝の外歩き、運動の記録をまとめるアプリです。

## インストールと更新

[GitHub Releases](https://github.com/Penguin77jp/WakeSteps/releases/latest) から `WakeSteps.apk` をダウンロードして開きます。既存のWakeStepsから引き継ぐ場合は、そのまま上書きインストールしてください。同じ署名でインストールされたWakeStepsなら端末の記録と設定を引き継げます。

GitHubからインストールしたアプリは、起動時に新しいバージョンを確認します。新しいAPKのダウンロードと検証が終わると、Androidのインストール画面を開きます。初回はAndroidでWakeStepsからのインストールを許可し、更新のたびにインストールを確定します。設定画面から手動で更新を確認することもできます。

## APKの配布

`main` にプッシュすると、[GitHub Actions](.github/workflows/apk.yml) が単体テストを実行し、署名済みAPKをGitHub Releasesに公開します。アプリのバージョンコードとリリースタグはActionsの実行番号から作られます。

署名にはリポジトリのActionsシークレット `WAKESTEPS_KEYSTORE_BASE64` と `WAKESTEPS_KEYSTORE_PASSWORD`、照合には変数 `WAKESTEPS_SIGNER_SHA256` を使います。鍵はPKCS#12形式で、エイリアスは `wakesteps` です。既存端末を上書き更新するには同じ署名鍵を使い続けます。

スプレッドシートとの連携は [Apps Scriptのセットアップ](backend/README.md) を参照してください。
