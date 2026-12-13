#!/usr/bin/env bash
# Variante de TESTE: mesmo codigo-fonte, pacote/nome separados para
# nao atrapalhar o NV-CAT instalado. O build oficial (GitHub) usa
# build.sh com pacote com.christian.nvcat e nome NV-CAT.
export LANG=C.UTF-8 LC_ALL=C.UTF-8
set -e
export JAVA_HOME="$HOME/workspace/android-build/tools/jdk-17.0.21.1+2"
export PATH="$JAVA_HOME/bin:$PATH"
BT="$HOME/workspace/android-build/sdk-manual/build-tools/android-14"
AJAR="$HOME/workspace/android-build/sdk-manual/platforms/android-33-ext5/android.jar"
APP="$HOME/workspace/android-build/nv-cat"
OUT="$APP/build-teste"
APK="$HOME/workspace/your_files/NV-CAT Teste v0.46.apk"
rm -rf "$OUT"; mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/gen"
# Manifesto da variante: pacote .teste, rotulo NV-CAT Teste,
# versao 0.44-teste/44, activity/service com nome completo
# (as classes continuam em com.christian.nvcat).
sed -e 's/package="com.christian.nvcat"/package="com.christian.nvcat.teste"/' \
    -e 's/android:versionCode="44"/android:versionCode="46"/' \
    -e 's/android:versionName="0.44"/android:versionName="0.46-teste"/' \
    -e 's/android:label="NV-CAT"/android:label="NV-CAT Teste"/' \
    -e 's/android:name=".MainActivity"/android:name="com.christian.nvcat.MainActivity"/' \
    -e 's/android:name=".NvrService"/android:name="com.christian.nvcat.NvrService"/' \
    "$APP/AndroidManifest.xml" > "$OUT/AndroidManifest.xml"
grep -E 'package=|versionCode|versionName|label=|activity|service' "$OUT/AndroidManifest.xml"
"$BT/aapt2" compile --dir "$APP/res" -o "$OUT/res.zip"
"$BT/aapt2" link -o "$OUT/app-unsigned.apk" -I "$AJAR" \
  --manifest "$OUT/AndroidManifest.xml" "$OUT/res.zip" \
  --min-sdk-version 23 --target-sdk-version 28 \
  --custom-package com.christian.nvcat --java "$OUT/gen"
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath "$AJAR" \
  -d "$OUT/classes" $(find "$APP/src" "$OUT/gen" -name '*.java')
"$BT/d8" --lib "$AJAR" --min-api 23 --output "$OUT/dex" \
  $(find "$OUT/classes" -name '*.class')
(cd "$OUT/dex" && zip -q "$OUT/app-unsigned.apk" classes.dex)
"$BT/zipalign" -f 4 "$OUT/app-unsigned.apk" "$OUT/app-aligned.apk"
"$BT/apksigner" sign \
  --ks "${KS:?defina KS}" \
  --ks-pass "pass:${KS_PASS:?defina KS_PASS}" --key-pass "pass:${KS_PASS}" \
  --out "$APK" "$OUT/app-aligned.apk"
"$BT/apksigner" verify "$APK"
"$BT/aapt2" dump badging "$APK" | head -8
ls -lh "$APK"
