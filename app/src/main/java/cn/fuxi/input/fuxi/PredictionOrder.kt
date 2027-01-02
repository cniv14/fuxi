package cn.fuxi.input.fuxi

// Keep the first three tap targets fixed once the character pass is visible.
// If expansion finished before that frame, show the model's final order directly.
internal fun predictionOrder(visible:List<String>, ranked:List<String>):List<String>{
    if(visible.isEmpty() || visible.any{it[0] in 'a'..'z' || it.startsWith(" ")})return ranked.take(8)
    return (visible.take(3)+ranked+visible).distinct().take(8)
}
