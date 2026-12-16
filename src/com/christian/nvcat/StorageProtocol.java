package com.christian.nvcat;

import java.io.File;
import java.io.FileOutputStream;
import java.text.Normalizer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

// Protocolo de pastas do NV-CAT (v0.21, pedido do Christian:
// "pasta muito bem organizada").
//
//   <volume>/NV-CAT/
//     LEIA-ME.txt                  <- este protocolo, gravado no volume
//     canal01_<nome>_<mac6>/       <- identidade estavel da camera
//       2026-12-13/                <- dia (AAAA-MM-DD)
//         segmentos/               <- *.mp4 de 1 minuto (+ .part aberto)
//         fotos/                   <- *.jpg do botao Foto
//         exportacoes/             <- copias exportadas/compartilhadas
//       logs/                      <- registros do canal
//
// Regras:
// - canal01..canal10: numero fixo do canal, nunca muda.
// - <nome>: nome da camera sem acento/espaco (Camera_1, Frente_Vovo).
//   Renomear a camera cria pasta nova; a antiga continua legivel.
// - <mac6>: ultimos 6 hex do MAC vinculado (ex.: b5b571). Duas
//   cameras com o mesmo nome nunca colidem; trocar a camera do canal
//   (MAC novo) separa as gravacoes sozinho. Sem MAC ainda: "semmac".
// - Legado continua visivel, nada e apagado/movido na migracao:
//     NV-CAT/canal1_<nome>/*.mp4, NV-CAT/fotos/*.jpg,
//     MeuAndroidCam/canal1_<nome>/*.mp4 (projeto antigo).
// - Retencao: teto ~10 GB por camera somando todas as pastas do
//   canal no volume + manter 5 GB livres no volume apagando as
//   copias mais antigas de todos os canais (nunca o aberto, o
//   recente, nem o que ainda nao subiu pro Drive).
public class StorageProtocol {

    // Retencao local (16/12/2026, pedido do Christian: gravador
    // com so 2 GB livres): manter pelo menos 5 GB livres no
    // volume, apagando as copias locais mais antigas (data da
    // gravacao) ate liberar -- sem apagar o que ainda nao subiu
    // pro Drive nem segmento recente (ver DriveStorage.
    // RetencaoLocal). Volume pequeno (<=10 GB) nao comporta a
    // reserva: volta a regra antiga (500 MB ou 10%).
    public static final long RESERVA_LIVRE_BYTES =
            5L * 1024 * 1024 * 1024;
    // Segmento com inicio ha menos disso nunca e apagado pela
    // poda (fechando/convertendo/a caminho da fila do Drive).
    public static final long RECENTE_PROTEGIDO_MS = 10L * 60 * 1000;

    public static long reservaLivreBytes(long totalBytes) {
        if (totalBytes > 10L * 1024 * 1024 * 1024)
            return RESERVA_LIVRE_BYTES;
        return Math.max(500L * 1024 * 1024, totalBytes / 10);
    }

    public static String sanitizeName(String name) {
        if (name == null) return "Camera";
        String n = Normalizer.normalize(name, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "");
        n = n.replaceAll("[^A-Za-z0-9]+", "_")
                .replaceAll("^_+|_+$", "");
        if (n.isEmpty()) n = "Camera";
        if (n.length() > 32) n = n.substring(0, 32).replaceAll("_+$", "");
        return n;
    }

    public static String macSuffix(String mac) {
        if (mac == null) return "semmac";
        String hex = mac.replaceAll("[^0-9A-Fa-f]", "").toLowerCase(Locale.US);
        if (hex.length() < 6) return "semmac";
        return hex.substring(hex.length() - 6);
    }

    public static String channelDirName(int channel, String name, String mac) {
        return String.format(Locale.US, "canal%02d_%s_%s",
                channel + 1, sanitizeName(name), macSuffix(mac));
    }

    public static File channelDir(File volumeBase, int channel, String name, String mac) {
        return new File(new File(volumeBase, "NV-CAT"),
                channelDirName(channel, name, mac));
    }

