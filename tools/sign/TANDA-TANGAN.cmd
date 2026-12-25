@echo off
rem Double-click it, or drop a package on it: signs a mod package (sign.ps1).
powershell -NoProfile -ExecutionPolicy Bypass -STA -File "%~dp0sign.ps1" -Package "%~1"
pause
