package cn.fuxi.input.fuxi

import org.json.JSONObject

/** Shared preset resolver. Keep the original layout's toolbar, edit page and gestures. */
internal object DefaultPages {
    // Work on a freshly parsed copy. Legacy layout owns only full, never sibling pages.
    fun normalize(doc:JSONObject):JSONObject{
        val pages=if(doc.has("pages"))doc.getJSONObject("pages") else JSONObject()
        if(doc.has("layout")){
            require(!pages.has("full")) { "layout 与 pages.full 重复" }
            pages.put("full",doc.getJSONObject("layout"))
            doc.remove("layout")
            doc.put("pages",pages)
        }
        return pages
    }

    fun preset(target:String,name:String):KeyPage = when(target){
        "full" -> when(name){
            "nine" -> CustomLayout.nine.letters
            "qwerty" -> CustomLayout.default.letters
            else -> error("未知字母布局")
        }
        "minimal9","minimal26" -> {
            require(name==if(target=="minimal9")"nine" else "qwerty")
            CustomLayout.forInput("",true,target=="minimal9").letters
        }
        "numbers" -> {
            require(name=="numbers")
            CustomLayout.default.numbers
        }
        else -> error("未知布局页")
    }

    fun parse(doc:JSONObject):Map<String,KeyPage>{
        val pages=doc.getJSONObject("pages")
        return pages.keys().asSequence().associate { target ->
            val spec=pages.getJSONObject(target)
            require(spec.length()==1)
            target to preset(target,spec.get("preset") as String)
        }
    }

    fun resolve(pages:Map<String,KeyPage>,saved:String,simple:Boolean,nine:Boolean):CustomLayout{
        val native=CustomLayout.forInput(saved,simple,nine)
        if(!simple && saved.isNotEmpty())return native
        val target=if(!simple)"full" else if(nine)"minimal9" else "minimal26"
        val letters=pages[target] ?: native.letters
        val digits=if(simple)native.numbers else pages["numbers"] ?: native.numbers
        if(letters===native.letters && digits===native.numbers)return native
        return native.copy(letters=letters,numbers=digits)
    }
}
