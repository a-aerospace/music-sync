# Invoked by Build.ps1 -Play after dex compilation
$bundle="$tools\bundletool.jar"
if((Get-FileHash $bundle).Hash -ne 'A099CFA1543F55593BC2ED16A70A7C67FE54B1747BB7301F37FDFD6D91028E29'){throw 'Expected bundletool 1.18.3'}
New-Item -ItemType Directory -Force build\play | Out-Null
Get-Content AndroidManifest.xml | Where-Object {$_ -notmatch 'REQUEST_INSTALL_PACKAGES|\.UpdateFile"|\.Updates"'} | Set-Content build\play\AndroidManifest.xml
Invoke-BuildTool "$bin\aapt2.exe" link --proto-format --rename-manifest-package ca.musicsync.player.play --version-code 9 --version-name 0.7 --replace-version -I $jar -o build\base.zip --manifest build\play\AndroidManifest.xml build\res.zip
$dir=New-Item -ItemType Directory "build\module-$([guid]::NewGuid())"
try {
    Expand-Archive build\base.zip $dir
    New-Item -ItemType Directory "$dir\manifest","$dir\dex" | Out-Null
    Move-Item "$dir\AndroidManifest.xml" "$dir\manifest"
    Copy-Item build\classes.dex "$dir\dex"
    Invoke-BuildTool "$java\jar.exe" cMf build\module.zip -C $dir .
} finally {Remove-Item -LiteralPath $dir.FullName -Recurse -Force}
$out='build\MusicSyncPlayer.aab'
Invoke-BuildTool "$java\java.exe" -jar $bundle build-bundle --modules=build/module.zip "--output=$out" --overwrite
$key="$tools\play-upload.p12"
$secret="$tools\play-upload.dpapi"
try {
    if(!(Test-Path $key) -and !(Test-Path $secret)){
        $env:MUSIC_UPLOAD_PASS=[Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
        ConvertTo-SecureString $env:MUSIC_UPLOAD_PASS -AsPlainText -Force | ConvertFrom-SecureString | Set-Content $secret
    }
    $env:MUSIC_UPLOAD_PASS=Get-Content $secret | ConvertTo-SecureString | ConvertFrom-SecureString -AsPlainText
    if(!(Test-Path $key)){
        Invoke-BuildTool "$java\keytool.exe" -genkeypair -keystore $key -storetype PKCS12 -alias upload -keyalg RSA -keysize 3072 -validity 10000 '-storepass:env' MUSIC_UPLOAD_PASS -dname "CN=Music Sync Upload"
    }
    Invoke-BuildTool "$java\jarsigner.exe" -keystore $key '-storepass:env' MUSIC_UPLOAD_PASS $out upload
    Invoke-BuildTool "$java\jarsigner.exe" -verify -strict -keystore $key '-storepass:env' MUSIC_UPLOAD_PASS $out upload
} finally {Remove-Item Env:MUSIC_UPLOAD_PASS -ErrorAction SilentlyContinue}
Invoke-BuildTool "$java\java.exe" -jar $bundle validate "--bundle=$out"
Copy-Item $out ..\MusicSyncPlayer.aab -Force

