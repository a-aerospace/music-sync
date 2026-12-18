param([switch]$Play)
$ErrorActionPreference='Stop'
Set-Location $PSScriptRoot
$tools=(Resolve-Path ..\.android-build).Path
$bin="$tools\android-16"
$java="$tools\jdk-17.0.21.1+2\bin"
$jar="$tools\android-36\android.jar"
function Invoke-BuildTool($exe) {
    & $exe @args
    if($LASTEXITCODE){throw "$exe failed"}
}
New-Item -ItemType Directory -Force build,build\classes | Out-Null
Invoke-BuildTool "$bin\aapt2.exe" compile --dir res -o build\res.zip
Invoke-BuildTool "$bin\aapt2.exe" link -I $jar -o build\raw.apk --manifest AndroidManifest.xml --java build build\res.zip
Invoke-BuildTool "$java\javac.exe" -encoding UTF-8 --release 8 -classpath $jar -d build\classes src\Player.java src\Playback.java src\Wireless.java src\WifiListener.java build\ca\musicsync\player\R.java
Invoke-BuildTool "$java\jar.exe" cf build\app.jar -C build\classes .
Invoke-BuildTool "$java\java.exe" -cp "$bin\lib\d8.jar" com.android.tools.r8.D8 --min-api 26 --lib $jar --output build build\app.jar
if($Play){
    & ./Play.ps1
    return
}
Invoke-BuildTool "$java\jar.exe" uf build\raw.apk -C build classes.dex
Invoke-BuildTool "$bin\zipalign.exe" -f 4 build\raw.apk build\aligned.apk
$key="$tools\player-test.jks"
if(!(Test-Path $key)){
    Invoke-BuildTool "$java\keytool.exe" -genkeypair -keystore $key -alias test -keyalg RSA -keysize 2048 -validity 10000 -storepass android -keypass android -dname "CN=Music Sync Local Test"
}
Invoke-BuildTool "$java\java.exe" -jar "$bin\lib\apksigner.jar" sign --ks $key --ks-pass pass:android --out ..\MusicSyncPlayer.apk build\aligned.apk
Invoke-BuildTool "$java\java.exe" -jar "$bin\lib\apksigner.jar" verify --verbose ..\MusicSyncPlayer.apk



