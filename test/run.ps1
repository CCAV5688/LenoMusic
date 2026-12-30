# Offline regression checks on an Android emulator selected by ANDROID_SERIAL.
$ErrorActionPreference = 'Stop'
if (!$env:ANDROID_SERIAL -or !$env:ANDROID_SERIAL.StartsWith('emulator-')) {
    throw 'Set ANDROID_SERIAL to the test emulator (e.g. emulator-5554).'
}
$root = Split-Path -Parent $PSScriptRoot
$src = Join-Path $root 'app\src\main\java\io\leno\music'
$tools = Join-Path $env:ANDROID_HOME 'build-tools\35.0.0'
$platform = Join-Path $env:ANDROID_HOME 'platforms\android-35\android.jar'
$adb = Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe'
$work = Join-Path $root 'build\tests'
New-Item -ItemType Directory -Path "$work\classes" -Force | Out-Null
& "$env:JAVA_HOME\bin\javac.exe" -encoding UTF-8 -source 8 -target 8 '-Xlint:-options' -bootclasspath "$platform;$tools\core-lambda-stubs.jar" -d "$work\classes" "$src\PlayOrder.java" "$src\Playlists.java" "$src\Lyrics.java" "$src\DailyMix.java" "$src\Catalog.java" "$src\Providers.java" "$src\Song.java" "$PSScriptRoot\CatalogTest.java"
if ($LASTEXITCODE) { throw 'Test compilation failed.' }
$classes = (Get-ChildItem "$work\classes" -Recurse -Filter *.class).FullName
& "$env:JAVA_HOME\bin\java.exe" -cp "$tools\lib\d8.jar" com.android.tools.r8.D8 --min-api 29 --lib $platform --output "$work\tests.zip" @classes
if ($LASTEXITCODE) { throw 'DEX compilation failed.' }
$remote = '/data/local/tmp/leno-' + [guid]::NewGuid().ToString() + '.zip'
& $adb push "$work\tests.zip" $remote
if ($LASTEXITCODE) { throw 'Could not send tests to emulator.' }
try {
    & $adb shell "chmod 444 $remote && CLASSPATH=$remote app_process /system/bin io.leno.music.CatalogTest"
    if ($LASTEXITCODE) { throw 'Android tests failed.' }
} finally {
    & $adb shell rm -f $remote
}
