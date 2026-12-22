# Build NV-CAT gravador v2.03 OFICIAL (22/12/2026, ordem do Christian): correcao RTSP camera 1 -- SETUP/PLAY normalizados para forma absoluta rtsp://ip:554/caminho, preferencia DESCRIBE so aprendida apos SETUP+PLAY, SETUP 400 invalida preferencia e tenta forma absoluta, log SETUP sanitizado+control. Resto intacto.
# Build NV-CAT gravador v2.02 OFICIAL (22/12/2026, pedido do Christian): notificacoes de atualizacao (versao nova disponivel + concluida/mal sucedida) em canal novo nvcat_atualizacao_v2 IMPORTANCE_HIGH, flutuando na tela (heads-up) e nao so na cortina; canal antigo apagado, sem fullScreenIntent. Receiver publico + ProGuard keep e travas anti-loop preservados. Gravacao/Drive/Ao vivo/alarme/audio intactos.
# Build NV-CAT gravador v2.01 OFICIAL (22/12/2026): notificacao "Atualizacao concluida" / "Atualizacao mal sucedida" ao fim da atualizacao pelo app (pedido do Christian; instalador interno nao mostra Concluir/Abrir). Marca pendente antes de instalar, aviso unico via STATUS_SUCCESS/MY_PACKAGE_REPLACED/primeira abertura, falha/cancelamento/download sem aviso de concluida. Gravacao/Drive/Ao vivo/alarme/audio intactos.
# Build NV-CAT gravador v2.00 OFICIAL (22/12/2026): UpdateInstallReceiver publico em arquivo proprio + keep no ProGuard (antes nao-publico e renomeado pelo R8: Android nao instanciava, instalador nunca aparecia e o app crashava em loop). Resto intacto.
# Build NV-CAT gravador v1.95 OFICIAL (21/12/2026, ordem do Christian): avisos de rede por voz (sem internet/instavel/restabelecida/estavel so voz; Wi-Fi desconectado voz+alarme apos 3 min) + bateria %/tomada no presence e /live/status. Gravacao/Drive/Ao vivo/alarme de camera intactos.
# Build NV-CAT gravador v1.94 OFICIAL (20/12/2026, ordem do Christian): timing coerente com audio nao e quebrado (camera ~10fps nao recomprime p/ 43s) + aviso Baixe so o oficial. Audio/Ao vivo/Drive/alarme intactos.
# Build NV-CAT gravador v1.93 OFICIAL (18/12/2026, ordem do Christian): ofuscacao R8 (so renomeia) + verificacao de assinatura oficial (copia reassinada avisa e nao se apresenta como oficial). Resto intacto.
# Build NV-CAT gravador v1.92 OFICIAL (18/12/2026, ordem do Christian): verificacao automatica periodica de atualizacao 1x/dia (alarme inexato, so com internet, falha silenciosa, notificacao sem forcar) com apresentacao de procedencia na mesma checagem; manual pelo logo continua. Gravacao/Ao vivo/tunel/Drive/alarme/audio intactos.
# Build NV-CAT gravador v1.90 OFICIAL (18/12/2026, ordem do Christian "lancar como oficial"): Ao vivo abre respeitando a orientacao atual (vertical abre vertical com painel, sem girar sozinho; sensor livre, Girar continua manual) + painel horizontal encolhe o pad em tela baixa p/ nada cortar. Grade/PTZ/audio/Drive/tunel/alarme intactos.
# Build NV-CAT gravador v1.89 OFICIAL (18/12/2026, autorizacao do Christian): coleta da testemunha ligada -- ping app+versao+canal github-publico ao painel privado na checagem de atualizacao, falha silenciosa, sem dado pessoal/login. Audio/Ao vivo/Drive/tunel/alarme intactos.
# Build NV-CAT gravador v1.88 OFICIAL (18/12/2026, ordem do Christian "quero isso pra hoje"): atualizacao como testemunha -- ao procurar atualizacao/baixar, apresenta so versao + canal de distribuicao (github-publico) no User-Agent e no log de abertura; sem login/dado pessoal/localizacao/camera. Audio/Ao vivo/Drive/tunel/alarme intactos.
# Build NV-CAT gravador v1.85 OFICIAL (18/12/2026): recaida no monitoramento avisa so com a voz, sem alarme.
# Build NV-CAT gravador v1.84 OFICIAL (18/12/2026): AAC de volta a 32kbps (pedido dele); mantem sem duplicacao.
# Build NV-CAT gravador v1.83 OFICIAL (18/12/2026): poda local libera copia nao rastreada >48h (reserva 5GB).
# Build NV-CAT gravador v1.82 OFICIAL (18/12/2026): AAC 64kbps (32k deformava o silencio).
# Build NV-CAT gravador v1.81 OFICIAL (18/12/2026): sem injecao de silencio por buraco de audio (duplicava intervalo).
# Build NV-CAT gravador v1.80 OFICIAL (18/12/2026): instabilidade conta so quedas de 2 a 10 min, 7 em 1h = voz.
# Build NV-CAT gravador v1.79 OFICIAL (18/12/2026, ordem do Christian): 7 quedas em 1h = aviso de instabilidade so com a voz.
# Build NV-CAT gravador v1.78 OFICIAL (18/12/2026, ordem do Christian): monitoramento de estabilidade 10 min pos-alarme, recaida alarma na hora.
# v1.77 oficial (17/12/2026, ordem do Christian "ja lanca direto como atualizacao, so pro multicam"): grade/multicam do Viewer em qualidade fluida -- sessao RTSP secundaria (/onvif2) sob demanda por canal so enquanto ha espectador de grade (+10s), sem gravar e sem tocar sessao principal/identidade/Drive/alarme/PTZ; tela cheia continua principal; secundario falhou/sem video 8s = fallback p/ principal na mesma conexao + espera 60s p/ tentar de novo; status anuncia relayFluida + fluidaAtiva/Pronta/Espectadores/Resolucao por canal. Viewer antigo ignora (grade principal como antes).
# v1.76 oficial (17/12/2026): trava de compatibilidade do Ao vivo de fora aceita armeabi-v7a (a v1.75 instalava no A01 32-bit mas supported() ainda exigia arm64 e o recurso nao ligaria). Nada mais muda.
# v1.75 oficial (17/12/2026): CORRECAO DE COMPATIBILIDADE -- v1.74 saiu so com libs arm64-v8a e o Galaxy A01 (Android 32-bit armeabi-v7a) recusou a atualizacao como incompativel. Motor VPN agora compilado e empacotado nos dois ABIs (arm64-v8a + armeabi-v7a), igual no Viewer v0.70. Nada mais muda.
#!/usr/bin/env bash
# Build OFICIAL: pacote com.christian.nvcat, nome NV-CAT.
# v1.74 oficial (17/12/2026, ordem do Christian "Lancar ambos
# como atualizacao oficial no github"): promove a linha Teste
# v1.64-v1.74 -- AO VIVO DE FORA (motor de rede privada embutido
# isolado em :vpn, transmissao acorda no pedido do Viewer e
# desliga ~5min sem espectador, senha de camera nunca sai do
# gravador), RELAY DIRETO DE QUADROS /live/quadros aprovado em
# campo ("funcionando perfeitamente", atraso muito menor que o
# caminho por segmentos), correcao da reversao de direcao do
# PTZ (geracao por gesto + Stop/respiro ao inverter), grade
# 16:9 com preview recortado, estados honestos por canal.
# Alarme oficial continua so com servidor gravando (pacote
# .teste tem o comportamento ampliado; oficial nao muda).
# Build oficial agora empacota as libs do motor VPN igual ao
# teste. Gravacao/identidade MAC/Drive/cap intactos.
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
APP="$(cd "$(dirname "$0")" && pwd)"
OUT="$APP/build"
APK="$HOME/workspace/your_files/NV-CAT v2.03.apk"
# Falha alto se o manifesto oficial nao for o da v1.76.
for esperado in 'package="com.christian.nvcat"' 'android:versionCode="203"' \
    'android:versionName="2.03"' 'android:label="NV-CAT"' \
    'android:minSdkVersion="23"' 'android:targetSdkVersion="34"' \
    'android.permission.FOREGROUND_SERVICE_SPECIAL_USE' \
    'android:foregroundServiceType="specialUse"' \
    'android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE' \
    'android:process=":vpn"' \
    'android:extractNativeLibs="true"' \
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
(cd "$OUT/classes" && jar cf "$OUT/classes.jar" .)
java -cp "$BT/lib/d8.jar" com.android.tools.r8.R8 \
  --release --min-api 23 --lib "$AJAR" \
  --pg-conf "$APP/proguard-rules.txt" \
  --pg-map-output "$OUT/mapping.txt" \
  --output "$OUT/dex" "$OUT/classes.jar"
(cd "$OUT/dex" && zip -q "$OUT/app-unsigned.apk" classes.dex)
# Motor VPN embutido (Ao vivo de fora): mesma compilacao da
# variante teste; sem as libs o oficial quebraria ao ligar.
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
