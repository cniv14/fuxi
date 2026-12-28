package cn.fuxi.input.fuxi

import org.json.JSONArray

/** Called for a packaged or built-in page in Settings. In the IME used only for local matching. */
internal object PanelGeometry {
    fun page(pack:ResourcePack):KeyPage {
        val target=pack.keyHtml?.panel ?: error("缺少面板目标")
        val name=when(target){
            "full"->"布局"
            "numbers"->"数字页"
            "minimal26"->"极简26"
            "minimal9"->"极简九宫"
            else->error("未知面板目标")
        }
        return pack.pages[name] ?: when(target){
            "full"->CustomLayout.default.letters
            "numbers"->CustomLayout.default.numbers
            else->CustomLayout.forInput("",true,target=="minimal9").letters
        }
    }
    fun encode(page:KeyPage):String {
        val cells=JSONArray()
        for(slot in page.slots(960,400)){
            val key=page[slot.pos]
            if(key.main=="Spacer")continue
            // Never use dynamic labels, custom captions, bindings or scheme names.
            val label=key.main.singleOrNull()?.takeIf { it in 'a'..'z' || it in '0'..'9' }?.toString().orEmpty()
            cells.put(JSONArray().put(slot.left).put(slot.top).put(slot.right-slot.left)
                .put(slot.bottom-slot.top).put(label))
        }
        return cells.toString()
    }
}
