"""Build standalone x64 MSI packages with Windows Python 3.12 and native WPF."""
from pathlib import Path

import hashlib
import json
import os
import shutil
import subprocess

import uuid

import msilib as msi
from msilib import schema, sequence, add_data

ROOT = Path(__file__).resolve().parents[1]
BUILD = ROOT/"build"
WORK = BUILD/"msi"
DIST = BUILD/"installers"
STAGE = BUILD/"stage"
UPGRADE = "{F198A78D-404C-4DAE-AC4E-CE7AD4B6A0D1}"
CLSID = "{7B1D0D44-C482-47C1-B602-43806E1C5519}"


def digest(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f,"sha256").hexdigest()


def key(name):
    return "F"+hashlib.sha256(name.encode()).hexdigest()[:24]


def guid(name):
    return "{"+str(uuid.uuid5(uuid.UUID(UPGRADE),name)).upper()+"}"


def cabinet(label, entries):
    target = WORK/(label+".cab")
    manifest = [(name,file.stat().st_size,digest(file)) for name,file in entries.items()]
    stamp = target.with_suffix(".json")
    state = json.dumps(manifest,indent=2)
    if not (target.exists() and stamp.exists() and stamp.read_text()==state):
        print("Packing",label,flush=True)
        lines = [".OPTION EXPLICIT",".Set Cabinet=ON",".Set Compress=ON",
                 ".Set CompressionType=MSZIP",".Set CabinetNameTemplate="+target.name,
                 ".Set DiskDirectoryTemplate=.",".Set MaxDiskSize=0",".Set MaxCabinetSize=0",
                 ".Set FolderSizeThreshold=0",".Set RptFileName="+label+".rpt",
                 ".Set InfFileName="+label+".inf"]
        # MakeCab's DDF parser uses the current Windows ANSI code page.
        lines.extend(f'"{src}" {key(name)}' for name,src in entries.items())
        spec = target.with_suffix(".ddf")
        spec.write_text("\n".join(lines)+"\n",encoding="mbcs")
        with target.with_suffix(".log").open("wb") as log:
            subprocess.run(["makecab.exe","/V1","/F",spec.name],cwd=WORK,
                           stdout=log,stderr=subprocess.STDOUT,check=True)
        stamp.write_text(state)
    print(label,len(entries),target.stat().st_size,flush=True)
    return target,entries


def public_style():
    # Initialize cold-start vocabulary from the distributed pinyin dictionary.
    # Do not ship any hashes or counts learned from the developer's messages.
    freq = {}
    with (STAGE/"dicts/pinyin.tsv").open(encoding="utf-8") as stream:
        for row in stream:
            _,word,_,score=row.rstrip().split("\t")
            if len(word)==2 and float(score)>1.0:
                freq[word]=max(freq.get(word,0),round(10*(float(score)-1)))
    out=WORK/"style-model.tsv"
    with out.open("w",encoding="ascii",newline="\n") as fp:
        fp.write("fuxi-style-v1\n0.29 0 0 0 0 0\n")
        for word,n in sorted(freq.items()):
            code=14695981039346656037
            for byte in word.encode():
                code=((code^byte)*1099511628211)&((1<<64)-1)
            fp.write(f"{code:016x}\t{n}\t0\t0\n")
    return out


def base_files():
    stage()
    files={p.relative_to(STAGE).as_posix():p for p in sorted(STAGE.rglob("*")) if p.is_file()}
    files["data/style-model.tsv"]=public_style()
    return cabinet("Fuxi",files)


