package cn.fuxi.input.fuxi

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import java.io.File
import java.util.zip.ZipFile

internal enum class FuxiPlugin(val pkg:String,val title:String,val flag:String,val link:String) {
    WALL("cn.fuxi.mpkg","动态壁纸 · MPKG","plugin_wall","https://github.com/cniv14/fuxi/releases"),
    VOICE("cn.fuxi.voice","离线语音","plugin_voice","https://github.com/cniv14/fuxi/releases/tag/v0.2.0-alpha.24");

    fun status(c:Context):String? {
        val pm=c.packageManager
        val info=try{pm.getPackageInfo(pkg,0)}catch(_:PackageManager.NameNotFoundException){return "尚未安装"}
        if(info.applicationInfo?.enabled!=true)return "已在系统中停用"
        if(pm.checkSignatures(c.packageName,pkg)!=PackageManager.SIGNATURE_MATCH)return "签名与主程序不一致"
        return when(this){
            WALL -> if(Intent().setClassName(pkg,"$pkg.ImportActivity").resolveActivityInfo(pm,0)?.enabled==true &&
                Intent().setClassName(pkg,"$pkg.RenderService").resolveSystemServiceCompat(pm)) null else "缺少导入或实时渲染组件"
            VOICE -> if(pm.resolveContentProvider("cn.fuxi.voice.asr",0)?.packageName==pkg)null else "缺少语音识别组件"
        }
    }
    private fun Intent.resolveSystemServiceCompat(pm:PackageManager)=pm.resolveService(this,0)?.serviceInfo?.enabled==true
    fun active(c:Context,p:FuxiPrefs)=p.flag(flag,true) && status(c)==null
}

internal class PluginArchive(val file:File,val summary:String){
    companion object{
        @Suppress("DEPRECATION")
        fun check(c:Context,uri:Uri):PluginArchive{
            val dir=File(c.cacheDir,"plugin-apks").apply{mkdirs()}
            dir.listFiles()?.filter{it.name.startsWith("install-") && it.lastModified()<System.currentTimeMillis()-3600000L}?.forEach{it.delete()}
            val file=File.createTempFile("install-",".apk",dir)
            try{
                require(uri.scheme=="content"){"请选择本机 APK 文件"}
                c.contentResolver.openInputStream(uri)!!.use{input->
                    file.outputStream().use{out->
                        val buf=ByteArray(65536)
                        var total=0L
                        while(true){
                            val size=input.read(buf)
                            if(size<0)break
                            total+=size
                            require(total<=512L*1024*1024){"文件超过 512 MiB"}
                            out.write(buf,0,size)
                        }
                    }
                }
                val abis=linkedSetOf<String>()
                try{
                    ZipFile(file).use{zip->
                        require(zip.getEntry("AndroidManifest.xml")!=null){"请选择 APK，不能使用压缩包或分包"}
                        for(entry in zip.entries()){
                            if(entry.name.startsWith("lib/") && entry.name.endsWith(".so"))
                                abis.add(entry.name.split('/')[1])
                        }
                    }
                }catch(e:java.io.IOException){error("文件损坏或下载不完整，请重新下载 APK")}
                require(abis.isEmpty()||Build.SUPPORTED_ABIS.any{it in abis}){"插件架构不匹配 · 需要 "+abis.joinToString()}
                val pm=c.packageManager
                val info=pm.getPackageArchiveInfo(file.path,PackageManager.GET_SIGNATURES)
                    ?: error("无法解析安装包或验证签名，请重新下载")
                val plugin=FuxiPlugin.values().firstOrNull{it.pkg==info.packageName} ?: error("不是伏羲壁纸或语音插件")
                val mine=pm.getPackageInfo(c.packageName,PackageManager.GET_SIGNATURES).signatures
                require(!mine.isNullOrEmpty() && mine.toSet()==info.signatures?.toSet()){"插件签名与伏羲主程序不一致"}
                if(Build.VERSION.SDK_INT>=24)require((info.applicationInfo?.minSdkVersion?:0)<=Build.VERSION.SDK_INT){"手机版本低于插件要求"}
                val old=try{pm.getPackageInfo(plugin.pkg,0)}catch(_:PackageManager.NameNotFoundException){null}
                if(old!=null){
                    require(pm.checkSignatures(c.packageName,plugin.pkg)==PackageManager.SIGNATURE_MATCH){"已安装的是另一签名，请先备份并处理旧插件"}
                    require(info.versionCode>=old.versionCode){"已安装更新版本，不能直接降级"}
                }
                val size=android.text.format.Formatter.formatFileSize(c,file.length())
                return PluginArchive(file,"${plugin.title}  ${info.versionName}  ·  $size\n签名与伏羲一致。请在系统安装器中确认。")
            }catch(e:Exception){file.delete();throw e}
        }
    }
}
