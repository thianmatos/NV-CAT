package com.christian.nvcat;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Environment;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.StatFs;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

// Servidor NVR do NV-CAT: servico em primeiro plano que mantem a
// gravacao dos canais ligados mesmo com a tela fechada.
public class NvrService extends Service {
    private PowerManager.WakeLock wakeLock;

    // ---------- Escolha de armazenamento (sistema do Meu Android NAS) ----------
    // Modos: "public" = pasta publica Download/Gravações NV-CAT via MediaStore
    // (padrao v0.22, facil de achar em Arquivos > Download); a
    // gravacao nasce temporaria na pasta do app e e publicada ao
    // fechar. "internal" = pasta do proprio app (Android/data/...,
    // escondida no gerenciador); "volume" = removivel especifico;
    // "all" = todos os volumes do app. Removivel continua na pasta
    // do app: o Android nao deixa publicar em Download de cartao/USB
    // sem o usuario escolher a pasta (SAF).
    public static final String MODE_PUBLIC = "public";
    public static final String MODE_INTERNAL = "internal";
    public static final String MODE_VOLUME = "volume";
    public static final String MODE_ALL = "all";
    // v1.04-teste: Google Drive (nuvem). Grava temporario no
    // interno e cada segmento fechado entra na fila de upload
    // (DriveStorage); copia local mantida nesta versao de teste.
    public static final String MODE_DRIVE = "drive";

    public static class Volume {
        public String label;
        public File base;          // pasta do app neste volume
        public boolean removable;
        public boolean mounted;
        public long freeBytes;
        public long totalBytes;
        public File recordingsDir() { return new File(base, "NV-CAT"); }
    }

    public static List<Volume> storageVolumes(Context ctx) {
        List<Volume> out = new ArrayList<Volume>();
        LinkedHashSet<String> seen = new LinkedHashSet<String>();
        File[] dirs = null;
        try { dirs = ctx.getExternalFilesDirs(null); } catch (Exception ignored) {}
        if (dirs == null || dirs.length == 0 || dirs[0] == null) {
            dirs = new File[]{ctx.getFilesDir()};
        }
        // Rótulos reais dos volumes (nome do cartão/USB) via StorageManager.
        List<String[]> known = new ArrayList<String[]>(); // {prefixo, rotulo, removivel}
        if (Build.VERSION.SDK_INT >= 24) {
            try {
                StorageManager sm = (StorageManager) ctx.getSystemService(Context.STORAGE_SERVICE);
                if (sm != null) {
                    for (StorageVolume sv : sm.getStorageVolumes()) {
                        File root = null;
                        if (Build.VERSION.SDK_INT >= 30) {
                            try { root = sv.getDirectory(); } catch (Exception ignored) {}
                        }
                        if (root == null && sv.getUuid() != null) {
                            root = new File("/storage/" + sv.getUuid());
                        }
                        if (root == null) continue;
                        String desc = null;
                        try { desc = sv.getDescription(ctx); } catch (Exception ignored) {}
                        known.add(new String[]{root.getAbsolutePath(),
                                desc == null ? "" : desc,
                                sv.isRemovable() ? "1" : "0"});
                    }
                }
            } catch (Exception ignored) {}
        }
        int removableCount = 0;
        for (int i = 0; i < dirs.length; i++) {
            File dir = dirs[i];
            if (dir == null) continue;
            String path = dir.getAbsolutePath();
            if (!seen.add(path)) continue;
            Volume v = new Volume();
            v.base = dir;
            v.removable = i > 0;
            String desc = "";
            for (String[] k : known) {
                if (path.equals(k[0]) || path.startsWith(k[0] + "/")) {
                    desc = k[1];
                    if ("1".equals(k[2])) v.removable = true;
                    break;
                }
            }
            if (!v.removable) {
                v.label = "Interno do Dispositivo Android";
            } else {
                removableCount++;
                v.label = (desc.isEmpty() ? "Removível " + removableCount : desc)
                        + " (microSD/pendrive/HD)";
            }
            String state = Environment.MEDIA_MOUNTED;
            try { state = Environment.getExternalStorageState(dir); } catch (Exception ignored) {}
            v.mounted = Environment.MEDIA_MOUNTED.equals(state) || dir.exists();
            try {
                StatFs stat = new StatFs(path);
                v.freeBytes = stat.getAvailableBytes();
                v.totalBytes = stat.getTotalBytes();
            } catch (Exception ignored) {}
            out.add(v);
        }
        return out;
    }

