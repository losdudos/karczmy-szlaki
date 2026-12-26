@echo off
cd /d "%~dp0"
call gradlew.bat build
if errorlevel 1 (echo. & echo BLAD - wyslij zrzut tego okna) else (echo. & echo Gotowe. Mod: build\libs\karczmy-szlaki-0.11.0.jar)
pause
