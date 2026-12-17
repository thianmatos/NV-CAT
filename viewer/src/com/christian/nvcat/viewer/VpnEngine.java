package com.christian.nvcat.viewer;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import java.net.InterfaceAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;

import java.io.File;
import java.io.FileOutputStream;
import java.net.NetworkInterface;
import java.util.Enumeration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

// Motor VPN embutido (tsnet/Tailscale userspace), provado no VPN Teste
// v1.3 (17/12/2026). v0.65 (campo 17/12 14:43: Viewer fechava com o
// motor no processo do app): o motor roda ISOLADO no processo :vpn
// (VpnMotorService, foreground service), igual ao VPN Teste. O processo
// principal NUNCA carrega as libs nativas: se o motor morrer, o app
// sobrevive, registra, tenta 1 vez de novo e, se morrer 2x, desliga e
// avisa honesto (protecao de loop). A API publica e a mesma da v0.64;
// por dentro e Messenger IPC + estado em cache (status empurrado pelo
// servico a cada 2s). O proxy dial escuta em 127.0.0.1 no processo
// :vpn; o HTTP do app conecta no loopback normalmente.
public final class VpnEngine {
    // Mensagens cliente -> servico
    static final int MSG_START = 1;
    static final int MSG_STOP = 2;
    static final int MSG_DIAL = 3;
    static final int MSG_CLOSE_PROXIES = 4;
    static final int MSG_LISTEN = 5;
    static final int MSG_PING = 6;
    // Mensagens servico -> cliente
    static final int MSG_STATUS = 101;
    static final int MSG_RESULT = 102;

    private native String nativeInstallSignalHandler(String path);
    private native void nativeSetInterfaces(String data, String defIf);
    private native String nativeStart(String dir, String host, int modo);
    private native String nativeAuthURL();
    private native String nativeStatus();
    private native String nativeListenProxy(int tailPort, int localPort);
    private native String nativeDialProxy(int localPort, String ip, int port);
    private native void nativeCloseProxies();
    private native void nativeStop();

    private static final VpnEngine INSTANCE = new VpnEngine();
    private VpnEngine() {}

    // ---------- lado cliente (processo principal) ----------
    private static Context appCtx;
    private static volatile boolean wanted = false;
    private static volatile boolean bound = false;
    private static volatile Messenger serviceMsgr;
    private static volatile String cachedStatus = "estado: desconectado";
    private static volatile String cachedAuth = "";
    private static volatile String pendingHost;
    private static volatile long lastStopAt = 0;
    private static volatile CountDownLatch dialLatch;
    private static volatile String dialResult;
    private static volatile CountDownLatch listenLatch;
    private static volatile String listenResult;

    private static final Handler clientHandler =
            new Handler(Looper.getMainLooper()) {
        @Override public void handleMessage(Message m) {
            Bundle b = m.getData();
            if (m.what == MSG_STATUS) {
                String st = b.getString("status", "");
                if (!st.isEmpty()) cachedStatus = st;
                cachedAuth = b.getString("auth", "");
                if (cachedStatus.contains("estado: conectado"))
                    resetDeaths();
            } else if (m.what == MSG_RESULT) {
                String kind = b.getString("kind", "");
                String res = b.getString("result", "");
                if ("dial".equals(kind)) {
                    dialResult = res;
                    CountDownLatch l = dialLatch;
                    if (l != null) l.countDown();
                } else if ("listen".equals(kind)) {
                    listenResult = res;
                    CountDownLatch l = listenLatch;
                    if (l != null) l.countDown();
                }
            }
        }
    };
    private static final Messenger clientMsgr =
            new Messenger(clientHandler);

