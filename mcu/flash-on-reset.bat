@echo off
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0flash-on-reset.ps1" %*
set "FLASH_RESULT=%ERRORLEVEL%"
echo.
pause
exit /b %FLASH_RESULT%
