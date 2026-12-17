package com.christian.nvcat;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.Properties;

// "Ao vivo de fora" fase 2 (17/12/2026, desenho do Christian).
//
// v1.71 (campo 17/12 14:40): na v1.70 o motor tsnet rodava no
// processo do app; ao ligar o interruptor o app passou a fechar
// e, com a opcao salva ligada, cada abertura religava o motor e
// morria em loop (app nao abria). Correcao em tres camadas:
//  1. O motor vive SO no processo separado :vpn
//     (LiveVpnService, foreground service), como no VPN Teste
//     v1.3. Este arquivo e apenas o cliente no processo
//     principal: NUNCA carrega as libs nativas nem chama
//     VpnEngine. Morte do motor nao leva app nem gravacao.
//  2. Guarda de atualizacao: na primeira abertura da v1.71, se
//     o interruptor estava ligado, ele e DESLIGADO e nada
//     religa sozinho; a tela diz "desligado apos atualizacao,
//     toque para ligar". O app abre sempre.
//  3. Protecao de loop: um vigia leve confere o batimento do
//     processo :vpn (arquivo de estado). Se o motor cair 2
//     vezes em 10 min, o interruptor desliga sozinho e a tela
//     avisa. Breadcrumbs com fsync em registro-vpn.txt.
//
// O estado (IP privado, URL de autorizacao, erro) vem do
// arquivo live-vpn-status.properties que o :vpn escreve; velho
// (>25s) = motor morto, estado honesto, presence sem vpnIp.
public final class LiveVpn {
    public static final String HOSTNAME = "nvcat-gravador";
    private static final String PREFS = "nvcat";
    private static final String PREF_ON = "live_vpn_enabled";
    private static final String PREF_GUARD171 =
            "live_vpn_guard171_done";
    private static final String PREF_OFF_UPDATE =
            "live_vpn_disabled_after_update";
    private static final String PREF_OFF_LOOP =
            "live_vpn_disabled_loop";
    static final String STATUS_FILE = "live-vpn-status.properties";
    private static final long FRESH_MS = 12000; // v1.72: batimento sai a cada <=5s; 25s dava fresco falso apos a morte
    private static final long DEATH_WINDOW_MS = 10 * 60 * 1000L;

    public static final int OFF = 0;
    public static final int UNSUPPORTED = 1;
    public static final int STARTING = 2;
    public static final int NEED_AUTH = 3;
    public static final int STANDBY = 4;
    public static final int ERROR = 5;

    private static volatile Context appCtx = null;
    private static volatile boolean watchdogRunning = false;
    private static volatile long lastStartAttempt = 0;
    private static volatile long lastBeatTs = 0;
    private static volatile boolean sawFresh = false;
    private static volatile long freshSince = 0;
    private static int deaths = 0;
    private static long firstDeathAt = 0;

    // Cache da leitura do arquivo de estado (1s).
    private static long cacheAt = 0;
    private static Properties cache = null;

    private LiveVpn() {}