    public static String storageMode(Context ctx) {
        SharedPreferences prefs = ctx.getSharedPreferences("nvcat", Context.MODE_PRIVATE);
        String mode = prefs.getString("storage_mode", "");
        // v0.22: quem estava no interno (pasta escondida do app) vai
        // para a pasta publica Download/Gravações NV-CAT uma unica vez. Quem
        // escolheu removivel/todos mantem a escolha.
        if (!prefs.getBoolean("public_default_v22", false)) {
            prefs.edit().putBoolean("public_default_v22", true).apply();
            if (PublicStorage.supported()
                    && (mode == null || mode.isEmpty() || MODE_INTERNAL.equals(mode))) {
                prefs.edit().putString("storage_mode", MODE_PUBLIC).apply();
                DiagLog.log("Armazenamento: pasta publica Download/Gravações NV-CAT "
                        + "virou o padrao (v0.22).");
                return MODE_PUBLIC;
            }
        }
        if (MODE_PUBLIC.equals(mode) && !PublicStorage.supported()) return MODE_INTERNAL;
        if (mode == null || mode.isEmpty()) {
            // Migração da v0.3: storage_choice 1 = primeiro removível.
            if (prefs.getInt("storage_choice", 0) == 1) {
                for (Volume v : storageVolumes(ctx)) {
                    if (v.removable) {
                        prefs.edit().putString("storage_mode", MODE_VOLUME)
                                .putString("storage_path", v.base.getAbsolutePath()).apply();
                        return MODE_VOLUME;
                    }
                }
            }
            return PublicStorage.supported() ? MODE_PUBLIC : MODE_INTERNAL;
        }
        return mode;
    }

    public static boolean driveMode(Context ctx) {
        return MODE_DRIVE.equals(storageMode(ctx));
    }

    public static boolean publicMode(Context ctx) {
        return MODE_PUBLIC.equals(storageMode(ctx)) && PublicStorage.supported();
    }

    public static Volume selectedVolume(Context ctx) {
        String mode = storageMode(ctx);
        List<Volume> volumes = storageVolumes(ctx);
        Volume internal = volumes.isEmpty() ? null : volumes.get(0);
        // Publico: area temporaria de gravacao e o interno; o
        // segmento fechado e publicado em Download/Gravações NV-CAT.
        if (MODE_PUBLIC.equals(mode) || MODE_DRIVE.equals(mode)) return internal;
        if (MODE_ALL.equals(mode)) {
            Volume best = internal;
            for (Volume v : volumes) {
                if (v.mounted && (best == null || v.freeBytes > best.freeBytes)) best = v;
            }
            return best;
        }
        if (MODE_VOLUME.equals(mode)) {
            String path = ctx.getSharedPreferences("nvcat", Context.MODE_PRIVATE)
                    .getString("storage_path", "");
            for (Volume v : volumes) {
                if (v.base.getAbsolutePath().equals(path)) return v;
            }
            return null; // removível escolhido não está conectado agora
        }
        return internal;
    }

    public static File storageBase(Context ctx) {
        Volume v = selectedVolume(ctx);
        if (v != null) return v.base;
        List<Volume> volumes = storageVolumes(ctx);
        return volumes.isEmpty() ? ctx.getFilesDir() : volumes.get(0).base;
    }

    public static String storageLabel(Context ctx) {
        String mode = storageMode(ctx);
        if (MODE_PUBLIC.equals(mode))
            return "Pasta pública Download/Gravações NV-CAT (fácil de achar)";
        if (MODE_DRIVE.equals(mode))
            return "Google Drive (nuvem)";
        if (MODE_ALL.equals(mode)) {
            Volume v = selectedVolume(ctx);
            return "Todos os armazenamentos"
                    + (v == null ? "" : " (gravando em: " + v.label + ")");
        }
        Volume v = selectedVolume(ctx);
        if (v == null) return "Removível escolhido não conectado (usando o interno)";
        return v.label;
    }

