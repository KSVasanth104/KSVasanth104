@echo off
REM One-time setup for Phone Print. Right-click this file and choose "Run as administrator".
cd /d "%~dp0"

net session >nul 2>&1
if errorlevel 1 (
  echo Please right-click setup.bat and choose "Run as administrator".
  pause
  exit /b 1
)

echo [1/4] Checking Python...
python --version >nul 2>&1
if errorlevel 1 (
  echo Python is not installed. Installing it with winget...
  winget install -e --id Python.Python.3.12 --accept-package-agreements --accept-source-agreements
  echo.
  echo Python installed. Close this window and run setup.bat again.
  pause
  exit /b 0
)

echo [2/4] Installing Python packages...
python -m pip install --upgrade pip
python -m pip install -r requirements.txt
if errorlevel 1 ( echo Package install failed. & pause & exit /b 1 )

echo [3/4] Installing SumatraPDF (used to print PDFs silently)...
if exist "%LOCALAPPDATA%\SumatraPDF\SumatraPDF.exe" (
  echo SumatraPDF already installed.
) else if exist "%ProgramFiles%\SumatraPDF\SumatraPDF.exe" (
  echo SumatraPDF already installed.
) else (
  winget install -e --id SumatraPDF.SumatraPDF --accept-package-agreements --accept-source-agreements
)

echo [4/4] Allowing the phone to reach this PC (Windows Firewall, port 8080)...
netsh advfirewall firewall delete rule name="Phone Print" >nul 2>&1
netsh advfirewall firewall add rule name="Phone Print" dir=in action=allow protocol=TCP localport=8080 profile=any

echo.
echo Adding Phone Print to Windows startup (starts minimised when you log in)...
> "%APPDATA%\Microsoft\Windows\Start Menu\Programs\Startup\PhonePrint.bat" echo @start "Phone Print" /min "%~dp0start.bat"

echo.
echo Setup finished. Double-click start.bat to start Phone Print now.
pause
