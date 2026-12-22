package cn.fuxi.input.fuxi

import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// Shared packet layout with Windows CNG: 12-byte IV, ciphertext, 16-byte tag.
internal object SyncCipher {
    fun crypt(key:SecretKey,data:ByteArray,seal:Boolean):ByteArray {
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        if(seal) {
            cipher.init(Cipher.ENCRYPT_MODE,key)
            check(cipher.iv.size==12)
            return cipher.iv+cipher.doFinal(data)
        }
        require(data.size>28) { "没有有效密文" }
        cipher.init(Cipher.DECRYPT_MODE,key,GCMParameterSpec(128,data,0,12))
        return try { cipher.doFinal(data,12,data.size-12) }
            catch(e:BadPaddingException) { error("密钥不匹配或密文损坏") }
    }
}
