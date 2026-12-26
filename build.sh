#!/usr/bin/env bash
# MiUmsVerifier standalone Linux build script (no Gradle, no OHealthBridge modifications)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_HOME:-/opt/android-sdk}"
AJAR="$SDK/platforms/android-34/android.jar"
BT="$SDK/build-tools/35.0.0"
AAPT="$BT/aapt"
ZIPALIGN="$BT/zipalign"
D8_JAR="$BT/lib/d8.jar"
APKSIGNER_JAR="$BT/lib/apksigner.jar"
KOTLIN_STDLIB="$SDK/cmdline-tools/latest/lib/external/org/jetbrains/kotlin/kotlin-stdlib/2.1.0/kotlin-stdlib-2.1.0.jar"

DEPS="$ROOT/deps"
BUILD="$ROOT/build"
VERSION="$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' "$ROOT/AndroidManifest.xml")"
CODE="$(sed -n 's/.*android:versionCode="\([0-9]*\)".*/\1/p' "$ROOT/AndroidManifest.xml")"
OUT_APK="$ROOT/MiUmsVerifier-v${VERSION}.apk"
KEYSTORE="$ROOT/verifier-debug.keystore"

[ -f "$AJAR" ] || { echo "Missing android.jar: $AJAR" >&2; exit 1; }
[ -f "$AAPT" ] || { echo "Missing aapt: $AAPT" >&2; exit 1; }
[ -f "$D8_JAR" ] || { echo "Missing d8.jar: $D8_JAR" >&2; exit 1; }
[ -f "$KOTLIN_STDLIB" ] || { echo "Missing kotlin-stdlib: $KOTLIN_STDLIB" >&2; exit 1; }

echo "== 1. Prepare DexKit 2.3.1 & FlatBuffers 23.5.26 =="
mkdir -p "$DEPS/dexkit"
if [ ! -f "$DEPS/dexkit-2.3.1.aar" ]; then
    curl -fSL --max-time 60 "https://maven.aliyun.com/repository/public/org/luckypray/dexkit/2.3.1/dexkit-2.3.1.aar" -o "$DEPS/dexkit-2.3.1.aar" \
    || curl -fSL --max-time 60 "https://repo.maven.apache.org/maven2/org/luckypray/dexkit/2.3.1/dexkit-2.3.1.aar" -o "$DEPS/dexkit-2.3.1.aar"
fi
if [ ! -f "$DEPS/flatbuffers-java-23.5.26.jar" ]; then
    curl -fSL --max-time 60 "https://maven.aliyun.com/repository/public/com/google/flatbuffers/flatbuffers-java/23.5.26/flatbuffers-java-23.5.26.jar" -o "$DEPS/flatbuffers-java-23.5.26.jar" \
    || curl -fSL --max-time 60 "https://repo.maven.apache.org/maven2/com/google/flatbuffers/flatbuffers-java/23.5.26/flatbuffers-java-23.5.26.jar" -o "$DEPS/flatbuffers-java-23.5.26.jar"
fi
echo "da4448017a2a66dd299da2a300db05987e253aa6e865ad7a7879a7a48906b373  $DEPS/dexkit-2.3.1.aar" | sha256sum -c -
echo "8d10cac2ea9878896077ba437d76fdb1b9a07f55a863c560bb8a024b04103f8b  $DEPS/flatbuffers-java-23.5.26.jar" | sha256sum -c -
if [ ! -f "$DEPS/dexkit/classes.jar" ]; then
    unzip -oq "$DEPS/dexkit-2.3.1.aar" -d "$DEPS/dexkit"
fi

DEXKIT_JAR="$DEPS/dexkit/classes.jar"
FLATBUFFERS_JAR="$DEPS/flatbuffers-java-23.5.26.jar"

rm -rf "$BUILD"
mkdir -p "$BUILD/apistub" "$BUILD/gen" "$BUILD/obj" "$BUILD/dex" "$BUILD/unsigned" "$BUILD/meta/META-INF/xposed" "$BUILD/native"

echo "== 2. Compile libxposed API stubs (compile-only) =="
find "$ROOT/apistub" -name '*.java' | sort > "$BUILD/apistub_sources.txt"
javac -encoding UTF-8 -source 8 -target 8 -Xlint:-options -bootclasspath "$AJAR" \
    -d "$BUILD/apistub" @"$BUILD/apistub_sources.txt"

