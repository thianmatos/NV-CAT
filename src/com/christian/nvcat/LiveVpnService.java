package com.christian.nvcat;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Properties;

// Processo separado ":vpn" do "Ao vivo de fora" (v1.71,
// campo 17/12 14:40): e AQUI, e so aqui, que as libs nativas
// do motor tsnet sao carregadas -- mesmo isolamento provado
// no VPN Teste v1.3. Se o motor cair (sinal, seccomp, OOM),
// morre este processo; o app e a gravacao (processo
// principal) nem percebem, fora o batimento que para.
//
// Foreground service com notificacao honesta de espera.
// START_NOT_STICKY: se o Android matar, quem decide religar
// (com protecao de loop) e o vigia no processo principal.
// Estado p/ a tela/presence vai em arquivo
// (live-vpn-status.properties, escrita atomica + batimento).
// O proxy escuta na rede privada e repassa p/ o LiveServer
// do processo principal em 127.0.0.1:8766; a senha das
// cameras nunca sai do gravador.
public class LiveVpnService extends Service {
    public static final String ACTION_START =
            "com.christian.nvcat.LIVE_VPN_START";
    public static final String ACTION_STOP =
            "com.christian.nvcat.LIVE_VPN_STOP";

    private volatile boolean running = false;
    private volatile int state = LiveVpn.STARTING;
    private volatile String vpnIp = "";
    private volatile String authUrl = "";
    private volatile String lastError = "";
    private volatile boolean proxyUp = false;
    private Thread worker = null;
    private volatile int generation = 0;

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        LiveVpn.crumb(this, ":vpn onCreate pid="
                + android.os.Process.myPid() + " modelo="
                + Build.MODEL + " android=" + Build.VERSION.RELEASE
                + " sdk=" + Build.VERSION.SDK_INT);
        final Thread.UncaughtExceptionHandler prev =
                Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(
                new Thread.UncaughtExceptionHandler() {
            @Override public void uncaughtException(Thread th,
                    Throwable e) {
                LiveVpn.crumb(LiveVpnService.this,
                        ":vpn CRASH " + th.getName() + ": " + e);
                if (prev != null) prev.uncaughtException(th, e);
            }
        });
        try {
            startForeground(7, buildNotification(),
                    Build.VERSION.SDK_INT >= 29 ? 1073741824 : 0);
        } catch (Throwable t) {
            LiveVpn.crumb(this, ":vpn startForeground ERRO: " + t);
            try { startForeground(7, buildNotification()); }
            catch (Throwable ignored) {}
        }
    }

    @Override public int onStartCommand(Intent intent, int flags,
            int startId) {
        String action = intent == null ? null : intent.getAction();
        LiveVpn.crumb(this, ":vpn onStartCommand action=" + action);
        if (ACTION_STOP.equals(action)) {
            shutdown("interruptor desligado");
            return START_NOT_STICKY;
        }
        if (!running) {
            running = true;
            final int gen = ++generation;
            state = LiveVpn.STARTING;
            writeStatus();
            worker = new Thread(new Runnable() {
                @Override public void run() { workerLoop(gen); }
            }, "nvcat-live-vpn-motor");
            worker.setDaemon(true);
            worker.start();
        }
        return START_NOT_STICKY;
    }

    private void shutdown(String why) {
        running = false;
        generation++;
        state = LiveVpn.OFF;
        proxyUp = false;
        vpnIp = "";
        authUrl = "";
        LiveVpn.crumb(this, ":vpn desligando motor (" + why + ")");
        try { VpnEngine.closeProxies(); } catch (Throwable ignored) {}
        try { VpnEngine.stop(); } catch (Throwable ignored) {}
        writeStatus();
        try { stopForeground(true); } catch (Throwable ignored) {}
        stopSelf();
    }

    @Override public void onDestroy() {
        LiveVpn.crumb(this, ":vpn onDestroy running=" + running);
        running = false;
        super.onDestroy();
    }

    @Override public void onTaskRemoved(Intent rootIntent) {
        // Tirar o app dos recentes nao desliga a espera: quem
        // manda e o interruptor dos Ajustes.
        LiveVpn.crumb(this, ":vpn onTaskRemoved (segue em espera)");
        super.onTaskRemoved(rootIntent);
    }

    // Vigia do motor (mesma logica da v1.70, agora isolada):
    // start sob demanda deste servico, proxy quando conectado,
    // batimento de estado a cada volta.
    private void workerLoop(final int gen) {
        long nextProxyTry = 0;
        String publishedIp = "";
        try {
            while (running && gen == generation) {
                if (!VpnEngine.isStarted()) {
                    state = LiveVpn.STARTING;
                    writeStatus();
                    LiveVpn.crumb(this,
                            ":vpn antes VpnEngine.start");
                    String r = VpnEngine.start(this,
                            LiveVpn.HOSTNAME);
                    LiveVpn.crumb(this, ":vpn motor start ("
                            + LiveVpn.HOSTNAME + "): " + r);
                    if (r != null && r.startsWith("erro")) {
                        state = LiveVpn.ERROR;
                        lastError = r;
                        writeStatus();
                        sleepChunked(gen, 30000);
                        continue;
                    }
                    lastError = "";
                }
                String status = VpnEngine.status();
                boolean connected = status != null
                        && status.contains("estado: conectado");
                String ip = parseIp(status);
                String auth = VpnEngine.authURL();
                authUrl = auth == null ? "" : auth;
                if (!connected) {
                    proxyUp = false;
                    vpnIp = "";
                    state = authUrl.isEmpty()
                            ? LiveVpn.STARTING : LiveVpn.NEED_AUTH;
                    writeStatus();
                    sleepChunked(gen, 3000);
                    continue;
                }
                vpnIp = ip;
                if (!proxyUp
                        && System.currentTimeMillis()
                                >= nextProxyTry) {
                    String r = VpnEngine.listenProxy(
                            LiveServer.PORT, LiveServer.PORT);
                    LiveVpn.crumb(this, ":vpn proxy rede privada :"
                            + LiveServer.PORT
                            + " -> LiveServer local: " + r);
                    if (r != null && r.startsWith("ok")) {
                        proxyUp = true;
                        lastError = "";
                    } else {
                        lastError = r == null ? "" : r;
                        nextProxyTry = System.currentTimeMillis()
                                + 15000;
                    }
                }
                state = proxyUp ? LiveVpn.STANDBY
                        : LiveVpn.STARTING;
                if (proxyUp && !ip.isEmpty()
                        && !ip.equals(publishedIp)) {
                    publishedIp = ip;
                    LiveVpn.crumb(this, ":vpn aguardando pedido "
                            + "na rede privada, IP " + ip + ":"
                            + LiveServer.PORT);
                    // Presence e do processo principal; ele
                    // le o arquivo de estado no heartbeat dele.
                }
                writeStatus();
                // Em espera estavel, vigia devagar (bateria),
                // mas o batimento do arquivo sai a cada <=5s
                // p/ o vigia do app nao achar que caiu.
                sleepChunked(gen, proxyUp ? 15000 : 3000);
            }
        } catch (Throwable t) {
            LiveVpn.crumb(this, ":vpn vigia do motor parou: " + t);
            if (running) {
                state = LiveVpn.ERROR;
                lastError = String.valueOf(t);
                writeStatus();
            }
        }
    }

    // Dorme em pedacos de 5s escrevendo o batimento.
    private void sleepChunked(int gen, long ms) {
        long end = System.currentTimeMillis() + ms;
        while (running && gen == generation) {
            long left = end - System.currentTimeMillis();
            if (left <= 0) return;
            try {
                Thread.sleep(Math.min(left, 5000));
            } catch (InterruptedException e) {
                return;
            }
            if (running && gen == generation
                    && System.currentTimeMillis() < end)
                writeStatus();
        }
    }

    private static String parseIp(String status) {
        if (status == null) return "";
        for (String line : status.split("\n")) {
            if (line.startsWith("meu IP: "))
                return line.substring(8).trim();
        }
        return "";
    }

    // Escrita atomica: tmp + rename, com fsync. O processo
    // principal le sem trava e nunca ve arquivo pela metade.
    private synchronized void writeStatus() {
        try {
            Properties p = new Properties();
            p.setProperty("state", String.valueOf(state));
            p.setProperty("ip", vpnIp == null ? "" : vpnIp);
            p.setProperty("auth", authUrl == null ? "" : authUrl);
            p.setProperty("error",
                    lastError == null ? "" : lastError);
            p.setProperty("proxy", proxyUp ? "1" : "0");
            p.setProperty("ts",
                    String.valueOf(System.currentTimeMillis()));
            File tmp = new File(getFilesDir(),
                    LiveVpn.STATUS_FILE + ".tmp");
            File dst = new File(getFilesDir(),
                    LiveVpn.STATUS_FILE);
            FileOutputStream out = new FileOutputStream(tmp);
            try {
                p.store(out, "nvcat live vpn");
                out.getFD().sync();
            } finally {
                out.close();
            }
            if (!tmp.renameTo(dst)) {
                // Rename falhou (raro): escreve direto.
                FileOutputStream out2 = new FileOutputStream(dst);
                try {
                    p.store(out2, "nvcat live vpn");
                    out2.getFD().sync();
                } finally {
                    out2.close();
                }
            }
        } catch (Throwable ignored) {}
    }

    private Notification buildNotification() {
        String channelId = "nvcat_ao_vivo_fora";
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager)
                    getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null
                    && nm.getNotificationChannel(channelId) == null) {
                NotificationChannel ch = new NotificationChannel(
                        channelId, "Ao vivo de fora",
                        NotificationManager.IMPORTANCE_LOW);
                ch.setDescription("Rede privada em espera para "
                        + "assistir de fora de casa");
                nm.createNotificationChannel(ch);
            }
        }
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 7, open,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | (Build.VERSION.SDK_INT >= 23
                                ? PendingIntent.FLAG_IMMUTABLE : 0));
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, channelId)
                : new Notification.Builder(this);
        return b.setContentTitle("NV-CAT · Ao vivo de fora")
                .setContentText("Rede privada em espera: a "
                        + "transmissão só liga quando alguém pede.")
                .setSmallIcon(R.drawable.ic_nav_live)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }
}
