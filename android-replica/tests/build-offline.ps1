param([switch]$Live)
$ErrorActionPreference='Stop'
$PSNativeCommandUseErrorActionPreference=$true
$root=$PSScriptRoot
$app=Split-Path -Parent $root
$out="$app/build/offline"
$fixture="OfflineChecks"
$manifest="$root/OfflineManifest.xml"
if($Live){
 $out="$app/build/offline-live"
 $fixture="LiveOfflineChecks"
}
$bt='C:/Android/Sdk/build-tools/35.0.0'
$android='C:/Android/Sdk/platforms/android-35/android.jar'
New-Item -ItemType Directory -Force "$out/classes","$out/dex","$out/assets" | Out-Null
Copy-Item "$app/assets/reader-*","$app/assets/font-catalog.json" -Destination "$out/assets"
if($Live){
 # Local integration test only. Do not distribute the private test APK.
 Copy-Item "$app/assets/backend-private.json" -Destination "$out/assets"
 $liveManifest=(Get-Content $manifest -Raw).Replace('dogofflinechecks','doglivechecks').Replace('yuejie.OfflineChecks','yuejie.LiveOfflineChecks').Replace('android:debuggable="true"','android:usesCleartextTraffic="true"').Replace('<application ', '<uses-permission android:name="android.permission.INTERNET"/><application ')
 $manifest="$out/AndroidManifest.xml"
 $liveManifest | Set-Content $manifest -Encoding utf8
}
$sources=Get-ChildItem "$app/src" -Recurse -Filter *.java | ForEach-Object FullName
& javac -encoding UTF-8 -source 8 -target 8 -cp $android -d "$out/classes" "$root/$fixture.java" $sources
& "$bt/aapt2.exe" link -o "$out/unsigned.apk" -I $android -A "$out/assets" --manifest $manifest --min-sdk-version 24 --target-sdk-version 35
& jar cf "$out/checks.jar" -C "$out/classes" .
& "$bt/d8.bat" --lib $android --output "$out/dex" "$out/checks.jar"
& jar uf "$out/unsigned.apk" -C "$out/dex" classes.dex
& "$bt/zipalign.exe" -f 4 "$out/unsigned.apk" "$out/aligned.apk"
& "$bt/apksigner.bat" sign --ks "$app/signing/debug.keystore" --ks-pass pass:android --key-pass pass:android --out "$out/checks.apk" "$out/aligned.apk"
Write-Output "$out/checks.apk"
