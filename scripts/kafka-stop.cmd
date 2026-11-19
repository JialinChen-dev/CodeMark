@echo off
rem ============================================================================
rem Stop the Kafka broker started by kafka-start.cmd.
rem Shared by stop-all.cmd. Pure ASCII on purpose - see nginx-start.cmd.
rem No pause() here on purpose - this file is meant to be CALLed.
rem Exit code: 0 = port is free, 1 = still bound.
rem
rem Not using bin\windows\kafka-server-stop.bat: it is a single wmic call, and
rem Windows 11 no longer ships wmic, so here it does nothing and reports
rem nothing. The pid is read back from the port the broker listens on instead.
rem
rem taskkill /F is deliberate. A console java process has no window message
rem loop, so the polite form just prints "could not be terminated" and leaves
rem it running. The cost: no graceful shutdown, so the next start replays part
rem of the metadata log (measured ~16s on this machine after a forced stop).
rem That is acceptable for a dev broker; having no way to stop it is not.
rem ============================================================================
setlocal
rem Resolved with pushd + %CD% rather than "%~dp0.." - see nacos-start.cmd.
pushd "%~dp0.."
set "REPO_ROOT=%CD%\"
popd

set "KAFKA_ADDR=127.0.0.1:9092"

if exist "%REPO_ROOT%\.env" (
  for /f "usebackq tokens=1,* delims==" %%a in ("%REPO_ROOT%\.env") do (
    if "%%a"=="KAFKA_ADDR" set "KAFKA_ADDR=%%b"
  )
)

rem The port is parsed out of KAFKA_ADDR, never kept as a second key - see
rem kafka-start.cmd for why two copies of one number are not allowed here.
set "KAFKA_PORT="
if defined KAFKA_ADDR for /f "tokens=2 delims=:" %%p in ("%KAFKA_ADDR%") do set "KAFKA_PORT=%%p"
if not defined KAFKA_PORT set "KAFKA_PORT=9092"

netstat -ano | findstr /c:":%KAFKA_PORT% " | findstr /c:"LISTENING" >nul
if errorlevel 1 (
  echo [i] Nothing listening on %KAFKA_PORT% - already stopped.
  exit /b 0
)

rem Kill by the pid that owns the port, not by image name.
rem "taskkill /IM java.exe" would take Nacos and every Spring Boot service
rem down with it - the same reason nacos-stop.cmd reads the pid from netstat.
rem netstat lists the same pid twice here (IPv4 and IPv6 rows for one
rem dual-stack listener), so only the first match is acted on.
set "_killed_pid="
for /f "tokens=5" %%p in ('netstat -ano ^| findstr /c:":%KAFKA_PORT% " ^| findstr /c:"LISTENING"') do (
  if not defined _killed_pid (
    echo     killing pid %%p ^(port %KAFKA_PORT%^)
    taskkill /F /T /PID %%p >nul 2>&1
    set "_killed_pid=%%p"
  )
)

if not defined _killed_pid (
  echo [X] Port %KAFKA_PORT% looks busy but no pid could be read.
  exit /b 1
)

rem "taskkill reported success" is not proof - verify against the port.
set /a _waited=0
:wait_kafka
netstat -ano | findstr /c:":%KAFKA_PORT% " | findstr /c:"LISTENING" >nul
if errorlevel 1 goto :kafka_down
if %_waited% geq 15 goto :kafka_stuck
rem sleep 1s (why ping and not timeout: see nginx-stop.cmd)
ping -n 2 127.0.0.1 >nul
set /a _waited+=1
goto :wait_kafka

:kafka_stuck
echo [X] Port %KAFKA_PORT% still bound after killing. Check Task Manager for java.exe.
exit /b 1

:kafka_down
echo [OK] Kafka stopped. Port %KAFKA_PORT% is free.
echo     The next start replays part of the metadata log - that is normal
echo     after a forced stop, not a corrupt installation.
exit /b 0
