#!/usr/bin/env bash
# After :app:compileReleaseKotlin, using the same JDK and Gradle as smoke.sh.
set -euo pipefail
cd "$(dirname "$0")/../.."
dir=$(mktemp -d)
trap 'rm -rf "$dir"' EXIT
classes="$PWD/app/build/intermediates/built_in_kotlinc/release/compileReleaseKotlin/classes"
lib="$GRADLE_HOME/lib"
cp="$classes:$lib/kotlin-stdlib-2.3.21.jar:$lib/kotlinx-coroutines-core-jvm-1.10.2.jar"
"$JAVA_HOME/bin/java" -cp "$lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -classpath "$cp" -Xfriend-paths="$classes" tools/fuxi/CloudConsentSmoke.kt -d "$dir/check.jar"
"$JAVA_HOME/bin/java" -cp "$cp:$dir/check.jar" cn.fuxi.input.fuxi.CloudConsentSmokeKt
