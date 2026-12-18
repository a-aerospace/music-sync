$ErrorActionPreference='Stop'
Set-Location $PSScriptRoot
$assembly=[Reflection.Assembly]::LoadFrom((Resolve-Path dist\MusicSync.exe).Path)
$unpack=$assembly.GetType('MusicSync').GetMethod('Unpack',[Reflection.BindingFlags]'Static,NonPublic')
$data=[IO.File]::ReadAllBytes((Resolve-Path dist\MusicSync.zip).Path)
$digest='sha256:'+(Get-FileHash dist\MusicSync.zip).Hash.ToLowerInvariant()
$v=[version]((Get-Content windows.version -Raw).Trim()+'.0')
function Test-PackageValidation($version,$expectSuccess){
    $dir=(New-Item -ItemType Directory "dist\test-$([guid]::NewGuid())").FullName
    try{
        $unpack.Invoke($null,@($data,$digest,$dir,$version))
        if(!$expectSuccess){throw 'Invalid package accepted'}
    }catch{
        if($expectSuccess -or $_.Exception.GetBaseException() -isnot [IO.InvalidDataException]){throw}
    }finally{Remove-Item -LiteralPath $dir -Force -Recurse}
}
Test-PackageValidation $v $true
Test-PackageValidation ([version]'0.0.0.0') $false
$data[0]=$data[0] -bxor 1
Test-PackageValidation $v $false
'Package validation passed'

