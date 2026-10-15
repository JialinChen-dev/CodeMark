@echo off
rem ============================================================================
rem Stop the Vite dev server (frontend).
rem Shared by stop-all.cmd. Pure ASCII on purpose - see nginx-start.cmd.
rem
rem /T matters: the pid on the port is the node worker, but the tree above it
rem is the pnpm/npm wrapper. Killing only the leaf leaves a wrapper that can
rem respawn it - "stopped" then becomes "still there a second later".
rem No pause() here on purpose - this file is meant to be CALLed.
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

set "FRONTEND_PORT=5173"

if exist "%REPO_ROOT%\.env" (
  for /f "usebackq tokens=1,* delims==" %%a in ("%REPO_ROOT%\.env") do (
    if "%%a"=="FRONTEND_PORT" set "FRONTEND_PORT=%%b"
  )
)
if not defined FRONTEND_PORT set "FRONTEND_PORT=5173"

netstat -ano | findstr /c":%FRONTEND_PORT% " | findstr /c:"LISTENING" >nul
if errorlevel 1 (
  echo [i] Nothing listening on %FRONTEND_PORT% - already stopped.
  exit /b 0
)

set /a _killed=0
for /f "tokens=5" %%p in ('netstat -ano ^| findstr /c":%FRONTEND_PORT% " ^| findstr /c:"LISTENING"') do (
  echo     killing pid %%p ^(port %FRONTEND_PORT%^)
  taskkill /F /T /PID %%p >nul 2>&1
  set /a _killed+=1
)

if %_killed%==0 (
  echo [X] Port %FRONTEND_PORT% looks busy but no pid could be read.
  exit /b 1
)

set /a _waited=0
:wait_vite
netstat -ano | findstr /c":%FRONTEND_PORT% " | findstr /c:"LISTENING" >nul
if errorlevel 1 goto :vite_down
if %_waited% geq 10 goto :vite_stuck
rem sleep 1s (why ping and not timeout: see nginx-stop.cmd)
ping -n 2 127.0.0.1 >nul
set /a _waited+=1
goto :wait_vite

:vite_stuck
echo [X] Port %FRONTEND_PORT% still bound. Check Task Manager for node.exe.
exit /b 1

:vite_down
echo [OK] Frontend stopped. Port %FRONTEND_PORT% is free.
exit /b 0