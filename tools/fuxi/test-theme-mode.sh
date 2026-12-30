#!/usr/bin/env bash
# Run after :app:compileReleaseJavaWithJavac with JDK 17, Android 36 and the smoke-test classpath.
set -eu
cd "$(dirname "$0")/../.."
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
cp="$tmp:app/build/intermediates/built_in_kotlinc/release/compileReleaseKotlin/classes:app/build/intermediates/javac/release/compileReleaseJavaWithJavac/classes:$JSON_JAR:$KOTLIN_STDLIB:$ANDROID_HOME/platforms/android-36/android.jar"
# Replace only Android services used by the production preferences and selection code.
cat >"$tmp/Color.java" <<'EOF'
package android.graphics;
public class Color {
    public static int parseColor(String hex){ return 0xff000000 | Integer.parseInt(hex.substring(1),16); }
}
EOF
cat >"$tmp/LruCache.java" <<'EOF'
package android.util;
public class LruCache<K,V>{ public LruCache(int size){} public V remove(K key){return null;} }
EOF
cat >"$tmp/Context.java" <<'EOF'
package android.content;
import java.lang.reflect.Proxy;
import java.util.*;
public class Context {
    public java.io.File getExternalFilesDir(String type){return new java.io.File(System.getProperty("test.root"),"external");}
    public java.io.File getNoBackupFilesDir(){return new java.io.File(System.getProperty("test.root"),"private");}
    private final Map<String,Map<String,Object>> stores=new HashMap<>();
    public SharedPreferences getSharedPreferences(String name,int mode){
        var values=stores.computeIfAbsent(name,k->new HashMap<>());
        var loader=getClass().getClassLoader();
        return (SharedPreferences)Proxy.newProxyInstance(loader,new Class[]{SharedPreferences.class},(proxy,m,a)->{
            switch(m.getName()){
                case "getAll": return new HashMap<>(values);
                case "contains": return values.containsKey(a[0]);
                case "edit":
                    var pending=new HashMap<String,Object>();
                    return Proxy.newProxyInstance(loader,new Class[]{SharedPreferences.Editor.class},(e,method,args)->{
                        if(method.getName().equals("apply") || method.getName().equals("commit")){
                            pending.forEach((k,v)->{if(v==null)values.remove(k);else values.put(k,v);});
                            return method.getName().equals("commit")?Boolean.TRUE:null;
                        }
                        pending.put((String)args[0],args.length==1?null:args[1]);
                        return e;
                    });
                default: return values.getOrDefault(a[0],a[1]);
            }
        });
    }
}
EOF
cat >"$tmp/Mode.java" <<'EOF'
import android.content.Context;
import cn.fuxi.input.fuxi.*;
import java.util.*;
import java.io.File;
import java.nio.file.Files;
class Mode {
    static void archives(ResourcePacks packs,File dir)throws Exception{
        var check=ResourcePacks.class.getDeclaredMethod("checkDirectory",File.class);
        check.setAccessible(true);
        Files.createDirectories(dir.toPath());
        var archive=new File(dir,"import.zip");
        for(boolean stored:new boolean[]{true,false}){
            try(var out=new java.util.zip.ZipOutputStream(Files.newOutputStream(archive.toPath()))){
                var file=new java.util.zip.ZipEntry("pack.json");
                byte[] data="{}".getBytes();
                if(stored){
                    var crc=new java.util.zip.CRC32();
                    crc.update(data);
                    file.setMethod(0);file.setSize(data.length);file.setCrc(crc.getValue());
                }
                out.putNextEntry(file);out.write(data);out.closeEntry();
                out.putNextEntry(new java.util.zip.ZipEntry("art.png"));out.write(data);out.closeEntry();
            }
            assert check.invoke(packs,archive).equals(2);
            var good=Files.readAllBytes(archive.toPath());
            var buffer=java.nio.ByteBuffer.wrap(good).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            int central=buffer.getInt(good.length-6);
            for(int at:new int[]{6,8,14,18,22,central+34,-1,-2}){
                var bad=good.clone();
                if(at>=0)bad[at]^=1;
                else {
                    // Keep both sizes consistent but consume part of the second header or directory.
                    var b=java.nio.ByteBuffer.wrap(bad).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                    int size=at==-1?central-39:central;
                    b.putInt(central+20,size).putInt(18,size);
                    if(stored)b.putInt(central+24,size).putInt(22,size);
                }
                Files.write(archive.toPath(),bad);
                try{
                    check.invoke(packs,archive);
                    throw new AssertionError("accepted contradictory local header at "+at);
                }catch(java.lang.reflect.InvocationTargetException e){
                    if(!(e.getCause() instanceof IllegalArgumentException))throw e;
                }
            }
        }
        for(String folder:List.of("collection","templates")){
            for(File example:new File("docs/packs/"+folder).listFiles((d,n)->n.endsWith(".zip"))){
                try(var zip=new java.util.zip.ZipFile(example)){
                    assert check.invoke(packs,example).equals(zip.size());
                }
            }
        }
        System.out.println("Theme ZIP stored, streamed, overlap and bundled examples OK");
    }
    static ResourcePack pack(String name){
        var colors=Collections.nCopies(9,0);
        return new ResourcePack(new File("."),name,Map.of(),null,null,null,null,
            List.of(new InterfaceTheme(name,colors,colors)),name,List.of(),null,true,
            Map.of(),null,new FeedbackSpec());
    }
    static void studio(File dir) throws Exception {
        var parent=new File(dir,"revisions");
        var first=new File(parent,"theme-first");
        assert first.mkdirs();
        var manifest=first.toPath().resolve("pack.json");
        Files.writeString(manifest,"v1");
        Files.writeString(first.toPath().resolve("clip.mp4"),"fixture");
        var history=new StudioRevision.History(new StudioRevision(first,Map.of("pack.json","v1")));
        kotlin.jvm.functions.Function2<File,File,kotlin.Unit> share=(src,dest)->{
            try { Files.createLink(dest.toPath(),src.toPath()); }
            catch(Exception ex){throw new RuntimeException(ex);}
            return kotlin.Unit.INSTANCE;
        };
        kotlin.jvm.functions.Function1<File,String> validate=root->{
            try {
                var value=Files.readString(root.toPath().resolve("pack.json"));
                assert Files.readString(root.toPath().resolve("clip.mp4")).equals("fixture");
                if(value.equals("invalid"))throw new IllegalArgumentException();
                return value;
            }catch(java.io.IOException ex){throw new RuntimeException(ex);}
        };
        var next=Map.of("pack.json","v2");
        assert history.patch(next,share,validate).equals("v2");
        var active=history.getCurrent();
        assert history.patch(next,share,validate).equals("v2") && history.getCurrent()==active;
        for(String text:List.of("invalid","x".repeat(32769),"",String.valueOf((char)0xd800))){
            try { history.patch(Map.of("pack.json",text),share,validate);throw new AssertionError(); }
            catch(Exception expected){}
        }
        try { history.patch(Map.of("pack.json","v3"),(a,b)->{throw new RuntimeException("disk full");},validate);throw new AssertionError(); }
        catch(RuntimeException expected){assert expected.getMessage().equals("disk full");}
        try { history.undo(root->{throw new IllegalArgumentException();});throw new AssertionError(); }
        catch(IllegalArgumentException expected){}
        assert history.getUndoable() && parent.list().length==2;
        assert validate.invoke(active.getRoot()).equals("v2") && Files.readString(manifest).equals("v1");
        assert history.undo(validate).equals("v1") && !history.getUndoable();
        assert parent.list().length==1;
        history.patch(next,share,validate);
        history.patch(Map.of("pack.json","v3"),share,validate);
        assert !first.exists() && parent.list().length==2;
        history.close();
        assert parent.list().length==0;
        System.out.println("Studio revision validation, failed writes, identical patches, undo and cleanup OK");
    }
    public static void main(String[] args) throws Exception{
        var c=new Context();
        var packs=ResourcePacks.INSTANCE;
        archives(packs,c.getNoBackupFilesDir());
        studio(c.getNoBackupFilesDir());
        var id="demo-1";
        var source=new File(c.getNoBackupFilesDir(),"fxpacks/"+id);
        assert source.mkdirs();
        var manifest=source.toPath().resolve("pack.json");
        Files.writeString(manifest,"first");
        packs.prepareDirectory(c,id);
        var original=packs.expose(c,source).toPath();
        assert original.endsWith(id);
        Files.writeString(original.resolve("pack.json"),"unpublished edits");
        Files.writeString(original.resolve("old.png"),"old image");
        var grants=c.getSharedPreferences("fx_visual_grants",0);
        grants.edit().putBoolean("demo-1/panel",true).putBoolean("demo-10/panel",true).apply();
        packs.remove(c,source);
        assert !source.exists() && !grants.contains("demo-1/panel") && grants.contains("demo-10/panel");
        assert source.mkdirs();
        Files.writeString(manifest,"second");
        packs.prepareDirectory(c,id);
        var fresh=packs.expose(c,source).toPath();
        assert !fresh.equals(original) && fresh.equals(packs.directory(c,id).toPath());
        assert Files.readString(fresh.resolve("pack.json")).equals("second");
        assert !Files.exists(fresh.resolve("old.png"));
        assert Files.readString(original.resolve("pack.json")).equals("unpublished edits");
        Files.writeString(fresh.resolve("pack.json"),"draft");
        packs.expose(c,source);
        assert Files.readString(fresh.resolve("pack.json")).equals("draft");
        var other=source.toPath().resolveSibling("demo-2");
        Files.createDirectory(other);
        Files.createSymbolicLink(packs.directory(c,"demo-2").toPath(),original);
        try { packs.expose(c,other.toFile());throw new AssertionError("linked folder accepted"); }
        catch(IllegalArgumentException expected){}
        System.out.println("Reinstall, preserved drafts, resource isolation and linked folder rejection OK");
        var day=Collections.nCopies(9,0xff123456);
        var preset=new InterfaceTheme("我的配色",day,day);
        var edited=new InterfaceTheme("我的配色",day,Collections.nCopies(9,0xfffedcba));
        var doc=new org.json.JSONObject();
        packs.applyPalette(doc,preset);
        packs.applyPalette(doc,edited);
        packs.applyPalette(doc,edited);
        assert doc.getString("defaultTheme").equals("我的配色-1");
        assert doc.getJSONArray("themes").length()==2;
        assert doc.getJSONArray("themes").getJSONObject(1).getString("name").equals("我的配色");
        var options=new ArrayList<>(List.of(preset));
        packs.promotePalette(options,edited);
        packs.promotePalette(options,edited);
        assert options.size()==2 && options.get(1).equals(preset);
        assert options.get(0).getName().equals("我的配色-1") && options.get(0).getNight().equals(edited.getNight());
        while(options.size()<16)options.add(new InterfaceTheme("p"+options.size(),day,day));
        try { packs.promotePalette(options,new InterfaceTheme("extra",day,day));throw new AssertionError(); }
        catch(IllegalArgumentException expected){}
        assert options.size()==16 && options.contains(preset);
        var s=InterfaceState.INSTANCE;
        var p=c.getSharedPreferences("fuxi",0);
        var a=pack("demo-1");
        var b=pack("demo-2");
        s.select(c,a,false,false);
        var layoutDoc=new org.json.JSONObject("{layout:{preset:'nine'},pages:{minimal9:{preset:'nine'},numbers:{rows:[{keys:['9','8','7','6','5','4','3','2','1','0','⌫','↵','ABC']}]}}}");
        layoutDoc.put("api",2).put("id","demo").put("version",1);
        var decode=ResourcePacks.class.getDeclaredMethod("layout",org.json.JSONObject.class,String.class);
        decode.setAccessible(true);
        assert decode.invoke(packs,layoutDoc.getJSONObject("layout"),"full").equals(CustomLayout.Companion.getNine().getLetters());
        assert !decode.invoke(packs,layoutDoc.getJSONObject("pages").getJSONObject("numbers"),"numbers").equals(CustomLayout.Companion.getDefault().getNumbers());
        packs.saveLayout(c,layoutDoc);
        assert layoutDoc.has("layout");
        var prefs=new FuxiPrefs(c);
        LayoutPickerKt.useLayout(prefs,CustomLayout.Companion.getDefault(),List.of());
        packs.saveLayout(c,layoutDoc);
        Files.writeString(manifest,layoutDoc.toString());
        var loaded=new org.json.JSONObject(Files.readString(manifest)).getJSONObject("pages");
        assert decode.invoke(packs,loaded.getJSONObject("full"),"full").equals(CustomLayout.Companion.getDefault().getLetters());
        assert decode.invoke(packs,loaded.getJSONObject("numbers"),"numbers").equals(CustomLayout.Companion.getDefault().getNumbers());
        var pages=DefaultPages.INSTANCE.parse(layoutDoc);
        assert pages.get("full").equals(CustomLayout.Companion.getDefault().getLetters());
        assert pages.get("numbers").equals(CustomLayout.Companion.getDefault().getNumbers());
        assert pages.containsKey("minimal9") && !layoutDoc.has("layout");
        LayoutPickerKt.useLayout(prefs,CustomLayout.Companion.getNine(),List.of());
        packs.saveLayout(c,layoutDoc);
        assert DefaultPages.INSTANCE.parse(layoutDoc).get("full").equals(CustomLayout.Companion.getNine().getLetters());
        System.out.println("Explicit preset overrides and legacy sibling pages OK");
        s.store(c).edit().putString("背景","other-1").putBoolean("mixed",true).apply();
        s.changeMode(c,true);
        assert s.owner(c).equals("demo-1") && s.mixed(c);
        assert s.store(c).getString("背景","").equals("other-1");
        assert p.getBoolean("minimal_keyboard",false);
        assert !ThemeParts.INSTANCE.wheel(c) && ThemeParts.INSTANCE.wheelConfigured(c);
        s.undo(c);
        assert !p.getBoolean("minimal_keyboard",true) && s.mixed(c);
        s.changeMode(c,true);
        s.select(c,b,false,false);
        assert !p.getBoolean("minimal_keyboard",true);
        s.select(c,a,false,false);
        assert p.getBoolean("minimal_keyboard",false);
        s.changeMode(c,false);
        s.select(c,a,false,false);
        assert !p.getBoolean("minimal_keyboard",true);
        System.out.println("Theme selection, mode, mixed components, version isolation and undo OK");
    }
}
EOF
javac -proc:none -cp "$cp" -d "$tmp" "$tmp"/*.java
java -ea -Dtest.root="$tmp" -cp "$cp" Mode
