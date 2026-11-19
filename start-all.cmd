@echo off
rem ============================================================================
rem One-click dev stack: Kafka (broker) + Nginx (media) + Nacos (registry)
rem + frontend (Vite).
rem
rem Database is deliberately NOT started here. MySQL on this machine is a
rem Windows service that outlives any script; starting it from here would add
rem a privilege prompt and an ambiguous "who started it" question, while
rem gaining nothing. Redis is a service too, for the same reason.
rem The Spring Boot services are not started either - they are started one by
rem one with a JFR/port you choose, and there is a separate story for that.
rem
rem Pure ASCII on purpose - cmd.exe reads .cmd as the local ANSI codepage
rem (GBK on a Chinese Windows). A UTF-8 file with Chinese comments gets
rem mojibake and the stray bytes are parsed as commands:
rem   "'<garbage>' is not recognized as an internal or external command"
rem
rem Usage:
rem   start-all.cmd              start everything that is not up yet
rem   start-all.cmd kafka        start only Kafka
rem   start-all.cmd nginx        start only Nginx
rem   start-all.cmd nacos        start only Nacos
rem   start-all.cmd frontend     start only the Vite dev server
rem
rem   stop-all.cmd               stop all four
rem   stop-all.cmd kafka|nginx|nacos|frontend
rem
rem Idempotent: each component is skipped when its port is already listening,
rem so running this twice does not spawn a second master process.
rem ============================================================================
rem Delayed expansion is needed for the FAILED accumulator inside the if-blocks.
rem Its cost: every literal "!" in this file must be written "!!" or it is
rem silently eaten (echo [!] prints "[]"). Only two lines below use it.
setlocal enabledelayedexpansion
title CodeMark - one-click dev stack

set "SCRIPTS=%~dp0scripts"

rem What to act on. No args = all four.
set "DO_KAFKA=1"
set "DO_NGINX=1"
set "DO_NACOS=1"
set "DO_FRONTEND=1"
if not "%~1"=="" (
  set "DO_KAFKA=0"
  set "DO_NGINX=0"
  set "DO_NACOS=0"
  set "DO_FRONTEND=0"
  if /i "%~1"=="kafka"    set "DO_KAFKA=1"
  if /i "%~1"=="nginx"    set "DO_NGINX=1"
  if /i "%~1"=="nacos"    set "DO_NACOS=1"
  if /i "%~1"=="frontend" set "DO_FRONTEND=1"
  if /i "%~1"=="fe"       set "DO_FRONTEND=1"
)

set "FAILED="

echo.
echo ============================================================
echo   CodeMark dev stack
echo ============================================================
echo.

rem --- Kafka -----------------------------------------------------------------
rem First because it opens its port in a few seconds, and the two Spring
rem services that use it are started by hand, not by this file.
if "%DO_KAFKA%"=="1" (
  echo [1/4] Kafka ^(broker^)
  call "%SCRIPTS%\kafka-start.cmd"
  if errorlevel 1 call :add_failed kafka
  echo.
)

rem --- Nginx ------------------------------------------------------------------
if "%DO_NGINX%"=="1" (
  echo [2/4] Nginx ^(media server^)
  call "%SCRIPTS%\nginx-start.cmd"
  if errorlevel 1 call :add_failed nginx
  echo.
)

rem --- Nacos ------------------------------------------------------------------
rem Started before the frontend on purpose: Nacos is the slowest to bind
rem (~30s), so waiting on it first costs nothing in parallel but makes the
rem "everything is ready" line at the end actually true.
if "%DO_NACOS%"=="1" (
  echo [3/4] Nacos ^(registry^)
  call "%SCRIPTS%\nacos-start.cmd"
  if errorlevel 1 call :add_failed nacos
  echo.
)

rem --- Frontend ---------------------------------------------------------------
if "%DO_FRONTEND%"=="1" (
  echo [4/4] Frontend ^(Vite^)
  call "%SCRIPTS%\frontend-start.cmd"
  if errorlevel 1 call :add_failed frontend
  echo.
)

rem --- Result -----------------------------------------------------------------
if not "%FAILED%"=="" (
  echo [!!] These did not come up: !FAILED!
  echo     Fix them and run this file again - it skips whatever is already up.
  goto :done
)

rem With no argument we started everything, so it is safe to say "all up" and
rem print the URL list. With an argument we touched one component - printing
rem URLs for the two we never looked at would be a lie the user has to debug.
if not "%~1"=="" (
  echo [OK] Done.
  goto :done
)

echo ============================================================
echo   All up
echo ============================================================
echo.
echo     Frontend   http://127.0.0.1:5173/
echo     Nacos      http://127.0.0.1:8848/nacos/
echo     Kafka      127.0.0.1:9092   ^(bootstrap^)
echo     Media      http://127.0.0.1:8088/media/...   ^(Nginx;^)
echo                  a bare /media/ returns 403 by design -^)
echo                  Nginx does not list directories.^)
echo.
echo     Not started by this script:
echo       MySQL / Redis  - Windows services, assumed already running
echo       backend 8080-8083 - start them individually
echo.
echo     stop: stop-all.cmd
echo.

:done
rem ">nul 2>&1" keeps the window open on a double-click while silencing
rem "Press any key to continue" - otherwise that line lands in the middle of
rem piped output when an agent runs this file, reading as a script error.
if "%~1"=="" pause >nul 2>&1
endlocal

rem ---------------------------------------------------------------------------
rem Append to the failure list. Written as a subroutine because the inline
rem form ("set FAILED=!FAILED! x") leaves a leading space, and "[!] Not up:
rem  nginx" reads like a list of two things when only one failed.
:add_failed
if "%FAILED%"=="" (
  set "FAILED=%~1"
) else (
  set "FAILED=%FAILED%, %~1"
)
exit /b 0