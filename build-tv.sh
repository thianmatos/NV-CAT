#!/usr/bin/env bash
# Variante TV BOX (teste): pacote com.christian.nvcat.tv, rotulo
# NV-CAT TV, landscape 16:9, leanback. Nao publica; nao mexe no
# app do celular nem no GitHub.
export LANG=C.UTF-8 LC_ALL=C.UTF-8
set -e
export JAVA_HOME="$HOME/workspace/android-build/tools/jdk-17.0.21.1+2"
export PATH="$JAVA_HOME/bin:$PATH"
BT="$HOME/workspace/android-build/sdk-manual/build-tools/android-14"
AJAR="$HOME/workspace/android-build/sdk-manual/platforms/android-33-ext5/android.jar"
APP="$HOME/workspace/android-build/nv-cat"
OUT="$APP/build-tv"
APK="$HOME/workspace/your_files/NV-CAT TV v0.13.apk"
rm -rf "$OUT"; mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/gen"
# Base oficial v1.12 e target 34 + specialUse; a TV continua
# target 28/plataforma 33, entao reverte essas tres pecas aqui.
sed -E -e 's/package="com.christian.nvcat"/package="com.christian.nvcat.tv"/' \
    -e 's/android:versionCode="[0-9]+"/android:versionCode="13"/' \
    -e 's/android:versionName="[^"]+"/android:versionName="0.13-tv"/' \
    -e 's/android:targetSdkVersion="34"/android:targetSdkVersion="28"/' \
    -e '/FOREGROUND_SERVICE_SPECIAL_USE/d' \
    -e 's/ android:foregroundServiceType="specialUse"//' \
    -e '/PROPERTY_SPECIAL_USE_FGS_SUBTYPE/d' \
    -e 's/android:label="NV-CAT"/android:label="NV-CAT TV"/' \
    -e 's/android:name=".MainActivity"/android:name="com.christian.nvcat.MainActivity" android:screenOrientation="landscape"/' \
    -e 's/android:name=".NvrService"/android:name="com.christian.nvcat.NvrService"/' \
    -e 's/android:name=".UpdateFileProvider"/android:name="com.christian.nvcat.UpdateFileProvider"/' \
    -e 's/android:authorities="com.christian.nvcat.updatefiles"/android:authorities="com.christian.nvcat.tv.updatefiles"/' \
    "$APP/AndroidManifest.xml" > "$OUT/AndroidManifest.xml"
# Falha alto se alguma substituicao nao aconteceu.
for esperado in 'package="com.christian.nvcat.tv"' 'android:versionCode="13"' \
    'android:versionName="0.13-tv"' 'android:label="NV-CAT TV"' \
    'android:authorities="com.christian.nvcat.tv.updatefiles"'; do
  grep -qF "$esperado" "$OUT/AndroidManifest.xml" || { echo "ERRO: manifesto sem $esperado" >&2; exit 1; }
done
grep -E 'package=|versionCode|versionName|label=|screenOrientation|LEANBACK' "$OUT/AndroidManifest.xml"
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
