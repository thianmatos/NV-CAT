package com.christian.nvcat.viewer;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;

// Processo :vpn (v0.65, campo 17/12/2026 14:43): o motor tsnet vive
// aqui, isolado do app, igual ao VPN Teste v1.3. Se ele morrer
// (seccomp, OOM, bug nativo), o Viewer sobrevive, registra e avisa.
// Foreground service segura o processo enquanto a aba Ao vivo usa a
// rede privada; sair da aba desliga (MSG_STOP) e o servico morre.
public class VpnMotorService extends Service {
    private HandlerThread thread;
    private Handler handler;
    private Messenger messenger;
    private volatile Messenger client;
    private volatile boolean running = false;
    private long startedAt = 0;

    @Override public void onCreate() {
        super.onCreate();
        VpnEngine.motorInit(this);
        VpnEngine.crumb("onCreate servico processo="
                + android.os.Process.myPid() + " modelo=" + Build.MODEL
                + " android=" + Build.VERSION.RELEASE
                + " sdk=" + Build.VERSION.SDK_INT);
        // Crash Java neste processo tambem deixa registro.
        final Thread.UncaughtExceptionHandler prev =
                Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(
                new Thread.UncaughtExceptionHandler() {
            @Override public void uncaughtException(Thread t, Throwable e) {
                VpnEngine.crumb("CRASH no :vpn thread=" + t.getName()
                        + " erro=" + e);
                if (prev != null) prev.uncaughtException(t, e);
            }
        });
        thread = new HandlerThread("vpn-motor");
        thread.start();
        handler = new Handler(thread.getLooper()) {
            @Override public void handleMessage(Message m) {
                handle(m);
            }
        };
        messenger = new Messenger(handler);
        startForegroundCompat();
    }