    public static boolean supported() {
        if (Build.VERSION.SDK_INT < 26) return false;
        // Motor compilado p/ arm64-v8a E armeabi-v7a (v1.75+;
        // Galaxy A01 e 32-bit). x86/outros: estado honesto em
        // vez de "ligando" eterno.
        try {
            for (String abi : Build.SUPPORTED_ABIS)
                if ("arm64-v8a".equals(abi)
                        || "armeabi-v7a".equals(abi))
                    return true;
        } catch (Throwable ignored) {}
        return false;
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // Guarda v1.71: roda uma unica vez, na primeira leitura da
    // opcao depois da atualizacao. Se estava ligada (o estado
    // que prendia o Christian no loop), desliga e marca o
    // motivo p/ a tela. commit() sincrono: tem que valer antes
    // de qualquer tentativa de ligar o motor.
    private static void guard171(Context ctx) {
        try {
            SharedPreferences p = prefs(ctx);
            if (p.getBoolean(PREF_GUARD171, false)) return;
            boolean wasOn = p.getBoolean(PREF_ON, false);
            SharedPreferences.Editor e = p.edit()
                    .putBoolean(PREF_GUARD171, true);
            if (wasOn) {
                e.putBoolean(PREF_ON, false)
                        .putBoolean(PREF_OFF_UPDATE, true);
            }
            e.commit();
            crumb(ctx, "guarda v1.71: primeira abertura apos "
                    + "atualizacao; interruptor estava "
                    + (wasOn ? "LIGADO -> desligado, nada religa "
                            + "sozinho" : "desligado"));
            if (wasOn) {
                try {
                    DiagLog.log("Ao vivo de fora: desligado apos "
                            + "atualizacao de seguranca (v1.71); "
                            + "toque no interruptor p/ ligar.");
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
    }

    public static boolean enabled(Context ctx) {
        if (ctx == null) return false;
        guard171(ctx);
        return prefs(ctx).getBoolean(PREF_ON, false);
    }

    public static void setEnabled(Context ctx, boolean on) {
        guard171(ctx);
        appCtx = ctx.getApplicationContext();
        SharedPreferences.Editor e = prefs(ctx).edit()
                .putBoolean(PREF_ON, on);
        if (on) {
            // Ligar na mao limpa os motivos de desligamento
            // automatico e zera o contador de quedas.
            e.putBoolean(PREF_OFF_UPDATE, false)
                    .putBoolean(PREF_OFF_LOOP, false);
            synchronized (LiveVpn.class) {
                deaths = 0;
                firstDeathAt = 0;
                sawFresh = false;
                freshSince = 0;
            }
        }
        e.commit();
        crumb(ctx, "interruptor Ao vivo de fora -> "
                + (on ? "ligado (manual)" : "desligado (manual)"));
        if (on) {
            // Pedido de fora cai no LiveServer (processo
            // principal): garante que ele esteja escutando.
            try { LiveServer.setEnabled(ctx, true); }
            catch (Throwable ignored) {}
            // Servico principal vivo (LiveServer + presence)
            // mesmo sem gravacao/tela aberta; ele nao grava
            // nada que nao estivesse ligado.
            try { NvrService.startAll(ctx); }
            catch (Throwable t) {
                crumb(ctx, "ERRO ligando servico principal: " + t);
            }
            sync(ctx);
        } else {
            stopService(ctx);
            try {
                DiagLog.log("Ao vivo de fora: motor VPN "
                        + "desligado (interruptor dos Ajustes).");
            } catch (Throwable ignored) {}
            DriveStorage.schedulePresence(ctx, true);
        }
    }

    // ---- estado vindo do processo :vpn (arquivo) ----

    private static synchronized Properties readStatus() {
        long now = System.currentTimeMillis();
        if (cache != null && now - cacheAt < 1000) return cache;
        cacheAt = now;
        Properties p = new Properties();
        try {
            if (appCtx != null) {
                File f = new File(appCtx.getFilesDir(), STATUS_FILE);
                if (f.exists()) {
                    FileInputStream in = new FileInputStream(f);
                    try { p.load(in); } finally { in.close(); }
                }
            }
        } catch (Throwable ignored) {}
        cache = p;
        return p;
    }

    private static boolean statusFresh(Properties p) {
        try {
            long ts = Long.parseLong(p.getProperty("ts", "0"));
            return ts > 0
                    && System.currentTimeMillis() - ts < FRESH_MS;
        } catch (Throwable t) {
            return false;
        }
    }

    public static int state() {
        if (appCtx == null || !enabled(appCtx)) return OFF;
        if (!supported()) return UNSUPPORTED;
        Properties p = readStatus();
        if (!statusFresh(p)) {
            // v1.72 estado honesto: sem batimento alem da graca
            // de ligacao = motor caiu; tela mostra tentar de novo
            // em vez de "Ligando..." para sempre.
            return System.currentTimeMillis() - lastStartAttempt < 30000
                    ? STARTING : ERROR;
        }
        try {
            return Integer.parseInt(p.getProperty("state", "2"));
        } catch (Throwable t) {
            return STARTING;
        }
    }

    public static String vpnIp() {
        Properties p = readStatus();
        if (!statusFresh(p)) return "";
        return p.getProperty("ip", "");
    }

    public static String authUrl() {
        Properties p = readStatus();
        if (!statusFresh(p)) return "";
        return p.getProperty("auth", "");
    }

    public static String lastError() {
        Properties p = readStatus();
        if (!statusFresh(p)) return "";
        return p.getProperty("error", "");
    }

    // Online de verdade: interruptor ligado, motor conectado e
    // proxy escutando, com batimento fresco do :vpn. E isso
    // que vai pro presence.json.
    public static boolean vpnOnline() {
        if (appCtx == null || !enabled(appCtx)) return false;
        Properties p = readStatus();
        return statusFresh(p)
                && "4".equals(p.getProperty("state", ""))
                && "1".equals(p.getProperty("proxy", ""))
                && !p.getProperty("ip", "").isEmpty();
    }

    // ---- ligar/desligar o processo :vpn ----

    private static void startService(Context ctx) {
        lastStartAttempt = System.currentTimeMillis();
        try {
            Intent i = new Intent(ctx, LiveVpnService.class);
            i.setAction(LiveVpnService.ACTION_START);
            if (Build.VERSION.SDK_INT >= 26) {
                ctx.startForegroundService(i);
            } else {
                ctx.startService(i);
            }
            crumb(ctx, "pedido p/ processo :vpn ligar o motor");
        } catch (Throwable t) {
            // Nunca derruba quem chamou (abertura do app,
            // servico de gravacao). O vigia tenta de novo e a
            // protecao de loop desliga se insistir em cair.
            crumb(ctx, "ERRO pedindo :vpn ligar: " + t);
        }
    }

    private static void stopService(Context ctx) {
        try {
            Intent i = new Intent(ctx, LiveVpnService.class);
            i.setAction(LiveVpnService.ACTION_STOP);
            ctx.startService(i);
        } catch (Throwable t) {
            try { ctx.stopService(new Intent(ctx,
                    LiveVpnService.class)); }
            catch (Throwable ignored) {}
        }
        synchronized (LiveVpn.class) { cache = null; cacheAt = 0; }
    }

    // Chamado ao abrir o app, ao ligar o interruptor e pelo
    // servico de gravacao. Nao carrega lib nativa nenhuma e
    // nao lanca excecao: abrir o app nunca depende do motor.
    public static synchronized void sync(Context ctx) {
        try {
            if (ctx == null) return;
            appCtx = ctx.getApplicationContext();
            guard171(appCtx);
            if (!supported() || !enabled(appCtx)) return;
            try { LiveServer.ensureListening(appCtx); }
            catch (Throwable ignored) {}
            Properties p = readStatus();
            if (!statusFresh(p)) startService(appCtx);
            startWatchdog();
        } catch (Throwable t) {
            try { crumb(ctx, "ERRO sync: " + t); }
            catch (Throwable ignored) {}
        }
    }

    // Vigia leve no processo principal: confere o batimento
    // do :vpn a cada 15s enquanto o interruptor estiver
    // ligado. Motor caiu -> tenta religar 1 vez; caiu 2 vezes
    // em 10 min -> desliga o interruptor e avisa na tela.
    private static synchronized void startWatchdog() {
        if (watchdogRunning) return;
        watchdogRunning = true;
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    while (appCtx != null && enabled(appCtx)) {
                        Thread.sleep(15000);
                        if (appCtx == null || !enabled(appCtx))
                            break;
                        Properties p = readStatus();
                        long now = System.currentTimeMillis();
                        long beatTs = 0;
                        try { beatTs = Long.parseLong(
                                p.getProperty("ts", "0")); }
                        catch (Throwable ignored) {}
                        // Fresco de verdade: timestamp do processo
                        // vivo avancando, nao arquivo velho dentro
                        // da janela (campo 17/12 14:52).
                        boolean beatAlive = statusFresh(p)
                                && beatTs > lastBeatTs;
                        if (beatTs > lastBeatTs) lastBeatTs = beatTs;
                        if (beatAlive) {
                            if (!sawFresh) {
                                sawFresh = true;
                                freshSince = now;
                                crumb(appCtx, "motor :vpn vivo "
                                        + "(batimento fresco)");
                            } else if (now - freshSince
                                    > DEATH_WINDOW_MS) {
                                synchronized (LiveVpn.class) {
                                    deaths = 0;
                                    firstDeathAt = 0;
                                }
                            }
                            continue;
                        }
                        // Sem batimento: ou ainda ligando
                        // (grace de 60s do pedido), ou caiu.
                        if (now - lastStartAttempt < 30000)
                            continue;
                        synchronized (LiveVpn.class) {
                            if (firstDeathAt == 0
                                    || now - firstDeathAt
                                            > DEATH_WINDOW_MS) {
                                firstDeathAt = now;
                                deaths = 1;
                            } else {
                                deaths++;
                            }
                        }
                        sawFresh = false;
                        freshSince = 0;
                        crumb(appCtx, "motor :vpn sem batimento "
                                + "(queda " + deaths + " na janela)");
                        try {
                            DiagLog.log("Ao vivo de fora: motor "
                                    + "da rede privada caiu ("
                                    + deaths + "a vez); app e "
                                    + "gravacao intactos.");
                        } catch (Throwable ignored) {}
                        if (deaths >= 2) {
                            prefs(appCtx).edit()
                                    .putBoolean(PREF_ON, false)
                                    .putBoolean(PREF_OFF_LOOP, true)
                                    .commit();
                            stopService(appCtx);
                            crumb(appCtx, "protecao de loop: "
                                    + "interruptor desligado apos "
                                    + "2 quedas");
                            try {
                                DiagLog.log("Ao vivo de fora: "
                                        + "desligado sozinho apos "
                                        + "o motor cair 2 vezes. "
                                        + "Ligue de novo nos "
                                        + "Ajustes p/ tentar.");
                            } catch (Throwable ignored) {}
                            DriveStorage.schedulePresence(
                                    appCtx, true);
                            break;
                        }
                        startService(appCtx);
                    }
                } catch (Throwable ignored) {
                } finally {
                    synchronized (LiveVpn.class) {
                        watchdogRunning = false;
                    }
                }
            }
        }, "nvcat-live-vpn-vigia");
        t.setDaemon(true);
        t.start();
    }

