package com.christian.nvcat;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;

import java.util.Locale;

// Alarme de camera desconectada (pedido do Christian, 17/12/2026,
// depois que a "Frente casa" passou a noite sem gravar com a
// opcao NVR/ONVIF desligada nela):
// - vale para canais configurados 1..10, GRAVANDO OU NAO
//   (ordem do Christian 17/12: "mesmo que o servidor nao
//   esteja gravando"); sem sessao de gravacao, a presenca e
//   provada por sonda ONVIF leve (MAC no ultimo IP, varredura
//   se o IP mudou), nunca por "alguma camera respondeu";
// - 1 hora desconectada sem reconectar -> alarme;
// - ciclo: som de alarme (canal de alarme, fura silencioso e
//   Nao perturbe comum), pausa, voz "Camera N desconectada";
// - repete de 5 em 5 minutos ate desligar manualmente;
// - reconectou: para sozinho e fala "Camera N reconectada";
// - reconectou antes de 1 hora: relogio zera, silencio.
// O relogio de desconexao fica nas prefs: update/reboot do
// gravador nao zera a contagem. Tempos de teste (1 min / 30 s)
// existem nos Ajustes so para validar sem esperar 1 hora.
public final class CameraAlarm {
    private CameraAlarm() {}

    public static final String ACTION_OFF = "com.christian.nvcat.ALARME_DESLIGAR";
    private static final int NOTIF_ID = 77;
    private static final String CHANNEL_ID = "nvcat_alarme_camera";

    private static Context app;
    private static Handler handler;
    private static boolean running;
    private static final boolean[] alarming = new boolean[CamRecorder.MAX_CHANNELS];
    private static final boolean[] silenced = new boolean[CamRecorder.MAX_CHANNELS];
    // Recaida: canal que caiu de novo dentro do monitoramento
    // de estabilidade (Christian, 18/12/2026).
    private static final boolean[] relapse = new boolean[CamRecorder.MAX_CHANNELS];
    private static final long PROBATION_MS = 600_000L;
    private static boolean alarmActive;
    // Wi-Fi desconectado (21/12/2026): unico aviso de rede
    // com alarme; os demais sao so voz (NetworkAlerts).
    private static boolean wifiAlarming;
    private static boolean wifiSilenced;
    private static long nextCycleAt;
    private static int cycleCount;
    private static Ringtone ringtone;
    private static boolean soundOn;
    private static int savedAlarmVolume = -1;
    private static int savedFilter = -1;
    private static TextToSpeech tts;
    private static boolean ttsReady;
    private static BroadcastReceiver offReceiver;
    public static volatile boolean appForeground;

    private static SharedPreferences prefs() {
        return app.getSharedPreferences("nvcat", Context.MODE_PRIVATE);
    }

    // Regra do Christian (17/12/2026): na versao de TESTE o
    // alarme vale gravando ou nao; na versao OFICIAL publicada
    // so vale com o servidor gravando.
    public static boolean testBuild(Context ctx) {
        return ctx.getPackageName().endsWith(".teste");
    }

    public static boolean enabled(Context ctx) {
        return ctx.getSharedPreferences("nvcat", Context.MODE_PRIVATE)
                .getBoolean("alarm_enabled", true);
    }

    public static long thresholdMs(Context ctx) {
        return ctx.getSharedPreferences("nvcat", Context.MODE_PRIVATE)
                .getLong("alarm_threshold_ms", 3600_000L);
    }

    public static long repeatMs(Context ctx) {
        return ctx.getSharedPreferences("nvcat", Context.MODE_PRIVATE)
                .getLong("alarm_repeat_ms", 300_000L);
    }

    public static synchronized void start(Context ctx) {
        app = ctx.getApplicationContext();
        if (running) return;
        running = true;
        handler = new Handler(Looper.getMainLooper());
        initTts();
        registerOffReceiver();
        handler.post(tick);
        NetworkAlerts.start(app);
        DiagLog.log("Alarme de camera: monitorando (limite "
                + (thresholdMs(app) / 1000) + "s, repeticao "
                + (repeatMs(app) / 1000) + "s, ligado=" + enabled(app) + ").");
    }

