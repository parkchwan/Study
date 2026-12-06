@echo off
chcp 65001 >nul
cd /d "%~dp0"
set "PY=%~dp0.venv\Scripts\python.exe"
if exist "%PY%" goto install
echo 처음 한 번 준비하는 중입니다. 1분 정도 걸려요...
python -m venv "%~dp0.venv"
if errorlevel 1 goto nopython
:install
rem YouTube 쪽이 바뀌면 ytmusicapi 새 버전이 고쳐 주므로 매번 최신으로 맞춘다
"%PY%" -m pip install -q -U --disable-pip-version-check -r requirements.txt
if errorlevel 1 goto pipfail
"%PY%" ytm_ai.py %*
if errorlevel 1 pause
goto :eof

:nopython
echo Python 이 없습니다. https://www.python.org/downloads/ 에서 설치하고
echo 설치 첫 화면의 "Add Python to PATH" 를 꼭 체크하세요.
pause
goto :eof

:pipfail
echo 패키지 설치에 실패했습니다. 인터넷 연결을 확인하고 다시 실행하세요.
pause
