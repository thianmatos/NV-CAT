# NV-CAT — Kit de Continuidade

Guia para o Christian (ou qualquer pessoa de confiança) continuar gerindo o NV-CAT
sem depender de ninguém: compilar, assinar, lançar atualização no GitHub e
entender o código. Escrito em 13/12/2026, na época da v0.52.

> ⚠️ **A chave de assinatura é o item mais importante deste kit.**
> Sem o arquivo keystore **e** a senha dele, nenhuma atualização instala por
> cima das versões já instaladas nos aparelhos das pessoas. Guarde cópias
> offline (pendrive, HD externo, nuvem privada). **Nunca** suba o keystore
> nem a senha para o GitHub público — o `.gitignore` já bloqueia `*.keystore`,
> `*.jks` e `.env`, não remova essas linhas.

---

## 1. O que é o projeto

- **NV-CAT**: NVR local universal para câmeras genéricas ONVIF/RTSP, Android,
  sem conta, sem nuvem, sem assinatura. Grava no próprio aparelho.
- Repositório: https://github.com/thianmatos/NV-CAT
- Pacote oficial (celular): `com.christian.nvcat`
- Variante TV box: `com.christian.nvcat.tv` (mesmo código, scripts próprios)
- Variante de teste: `com.christian.nvcat.teste` (instala ao lado do oficial)
- `minSdk 23`, `targetSdk 28` (de propósito por enquanto — subir o targetSdk
  muda regras de permissão/armazenamento/serviço em segundo plano e precisa
  de teste cuidadoso; ver `docs/TARGETSDK-AUDITORIA-20261213.md`).
- Sem Gradle: o build é feito por scripts bash chamando as ferramentas do
  Android SDK direto (`aapt2`, `javac`, `d8`, `zipalign`, `apksigner`).
  O app é Java puro, sem bibliotecas externas — por isso o APK tem ~520 KB.

## 2. Preparar o ambiente do zero (Windows, Linux ou Mac)

Você precisa de três coisas:

1. **JDK 17** (Java) — https://adoptium.net (Temurin 17). Instale e confirme
   com `java -version`.
2. **Android SDK command-line tools** —
   https://developer.android.com/studio#command-tools
   Depois de descompactar, instale os pacotes:
   ```
   sdkmanager "build-tools;34.0.0" "platforms;android-33"
   ```
   (No Windows, use `sdkmanager.bat` e Git Bash ou WSL para rodar os `.sh`.)
3. **Git** — https://git-scm.com

Clone o projeto:
```
git clone https://github.com/thianmatos/NV-CAT.git
cd NV-CAT
```

## 3. Ajustar os caminhos nos scripts (uma vez)

Os scripts `build.sh`, `build-tv.sh` e `build-teste.sh` têm caminhos do
ambiente onde o app nasceu. Abra cada um e ajuste:

- `JAVA_HOME` → pasta do seu JDK 17
- `BT` → pasta do build-tools (ex.: `.../Android/Sdk/build-tools/34.0.0`)
- `AJAR` → `.../Android/Sdk/platforms/android-33/android.jar`
- `APP` → pasta do clone do NV-CAT
- A saída do APK no fim do script (`--out ...`) → onde você quer o `.apk`

## 4. A chave de assinatura (keystore)

- O keystore atual se chama **`servidor-tablet.keystore`** (nasceu no projeto
  Meu Android NAS e assina todos os apps do Christian — é a mesma chave).
- Certificado: `CN=Servidor do Tablet, O=Christian, C=BR`
- SHA-256 do certificado:
  `acdcf6b3c1da2ff085949b3cd83be3b05cde94a1e4cf2a4cf81a84df044a1290`
  (confira com `apksigner verify --print-certs "NV-CAT vX.Y.apk"`)
- Os scripts leem duas variáveis de ambiente, **nunca** escreva a senha
  dentro de arquivo do repositório:
  ```
  export KS="/caminho/para/servidor-tablet.keystore"
  export KS_PASS="a-senha-do-keystore"
  ```
- Para ver o alias dentro do keystore (com a senha):
  ```
  keytool -list -keystore servidor-tablet.keystore
  ```