    // Todas as raízes NV-CAT conhecidas: gravações antigas continuam
    // visíveis mesmo depois de trocar o armazenamento de gravação.
    public static List<Volume> recordingVolumes(Context ctx) {
        return storageVolumes(ctx);
    }

    public static String volumeLabelForPath(Context ctx, String path) {
        if (path == null) return "";
        for (Volume v : storageVolumes(ctx)) {
            if (path.startsWith(v.base.getAbsolutePath())) return v.label;
        }
        return "Outro armazenamento";
    }

    // Testa escrita real na pasta NV-CAT do volume (permissão/montagem).
    public static boolean probeWritable(Volume v) {
        if (v == null || !v.mounted) return false;
        try {
            File dir = v.recordingsDir();
            if (!dir.exists() && !dir.mkdirs()) return false;
            File probe = new File(dir, ".nvcat-write-test-" + System.currentTimeMillis());
            FileOutputStream out = new FileOutputStream(probe);
            out.write(1);
            out.close();
            boolean ok = probe.delete() || !probe.exists();
            DiagLog.log("Armazenamento: teste de escrita em " + dir
                    + (ok ? " OK." : " escreveu mas nao apagou o temporario."));
            return ok;
        } catch (Exception e) {
            DiagLog.log("Armazenamento: teste de escrita falhou em "
                    + v.recordingsDir() + ": " + e);
            return false;
        }
    }

    public static void setStorageChoice(Context ctx, String mode, Volume volume) {
        SharedPreferences.Editor e = ctx.getSharedPreferences("nvcat", Context.MODE_PRIVATE).edit();
        e.putString("storage_mode", mode);
        if (volume != null) e.putString("storage_path", volume.base.getAbsolutePath());
        // Mantém a chave antiga coerente para builds anteriores.
        e.putInt("storage_choice", MODE_VOLUME.equals(mode) ? 1 : 0);
        e.putBoolean("public_default_v22", true);
        e.apply();
    }

    public static String formatBytes(long bytes) {
        if (bytes < 1024) return bytes + " B";
        String[] units = {"KB", "MB", "GB", "TB"};
        double value = bytes;
        int unit = -1;
        while (value >= 1024 && unit < units.length - 1) { value /= 1024; unit++; }
        return String.format(Locale.US, value >= 100 ? "%.0f %s" : "%.1f %s", value, units[unit]);
    }

    public static void startAll(Context ctx) {
        Intent i = new Intent(ctx, NvrService.class);
        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
        else ctx.startService(i);
    }

