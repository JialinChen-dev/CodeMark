@echo off
rem ============================================================================
rem Stop the Nginx media server.
rem Shared by stop-media.cmd (single component) and stop-all.cmd (one-click).
rem
rem "quit" is graceful (finishes in-flight requests); "stop" is immediate.
rem We use quit, then verify - because "quit signal sent" does NOT mean the
rem process actually died, and this script is often run from a chat session.
rem
rem Pure ASCII on purpose - see the note in nginx-start.cmd.
rem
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

set "NGINX_HOME=D:\nginx-1.30.5"
set "NGINX_PORT=8088"

if exist "%REPO_ROOT%\.env" (
  for /f "usebackq tokens=1,* delims==" %%a in ("%REPO_ROOT%\.env") do (
    if "%%a"=="NGINX_HOME" set "NGINX_HOME=%%b"
    if "%%a"=="NGINX_PORT" set "NGINX_PORT=%%b"
  )
)
set "NGINX_HOME=%NGINX_HOME:/=\%"

if not exist "%NGINX_HOME%\nginx.exe" (
  echo [X] nginx.exe not found under %NGINX_HOME%
  exit /b 1
)

netstat -ano | findstr /c:":%NGINX_PORT% " | findstr /c:"LISTENING" >nul
if errorlevel 1 (
  echo [i] Nothing listening on %NGINX_PORT% - already stopped.
  exit /b 0
)

pushd "%NGINX_HOME%"
nginx.exe -s quit

rem Give it a moment, then check for real. A "quit signal sent" message alone
rem is not proof - the master may be stuck or the pid file may be stale.
rem
rem The sleep is "ping -n 3 127.0.0.1" rather than the obvious "timeout /t 2".
rem Two reasons, both observed here:
rem   1. A bare "timeout" resolves to the POSIX /usr/bin/timeout when this file
rem      runs from Git Bash or MSYS. It rejects "/t 2", returns instantly, and
rem      the verification below then checks a port that has not had time to
rem      close - reporting "still listening" for a server that is fine.
rem   2. Even called by absolute path, timeout.exe prints "错误: 输入重定向不
rem      支持" to stderr whenever stdin is redirected, which is exactly what
rem      happens when these scripts run from an agent or CI. The line is
rem      harmless but it lands in the middle of the output the user reads.
rem ping has neither problem and needs no PATH tricks.
ping -n 3 127.0.0.1 >nul
netstat -ano | findstr /c:":%NGINX_PORT% " | findstr /c:"LISTENING" >nul
if errorlevel 1 (
  echo [OK] Nginx stopped. Port %NGINX_PORT% is free.
  popd
  exit /b 0
)

echo [!] Still listening on %NGINX_PORT% after the quit signal.
echo     Leftover masters happen when a previous one was killed without
echo     cleaning logs/nginx.pid. Killing all nginx.exe now.
taskkill /IM nginx.exe /F >nul 2>&1
ping -n 2 127.0.0.1 >nul
netstat -ano | findstr /c:":%NGINX_PORT% " | findstr /c:"LISTENING" >nul
if errorlevel 1 (
  echo [OK] All nginx.exe killed. Port %NGINX_PORT% is free.
  popd
  exit /b 0
)

echo [X] Port %NGINX_PORT% still bound. Check Task Manager for nginx.exe.
popd
exit /b 1