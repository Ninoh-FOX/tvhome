#!/bin/sh
# Compila tvhome.apk
set -e
cd "$(dirname "$0")"
T=${ANDROID_TOOLCHAIN:-../android-toolchain}; BT=$T/build-tools/35.0.1; J=$T/platforms/android-35/android.jar
rm -rf out; mkdir -p out/c
$BT/aapt2 compile --dir res -o out/res.zip
$BT/aapt2 link -o out/u.apk --manifest AndroidManifest.xml -I $J --java out out/res.zip
javac -nowarn -Xlint:-options --release 11 -cp $J -d out/c src/local/tv/home/*.java out/local/tv/home/R.java
$BT/d8 --release --min-api 29 --lib $J --output out $(find out/c -name '*.class')
(cd out && zip -q -9 u.apk classes.dex)
$BT/zipalign -f 4 out/u.apk out/a.apk
# La clave de firma es de cada uno y no se publica: sign.jks y sign.pass
[ -f sign.pass ] || { umask 077; head -c 18 /dev/urandom | base64 > sign.pass; }
[ -f sign.jks ] || { umask 077; keytool -genkeypair -keystore sign.jks -storepass "$(cat sign.pass)" -alias k -keyalg RSA -keysize 2048 -validity 10000 -dname CN=tvhome; }
$BT/apksigner sign --ks sign.jks --ks-pass file:sign.pass --out tvhome.apk out/a.apk
ls -l tvhome.apk
