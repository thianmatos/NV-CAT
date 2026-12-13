# NV-CAT — protocolo de pastas (v0.24)

Pedido do Christian: "criar um protocolo de pasta muito bem organizado".

## Estrutura

```
<volume>/Android/data/com.christian.nvcat/files/
  NV-CAT/
    LEIA-ME.txt                        protocolo gravado no volume
    canal01_<nome>_<mac6>/             uma pasta por câmera
      2026-12-13/                      um dia por pasta (AAAA-MM-DD)
        segmentos/                     vídeos .mp4 fragmentados de 1 minuto
        fotos/                         fotos .jpg do botão Foto
        exportacoes/                   cópias exportadas/compartilhadas
      logs/                            registros do canal
    canal02_<nome>_<mac6>/
      ...
```

Exemplo real (canal 1, "Câmera 1", MAC `1c:4e:a2:b5:b5:71`):

```
NV-CAT/canal01_Camera_1_b5b571/2026-12-13/segmentos/2026-12-13_09-00-18.mp4
NV-CAT/canal01_Camera_1_b5b571/2026-12-13/fotos/2026-12-13_09-05-00.jpg
```

## Identidade da pasta

- `canal01`–`canal10`: número fixo do canal, nunca muda.
- `<nome>`: nome da câmera sanitizado — sem acento, sem espaço,
  só `[A-Za-z0-9_]` ("Câmera 1" → `Camera_1`, "Frente Vovó" →
  `Frente_Vovo`). Renomear a câmera cria pasta nova; a antiga
  continua sendo lida pelo seletor/reprodução.
- `<mac6>`: últimos 6 hex do MAC vinculado ao canal. Duas câmeras
  com o mesmo nome nunca colidem; trocar a câmera física do canal
  (MAC novo) separa as gravações automaticamente. Antes da primeira
  vinculação por prova de senha, o sufixo é `semmac`.

## Segmentos

- Nome `AAAA-MM-DD_HH-MM-SS.mp4` (início do minuto gravado),
  sempre começando em quadro-chave.
- MP4 fragmentado (v0.26): `ftyp+moov(mvex/trex)+moof/mdat` a cada ~2s, sync por fragmento; queda perde só o fragmento aberto e o `.part` interrompido é recuperado até o último fragmento inteiro.
- Enquanto grava: `.mp4.part`; só vira `.mp4` ao fechar íntegro.
- Sem atraso (v0.27, MP4 fragmentado): segmento fechado aparece
  na hora; o aberto aparece após o 1º fragmento (~2s) como
  "gravando agora", tocável até o último fragmento fechado, e a
  reprodução acompanha os fragmentos novos até fechar e avançar.
  O segmento gravando agora não pode ser apagado.

## Varredura (seletor e reprodução)

Recursiva, em todos os volumes conhecidos, deduplicada por caminho
canônico, aceitando todos os layouts:

| Layout | Exemplo |
|---|---|
| Novo (v0.21) | `NV-CAT/canal01_Camera_1_b5b571/2026-12-13/segmentos/*.mp4` |
| Anterior | `NV-CAT/canal1_C_mera_1/*.mp4` |
| Legado Meu Android Cam | `MeuAndroidCam/canal1_C_mera_1/*.mp4` |
| Fotos antigas | `NV-CAT/fotos/*.jpg` (só leitura; novas vão pro protocolo) |

O canal dono é resolvido subindo até 4 níveis procurando a pasta
`canal<N>[_...]` com parse exato do número (canal1 nunca casa com
canal10). **Migração sem perda:** nada é movido nem apagado
automaticamente; gravações novas nascem no protocolo e as antigas
continuam visíveis no mesmo seletor.

## Retenção (sobrescrita NVR, por canal)

- Teto de ~10 GB de segmentos por câmera em cada volume, somando
  layout novo e legado.
- Se o volume apertar (menos de 500 MB ou 10% livres), apaga os
  segmentos mais antigos daquela câmera primeiro.
- Fotos, exportações, logs e o segmento aberto (`.part`) nunca
  entram na sobrescrita.

## Onde o protocolo aparece

- `LEIA-ME.txt` gravado na raiz `NV-CAT/` de cada volume ao gravar,
  fotografar ou tocar em "Gravar LEIA-ME" (Ajustes/Diagnóstico).
- Cartão "Organização das pastas" em **Ajustes** e **Diagnóstico**,
  com o nome real da pasta de cada canal configurado.
- Este documento no projeto: `docs/PROTOCOLO-DE-PASTAS.md`.
- Código: `StorageProtocol.java` (única fonte das regras).

## v0.22 — pasta pública fácil de achar

O Christian procurou a pasta dos vídeos e não achou: ela ficava em
`Android/data/com.christian.nvcat/files/NV-CAT`, que o Android
esconde no gerenciador de arquivos. A partir da v0.22 o padrão é a
**pasta pública** via MediaStore (Android 10+, sem permissão extra):

