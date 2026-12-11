@echo off
chcp 65001 > nul
set PYTHONUTF8=1
cd /d "%~dp0"
where py > nul 2>&1
if not errorlevel 1 (
  py -3 music_sync.py %*
) else (
  python music_sync.py %*
)
echo.
echo 終了しました。何かキーを押すと閉じます。
pause > nul
