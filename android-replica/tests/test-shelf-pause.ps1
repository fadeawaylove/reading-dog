# Build the app first. Keep host-only database/UI substitutes off the Android classpath.
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$true
$root=Split-Path -Parent $PSScriptRoot
$out=New-Item -ItemType Directory -Force "$PSScriptRoot/shelf-pause-build"
$cp="$root/touch-build/classes;$root/../backend/build/lib/json.jar;C:/Android/Sdk/platforms/android-35/android.jar"
javac --release 8 -encoding UTF-8 -cp $cp -d $out.FullName "$PSScriptRoot/jvm/ShelfPauseChecks.java" "$root/src/com/example/yuejie/ShelfRefresher.java"
java -cp "$($out.FullName);$cp" com.example.yuejie.ShelfPauseChecks
