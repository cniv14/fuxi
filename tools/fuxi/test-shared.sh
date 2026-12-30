#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
dir=$(mktemp -d)
trap 'rm -rf "$dir"' EXIT
export OPENBLAS_NUM_THREADS=1
python3 tools/fuxi/shared_lm.py tools/fuxi/shared_demo.jsonl "$dir/first.bin" --steps 20
python3 tools/fuxi/shared_lm.py tools/fuxi/shared_demo.jsonl "$dir/demo.bin" --resume "$dir/first.npz" --steps 40 --eval tools/fuxi/shared_eval.jsonl
classes="$PWD/app/build/intermediates/built_in_kotlinc/release/compileReleaseKotlin/classes"
lib="$GRADLE_HOME/lib"
cp="$JSON_JAR:$classes:$lib/kotlin-stdlib-2.3.21.jar:$lib/kotlinx-coroutines-core-jvm-1.10.2.jar"
"$JAVA_HOME/bin/java" -cp "$lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -classpath "$cp" -Xfriend-paths="$classes" tools/fuxi/SharedSmoke.kt -d "$dir/check.jar"
"$JAVA_HOME/bin/java" -cp "$cp:$dir/check.jar" cn.fuxi.input.fuxi.SharedSmokeKt "$dir/demo.bin"
python3 tools/fuxi/shared_lm.py tools/fuxi/shared_demo.jsonl "$dir/preferred.bin" --feedback tools/fuxi/shared_feedback.jsonl --eval tools/fuxi/shared_eval.jsonl
"$JAVA_HOME/bin/java" -cp "$cp:$dir/check.jar" cn.fuxi.input.fuxi.SharedSmokeKt "$dir/preferred.bin"
PYTHONPATH=tools/fuxi python3 -B - "$dir" <<'PY'
from pathlib import Path
import sys
from shared_lm import preferences
events = Path('tools/fuxi/shared_feedback.jsonl')
assert [r['id'] for r in preferences(events)] == ['1','5','6']
bad = Path(sys.argv[1])/'bad.jsonl'
for extra in ['{"id":"7","kind":"undo","target":"2"}', '{"id":"1","kind":"undo","target":"6"}']:
    bad.write_text(events.read_text('utf8')+'\n'+extra, encoding='utf8')
    try:
        preferences(bad)
    except (KeyError,ValueError):
        continue
    raise AssertionError('accepted repeated undo or duplicate ID')
print('Feedback replay OK')
PY
# Optional Linux/JNI pass. Supply the directory containing the host libfuxi.so.
if [[ -n "${FUXI_GRAPH_LIB:-}" ]]; then
    "$JAVA_HOME/bin/java" -cp "$lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
        -no-stdlib -no-reflect -classpath "$cp" -Xfriend-paths="$classes" \
        tools/fuxi/GraphReplay.kt -d "$dir/graph.jar"
    "$JAVA_HOME/bin/java" -Djava.library.path="$FUXI_GRAPH_LIB" -cp "$cp:$dir/graph.jar" \
        cn.fuxi.input.fuxi.GraphReplayKt "$dir" "$dir/demo.bin" "$dir/preferred.bin"
fi
python3 tools/fuxi/shared_lm.py tools/fuxi/shared_demo.jsonl "$dir/tuned.bin" \
    --finetune "$dir/demo.npz" --eval tools/fuxi/shared_holdout.jsonl \
    --feedback tools/fuxi/shared_feedback.jsonl --pair-weight .1 --steps 8 --lr .0001
"$JAVA_HOME/bin/java" -cp "$cp:$dir/check.jar" cn.fuxi.input.fuxi.SharedSmokeKt "$dir/tuned.bin"
