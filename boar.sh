#!/usr/bin/env bash
# boar.sh — build + launch the Boa REPL from the project root.
# Analogous to Ki.KS-JVM's ksr.sh. Run from a real terminal (not IntelliJ's
# Run panel) so JLine gets a proper TTY.
cd "$(dirname "$0")"
./gradlew -q replJar || exit 1

# Use the same JDK that Gradle uses.
JAVA=$(./gradlew -q javaPath 2>/dev/null)
if [ -z "$JAVA" ]; then
    JAVA="${JAVA_HOME:+$JAVA_HOME/bin/}java"
fi
exec "$JAVA" -jar build/libs/boa-repl.jar "$@"
