# NV-CAT — auditoria do targetSdk 28 (13/12/2026)

Contexto: a v0.44 oficial foi publicada no GitHub em 13/12/2026 com
`targetSdkVersion 28`. Em instalação nova num Android novo aparece o alerta
"feito para uma versão antiga do Android". Em atualização por cima, não aparece.

## O que a auditoria encontrou (código local, sem build novo)

- `AndroidManifest.xml`: minSdk 23, targetSdk 28, `NvrService` sem
  `foregroundServiceType`, permissão `FOREGROUND_SERVICE` genérica,
  `POST_NOTIFICATIONS` já declarada e pedida em runtime, `exported` já
  declarado na activity e no serviço, `WRITE_EXTERNAL_STORAGE` já limitada
  a `maxSdkVersion 28`.
- Armazenamento público já usa MediaStore (`PublicStorage.java`); volumes
  (cartão/USB) usam `getExternalFilesDirs` + `StorageManager`. Restam usos
  de `Environment.getExternalStorageDirectory()` em `CamRecorder.java` e
  `MainActivity.java` — ponto a testar, não presumir que quebra.
- Toolchain local: só há plataforma `android-33-ext5` e build-tools
  `android-14`. Subir o target acima de 33 exige baixar plataforma nova ou
  declarar constantes na mão; isso é parte do trabalho, não um detalhe.
- Sem bibliotecas nativas (`.so`) no projeto.

## Por que 34 é o degrau certo (hipótese, uma variável por vez)

- O alerta do Play Protect aparece quando o target está mais de 2 versões
  abaixo do Android do aparelho. No A06 (Android 16, API 36), target 34 já
  silencia o alerta; 33 ainda avisaria.
- Target 34 obriga declarar o tipo do serviço em primeiro plano e a
  permissão correspondente, senão o serviço de gravação quebra ao ligar.
  Para um NVR que grava câmera de rede 24h, nenhum tipo padrão encaixa:
  `camera` é a câmera do próprio aparelho (exige permissão CAMERA) e
  `dataSync` ganha limite de ~6h/dia a partir do target 35 — inaceitável
  pra gravação contínua. O tipo honesto é `specialUse`, com
  `FOREGROUND_SERVICE_SPECIAL_USE` e a propriedade de subtipo explicando
  "gravação contínua de câmeras IP (NVR) iniciada pelo usuário".
  Como a distribuição é GitHub (não Play Store), não há revisão de loja
  desse subtipo.
- Parar em 34 neste passo evita misturar duas mudanças: target 35 traz
  edge-to-edge forçado (risco pra interface já aprovada) e o limite do
  dataSync. Se o 34 validar, 35/36 viram um passo separado depois.
- Ressalva: quando o aparelho for pra Android 17 (API 37), target 34 volta
  a ficar mais de 2 abaixo e o alerta retorna. É um degrau, não o fim.

## Plano de teste proposto (aguardando aprovação do Christian)

1. Build de teste separado (`NV-CAT Teste`, pacote `.teste`), igual ao do
   tutorial: target 34, tipo `specialUse` no `NvrService`, permissão nova,
   `startForeground` passando o tipo. Nada muda no oficial nem no GitHub.
2. Christian instala do zero (é aí que o alerta aparecia) e confere:
   sem alerta; tutorial/modo claro na primeira abertura; ao vivo;
   gravação ligada por um bom tempo com o app fechado/tela apagada;
   gravações na pasta pública e no volume escolhido; PTZ; parar a
   gravação de verdade.
3. Se validar: publicar como v0.45 no GitHub. Se quebrar: o oficial
   continua na v0.44 e o diagnóstico do teste diz onde.
