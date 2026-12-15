# NV-CAT Viewer v0.1 (protótipo, 15/12/2026)

App só de **assistir gravações** — sem ao vivo, sem gravar câmeras.
Pacote `com.christian.nvcat.viewer`, instala ao lado do NV-CAT,
mesma assinatura (servidor-tablet.keystore), identidade visual da
família (mesmo gatinho/logo e ícones do NV-CAT oficial, cores do
painel/site, "By @thianmatos").

Pedido do Christian (15/12/2026 ~03:55): mesmo sistema do site
companheiro + foto da gravação, trecho e galeria reaproveitados,
com as mecânicas de animação dos salvamentos (polaroid imprimindo
mín. ~1,8s + som de foto + ícone da galeria).

## O que tem

- **Nuvem (mesmo sistema do site):** login Google OAuth PKCE
  (escopo `drive.file`), lê `presence.json`/`index.json` da pasta
  NV-CAT do Drive do usuário, timeline canais/dia/zoom
  24h/6h/1h/10min com barra puxadora (mesmas `TimelineView`/
  `TimelineScrollBar` do NV-CAT), agulha abre no segmento mais
  recente, reprodução com avanço automático entre segmentos
  (decodificador próprio `SegmentPlayer`: H.265 e câmera antiga
  sem IDR funcionam, diferente do navegador), velocidades
  0,5/1/2/4x, download de segmento para cache (mantém 12).
- **Ativar site local:** escreve `request-local.json` no Drive
  (igual ao site), espera o `presence.json` ficar online e oferece
  abrir a URL local no navegador (senha continua sendo a do
  NV-CAT gravador). Avisa se falta senha.
- **Foto da gravação:** captura do quadro, marca d'água só-logo
  (`Watermark`), som de obturador, animação polaroid imprimindo
  (`PolaroidView` extraída do NV-CAT) e publica em
  `Pictures/NV-CAT` via `PublicStorage.publishToGallery`.
- **Trecho:** marcar início/fim na timeline, junta os segmentos
  com `Fmp4.Writer` (áudio intercalado, alinha ao quadro-chave),
  marca d'água via `Watermark.transcodeClip`, polaroid durante a
  geração, publica em `Movies/NV-CAT`.
- **Galeria:** grade com miniaturas de `Pictures/NV-CAT` +
  `Movies/NV-CAT` (`PublicStorage.queryGallery`), toque abre,
  segurar apaga.
- **Modo "Neste aparelho":** lê os segmentos já publicados pelo
  NV-CAT em `Download/Gravações NV-CAT` via MediaStore — funciona
  já, sem login.
- Interface programática responsiva: vídeo 16:9 pela largura real,
  fileiras de botões com rolagem horizontal (nada cortado),
  PT-BR.

## Login Google (cliente OAuth criado)

Cliente OAuth tipo **iOS** criado em 15/12/2026 no projeto
Google Cloud **nv-cat (355967520448)**, bundle
`com.christian.nvcat.viewer`, Client ID
`355967520448-qke1rp4kug2mv904f08464nitpb858eb.apps.googleusercontent.com`
(embutido em `ViewerDrive.CLIENT_ID`; esquema reverso
`com.googleusercontent.apps.355967520448-qke1rp4kug2mv904f08464nitpb858eb`
no `AndroidManifest.xml`). Sem segredo (PKCE, igual ao NV-CAT).

Expectativa (a confirmar em campo): como o site (cliente Web do
mesmo projeto) enxerga os arquivos criados pelo app gravador com
escopo `drive.file`, o cliente iOS do Viewer no mesmo projeto
também deve enxergar `index.json`/`presence.json`/segmentos.
Login real só o teste de campo confirma.

## Reaproveitamento

Classes copiadas do NV-CAT oficial (pacote renomeado, sem tocar no
original): `SegmentPlayer`, `Fmp4`, `HevcConfig`, `SegmentRepair`,
`TimelineView`, `TimelineScrollBar`, `TimelineMath`, `Watermark`,
`PublicStorage`, `StorageProtocol`, `DiagLog`, `MemProfile`,
`PolaroidView` (extraída do MainActivity) + logo/ícones
(`ic_launcher`, `ic_galeria`, `ic_camera_foto`, splash, banner).
Código novo: `ViewerActivity` (tela) e `ViewerDrive` (OAuth/Drive).

## Build

```bash
export KS="$HOME/workspace/android-build/servidor-tablet/servidor-tablet.keystore"
export KS_PASS="<senha do keystore>"
bash build.sh   # gera ~/workspace/your_files/NV-CAT Viewer v0.8.apk
```

## Não testado (honesto)

- Nada foi testado em aparelho real nesta sessão: compilou,
  assinou (mesmo certificado SHA-256 do oficial) e o badging
  confere, só isso.
- Login/nuvem/site local: **bloqueados** pelo cliente OAuth acima;
  código estruturado espelhando site + DriveStorage, sem teste.
- Modo aparelho, reprodução, foto, trecho e galeria: código
  reaproveitado de caminhos validados em campo no NV-CAT, mas a
  tela nova (ViewerActivity) nunca rodou — esperar ajustes de
  layout/uso no primeiro teste do Christian (tablet/A06).
- Trecho cruzando vários segmentos da nuvem baixa cada segmento;
  trecho longo pode demorar. Marca d'água do trecho re-encoda
  (igual ao NV-CAT).

