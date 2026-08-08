@echo off
REM boar.bat - build + launch the Boa REPL from the project root.
REM Windows counterpart of boar.sh. Run from cmd.exe or Windows Terminal so
REM JLine gets a real console; IntelliJ's Run panel is a dumb terminal and
REM degrades block editing.
setlocal

cd /d "%~dp0"

if not exist gradlew.bat (
    echo boar: gradlew.bat not found. Run "gradle wrapper" once to generate it.
    exit /b 1
)

REM "call" is required: without it, control transfers to gradlew.bat and never
REM comes back, so nothing below this line would run.
call gradlew.bat -q replJar
if errorlevel 1 exit /b 1

if not exist "build\libs\boa-repl.jar" (
    echo boar: build\libs\boa-repl.jar not found after replJar.
    exit /b 1
)

REM Use the same JDK Gradle uses. Keep the first line of output; "delims="
REM preserves spaces in the path. "if not defined" needs no delayed expansion.
set "BOA_JAVA="
for /f "delims=" %%i in ('call gradlew.bat -q javaPath 2^>nul') do (
    if not defined BOA_JAVA set "BOA_JAVA=%%i"
)

if not defined BOA_JAVA if defined JAVA_HOME set "BOA_JAVA=%JAVA_HOME%\bin\java.exe"
if not defined BOA_JAVA set "BOA_JAVA=java"

"%BOA_JAVA%" -jar "build\libs\boa-repl.jar" %*
exit /b %ERRORLEVEL%