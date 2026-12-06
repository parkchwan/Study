@echo off
chcp 65001 >nul
cd /d "%~dp0"
set "PY=%~dp0.venv\Scripts\python.exe"
if not exist "%PY%" echo 처음 한 번 준비하는 중입니다. 1분 정도 걸려요...
if not exist "%PY%" call start.bat --help >nul
if not exist headers.txt copy headers.example.txt headers.txt >nul
echo 메모장이 열리면 안내대로 헤더를 붙여넣고 저장한 뒤 닫으세요.
notepad headers.txt
"%PY%" ytm_ai.py --login headers.txt
if errorlevel 1 goto fail
del headers.txt
echo.
echo 이제 start.bat 화면의 [내 재생목록으로 저장] 버튼을 쓸 수 있어요.
pause
goto :eof
:fail
echo.
echo 로그인에 실패했습니다. 안내를 다시 보고 login.bat 을 실행하세요.
pause
