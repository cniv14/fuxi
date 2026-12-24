package cn.fuxi.input.fuxi

import java.security.MessageDigest
import java.text.Normalizer
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

internal object ClipKey {
    fun derive(input:String,user:String):ByteArray {
        val phrase=Normalizer.normalize(input.trim(),Normalizer.Form.NFC)
        require(phrase.codePointCount(0,phrase.length) in 8..128 && phrase.none { it.isISOControl() }) {
            "自定义口令需 8–128 个字符，建议使用多个不相关的词"
        }
        val chars=phrase.toByteArray().joinToString("") { (it.toInt() and 255).toString(16).padStart(2,'0') }.toCharArray()
        val spec=PBEKeySpec(chars,("Fuxi/clip/v1/"+user).toByteArray(),600000,256)
        chars.fill(' ')
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally { spec.clearPassword() }
    }

    fun check(key:ByteArray)=MessageDigest.getInstance("SHA-256").digest(key).take(4)
        .joinToString("") { (it.toInt() and 255).toString(16).padStart(2,'0') }.uppercase()
}
