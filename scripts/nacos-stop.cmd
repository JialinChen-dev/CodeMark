@echo off
rem ============================================================================
rem Stop the Nacos registry.
rem Shared by stop-all.cmd. Pure ASCII on purpose - see nginx-start.cmd.
rem No pause() here on purpose - this file is meant to be CALLed.
rem Exit code: 0 = port is free, 1 = still bound.
rem ============================================================================
setlocal
rem Resolved with pushd + %CD% rather than "%~dp0..". The latter expands
rem to "...\scripts\.." with NO trailing separator, so the next
rem "%REPO_ROOT%frontend" becomes "...\scripts\..frontend" - a path that
rem does not exist, reported as "package.json not found". Windows has to
rem do the normalisation; string concatenation does not.
pushd "%~dp0.."
set "REPO_ROOT=%CD%\"
popd

set "NACOS_HOME=D:\Nacos\nacos"
set "NACOS_ADDR=127.0.0.1:8848"
set "NACOS_PORT=8848"

if exist "%REPO_ROOT%\.env" (
  for /f "usebackq tokens=1,* delims==" %%a in ("%REPO_ROOT%\.env") do (
    if "%%a"=="NACOS_HOME" set "NACOS_HOME=%%b"
    if "%%a"=="NACOS_ADDR" set "NACOS_ADDR=%%b"
  )
)
set "NACOS_HOME=%NACOS_HOME:/=\%"
if defined NACOS_ADDR for /f "tokens=2 delims=:" %%p in ("%NACOS_ADDR%") do set "NACOS_PORT=%%p"
if not defined NACOS_PORT set "NACOS_PORT=8848"

netstat -ano | findstr /c:":%NACOS_PORT% " | findstr /c:"LISTENING" >nul
if errorlevel 1 (
  echo [i] Nothing listening on %NACOS_PORT% - already stopped.
  exit /b 0
)

rem Kill by the pid that owns the port, not by image name.
rem Two facts make image-name killing wrong here: a machine can run more than
rem one Nacos (different ports, different homes), and "taskkill /IM java.exe"
rem would take the Spring Boot services down with it.
set /a _killed=0
for /f "tokens=5" %%p in ('netstat -ano ^| findstr /c:":%NACOS_PORT% " ^| findstr /c:"LISTENING"') do (
  echo     killing pid %%p ^(port %NACOS_PORT%^)
  taskkill /F /T /PID %%p >nul 2>&1
  set /a _killed+=1
)

if %_killed%==0 (
  echo [X] Port %NACOS_PORT% looks busy but no pid could be read.
  exit /b 1
)

rem "taskkill reported success" is not proof - verify against the port.
set /a _waited=0
:wait_nacos
netstat -ano | findstr /c:":%NACOS_PORT% " | findstr /c:"LISTENING" >nul
if errorlevel 1 goto :nacos_down
if %_waited% geq 15 goto :nacos_stuck
rem sleep 1s (why ping and not timeout: see nginx-stop.cmd)
ping -n 2 127.0.0.1 >nul
set /a _waited+=1
goto :wait_nacos

:nacos_stuck
echo [X] Port %NACOS_PORT% still bound after killing. Check Task Manager for java.exe.
exit /b 1

:nacos_down
echo [OK] Nacos stopped. Port %NACOS_PORT% is free.
echo     Derby will recover its lock on next start - that is normal.
exit /b 0