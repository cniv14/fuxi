package cn.fuxi.input.fuxi

internal fun unicodeScalar(hex:String):String? {
    if(hex.length !in 1..6 || hex.any { it !in "0123456789abcdefABCDEF" }) return null
    val n=hex.toInt(16)
    if(n>0x10FFFF || n in 0xD800..0xDFFF) return null
    return String(Character.toChars(n))
}