def build_msi(edition,cabs):
    version="0.2.13"
    product=guid(version+"/"+edition)
    title="Fuxi "+edition+" (x64)"
    output=DIST/"Fuxi-0.2.0-alpha.13-windows-x64.msi"
    db=msi.init_database(str(output),schema,title,product,version,"Fuxi")
    (WORK/"code.idt").write_bytes(b"\r\n\r\n936\t_ForceCodepage\r\n")
    del db
    from win32com.client import Dispatch
    data=Dispatch("WindowsInstaller.Installer").OpenDatabase(str(output),1)
    data.Import(str(WORK),"code.idt")
    data.Commit()
    del data
    db=msi.OpenDatabase(str(output),msi.MSIDBOPEN_TRANSACT)
    db.OpenView("UPDATE Property SET Value='2052' WHERE Property='ProductLanguage'").Execute(None)
    info=db.GetSummaryInformation(8)
    info.SetProperty(msi.PID_TEMPLATE,"x64;2052")
    info.SetProperty(msi.PID_CODEPAGE,936)
    info.SetProperty(msi.PID_PAGECOUNT,500)
    info.Persist()
    del info
    add_data(db,"Property",[("ALLUSERS","1"),("UpgradeCode",UPGRADE),("ARPPRODUCTICON","AppIcon"),
        ("ARPNOMODIFY","1"),("SecureCustomProperties","OLDVERSION;NEWVERSION")])
    add_data(db,"Upgrade",[(UPGRADE,None,version,None,512,None,"OLDVERSION"),
                            (UPGRADE,version,None,None,2,None,"NEWVERSION")])
    add_data(db,"LaunchCondition",[("VersionNT64","需要 64 位 Windows。"),
                                    ("Installed OR NOT NEWVERSION","已安装更高版本的伏羲。")])
    add_data(db,"Icon",[("AppIcon",msi.Binary(str(STAGE/"houtian.ico")))])
    add_data(db,"Feature",[("Main",None,title,None,1,1,"INSTALLDIR",0)])
    add_data(db,"Directory",[("TARGETDIR",None,"SourceDir"),("ProgramFiles64Folder","TARGETDIR","."),
        ("ProgramMenuFolder","TARGETDIR","."),("INSTALLDIR","ProgramFiles64Folder","Fuxi")])
    folders={"":"INSTALLDIR"}
    def directory(path):
        if path not in folders:
            parent,_,leaf=path.rpartition("/")
            token="D"+key(path)
            add_data(db,"Directory",[(token,directory(parent),leaf)])
            folders[path]=token
        return folders[path]
    sequence_no=total=0
    manifest={}
    for disk,(cab,entries) in enumerate(cabs,1):
        for name,path in entries.items():
            token=key(name)
            component="C"+token
            parent,_,file=name.rpartition("/")
            sequence_no+=1
            size=path.stat().st_size
            total+=size
            manifest[name]=digest(path)
            add_data(db,"Component",[(component,guid(name),directory(parent),256,None,token)])
            add_data(db,"FeatureComponents",[("Main",component)])
            short=f"FX{sequence_no:06d}"
            if path.suffix and path.suffix[1:4].isalnum(): short+="."+path.suffix[1:4].upper()
            add_data(db,"File",[(token,component,short+"|"+file,size,None,None,512,sequence_no)])
        add_data(db,"Media",[(disk,sequence_no,None,"#"+cab.name,None,None)])
        msi.add_stream(db,cab.name,str(cab))
    server=key("FuxiTextService.dll")
    reg="Software\\Classes\\CLSID\\"+CLSID+"\\InprocServer32"
    add_data(db,"Registry",[("Server",2,reg,None,"[#"+server+"]","C"+server),
                            ("Apartment",2,reg,"ThreadingModel","Apartment","C"+server)])
    settings=key("FuxiControl.exe")
    add_data(db,"Shortcut",[("SettingsLink","ProgramMenuFolder","FUXICFG|伏羲配置中心","C"+settings,
                    "[#"+settings+"]",None,"伏羲输入法设置与打字统计",None,"AppIcon",0,1,"INSTALLDIR")])
    add_data(db,"Binary",[("TsfActions",msi.Binary(str(WORK/"FuxiTsfInstall.dll")))])
    execute=[row for row in sequence.InstallExecuteSequence if row[0] not in
             {"RemoveExistingProducts","LaunchConditions"}]
    execute.extend([("LaunchConditions",None,300),("RemoveExistingProducts","OLDVERSION",1510)])
    # Schedule rollback before the operation it compensates. Administrative
    # extraction and UI-only actions must never register a text service.
    actions=[]
    for action,entry,rollback,condition,order in [
        ("UndoRemove","RegisterFuxi",True,'REMOVE~="ALL"',2480),
        ("RemoveFuxi","UnregisterFuxi",False,'REMOVE~="ALL"',2490),
        ("UndoAdd","UnregisterFuxi",True,"NOT Installed",5480),
        ("AddFuxi","RegisterFuxi",False,'NOT (REMOVE~="ALL")',5490)]:
        if entry=="RegisterFuxi":
            actions.append(("Set"+action,51,action,"[#"+key("FuxiBrand.dll")+"]"))
            execute.append(("Set"+action,condition,order-1))
        actions.append((action,3073+(256 if rollback else 0),"TsfActions",entry))
        execute.append((action,condition,order))
    add_data(db,"CustomAction",actions)
    add_data(db,"InstallExecuteSequence",execute)
    add_data(db,"InstallUISequence",[("FindRelatedProducts",None,200),("LaunchConditions",None,300),
        ("CostInitialize",None,800),("FileCost",None,900),("CostFinalize",None,1000),("ExecuteAction",None,1300)])
    add_data(db,"AdminExecuteSequence",sequence.AdminExecuteSequence)
    add_data(db,"AdminUISequence",[("CostInitialize",None,800),("FileCost",None,900),
                                  ("CostFinalize",None,1000),("ExecuteAction",None,1300)])
    db.Commit()
    del db
    (WORK/(edition+".json")).write_text(json.dumps(manifest,indent=2))
    print(output,output.stat().st_size,"bytes, installed",total,flush=True)



