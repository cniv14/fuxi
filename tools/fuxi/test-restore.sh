#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
dir=$(mktemp -d)
trap 'rm -rf "$dir"' EXIT
lib="$GRADLE_HOME/lib"
"$JAVA_HOME/bin/java" -cp "$lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -no-stdlib -no-reflect -classpath "$lib/kotlin-stdlib-2.3.21.jar" \
    app/src/main/java/cn/fuxi/input/fuxi/BackupArchive.kt tools/fuxi/RestoreSmoke.kt -d "$dir/test.jar"
"$JAVA_HOME/bin/java" -cp "$lib/kotlin-stdlib-2.3.21.jar:$dir/test.jar" cn.fuxi.input.fuxi.RestoreSmokeKt "$dir"
