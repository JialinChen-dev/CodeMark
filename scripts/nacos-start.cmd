@echo off
rem ============================================================================
rem Start the Nacos registry (standalone mode).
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

set "NACOS_HOME=D:\Nacos\nacos"
set "NACOS_ADDR=127.0.0.1:8848"
set "NACOS_PORT=8848"
set "NACOS_JAVA_HOME="

if exist "%REPO_ROOT%\.env" (
  for /f "usebackq tokens=1,* delims==" %%a in ("%REPO_ROOT%\.env") do (
    if "%%a"=="NACOS_HOME" set "NACOS_HOME=%%b"
    if "%%a"=="NACOS_ADDR" set "NACOS_ADDR=%%b"
    if "%%a"=="NACOS_JAVA_HOME" set "NACOS_JAVA_HOME=%%b"
  )
)
set "NACOS_HOME=%NACOS_HOME:/=\%"

rem The port is parsed out of NACOS_ADDR rather than kept as a second key:
rem two places holding the same number is exactly how "config drifted" is born.
if defined NACOS_ADDR for /f "tokens=2 delims=:" %%p in ("%NACOS_ADDR%") do set "NACOS_PORT=%%p"
if not defined NACOS_PORT set "NACOS_PORT=8848"

if not exist "%NACOS_HOME%\bin\startup.cmd" (
  echo [X] startup.cmd not found under %NACOS_HOME%
  echo     Check NACOS_HOME in the project-root .env.
  exit /b 1
)

rem --- Already running? --------------------------------------------------------
rem Without this check every run starts a SECOND Nacos on a port it then picks
rem itself, and you end up with two consoles, two registries, and services
rem registering to whichever one they happened to reach first.
netstat -ano | findstr /c:":%NACOS_PORT% " | findstr /c:"LISTENING" >nul
if not errorlevel 1 (
  echo [i] Nacos already listening on %NACOS_PORT% - nothing to do.
  exit /b 0
)

rem --- Which JDK runs Nacos? ---------------------------------------------------
rem Nacos 2.2.0 is a JDK8-era build. It starts on newer JDKs too, but the
rem reflective-access warnings turn into real failures on 21+, so we prefer an
rem explicit choice over whatever JAVA_HOME happens to be today. Order:
rem   NACOS_JAVA_HOME (in .env)  >  JAVA_HOME  >  the local JDK8  >  PATH
if not defined NACOS_JAVA_HOME if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set "NACOS_JAVA_HOME=%JAVA_HOME%"
if not defined NACOS_JAVA_HOME if exist "%USERPROFILE%\.jdks\corretto-1.8.0_492\bin\java.exe" set "NACOS_JAVA_HOME=%USERPROFILE%\.jdks\corretto-1.8.0_492"
if not defined NACOS_JAVA_HOME call :java_from_path
if not defined NACOS_JAVA_HOME (
  echo [X] No JDK found for Nacos. Set NACOS_JAVA_HOME in the project-root .env.
  exit /b 1
)
if not exist "%NACOS_JAVA_HOME%\bin\java.exe" (
  echo [X] java.exe not found under %NACOS_JAVA_HOME%
  exit /b 1
)

rem --- Derby lock from a hard kill --------------------------------------------
rem Nothing is listening on the port, yet data\derby-data\db.lck is left over
rem from a process that was killed instead of shut down. Derby then refuses to
rem boot with "Another instance of Derby may have already booted", which reads
rem like a Nacos bug and is not one. Removing it is safe ONLY because the port
rem check above already proved nothing is running - drop that check and this
rem becomes data loss waiting for the day someone stops Nacos by hand.
if exist "%NACOS_HOME%\data\derby-data\db.lck" (
  echo [!] Stale Derby lock found ^(previous Nacos was killed, not stopped^).
  echo     Removing it - nothing is listening on %NACOS_PORT%.
  del /f /q "%NACOS_HOME%\data\derby-data\db.lck" >nul 2>&1
)

rem --- Clear last run's console log -------------------------------------------
rem Leaving it in place would make :verify_port_matches compare against a STALE
rem port and accuse .env of being wrong when the real problem is that Nacos
rem died. Truncate it here so everything read later belongs to this run.
if exist "%NACOS_HOME%\logs\startup-console.log" del /f /q "%NACOS_HOME%\logs\startup-console.log" >nul 2>&1

echo Starting Nacos with JDK: %NACOS_JAVA_HOME%
rem -m standalone is mandatory: the default mode is "cluster", which tries to
rem reach a MySQL that does not exist on this machine.
rem
rem Launched with "start /b" plus an explicit cd /d and a log redirect, rather
rem than "start ... cmd /k". Three reasons, each learned the hard way:
rem   1. startup.cmd runs java in the FOREGROUND. Under "cmd /k" the new console
rem      is the only place its output goes, and that console dies with the
rem      window - so every startup error is gone before anybody reads it.
rem      A file keeps them.
rem   2. java resolves its jar from the CWD while startup.cmd derives BASE_DIR
rem      from %~dp0. When those disagree: "Could not find or load main class
rem      nacos.nacos" - and not one line of it reaches nacos.log, so the log
rem      you would send to someone else is empty.
rem   3. "start title cmd /k <cmd>" with a quoted <cmd> containing "&&" needs
rem      doubled quotes that are easy to get subtly wrong, and getting them
rem      wrong fails silently - the script would report "started" for nothing.
set "JAVA_HOME=%NACOS_JAVA_HOME%"
start "CodeMark Nacos" /b cmd /c "cd /d ""%NACOS_HOME%\bin"" && startup.cmd -m standalone > ""%NACOS_HOME%\logs\startup-console.log"" 2>&1"