def stage():
    import struct
    import pefile
    if STAGE.exists():
        shutil.rmtree(STAGE)
    raw=ROOT.parent/"app/src/main/res/raw"
    tables=STAGE/"dicts"
    tables.mkdir(parents=True)
    data=STAGE/"data"
    data.mkdir()
    for p in (ROOT/"fork/data").glob("*.yaml"):
        shutil.copy2(p,data)
    with (tables/"pinyin.tsv").open("wb") as output:
        buf=(raw/"fuxi_pinyin.fxd").read_bytes()
        magic,n=struct.unpack_from("<4sI",buf)
        assert magic==b"FXP1"
        pool=8+n*12
        for offset,score,cl,kind,wl in struct.iter_unpack("<IfBBH",buf[8:pool]):
            start=pool+offset
            code=buf[start:start+cl]
            word=buf[start+cl:start+cl+wl]
            output.write(b"%s\t%s\t%s\t%.9g\n"%(code,word,b"correction" if kind else b"full",score))
        output.write((raw/"extra_pinyin.tsv").read_bytes())
    (tables/"wubi86.tsv").write_bytes((raw/"fuxi_wubi86.tsv").read_bytes()+(raw/"extra_wubi.tsv").read_bytes())
    shutil.copyfile(raw/"fuxi_english.tsv",tables/"english.tsv")
    for name in ("ui.ini","houtian.ico","xiantian.ico","houtian-40.png","xiantian-40.png"):
        shutil.copy2(ROOT/"windows"/name,STAGE)
    licenses=STAGE/"licenses"
    licenses.mkdir()
    for p in raw.glob("*_license.txt"):
        shutil.copy2(p,licenses)
    shutil.copy2(ROOT/"librime/LICENSE",licenses/"librime.txt")
    toolchain=Path(os.environ["TOOLCHAIN"])
    license_dir=toolchain/"share/licenses"
    for suffix in ("boost","gcc","gcc-libs","libwinpthread","winpthreads","leveldb","yaml-cpp","opencc","marisa","snappy","xxhash","zstd","lz4","libiconv","bzip2","zlib","libdeflate"):
        if (license_dir/suffix).is_dir():
            shutil.copytree(license_dir/suffix,licenses/suffix,dirs_exist_ok=True)
    dlls={p.name.lower():p for p in (toolchain/"bin").glob("*.dll")}
    def copy(p):
        target=STAGE/p.name
        if target.exists(): return
        shutil.copy2(p,target)
        if p.name=="FuxiControl.exe": return
        exe=pefile.PE(str(target),fast_load=True)
        assert exe.FILE_HEADER.Machine==0x8664
        exe.parse_data_directories(directories=[pefile.DIRECTORY_ENTRY["IMAGE_DIRECTORY_ENTRY_IMPORT"]])
        for item in getattr(exe,"DIRECTORY_ENTRY_IMPORT",[]):
            dep=item.dll.decode("ascii").lower()
            if dep in dlls: copy(dlls[dep])
        exe.close()
    for p in ("FuxiBrand.dll","FuxiControl.exe","FuxiTextService.dll","FuxiSync.dll"):
        copy(BUILD/p)
    copy(next((BUILD/"librime").rglob("libfuxi-rime.dll")))


if __name__=="__main__":
    WORK.mkdir(exist_ok=True)
    DIST.mkdir(exist_ok=True)
    build_msi("Lite",[base_files()])
