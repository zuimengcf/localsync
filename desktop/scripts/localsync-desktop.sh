#!/bin/sh
# LocalSync desktop launcher (Linux / macOS shell). Needs Java 17+.
# Usage: ./localsync-desktop.sh [--headless] [--data DIR] [--port N] [--name NAME] [--auto-accept]
DIR="$(cd "$(dirname "$0")" && pwd)"
JAR="$DIR/localsync-desktop-0.7.0.jar"
if [ -n "$JAVA_HOME" ] && [ -x "$JAVA_HOME/bin/java" ]; then JAVA="$JAVA_HOME/bin/java"; else JAVA=java; fi
if ! command -v "$JAVA" >/dev/null 2>&1; then
  echo "Java 17 or newer is required (install e.g. 'openjdk-17-jre' or Temurin 17)." >&2; exit 1
fi
VER=$("$JAVA" -version 2>&1 | awk -F'"' '/version/ {print $2}' | cut -d. -f1)
if [ "${VER:-0}" -lt 17 ] 2>/dev/null; then echo "Java $VER found, but 17+ is required." >&2; exit 1; fi
exec "$JAVA" -Xmx512m -Dfile.encoding=UTF-8 -jar "$JAR" "$@"
