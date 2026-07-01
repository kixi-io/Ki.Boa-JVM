@echo off
REM boar.cmd — Boa REPL, Windows.
REM Entry class: io.kixi.boa.tools.ReplKt

setlocal
set "BIN_DIR=%~dp0"
set "JAR=%BIN_DIR%..\lib\boa-runtime.jar"

if defined JAVA_HOME (
    set "JAVA=%JAVA_HOME%\bin\java.exe"
) else (
    set "JAVA=java"
)

"%JAVA%" -cp "%JAR%" io.kixi.boa.tools.ReplKt %*
endlocal
