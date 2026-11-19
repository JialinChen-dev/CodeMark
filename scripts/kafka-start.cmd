@echo off
rem ============================================================================
rem Start the Kafka broker (KRaft single-node, no ZooKeeper).
rem Shared by start-all.cmd. Pure ASCII on purpose - see nginx-start.cmd.
rem No pause() here on purpose - this file is meant to be CALLed.
rem Exit code: 0 = listening, 1 = failed.
rem
rem Why this does not call bin\windows\kafka-server-start.bat:
rem that script exits 255 here before it ever reaches java. Its only visible
rem output is "'wmic' is not recognized" (Windows 11 no longer ships wmic), and
rem nothing lands in logs\server.log, so the failure has no useful error.
rem Starting kafka.Kafka directly - same main class, classpath from libs\* -
rem works and keeps stdout in a file.
rem
rem Do NOT run "kafka-storage format" again: log.dirs already holds
rem meta.properties (node.id=1, cluster.id=5ToFRKbvTlW2RILfYcV7IA).
rem ============================================================================
setlocal
rem Resolved with pushd + %CD% rather than "%~dp0.." - see nacos-start.cmd
rem for why the latter produces a path ending in "..frontend".
pushd "%~dp0.."
set "REPO_ROOT=%CD%\"
popd

rem Defaults; overridden by .env below if that file exists
set "KAFKA_HOME=D:\kafka-3.9.0"
set "KAFKA_ADDR=127.0.0.1:9092"
set "KAFKA_JAVA_HOME="
set "KAFKA_HEAP_OPTS=-Xmx1G -Xms1G"

if exist "%REPO_ROOT%\.env" (
  for /f "usebackq tokens=1,* delims==" %%a in ("%REPO_ROOT%\.env") do (
    if "%%a"=="KAFKA_HOME" set "KAFKA_HOME=%%b"
    if "%%a"=="KAFKA_ADDR" set "KAFKA_ADDR=%%b"
    if "%%a"=="KAFKA_JAVA_HOME" set "KAFKA_JAVA_HOME=%%b"
  )
)

rem .env uses forward slashes (bash needs them); cmd tolerates them, but
rem normalising keeps every message below honest.
set "KAFKA_HOME=%KAFKA_HOME:/=\%"

rem The port is parsed out of KAFKA_ADDR rather than kept as a second key -
rem two places holding the same number is how config drift starts.
set "KAFKA_PORT="
if defined KAFKA_ADDR for /f "tokens=2 delims=:" %%p in ("%KAFKA_ADDR%") do set "KAFKA_PORT=%%p"
if not defined KAFKA_PORT set "KAFKA_PORT=9092"

rem --- Which JDK runs Kafka? ----------------------------------------------
rem Kafka 3.9's broker does not start on JDK 8, and this machine's default
rem JAVA_HOME is corretto-1.8 - so JAVA_HOME is deliberately NOT consulted
rem here. Either KAFKA_JAVA_HOME in .env, or the local JDK 17.
if not defined KAFKA_JAVA_HOME if exist "%USERPROFILE%\.jdks\jdk17.0.20_10\bin\java.exe" set "KAFKA_JAVA_HOME=%USERPROFILE%\.jdks\jdk17.0.20_10"
if not defined KAFKA_JAVA_HOME (
  echo [X] No JDK for Kafka. Set KAFKA_JAVA_HOME in the project-root .env.
  echo     The default JAVA_HOME here is corretto-1.8, and Kafka 3.9 needs 11+.
  exit /b 1
)
if not exist "%KAFKA_JAVA_HOME%\bin\java.exe" (
  echo [X] java.exe not found under %KAFKA_JAVA_HOME%
  exit /b 1
)

if not exist "%KAFKA_HOME%\config\kraft\server.properties" (
  echo [X] server.properties not found under %KAFKA_HOME%\config\kraft
  echo     Check KAFKA_HOME in the project-root .env.
  exit /b 1
)
if not exist "%KAFKA_HOME%\libs\kafka_2.13-3.9.0.jar" (
  echo [X] Kafka jars not found under %KAFKA_HOME%\libs
  echo     Check KAFKA_HOME in the project-root .env.
  exit /b 1
)

