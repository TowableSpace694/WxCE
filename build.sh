#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

GRADLE_HOME="${WXCE_GRADLE_HOME:-$HOME/.gradle-wxce}"
BUILD_DIR="${WXCE_BUILD_DIR:-$HOME/.wxce-build}"

mkdir -p "$BUILD_DIR"
exec sh ./gradlew \
  -g "$GRADLE_HOME" \
  -Pwxce.buildDir="$BUILD_DIR" \
  --project-cache-dir "$BUILD_DIR/.project-cache" \
  "$@"
