#!/usr/bin/env bash
# Host-side tests. Gradle 9.6.1 bundles Kotlin and coroutines.
set -euo pipefail
cd "$(dirname "$0")/../.."
: "${JAVA_HOME:?Set JAVA_HOME to a JDK 17 installation}"
: "${GRADLE_HOME:?Set GRADLE_HOME to the unpacked Gradle 9.6.1 distribution}"
: "${JSON_JAR:?Set JSON_JAR to org.json:json:20250517}"
tmpdir=$(mktemp -d)
trap 'rm -rf -- "$tmpdir"' EXIT
python3 tools/fuxi/sync_queries.py
python3 tools/fuxi/sample_limits.py
g++ -std=c++17 -O2 tools/fuxi/profile_sync_test.cpp -o "$tmpdir/test-sync"
"$tmpdir/test-sync"
src=app/src/main/java/cn/fuxi/input/fuxi
lib="$GRADLE_HOME/lib"
classpath="$JSON_JAR:$lib/kotlin-stdlib-2.3.21.jar:$lib/kotlinx-coroutines-core-jvm-1.10.2.jar"
pre=third_party/rime-prebuilt
: "${RIME_LIB:=/usr/lib/x86_64-linux-gnu}"
export LD_LIBRARY_PATH="$RIME_LIB:${LD_LIBRARY_PATH:-}"
extra=()
if [[ "${GPU_TEST:-0}" = 1 ]]; then
    extra=(app/src/main/cpp/compute.cpp -I"$GLES_INCLUDE" -l:libEGL.so.1 -l:libGL.so.1)
    export EGL_PLATFORM=surfaceless
fi
g++ -std=c++17 "${extra[@]}" -O2 -shared -fPIC -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" \
    -I"$pre/yaml-cpp/arm64-v8a/include" -I"$pre/boost/include" -I"$pre/librime/arm64-v8a/include" -Iapp/src/main/cpp/include \
    app/src/main/cpp/fuxi/android.cpp app/src/main/cpp/rime.cpp app/src/main/cpp/dependencies.cpp -l:libyaml-cpp.so.0.8 "$RIME_LIB/librime.so.1" -o "$tmpdir/libfuxi.so"
"$JAVA_HOME/bin/java" -cp "$lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -no-stdlib -no-reflect -classpath "$classpath" "$src"/{DefaultPages,KeyPulse,DeferredInput,VisualPress,SolidMesh,WaterVolume,SceneTexture,ScenePack,HexInput,SpellPath,ReverseCodes,Glide,DrawGesture,SettingsHistory,FuxiLayout,CandidateViewport,CustomLayout,FreeLayout,Student,NextTransformer,ModelFiles,FuxiEngine,NativeRime,NativeTables,SchemeFiles,SchemeUpdate,SchemeImport,Checkpoint,Punctuation,Segmentation,CloudProtocol,SchemeZip,LocalData,ThemeSpec,BackupArchive,ClipKey,SyncCipher,SpeechProtocol,SyncDelta,PhraseLearning}.kt \
    tools/fuxi/Smoke.kt tools/fuxi/ClipSelectionSmoke.kt tools/fuxi/DeleteDragSmoke.kt tools/fuxi/BackupMetadataSmoke.kt -d "$tmpdir/smoke.jar"
"$JAVA_HOME/bin/java" -Xmx64m -cp "$classpath:$tmpdir/smoke.jar" cn.fuxi.input.fuxi.BackupMetadataSmokeKt
"$JAVA_HOME/bin/java" -cp "$classpath:$tmpdir/smoke.jar" cn.fuxi.input.fuxi.DeleteDragSmokeKt
"$JAVA_HOME/bin/java" -cp "$classpath:$tmpdir/smoke.jar" cn.fuxi.input.fuxi.ClipSelectionSmokeKt
"$JAVA_HOME/bin/java" -Djava.library.path="$tmpdir" -cp "$classpath:$tmpdir/smoke.jar" \
    cn.fuxi.input.fuxi.SmokeKt "${FUXI_NATIVE_TEST:-$tmpdir}"
if [[ "${FUXI_SHARED_REPLAY:-0}" == 1 ]]; then
    FUXI_GRAPH_LIB="$tmpdir" bash tools/fuxi/test-shared.sh
fi
