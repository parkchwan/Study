@echo off
rem 매일 01:00 답안 골격 생성을 윈도우 작업 스케줄러에 등록 (한 번만 실행). 절전 중이면 깨워서 실행.
chcp 65001 >nul
cd /d "%~dp0"
set "APPDIR=%~dp0"
powershell -NoProfile -ExecutionPolicy Bypass -Command ^
  "$d=$env:APPDIR; $a=New-ScheduledTaskAction -Execute (Join-Path $d 'nightly.bat') -WorkingDirectory $d;" ^
  "$t=New-ScheduledTaskTrigger -Daily -At '01:00';" ^
  "$s=New-ScheduledTaskSettingsSet -WakeToRun -StartWhenAvailable -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -ExecutionTimeLimit (New-TimeSpan -Hours 8);" ^
  "Register-ScheduledTask -TaskName 'drive-index nightly' -Description 'drive-index answer skeletons' -Action $a -Trigger $t -Settings $s -Force | Out-Null;" ^
  "Write-Host 'OK: daily 01:00 (Task Scheduler > drive-index nightly)'"
if errorlevel 1 (
  echo 등록에 실패했습니다. 이 창을 캡처해서 보여 주세요.
  pause
  exit /b 1
)
rem 절전 중 깨우기 허용 (전원 옵션 '절전 해제 타이머 허용')
powercfg /SETACVALUEINDEX SCHEME_CURRENT SUB_SLEEP RTCWAKE 1 >nul 2>&1
powercfg /SETDCVALUEINDEX SCHEME_CURRENT SUB_SLEEP RTCWAKE 1 >nul 2>&1
powercfg /SETACTIVE SCHEME_CURRENT >nul 2>&1
echo.
echo PC는 끄지 말고 '절전'으로만 두세요. 완전히 꺼져 있던 날은 다음에 켤 때 실행됩니다.
pause
