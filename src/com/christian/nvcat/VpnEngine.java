package com.christian.nvcat;

import android.content.Context;
import android.net.ConnectivityManager;
import java.net.InterfaceAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.os.Build;

import java.io.File;
import java.io.FileOutputStream;
import java.net.NetworkInterface;
import java.util.Enumeration;

// Motor VPN embutido (tsnet/Tailscale userspace), provado no VPN Teste
// v1.3 (17/12/2026, tablet Android 10 <-> celular Android 16, redes
// diferentes, 78ms). Todas as correcoes de campo estao no motor Go/JNI:
// alinhamento 16KB, interface getter Java API>=30, SIGSYS pidfd -ENOSYS,
// portmapper desligado via envknob.Setenv + overlay sem exec, limites
// Go 160MiB/GOGC50/GOMAXPROCS2, breadcrumbs com fsync.
// Proxy TCP: o Java continua falando HTTP como sempre. Gravador escuta
// na rede privada e repassa p/ LiveServer local; Viewer escuta local e
// disca p/ o IP privado do gravador.
public final class VpnEngine {
    private static boolean libsLoaded = false;
    private static boolean started = false;
    private static String lastIfaces = "";
    private static boolean ifacesSkippedLogged = false;
    private static Context appCtx;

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

    public static synchronized boolean ensureLibs(Context ctx) {
        appCtx = ctx.getApplicationContext();
        if (libsLoaded) return true;
        try {
            System.loadLibrary("nvcatvpn_go");
            System.loadLibrary("nvcatvpn_jni");
            libsLoaded = true;
            String r = INSTANCE.nativeInstallSignalHandler(
                    new File(appCtx.getFilesDir(), "registro-vpn.txt").getAbsolutePath());
            crumb("libs VPN carregadas; handler de sinais: " + r);
            return true;
        } catch (Throwable t) {
            crumb("ERRO carregando libs VPN: " + t);
            return false;
        }
    }

    public static synchronized String start(Context ctx, String hostname) {
        if (!ensureLibs(ctx)) return "erro: biblioteca VPN nao carregou";
        if (started) return "ja iniciado";
        pushInterfaces();
        String r = INSTANCE.nativeStart(
                new File(appCtx.getFilesDir(), "tsnet").getAbsolutePath(), hostname, 0);
        started = true;
        crumb("motor VPN start: " + r + " host=" + hostname);
        // Mantem interfaces frescas (troca de rede) enquanto ligado.
        new Thread(new Runnable() {
            @Override public void run() {
                while (started) {
                    try { Thread.sleep(10000); }
                    catch (InterruptedException e) { return; }
                    if (started) pushInterfaces();
                }
            }
        }, "vpn-ifaces").start();
        return r;
    }

    public static synchronized void stop() {
        if (!started) return;
        started = false;
        try { INSTANCE.nativeStop(); } catch (Throwable t) { crumb("ERRO stop VPN: " + t); }
        crumb("motor VPN desligado");
    }

    public static boolean isStarted() { return started; }

    public static String authURL() {
        if (!libsLoaded) return "";
        try { String u = INSTANCE.nativeAuthURL(); return u == null ? "" : u; }
        catch (Throwable t) { return ""; }
    }

    public static String status() {
        if (!libsLoaded) return "estado: desconectado";
        pushInterfaces();
        try { return INSTANCE.nativeStatus(); }
        catch (Throwable t) { return "estado: erro " + t; }
    }

    // IP privado 100.x proprio, ou "" se ainda nao conectou.
    public static String meuIp() {
        for (String line : status().split("\n")) {
            if (line.startsWith("meu IP: ")) return line.substring(8).trim();
        }
        return "";
    }

    public static boolean conectado() {
        return status().contains("estado: conectado");
    }

    public static String listenProxy(int tailPort, int localPort) {
        try { return INSTANCE.nativeListenProxy(tailPort, localPort); }
        catch (Throwable t) { return "erro: " + t; }
    }

    public static String dialProxy(int localPort, String ip, int port) {
        try { return INSTANCE.nativeDialProxy(localPort, ip, port); }
        catch (Throwable t) { return "erro: " + t; }
    }

    public static void closeProxies() {
        try { INSTANCE.nativeCloseProxies(); } catch (Throwable ignored) {}
    }

    // API >= 30 nega netlink ao Go: Java enumera interfaces e empurra.
    // API < 30: caminho original (netlink), como no tablet Android 10.
    private static void pushInterfaces() {
        if (appCtx == null) return;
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
                        appCtx.getSystemService(Context.CONNECTIVITY_SERVICE);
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
            if (appCtx == null) return;
            File f = new File(appCtx.getFilesDir(), "registro-vpn.txt");
            try (FileOutputStream out = new FileOutputStream(f, true)) {
                out.write((new java.text.SimpleDateFormat("HH:mm:ss.SSS")
                        .format(new java.util.Date()) + " JAVA " + msg + "\n")
                        .getBytes("UTF-8"));
                out.getFD().sync();
            }
        } catch (Throwable ignored) {}
        try { DiagLog.log("VPN: " + msg); } catch (Throwable ignored) {}
    }
}
