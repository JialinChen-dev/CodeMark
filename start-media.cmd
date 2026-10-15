@echo off
rem ============================================================================
rem Start ONLY the media static server (Nginx).
rem
rem Kept for the "I just want the media server" case. The actual work lives in
rem scripts\nginx-start.cmd, which start-all.cmd also calls - two copies of the
rem nginx logic would drift, and the drift would only show up as a port that
refuses to die.
rem
rem Pure ASCII on purpose - see the note in scripts\nginx-start.cmd.
rem
rem Usage: double-click this file. To stop it, run stop-media.cmd next to it.
rem ============================================================================
setlocal
title CodeMark Media Server (Nginx)

call "%~dp0scripts\nginx-start.cmd"
if errorlevel 1 goto :done

echo.
echo     NOTE: browsing to the bare /media/ path returns 403
echo           (Nginx never lists directories). That is NOT a failure - it just
echo           means the server is alive.
echo.
echo     verify: bash .workbuddy/check-env.sh
echo     stop:   stop-media.cmd
echo.

:done
echo Press any key to close this window...
pause >nul 2>&1
endlocal