## Convites de família (v0.2, 15/12/2026)

Pedido do Christian: "Uma casa com uma família. Um dispositivo
grava mas todos os outros da família tem a possibilidade de
assistir. Um sistema de convite."

Fluxo: no NV-CAT gravador, Ajustes > Onde gravar > Google Drive
> **Convidar família**: digitar o e-mail Google do convidado ->
o gravador compartilha (reader, com e-mail de notificação) a
pasta NV-CAT + index.json + presence.json via
`permissions.create` (escopo drive.file aceito para arquivos que
o app criou) e gera um **código NVCAT1.** (IDs da casa em
Base64url; não é senha). Lista convidados e revoga
(permissions.list/delete). No Viewer: **Aceitar convite** ->
colar código -> entrar com a conta convidada -> a leitura do
índice tenta, nesta ordem: casa própria, IDs diretos do código,
pasta compartilhada (`sharedWithMe=true`).

**Bloqueio/limite honesto:** `drive.file` é por arquivo e por
usuário: só enxerga arquivos criados/abertos pelo app para
aquele usuário. Pasta compartilhada por outra conta pode ficar
invisível para o token do convidado (404/lista vazia) mesmo com
permissão reader — relatos públicos confirmam; Picker só concede
arquivo a arquivo (segmentos novos não entram). Cada tentativa
loga no DiagLog (`Viewer convite ...`, `Viewer sharedWithMe
...`): o teste de campo com duas contas decide. Se o Google
esconder, as saídas são: (a) escopo `drive.readonly` no Viewer
(restrito: verificação OAuth + auditoria CASA anual, incompatível
com app gratuito sem receita), (b) convidado assistir pelo site
companheiro/Drive web com a pasta compartilhada, (c) rede local
(site local com senha). Somado ao bloqueio anterior: Viewer
ainda sem cliente OAuth iOS próprio, então login nem começa.
Nada testado em aparelho real; builds de teste, não publicados.

## Tela cheia + layout da timeline (v0.4, 15/12/2026)

Pedido do Christian testando a v0.3 no tablet: botão de tela
cheia sobre o vídeo (canto superior direito); em tela cheia,
paisagem imersiva (barras escondidas, tela acesa) com painel
flutuante em pílula preta estilo barra de abas — Foto, Gravar
trecho (vira Salvar trecho com ícone de disquete enquanto
grava), Reproduzir/Pausar e Minimizar. Painel/status/relógio
somem em 3,5s e voltam ao tocar no vídeo (gravando trecho, o
painel fica). Back também minimiza. Entrar/sair reconstrói a
tela salvando segmento, posição e pausa, retomando onde
estava (mesmo mecanismo do NV-CAT original); girar o aparelho
também retoma em vez de parar. Foto/trecho usam o mesmo fluxo
(polaroid sobreposta; tocar na polaroid sai da tela cheia e
cai na aba Galeria).

Layout Gravações: botões de data (‹ data ›) em cima da
timeline e zoom (24h/6h/1h/10min) embaixo dela, distribuídos
por peso na largura da coluna — sem scroll horizontal.

## Atualização (v0.9, 15/12/2026)

Mesmo sistema do NV-CAT original: tocar no logo do cabeçalho
verifica atualização e verificação silenciosa no máximo 1x/dia
ao abrir (aviso automático de versão nova). Procura na release
mais recente de thianmatos/NV-CAT o asset
`NV-CAT.Viewer.vX.Y.apk` e compara com a própria versão (a
versão do Viewer é independente da tag da release). Janela de
atualização igual à do original: card com logo, pílula
versão/tamanho, "O que há de novo", Atualizar depois / Atualizar
agora; download dentro do app com progresso em %, instalador via
UpdateFileProvider próprio (autoridade
com.christian.nvcat.viewer.updatefiles), permissão de instalar
apps quando falta, e toque no logo oferecendo Instalar agora /
Baixar novamente / Depois se já houver APK baixado e não
instalado. Falha de download/instalador cai para o navegador.

## Convite de família — Plano B3 (v0.11, 15/12/2026)

Teste de campo: convidado conectado não enxergava canais —
o escopo `drive.file` esconde a pasta compartilhada por outra
conta. Sem escopo restrito (drive.readonly/CASA), a saída é o
seletor de documentos do Android: botão **"Escolher pasta da
família"** (Home/Ajustes) abre `ACTION_OPEN_DOCUMENT_TREE`;
o convidado seleciona uma vez a pasta **NV-CAT** em
"Compartilhados comigo" no provedor do Google Drive. A
permissão de leitura da árvore é persistente
(`takePersistableUriPermission`, `ViewerSaf.java`); cada
"Atualizar gravações" revarre a árvore, então segmentos novos
aparecem sem reselecionar (sujeito ao provedor do Drive
refletir os arquivos novos). Lê `index.json`/`presence.json`
e os `.mp4` de `canalNN_nome/AAAA-MM-DD/`; segmento é copiado
para o cache para tocar (seek/reparo). Fluxos anteriores
(código de convite, casa própria, Neste aparelho) mantidos;
se a nuvem não mostra index e há pasta escolhida, cai para
ela. Limites: precisa do app Google Drive instalado e da
conta convidada nele; varredura de árvore grande pode demorar
na primeira vez; revogar o compartilhamento corta o acesso.
Não publicado — teste de campo com a conta convidada decide.
