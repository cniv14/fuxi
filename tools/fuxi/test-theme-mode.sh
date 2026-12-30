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
    static ResourcePack pack(String name){
        var colors=Collections.nCopies(9,0);
        return new ResourcePack(new File("."),name,Map.of(),null,null,null,null,
            List.of(new InterfaceTheme(name,colors,colors)),name,List.of(),null,true,
            Map.of(),null,new FeedbackSpec());
    }
    public static void main(String[] args) throws Exception{
        var c=new Context();
        var packs=ResourcePacks.INSTANCE;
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
