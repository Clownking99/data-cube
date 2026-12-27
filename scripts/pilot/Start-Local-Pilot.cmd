@echo off
setlocal
set "JAVA_TOOL_OPTIONS="
set "_JAVA_OPTIONS="
set "JDK_JAVA_OPTIONS="
set "CLASSPATH="
"%SystemRoot%\System32\chcp.com" 65001 >nul
pushd "%~dp0" || exit /b 1
"..\runtime\bin\java.exe" -Xmx96m -Djdk.httpserver.maxConnections=12 -Dsun.net.httpserver.maxReqTime=12 -Dsun.net.httpserver.maxRspTime=12 -Dfile.encoding=UTF-8 --add-modules jdk.httpserver,tools.jackson.databind -cp "pilot.jar" datacube.pilot.LocalPilot
set "PILOT_RESULT=%ERRORLEVEL%"
popd
if not "%PILOT_RESULT%"=="0" pause
exit /b %PILOT_RESULT%
