#!/usr/bin/env bash
# Run production roll/scheduling bodies with a manually released, offline reply.
set -euo pipefail
cd "$(dirname "$0")/../.."
src=app/src/main/java/cn/fuxi/input/fuxi
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
{
cat <<'KT'
import kotlinx.coroutines.*
class Mode(val scheme:Scheme?)
class Scheme(val label:String)
data class Segment(val text:String)
data class Choices(val words:List<Segment>,val alternatives:Set<Segment> = emptySet(),val text:String=""){
 fun withSuggestions(list:List<Segment>,extra:List<Segment>)=Choices(list+extra)
}
class Preview(var rolling:Int=-1,var touching:Boolean=false,var browsing:Boolean=false,val nativeFrame:Frame?=null)
class Frame(val selected:Int)
object CloudProtocol { fun eligible(code:String,on:Boolean,personal:Boolean,latin:Boolean)=on && personal && !latin }
class Board(val serviceScope:CoroutineScope){
 val prefs=this;var pure=false;fun flag(k:String,d:Boolean)=true
 val profile=this; val io=Dispatchers.Default;fun priorities()=this;fun order(w:List<Segment>)=w
 val ime=this;var pending="abc";var serial=1L;var personal=true;var latin=false;var page=0
 lateinit var preview:Preview
 var choices:Choices?=Choices(listOf("a","b","c","d").map(::Segment))
 var cloudJob:Job?=null;val waiting=false;val movingWords=true
 fun menuWords()=choices!!.words
 var picked=""
 fun pick(word:Segment){picked=word.text}
 fun render(){}
 val CloudService=this
 val started=CompletableDeferred<Unit>()
 val reply=CompletableDeferred<Unit>()
 suspend fun suggest(p:Board,c:String,t:List<String>):List<Segment>{started.complete(Unit);reply.await();return listOf(Segment("cloud"))}
 suspend fun test(mode:Int):String{
 preview=Preview()
 scheduleCloud(1L,emptyList())
 started.await()
 when(mode){1->roll(2);2->personal=false;3->choices=choices!!.copy();4->preview.browsing=true}
 reply.complete(Unit)
 cloudJob!!.join()
 if(mode==1){roll(2,true);return picked}
 return menuWords()[2].text
 }
KT
sed -n '/^    private fun scheduleCloud(/,/^    }$/p;/^    fun roll(/,/^    }$/p' "$src/FuxiKeyboard.kt"
echo '}'
sed -n '/^internal fun cloudMenuAvailable/,+1p' "$src/CandidateViewport.kt"
cat <<'KT'
fun main()=runBlocking {
    withTimeout(15000) {
        val actual=(0..4).map { Board(this).test(it) }
        check(actual==listOf("cloud","c","c","c","c")) {
            "Unexpected third candidate (normal, rolling, private, replaced, browsing): $actual"
        }
        println("Delayed candidate and roll selection OK")
    }
}
KT
} > "$tmp/Race.kt"
lib="$GRADLE_HOME/lib"
cp="$lib/kotlin-stdlib-2.3.21.jar:$lib/kotlinx-coroutines-core-jvm-1.10.2.jar"
"$JAVA_HOME/bin/java" -cp "$lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -no-stdlib -no-reflect -classpath "$cp" "$tmp/Race.kt" -d "$tmp/race.jar"
"$JAVA_HOME/bin/java" -cp "$tmp/race.jar:$cp" RaceKt
