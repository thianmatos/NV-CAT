#!/usr/bin/env bash
# Build OFICIAL: pacote com.christian.nvcat, nome NV-CAT.
# v1.63 oficial (17/12/2026): editar usuario/senha da camera
# agora vale na hora -- o loop da sessao recarrega as
# credenciais a cada tentativa (antes a thread seguia com a
# senha capturada no lancamento; campo: camera 3 com senha
# nova editada e o canal tentando a velha).
# v1.62 oficial (17/12/2026): alarme de camera desconectada --
# com o servidor GRAVANDO, camera configurada 1h sem responder
# dispara som de alarme + voz "Camera N desconectada" de 5 em
# 5 min ate desligar (janela popup com deslize, X fecha so a
# janela; reconectar para sozinho e fala "Camera N
# reconectada"). Fura silencioso/Nao perturbe comum; silencio
# total com permissao nos Ajustes (estado Permitido/Nao
# permitido ao lado do botao). Provado em campo na variante
# Teste v1.60-1.62 (tablet + A06, simulacao ONVIF desligado).
# Sem mudanca em gravacao/identidade/Drive.
# v1.15 oficial (14/12/2026): remove o botao de Luz (nenhum
# comando local acende o LED dessas cameras) e centraliza o
# botao de Audio na linha. Codigo da sonda de luz removido.
# v1.14 oficial (14/12/2026): corrige EADDRINUSE ao sortear a
# porta UDP (nunca bind em porta especifica; sorteia outra
# efemera ate cair uma par). Sem mudar identidade/autenticacao.
# A variante de teste (build-teste.sh) usa o mesmo codigo-fonte
# com pacote/nome separados.
# v1.13 oficial (14/12/2026): registro compartilhado MAC->IP entre
# canais + Passo 0b na descoberta (reconexao rapida quando os IPs
# rodam), sem mudar identidade/autenticacao.
# v1.12 oficial (14/12/2026): promove o Teste v1.12 (code 112)
# sem mudanca de codigo -- site local sob demanda + presenca,
# Google Drive (OAuth PKCE, client iOS oficial do bundle
# com.christian.nvcat; DriveStorage escolhe o client pelo
# pacote), timeline puxador, reproducao vertical/horizontal,
# recEnd real, PTZ vel50 sequencial, Luz honesta. Manifesto
# oficial sobe de 0.54/target28 para 1.12/target34 (min 23):
# servico de gravacao foregroundServiceType=specialUse +
# permissao FOREGROUND_SERVICE_SPECIAL_USE + subtipo, igual ao
# teste desde a v0.57-teste (some o aviso de versao antiga).
# Plataforma 34 no aapt2/javac (a 33 nao conhece specialUse).
export LANG=C.UTF-8 LC_ALL=C.UTF-8
set -e
export JAVA_HOME="$HOME/workspace/android-build/tools/jdk-17.0.21.1+2"
export PATH="$JAVA_HOME/bin:$PATH"
BT="$HOME/workspace/android-build/sdk-manual/build-tools/android-14"
AJAR="$HOME/workspace/android-build/sdk-manual/platforms/android-34/android.jar"
APP="$HOME/workspace/android-build/nv-cat"
OUT="$APP/build"
APK="$HOME/workspace/your_files/NV-CAT v1.63.apk"
# Falha alto se o manifesto oficial nao for o da v1.59.
for esperado in 'package="com.christian.nvcat"' 'android:versionCode="163"' \
    'android:versionName="1.63"' 'android:label="NV-CAT"' \
    'android:minSdkVersion="23"' 'android:targetSdkVersion="34"' \
    'android.permission.FOREGROUND_SERVICE_SPECIAL_USE' \
    'android:foregroundServiceType="specialUse"' \
    'android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE' \
    'android:authorities="com.christian.nvcat.updatefiles"' \
    'com.googleusercontent.apps.355967520448-sfevb6vnnlch4rscgpanobfdnunt0g98' \
    '/oauth2redirect'; do
  grep -qF "$esperado" "$APP/AndroidManifest.xml" || { echo "ERRO: manifesto sem $esperado" >&2; exit 1; }
done
# Oficial nao pode carregar o esquema OAuth da variante teste.
if grep -qF '355967520448-vva632jitrurefvbv3rfm8cs02utfqd5' "$APP/AndroidManifest.xml"; then
  echo "ERRO: manifesto oficial com esquema OAuth de teste" >&2; exit 1
fi
grep -E 'package=|versionCode|versionName|label=|targetSdk|foregroundServiceType|SPECIAL_USE' "$APP/AndroidManifest.xml"
rm -rf "$OUT"; mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/gen"
"$BT/aapt2" compile --dir "$APP/res" -o "$OUT/res.zip"
"$BT/aapt2" link -o "$OUT/app-unsigned.apk" -I "$AJAR" \
  --manifest "$APP/AndroidManifest.xml" "$OUT/res.zip" \
  --min-sdk-version 23 --target-sdk-version 34 --java "$OUT/gen"
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath "$AJAR" \
  -d "$OUT/classes" $(find "$APP/src" "$OUT/gen" -name '*.java')
"$BT/d8" --lib "$AJAR" --min-api 23 --output "$OUT/dex" \
  $(find "$OUT/classes" -name '*.class')
(cd "$OUT/dex" && zip -q "$OUT/app-unsigned.apk" classes.dex)
"$BT/zipalign" -f 4 "$OUT/app-unsigned.apk" "$OUT/app-aligned.apk"
"$BT/apksigner" sign \
  --ks "${KS:?defina KS com o caminho do keystore}" \
  --ks-pass "pass:${KS_PASS:?defina KS_PASS}" \
  --out "$APK" "$OUT/app-aligned.apk"
"$BT/apksigner" verify --print-certs "$APK"
"$BT/aapt2" dump badging "$APK" | head -8
ls -lh "$APK"