- **Se a senha for perdida**: não há recuperação. O plano B é gerar um
  keystore novo (`keytool -genkeypair ...`), mas aí o APK novo **não instala
  por cima** do antigo — cada pessoa teria que desinstalar e reinstalar
  (perdendo a configuração das câmeras, mas não as gravações, que ficam na
  pasta pública). Por isso: backup do arquivo + senha em gerenciador de
  senhas, em pelo menos dois lugares.

## 5. Compilar uma versão nova

1. Suba a versão em `AndroidManifest.xml`: `versionCode` +1 (número inteiro,
   sempre maior que o anterior) e `versionName` (ex.: `0.53`).
2. Ajuste o nome do APK de saída no `build.sh` (ex.: `NV-CAT v0.53.apk`).
3. Rode:
   ```
   export KS=... KS_PASS=...
   bash build.sh
   ```
4. O script já verifica a assinatura (`apksigner verify`) e mostra os dados
   do APK. Instale no seu celular por cima da versão atual e teste:
   ao vivo, gravação, reprodução, PTZ.

Variantes:
- TV: `bash build-tv.sh` → gera `NV-CAT TV vX.Y.apk`, pacote `.tv`,
  versão própria (`0.11-tv`, code 11 na época deste guia).
- Teste: `bash build-teste.sh` → pacote `.teste`, instala ao lado do
  oficial, dados separados (a pasta pública de gravações é compartilhada).

## 6. Lançar a atualização no GitHub

O app verifica atualização sozinho: toque no logo no canto superior esquerdo
(ou checagem silenciosa 1×/dia) consulta a **última release** do repositório.
Para a janela "Nova atualização disponível" funcionar, a release precisa
seguir este formato:

1. **Tag**: `vX.Y` (ex.: `v0.53`) — maior que a versão instalada.
2. **Arquivo anexado (asset)**: nome exatamente **`NV-CAT.vX.Y.apk`**
   (com pontos, sem espaços — ex.: `NV-CAT.v0.53.apk`).
   - Asset da TV, quando publicar: nome contendo `tv`
     (ex.: `NV-CAT.TV.v0.12.apk`). A **guarda de canal** no app garante:
     TV só recebe asset com `tv`, teste só com `teste`, oficial ignora os
     dois. Sem asset do canal, nada é oferecido.
3. **Notas da release**: seção `## O que há de novo` com bullets `- ...`.
   São esses bullets que aparecem na janela dentro do app. Escreva curto,
   em português, pensando em quem usa.
4. Publique a release. Quem tem a versão anterior toca no logo, vê a
   janela, baixa com progresso e instala. Se cancelar o instalador, o
   download fica guardado e o logo oferece "Instalar agora" depois.

