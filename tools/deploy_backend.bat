@echo off
chcp 65001 > nul
rem backend/Code.gs を Apps Script に上げ、既存のデプロイを新しいバージョンに差し替える（URL は変わらない）。
rem 初回だけ: npm install -g @google/clasp → clasp login → backend\.clasp.json に scriptId を書く。
cd /d "%~dp0..\backend"
if not exist .clasp.json (
  echo backend\.clasp.json がありません。{"scriptId": "...", "rootDir": ""} の形で作ってください。
  goto :end
)
call clasp push --force
if errorlevel 1 goto :end
set found=
for /f "tokens=2" %%d in ('clasp list-deployments ^| findstr /c:" @" ^| findstr /v /c:"@HEAD"') do (
  set found=1
  call clasp deploy -i %%d -d WakeSteps
)
if not defined found echo 差し替えるデプロイが見つかりませんでした。Apps Script で一度「新しいデプロイ」をしてください。
:end
echo.
echo 終了しました。何かキーを押すと閉じます。
pause > nul
