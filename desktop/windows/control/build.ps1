param([switch]$UiTest)
$ErrorActionPreference='Stop'
$root=(Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$build=Join-Path $root 'build'
$framework=Join-Path $env:windir 'Microsoft.NET/Framework64/v4.0.30319'
$sdk=(Get-ChildItem 'C:/Program Files/dotnet/sdk/*/Roslyn/bincore/csc.dll' | Sort-Object LastWriteTime -Descending | Select-Object -First 1).FullName
$refs=@('mscorlib','System','System.Core','System.Security','System.Drawing','System.Windows.Forms','System.Web.Extensions','System.Xaml','WPF/WindowsBase','WPF/PresentationCore','WPF/PresentationFramework')|ForEach-Object { '/reference:'+(Join-Path $framework "$_.dll") }
$files='Main.cs','Appearance.cs','Data.cs','Statistics.cs','Sync.cs','Cloud.cs','SchemeZip.cs','Inference.cs'
$src=($files|ForEach-Object {Get-Content -Encoding utf8 -Raw -LiteralPath (Join-Path $PSScriptRoot $_)}) -join [Environment]::NewLine
Set-Content -LiteralPath "$build/FuxiControl.g.cs" -Value $src -Encoding utf8
$target=if($UiTest){'FuxiControl.test.exe'}else{'FuxiControl.exe'}
$define=if($UiTest){'/define:UI_TEST'}else{'/define:RELEASE'}
& dotnet $sdk /noconfig /nostdlib /target:winexe /optimize+ /platform:x64 /utf8output /deterministic+ /nologo $define "/win32icon:$root/windows/houtian.ico" "/out:$build/$target" $refs "$build/FuxiControl.g.cs"
if($LASTEXITCODE){throw 'FuxiControl failed to compile'}
Get-Item "$build/$target" |Format-Table Name,Length
