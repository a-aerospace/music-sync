param([switch]$CompileOnly)
$ErrorActionPreference='Stop'
Set-Location $PSScriptRoot
New-Item -ItemType Directory -Force dist | Out-Null
$target=(Get-Content windows.version -Raw).Trim()
foreach($v in '0.6.0',$target){
    "[assembly:System.Reflection.AssemblyVersion(""$v.0"")]" | Set-Content dist\TestVersion.cs -Encoding ascii
    & "$env:windir\Microsoft.NET\Framework64\v4.0.30319\csc.exe" /nologo /platform:x64 /define:UPDATE_TEST /out:dist\TestLive.exe /r:System.Security.dll /r:System.IO.Compression.dll /r:System.Web.Extensions.dll dist\TestVersion.cs TestLiveUpdate.cs Updates.cs
    if($LASTEXITCODE){throw 'Test compilation failed'}
    if(!$CompileOnly){
        if(!$env:GH_TOKEN){throw 'Requires read access to the private release'}
        & .\dist\TestLive.exe $target
        if($LASTEXITCODE){throw 'Live updater test failed'}
    }
}
