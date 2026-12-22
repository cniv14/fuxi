$ErrorActionPreference='Stop'
$env:PATH="$env:TOOLCHAIN\bin;$env:PATH"
$env:PYTHONUTF8="1"
New-Item -ItemType Directory -Force build/msi | Out-Null
python -m pip install pywin32 pefile
if ($LASTEXITCODE) { throw 'Windows packaging modules unavailable' }
& windows/control/build.ps1
& windows/control/build.ps1 -UiTest
g++ -std=c++17 -O2 -static -shared -s ../shared/profile_sync.cpp windows/clip_crypto.cpp -lbcrypt -o build/FuxiSync.dll
if ($LASTEXITCODE) { throw 'Profile sync failed' }
g++ -std=c++17 -Os -static -shared -s windows/msi_tsf.cpp -o build/msi/FuxiTsfInstall.dll -lmsi -lole32 -luuid
if ($LASTEXITCODE) { throw 'TSF actions failed' }
windres -I windows windows/brand.rc -O coff -o build/brand.o
if ($LASTEXITCODE) { throw 'Brand resource failed' }
ld -shared --entry 0 --no-insert-timestamp -o build/FuxiBrand.dll build/brand.o
if ($LASTEXITCODE) { throw 'Brand DLL failed' }
strip --strip-unneeded build/librime/bin/libfuxi-rime.dll
if ($LASTEXITCODE) { throw 'Unable to strip librime' }
python windows/package_msi.py
if ($LASTEXITCODE) { throw 'MSI creation failed' }
$msi=(Get-ChildItem build/installers/*.msi).FullName
$dest="$PWD\build\unpack"
$rc=Start-Process msiexec.exe -ArgumentList "/a `"$msi`" /qn TARGETDIR=`"$dest`" /L*v `"$PWD\build\msi.log`"" -Wait -PassThru
if($rc.ExitCode) {
  Get-Content build/msi.log -Tail 60
  throw "Extraction failed: $($rc.ExitCode)"
}
$root=(Get-ChildItem $dest -Filter FuxiTextService.dll -Recurse).Directory.FullName
if(!$root) {throw 'Missing TSF server'}
$manifest=Get-Content build/msi/Lite.json -Raw | ConvertFrom-Json -AsHashtable
foreach($name in $manifest.Keys) {
    if((Get-FileHash -Algorithm SHA256 "$root\$name").Hash -ne $manifest[$name]) { throw "MSI content mismatch: $name" }
}
Write-Host "MSI verified $($manifest.Count) files"
Copy-Item build/FuxiControl.test.exe $root
g++ -std=c++17 -O2 -static -I librime/src windows/composition_test.cpp -o "$root\composition_test.exe" -lole32 -loleaut32 -ladvapi32 -luser32 -lgdi32 -lshell32 -luuid
if ($LASTEXITCODE) { throw 'Test compilation failed' }
$env:PATH="$env:WINDIR\System32;$env:WINDIR"
Push-Location $root
try {
    $rc=Start-Process .\FuxiControl.test.exe -ArgumentList '--check' -PassThru -Wait
    if($rc.ExitCode) {
        if(Test-Path check-error.txt){Get-Content check-error.txt}
        throw "Settings test failed: $($rc.ExitCode)"
    }
    $env:LOCALAPPDATA="$root\check-data"
    .\composition_test.exe
    if($LASTEXITCODE){throw "Input smoke test failed: $LASTEXITCODE"}
} finally {Pop-Location}
$hash=(Get-FileHash -Algorithm SHA256 $msi).Hash.ToLowerInvariant()
"$hash  $(Split-Path $msi -Leaf)" | Tee-Object -Variable checksum
[IO.File]::WriteAllText("$msi.sha256",$checksum+"`n",[Text.Encoding]::ASCII)
