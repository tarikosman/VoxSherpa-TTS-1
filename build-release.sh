#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

# Initialize SDKMAN! (sdkman-init.sh is not nounset-safe)
export SDKMAN_DIR="${SDKMAN_DIR:-$HOME/.sdkman}"
if [[ ! -s "$SDKMAN_DIR/bin/sdkman-init.sh" ]]; then
    echo "Error: SDKMAN! not found at $SDKMAN_DIR/bin/sdkman-init.sh" >&2
    exit 1
fi

set +u
# shellcheck source=/dev/null
source "$SDKMAN_DIR/bin/sdkman-init.sh"

# AGP 8.12.0 + Gradle 8.13 require JDK 17+ to run Gradle (app compiles with Java 11 source/target).
if [[ -n "${JAVA_VERSION:-}" ]]; then
    sdk use java "$JAVA_VERSION"
else
    current_major=""
    if command -v java >/dev/null 2>&1; then
        current_major="$(java -version 2>&1 | awk -F '[".]' '/version/ {print ($2 == "1" ? $3 : $2); exit}')"
    fi
    if [[ -z "$current_major" || "$current_major" -lt 17 ]]; then
        jdk17="$(find "$SDKMAN_DIR/candidates/java" -maxdepth 1 -mindepth 1 -type d -printf '%f\n' 2>/dev/null | grep -E '^17\.' | sort -V | tail -n 1 || true)"
        if [[ -n "$jdk17" ]]; then
            sdk use java "$jdk17"
        else
            echo "Error: JDK 17+ is required for Gradle 8.13 / AGP 8.12.0, and no JDK 17 installation was found in $SDKMAN_DIR/candidates/java." >&2
            exit 1
        fi
    fi
fi
set -u

echo "Using Java:"
java -version

# Ensure Android SDK is discoverable via environment or local.properties
if [[ -z "${ANDROID_HOME:-}" && -z "${ANDROID_SDK_ROOT:-}" ]]; then
    if [[ -f "$SCRIPT_DIR/local.properties" ]]; then
        sdk_dir="$(grep -E '^sdk\.dir=' "$SCRIPT_DIR/local.properties" | head -n 1 | cut -d'=' -f2- || true)"
        if [[ -n "$sdk_dir" && -d "$sdk_dir" ]]; then
            export ANDROID_HOME="$sdk_dir"
        fi
    fi
fi

if [[ -z "${ANDROID_HOME:-}" && -z "${ANDROID_SDK_ROOT:-}" ]]; then
    echo "Warning: ANDROID_HOME / ANDROID_SDK_ROOT is not set and local.properties sdk.dir was not found." >&2
fi

echo "Building release APK..."
./gradlew :app:assembleRelease "$@"

APK_PATH="$SCRIPT_DIR/app/build/outputs/apk/release/app-release.apk"
if [[ -f "$APK_PATH" ]]; then
    echo "Release APK built successfully: $APK_PATH"
    ls -lh "$APK_PATH"
else
    echo "Build finished, but expected APK was not found at: $APK_PATH" >&2
    exit 1
fi
