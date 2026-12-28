# Standalone build with the Android SDK. Android Studio can also open this directory.
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$sdk = $env:ANDROID_HOME
if (!$sdk) { $sdk = $env:ANDROID_SDK_ROOT }
if (!$sdk -or !$env:JAVA_HOME) { throw 'Set ANDROID_HOME and JAVA_HOME first.' }
$tools = Join-Path $sdk 'build-tools\35.0.0'
$platform = Join-Path $sdk 'platforms\android-35\android.jar'
$jdk = Join-Path $env:JAVA_HOME 'bin'
$src = Join-Path $root 'app\src\main'
$build = Join-Path $root 'build'
$work = Join-Path $build ([guid]::NewGuid().ToString())
New-Item -ItemType Directory -Force "$work\classes","$work\dex" | Out-Null
function Invoke-BuildStep($tool) {
    & $tool @args
    if ($LASTEXITCODE -ne 0) { throw "$tool failed ($LASTEXITCODE)" }
}
try {
    $manifest = Get-Content -Raw -Encoding UTF8 "$src\AndroidManifest.xml"
    $manifest.Replace('<manifest ', '<manifest package="io.leno.music" ') | Set-Content -Encoding UTF8 "$work\AndroidManifest.xml"
    Invoke-BuildStep "$tools\aapt2.exe" compile --dir "$src\res" -o "$work\res.zip"
    Invoke-BuildStep "$tools\aapt2.exe" link -I $platform --manifest "$work\AndroidManifest.xml" --java $work --min-sdk-version 29 --target-sdk-version 35 --version-code 2 --version-name 2.0 -o "$work\base.apk" "$work\res.zip"
    $sources = (Get-ChildItem -Recurse -Filter *.java -Path "$src\java",$work).FullName
    Invoke-BuildStep "$jdk\javac.exe" -encoding UTF-8 -source 8 -target 8 '-Xlint:-options' -bootclasspath "$platform;$tools\core-lambda-stubs.jar" -d "$work\classes" @sources
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    [IO.Compression.ZipFile]::CreateFromDirectory("$work\classes","$work\classes.jar")
    Invoke-BuildStep "$jdk\java.exe" -cp "$tools\lib\d8.jar" com.android.tools.r8.D8 --min-api 29 --lib $platform --output "$work\dex" "$work\classes.jar"
    $zip = [IO.Compression.ZipFile]::Open("$work\base.apk",'Update')
    try { [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip,"$work\dex\classes.dex",'classes.dex') | Out-Null }
    finally { $zip.Dispose() }
    Invoke-BuildStep "$tools\zipalign.exe" -f 4 "$work\base.apk" "$work\aligned.apk"
    $key = Join-Path $root '.leno-debug.jks'
    if (!(Test-Path $key)) {
        Invoke-BuildStep "$jdk\keytool.exe" -genkeypair -keystore $key -storepass android -keypass android -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=Android Debug,O=Android,C=US'
    }
    $apk = Join-Path $build 'LenoMusic.apk'
    Invoke-BuildStep "$jdk\java.exe" -jar "$tools\lib\apksigner.jar" sign --ks $key --ks-pass pass:android --out $apk "$work\aligned.apk"
    Invoke-BuildStep "$jdk\java.exe" -jar "$tools\lib\apksigner.jar" verify --verbose $apk
    Write-Output $apk
} finally {
    if ((Resolve-Path $work).Path.StartsWith("$build\")) { Remove-Item -Recurse -Force -LiteralPath $work }
}

