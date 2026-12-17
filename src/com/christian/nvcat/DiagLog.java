package com.christian.nvcat;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

// Registro de diagnostico persistente (v1.22): alem da memoria,
// cada linha vai para arquivo (flush imediato), com rotacao.
// Se o Android matar o app ou ele crashar, o registro da sessao
// anterior continua no arquivo e entra no "Compartilhar registro".
public class DiagLog {
    private static final StringBuilder B = new StringBuilder();
    private static File arquivo;
    private static OutputStreamWriter writer;
    private static String sessaoAnterior = "";
    private static final long MAX_BYTES = 512 * 1024;

    public static synchronized void init(Context ctx) {
        if (arquivo != null) return;
        try {
            File dir = new File(ctx.getFilesDir(), "logs");
            if (!dir.exists()) dir.mkdirs();
            arquivo = new File(dir, "registro.txt");
            File antigo = new File(dir, "registro-anterior.txt");
            if (arquivo.exists() && arquivo.length() > 0) {
                // Sessao passada vira "anterior" (sobrevive ao kill).
                if (antigo.exists()) antigo.delete();
                arquivo.renameTo(antigo);
            }
            if (antigo.exists()) {
                byte[] dados = Files.readAllBytes(antigo.toPath());
                String txt = new String(dados, StandardCharsets.UTF_8);
                if (txt.length() > 120000)
                    txt = txt.substring(txt.length() - 120000);
                sessaoAnterior = txt;
            }
            writer = new OutputStreamWriter(
                    new FileOutputStream(arquivo, true),
                    StandardCharsets.UTF_8);
        } catch (Exception e) {
            arquivo = null;
            writer = null;
        }
    }

    public static synchronized void log(String s) {
        String linha = new SimpleDateFormat("HH:mm:ss", Locale.US)
                .format(new Date()) + "  " + s + "\n";
        B.append(linha);
        if (B.length() > 200000) B.delete(0, B.length() - 200000);
        if (writer != null) {
            try {
                writer.write(linha);
                writer.flush();
                if (arquivo != null && arquivo.length() > MAX_BYTES) {
                    writer.close();
                    File antigo = new File(arquivo.getParentFile(),
                            "registro-anterior.txt");
                    if (antigo.exists()) antigo.delete();
                    arquivo.renameTo(antigo);
                    writer = new OutputStreamWriter(
                            new FileOutputStream(arquivo, true),
                            StandardCharsets.UTF_8);
                }
            } catch (Exception ignored) {}
        }
    }

    public static synchronized String all() {
        String base = sessaoAnterior.isEmpty() ? B.toString()
                : "===== SESSAO ANTERIOR (sobreviveu ao fechamento) =====\n"
                + sessaoAnterior
                + "\n===== SESSAO ATUAL =====\n" + B.toString();
        // v1.71: breadcrumbs do motor VPN (processo :vpn) no
        // mesmo registro compartilhado, p/ diagnostico.
        try {
            if (arquivo != null) {
                File vpn = new File(arquivo.getParentFile()
                        .getParentFile(), "registro-vpn.txt");
                if (vpn.exists() && vpn.length() > 0) {
                    byte[] dados = Files.readAllBytes(vpn.toPath());
                    String txt = new String(dados,
                            StandardCharsets.UTF_8);
                    if (txt.length() > 60000)
                        txt = txt.substring(txt.length() - 60000);
                    base += "\n===== MOTOR VPN (registro-vpn.txt) =====\n"
                            + txt;
                }
            }
        } catch (Exception ignored) {}
        return base;
    }

    public static synchronized void clear() { B.setLength(0); }
}
