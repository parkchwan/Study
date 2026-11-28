@echo off
rem 매일 밤 답안 골격 생성 (작업 스케줄러가 실행). 직접 더블클릭해서 지금 바로 돌려 볼 수도 있음.
chcp 65001 >nul
cd /d "%~dp0"
set PYTHONIOENCODING=utf-8
set "PY=%~dp0.venv\Scripts\python.exe"
if not exist "%PY%" (
  echo start.bat 을 먼저 한 번 실행하세요.
  exit /b 1
)
"%PY%" nightly.py %*