echo "== 3. Package resources & generate R.java =="
"$AAPT" package -f -m \
    -J "$BUILD/gen" \
    -M "$ROOT/AndroidManifest.xml" \
    -S "$ROOT/res" \
    -I "$AJAR" \
    -F "$BUILD/unsigned/base.apk"

echo "== 4. Compile module sources (Java 8 bytecode) =="
find "$ROOT/src" "$BUILD/gen" -name '*.java' | sort > "$BUILD/sources.txt"
javac -encoding UTF-8 -source 8 -target 8 -Xlint:-options \
    -bootclasspath "$AJAR" \
    -classpath "$BUILD/apistub:$KOTLIN_STDLIB:$DEXKIT_JAR:$FLATBUFFERS_JAR" \
    -d "$BUILD/obj" \
    @"$BUILD/sources.txt"

echo "== 5. Dex with D8 (min-api 26, API stubs excluded) =="
find "$BUILD/obj" -name '*.class' | sort > "$BUILD/dex_classes.txt"
java -cp "$D8_JAR" com.android.tools.r8.D8 \
    --release --min-api 26 \
    --lib "$AJAR" \
    --classpath "$BUILD/apistub" \
    --output "$BUILD/dex" \
    @"$BUILD/dex_classes.txt" \
    "$KOTLIN_STDLIB" "$DEXKIT_JAR" "$FLATBUFFERS_JAR"

echo "== 6. Add classes*.dex, META-INF/xposed, licenses, and libdexkit.so =="
(
    cd "$BUILD/dex"
    "$AAPT" add "$BUILD/unsigned/base.apk" classes*.dex
)

cp "$ROOT/META-INF/xposed/module.prop" "$ROOT/META-INF/xposed/java_init.list" "$ROOT/META-INF/xposed/scope.list" \
   "$BUILD/meta/META-INF/xposed/"
cp "$ROOT/META-INF/DexKit-LICENSE.txt" "$ROOT/META-INF/FlatBuffers-LICENSE.txt" "$BUILD/meta/META-INF/"
(
    cd "$BUILD/meta"
    "$AAPT" add "$BUILD/unsigned/base.apk" \
        META-INF/xposed/module.prop \
        META-INF/xposed/java_init.list \
        META-INF/xposed/scope.list \
        META-INF/DexKit-LICENSE.txt \
        META-INF/FlatBuffers-LICENSE.txt
)

for abi in arm64-v8a armeabi-v7a x86 x86_64; do
    mkdir -p "$BUILD/native/lib/$abi"
    cp "$DEPS/dexkit/jni/$abi/libdexkit.so" "$BUILD/native/lib/$abi/"
    (
        cd "$BUILD/native"
        "$AAPT" add "$BUILD/unsigned/base.apk" "lib/$abi/libdexkit.so"
    )
done

echo "== 7. Zipalign =="
"$ZIPALIGN" -f -p 4 "$BUILD/unsigned/base.apk" "$BUILD/unsigned/aligned.apk"

echo "== 8. Sign with standalone test keystore =="
if [ ! -f "$KEYSTORE" ]; then
    keytool -genkeypair -v \
        -keystore "$KEYSTORE" \
        -storepass android -keypass android \
        -alias verifier \
        -keyalg RSA -keysize 2048 -validity 3650 \
        -dname "CN=MiUmsVerifier,O=StandaloneTest,C=CN" >/dev/null
fi
java -cp "$APKSIGNER_JAR" com.android.apksigner.ApkSignerTool sign \
    --ks "$KEYSTORE" --ks-pass pass:android --key-pass pass:android --ks-key-alias verifier \
    --out "$OUT_APK" "$BUILD/unsigned/aligned.apk"

echo "== 9. Verify output APK =="
java -cp "$APKSIGNER_JAR" com.android.apksigner.ApkSignerTool verify --print-certs "$OUT_APK"
"$AAPT" dump badging "$OUT_APK" | head -n 5
sha256sum "$OUT_APK"
ls -lh "$OUT_APK"
echo "== Done: $OUT_APK (versionName=$VERSION, versionCode=$CODE) =="
