# NV-CAT 🐱📷

**NVR local universal para Android** — suas câmeras ONVIF/RTSP gravando direto no seu aparelho, sem conta, sem nuvem obrigatória e sem depender de servidor de terceiros.

> Oi, eu sou o Christian Matos, criador do NV-CAT Local NVR. Agradeço imensamente pela confiança no meu app de NVR local! Ele foi desenvolvido com muito carinho para que você tenha controle total, seguro e prático das suas gravações diretamente no seu dispositivo. Aproveite ao máximo o app!

## O que ele faz

- **Universal e local** — câmeras genéricas ONVIF/RTSP, sem trava de marca, assinatura ou nuvem. Gravação, linha do tempo e eventos ficam no seu aparelho, na sua rede.
- **Identidade por MAC + prova de senha** — cada canal é vinculado ao MAC da câmera. Se o IP mudar, o app reencontra a câmera certa; se outra câmera aparecer naquele IP, o canal fica offline. **Ele nunca grava a câmera errada.**
- **Ao Vivo** — grade com todos os canais, tela cheia, PTZ e interface que some deixando só o indicador ao vivo.
- **Ao vivo de fora de casa (gravador v1.74 + Viewer v0.69)** — no Viewer, a aba **Ao vivo** mostra as câmeras de qualquer lugar: o gravador acorda a transmissão pela rede privada embutida nos dois apps (sem abrir porta no roteador e sem a senha das câmeras sair do gravador), transmite quadro a quadro com pouco atraso e desliga sozinho uns 5 minutos depois que o último espectador sai. Ligue **Ao vivo de fora** nos Ajustes do gravador e autorize a rede privada uma vez em cada aparelho; o Viewer traz um tutorial na primeira abertura da aba.
- **Gravação 24/7** — botão único liga/desliga tudo; segmentos de 1 minuto em MP4 fragmentado (se faltar energia, você perde no máximo o fragmento atual), organizados em pastas por canal/dia e **fora da galeria**.
- **Reprodução** — linha do tempo pelo relógio, com zoom (24h/6h/1h/10min), velocidades 0.5x–4x e **Gravar trecho** para exportar um clipe.
- **Câmeras difíceis bem-vindas** — inclusive as que não mandam quadro-chave (IDR): o NV-CAT decodifica por intra-refresh ao vivo e na reprodução.
- **Nuvem grátis no SEU Google Drive (v1.12)** — opcional: os segmentos sobem para o Drive da sua própria conta, com teto de GB configurável (apaga os mais antigos), envio só no Wi-Fi e fila que retoma sozinha. Sem servidor do desenvolvedor, sem custo, sem ninguém vendo suas gravações. Se quiser mais espaço, você compra do Google direto.
- **Site companheiro (v1.12)** — https://thianmatos.github.io/nvcat-site/ : entre com o Google e escolha **Uso armazenamento Local** ou **Uso armazenamento em Nuvem (Google Drive)**. No modo local, o site pede pelo Drive e o app liga o servidor local sob demanda (desligado por padrão, senha configurável, desliga sozinho sem uso) e devolve o link clicável — sem digitar IP.
- **Timeline completa** — barra de rolagem puxadora ao lado do zoom, reprodução vertical ou horizontal, botão **Reproduzir Gravação**, fim real de cada segmento na faixa azul, velocidades 0.5x–4x e exportação de trecho.
- **Galeria NV-CAT** — fotos e trechos com marca d'água só do logo, animação de foto saindo da câmera, seleção múltipla para apagar.
- **Áudio gravado** junto com o vídeo, botão Luz/Áudio no ao vivo e PTZ rápido enquanto segura a seta.
- **Primeira abertura guiada** — painel de boas-vindas e mini tutorial explicando cada função (dá pra rever em Ajustes). O app abre em **modo claro** na primeira vez; o tema é seu pra trocar depois.

## Dois apps, uma casa: NV-CAT + NV-CAT Viewer

Um complementa o outro — por isso os dois moram nesta mesma página e saem juntos em cada release:

| App | Para quem | O que faz |
|---|---|---|
| **NV-CAT** | O aparelho **servidor fixo** da casa (um celular/tablet/TV box antigo serve) | Grava as câmeras 24/7, guarda local e/ou sobe para o seu Google Drive, convida a família |
| **NV-CAT Viewer** | **Família e usuários** que só querem acompanhar | Assiste às gravações (nuvem ou aparelho) e ao **ao vivo** de qualquer lugar, tira foto, salva trechos e tem galeria. Não grava câmeras |

### Tutorial da família: convites e assistir às gravações

