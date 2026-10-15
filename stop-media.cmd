@echo off
rem ============================================================================
rem Stop ONLY the media static server (Nginx).
rem
rem The actual work lives in scripts\nginx-stop.cmd, which stop-all.cmd also
rem calls - see start-media.cmd for why there is exactly one copy.
rem
rem Pure ASCII on purpose - see the note in scripts\nginx-start.cmd.
rem ============================================================================
setlocal
title CodeMark Media Server - stop

call "%~dp0scripts\nginx-stop.cmd"

echo.
echo Press any key to close this window...
pause >nul 2>&1
endlocal