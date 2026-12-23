@echo off
rem LocalSync desktop launcher (Windows). Needs Java 17+.
rem Usage: localsync-desktop.bat [--headless] [--data DIR] [--port N] [--name NAME] [--auto-accept]
setlocal
set "DIR=%~dp0"
set "JAR=%DIR%localsync-desktop-0.7.0.jar"
set "JAVA=java"
set "JAVAW=javaw"
if defined JAVA_HOME (
  set "JAVA=%JAVA_HOME%\bin\java.exe"
  set "JAVAW=%JAVA_HOME%\bin\javaw.exe"
)
"%JAVA%" -version >nul 2>&1
if errorlevel 1 (
  echo Java 17 or newer is required. Install Temurin 17 from https://adoptium.net and try again.
  pause
  exit /b 1
)
echo %* | findstr /i /c:"--headless" /c:"--cli" >nul
if not errorlevel 1 (
  "%JAVA%" -Xmx512m -Dfile.encoding=UTF-8 -jar "%JAR%" %*
) else (
  start "" "%JAVAW%" -Xmx512m -Dfile.encoding=UTF-8 -jar "%JAR%" %*
)
endlocal
