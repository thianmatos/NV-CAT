package com.christian.nvcat;

import android.app.AlarmManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.provider.Settings;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.NetworkInterface;
import java.net.URL;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Verificacao automatica periodica de atualizacao (18/12/2026,
// ordem do Christian): 1x/dia, alarme inexato (economico de
// bateria, o sistema agrupa com outros), so com internet,
// falha silenciosa. Na mesma checagem a copia se apresenta
// (app + versao + canal + codigo embaralhado do aparelho),
// igual a checagem manual pelo logo, que continua existindo.
// Atualizacao nova vira faixa no app + notificacao discreta,
// sem forcar instalacao. Nao toca gravacao, Ao vivo, tunel,
// Drive, alarme nem audio.
public class UpdateCheckReceiver extends BroadcastReceiver {
    private static final long DIA_MS = 24L * 3600 * 1000;
    private static final String PREFS = "nvcat";
    private static final String APP = "gravador";
    private static final String ROTULO = "NV-CAT";

    // Agenda (ou reagenda) a checagem diaria. Chamado ao abrir
    // o app, no boot e apos atualizar o app. Inexato de
    // proposito: pode atrasar um pouco, gasta quase nada.
    public static void agendar(Context ctx) {
        try {
            AlarmManager am = (AlarmManager)
                    ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            Intent i = new Intent(ctx, UpdateCheckReceiver.class);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23)
                flags |= PendingIntent.FLAG_IMMUTABLE;
            PendingIntent pi = PendingIntent.getBroadcast(ctx, 18771, i, flags);
            long last = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getLong("update_last_check", 0);
            long quando = last + DIA_MS;
            long minimo = System.currentTimeMillis() + 15L * 60 * 1000;
            if (quando < minimo) quando = minimo;
            am.setInexactRepeating(AlarmManager.RTC, quando,
                    AlarmManager.INTERVAL_DAY, pi);
            DiagLog.log("Atualizacao automatica: agendada 1x/dia");
        } catch (Exception e) {
            DiagLog.log("Atualizacao automatica: agendar falhou (silencioso): " + e);
        }
    }

    @Override public void onReceive(final Context ctx, Intent intent) {
        DiagLog.init(ctx);
        // Versao nova terminou de instalar por cima: avisa
        // "Atualizacao concluida" uma vez, mesmo sem abrir o app.
        if (intent != null && Intent.ACTION_MY_PACKAGE_REPLACED
                .equals(intent.getAction()))
            UpdateNotify.onPackageReplaced(ctx);
        agendar(ctx);
        final PendingResult pendente = goAsync();
        new Thread(new Runnable() {
            @Override public void run() {
                try { verificar(ctx); }
                catch (Exception e) {
                    DiagLog.log("Atualizacao automatica: falhou (silencioso): " + e);
                } finally {
                    if (pendente != null) pendente.finish();
                }
            }
        }, "nvcat-update-auto").start();
    }

    private void verificar(Context ctx) {
        SharedPreferences prefs =
                ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long last = prefs.getLong("update_last_check", 0);
        // Ja checou (manual, abertura ou automatica) ha menos
        // de 20h: nao repete, apresentacao continua 1x/dia.
        if (System.currentTimeMillis() - last < 20L * 3600 * 1000) return;
        if (!temInternet(ctx)) {
            DiagLog.log("Atualizacao automatica: sem internet, adiada");
            return;
        }
        pingTestemunha(ctx, prefs);
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(
                    "https://api.github.com/repos/thianmatos/NV-CAT/releases/latest")
                    .openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            c.setRequestProperty("Accept", "application/vnd.github+json");
            c.setRequestProperty("User-Agent", userAgent(ctx));
            if (c.getResponseCode() != 200) {
                DiagLog.log("Atualizacao automatica: HTTP " + c.getResponseCode());
                return;
            }
            BufferedReader r = new BufferedReader(
                    new InputStreamReader(c.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String linha;
            while ((linha = r.readLine()) != null) sb.append(linha);
            r.close();
            org.json.JSONObject j = new org.json.JSONObject(sb.toString());
            org.json.JSONArray assets = j.optJSONArray("assets");
            String bestUrl = null, bestName = "", bestVer = "";
            long bestSize = 0;
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    org.json.JSONObject a = assets.optJSONObject(i);
                    if (a == null) continue;
                    String name = a.optString("name", "");
                    String lower = name.toLowerCase(Locale.US);
                    if (!lower.endsWith(".apk")) continue;
                    if (lower.contains("viewer")) continue;
                    boolean isTvAsset = lower.contains("tv");
                    boolean isTesteAsset = lower.contains("teste");
                    String pkg = ctx.getPackageName();
                    if (pkg.endsWith(".tv")) { if (!isTvAsset) continue; }
                    else if (pkg.endsWith(".teste")) { if (!isTesteAsset) continue; }
                    else if (isTvAsset || isTesteAsset) continue;
                    Matcher mm = Pattern
                            .compile("(?i)\\.v(\\d+\\.\\d+(?:\\.\\d+)?)\\.apk$")
                            .matcher(name);
                    if (!mm.find()) continue;
                    String ver = mm.group(1);
                    if (bestVer.isEmpty() || compareVersions(ver, bestVer) > 0) {
                        bestVer = ver;
                        bestUrl = a.optString("browser_download_url", null);
                        bestName = name;
                        bestSize = a.optLong("size", 0);
                    }
                }
            }
            prefs.edit().putLong("update_last_check",
                    System.currentTimeMillis()).apply();
            String instalada = versao(ctx);
            DiagLog.log("Atualizacao automatica: instalada=" + instalada
                    + " ultima=" + bestVer);
            if (!bestVer.isEmpty() && compareVersions(bestVer, instalada) > 0
                    && bestUrl != null && !bestUrl.isEmpty()) {
                prefs.edit()
                        .putString("update_avail_version", bestVer)
                        .putLong("update_avail_size", bestSize)
                        .putString("update_avail_body", j.optString("body", ""))
                        .putString("update_avail_url", bestUrl)
                        .putString("update_avail_name", bestName)
                        .apply();
                notificar(ctx, prefs, bestVer);
            } else if (!bestVer.isEmpty()) {
                prefs.edit().remove("update_avail_version")
                        .remove("update_avail_size").remove("update_avail_body")
                        .remove("update_avail_url").remove("update_avail_name")
                        .apply();
            }
        } catch (Exception e) {
            DiagLog.log("Atualizacao automatica: falha na verificacao (silencioso): " + e);
        }
    }

    private boolean temInternet(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            Network n = cm.getActiveNetwork();
            if (n == null) return false;
            NetworkCapabilities cap = cm.getNetworkCapabilities(n);
            return cap != null && cap.hasCapability(
                    NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Exception e) { return false; }
    }

    private void notificar(Context ctx, SharedPreferences prefs, String ver) {
        try {
            if (ver.equals(prefs.getString("update_notified_version", "")))
                return;
            if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(
                    "android.permission.POST_NOTIFICATIONS")
                    != android.content.pm.PackageManager.PERMISSION_GRANTED)
                return;
            NotificationManager nm = (NotificationManager)
                    ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            // Canal v2 IMPORTANCE_HIGH (22/12/2026, pedido do
            // Christian): aviso de versao nova flutua na tela
            // (heads-up), nao so na cortina. Importancia de
            // canal existente e imutavel, por isso id novo; o
            // antigo e apagado. Sem fullScreenIntent.
            String canalId = "nvcat_atualizacao_v2";
            if (Build.VERSION.SDK_INT >= 26
                    && nm.getNotificationChannel(canalId) == null) {
                nm.createNotificationChannel(new NotificationChannel(
                        canalId, "Atualização NV-CAT",
                        NotificationManager.IMPORTANCE_HIGH));
                try { nm.deleteNotificationChannel("nvcat_atualizacao"); }
                catch (Exception ignored) {}
            }
            Intent abrir = new Intent(ctx, MainActivity.class);
            abrir.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23)
                flags |= PendingIntent.FLAG_IMMUTABLE;
            PendingIntent pi = PendingIntent.getActivity(ctx, 18772, abrir, flags);
            android.app.Notification.Builder b =
                    Build.VERSION.SDK_INT >= 26
                    ? new android.app.Notification.Builder(ctx, canalId)
                    : new android.app.Notification.Builder(ctx);
            b.setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle(ROTULO + " v" + ver + " disponível")
                    .setContentText("Toque para abrir e atualizar quando quiser.")
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    // Android < 8: prioridade alta faz flutuar;
                    // nos novos manda o canal. Texto visivel na
                    // tela bloqueada.
                    .setPriority(android.app.Notification.PRIORITY_HIGH)
                    .setVisibility(android.app.Notification.VISIBILITY_PUBLIC);
            nm.notify(18773, b.build());
            prefs.edit().putString("update_notified_version", ver).apply();
        } catch (Exception ignored) {}
    }

    private String versao(Context ctx) {
        try {
            return ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (Exception e) { return "0"; }
    }
    private String userAgent(Context ctx) {
        return "NV-CAT/" + versao(ctx) + " (Android)";
    }
    private int[] parseVersion(String v) {
        if (v == null) return new int[]{0};
        String t = v.trim();
        if (t.startsWith("v") || t.startsWith("V")) t = t.substring(1);
        int dash = t.indexOf('-');
        if (dash >= 0) t = t.substring(0, dash);
        String[] parts = t.split("\\.");
        int[] out = new int[Math.max(1, parts.length)];
        for (int i = 0; i < parts.length; i++) {
            try { out[i] = Integer.parseInt(parts[i].replaceAll("[^0-9]", "")); }
            catch (Exception e) { out[i] = 0; }
        }
        return out;
    }
    private int compareVersions(String a, String b) {
        int[] x = parseVersion(a), y = parseVersion(b);
        int n = Math.max(x.length, y.length);
        for (int i = 0; i < n; i++) {
            int xi = i < x.length ? x[i] : 0;
            int yi = i < y.length ? y[i] : 0;
            if (xi != yi) return xi < yi ? -1 : 1;
        }
        return 0;
    }

    // Mesma apresentacao da checagem manual: app + versao +
    // canal + codigo embaralhado. Chave local nunca sai do
    // aparelho. Falha silenciosa.
    private String chaveLocalDispositivo(Context ctx, SharedPreferences prefs) {
        try {
            String[] ifs = {"wlan0", "eth0"};
            for (String nome : ifs) {
                NetworkInterface ni = NetworkInterface.getByName(nome);
                if (ni == null) continue;
                byte[] mac = ni.getHardwareAddress();
                if (mac == null || mac.length < 6) continue;
                StringBuilder sb = new StringBuilder();
                boolean zerado = true;
                for (byte b : mac) {
                    sb.append(String.format("%02x", b & 0xff));
                    if (b != 0) zerado = false;
                }
                String hex = sb.toString();
                if (!zerado && !"020000000000".equals(hex))
                    return "mac:" + hex;
            }
        } catch (Exception ignored) {}
        try {
            String aid = Settings.Secure.getString(ctx.getContentResolver(),
                    Settings.Secure.ANDROID_ID);
            if (aid != null && aid.length() >= 8
                    && !"9774d56d682e549c".equals(aid))
                return "aid:" + aid;
        } catch (Exception ignored) {}
        String guardada = prefs.getString("dispositivo_chave_local", null);
        if (guardada == null) {
            guardada = "uuid:" + UUID.randomUUID().toString();
            prefs.edit().putString("dispositivo_chave_local", guardada).apply();
        }
        return guardada;
    }
    private String hmacHex(String chave, String msg) {
        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(
                    chave.getBytes("UTF-8"), "HmacSHA256"));
            byte[] out = mac.doFinal(msg.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : out) sb.append(String.format("%02x", b & 0xff));
            return sb.toString();
        } catch (Exception e) { return null; }
    }
    private void pingTestemunha(Context ctx, SharedPreferences prefs) {
        // Copia sem assinatura oficial nao se apresenta como
        // oficial (18/12/2026).
        if (!AssinaturaOficial.oficial(ctx)) {
            DiagLog.log("Assinatura: copia sem assinatura oficial, "
                    + "apresentacao automatica nao enviada.");
            return;
        }
        try {
            String dispositivo = hmacHex(
                    "nvcat-controle-distribuicao-v1-by-thianmatos",
                    chaveLocalDispositivo(ctx, prefs));
            String canal = MainActivity.CANAL_DISTRIBUICAO;
            HttpURLConnection c = (HttpURLConnection) new URL(
                    "https://nvcat-monitor.matoschristian682.workers.dev/ping")
                    .openConnection();
            c.setConnectTimeout(5000);
            c.setReadTimeout(5000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("User-Agent", userAgent(ctx));
            String corpo = "{\"app\":\"" + APP + "\",\"versao\":\""
                    + versao(ctx) + "\",\"canal\":\"" + canal + "\""
                    + (dispositivo != null
                        ? ",\"dispositivo\":\"" + dispositivo + "\"" : "")
                    + "}";
            OutputStream out = c.getOutputStream();
            out.write(corpo.getBytes("UTF-8"));
            out.close();
            int code = c.getResponseCode();
            String resposta = "";
            try {
                InputStream in = code >= 200 && code < 300
                        ? c.getInputStream() : c.getErrorStream();
                if (in != null) {
                    byte[] buf = new byte[4096];
                    int n = in.read(buf);
                    if (n > 0) resposta = new String(buf, 0, n, "UTF-8");
                    in.close();
                }
            } catch (Exception ignored) {}
            DiagLog.log("Testemunha: ping automatico canal=" + canal
                    + " http=" + code + " dispositivo="
                    + (dispositivo != null ? "codigo" : "sem-codigo"));
            c.disconnect();
            if (dispositivo != null && resposta.contains("\"desafio\"")) {
                Matcher m = Pattern
                        .compile("\"desafio\"\\s*:\\s*\"([a-f0-9]{16,64})\"")
                        .matcher(resposta);
                if (m.find()) {
                    String prova = hmacHex(dispositivo, m.group(1));
                    if (prova != null) {
                        HttpURLConnection c2 = (HttpURLConnection) new URL(
                                "https://nvcat-monitor.matoschristian682.workers.dev/prova")
                                .openConnection();
                        c2.setConnectTimeout(5000);
                        c2.setReadTimeout(5000);
                        c2.setRequestMethod("POST");
                        c2.setDoOutput(true);
                        c2.setRequestProperty("Content-Type", "application/json");
                        c2.setRequestProperty("Accept", "application/json");
                        c2.setRequestProperty("User-Agent", userAgent(ctx));
                        String corpo2 = "{\"app\":\"" + APP + "\",\"versao\":\""
                                + versao(ctx) + "\",\"canal\":\"" + canal
                                + "\",\"dispositivo\":\"" + dispositivo
                                + "\",\"resposta\":\"" + prova + "\"}";
                        OutputStream out2 = c2.getOutputStream();
                        out2.write(corpo2.getBytes("UTF-8"));
                        out2.close();
                        DiagLog.log("Testemunha: prova automatica http="
                                + c2.getResponseCode());
                        c2.disconnect();
                    }
                }
            }
        } catch (Exception e) {
            DiagLog.log("Testemunha: ping automatico falhou (silencioso): "
                    + e.getMessage());
        }
    }
}