    // Breadcrumb com fsync no mesmo registro-vpn.txt que o
    // motor usa (acessivel p/ diagnostico; nunca contem senha).
    static void crumb(Context ctx, String msg) {
        try {
            if (ctx == null) return;
            File f = new File(ctx.getFilesDir(),
                    "registro-vpn.txt");
            FileOutputStream out = new FileOutputStream(f, true);
            try {
                out.write((new java.text.SimpleDateFormat(
                        "HH:mm:ss.SSS").format(new java.util.Date())
                        + " APP " + msg + "\n").getBytes("UTF-8"));
                out.getFD().sync();
            } finally {
                out.close();
            }
        } catch (Throwable ignored) {}
    }

    // Estado honesto p/ a tela dos Ajustes (uma linha).
    public static String statusText(Context ctx) {
        if (!supported())
            return "Requer Android 8 ou mais novo (64 bits) "
                    + "neste aparelho para ver de fora de casa. "
                    + "Na mesma Wi-Fi, o ao vivo continua "
                    + "funcionando.";
        if (!enabled(ctx)) {
            SharedPreferences p = prefs(ctx);
            if (p.getBoolean(PREF_OFF_UPDATE, false))
                return "Desligado após a atualização de "
                        + "segurança, para o app abrir sempre. "
                        + "Toque no interruptor para ligar de "
                        + "novo: agora o motor roda isolado e, "
                        + "se ele cair, o app e a gravação "
                        + "continuam de pé.";
            if (p.getBoolean(PREF_OFF_LOOP, false))
                return "Desligado sozinho: o motor da rede "
                        + "privada caiu 2 vezes seguidas. O app "
                        + "e a gravação não foram afetados. "
                        + "Toque no interruptor para tentar de "
                        + "novo.";
            return "Desligado. Na mesma Wi-Fi o ao vivo continua "
                    + "funcionando; de fora de casa, só com o "
                    + "interruptor ligado.";
        }
        int n = LiveServer.viewersFresh();
        if (LiveServer.transmitting() && n > 0)
            return "Transmitindo para " + n
                    + (n == 1 ? " pessoa" : " pessoas")
                    + " agora. Desliga sozinho uns 5 minutos "
                    + "depois que a última pessoa sair.";
        String ip = vpnIp();
        String err = lastError();
        switch (state()) {
            case NEED_AUTH:
                return "Aguardando autorização: toque em "
                        + "\"Autorizar rede privada\" e aprove "
                        + "este aparelho na sua conta. Depois "
                        + "volte aqui, o estado muda sozinho.";
            case STANDBY:
                return "Aguardando pedido"
                        + (ip.isEmpty() ? ""
                                : " · endereço na rede privada "
                                        + ip + ":"
                                        + LiveServer.PORT)
                        + ". A transmissão só liga quando alguém "
                        + "abre a aba Ao vivo no Viewer.";
            case ERROR:
                return "O motor da rede privada caiu ou não ligou"
                        + (err.isEmpty() ? "."
                                : " (" + err + ").")
                        + " Desligue e ligue o interruptor para "
                        + "tentar de novo.";
            default:
                return "Ligando a rede privada...";
        }
    }
}
