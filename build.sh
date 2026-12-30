#!/bin/sh
# Builds a signed APK with plain SDK tools. Usage: ./build.sh /path/to/android.jar
set -e
JAR="$1"
M=app/src/main
rm -rf out && mkdir -p out/gen out/classes
sed 's/<manifest /<manifest package="com.virtualpen.drive" /' $M/AndroidManifest.xml > out/AndroidManifest.xml
aapt2 compile --dir $M/res -o out/res.zip
aapt2 link -I "$JAR" --manifest out/AndroidManifest.xml --java out/gen --min-sdk-version 30 --target-sdk-version 36 \
  --version-code 11 --version-name 4.0 -o out/base.apk out/res.zip
javac --release 8 -cp "$JAR" -d out/classes $(find $M/java out/gen -name '*.java')
dalvik-exchange --dex --min-sdk-version=26 --output=out/classes.dex out/classes
cp out/base.apk out/unsigned.apk
(cd out && zip -q unsigned.apk classes.dex)
mkdir -p out/lib && cp -r $M/jniLibs/arm64-v8a out/lib/
(cd out && zip -qr unsigned.apk lib)
zipalign -f 4 out/unsigned.apk out/aligned.apk
apksigner sign --ks app.keystore --ks-pass pass:android --out out/VirtualPenDrive.apk out/aligned.apk
apksigner verify out/VirtualPenDrive.apk
