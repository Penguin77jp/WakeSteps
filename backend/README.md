# 同期先（Google スプレッドシート＋Apps Script）のセットアップ

所要時間は10分ほどです。Google アカウントがあれば無料で使えます。

## 公開範囲について（先に確認）

この構成では、ウェブアプリの URL（`.../exec`）を知っている人は**誰でも**次のことができます。

- 記録の読み取り：起床・就寝の時刻、歩数、眠気、設定、提案の履歴
- 提案の追加：`action=propose`
- アプリと同じ形式での書き込み：POST

対策として次の2点を置いています。

- URL は推測できないランダムな文字列なので、自分から共有しない限り見つかりません。
- 誰かが書き込んでも、設定を変えられるのはアプリのルール判定と本人の承認を通ったものだけです。記録の正本は端末側にあり、シートは同期のたびにアプリが上書きします。

公開したくなくなったら、Apps Script の「デプロイを管理」からアーカイブすれば URL は無効になります。

## 手順

1. [Google スプレッドシート](https://sheets.new) を新規作成し、名前を「WakeSteps」にする。
2. メニューの **拡張機能 → Apps Script** を開く。
3. `コード.gs` の中身をすべて消し、このフォルダの [Code.gs](Code.gs) を貼り付けて保存する。
4. 右上の **デプロイ → 新しいデプロイ** を開く。
   - 種類の選択（歯車アイコン）で **ウェブアプリ** を選ぶ。
   - 次のユーザーとして実行：**自分**
   - アクセスできるユーザー：**全員**
5. **デプロイ** を押し、権限の承認画面で自分のアカウントを許可する（「このアプリは確認されていません」と出たら「詳細 → 安全ではないページに移動」）。
6. 表示された **ウェブアプリの URL**（`https://script.google.com/macros/s/.../exec`）をコピーする。
7. アプリの **設定と履歴 → 同期先** に URL を貼り付け、「接続テストして保存」を押す。「つながりました」と出れば完了です（ビルドし直す必要はありません）。
   - ビルド時に埋め込みたい場合は、`local.properties` に `SHEET_URL=<URL>` を書いてもかまいません。アプリで入力した値が優先されます。

8. 動作確認：ブラウザで `<URL>?action=read` を開いて JSON が表示されればOK。アプリを起動すると、`settings`、`log`、`guide` のタブが作られて埋まります。

## Code.gs を直したとき

`tools\deploy_backend.bat` を実行すると、Code.gs を上げて既存のデプロイを新しいバージョンに差し替えます（URL は変わりません）。

- 初回だけ：`npm install -g @google/clasp` → `clasp login`（Apps Script のプロジェクトとデプロイの権限を許可）→ https://script.google.com/home/usersettings で Apps Script API をオン → `backend\.clasp.json` に `{"scriptId": "<スクリプト ID>", "rootDir": ""}` を書く。スクリプト ID は Apps Script エディタの「プロジェクトの設定」にあります。このファイルは公開リポジトリに入れません。
- `git config core.hooksPath .githooks` をしておくと、main への push に Code.gs か appsscript.json の変更が含まれるとき、push の前に自動でデプロイします。失敗すると push を止めます（`git push --no-verify` で飛ばせます）。

手でやる場合は **デプロイ → デプロイを管理 → 編集（鉛筆）→ バージョン：新バージョン → デプロイ** の順に進める。この手順なら URL は変わりません（「新しいデプロイ」を選ぶと URL が変わります）。

## log タブの列

`log` タブは次の21列だけです（この順。夜から翌日へ時間の順）。`date` は起床の日です。時刻（`stop_plan`、`stop_pressed`、`phone_last_use`、`asleep_at`、`goal_reached_at`）は端末の現地時刻の `HH:mm` で入ります。

`date`、`stop_plan`、`stop_pressed`、`extensions`、`phone_last_use`、`asleep_at`、`asleep_source`（`confirmed` / `corrected` / `manual` / `estimated`）、`sleep_min`、`scheduled_wake`、`goal_reached_at`、`wake_method`（`qr` / `fallback` / `rest` / `skip` / `steps`）、`second_sleep_alarms`、`slept_again`、`sleepiness`、`outdoor_minutes`、`success`、`recovery_walk`、`streak`、`active_min`、`gym_min`、`week_mode`

`settings` タブには読み取り専用の `phone_target`（夜にスマホを置く目標の時刻、`HH:mm`）が入ります。

### 古い列からの移行

更新した Code.gs をデプロイすると、次にシートへ書き込む・読み取るときに、`log` タブの見出しが上の21列と違えば自動で移行します。

- 先に `log` タブを丸ごと複製して `log_backup`（あれば `log_backup_2` …）として残します。中身が同じ退避がすでにあれば増やしません。
- 列の名前で対応づけて行を組み直します。`wake_method` は、古い行で `goal_reached_at` があれば `steps` にします。ISO 形式（UTC）の時刻は Asia/Tokyo の `HH:mm` にします。使わなくなった列は消します。
- 行の書き換えは1回の書き込みで行い、同じロックの中で動きます。途中で止まっても次の呼び出しがやり直せます。すでに移行した表に対しては何も変わりません。

## AI（Muse など）に渡すもの

- 読み取り：`<URL>?action=read`。`guide` に目的・ルール・提案の方法が書いてあります。
- 提案：`<URL>?action=propose&proposer=muse&key=wake_weekday&value=06:45&reason=...`