rem --- Wait for the port -------------------------------------------------------
rem Nacos needs 20-40s. Reporting "started" the moment we return would be a
rem lie, and the next thing to fail is a service registration timeout whose real
rem cause is 30 seconds earlier.
set /a _waited=0
rem The sleep is called by absolute path on purpose. A bare "timeout" resolves to
rem the POSIX timeout (/usr/bin/timeout) when this file runs from Git Bash or
rem MSYS, which rejects "/t 2" and returns instantly - the loop then "times out"
rem in milliseconds and reports success for a Nacos that never started.
:wait_nacos
netstat -ano | findstr /c:":%NACOS_PORT% " | findstr /c:"LISTENING" >nul
if not errorlevel 1 goto :nacos_up
if %_waited% geq 120 goto :nacos_timeout
rem sleep 2s (why ping and not timeout: see nginx-stop.cmd)
ping -n 3 127.0.0.1 >nul
set /a _waited+=2
goto :wait_nacos

:nacos_up
rem Nacos prints the port it actually bound in its banner ("...  Port: 64285").
rem Comparing that against what .env says catches the nastiest drift there is:
rem Nacos up, but not where the backend looks. Without this check the symptom
rem is that every service fails to register while the console looks healthy -
rem and no log line anywhere mentions a port.
call :verify_port_matches
echo [OK] Nacos listening on %NACOS_PORT% ^(console: http://127.0.0.1:%NACOS_PORT%/nacos/^)
exit /b 0

:nacos_timeout
call :explain_timeout
echo [X] Nacos did not open %NACOS_PORT% within 120s.
echo     Log files:
echo       %NACOS_HOME%\logs\startup-console.log   ^<- stdout + stderr
echo       %NACOS_HOME%\logs\nacos.log
exit /b 1

rem ---------------------------------------------------------------------------
:verify_port_matches
set "_log=%NACOS_HOME%\logs\startup-console.log"
if not exist "%_log%" exit /b 0
set "_actual="
for /f "tokens=6" %%p in ('findstr /i /c:"Port: " "%_log%" 2^>nul') do set "_actual=%%p"
if not defined _actual exit /b 0
set "_actual=%_actual:,=%"
if "%_actual%"=="%NACOS_PORT%" exit /b 0
echo.
echo [!!] Nacos is listening on %_actual%, but .env says %NACOS_PORT%.
echo     Every backend service will fail to register, and the Nacos console
echo     will look perfectly healthy - that is the whole problem.
echo     Fix NACOS_ADDR in the project-root .env to 127.0.0.1:%_actual%
echo.
exit /b 0

rem ---------------------------------------------------------------------------
rem Nacos 2.x does NOT use a fixed 8848+1000 offset - it resolves a port at
rem boot, so the number has to be read back out of the log. Only worth doing
rem after a real failure, because that is the only time it exists.
:explain_timeout
set "_log=%NACOS_HOME%\logs\nacos.log"
if not exist "%_log%" exit /b 0
rem The line looks like:
rem   Caused by: org...PortInUseException: Port 64285 is already in use
rem The number is token 5 and the trailing words are tokens 6-8. Matching on the
rem words rather than counting to the number keeps this working if the exception
rem class name ever changes length.
set "_clash="
for /f "tokens=1-8" %%a in ('findstr /i /c:"is already in use" "%_log%" 2^>nul') do (
  if not defined _clash if "%%f"=="is" if "%%g"=="already" if "%%h"=="in" set "_clash=%%e"
)
if not defined _clash exit /b 0
echo.
echo     --- likely cause -----------------------------------------------------
echo     A port collision, not a Nacos problem:
for /f "tokens=5" %%p in ('netstat -ano ^| findstr /c:":%_clash% " ^| findstr /c:"LISTENING"') do (
  echo     Port %_clash% is held by pid %%p
  for /f "delims=," %%i in ('tasklist /FI "PID eq %%p" /FO CSV /NH 2^>nul') do echo     which is: %%~i
  goto :clash_shown
)
:clash_shown
echo     Nacos resolves its own port at boot, so it collides at random. Free
echo     that port and run this again.
echo     ----------------------------------------------------------------------
echo.
exit /b 0

rem ---------------------------------------------------------------------------
:java_from_path
set "_java_exe="
for /f "delims=" %%j in ('where java 2^>nul') do if not defined _java_exe set "_java_exe=%%j"
if not defined _java_exe exit /b 1
for %%j in ("%_java_exe%") do set "_bin_dir=%%~dpj"
rem %%~dpj ends with "bin\" - drop those 4 chars to get JAVA_HOME
set "NACOS_JAVA_HOME=%_bin_dir:~0,-4%"
exit /b 0