    public static String dayName(long whenMs) {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(whenMs));
    }

    public static File segmentsDir(File volumeBase, int channel, String name,
                                   String mac, long whenMs) {
        return new File(new File(channelDir(volumeBase, channel, name, mac),
                dayName(whenMs)), "segmentos");
    }

    public static File photosDir(File volumeBase, int channel, String name,
                                 String mac, long whenMs) {
        return new File(new File(channelDir(volumeBase, channel, name, mac),
                dayName(whenMs)), "fotos");
    }

    public static File exportsDir(File volumeBase, int channel, String name,
                                  String mac, long whenMs) {
        return new File(new File(channelDir(volumeBase, channel, name, mac),
                dayName(whenMs)), "exportacoes");
    }

    public static File logsDir(File volumeBase, int channel, String name, String mac) {
        return new File(channelDir(volumeBase, channel, name, mac), "logs");
    }

    // Canal dono de um arquivo, em qualquer layout conhecido:
    // novo  NV-CAT/canal01_Nome_mac6/2026-12-13/segmentos/x.mp4
    // velho NV-CAT/canal1_Nome/x.mp4  e  MeuAndroidCam/canal1_Nome/x.mp4
    // Sobe ate 4 niveis procurando pasta canal<N>[_...] (parse exato:
    // canal1 nunca casa com canal10).
    public static int channelOf(File f) {
        File dir = f == null ? null : f.getParentFile();
        for (int depth = 0; dir != null && depth < 5; depth++) {
            int ch = parseChannelDir(dir.getName());
            if (ch >= 0) return ch;
            dir = dir.getParentFile();
        }
        return -1;
    }

    public static int parseChannelDir(String dir) {
        if (dir == null || !dir.startsWith("canal")) return -1;
        int i = 5;
        while (i < dir.length() && Character.isDigit(dir.charAt(i))) i++;
        if (i == 5) return -1;
        if (i < dir.length() && dir.charAt(i) != '_') return -1;
        try {
            int ch = Integer.parseInt(dir.substring(5, i)) - 1;
            return (ch >= 0 && ch < 10) ? ch : -1;
        } catch (Exception e) { return -1; }
    }

    // Varredura recursiva de segmentos .mp4 sob uma raiz (NV-CAT ou
    // MeuAndroidCam), qualquer profundidade, sem seguir .part.
    public static void scanSegments(File root, List<File> out, int depth) {
        if (root == null || depth > 6) return;
        File[] files = root.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isDirectory()) {
                scanSegments(f, out, depth + 1);
            } else if (f.getName().toLowerCase(Locale.US).endsWith(".mp4")
                    && f.length() >= 1024) {
                out.add(f);
            }
        }
    }

    public static List<File> scanSegments(File root) {
        List<File> out = new ArrayList<File>();
        scanSegments(root, out, 0);
        return out;
    }

    public static final String PROTOCOL_TEXT =
            "NV-CAT - protocolo de pastas (v0.27)\n"
            + "====================================\n\n"
            + "Onde fica (padrao v0.22): pasta publica do aparelho,\n"
            + "  Armazenamento interno > Download > Gravações NV-CAT\n"
            + "  /storage/emulated/0/Download/Gravações NV-CAT\n"
            + "A pasta do proprio app (Android/data/com.christian.nvcat/\n"
            + "files) e escondida pelo Android no gerenciador de arquivos;\n"
            + "por isso os segmentos fechados e as fotos sao publicados\n"
            + "em Download/Gravações NV-CAT. Em microSD/pendrive/HD a gravacao fica\n"
            + "na pasta do app daquele volume (limite do Android).\n\n"
            + "NV-CAT/\n"
            + "  LEIA-ME.txt                  este arquivo\n"
            + "  canal01_<nome>_<mac6>/       uma pasta por camera\n"
            + "    2026-12-13/                um dia por pasta (AAAA-MM-DD)\n"
            + "      segmentos/               videos .mp4 fragmentados de 1 minuto\n"
            + "      fotos/                   fotos .jpg do botao Foto\n"
            + "      exportacoes/             copias exportadas\n"
            + "    logs/                      registros do canal\n\n"
            + "Identidade da pasta:\n"
            + "- canal01 a canal10: numero fixo do canal.\n"
            + "- <nome>: nome da camera sem acento nem espaco.\n"
            + "- <mac6>: ultimos 6 digitos do MAC da camera vinculada.\n"
            + "  Duas cameras com o mesmo nome nao se misturam, e trocar\n"
            + "  a camera do canal separa as gravacoes automaticamente.\n"
            + "  Antes da primeira vinculacao o sufixo e 'semmac'.\n\n"
            + "Segmentos:\n"
            + "- Nome AAAA-MM-DD_HH-MM-SS.mp4 (inicio do minuto gravado).\n"
            + "- MP4 fragmentado: cada ~2s fecha um fragmento com indice\n"
            + "  proprio; queda perde so o fragmento aberto.\n"
            + "- Enquanto grava, o arquivo e .mp4.part; so vira .mp4 ao\n"
            + "  fechar integro e ser publicado na pasta publica.\n"
            + "- Na tela Gravacoes nao ha atraso: fechado aparece na\n"
            + "  hora e o aberto aparece apos o 1o fragmento (~2s) como\n"
            + "  'gravando agora', tocavel ate o ultimo fragmento.\n\n"
            + "Retencao (sobrescrita NVR):\n"
            + "- Teto de ~10 GB de segmentos por camera neste volume.\n"
            + "- Manter pelo menos 5 GB livres no volume: abaixo disso,\n"
            + "  as copias locais mais antigas (data da gravacao) sao\n"
            + "  apagadas ate liberar, em todos os canais.\n"
            + "- Nunca apaga segmento que ainda nao subiu pro Google\n"
            + "  Drive (quando o Drive esta ativo) nem segmento recente.\n"
            + "- Fotos, exportacoes e logs nao entram na sobrescrita.\n\n"
            + "Apagar gravacoes (v0.23):\n"
            + "- Lixeira no card apaga um segmento; 'Apagar gravacoes'\n"
            + "  apaga o filtro atual (camera + dia), com confirmacao.\n"
            + "- Vale para todas as copias: pasta publica, pasta do app\n"
            + "  e legado. Ha 8 segundos para desfazer na tela.\n\n"
            + "Onde ajustar (v0.24):\n"
            + "- A tela Gravacoes so mostra um resumo de onde grava.\n"
            + "- Escolher armazenamento, abrir a pasta, copiar o\n"
            + "  caminho e copiar gravacoes antigas ficam em Ajustes.\n\n"
            + "Pasta antiga Download/NV-CAT (v0.22/v0.23): continua\n"
            + "sendo lida e pode ser copiada para a nova em Ajustes,\n"
            + "sem apagar os originais.\n\n"
            + "Legado:\n"
            + "- Pastas antigas (NV-CAT/canal1_<nome>/, NV-CAT/fotos/ e\n"
            + "  MeuAndroidCam/) continuam sendo lidas pelo app e nunca\n"
            + "  sao apagadas nem movidas automaticamente.\n";

    // Cria a arvore completa do canal/dia no volume (v0.25).
    public static void ensureTree(File volumeBase, int channel, String name,
                                  String mac, long whenMs) {
        try {
            ensureReadme(volumeBase);
            File seg = segmentsDir(volumeBase, channel, name, mac, whenMs);
            File pho = photosDir(volumeBase, channel, name, mac, whenMs);
            File exp = exportsDir(volumeBase, channel, name, mac, whenMs);
            File log = logsDir(volumeBase, channel, name, mac);
            seg.mkdirs(); pho.mkdirs(); exp.mkdirs(); log.mkdirs();
            // .nomedia em todos os niveis: fora da galeria (v0.32),
            // inclusive microSD/pendrive.
            File[] all = new File[]{new File(volumeBase, "NV-CAT"),
                    seg.getParentFile().getParentFile(), seg.getParentFile(),
                    seg, pho, exp, log};
            for (File d : all) {
                try {
                    if (d != null && d.isDirectory()) {
                        File nm = new File(d, ".nomedia");
                        if (!nm.exists()) new FileOutputStream(nm).close();
                    }
                } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
    }

    // Grava o LEIA-ME na raiz NV-CAT do volume (idempotente).
    public static void ensureReadme(File volumeBase) {
        try {
            File root = new File(volumeBase, "NV-CAT");
            if (!root.exists()) root.mkdirs();
            File readme = new File(root, "LEIA-ME.txt");
            if (readme.exists() && readme.length() == PROTOCOL_TEXT.length()) return;
            FileOutputStream out = new FileOutputStream(readme);
            out.write(PROTOCOL_TEXT.getBytes("UTF-8"));
            out.close();
        } catch (Exception ignored) {}
    }

    // ---------- v1.12-teste: metadados p/ site local/manifestos ----------
    // Inicio do segmento: o nome AAAA-MM-DD_HH-MM-SS manda (fuso do
    // aparelho que gravou). Sem nome valido, cai no mtime - 60s.
    public static long segmentStartMs(File f, long modifiedMs) {
        try {
            String n = f.getName();
            if (n.length() >= 19)
                return new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss",
                        Locale.US).parse(n.substring(0, 19)).getTime();
        } catch (Exception ignored) {}
        long m = modifiedMs > 0 ? modifiedMs : f.lastModified();
        return m > 60000 ? m - 60000 : m;
    }

    // Fim REAL do segmento (mesma regra do recEnd da timeline,
    // v1.08): mtime do fechamento dentro da janela plausivel;
    // fora dela, padrao inicio+63s. Proximo segmento limita.
    public static long segmentEndMs(long startMs, long modifiedMs,
                                    long nextStartMs) {
        long end = startMs + 63000;
        if (modifiedMs > startMs + 1000 && modifiedMs < startMs + 75000)
            end = modifiedMs;
        if (nextStartMs > startMs + 1000 && end > nextStartMs)
            end = nextStartMs;
        return Math.max(end, startMs + 1000);
    }

    // Codec pelo cabecalho do MP4 (caixas hvc1/hev1 = H.265,
    // avc1 = H.264), lendo so o comeco do fluxo. "" se nao souber.
    public static String sniffCodec(java.io.InputStream in) {
        if (in == null) return "";
        try {
            byte[] buf = new byte[65536];
            int total = 0, n;
            while (total < buf.length
                    && (n = in.read(buf, total, buf.length - total)) > 0)
                total += n;
            String head = new String(buf, 0, total, "ISO-8859-1");
            if (head.contains("hvc1") || head.contains("hev1"))
                return "h265";
            if (head.contains("avc1")) return "h264";
        } catch (Exception ignored) {
        } finally {
            try { in.close(); } catch (Exception ignored) {}
        }
        return "";
    }

    public static String sniffCodec(File f) {
        try {
            return sniffCodec(new java.io.FileInputStream(f));
        } catch (Exception e) {
            return "";
        }
    }
}
