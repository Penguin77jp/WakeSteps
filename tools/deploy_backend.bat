@echo off
rem Push backend/Code.gs with clasp and move every existing deployment to the new version (same URL).
rem First time only: npm install -g @google/clasp, clasp login, then put {"scriptId": "...", "rootDir": ""} in backend\.clasp.json.
rem Pass "nopause" to skip the final pause (used by .githooks/pre-push). Exit code 1 on failure.
chcp 65001 > nul
setlocal
cd /d "%~dp0..\backend"
set result=1
if not exist .clasp.json (
  echo backend\.clasp.json がありません。{"scriptId": "...", "rootDir": ""} の形で作ってください。
  goto :end
)
call clasp push --force
if errorlevel 1 goto :end
set found=
set failed=
for /f "tokens=2" %%d in ('clasp list-deployments ^| findstr /c:" @" ^| findstr /v /c:"@HEAD"') do (
  set found=1
  call clasp deploy -i %%d -d WakeSteps || set failed=1
)
if not defined found (
  echo 差し替えるデプロイが見つかりませんでした。Apps Script で一度「新しいデプロイ」をしてください。
  goto :end
)
if not defined failed set result=0
:end
if "%~1"=="nopause" exit /b %result%
echo.
echo 終了しました。何かキーを押すと閉じます。
pause > nul
exit /b %result%
