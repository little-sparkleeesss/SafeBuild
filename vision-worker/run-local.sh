#!/usr/bin/env sh
# Runs the packaged vision-worker from target/ using the Maven-built jar and target/lib.
# Build first:  mvn -Dmaven.repo.local=/tmp/m2 package
set -eu

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
JAR="$SCRIPT_DIR/target/vision-worker.jar"

if [ ! -f "$JAR" ]; then
    echo "vision-worker.jar not found under $SCRIPT_DIR/target; build first: mvn -Dmaven.repo.local=/tmp/m2 package" >&2
    exit 1
fi

JAVA_BIN="${JAVA_HOME:+$JAVA_HOME/bin/}java"
CACHE_DIR="${JAVACPP_CACHE_DIR:-$SCRIPT_DIR/target/javacpp-cache}"

exec "$JAVA_BIN" \
    --enable-native-access=ALL-UNNAMED \
    -Djava.awt.headless=true \
    "-Dorg.bytedeco.javacpp.cachedir=$CACHE_DIR" \
    -jar "$JAR" "$@"
