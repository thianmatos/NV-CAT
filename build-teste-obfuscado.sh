#!/usr/bin/env bash
# Build de TESTE (18/12/2026, ordem do Christian): ofuscacao
# R8 (so renomeia, sem shrink/optimize) + verificacao de
# assinatura oficial. NAO publicar sem ordem dele depois do
# teste de campo. Manifesto oficial nao muda: versao de teste
# 1.93 (193) so no manifesto em staging, instala por cima da
# v1.92 oficial sem apagar dados (mesma assinatura/pacote).
export LANG=C.UTF-8 LC_ALL=C.UTF-8
set -e
export JAVA_HOME="$HOME/workspace/android-build/tools/jdk-17.0.21.1+2"
export PATH="$JAVA_HOME/bin:$PATH"
BT="$HOME/workspace/android-build/sdk-manual/build-tools/android-14"
AJAR="$HOME/workspace/android-build/sdk-manual/platforms/android-34/android.jar"
APP="$HOME/workspace/android-build/nv-cat"
OUT="$APP/build-teste-obfuscado"
APK="$HOME/workspace/your_files/NV-CAT v1.93-teste.apk"
rm -rf "$OUT"; mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/gen"
# Manifesto de staging com versao de teste acima da oficial.
sed -e 's/android:versionCode="192"/android:versionCode="193"/' \
    -e 's/android:versionName="1.92"/android:versionName="1.93"/' \
    "$APP/AndroidManifest.xml" > "$OUT/AndroidManifest.xml"
grep -q 'android:versionCode="193"' "$OUT/AndroidManifest.xml"
grep -q 'android:versionName="1.93"' "$OUT/AndroidManifest.xml"
grep -E 'package=|versionCode|versionName|label=' "$OUT/AndroidManifest.xml"
"$BT/aapt2" compile --dir "$APP/res" -o "$OUT/res.zip"
"$BT/aapt2" link -o "$OUT/app-unsigned.apk" -I "$AJAR" \
  --manifest "$OUT/AndroidManifest.xml" "$OUT/res.zip" \
  --min-sdk-version 23 --target-sdk-version 34 --java "$OUT/gen"
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath "$AJAR" \
  -d "$OUT/classes" $(find "$APP/src" "$OUT/gen" -name '*.java')
(cd "$OUT/classes" && jar cf "$OUT/classes.jar" .)
# R8 no lugar do d8: ofusca com as regras do projeto e guarda
# o mapa de nomes FORA do APK (diagnostico de crash futuro).
java -cp "$BT/lib/d8.jar" com.android.tools.r8.R8 \
  --release --min-api 23 --lib "$AJAR" \
  --pg-conf "$APP/proguard-rules.txt" \
  --pg-map-output "$OUT/mapping.txt" \
  --output "$OUT/dex" "$OUT/classes.jar"
(cd "$OUT/dex" && zip -q "$OUT/app-unsigned.apk" classes.dex)
bash "$HOME/workspace/android-build/nvcat-vpn-engine/build-engine.sh" \
  com_christian_nvcat "$OUT/lib"
(cd "$OUT" && zip -q -r "$OUT/app-unsigned.apk" lib)
for lib in lib/arm64-v8a/libnvcatvpn_go.so \
    lib/arm64-v8a/libnvcatvpn_jni.so \
    lib/armeabi-v7a/libnvcatvpn_go.so \
    lib/armeabi-v7a/libnvcatvpn_jni.so; do
  unzip -l "$OUT/app-unsigned.apk" "$lib" >/dev/null \
    || { echo "ERRO: APK sem $lib" >&2; exit 1; }
done
"$BT/zipalign" -f 4 "$OUT/app-unsigned.apk" "$OUT/app-aligned.apk"
"$BT/apksigner" sign \
  --ks "${KS:?defina KS com o caminho do keystore}" \
  --ks-pass "pass:${KS_PASS:?defina KS_PASS}" \
  --out "$APK" "$OUT/app-aligned.apk"
"$BT/apksigner" verify --print-certs "$APK"
"$BT/aapt2" dump badging "$APK" | head -8
ls -lh "$APK"
