#!/usr/bin/env bash
# Run with JDK 17, Gradle 9.6.1, mcs and mono. No SDK, WPF or network required.
set -euo pipefail
cd "$(dirname "$0")/../.."
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
lib="$GRADLE_HOME/lib"
cat >"$tmp/Runner.kt" <<'KT'
package cn.fuxi.input.fuxi
import java.io.File
fun main(args:Array<String>){
    for(path in args){
        val file=File(path)
        val dest=File(file.parentFile,"android-out")
        dest.writeText("previous")
        val data=file.readBytes()
        val valid=try { SchemeZip.save(data){ dest.outputStream() }; true }
            catch(e:IllegalArgumentException){ false }
        check(dest.readBytes().contentEquals(if(valid)data else "previous".toByteArray()))
        println(valid)
    }
}
KT
"$JAVA_HOME/bin/java" -cp "$lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -no-stdlib -no-reflect -classpath "$lib/kotlin-stdlib-2.3.21.jar" "$tmp/Runner.kt" \
    app/src/main/java/cn/fuxi/input/fuxi/SchemeZip.kt -d "$tmp/test.jar"
(
    cd desktop/windows/control
    echo 'using System;using System.IO;using System.Text;using System.Linq;using System.Collections.Generic;'
    cat SchemeZip.cs
    echo 'partial class Center {'
    sed -n '/^    static void WriteStream(/,/^    }$/p' Main.cs
    cat <<'CS'
    static void Main(string[] files){
        foreach(var path in files){
            var dest=Path.Combine(Path.GetDirectoryName(path),"windows-out");
            File.WriteAllText(dest,"previous");
            var data=File.ReadAllBytes(path);
            bool valid=true;
            try{SaveScheme(dest,data);}
            catch(InvalidDataException){valid=false;}
            catch(DecoderFallbackException){valid=false;}
            if(!File.ReadAllBytes(dest).SequenceEqual(valid?data:Encoding.UTF8.GetBytes("previous")))
                throw new Exception("destination mismatch");
            Console.WriteLine(valid);
        }
    }
}
CS
) >"$tmp/Test.cs"
mcs "$tmp/Test.cs"
python3 -B tools/fuxi/check_scheme_zip.py \
    "'$JAVA_HOME/bin/java' -cp '$tmp/test.jar:$lib/kotlin-stdlib-2.3.21.jar' cn.fuxi.input.fuxi.RunnerKt" \
    "mono '$tmp/Test.exe'"
