# NV-CAT 🐱📷

**NVR local universal para Android** — suas câmeras ONVIF/RTSP gravando direto no seu aparelho, sem conta, sem nuvem obrigatória e sem depender de servidor de terceiros.

> Oi, eu sou o Christian Matos, criador do NV-CAT Local NVR. Agradeço imensamente pela confiança no meu app de NVR local! Ele foi desenvolvido com muito carinho para que você tenha controle total, seguro e prático das suas gravações diretamente no seu dispositivo. Aproveite ao máximo o app!

## O que ele faz

- **Universal e local** — câmeras genéricas ONVIF/RTSP, sem trava de marca, assinatura ou nuvem. Gravação, linha do tempo e eventos ficam no seu aparelho, na sua rede.
- **Identidade por MAC + prova de senha** — cada canal é vinculado ao MAC da câmera. Se o IP mudar, o app reencontra a câmera certa; se outra câmera aparecer naquele IP, o canal fica offline. **Ele nunca grava a câmera errada.**
- **Ao Vivo** — grade com todos os canais, tela cheia, PTZ e interface que some deixando só o indicador ao vivo.
- **Gravação 24/7** — botão único liga/desliga tudo; segmentos de 1 minuto em MP4 fragmentado (se faltar energia, você perde no máximo o fragmento atual), organizados em pastas por canal/dia e **fora da galeria**.
- **Reprodução** — linha do tempo pelo relógio, com zoom (24h/6h/1h/10min), velocidades 0.5x–4x e **Gravar trecho** para exportar um clipe.
- **Câmeras difíceis bem-vindas** — inclusive as que não mandam quadro-chave (IDR): o NV-CAT decodifica por intra-refresh ao vivo e na reprodução.
- **Nuvem grátis no SEU Google Drive (v1.12)** — opcional: os segmentos sobem para o Drive da sua própria conta, com teto de GB configurável (apaga os mais antigos), envio só no Wi-Fi e fila que retoma sozinha. Sem servidor do desenvolvedor, sem custo, sem ninguém vendo suas gravações. Se quiser mais espaço, você compra do Google direto.
- **Site companheiro (v1.12)** — https://thianmatos.github.io/nvcat-site/ : entre com o Google e escolha **Uso armazenamento Local** ou **Uso armazenamento em Nuvem (Google Drive)**. No modo local, o site pede pelo Drive e o app liga o servidor local sob demanda (desligado por padrão, senha configurável, desliga sozinho sem uso) e devolve o link clicável — sem digitar IP.
- **Timeline completa** — barra de rolagem puxadora ao lado do zoom, reprodução vertical ou horizontal, botão **Reproduzir Gravação**, fim real de cada segmento na faixa azul, velocidades 0.5x–4x e exportação de trecho.
- **Galeria NV-CAT** — fotos e trechos com marca d'água só do logo, animação de foto saindo da câmera, seleção múltipla para apagar.
- **Áudio gravado** junto com o vídeo, botão Luz/Áudio no ao vivo e PTZ rápido enquanto segura a seta.
- **Primeira abertura guiada** — painel de boas-vindas e mini tutorial explicando cada função (dá pra rever em Ajustes). O app abre em **modo claro** na primeira vez; o tema é seu pra trocar depois.

## Instalação

Baixe o APK mais recente em [Releases](https://github.com/thianmatos/NV-CAT/releases) e instale no Android (pode ser preciso permitir instalação de fontes desconhecidas). Requer Android 6.0+ e câmeras ONVIF/RTSP na mesma rede Wi-Fi.

**Dica:** reserve o IP de cada câmera no roteador (DHCP reservation) e use uma senha única por câmera — a identidade por MAC fica ainda mais forte.

## Compilar

Java puro, sem Gradle: `build.sh` usa `aapt2`/`javac`/`d8`/`apksigner` de um SDK Android local. Defina `KS` (caminho do seu keystore) e `KS_PASS` antes de rodar.

---

Desenvolvido com dedicação por Christian Matos • NV-CAT

By @thianmatos
