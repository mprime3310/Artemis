#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.."

sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
android_jar="${ANDROID_JAR:-${sdk:?Set ANDROID_HOME or ANDROID_JAR}/platforms/android-34/android.jar}"
[[ -f "$android_jar" ]] || { echo "Missing SDK jar: $android_jar" >&2; exit 1; }
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
java_bin=${JAVA_HOME:+$JAVA_HOME/bin/}java
if command -v kotlinc >/dev/null; then
    compiler=(kotlinc)
    runtime=''
    args=(-include-runtime)
else
    # Offline fallback for a project already built with Gradle (e.g., an ARM chroot).
    cache=${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1
    jar() {
        local path
        path=$(find "$cache/$1/$2/$3" -name "$2-$3.jar" -print -quit)
        [[ -f "$path" ]] || { echo "Missing $2:$3; use kotlinc or populate the Gradle cache" >&2; return 1; }
        printf '%s' "$path"
    }
    version=2.0.21
    stdlib=$(jar org.jetbrains.kotlin kotlin-stdlib "$version")
    compiler_jar=$(jar org.jetbrains.kotlin kotlin-compiler-embeddable "$version")
    script_jar=$(jar org.jetbrains.kotlin kotlin-script-runtime "$version")
    trove=$(jar org.jetbrains.intellij.deps trove4j 1.0.20200330)
    coroutines=$(jar org.jetbrains.kotlinx kotlinx-coroutines-core-jvm 1.6.4)
    annotations=$(jar org.jetbrains annotations 13.0)
    compiler=("$java_bin" -cp "$compiler_jar:$stdlib:$script_jar:$trove:$coroutines:$annotations" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler)
    runtime=":$stdlib"
    args=(-no-stdlib -no-reflect)
fi
model=app/src/main/java/io/github/openvcam/model
"${compiler[@]}" "${args[@]}" -jvm-target 17 -classpath "$android_jar$runtime" -d "$work/checks.jar" \
    "$model"/{FramingState,AspectRatioPreset,CameraLensFilter,MediaModels}.kt tools/tests/FramingGeometryTest.kt
"$java_bin" -cp "$work/checks.jar:$android_jar$runtime" io.github.openvcam.model.FramingGeometryTestKt
