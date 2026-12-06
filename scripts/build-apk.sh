#!/usr/bin/env bash
set -euo pipefail

PROJECT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$PROJECT_DIR"

export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
if [[ -z "${JAVA_HOME:-}" && -d "$HOME/.gradle/jdks/eclipse_adoptium-17-amd64-linux.2" ]]; then
  export JAVA_HOME="$HOME/.gradle/jdks/eclipse_adoptium-17-amd64-linux.2"
fi

echo "==> Building & testing LingoForge AI Android project at: $PROJECT_DIR"
GRADLE_ARGS=(testDebugUnitTest assembleDebug assembleRelease)

if [[ ! -w "$HOME/.gradle" ]] || [[ ! -w "$HOME/.android" ]]; then
  SANDBOX_CACHE_ROOT="${TMPDIR:-/tmp}/lingoforge-build-env"
  export GRADLE_USER_HOME="${GRADLE_USER_HOME:-$SANDBOX_CACHE_ROOT/gradle-home}"
  export ANDROID_USER_HOME="${ANDROID_USER_HOME:-$SANDBOX_CACHE_ROOT/android-home}"
  mkdir -p "$GRADLE_USER_HOME/caches/modules-2" "$ANDROID_USER_HOME"
  if [[ -d "$HOME/.gradle/caches/modules-2/files-2.1" && ! -e "$GRADLE_USER_HOME/caches/modules-2/files-2.1" ]]; then
    ln -s "$HOME/.gradle/caches/modules-2/files-2.1" "$GRADLE_USER_HOME/caches/modules-2/files-2.1"
  fi
  for meta in "$HOME/.gradle/caches/modules-2/metadata-"*; do
    if [[ -e "$meta" && ! -e "$GRADLE_USER_HOME/caches/modules-2/$(basename "$meta")" ]]; then
      cp -r "$meta" "$GRADLE_USER_HOME/caches/modules-2/"
    fi
  done
  CACHED_GRADLE_BIN="$(ls "$HOME"/.gradle/wrapper/dists/gradle-9.9.1-bin/*/gradle-9.9.1/bin/gradle 2>/dev/null | head -n 1 || true)"
  if [[ -n "$CACHED_GRADLE_BIN" && -x "$CACHED_GRADLE_BIN" ]]; then
    "$CACHED_GRADLE_BIN" --offline --no-daemon "${GRADLE_ARGS[@]}"
  else
    ./gradlew --offline --no-daemon "${GRADLE_ARGS[@]}"
  fi
else
  ./gradlew --offline "${GRADLE_ARGS[@]}" || ./gradlew "${GRADLE_ARGS[@]}"
fi

DEBUG_APK="$PROJECT_DIR/app/build/outputs/apk/debug/app-debug.apk"
RELEASE_APK="$PROJECT_DIR/app/build/outputs/apk/release/app-release.apk"

echo ""
echo "✅ Build completed successfully!"
echo "   Debug APK:   $DEBUG_APK"
echo "   Release APK: $RELEASE_APK"
echo ""
echo "To install onto a connected Android device via ADB:"
echo "   \"$ANDROID_HOME/platform-tools/adb\" install -r \"$DEBUG_APK\""
