#!/bin/sh
#
# Gradle wrapper launcher for POSIX shells (Linux, macOS, Termux).
# Downloads Gradle 8.9 on first run and then executes the requested task.
# On Windows use gradlew.bat instead.
#
# Deliberately small: it only needs the GradleWrapperMain class bundled in
# gradle/wrapper/gradle-wrapper.jar and a JVM on PATH or in JAVA_HOME.

set -e

APP_HOME=$(cd -- "$(dirname -- "$0")" && pwd)

CLASSPATH="$APP_HOME/gradle/wrapper/gradle-wrapper.jar"

if [ -n "$JAVA_HOME" ] && [ -x "$JAVA_HOME/bin/java" ]; then
    JAVACMD="$JAVA_HOME/bin/java"
else
    JAVACMD=java
fi

if ! command -v "$JAVACMD" >/dev/null 2>&1; then
    echo "ERROR: JAVA_HOME is not set and no 'java' command could be found." >&2
    exit 1
fi

exec "$JAVACMD" \
    "-Dorg.gradle.appname=gradlew" \
    -classpath "$CLASSPATH" \
    org.gradle.wrapper.GradleWrapperMain \
    "$@"