    private static final ServiceConnection conn = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName n,
                IBinder binder) {
            serviceMsgr = new Messenger(binder);
            bound = true;
            crumbCliente("ligado ao processo :vpn");
            String host = pendingHost;
            if (wanted && host != null) sendStart(host);
        }
        @Override public void onServiceDisconnected(ComponentName n) {
            bound = false;
            serviceMsgr = null;
            cachedStatus = "estado: desconectado";
            cachedAuth = "";
            if (!wanted) return;
            // Entrar/sair rapido da aba: a morte do servico
            // anterior pode chegar ja com o novo pedido ativo.
            // Nao conta como morte do motor; so religa.
            if (System.currentTimeMillis() - lastStopAt < 3000) {
                crumbCliente("desconexao pos-stop ignorada, religando");
                bindService();
                return;
            }
            // Motor morreu com o app vivo: e pra isso que ele
            // esta isolado. Conta a morte; 1a vez religa,
            // 2a desliga e avisa (sem loop).
            int mortes = registerDeath();
            crumbCliente("PROCESSO :vpn MORREU (morte " + mortes + ")");
            if (mortes >= 2) {
                wanted = false;
                pendingHost = null;
                blockMotor();
                crumbCliente("motor desligado por protecao de loop");
                return;
            }
            // Religa uma vez.
            bindService();
        }
    };

    // Motor compilado p/ arm64-v8a E armeabi-v7a (v0.70+).
    public static boolean arm64() {
        for (String abi : Build.SUPPORTED_ABIS)
            if ("arm64-v8a".equals(abi)
                    || "armeabi-v7a".equals(abi))
                return true;
        return false;
    }

    public static synchronized String start(Context ctx, String hostname) {
        appCtx = ctx.getApplicationContext();
        if (Build.VERSION.SDK_INT < 26)
            return "erro: Android antigo demais para a rede privada";
        if (!arm64())
            return "erro: aparelho incompativel com a rede privada";
        long blocked = blockedUntil();
        if (blocked > System.currentTimeMillis())
            return "erro: o motor da rede privada caiu 2 vezes e foi "
                    + "desligado por seguranca; tente de novo em "
                    + "alguns minutos";
        if (wanted && bound) return "ja iniciado";
        wanted = true;
        pendingHost = hostname;
        cachedStatus = "estado: conectando (aguardando login/rede)";
        try {
            Intent i = new Intent(appCtx, VpnMotorService.class);
            appCtx.startForegroundService(i);
        } catch (Throwable t) {
            wanted = false;
            crumbCliente("ERRO startForegroundService: " + t);
            return "erro: nao consegui iniciar o servico da rede privada";
        }
        if (bound && serviceMsgr != null) sendStart(hostname);
        else bindService();
        crumbCliente("motor VPN start pedido host=" + hostname);
        return "iniciando";
    }

    private static void bindService() {
        try {
            Intent i = new Intent(appCtx, VpnMotorService.class);
            appCtx.bindService(i, conn, Context.BIND_AUTO_CREATE);
        } catch (Throwable t) {
            crumbCliente("ERRO bindService: " + t);
        }
    }

    private static void sendStart(String host) {
        Message m = Message.obtain(null, MSG_START);
        Bundle b = new Bundle();
        b.putString("host", host);
        m.setData(b);
        m.replyTo = clientMsgr;
        send(m);
    }

    private static boolean send(Message m) {
        Messenger s = serviceMsgr;
        if (s == null) return false;
        try { s.send(m); return true; }
        catch (RemoteException e) {
            crumbCliente("ERRO enviando ao :vpn: " + e);
            return false;
        }
    }

    public static synchronized void stop() {
        if (!wanted && !bound) return;
        wanted = false;
        pendingHost = null;
        lastStopAt = System.currentTimeMillis();
        cachedStatus = "estado: desconectado";
        cachedAuth = "";
        if (bound) {
            Message m = Message.obtain(null, MSG_STOP);
            m.replyTo = clientMsgr;
            send(m);
            try { appCtx.unbindService(conn); } catch (Throwable ignored) {}
            bound = false;
            serviceMsgr = null;
        }
        try {
            appCtx.stopService(new Intent(appCtx, VpnMotorService.class));
        } catch (Throwable ignored) {}
        crumbCliente("motor VPN desligado");
    }

    public static boolean isStarted() { return wanted; }

    public static String authURL() { return cachedAuth; }

    public static String status() { return cachedStatus; }

    public static String meuIp() {
        for (String line : cachedStatus.split("\n")) {
            if (line.startsWith("meu IP: ")) return line.substring(8).trim();
        }
        return "";
    }

    public static boolean conectado() {
        return cachedStatus.contains("estado: conectado");
    }

    // Aviso honesto quando a protecao de loop desligou o motor.
    public static String falhaFatal() {
        if (blockedUntil() > System.currentTimeMillis())
            return "O motor da rede privada caiu 2 vezes seguidas e "
                    + "foi desligado por seguranca (o app nao fecha "
                    + "por causa dele). Toque em Reconectar daqui a "
                    + "alguns minutos, ou veja as gravacoes na aba "
                    + "Gravacoes.";
        return "";
    }

    public static String listenProxy(int tailPort, int localPort) {
        if (!waitBound(5000)) return "erro: motor nao respondeu";
        listenLatch = new CountDownLatch(1);
        listenResult = null;
        Message m = Message.obtain(null, MSG_LISTEN);
        Bundle b = new Bundle();
        b.putInt("tailPort", tailPort);
        b.putInt("localPort", localPort);
        m.setData(b);
        m.replyTo = clientMsgr;
        if (!send(m)) return "erro: motor nao respondeu";
        try {
            if (!listenLatch.await(10, TimeUnit.SECONDS))
                return "erro: motor nao respondeu a tempo";
        } catch (InterruptedException e) { return "erro: interrompido"; }
        return listenResult == null ? "erro: sem resposta" : listenResult;
    }

    public static String dialProxy(int localPort, String ip, int port) {
        if (!waitBound(5000)) return "erro: motor nao respondeu";
        dialLatch = new CountDownLatch(1);
        dialResult = null;
        Message m = Message.obtain(null, MSG_DIAL);
        Bundle b = new Bundle();
        b.putInt("localPort", localPort);
        b.putString("ip", ip);
        b.putInt("port", port);
        m.setData(b);
        m.replyTo = clientMsgr;
        if (!send(m)) return "erro: motor nao respondeu";
        try {
            if (!dialLatch.await(10, TimeUnit.SECONDS))
                return "erro: motor nao respondeu a tempo";
        } catch (InterruptedException e) { return "erro: interrompido"; }
        return dialResult == null ? "erro: sem resposta" : dialResult;
    }

    public static void closeProxies() {
        if (!bound) return;
        Message m = Message.obtain(null, MSG_CLOSE_PROXIES);
        m.replyTo = clientMsgr;
        send(m);
    }

    private static boolean waitBound(long ms) {
        long fim = System.currentTimeMillis() + ms;
        while (!bound && System.currentTimeMillis() < fim) {
            try { Thread.sleep(100); }
            catch (InterruptedException e) { return false; }
        }
        return bound;
    }

    // ---------- protecao de loop (persistida) ----------
    private static SharedPreferences prefs() {
        return appCtx.getSharedPreferences("vpn-motor",
                Context.MODE_PRIVATE);
    }
    private static int registerDeath() {
        try {
            SharedPreferences p = prefs();
            long agora = System.currentTimeMillis();
            long ultima = p.getLong("ultimaMorte", 0);
            int mortes = (agora - ultima < 10 * 60 * 1000L)
                    ? p.getInt("mortes", 0) + 1 : 1;
            p.edit().putInt("mortes", mortes)
                    .putLong("ultimaMorte", agora).apply();
            return mortes;
        } catch (Throwable t) { return 2; }
    }
    private static void resetDeaths() {
        try {
            SharedPreferences p = prefs();
            if (p.getInt("mortes", 0) != 0)
                p.edit().putInt("mortes", 0).apply();
        } catch (Throwable ignored) {}
    }
    private static void blockMotor() {
        try {
            prefs().edit()
                    .putLong("bloqueadoAte",
                            System.currentTimeMillis() + 10 * 60 * 1000L)
                    .apply();
        } catch (Throwable ignored) {}
    }
    private static long blockedUntil() {
        try {
            return appCtx == null ? 0
                    : prefs().getLong("bloqueadoAte", 0);
        } catch (Throwable t) { return 0; }
    }

    static void crumbCliente(String msg) {
        try {
            if (appCtx != null) {
                File f = new File(appCtx.getFilesDir(), "registro-vpn.txt");
                try (FileOutputStream out = new FileOutputStream(f, true)) {
                    out.write((new java.text.SimpleDateFormat("HH:mm:ss.SSS")
                            .format(new java.util.Date()) + " UI " + msg + "\n")
                            .getBytes("UTF-8"));
                    out.getFD().sync();
                }
            }
        } catch (Throwable ignored) {}
        try { DiagLog.log("VPN: " + msg); } catch (Throwable ignored) {}
    }

    // ---------- lado motor (processo :vpn, so o servico chama) ----------
    private static boolean libsLoaded = false;
    private static boolean motorStarted = false;
    private static String lastIfaces = "";
    private static boolean ifacesSkippedLogged = false;
    private static Context motorCtx;

    static void motorInit(Context ctx) {
        motorCtx = ctx.getApplicationContext();
    }

    static synchronized boolean ensureLibsMotor(Context ctx) {
        motorCtx = ctx.getApplicationContext();
        if (libsLoaded) return true;
        try {
            System.loadLibrary("nvcatvpn_go");
            System.loadLibrary("nvcatvpn_jni");
            libsLoaded = true;
            String r = INSTANCE.nativeInstallSignalHandler(
                    new File(motorCtx.getFilesDir(), "registro-vpn.txt")
                            .getAbsolutePath());
            crumb("libs VPN carregadas; handler de sinais: " + r);
            return true;
        } catch (Throwable t) {
            crumb("ERRO carregando libs VPN: " + t);
            return false;
        }
    }

    static synchronized String motorStart(Context ctx, String hostname) {
        if (!ensureLibsMotor(ctx)) return "erro: biblioteca VPN nao carregou";
        if (motorStarted) return "ja iniciado";
        pushInterfaces();
        String r = INSTANCE.nativeStart(
                new File(motorCtx.getFilesDir(), "tsnet").getAbsolutePath(),
                hostname, 0);
        motorStarted = true;
        crumb("motor VPN start: " + r + " host=" + hostname);
        new Thread(new Runnable() {
            @Override public void run() {
                while (motorStarted) {
                    try { Thread.sleep(10000); }
                    catch (InterruptedException e) { return; }
                    if (motorStarted) pushInterfaces();
                }
            }
        }, "vpn-ifaces").start();
        return r;
    }

    static synchronized void motorStop() {
        if (!motorStarted) return;
        motorStarted = false;
        try { INSTANCE.nativeStop(); }
        catch (Throwable t) { crumb("ERRO stop VPN: " + t); }
        crumb("motor VPN desligado");
    }

    static String motorAuthURL() {
        if (!libsLoaded) return "";
        try { String u = INSTANCE.nativeAuthURL(); return u == null ? "" : u; }
        catch (Throwable t) { return ""; }
    }

    static String motorStatus() {
        if (!libsLoaded) return "estado: desconectado";
        pushInterfaces();
        try { return INSTANCE.nativeStatus(); }
        catch (Throwable t) { return "estado: erro " + t; }
    }

    static String motorListenProxy(int tailPort, int localPort) {
        try { return INSTANCE.nativeListenProxy(tailPort, localPort); }
        catch (Throwable t) { return "erro: " + t; }
    }

    static String motorDialProxy(int localPort, String ip, int port) {
        try { return INSTANCE.nativeDialProxy(localPort, ip, port); }
        catch (Throwable t) { return "erro: " + t; }
    }

    static void motorCloseProxies() {
        try { INSTANCE.nativeCloseProxies(); } catch (Throwable ignored) {}
    }

    // API >= 30 nega netlink ao Go: Java enumera interfaces e empurra.
    // API < 30: caminho original (netlink), como no tablet Android 10.
    private static void pushInterfaces() {
        if (motorCtx == null) return;
        if (Build.VERSION.SDK_INT < 30) {
            if (!ifacesSkippedLogged) {
                ifacesSkippedLogged = true;
                crumb("API " + Build.VERSION.SDK_INT
                        + " < 30: sem push de interfaces, caminho original (netlink)");
            }
            return;
        }
        try {
            StringBuilder sb = new StringBuilder();
            Enumeration<NetworkInterface> en = NetworkInterface.getNetworkInterfaces();
            while (en != null && en.hasMoreElements()) {
                NetworkInterface ni = en.nextElement();
                StringBuilder flags = new StringBuilder();
                try {
                    if (ni.isUp()) flags.append('u');
                    if (ni.isLoopback()) flags.append('l');
                    if (ni.isPointToPoint()) flags.append('p');
                    if (ni.supportsMulticast()) flags.append('m');
                } catch (Throwable ignored) {}
                StringBuilder addrs = new StringBuilder();
                for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    if (ia.getAddress() == null) continue;
                    String host = ia.getAddress().getHostAddress();
                    if (host == null) continue;
                    int zone = host.indexOf('%');
                    if (zone >= 0) host = host.substring(0, zone);
                    if (addrs.length() > 0) addrs.append(',');
                    addrs.append(host).append('/').append(ia.getNetworkPrefixLength());
                }
                sb.append(ni.getName()).append('|').append(ni.getIndex()).append('|')
                        .append(ni.getMTU()).append('|').append(flags).append('|')
                        .append(addrs).append('\n');
            }
            String defIf = "";
            try {
                ConnectivityManager cm = (ConnectivityManager)
                        motorCtx.getSystemService(Context.CONNECTIVITY_SERVICE);
                Network net = cm.getActiveNetwork();
                if (net != null) {
                    LinkProperties lp = cm.getLinkProperties(net);
                    if (lp != null && lp.getInterfaceName() != null) defIf = lp.getInterfaceName();
                }
            } catch (Throwable ignored) {}
            String data = sb.toString();
            if (!data.equals(lastIfaces)) {
                lastIfaces = data;
                crumb("interfaces via Java (sem netlink) def=" + defIf);
            }
            INSTANCE.nativeSetInterfaces(data, defIf);
        } catch (Throwable t) {
            crumb("ERRO pushInterfaces: " + t);
        }
    }

    static void crumb(String msg) {
        try {
            if (motorCtx == null) return;
            File f = new File(motorCtx.getFilesDir(), "registro-vpn.txt");
            try (FileOutputStream out = new FileOutputStream(f, true)) {
                out.write((new java.text.SimpleDateFormat("HH:mm:ss.SSS")
                        .format(new java.util.Date()) + " VPN " + msg + "\n")
                        .getBytes("UTF-8"));
                out.getFD().sync();
            }
        } catch (Throwable ignored) {}
    }
}
