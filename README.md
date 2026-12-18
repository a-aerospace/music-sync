# Music Sync

A Windows tray app that syncs downloaded iTunes purchases to a French Android music player over home Wi-Fi or USB. See [setup and pairing](README.txt) and the [French player guide](Guide-fr.txt).

## Windows build

Use 64-bit Windows with .NET Framework 4.8, Visual Studio 2022 Build Tools (C++ workload) and the Windows SDK. Run these commands in PowerShell from the repository root.

```powershell
.\BuildUsb.cmd
& "$env:windir\Microsoft.NET\Framework64\v4.0.30319\csc.exe" /nologo /platform:x64 /win32icon:MusicSync.ico /target:winexe /out:MusicSync.exe MusicSync.cs Tags.cs Wireless.cs LibraryMonitor.cs
```

Keep MusicUsb.dll beside MusicSync.exe.

## Android build

See [player notes](Player/README.md). Player/Build.ps1 expects a local .android-build directory at the repository root with the Microsoft JDK 17 in jdk-17.0.21.1+2, API 36 in android-36 and Windows Android Build Tools 36 in android-16. Adjust those paths for your machine. Run the script with PowerShell 7.

Keep the local test signing key backed up privately to preserve update compatibility. Music, pairing state, test keys and compiled packages are excluded.
