@echo off
rem ============================================================================
rem One-click stop for the dev stack started by start-all.cmd:
rem Nginx + Nacos + frontend.
rem
rem Order is the reverse of start-all.cmd, and the order is not cosmetic:
rem the frontend's dev proxy points at the gateway (which this script does not
rem touch), so nothing here depends on anything below it. But killing the
rem slowest-to-die thing first means the remaining steps are not fighting a
rem process that is still holding a port.
rem
rem Pure ASCII on purpose - see the note in start-all.cmd.
rem
rem Usage:
rem   stop-all.cmd                stop all three
rem   stop-all.cmd nginx|nacos|frontend
rem ============================================================================
rem Delayed expansion is needed for the FAILED accumulator - and its cost is
rem that a literal "!" must be written "!!". See the same note in start-all.cmd.
setlocal enabledelayedexpansion
title CodeMark - stop dev stack

set "SCRIPTS=%~dp0scripts"

set "DO_NGINX=1"
set "DO_NACOS=1"
set "DO_FRONTEND=1"
if not "%~1"=="" (
  set "DO_NGINX=0"
  set "DO_NACOS=0"
  set "DO_FRONTEND=0"
  if /i "%~1"=="nginx"    set "DO_NGINX=1"
  if /i "%~1"=="nacos"    set "DO_NACOS=1"
  if /i "%~1"=="frontend" set "DO_FRONTEND=1"
  if /i "%~1"=="fe"       set "DO_FRONTEND=1"
)

set "FAILED="

echo.
echo ============================================================
echo   CodeMark dev stack - stop
echo ============================================================
echo.

if "%DO_FRONTEND%"=="1" (
  call "%SCRIPTS%\frontend-stop.cmd"
  if errorlevel 1 call :add_failed frontend
)

if "%DO_NACOS%"=="1" (
  call "%SCRIPTS%\nacos-stop.cmd"
  if errorlevel 1 call :add_failed nacos
)

if "%DO_NGINX%"=="1" (
  call "%SCRIPTS%\nginx-stop.cmd"
  if errorlevel 1 call :add_failed nginx
)

echo.
if not "%FAILED%"=="" (
  echo [!!] Not fully stopped: !FAILED!
  echo     Check Task Manager for nginx.exe / java.exe / node.exe.
) else (
  echo [OK] All stopped.
)
echo.
echo     Not touched: MySQL / Redis / backend services.
echo.

rem ">nul 2>&1" keeps the window open on a double-click while silencing
rem "Press any key to continue" - see the same note in start-all.cmd.
if "%~1"=="" pause >nul 2>&1
endlocal

rem ---------------------------------------------------------------------------
rem Append to the failure list - see the same subroutine in start-all.cmd for
rem why this is not an inline "set FAILED=!FAILED! x".
:add_failed
if "%FAILED%"=="" (
  set "FAILED=%~1"
) else (
  set "FAILED=%FAILED%, %~1"
)
exit /b 0