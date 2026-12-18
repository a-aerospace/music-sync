
$ErrorActionPreference='Stop'
Set-Location $PSScriptRoot
$Version=(Get-Content windows.version -Raw).Trim()
if($Version -cnotmatch '^\d+\.\d+\.\d+$'){throw 'Use major.minor.patch'}
New-Item -ItemType Directory -Force dist | Out-Null
"[assembly:System.Reflection.AssemblyVersion(""$Version.0"")]" | Set-Content dist\Version.cs -Encoding ascii
& "$env:windir\Microsoft.NET\Framework64\v4.0.30319\csc.exe" /nologo /platform:x64 /win32icon:MusicSync.ico /target:winexe /out:dist\MusicSync.exe /r:System.Security.dll /r:System.IO.Compression.dll /r:System.Web.Extensions.dll dist\Version.cs MusicSync.cs Tags.cs Wireless.cs LibraryMonitor.cs Updates.cs
if($LASTEXITCODE){throw 'Compilation failed'}
Copy-Item MusicUsb.dll,README.txt,Guide-fr.txt dist -Force
Compress-Archive -Path dist\MusicSync.exe,dist\MusicUsb.dll,dist\README.txt,dist\Guide-fr.txt -DestinationPath dist\MusicSync.zip -Force