Pelo site: repositório → **Releases** → **Draft a new release** → tag,
título, notas, arrastar o APK → **Publish release**.
Pela linha de comando (GitHub CLI, https://cli.github.com):
```
gh release create v0.53 "NV-CAT.v0.53.apk" --title "NV-CAT v0.53" --notes-file notas.md
```

Regra da casa: **só publicar quando estiver minimamente funcionando** e
testado no aparelho real. Versão de teste vai em chat/arquivo, não em release.

## 7. Conta do GitHub — não perca o acesso

- A conta é **thianmatos**. Ative a **verificação em duas etapas (2FA)** e
  guarde os códigos de recuperação offline.
- Mantenha um e-mail de recuperação que você controla.
- Se um dia trocar de conta, o app aponta para `thianmatos/NV-CAT` no código
  (verificação de atualização) — seria preciso lançar uma última versão
  apontando para o repositório novo antes de abandonar o antigo.

## 8. Mapa do código (`src/com/christian/nvcat/`)

| Arquivo | Papel |
|---|---|
| `MainActivity.java` | Interface inteira (Home, Ao Vivo, Gravações, Ajustes), onboarding/tutorial, janela de atualização, navegação TV/D-pad |
| `LiveView.java` | Vídeo ao vivo (decoder), grade e tela cheia |
| `Onvif.java` | ONVIF: identidade (MAC), perfis, PTZ, sincronização |
| `CamRecorder.java` | Sessão RTSP + gravação por canal |
| `NvrService.java` | Serviço em primeiro plano que mantém a gravação |
| `Fmp4.java` | Leitura/escrita do MP4 fragmentado, busca de quadros-chave |
| `SegmentPlayer.java` | Reprodução com linha do tempo, busca, velocidade |
| `TimelineView.java` / `TimelineMath.java` | Linha do tempo pelo relógio |
| `StorageProtocol.java` / `PublicStorage.java` | Pastas de gravação (`Download/Gravações NV-CAT/...`) |
| `SegmentRepair.java` | Reparo de segmentos |
| `HevcConfig.java` | Configuração H.265 (VPS/SPS/PPS) |
| `MemProfile.java` | Faixas de RAM (TV box fraca) |
| `UpdateFileProvider.java` | Entrega o APK baixado ao instalador |
| `DiagLog.java` | Log de diagnóstico copiável dentro do app |

Documentos no repo: `README.md` (apresentação), `REGRESSAO-INTERFACE.md`
(regras de interface que não podem regredir), `docs/PROTOCOLO-DE-PASTAS.md`.

## 9. Regras de ouro do app (não quebre)

1. **Identidade por MAC**: canal vinculado a um MAC nunca grava outra
   câmera. IP é só "último visto". Sem MAC confirmado + prova de senha
   (RTSP DESCRIBE), não grava.
2. **Não mexer no que funciona** ao corrigir caso de borda: correção para
   câmera problemática fica isolada (perfil legado), sem tocar no caminho
   das câmeras normais.
3. **Seletor da TV é só visual** (leve zoom + contorno cinza): nunca pode
   mudar posição/ordem dos botões. Nada de `bringToFront()` no foco.
4. **Primeira abertura em modo claro**, independente do tema do sistema.
5. Onboarding aparece uma vez; "Rever tutorial" fica em Ajustes.
6. APK sempre com extensão `.apk` no nome.

## 10. Câmeras e suas manias (campo real)

- Câmeras genéricas tipo Yoosee: ONVIF na porta **5000**, RTSP na **554**,
  usuário `admin`, `/onvif1` = stream principal, `/onvif2` = substream.
  Senha com caracteres especiais vai no cabeçalho Authorization, nunca
  crua na URL `rtsp://`.
- Transporte padrão é **RTSP sobre TCP** (sem perda → sem glitch verde/roxo);
  UDP só como reserva, com buffer de reordenação. Quadro incompleto é
  descartado, nunca alimenta o decoder.
- **Câmera antiga sem quadro-chave (IDR)**: existe uma (firmware 33.0.25)
  que nunca manda IDR — a imagem recupera por intra-refresh. Para ela há o
  interruptor **"Câmera antiga (sem quadro-chave)"** no Editar e o caminho
  de reprodução legado isolado. Não "conserte" isso mexendo no caminho geral.
- Câmeras novas (firmware 40.1.27): substream H.265 640×360, principal
  H.265 1920×1080.
- Recomendado: reserva de IP no roteador para cada câmera.
- Gravação: MP4 fragmentado, segmentos de 1 minuto, tempo pelo relógio de
  parede (o relógio da câmera mente). Pasta pública fora da galeria
  (`.nomedia` em todos os níveis).

## 11. Problemas comuns

- **"MAC não vinculado"**: canal novo ainda não confirmou identidade; abrir
  o Ao Vivo uma vez ou esperar a auto-vinculação da Home.
- **Glitch verde/roxo**: perda de pacote; confira se o log (Diagnóstico)
  mostra transporte TCP. Wi-Fi fraco na câmera também causa.
- **Atualização não instala**: baixar de novo pelo logo; se persistir,
  baixar o APK direto da release no navegador e instalar manualmente.
- **Aviso "feito para versão antiga do Android"** em instalação nova:
  é o `targetSdk 28`; o app funciona normalmente depois do aviso.
- **TV não oferece atualização**: falta asset com `tv` na release
  (guarda de canal funcionando como projetado).

## 12. Checklist de lançamento

- [ ] Versão subida no `AndroidManifest.xml` (code +1, name novo)
- [ ] Build assinado com o keystore certo (fingerprint confere)
- [ ] Testado no aparelho real: ao vivo, gravação, reprodução, PTZ
- [ ] Código enviado ao GitHub (`git push`), sem keystore/senha
- [ ] Release `vX.Y` com asset `NV-CAT.vX.Y.apk`
- [ ] Notas com `## O que há de novo` em bullets
- [ ] Toque no logo na versão anterior oferece a nova

---

*Feito com carinho para o NV-CAT continuar vivo por muitos anos. 🐱*
*By @thianmatos*