    private void startForegroundCompat() {
        try {
            String channelId = "nvcat-viewer-vpn";
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationManager nm = (NotificationManager)
                        getSystemService(NOTIFICATION_SERVICE);
                if (nm != null && nm.getNotificationChannel(channelId) == null) {
                    NotificationChannel ch = new NotificationChannel(
                            channelId, "Ao vivo de fora",
                            NotificationManager.IMPORTANCE_LOW);
                    ch.setDescription("Rede privada do Ao vivo de fora");
                    nm.createNotificationChannel(ch);
                }
            }
            Intent open = new Intent(this, ViewerActivity.class);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT
                    | (Build.VERSION.SDK_INT >= 23
                            ? PendingIntent.FLAG_IMMUTABLE : 0);
            PendingIntent pi = PendingIntent.getActivity(this, 0, open, flags);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, channelId)
                    : new Notification.Builder(this);
            Notification n = b
                    .setSmallIcon(android.R.drawable.stat_sys_upload_done)
                    .setContentTitle("NV-CAT Viewer")
                    .setContentText("Ao vivo de fora: rede privada ligada")
                    .setContentIntent(pi)
                    .setOngoing(true)
                    .build();
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(18766, n,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(18766, n);
            }
            VpnEngine.crumb("startForeground OK");
        } catch (Throwable t) {
            VpnEngine.crumb("ERRO startForeground: " + t);
        }
    }

    @Override public int onStartCommand(Intent intent, int flags,
            int startId) {
        VpnEngine.crumb("onStartCommand startId=" + startId);
        // Se o sistema matar e recriar, nao religa sozinho: o
        // cliente manda MSG_START de novo se ainda quiser.
        return START_NOT_STICKY;
    }

    @Override public IBinder onBind(Intent intent) {
        VpnEngine.crumb("onBind (activity conectou no :vpn)");
        return messenger.getBinder();
    }

    @Override public boolean onUnbind(Intent intent) {
        VpnEngine.crumb("onUnbind (activity desconectou do :vpn)");
        return false;
    }

    @Override public void onTaskRemoved(Intent rootIntent) {
        VpnEngine.crumb("onTaskRemoved: desligando motor");
        stopMotor();
        stopSelf();
        super.onTaskRemoved(rootIntent);
    }

    @Override public void onTrimMemory(int level) {
        VpnEngine.crumb("onTrimMemory nivel=" + level);
        super.onTrimMemory(level);
    }

    @Override public void onDestroy() {
        VpnEngine.crumb("onDestroy servico :vpn");
        stopMotor();
        if (thread != null) thread.quitSafely();
        super.onDestroy();
    }

    private void stopMotor() {
        running = false;
        handler.removeCallbacks(statusPusher);
        handler.removeCallbacks(heartbeat);
        VpnEngine.motorStop();
    }

    private final Runnable statusPusher = new Runnable() {
        @Override public void run() {
            pushStatus();
            if (running) handler.postDelayed(this, 2000);
        }
    };

    private final Runnable heartbeat = new Runnable() {
        @Override public void run() {
            if (!running) return;
            VpnEngine.crumb("heartbeat motor vivo ha "
                    + (System.currentTimeMillis() - startedAt) + "ms");
            handler.postDelayed(this, 30000);
        }
    };

    private void pushStatus() {
        Messenger c = client;
        if (c == null) return;
        try {
            Message m = Message.obtain(null, VpnEngine.MSG_STATUS);
            Bundle b = new Bundle();
            b.putString("status", VpnEngine.motorStatus());
            b.putString("auth", VpnEngine.motorAuthURL());
            m.setData(b);
            c.send(m);
        } catch (RemoteException e) {
            client = null;
        } catch (Throwable t) {
            VpnEngine.crumb("ERRO pushStatus: " + t);
        }
    }

    private void replyResult(Messenger to, String kind, String result) {
        if (to == null) return;
        try {
            Message m = Message.obtain(null, VpnEngine.MSG_RESULT);
            Bundle b = new Bundle();
            b.putString("kind", kind);
            b.putString("result", result);
            m.setData(b);
            to.send(m);
        } catch (Throwable ignored) {}
    }

    private void handle(Message m) {
        try {
            if (m.replyTo != null) client = m.replyTo;
            Bundle b = m.getData();
            switch (m.what) {
                case VpnEngine.MSG_START: {
                    String host = b.getString("host", "nvcat-viewer");
                    VpnEngine.crumb("MSG_START host=" + host);
                    String r = VpnEngine.motorStart(this, host);
                    VpnEngine.crumb("motorStart -> " + r);
                    if (!running) {
                        running = true;
                        startedAt = System.currentTimeMillis();
                        handler.post(statusPusher);
                        handler.postDelayed(heartbeat, 30000);
                    }
                    pushStatus();
                    break;
                }
                case VpnEngine.MSG_STOP:
                    VpnEngine.crumb("MSG_STOP");
                    stopMotor();
                    try { stopForeground(true); } catch (Throwable ignored) {}
                    stopSelf();
                    break;
                case VpnEngine.MSG_DIAL: {
                    int localPort = b.getInt("localPort", 18766);
                    String ip = b.getString("ip", "");
                    int port = b.getInt("port", 8766);
                    VpnEngine.crumb("MSG_DIAL " + localPort
                            + " -> " + ip + ":" + port);
                    String r = VpnEngine.motorDialProxy(localPort, ip, port);
                    VpnEngine.crumb("dialProxy -> " + r);
                    replyResult(m.replyTo, "dial", r);
                    break;
                }
                case VpnEngine.MSG_LISTEN: {
                    int tailPort = b.getInt("tailPort", 8766);
                    int localPort = b.getInt("localPort", 8766);
                    String r = VpnEngine.motorListenProxy(tailPort, localPort);
                    VpnEngine.crumb("listenProxy -> " + r);
                    replyResult(m.replyTo, "listen", r);
                    break;
                }
                case VpnEngine.MSG_CLOSE_PROXIES:
                    VpnEngine.motorCloseProxies();
                    break;
                case VpnEngine.MSG_PING:
                    pushStatus();
                    break;
                default:
                    break;
            }
        } catch (Throwable t) {
            VpnEngine.crumb("ERRO handle msg=" + m.what + ": " + t);
        }
    }
}
