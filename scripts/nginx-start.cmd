@echo off
rem ============================================================================
rem Start the Nginx media server.
rem Shared by start-media.cmd (single component) and start-all.cmd (one-click).
rem
rem This file is intentionally pure ASCII. cmd.exe reads .cmd as the local
rem ANSI codepage (GBK on a Chinese Windows); a UTF-8 file with Chinese comments
rem gets mojibake and the stray bytes are parsed as commands, e.g.
rem   "'<garbage>' is not recognized as an internal or external command"
rem Chinese is fine inside echo (output only), never in paths passed to cd/call.
rem
rem No pause() here on purpose - this file is meant to be CALLed.
rem Exit code: 0 = port is listening, 1 = failed.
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

rem Defaults; overridden by .env below if that file exists
set "NGINX_HOME=D:\nginx-1.30.5"
set "NGINX_PORT=8088"

if exist "%REPO_ROOT%\.env" (
  for /f "usebackq tokens=1,* delims==" %%a in ("%REPO_ROOT%\.env") do (
    if "%%a"=="NGINX_HOME" set "NGINX_HOME=%%b"
    if "%%a"=="NGINX_PORT" set "NGINX_PORT=%%b"
  )
)

rem .env uses forward slashes (D:/nginx-1.30.5) because bash needs them.
rem cmd tolerates them too, but normalising keeps every message below honest.
set "NGINX_HOME=%NGINX_HOME:/=\%"

if not exist "%NGINX_HOME%\nginx.exe" (
  echo [X] nginx.exe not found under %NGINX_HOME%
  echo     Check NGINX_HOME in the project-root .env.
  exit /b 1
)

rem --- Is it already listening? ------------------------------------------------
rem Without this check every run starts ANOTHER master process.
rem Windows lets several processes bind the same port, so they do not conflict
rem loudly - they just pile up (we found 4 of them), each with its own workers,
rem and "nginx -s stop" then only kills the one whose pid is in the file.
rem The trailing space in ":PORT " stops :808 from matching :8088.
netstat -ano | findstr /c:":%NGINX_PORT% " | findstr /c:"LISTENING" >nul
if not errorlevel 1 (
  echo [i] Nginx already listening on %NGINX_PORT% - nothing to do.
  exit /b 0
)

pushd "%NGINX_HOME%"

rem Validate config BEFORE starting. Starting with a broken config leaves you
rem with "process alive but service wrong", which is worse than not starting.
echo Checking Nginx config...
nginx.exe -t
if errorlevel 1 (
  echo.
  echo [X] config check failed - not started.
  popd
  exit /b 1
)

rem A stale pid file (left by a killed process) prevents the new one from starting
if exist logs\nginx.pid del /f /q logs\nginx.pid

start "CodeMark Media Server (Nginx)" nginx.exe
popd

echo [OK] Nginx started on port %NGINX_PORT%
exit /b 0