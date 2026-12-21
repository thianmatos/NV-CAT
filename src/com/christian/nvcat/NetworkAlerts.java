package com.christian.nvcat;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.List;

// Avisos de rede do gravador (21/12/2026, desenho do
// Christian): tudo so com a voz, EXCETO Wi-Fi desconectado,
// que tambem alarma apos 3 minutos (esse para a gravacao).
// - Sem internet (Wi-Fi no ar, sem internet validada):
//   voz apos 3 min: "Sem internet. Gravando localmente."
// - Internet instavel: 3 quedas em 30 min, voz uma vez.
// - Internet restabelecida: voz quando volta apos aviso.
// - Internet estavel: voz apos 10 min sem cair de novo.
// - Wi-Fi desconectado: voz + alarme apos 3 min;
//   reconectou: voz e alarme para.
// Piscada curta nao avisa nada. Respeita o liga/desliga do
// alarme nos Ajustes. Cada transicao vai pro registro.
public final class NetworkAlerts {
    private NetworkAlerts() {}

    private static final long THREE_MIN = 180_000L;
    private static final long STABLE_MS = 600_000L;
    private static final long FALL_WINDOW = 1800_000L;
    private static Context app;
    private static Handler handler;
    private static boolean running;
    private static Boolean lastWifi;
    private static Boolean lastInternet;
    private static long wifiDownSince;
    private static boolean wifiAnnounced;
    private static long internetDownSince;
    private static boolean internetAnnounced;
    private static boolean unstableAnnounced;
    private static long unstableCooldownUntil;
    private static long stableSince;
    private static boolean episodeOpen;
    private static final List<Long> falls = new ArrayList<Long>();

    public static synchronized void start(Context ctx) {
        app = ctx.getApplicationContext();
        if (running) return;
        running = true;
        handler = new Handler(Looper.getMainLooper());
        handler.post(tick);
        DiagLog.log("Rede: monitorando internet/Wi-Fi para avisos de voz.");
    }

    public static synchronized void stop() {
        running = false;
        if (handler != null) handler.removeCallbacks(tick);
    }

    private static final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!running) return;
            try { check(); } catch (Exception e) {
                DiagLog.log("Rede: erro no monitoramento: " + e);
            }
            handler.postDelayed(this, 15_000);
        }
    };

    private static boolean enabled() {
        return app.getSharedPreferences("nvcat", Context.MODE_PRIVATE)
                .getBoolean("alarm_enabled", true);
    }

    private static void check() {
        ConnectivityManager cm = (ConnectivityManager)
                app.getSystemService(Context.CONNECTIVITY_SERVICE);
        boolean wifi = false;
        boolean internet = false;
        if (cm != null) {
            Network net = cm.getActiveNetwork();
            NetworkCapabilities cap = net == null ? null
                    : cm.getNetworkCapabilities(net);
            if (cap != null) {
                wifi = cap.hasTransport(
                        NetworkCapabilities.TRANSPORT_WIFI)
                        || cap.hasTransport(
                                NetworkCapabilities.TRANSPORT_ETHERNET);
                internet = cap.hasCapability(
                        NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        && cap.hasCapability(
                                NetworkCapabilities.NET_CAPABILITY_VALIDATED);
            }
        }
        long now = System.currentTimeMillis();
        if (lastWifi == null || wifi != lastWifi
                || lastInternet == null || internet != lastInternet) {
            DiagLog.log("Rede: Wi-Fi=" + (wifi ? "conectado" : "desconectado")
                    + ", internet=" + (internet ? "validada" : "sem"));
        }
        // ---- Wi-Fi (o grave: para a gravacao) ----
        if (!wifi) {
            if (wifiDownSince == 0) wifiDownSince = now;
            internetDownSince = 0;
            if (!wifiAnnounced && now - wifiDownSince >= THREE_MIN) {
                wifiAnnounced = true;
                episodeOpen = true;
                DiagLog.log("Rede: Wi-Fi desconectado ha 3 min, "
                        + "avisando com voz e alarme.");
                if (enabled()) {
                    CameraAlarm.speakNetwork(
                            "Wi-Fi desconectado. Câmeras fora do ar.");
                    CameraAlarm.networkAlarm(true);
                }
            }
        } else {
            if (wifiAnnounced) {
                wifiAnnounced = false;
                episodeOpen = false;
                CameraAlarm.networkAlarm(false);
                DiagLog.log("Rede: Wi-Fi reconectado, alarme parado.");
                if (enabled()) CameraAlarm.speakNetwork(
                        "Wi-Fi reconectado.");
            }
            wifiDownSince = 0;
            // ---- Internet (Wi-Fi no ar) ----
            if (!internet) {
                stableSince = 0;
                if (internetDownSince == 0) {
                    internetDownSince = now;
                    if (lastInternet != null && lastInternet) {
                        falls.add(now);
                        while (!falls.isEmpty()
                                && now - falls.get(0) > FALL_WINDOW)
                            falls.remove(0);
                        if (falls.size() >= 3
                                && now >= unstableCooldownUntil) {
                            unstableAnnounced = true;
                            episodeOpen = true;
                            unstableCooldownUntil = now + FALL_WINDOW;
                            DiagLog.log("Rede: " + falls.size()
                                    + " quedas de internet em 30 min, "
                                    + "avisando instabilidade so com a voz.");
                            if (enabled()) CameraAlarm.speakNetwork(
                                    "Internet instável.");
                        }
                    }
                }
                if (!internetAnnounced
                        && now - internetDownSince >= THREE_MIN) {
                    internetAnnounced = true;
                    episodeOpen = true;
                    DiagLog.log("Rede: sem internet ha 3 min "
                            + "(Wi-Fi no ar), avisando so com a voz.");
                    if (enabled()) CameraAlarm.speakNetwork(
                            "Sem internet. Gravando localmente.");
                }
            } else {
                if (internetAnnounced || unstableAnnounced) {
                    internetAnnounced = false;
                    unstableAnnounced = false;
                    stableSince = now;
                    DiagLog.log("Rede: internet restabelecida, "
                            + "monitorando estabilidade por 10 min.");
                    if (enabled()) CameraAlarm.speakNetwork(
                            "Internet restabelecida. Enviando gravações.");
                } else if (episodeOpen && stableSince == 0) {
                    stableSince = now;
                }
                internetDownSince = 0;
                if (episodeOpen && stableSince > 0
                        && now - stableSince >= STABLE_MS) {
                    episodeOpen = false;
                    stableSince = 0;
                    falls.clear();
                    DiagLog.log("Rede: internet estavel apos "
                            + "monitoramento.");
                    if (enabled()) CameraAlarm.speakNetwork(
                            "Internet estável.");
                }
            }
        }
        lastWifi = wifi;
        lastInternet = internet;
    }
}