    public static void stopAll(Context ctx) {
        DiagLog.log("NvrService.stopAll: desligando gravacao de todos "
                + "os canais e o servico em primeiro plano.");
        CamRecorder.stopAllRecording();
        ctx.stopService(new Intent(ctx, NvrService.class));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        MemProfile.init(this);
        // Target 34+ obriga declarar o tipo do servico em primeiro
        // plano. O tipo honesto pra um NVR local e specialUse
        // (ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE =
        // 1073741824; literal porque a plataforma de compilacao
        // antiga nao conhece a constante). Builds com target < 34
        // (oficial atual) nao declaram o tipo no manifesto, entao
        // so passamos o tipo quando o proprio target e 34+.
        if (Build.VERSION.SDK_INT >= 34
                && getApplicationInfo().targetSdkVersion >= 34) {
            startForeground(1, buildNotification(), 1073741824);
        } else {
            startForeground(1, buildNotification());
        }
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "nvcat:nvr");
            wakeLock.acquire();
        } catch (Exception ignored) {}
        SharedPreferences prefs = getSharedPreferences("nvcat", MODE_PRIVATE);
        File base = storageBase(this);
        int started = 0;
        for (int ch = 0; ch < CamRecorder.MAX_CHANNELS; ch++) {
            if (!prefs.getBoolean("ch" + ch + "_record", false)) continue;
            String name = prefs.getString("cam_ch" + ch + "_nome", "Câmera " + (ch + 1));
            String ip = prefs.getString("cam_ch" + ch + "_ip", "");
            String user = prefs.getString("cam_ch" + ch + "_user", "admin");
            String pass = prefs.getString("cam_ch" + ch + "_pass", "");
            String path = prefs.getString("ch" + ch + "_pathMain", "/onvif1");
            CamRecorder.start(this, ch, name, ip, user, pass, path, base.getAbsolutePath());
            started++;
        }
        // v1.12-teste: com o servico vivo, o site local e a
        // presenca continuam mesmo com a tela do app fechada.
        LocalSiteServer.sync(this);
        LiveServer.ensureListening(this);
        // Fase 2: com o servico vivo (tela fechada), o motor
        // da rede privada continua em espera se o interruptor
        // "Ao vivo de fora" estiver ligado nos Ajustes.
        try { LiveVpn.sync(this); }
        catch (Throwable t) {
            DiagLog.log("Ao vivo de fora: sync no servico "
                    + "falhou sem afetar a gravacao: " + t);
        }
        // Alarme de camera desconectada: monitora junto com a
        // gravacao, mesmo com a tela do app fechada.
        CameraAlarm.start(this);
        DriveStorage.startPresenceHeartbeat(this);
        DiagLog.log("NvrService onStartCommand: " + started
                + " canal(is) com gravacao ligada.");
        if (started == 0) {
            // Alarme vale mesmo sem gravar (Christian, 17/12/2026):
            // com alarme ligado e camera configurada, o servico
            // fica vivo so monitorando presenca (notificacao diz
            // isso, sem fingir gravacao).
            if (CameraAlarm.testBuild(this) && CameraAlarm.enabled(this)
                    && CameraAlarm.hasConfigured(this)) {
                DiagLog.log("NvrService: sem gravacao, monitorando cameras "
                        + "para o alarme de desconexao.");
                return START_STICKY;
            }
            // v1.71: "Ao vivo de fora" ligado precisa do
            // processo principal vivo (LiveServer + presence)
            // mesmo sem gravacao e com a tela desligada; o
            // motor em si vive isolado no processo :vpn.
            try {
                if (LiveVpn.supported() && LiveVpn.enabled(this)) {
                    DiagLog.log("NvrService: sem gravacao, vivo "
                            + "p/ Ao vivo de fora em espera.");
                    return START_STICKY;
                }
            } catch (Throwable ignored) {}
            // v0.31: servico sem nenhum canal nao fica vivo nem
            // sticky -- era caminho para "desliguei e continua".
            CamRecorder.stopAllRecording();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    private Notification buildNotification() {
        String channelId = "nvcat_nvr";
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(channelId) == null) {
                nm.createNotificationChannel(new NotificationChannel(
                        channelId, "Gravação NV-CAT", NotificationManager.IMPORTANCE_LOW));
            }
        }
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, channelId)
                : new Notification.Builder(this);
        boolean gravando = false;
        SharedPreferences prefs = getSharedPreferences("nvcat", MODE_PRIVATE);
        for (int ch = 0; ch < CamRecorder.MAX_CHANNELS; ch++)
            if (prefs.getBoolean("ch" + ch + "_record", false)) gravando = true;
        boolean aoVivoFora = false;
        try {
            aoVivoFora = LiveVpn.supported()
                    && LiveVpn.enabled(this);
        } catch (Throwable ignored) {}
        return b.setContentTitle(gravando ? "NV-CAT gravando"
                        : "NV-CAT monitorando câmeras")
                .setContentText(gravando ? "Servidor NVR ativo"
                        : aoVivoFora
                                ? "Ao vivo de fora em espera (sem gravar)"
                                : "Alarme de câmera desconectada ativo (sem gravar)")
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    @Override
    public void onDestroy() {
        DiagLog.log("NvrService onDestroy: desligando gravacao de "
                + "todos os canais.");
        CamRecorder.stopAllRecording();
        CameraAlarm.stop();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