Um aparelho grava, todos os outros assistem. Tutorial completo e sem jargão, para mandar para a família: [site companheiro](https://thianmatos.github.io/nvcat-site/tutorial.html).

> **O ponto que mais confunde:** o e-mail que o Google manda **não traz código nenhum** — é só um aviso de que a pasta foi compartilhada, e não precisa fazer nada com ele. O **código do convite** é gerado no app de quem grava e enviado para a pessoa por WhatsApp (ou outro jeito).

**Quem grava (só uma vez):**

1. No aparelho servidor, ligue o armazenamento em nuvem (**Google Drive**) em **Ajustes**, entrando com a sua conta Google, e ligue a gravação. As gravações sobem para a pasta **NV-CAT** do seu Drive.
2. Para convidar: **Ajustes → Convidar família**, digite o **e-mail Google** da pessoa e toque em **Convidar**.
3. Toque em **Compartilhar código de convite**: o Android abre a janela de compartilhar com o texto pronto (explicação + código `NVCAT1....`). Escolha o WhatsApp e a conversa da pessoa e envie — não precisa digitar nada.

**Convidado (só uma vez):**

1. Instale o **NV-CAT Viewer** desta página e confira que o app **Google Drive** está instalado e logado com a **conta convidada**.
2. Abra o Viewer, toque em **Entrar com Google** com a conta convidada. Na conversa do WhatsApp, copie o código da mensagem (segurar o dedo → **Copiar**; copiar a mensagem inteira também funciona), volte ao Viewer, toque em **Aceitar convite**, cole no campo (segurar o dedo → **Colar**) e confirme. Ninguém digita o código na mão: quem grava compartilha o texto pronto, quem assiste copia e cola.
3. Toque em **Escolher pasta da família** → **Google Drive** → **Compartilhados comigo** → pasta **NV-CAT** → **Usar esta pasta**. A pasta só é escolhida uma vez; gravações novas entram em **Atualizar gravações**.
4. Abra a aba **Gravações**: escolha canal e dia, toque na linha do tempo (faixas azuis), use zoom 24h/6h/1h/10min, tela cheia, **Foto** e **Gravar trecho**/**Salvar trecho** (ficam na **Galeria**).

Convidado só assiste: não grava, não apaga, não mexe nas câmeras. Gravações já na nuvem funcionam mesmo com o servidor desligado; novas só com ele gravando. Para tirar alguém, **Revogar** (vermelho) ao lado do nome na lista de convidados. **Nunca** deixe a pasta NV-CAT como "qualquer pessoa com o link" — mantenha **Restrito**; o acesso da família é pelo convite + escolher a pasta, não pelo link.

**Problemas comuns:** linha do tempo vazia com canais aparecendo = pasta ainda não escolhida (passo 3 do convidado) ou zoom/dia sem gravação; pasta não aparece em "Compartilhados comigo" = Drive logado em outra conta ou convite para e-mail errado; "no e-mail não tem código" = é assim mesmo, peça o código pelo WhatsApp. Atualizações: faixa **"Atualização disponível"** dentro do app ou toque no **logo**.

Sem querer instalar nada, a família também pode assistir pelo [site companheiro](https://thianmatos.github.io/nvcat-site/).

### Atualizações (v1.25 / Viewer v0.9)

Os dois apps avisam dentro do app quando há atualização: uma faixa **"Atualização disponível"** aparece abaixo do cabeçalho ao abrir (verificação no máximo 1x/dia) e tocar nela abre a janela de atualização. Também dá para tocar no **logo** a qualquer momento para verificar na hora. O download é dentro do app, com progresso, e a instalação é por cima, sem perder configurações nem gravações.

## Instalação

Baixe os APKs mais recentes em [Releases](https://github.com/thianmatos/NV-CAT/releases): **NV-CAT** no aparelho que vai gravar e **NV-CAT Viewer** nos aparelhos de quem vai assistir. Instale no Android (pode ser preciso permitir instalação de fontes desconhecidas). Requer Android 6.0+ e câmeras ONVIF/RTSP na mesma rede Wi-Fi.

**Dica:** reserve o IP de cada câmera no roteador (DHCP reservation) e use uma senha única por câmera — a identidade por MAC fica ainda mais forte.

## Compilar

Java puro, sem Gradle: `build.sh` (gravador) e `viewer/build.sh` (Viewer, código em `viewer/`) usam `aapt2`/`javac`/`d8`/`apksigner` de um SDK Android local. Defina `KS` (caminho do seu keystore) e `KS_PASS` antes de rodar.

---

Desenvolvido com dedicação por Christian Matos • NV-CAT

By @thianmatos
