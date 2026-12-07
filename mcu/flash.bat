@echo off
call "%~dp0flash-on-reset.bat" -OneClick %*
exit /b %ERRORLEVEL%