rem --- Already running? ------------------------------------------------------
rem Without this check a second broker would boot on the same log.dirs, fail
rem with "lock file access failed", and leave a half-started process behind.
netstat -ano | findstr /c:":%KAFKA_PORT% " | findstr /c:"LISTENING" >nul
if not errorlevel 1 (
  echo [i] Kafka already listening on %KAFKA_PORT% - nothing to do.
  exit /b 0
)

rem --- Stale snapshot leftovers ---------------------------------------------
rem Kafka's own recovery (KafkaMetadataLog.recoverSnapshots) calls
rem Files.deleteIfExists on every "*.deleted" checkpoint file in
rem __cluster_metadata-0. On this machine those files carry the ReadOnly
rem attribute, and a plain delete then throws AccessDeniedException - which is
rem a FATAL fault, so the broker exits before it ever opens 9092. The stack
rem trace says nothing about ReadOnly, so it reads like a corrupt install.
rem "del /f" clears the attribute and removes the file, which is what Kafka
rem was trying to do anyway. Safe: Kafka has already marked them expired.
rem log.dirs is read from server.properties, not duplicated here.
set "KAFKA_LOG_DIR="
for /f "tokens=1,* delims==" %%a in ('findstr /b /c:"log.dirs=" "%KAFKA_HOME%\config\kraft\server.properties"') do set "KAFKA_LOG_DIR=%%b"
if defined KAFKA_LOG_DIR for /f "tokens=1 delims=," %%d in ("%KAFKA_LOG_DIR%") do set "KAFKA_LOG_DIR=%%d"
set "KAFKA_LOG_DIR=%KAFKA_LOG_DIR:/=\%"
if exist "%KAFKA_LOG_DIR%\__cluster_metadata-0\*.deleted" (
  echo [!] Clearing stale *.deleted snapshot files under %KAFKA_LOG_DIR%\__cluster_metadata-0
  echo     ^(they are ReadOnly, and Kafka^'s own delete aborts the whole startup^)
  del /f /q "%KAFKA_LOG_DIR%\__cluster_metadata-0\*.deleted" >nul 2>&1
)

rem --- Clear last run's console log ------------------------------------------
if not exist "%KAFKA_HOME%\logs" mkdir "%KAFKA_HOME%\logs"
if exist "%KAFKA_HOME%\logs\start-console.log" del /f /q "%KAFKA_HOME%\logs\start-console.log" >nul 2>&1

echo Starting Kafka with JDK: %KAFKA_JAVA_HOME%
rem libs\* is a single classpath entry on purpose: expanding 120 jars into an
rem explicit ;-separated list puts the command line right against the 8191
rem character limit, and java expands the wildcard itself.
rem The -D arguments are quoted because KAFKA_HOME may contain spaces.
start "CodeMark Kafka" /b cmd /c "cd /d ""%KAFKA_HOME%"" && ""%KAFKA_JAVA_HOME%\bin\java.exe"" %KAFKA_HEAP_OPTS% ""-Dlog4j.configuration=file:%KAFKA_HOME%/config/log4j.properties"" ""-Dkafka.logs.dir=%KAFKA_HOME%/logs"" -cp ""%KAFKA_HOME%\libs\*"" kafka.Kafka ""%KAFKA_HOME%\config\kraft\server.properties"" > ""%KAFKA_HOME%\logs\start-console.log"" 2>&1"

rem --- Wait for the broker port ----------------------------------------------
set /a _waited=0
:wait_kafka
netstat -ano | findstr /c:":%KAFKA_PORT% " | findstr /c:"LISTENING" >nul
if not errorlevel 1 goto :kafka_up
if %_waited% geq 90 goto :kafka_timeout
rem sleep 2s (why ping and not timeout: see nginx-stop.cmd)
ping -n 3 127.0.0.1 >nul
set /a _waited+=2
goto :wait_kafka

:kafka_up
echo [OK] Kafka listening on %KAFKA_PORT% ^(bootstrap: %KAFKA_ADDR%^)
exit /b 0

:kafka_timeout
echo [X] Kafka did not open %KAFKA_PORT% within 90s.
echo     Log files:
echo       %KAFKA_HOME%\logs\start-console.log   ^<- stdout + stderr
echo       %KAFKA_HOME%\logs\server.log
exit /b 1
