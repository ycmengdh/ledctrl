@echo off
call "%~dp0flash-on-reset.bat" -HoldReset %*
exit /b %ERRORLEVEL%