    public static synchronized void stop() {
        running = false;
        NetworkAlerts.stop();
        if (handler != null) handler.removeCallbacks(tick);
        stopEngine();
        if (offReceiver != null && app != null) {
            try { app.unregisterReceiver(offReceiver); } catch (Exception ignored) {}
            offReceiver = null;
        }
    }

    private static void initTts() {
        if (tts != null) return;
        try {
            tts = new TextToSpeech(app, new TextToSpeech.OnInitListener() {
                @Override public void onInit(int s) {
                    if (s == TextToSpeech.SUCCESS && tts != null) {
                        int r = tts.setLanguage(new Locale("pt", "BR"));
                        ttsReady = r != TextToSpeech.LANG_MISSING_DATA
                                && r != TextToSpeech.LANG_NOT_SUPPORTED;
                        DiagLog.log("Alarme de camera: voz pt-BR "
                                + (ttsReady ? "pronta." : "NAO disponivel neste aparelho."));
                    }
                }
            });
        } catch (Exception e) {
            DiagLog.log("Alarme de camera: TTS falhou ao iniciar: " + e);
        }
    }

    private static void registerOffReceiver() {
        if (offReceiver != null) return;
        offReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                manualOff();
            }
        };
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                app.registerReceiver(offReceiver, new IntentFilter(ACTION_OFF),
                        Context.RECEIVER_NOT_EXPORTED);
            } else {
                app.registerReceiver(offReceiver, new IntentFilter(ACTION_OFF));
            }
        } catch (Exception ignored) {}
    }

    private static boolean channelConfigured(SharedPreferences p, int ch) {
        // Oficial: so canal com gravacao ligada entra no alarme.
        if ((app == null || !testBuild(app))
                && !p.getBoolean("ch" + ch + "_record", false)) return false;
        String ip = p.getString("cam_ch" + ch + "_ip", "");
        String mac = p.getString("cam_ch" + ch + "_mac", "");
        return (ip != null && !ip.isEmpty()) || (mac != null && !mac.isEmpty());
    }

    // Presenca provada por sonda (sem gravacao): ultimo instante
    // em que o MAC do canal respondeu na rede.
    private static final long[] probeSeenAt = new long[CamRecorder.MAX_CHANNELS];
    private static final long[] probeNextAt = new long[CamRecorder.MAX_CHANNELS];
    private static final long[] sweepNextAt = new long[CamRecorder.MAX_CHANNELS];

    public static boolean hasConfigured(Context ctx) {
        if (app == null) app = ctx.getApplicationContext();
        SharedPreferences p = ctx.getSharedPreferences("nvcat", Context.MODE_PRIVATE);
        for (int ch = 0; ch < CamRecorder.MAX_CHANNELS; ch++)
            if (channelConfigured(p, ch)) return true;
        return false;
    }

    private static String normMac(String mac) {
        return mac == null ? "" : mac.toLowerCase(Locale.US)
                .replaceAll("[^0-9a-f]", "");
    }

    // Sonda leve de presenca em fio proprio: ultimo IP primeiro
    // (fingerprint ONVIF, MAC tem que conferir); se falhar e ja
    // passou o intervalo, varre a sub-rede na porta 5000 e
    // confere o MAC de quem responder. Nunca adota outra camera.
    private static void probePresence(final int ch) {
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    SharedPreferences p = prefs();
                    String wantMac = normMac(p.getString("cam_ch" + ch + "_mac", ""));
                    String ip = p.getString("cam_ch" + ch + "_ip", "");
                    String user = p.getString("cam_ch" + ch + "_user", "admin");
                    String pass = p.getString("cam_ch" + ch + "_pass", "");
                    if (wantMac.isEmpty()) return;
                    if (ip != null && !ip.isEmpty()) {
                        CamRecorder.Fingerprint fp =
                                CamRecorder.fingerprintCamera(ip, user, pass);
                        if (wantMac.equals(normMac(fp.mac))) {
                            probeSeenAt[ch] = System.currentTimeMillis();
                            return;
                        }
                    }
                    long now = System.currentTimeMillis();
                    if (now < sweepNextAt[ch]) return;
                    sweepNextAt[ch] = now + 180_000;
                    String prefix = null;
                    if (ip != null && ip.contains("."))
                        prefix = ip.substring(0, ip.lastIndexOf('.') + 1);
                    if (prefix == null) return;
                    final java.util.List<String> responding =
                            java.util.Collections.synchronizedList(
                                    new java.util.ArrayList<String>());
                    java.util.concurrent.ExecutorService pool =
                            java.util.concurrent.Executors.newFixedThreadPool(12);
                    final java.util.concurrent.CountDownLatch latch =
                            new java.util.concurrent.CountDownLatch(254);
                    for (int i = 1; i < 255; i++) {
                        final String candidate = prefix + i;
                        pool.execute(new Runnable() {
                            @Override public void run() {
                                try {
                                    java.net.Socket sock = new java.net.Socket();
                                    sock.connect(new java.net.InetSocketAddress(
                                            candidate, 5000), 600);
                                    sock.close();
                                    responding.add(candidate);
                                } catch (Exception ignored) {}
                                latch.countDown();
                            }
                        });
                    }
                    pool.shutdown();
                    latch.await(20, java.util.concurrent.TimeUnit.SECONDS);
                    for (String candidate : responding) {
                        CamRecorder.Fingerprint fp =
                                CamRecorder.fingerprintCamera(candidate, user, pass);
                        if (wantMac.equals(normMac(fp.mac))) {
                            probeSeenAt[ch] = System.currentTimeMillis();
                            p.edit().putString("cam_ch" + ch + "_ip", candidate).apply();
                            DiagLog.log("[canal " + (ch + 1) + "] Alarme: sonda achou "
                                    + "a camera em " + candidate + " (MAC confere).");
                            return;
                        }
                    }
                } catch (Exception e) {
                    DiagLog.log("[canal " + (ch + 1) + "] Alarme: sonda falhou: " + e);
                }
            }
        }, "nvcat-alarme-sonda-" + ch).start();
    }

    private static final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!running) return;
            try { check(); } catch (Exception e) {
                DiagLog.log("Alarme de camera: erro no monitoramento: " + e);
            }
            handler.postDelayed(this, 10_000);
        }
    };

    private static void check() {
        SharedPreferences p = prefs();
        boolean on = p.getBoolean("alarm_enabled", true);
        long threshold = p.getLong("alarm_threshold_ms", 3600_000L);
        long now = System.currentTimeMillis();
        SharedPreferences.Editor ed = null;
        for (int ch = 0; ch < CamRecorder.MAX_CHANNELS; ch++) {
            if (!channelConfigured(p, ch)) {
                if (alarming[ch]) { alarming[ch] = false; silenced[ch] = false; }
                continue;
            }
            boolean online = CamRecorder.session(ch).online()
                    || now - probeSeenAt[ch] < 120_000;
            if (testBuild(app) && !CamRecorder.session(ch).online()
                    && now >= probeNextAt[ch]) {
                probeNextAt[ch] = now + 45_000;
                probePresence(ch);
            }
            String key = "alarm_disc_since_ch" + ch;
            long since = p.getLong(key, 0);
            if (online) {
                if (since != 0) {
                    if (ed == null) ed = p.edit();
                    ed.putLong(key, 0);
                    // Instabilidade (Christian, 18/12/2026): conta
                    // so queda de 2 a 10 minutos (curta nao conta;
                    // 10+ ja e alarme). 7 dessas em 1 hora -> aviso
                    // SO com a voz, sem som nem repeticao.
                    long fallMs = now - since;
                    if (fallMs >= 120_000L && fallMs < 600_000L
                            && !alarming[ch]) {
                        String fallsKey = "alarm_falls_ch" + ch;
                        String falls = p.getString(fallsKey, "");
                        StringBuilder kept = new StringBuilder();
                        int fallCount = 1;
                        if (falls != null && !falls.isEmpty()) {
                            for (String part : falls.split(",")) {
                                try {
                                    long t = Long.parseLong(part.trim());
                                    if (now - t < 3600_000L) {
                                        if (kept.length() > 0)
                                            kept.append(",");
                                        kept.append(t);
                                        fallCount++;
                                    }
                                } catch (Exception ignored) {}
                            }
                        }
                        if (fallCount >= 7) {
                            ed.putString(fallsKey, "");
                            DiagLog.log("[canal " + (ch + 1)
                                    + "] Alarme: " + fallCount
                                    + " quedas de 2-10 min em 1 hora, "
                                    + "avisando instabilidade so com a voz.");
                            speak("Câmera " + (ch + 1)
                                    + " instável, verifique as causas.");
                        } else {
                            if (kept.length() > 0) kept.append(",");
                            kept.append(now);
                            ed.putString(fallsKey, kept.toString());
                            DiagLog.log("[canal " + (ch + 1)
                                    + "] Alarme: queda de "
                                    + (fallMs / 60000) + " min contada ("
                                    + fallCount + "/7 em 1 hora).");
                        }
                    }
                }
                if (alarming[ch]) {
                    alarming[ch] = false;
                    silenced[ch] = false;
                    relapse[ch] = false;
                    // Monitoramento de estabilidade: 10 min de olho
                    // apos reconectar de um alarme (desligado na mao
                    // ou sozinho); recaida nesse periodo alarma na
                    // hora, sem esperar o limite de novo.
                    if (ed == null) ed = p.edit();
                    ed.putLong("alarm_probation_until_ch" + ch,
                            now + PROBATION_MS);
                    DiagLog.log("[canal " + (ch + 1) + "] Alarme: camera "
                            + "reconectou, alarme parado. Monitorando "
                            + "estabilidade por 10 min.");
                    if (!anyAlarming()) stopEngine();
                    speak("Câmera " + (ch + 1) + " reconectada. "
                            + "Monitorando estabilidade por 10 minutos.");
                    updateNotification();
                } else {
                    long probUntil = p.getLong(
                            "alarm_probation_until_ch" + ch, 0);
                    if (probUntil > 0 && now >= probUntil) {
                        if (ed == null) ed = p.edit();
                        ed.putLong("alarm_probation_until_ch" + ch, 0);
                        DiagLog.log("[canal " + (ch + 1) + "] Alarme: "
                                + "camera estavel apos monitoramento.");
                        speak("Câmera " + (ch + 1) + " estável.");
                    }
                }
            } else {
                if (since == 0) {
                    since = now;
                    if (ed == null) ed = p.edit();
                    ed.putLong(key, since);
                    DiagLog.log("[canal " + (ch + 1) + "] Alarme: camera "
                            + "desconectada, contando o tempo.");
                }
                long probUntil = p.getLong(
                        "alarm_probation_until_ch" + ch, 0);
                boolean inProbation = probUntil > 0 && now < probUntil;
                if (on && !alarming[ch] && inProbation) {
                    // Recaida: SO a voz, sem som de alarme nem
                    // popup (pedido dele, 18/12/2026). Se ficar
                    // fora, o alarme normal de 10 min assume.
                    if (ed == null) ed = p.edit();
                    ed.putLong("alarm_probation_until_ch" + ch, 0);
                    DiagLog.log("[canal " + (ch + 1) + "] Alarme: camera "
                            + "caiu de novo dentro do monitoramento, "
                            + "avisando so com a voz.");
                    speak("Câmera " + (ch + 1) + " caiu de novo.");
                } else if (on && !alarming[ch] && now - since >= threshold) {
                    alarming[ch] = true;
                    silenced[ch] = false;
                    DiagLog.log("[canal " + (ch + 1) + "] Alarme: camera "
                            + "desconectada ha " + ((now - since) / 60000)
                            + " min, disparando alarme.");
                    if (!alarmActive) {
                        alarmActive = true;
                        nextCycleAt = now;
                    } else {
                        nextCycleAt = Math.min(nextCycleAt, now);
                    }
                    updateNotification();
                }
            }
        }
        if (ed != null) ed.apply();
        if (alarmActive && anyAlarming() && now >= nextCycleAt) {
            nextCycleAt = now + repeatMs(app);
            alarmCycle();
        }
        if (alarmActive && !anyAlarming()) stopEngine();
    }

    private static boolean anyAlarming() {
        if (wifiAlarming && !wifiSilenced) return true;
        for (int i = 0; i < alarming.length; i++)
            if (alarming[i] && !silenced[i]) return true;
        return false;
    }

    // Voz dos avisos de rede (sem alarme, exceto Wi-Fi).
    public static synchronized void speakNetwork(String msg) {
        if (app == null) return;
        if (handler == null) handler = new Handler(Looper.getMainLooper());
        initTts();
        speak(msg);
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                if (!alarmActive) { restoreVolume(); restoreDnd(); }
            }
        }, 6000);
    }

    public static synchronized void networkAlarm(boolean on) {
        if (on) {
            wifiAlarming = true;
            wifiSilenced = false;
            if (!alarmActive) {
                alarmActive = true;
                nextCycleAt = System.currentTimeMillis();
            }
            updateNotification();
            if (handler != null && running) {
                // ciclo imediato sem esperar o tick de 10s
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (alarmActive && anyAlarming()) {
                            nextCycleAt = System.currentTimeMillis()
                                    + repeatMs(app);
                            alarmCycle();
                        }
                    }
                });
            }
        } else {
            wifiAlarming = false;
            wifiSilenced = false;
            if (!anyAlarming()) stopEngine();
            else updateNotification();
        }
    }

    public static synchronized int cycleCount() { return cycleCount; }

    // Canais em alarme agora (0-based), para a janela popup.
    public static synchronized java.util.List<Integer> alarmingChannels() {
        java.util.List<Integer> out = new java.util.ArrayList<Integer>();
        for (int i = 0; i < alarming.length; i++)
            if (alarming[i] && !silenced[i]) out.add(i);
        return out;
    }

    public static String macFor(Context ctx, int ch) {
        String mac = ctx.getSharedPreferences("nvcat", Context.MODE_PRIVATE)
                .getString("cam_ch" + ch + "_mac", "");
        return mac == null ? "" : mac;
    }

    public static synchronized boolean isAlarmActive() {
        return alarmActive && anyAlarming();
    }

    public static synchronized String statusText(Context ctx) {
        if (app == null) app = ctx.getApplicationContext();
        SharedPreferences p = ctx.getSharedPreferences("nvcat", Context.MODE_PRIVATE);
        if (!p.getBoolean("alarm_enabled", true)) return "Alarme desligado nos Ajustes.";
        StringBuilder sb = new StringBuilder();
        long now = System.currentTimeMillis();
        for (int ch = 0; ch < CamRecorder.MAX_CHANNELS; ch++) {
            if (!channelConfigured(p, ch)) continue;
            if (alarming[ch] && !silenced[ch]) {
                if (sb.length() > 0) sb.append("\n");
                sb.append("Câmera ").append(ch + 1).append(": ALARME ATIVO");
            } else if (!CamRecorder.session(ch).online()
                    && System.currentTimeMillis() - probeSeenAt[ch] >= 120_000) {
                long since = p.getLong("alarm_disc_since_ch" + ch, 0);
                if (since > 0) {
                    if (sb.length() > 0) sb.append("\n");
                    sb.append("Câmera ").append(ch + 1)
                            .append(": desconectada há ")
                            .append(Math.max(0, (now - since) / 60000)).append(" min");
                }
            }
        }
        return sb.length() == 0
                ? "Todas as câmeras configuradas estão conectadas."
                : sb.toString();
    }

    public static synchronized void manualOff() {
        boolean was = isAlarmActive();
        for (int i = 0; i < alarming.length; i++)
            if (alarming[i]) silenced[i] = true;
        if (wifiAlarming) wifiSilenced = true;
        stopEngine();
        cancelNotification();
        if (was) DiagLog.log("Alarme de camera: desligado manualmente.");
    }

    // Teste imediato a partir dos Ajustes: som + pausa + voz,
    // sem esperar desconexao nenhuma.
    public static synchronized void testNow(Context ctx) {
        app = ctx.getApplicationContext();
        if (handler == null) handler = new Handler(Looper.getMainLooper());
        initTts();
        DiagLog.log("Alarme de camera: teste manual de som e voz.");
        playSound(4000);
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                speak("Câmera 2 desconectada.");
                handler.postDelayed(new Runnable() {
                    @Override public void run() {
                        if (!alarmActive) { restoreVolume(); restoreDnd(); }
                    }
                }, 5000);
            }
        }, 5000);
    }

    private static void alarmCycle() {
        cycleCount++;
        updateNotification();
        playSound(4000);
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                if (!alarmActive || !anyAlarming()) return;
                if (wifiAlarming && !wifiSilenced)
                    speak("Wi-Fi desconectado. Câmeras fora do ar.");
                for (int ch = 0; ch < alarming.length; ch++) {
                    if (alarming[ch] && !silenced[ch])
                        speak(relapse[ch]
                                ? "Câmera " + (ch + 1) + " caiu de novo."
                                : "Câmera " + (ch + 1) + " desconectada.");
                }
                handler.postDelayed(new Runnable() {
                    @Override public void run() {
                        // Entre ciclos devolve volume/Nao perturbe;
                        // o proximo ciclo sobe tudo de novo.
                        if (alarmActive) { restoreVolume(); restoreDnd(); }
                    }
                }, 6000);
            }
        }, 5000);
    }

    private static void playSound(final long durationMs) {
        if (soundOn) return;
        soundOn = true;
        bypassDnd();
        raiseVolume();
        try {
            Uri uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
            if (uri == null)
                uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
            ringtone = RingtoneManager.getRingtone(app, uri);
            if (ringtone != null) {
                ringtone.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build());
                ringtone.play();
                handler.postDelayed(new Runnable() {
                    @Override public void run() {
                        if (ringtone != null && ringtone.isPlaying()) ringtone.stop();
                        soundOn = false;
                    }
                }, durationMs);
                return;
            }
        } catch (Exception e) {
            DiagLog.log("Alarme de camera: som falhou: " + e);
        }
        soundOn = false;
    }

    private static void speak(String msg) {
        if (!ttsReady || tts == null) {
            DiagLog.log("Alarme de camera: sem voz pt-BR para falar: " + msg);
            return;
        }
        Bundle params = new Bundle();
        params.putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_ALARM);
        bypassDnd();
        raiseVolume();
        tts.speak(msg, TextToSpeech.QUEUE_ADD, params,
                "nvcat-alarme-" + System.currentTimeMillis());
    }

    private static void raiseVolume() {
        AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        if (savedAlarmVolume < 0)
            savedAlarmVolume = am.getStreamVolume(AudioManager.STREAM_ALARM);
        try {
            am.setStreamVolume(AudioManager.STREAM_ALARM,
                    am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0);
        } catch (Exception ignored) {}
    }

    private static void restoreVolume() {
        if (savedAlarmVolume < 0 || app == null) return;
        AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
        if (am != null) {
            try {
                am.setStreamVolume(AudioManager.STREAM_ALARM, savedAlarmVolume, 0);
            } catch (Exception ignored) {}
        }
        savedAlarmVolume = -1;
    }

    // Fura o Nao perturbe em silencio total, se o usuario tiver
    // concedido o acesso a politica de notificacoes (uma vez,
    // nas configuracoes). Sem a concessao, o canal de alarme ja
    // fura silencioso/vibrar e o Nao perturbe comum, igual ao
    // despertador.
    private static void bypassDnd() {
        NotificationManager nm = (NotificationManager)
                app.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null || !nm.isNotificationPolicyAccessGranted()) return;
        int filter = nm.getCurrentInterruptionFilter();
        if (filter != NotificationManager.INTERRUPTION_FILTER_ALL
                && filter != NotificationManager.INTERRUPTION_FILTER_ALARMS
                && savedFilter < 0) {
            savedFilter = filter;
            try {
                nm.setInterruptionFilter(
                        NotificationManager.INTERRUPTION_FILTER_ALARMS);
            } catch (Exception ignored) {}
        }
    }

    private static void restoreDnd() {
        if (savedFilter < 0 || app == null) return;
        NotificationManager nm = (NotificationManager)
                app.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && nm.isNotificationPolicyAccessGranted()) {
            try { nm.setInterruptionFilter(savedFilter); }
            catch (Exception ignored) {}
        }
        savedFilter = -1;
    }

    public static boolean dndAccessGranted(Context ctx) {
        NotificationManager nm = (NotificationManager)
                ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        return nm != null && nm.isNotificationPolicyAccessGranted();
    }

    private static void stopEngine() {
        alarmActive = false;
        soundOn = false;
        if (ringtone != null && ringtone.isPlaying()) ringtone.stop();
        if (tts != null) tts.stop();
        restoreVolume();
        restoreDnd();
        cancelNotification();
    }

    private static void updateNotification() {
        if (app == null) return;
        if (!anyAlarming()) { cancelNotification(); return; }
        NotificationManager nm = (NotificationManager)
                app.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= 26
                && nm.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel c = new NotificationChannel(CHANNEL_ID,
                    "Alarme de câmera desconectada",
                    NotificationManager.IMPORTANCE_HIGH);
            c.setDescription("Avisa quando uma câmera fica 1 hora sem gravar");
            nm.createNotificationChannel(c);
        }
        StringBuilder sb = new StringBuilder();
        if (wifiAlarming && !wifiSilenced) sb.append("Wi-Fi");
        for (int ch = 0; ch < alarming.length; ch++) {
            if (alarming[ch] && !silenced[ch]) {
                if (sb.length() > 0) sb.append(", ");
                sb.append("Câmera ").append(ch + 1);
            }
        }
        Intent open = new Intent(app, MainActivity.class);
        PendingIntent openPi = PendingIntent.getActivity(app, 78, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent off = new Intent(ACTION_OFF).setPackage(app.getPackageName());
        PendingIntent offPi = PendingIntent.getBroadcast(app, 79, off,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(app, CHANNEL_ID)
                : new Notification.Builder(app);
        b.setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(thresholdMs(app) >= 3600_000L
                        ? "Câmera desconectada há 1 hora"
                        : "Câmera desconectada (teste)")
                .setContentText(sb.toString() + " sem gravar. Confira energia, "
                        + "Wi-Fi e a opção NVR/ONVIF da câmera.")
                .setStyle(new Notification.BigTextStyle().bigText(
                        sb.toString() + " sem gravar. Confira energia, Wi-Fi "
                                + "e a opção NVR/ONVIF da câmera."))
                .setCategory(Notification.CATEGORY_ALARM)
                .setPriority(Notification.PRIORITY_MAX)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setContentIntent(openPi);
        // Com o app aberto a janelinha ja avisa; full-screen so
        // com app fechado/tela apagada (senao o banner da
        // notificacao cai em cima da janelinha -- campo 17/12).
        if (!appForeground) b.setFullScreenIntent(openPi, true);
        b
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(
                        R.mipmap.ic_launcher, "Desligar alarme", offPi).build());
        try { nm.notify(NOTIF_ID, b.build()); } catch (Exception ignored) {}
    }

    private static void cancelNotification() {
        if (app == null) return;
        NotificationManager nm = (NotificationManager)
                app.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.cancel(NOTIF_ID);
    }
}
