#!/bin/sh

APP_HOME=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
CLASSPATH="$APP_HOME/gradle/wrapper/gradle-wrapper.jar"

if [ ! -f "$CLASSPATH" ]; then
    echo "Gradle wrapper JAR is missing: $CLASSPATH" >&2
    exit 1
fi

exec java ${JAVA_OPTS:-} ${GRADLE_OPTS:-} \
    -classpath "$CLASSPATH" \
    -Dorg.gradle.appname=gradlew \
    org.gradle.wrapper.GradleWrapperMain "$@"