```
Armazenamento interno > Download > Gravações NV-CAT
/storage/emulated/0/Download/Gravações NV-CAT/
  LEIA-ME.txt
  canal01_<nome>_<mac6>/AAAA-MM-DD/segmentos/*.mp4
  canal01_<nome>_<mac6>/AAAA-MM-DD/fotos/*.jpg
```

- A gravação nasce temporária (`.part`) na pasta do app e, ao fechar
  íntegra, é **publicada** em `Download/Gravações NV-CAT/...` com o mesmo
  protocolo; a cópia é conferida por tamanho antes de apagar a
  temporária. Se a publicação falhar, o segmento fica na pasta do
  app e continua visível em Gravações.
- Fotos seguem o mesmo caminho (`.../fotos/`).
- Quem estava no armazenamento interno migra para o público uma vez;
  quem escolheu removível/todos mantém. MicroSD/pendrive/HD continuam
  na pasta do app do volume: o Android não deixa publicar em
  `Download` de cartão/USB sem escolha manual de pasta (SAF).
- A tela Gravações mostra só um resumo compacto de "Onde grava"
  (toque leva a Ajustes). Escolher armazenamento e os botões
  **Abrir pasta Download/Gravações NV-CAT**, **Copiar caminho da pasta** e
  **Copiar gravações antigas para Download/Gravações NV-CAT** ficam em
  **Ajustes** (v0.24; migração com conferência por tamanho,
  originais mantidos, nunca apagados).
- A varredura lê a pasta pública + pastas do app + legado
  `MeuAndroidCam`; cópia migrada e original idênticos aparecem uma
  vez só. Reprodução de segmento público usa o Uri do MediaStore.
- Retenção na pasta pública: teto ~10 GB por canal, mais antigos
  primeiro.

## Apagar gravações (v0.23)

- Cada card da tela Gravações tem a lixeira (círculo rosa pastel,
  ícone vermelho) à direita: apaga aquele segmento com confirmação
  (câmera, data/hora, tamanho).
- O botão **Apagar gravações** apaga o filtro atual (câmera
  selecionada + dia selecionado ou Todos), com confirmação forte
  mostrando quantidade e tamanho total. O segmento gravando
  agora não entra.
- A exclusão vale para **todas as cópias** do segmento: pasta
  pública `Download/Gravações NV-CAT` (via MediaStore), pasta do app em todos
  os volumes e legado `MeuAndroidCam` — nada de fantasma voltando
  na varredura.
- Depois de confirmar há **8 segundos para desfazer** (banner na
  tela Gravações); só então os arquivos são apagados de verdade.
  Cada exclusão e falha vai para o registro do Diagnóstico.

## v0.24 — opções no lugar certo + veredito da pasta

- Gravações: seletor de câmera, resumo compacto "Onde grava"
  (toque → Ajustes), dias/linha do tempo/lista/apagar. Sem botões
  de armazenamento nesta tela.
- Ajustes: escolha de armazenamento + abrir/copiar caminho/migrar
  antigas, organizados numa seção só.
- Nome final pedido pelo Christian: **`Download/Gravações NV-CAT`**
  (ele não achou a pasta `Download/NV-CAT`). A antiga continua
  sendo lida/reproduzida/apagada junto e pode ser copiada para a
  nova em Ajustes, sem apagar originais; cópias idênticas aparecem
  uma vez só (dedupe canal+nome+tamanho).
- Veredito: a pasta pública está **correta** — é a pasta pública
  via MediaStore, sem duplicar o protocolo (canal/dia/segmentos é
  o mesmo da pasta do app; cópias idênticas aparecem uma vez só na
  lista e são apagadas juntas). O risco real era outro: arquivo
  público pode não responder `exists()/length()` pelo caminho cru
  (armazenamento com escopo); a v0.24 usa o tamanho/Uri do
  MediaStore para tamanho, presença e reprodução.

## Fora da galeria (v0.32)

Arquivo `.nomedia` em todos os níveis (raiz, canal, dia,
segmentos/fotos/exportacoes/logs), inclusive na árvore local de
microSD/pendrive. Além disso, `.mp4`/`.jpg` são publicados na
coleção Downloads do MediaStore com MIME genérico
(`application/octet-stream`): inserir com `video/mp4` criava linha
visível na galeria mesmo com `.nomedia`. Ao abrir, o app varre as
pastas existentes (nova e antiga `Download/NV-CAT`), cria os
`.nomedia` que faltam e troca o MIME das linhas já indexadas —
sem apagar arquivo nem a linha Downloads. A pasta continua visível
no app Arquivos; o NV-CAT acha, toca, apaga e compartilha como
antes (o compartilhamento define `video/mp4` no intent).
