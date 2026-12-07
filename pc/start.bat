@echo off
setlocal
set "PY=%~dp0.venv\Scripts\python.exe"
if not exist "%PY%" (
    py -3 -m venv "%~dp0.venv" || goto failed
)
"%PY%" -c "from serial.tools import list_ports" >nul 2>&1
if errorlevel 1 (
    "%PY%" -m pip install -r "%~dp0requirements.txt" || goto failed
)
"%PY%" "%~dp0led_control.py"
if errorlevel 1 goto failed
exit /b 0

:failed
echo.
echo The LED controller could not start. See the error above.
pause
exit /b 1
