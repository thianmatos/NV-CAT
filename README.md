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
- **Primeira abertura guiada** — painel de boas-vindas e mini tutorial explicando cada função (dá pra rever em Ajustes). O app abre em **modo claro** na primeira vez; o tema é seu pra trocar depois.

## Instalação

Baixe o APK mais recente em [Releases](https://github.com/thianmatos/NV-CAT/releases) e instale no Android (pode ser preciso permitir instalação de fontes desconhecidas). Requer Android 6.0+ e câmeras ONVIF/RTSP na mesma rede Wi-Fi.

**Dica:** reserve o IP de cada câmera no roteador (DHCP reservation) e use uma senha única por câmera — a identidade por MAC fica ainda mais forte.

## Compilar

Java puro, sem Gradle: `build.sh` usa `aapt2`/`javac`/`d8`/`apksigner` de um SDK Android local. Defina `KS` (caminho do seu keystore) e `KS_PASS` antes de rodar.

---

Desenvolvido com dedicação por Christian Matos • NV-CAT

By @thianmatos
