@echo off
REM boa.cmd — Boa script runner (non-interactive), Windows.
REM Entry class: io.kixi.boa.Run

setlocal
set "BIN_DIR=%~dp0"
set "JAR=%BIN_DIR%..\lib\boa-runtime.jar"

if defined JAVA_HOME (
    set "JAVA=%JAVA_HOME%\bin\java.exe"
) else (
    set "JAVA=java"
)

"%JAVA%" -cp "%JAR%" io.kixi.boa.Run %*
endlocal
