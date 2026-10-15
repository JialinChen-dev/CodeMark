@echo off
rem ============================================================================
rem Start the Vite dev server (frontend).
rem Shared by start-all.cmd. Pure ASCII on purpose - see nginx-start.cmd.
rem No pause() here on purpose - this file is meant to be CALLed.
rem Exit code: 0 = listening, 1 = failed.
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

rem %~dp0 already ends with a backslash, so this is "...\scripts\..\frontend".
rem Writing "%~dp0..frontend" instead silently yields "...\scripts\..frontend"
rem - a path that does not exist, and the only symptom is "package.json not found".
set "FRONTEND_DIR=%REPO_ROOT%frontend"

set "FRONTEND_PORT=5173"

if exist "%REPO_ROOT%\.env" (
  for /f "usebackq tokens=1,* delims==" %%a in ("%REPO_ROOT%\.env") do (
    if "%%a"=="FRONTEND_PORT" set "FRONTEND_PORT=%%b"
  )
)
if not defined FRONTEND_PORT set "FRONTEND_PORT=5173"

if not exist "%FRONTEND_DIR%\package.json" (
  echo [X] package.json not found under %FRONTEND_DIR%
  exit /b 1
)

rem --- Already running? --------------------------------------------------------
netstat -ano | findstr /c:":%FRONTEND_PORT% " | findstr /c:"LISTENING" >nul
if not errorlevel 1 (
  echo [i] Frontend already listening on %FRONTEND_PORT% - nothing to do.
  exit /b 0
)

rem --- Node --------------------------------------------------------------------
where node >nul 2>&1
if errorlevel 1 (
  echo [X] node not found on PATH. Install Node 20.19+ and reopen this window.
  exit /b 1
)

rem --- node_modules ------------------------------------------------------------
rem Vite is resolved from node_modules\.bin, so a missing install fails at
rem start with "not recognized", not with a useful message. Check first.
if not exist "%FRONTEND_DIR%\node_modules\.bin\vite.cmd" (
  echo [X] frontend\node_modules is missing or incomplete.
  echo     Run this in the frontend folder:
  echo         cd frontend ^&^& pnpm install
  echo     Do NOT run a bare ^"npm install^" here - it rewrites node_modules
  echo     with a different layout and has left this repo broken before.
  exit /b 1
)

rem pnpm is the lockfile owner (pnpm-lock.yaml). npm would try to reconcile a
rem pnpm tree and rewrite it, so prefer pnpm and fall back to npm only if
rem pnpm is genuinely absent.
set "RUNNER=npm"
where pnpm >nul 2>&1
if not errorlevel 1 set "RUNNER=pnpm"

echo Starting Vite dev server with %RUNNER% ...
rem Log redirect is not optional here either - see reason 1 in nacos-start.cmd.
rem A Vite failure (a bad import, a missing plugin) prints the reason and exits
rem within two seconds; without a file it is gone before the wait loop notices.
rem The CWD must be the frontend folder or vite resolves the wrong root and
rem serves a blank page with no error anywhere.
set "VITE_LOG=%REPO_ROOT%.workbuddy\vite-dev.log"
start "CodeMark Frontend" /b cmd /c "cd /d ""%FRONTEND_DIR%"" && %RUNNER% run dev > ""%VITE_LOG%"" 2>&1"

set /a _waited=0
rem Absolute path on purpose - see the same note in nacos-start.cmd.
:wait_vite
netstat -ano | findstr /c:":%FRONTEND_PORT% " | findstr /c:"LISTENING" >nul
if not errorlevel 1 goto :vite_up
if %_waited% geq 90 goto :vite_timeout
rem sleep 1s (why ping and not timeout: see nginx-stop.cmd)
ping -n 2 127.0.0.1 >nul
set /a _waited+=1
goto :wait_vite

:vite_timeout
echo [X] Vite did not open %FRONTEND_PORT% within 90s.
echo     The real error is in the log - usually a compile error or a missing dep:
echo     %VITE_LOG%
exit /b 1

:vite_up
echo [OK] Frontend listening on %FRONTEND_PORT%
exit /b 0