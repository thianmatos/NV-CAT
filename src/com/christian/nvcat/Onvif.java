package com.christian.nvcat;

import android.content.Context;
import android.net.wifi.WifiManager;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.util.Collections;
import java.util.Enumeration;
import java.net.Socket;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// ONVIF enxuto: descoberta (WS-Discovery + varredura gentil), PTZ SOAP
// (ContinuousMove/Stop) e diagnostico de identidade.
// A prova de senha continua sendo o DESCRIBE RTSP 200 (CamRecorder);
// resposta ONVIF da Yoosee nao valida WS-Security, entao nao prova nada.
public class Onvif {

    public interface DiscoverCallback {
        void onFound(List<String> ips);
        void onLog(String line);
    }

    // ---------- Descoberta ----------
    public static void discover(final Context ctx, final String knownIp,
                                final DiscoverCallback cb) {
        new Thread(new Runnable() {
            @Override public void run() {
                LinkedHashSet<String> found = new LinkedHashSet<String>();
                // 1) WS-Discovery multicast
                try {
                    DiagLog.log("Descoberta iniciada knownIp=" + knownIp);
                    cb.onLog("WS-Discovery (multicast 239.255.255.250:3702)...");
                    List<String> ws = wsDiscovery(ctx);
                    found.addAll(ws);
                    cb.onLog("WS-Discovery: " + ws.size() + " resposta(s).");
                } catch (Exception e) {
                    cb.onLog("WS-Discovery falhou: " + e.getMessage());
                }
                // 2) Varredura gentil da sub-rede /24 (portas 5000 e 554)
                String prefix = subnetPrefix(ctx, knownIp);
                if (prefix != null) {
                    cb.onLog("Varredura gentil em " + prefix + "0/24 (ONVIF 5000 / RTSP 554)...");
                    List<String> sweep = sweep(prefix);
                    found.addAll(sweep);
                    cb.onLog("Varredura: " + sweep.size() + " aparelho(s) com porta de camera.");
                } else {
                    cb.onLog("Sem IP conhecido para deduzir a sub-rede; conecte no Wi-Fi da casa.");
                }
                cb.onFound(new ArrayList<String>(found));
            }
        }).start();
    }

    public static String localIp(Context ctx) {
        // NetworkInterface nao exige permissao de localizacao no Android moderno;
        // WifiManager.getConnectionInfo() devolve 0/redigido sem ela (causa provavel
        // da descoberta vazia na v0.3/v0.4).
        try {
            Enumeration<NetworkInterface> ifs = NetworkInterface.getNetworkInterfaces();
            for (NetworkInterface ni : Collections.list(ifs)) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                for (InetAddress a : Collections.list(addrs)) {
                    String h = a.getHostAddress();
                    if (h != null && h.matches("\\d+\\.\\d+\\.\\d+\\.\\d+")
                            && !h.startsWith("127.") && !h.startsWith("169.254."))
                        return h;
                }
            }
        } catch (Exception e) { DiagLog.log("localIp NetworkInterface: " + e); }
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            int ip = wm.getConnectionInfo().getIpAddress();
            if (ip != 0) return (ip & 0xff) + "." + ((ip >> 8) & 0xff) + "."
                    + ((ip >> 16) & 0xff) + "." + ((ip >> 24) & 0xff);
            int gw = wm.getDhcpInfo().gateway;
            if (gw != 0) return (gw & 0xff) + "." + ((gw >> 8) & 0xff) + "."
                    + ((gw >> 16) & 0xff) + "." + ((gw >> 24) & 0xff);
        } catch (Exception e) { DiagLog.log("localIp WifiManager: " + e); }
        return "";
    }
    private static String subnetPrefix(Context ctx, String knownIp) {
        if (knownIp != null && knownIp.matches("\\d+\\.\\d+\\.\\d+\\.\\d+"))
            return knownIp.substring(0, knownIp.lastIndexOf('.') + 1);
        String ip = localIp(ctx);
        DiagLog.log("Descoberta: IP local=" + ip);
        if (!ip.isEmpty()) return ip.substring(0, ip.lastIndexOf('.') + 1);
        return null;
    }

    private static List<String> wsDiscovery(Context ctx) throws Exception {
        LinkedHashSet<String> ips = new LinkedHashSet<String>();
        WifiManager wm = (WifiManager) ctx.getApplicationContext()
                .getSystemService(Context.WIFI_SERVICE);
        WifiManager.MulticastLock lock = null;
        MulticastSocket socket = null;
        try {
            if (wm != null) {
                lock = wm.createMulticastLock("nvcat-discovery");
                lock.setReferenceCounted(false);
                lock.acquire();
            }
            String uuid = UUID.randomUUID().toString();
            String probe = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                    + "<e:Envelope xmlns:e=\"http://www.w3.org/2003/05/soap-envelope\""
                    + " xmlns:w=\"http://schemas.xmlsoap.org/ws/2004/08/addressing\""
                    + " xmlns:d=\"http://schemas.xmlsoap.org/ws/2005/04/discovery\""
                    + " xmlns:dn=\"http://www.onvif.org/ver10/network/wsdl\">"
                    + "<e:Header><w:MessageID>uuid:" + uuid + "</w:MessageID>"
                    + "<w:To e:mustUnderstand=\"true\">urn:schemas-xmlsoap-org:ws:2005:04:discovery</w:To>"
                    + "<w:Action e:mustUnderstand=\"true\">http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</w:Action>"
                    + "</e:Header><e:Body><d:Probe><d:Types>dn:NetworkVideoTransmitter</d:Types>"
                    + "</d:Probe></e:Body></e:Envelope>";
            byte[] data = probe.getBytes("UTF-8");
            InetAddress group = InetAddress.getByName("239.255.255.250");
            socket = new MulticastSocket();
            socket.setSoTimeout(2500);
            socket.send(new DatagramPacket(data, data.length, group, 3702));
            byte[] buf = new byte[8192];
            long end = System.currentTimeMillis() + 3000;
            while (System.currentTimeMillis() < end) {
                try {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    socket.receive(p);
                    String xml = new String(p.getData(), 0, p.getLength(), "UTF-8");
                    Matcher m = Pattern.compile("(\\d+\\.\\d+\\.\\d+\\.\\d+)").matcher(xml);
                    while (m.find()) ips.add(m.group(1));
                    if (p.getAddress() != null) ips.add(p.getAddress().getHostAddress());
                } catch (Exception timeout) {
                    break;
                }
            }
        } finally {
            if (socket != null) socket.close();
            if (lock != null && lock.isHeld()) lock.release();
        }
        return new ArrayList<String>(ips);
    }

    private static List<String> sweep(final String prefix) {
        final LinkedHashSet<String> hits = new LinkedHashSet<String>();
        ExecutorService pool = Executors.newFixedThreadPool(16);
        for (int i = 1; i < 255; i++) {
            final String ip = prefix + i;
            pool.execute(new Runnable() {
                @Override public void run() {
                    if (tcpOpen(ip, 5000, 350) || tcpOpen(ip, 554, 350)) {
                        synchronized (hits) { hits.add(ip); }
                    }
                }
            });
        }
        pool.shutdown();
        try { pool.awaitTermination(20, TimeUnit.SECONDS); } catch (Exception ignored) {}
        return new ArrayList<String>(hits);
    }

    static boolean tcpOpen(String ip, int port, int timeoutMs) {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(ip, port), timeoutMs);
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    // ---------- Diagnostico de identidade ----------
    // Retorna texto legivel: MAC (interface ativa), serial, forca.
    public static String diagnose(String ip, String user, String pass, String storedMac) {
        StringBuilder sb = new StringBuilder();
        boolean onvifOpen = tcpOpen(ip, 5000, 1200);
        boolean rtspOpen = tcpOpen(ip, 554, 1200);
        sb.append("ONVIF 5000: ").append(onvifOpen ? "aberta" : "fechada/recusada").append("\n");
        sb.append("RTSP 554: ").append(rtspOpen ? "aberta" : "fechada/recusada").append("\n");
        if (!onvifOpen && !rtspOpen) {
            sb.append("Camera nao responde localmente (pode estar so na nuvem/P2P, "
                    + "como a Frente Vovo). Ative RTSP/ONVIF/NVR no app da camera.");
            return sb.toString();
        }
        CamRecorder.Fingerprint fp = CamRecorder.fingerprintCamera(ip, user, pass, 5000);
        sb.append("MAC lido (interface ativa): ")
                .append(fp.mac.isEmpty() ? "nao lido" : fp.mac).append("\n");
        if (!fp.serial.isEmpty()) sb.append("Serial: ").append(fp.serial).append("\n");
        if (!fp.model.isEmpty() || !fp.manufacturer.isEmpty())
            sb.append("Modelo: ").append(fp.manufacturer).append(" ").append(fp.model)
                    .append(fp.firmware.isEmpty() ? "" : " fw " + fp.firmware).append("\n");
        if (fp.mac.isEmpty())
            sb.append("Por que o MAC esta vazio: ").append(fp.diag).append("\n");
        if (storedMac != null && !storedMac.isEmpty()) {
            sb.append("MAC registrado no canal: ").append(storedMac).append("\n");
            if (!fp.mac.isEmpty() && fp.mac.equalsIgnoreCase(storedMac))
                sb.append("Identidade: FORTE (MAC confere; prova final e o DESCRIBE 200).");
            else if (fp.mac.isEmpty())
                sb.append("Identidade: NAO CONFIRMADA (MAC nao lido) — canal fica offline.");
            else
                sb.append("Identidade: OUTRA CAMERA (MAC diferente) — canal fica offline, "
                        + "nunca grava a camera errada.");
        } else {
            sb.append(fp.mac.isEmpty()
                    ? "Identidade: FRACA (sem MAC; primeira vinculacao so pela senha)."
                    : "Identidade: MEDIA (MAC lido; sera registrado apos a prova de senha).");
        }
        return sb.toString();
    }

    // ---------- PTZ ----------
    // v0.14: caixa postal de comando unico. Segurar gera renovacoes,
    // mas nunca fila: so o movimento mais recente importa, Stop tem
    // prioridade absoluta e a conexao HTTP fica aberta (keep-alive)
    // entre comandos, eliminando handshake TCP a cada toque.
    public interface PtzCallback { void onResult(boolean ok, String message); }

    private static String profileToken = null;
    private static String ptzUrl = null;
    private static String ptzCacheKey = "";
    // v0.53: espacos/limites reais anunciados pela camera
    // (GetConfigurationOptions). Algumas firmwares usam
    // velocidade em graus/s (max >> 1); mandar 1.0 nelas e
    // quase parado. Sem anuncio, vale o generico -1..1.
    private static String contPanTiltSpace = "http://www.onvif.org/ver10/tptz/PanTiltSpaces/VelocityGenericSpace";
    private static String contZoomSpace = "http://www.onvif.org/ver10/tptz/ZoomSpaces/VelocityGenericSpace";
    private static String relPanTiltSpace = "http://www.onvif.org/ver10/tptz/PanTiltSpaces/TranslationGenericSpace";
    private static String relZoomSpace = "http://www.onvif.org/ver10/tptz/ZoomSpaces/TranslationGenericSpace";
    private static String panTiltSpeedSpace = "";
    private static String zoomSpeedSpace = "";
    private static float contPanMax = 1f, contTiltMax = 1f, contZoomMax = 1f;
    private static float relPanMax = 1f, relTiltMax = 1f, relZoomMax = 1f;
    private static float speedPanMax = 1f, speedTiltMax = 1f, speedZoomMax = 1f;
    private static boolean relativeUnsupported = false;
    // v0.93: ptzCmd RTSP esta MORTO neste firmware GWIPC
    // 40.01.27 (testado em socket separado, sessao do video e
    // sessao de controle paralela estilo YooFree; ate o proprio
    // YooFree nao move a camera do Christian). PTZ principal =
    // ONVIF, otimizado p/ VELOCIDADE: ContinuousMove na
    // velocidade maxima anunciada + RelativeMove de alcance
    // inteiro repetido rapido enquanto segura (o passo antigo
    // de 0.25 a cada 180ms mexia "coisa minima").
    // Metodo que a camera respondeu por ultimo (auth/noauth),
    // p/ nao re-sondar a cada gesto.
    private static String ptzPreferredKey = "";
    private static String ptzPreferred = ""; // cont-auth|cont-noauth|rel-auth

    private static class PtzCommand {
        final int kind; // 0 prewarm, 1 move, 2 stop, 3 carga (v0.94)
        final String ip; final int port; final String user; final String pass;
        final float pan; final float tilt; final float zoom;
        final long holdMs; // v0.94: tempo segurando o botao
        final PtzCallback cb; final long queuedAt;
        PtzCommand(int kind, String ip, int port, String user, String pass,
                   float pan, float tilt, float zoom, PtzCallback cb) {
            this(kind, ip, port, user, pass, pan, tilt, zoom, 0, cb);
        }
        PtzCommand(int kind, String ip, int port, String user, String pass,
                   float pan, float tilt, float zoom, long holdMs,
                   PtzCallback cb) {
            this.kind = kind; this.ip = ip; this.port = port;
            this.user = user; this.pass = pass;
            this.pan = pan; this.tilt = tilt; this.zoom = zoom;
            this.holdMs = holdMs;
            this.cb = cb; this.queuedAt = System.currentTimeMillis();
        }
    }

    // v0.94 (ideia do Christian): segurar NAO move; carrega.
    // Soltar dispara UM comando proporcional ao tempo segurado,
    // na velocidade maxima. Mapa: toque <250ms = passo pequeno
    // (~8% do alcance), 1s = 33%, 2s = 67%, 3s ou mais = 100%.
    public static float ptzChargeFraction(long holdMs) {
        float f = holdMs / 3000f;
        if (f < 0.08f) f = 0.08f;
        if (f > 1f) f = 1f;
        return f;
    }

    private static final Object PTZ_LOCK = new Object();
    private static PtzCommand pendingMove = null;
    private static PtzCommand pendingStop = null;
    private static PtzCommand pendingPrewarm = null;
    private static Thread ptzWorker = null;
    private static long ptzCoalesced = 0;
    private static long ptzSent = 0;
    private static String lastPtzOkState = "";

    // Conexao persistente (so a thread PTZ toca nestes campos).
    private static Socket ptzSocket = null;
    private static BufferedInputStream ptzIn = null;
    private static OutputStream ptzOut = null;
    private static String ptzSocketKey = "";

    private static String friendlyPtzError(Exception e) {
        String m = e.getMessage() == null ? "" : e.getMessage();
        if (m.contains("timed out") || m.contains("Timeout"))
            return "a camera nao respondeu ao PTZ a tempo (timeout). Tente segurar de novo.";
        if (m.contains("refused") || m.contains("ECONNREFUSED"))
            return "a camera recusou a conexao PTZ (porta ONVIF fechada?).";
        if (m.contains("perfil ONVIF"))
            return "perfil PTZ nao encontrado nesta camera.";
        return "falha no PTZ: " + m;
    }

    private static void enqueuePtz(PtzCommand cmd) {
        synchronized (PTZ_LOCK) {
            if (cmd.kind == 2) {
                if (pendingMove != null) ptzCoalesced++;
                pendingMove = null;
                pendingStop = cmd;
            } else if (cmd.kind == 1 || cmd.kind == 3 || cmd.kind == 4) {
                if (pendingMove != null) ptzCoalesced++;
                pendingMove = cmd;
            } else {
                pendingPrewarm = cmd;
            }
            if (ptzWorker == null) {
                ptzWorker = new Thread(new Runnable() {
                    @Override public void run() { ptzLoop(); }
                }, "nvcat-ptz");
                ptzWorker.setDaemon(true);
                ptzWorker.start();
            }
            PTZ_LOCK.notifyAll();
        }
    }

    private static void ptzLoop() {
        while (true) {
            PtzCommand cmd;
            synchronized (PTZ_LOCK) {
                while (pendingStop == null && pendingMove == null
                        && pendingPrewarm == null) {
                    try { PTZ_LOCK.wait(); } catch (InterruptedException ignored) {}
                }
                if (pendingStop != null) { cmd = pendingStop; pendingStop = null; }
                else if (pendingMove != null) { cmd = pendingMove; pendingMove = null; }
                else { cmd = pendingPrewarm; pendingPrewarm = null; }
            }
            executePtz(cmd);
        }
    }

    private static long lastStopAt = 0;

    private static boolean ptzPending() {
        synchronized (PTZ_LOCK) {
            return pendingStop != null || pendingMove != null
                    || pendingPrewarm != null;
        }
    }

    // Uma tentativa ONVIF PTZ. auth=true: WS-Security digest +
    // HTTP Basic (caminho historico). auth=false: envelope sem
    // seguranca e sem Authorization (pesquisa camera-hack:
    // firmware 38 aceita ContinuousMove sem auth; testar 1x).
    // Retorna resposta ou null (timeout/EOF/Fault), logando
    // metodo, auth, latencia e status.
    private static String ptzTry(PtzCommand cmd, String method,
                                 String body, boolean auth) {
        long t0 = System.currentTimeMillis();
        try {
            String resp = ptzSoapFast(ptzUrl, cmd.user, cmd.pass, body,
                    false, auth, 800);
            boolean fault = resp.contains("Fault");
            DiagLog.log("PTZ ONVIF " + method + (auth ? " auth" : " SEM-auth")
                    + " http=" + httpStatusLine(resp)
                    + " latencia=" + (System.currentTimeMillis() - t0)
                    + "ms -> " + (fault ? "FAULT" : "OK"));
            if (fault) { closePtzSocket(); return null; }
            return resp;
        } catch (Exception e) {
            DiagLog.log("PTZ ONVIF " + method + (auth ? " auth" : " SEM-auth")
                    + " sem resposta latencia="
                    + (System.currentTimeMillis() - t0) + "ms: " + e);
            closePtzSocket();
            return null;
        }
    }

    private static void executePtz(PtzCommand cmd) {
        long started = System.currentTimeMillis();
        if (cmd.kind == 2) {
            if (started - lastStopAt < 300) return;
            lastStopAt = started;
        }
        try {
            ensureProfile(cmd.ip, cmd.port, cmd.user, cmd.pass);
            if (cmd.kind == 0) {
                closePtzSocket();
                DiagLog.log("PTZ prewarm ok " + cmd.ip
                        + " perfil pronto em "
                        + (System.currentTimeMillis() - started)
                        + "ms (conexao nova por comando)");
                return;
            }
            if (cmd.kind == 3) {
                executePtzCharge(cmd, started);
                return;
            }
            if (cmd.kind == 4) {
                executePtzRapid(cmd, started);
                return;
            }
            if (cmd.kind == 2) {
                // Stop: UMA tentativa, mesma auth do metodo que
                // funcionou; fecha o socket (ocioso morre).
                boolean auth = !"cont-noauth".equals(ptzPreferred);
                String body = "<tptz:Stop><tptz:ProfileToken>" + profileToken
                        + "</tptz:ProfileToken><tptz:PanTilt>true</tptz:PanTilt>"
                        + "<tptz:Zoom>true</tptz:Zoom></tptz:Stop>";
                String resp = ptzTry(cmd, "Stop", body, auth);
                closePtzSocket();
                DiagLog.log("PTZ stop latencia="
                        + (System.currentTimeMillis() - started) + "ms "
                        + (resp != null ? "ok" : "sem confirmacao"));
                if (cmd.cb != null) cmd.cb.onResult(true, "PTZ parado.");
                lastPtzOkState = "parado";
                return;
            }
            // ---- Movimento: VELOCIDADE MAXIMA ----
            // Orcamento anti-martelada: no maximo 3 tentativas de
            // METODO por gesto (Continuous auth, Continuous
            // sem-auth, primeiro passo Relative). Comandos de
            // movimento que a camera aceita repetem rapido
            // enquanto segura -- e o objetivo.
            String key = cmd.ip + ":" + cmd.port;
            if (!key.equals(ptzPreferredKey)) {
                ptzPreferredKey = key; ptzPreferred = "";
            }
            int attempts = 0;
            boolean contOk = false;
            boolean contAuth = true;
            if (!"rel-auth".equals(ptzPreferred)) {
                boolean firstAuth = !"cont-noauth".equals(ptzPreferred);
                attempts++;
                DiagLog.log("PTZ velocidade ContinuousMove velPan="
                        + fmt(cmd.pan * contPanMax) + " velTilt="
                        + fmt(cmd.tilt * contTiltMax) + " velZoom="
                        + fmt(cmd.zoom * contZoomMax)
                        + " (maximo anunciado, sem rampa)");
                contOk = ptzTry(cmd, "ContinuousMove",
                        continuousBody(cmd), firstAuth) != null;
                contAuth = firstAuth;
                if (contOk) {
                    ptzPreferred = firstAuth ? "cont-auth" : "cont-noauth";
                } else if (attempts < 3 && !ptzPending()) {
                    attempts++;
                    contOk = ptzTry(cmd, "ContinuousMove",
                            continuousBody(cmd), !firstAuth) != null;
                    contAuth = !firstAuth;
                    if (contOk)
                        ptzPreferred = contAuth ? "cont-auth" : "cont-noauth";
                }
            }
            // RelativeMove de ALCANCE INTEIRO repetido rapido:
            // compensa o teto de velocidade do ContinuousMove
            // nestas cameras (passo antigo 0.25/180ms era minimo;
            // agora 1.0 do alcance a cada ~120ms = ~6x).
            boolean relOk = false;
            int steps = 0;
            int relFailures = 0;
            long lastContRenew = System.currentTimeMillis();
            while (!ptzPending()) {
                if (relFailures == 0 || relOk) {
                    if (steps == 0) attempts++;
                    if (attempts > 3 && steps == 0) break;
                    long t0 = System.currentTimeMillis();
                    String resp;
                    try {
                        resp = ptzSoapFast(ptzUrl, cmd.user, cmd.pass,
                                relativeBody(cmd), false, true, 800);
                    } catch (Exception e) {
                        resp = null;
                        closePtzSocket();
                        DiagLog.log("PTZ ONVIF RelativeMove passo="
                                + (steps + 1) + " sem resposta latencia="
                                + (System.currentTimeMillis() - t0)
                                + "ms: " + e);
                    }
                    if (resp != null && !resp.contains("Fault")) {
                        steps++;
                        if (!relOk) {
                            relOk = true;
                            if (!contOk) ptzPreferred = "rel-auth";
                            DiagLog.log("PTZ ONVIF RelativeMove auth http="
                                    + httpStatusLine(resp)
                                    + " latencia="
                                    + (System.currentTimeMillis() - t0)
                                    + "ms -> OK (passo alcance inteiro)");
                        }
                        if (steps % 10 == 0)
                            DiagLog.log("PTZ relative passo=" + steps
                                    + " transPan="
                                    + fmt(cmd.pan * relPanMax)
                                    + " transTilt="
                                    + fmt(cmd.tilt * relTiltMax)
                                    + " speedPan=" + fmt(speedPanMax)
                                    + " intervalo=120ms");
                    } else {
                        if (resp != null)
                            DiagLog.log("PTZ ONVIF RelativeMove FAULT http="
                                    + httpStatusLine(resp)
                                    + " latencia="
                                    + (System.currentTimeMillis() - t0) + "ms");
                        closePtzSocket();
                        relFailures++;
                        if (!relOk) break; // metodo recusado: nao martela
                        if (relFailures >= 2) break;
                    }
                }
                if (!contOk && !relOk) break;
                // Renova ContinuousMove antes do Timeout PT6S.
                if (contOk && System.currentTimeMillis() - lastContRenew > 3000
                        && !ptzPending()) {
                    lastContRenew = System.currentTimeMillis();
                    if (ptzTry(cmd, "ContinuousMove(renova)",
                            continuousBody(cmd), contAuth) == null)
                        contOk = false;
                }
                try { Thread.sleep(120); } catch (Exception ignored) {}
            }
            boolean ok = contOk || relOk;
            ptzSent++;
            DiagLog.log("PTZ move pan=" + fmt(cmd.pan) + " tilt="
                    + fmt(cmd.tilt) + " zoom=" + fmt(cmd.zoom)
                    + " metodo=" + (contOk && relOk ? "Continuous+Relative"
                            : contOk ? "ContinuousMove"
                            : relOk ? "RelativeMove" : "nenhum respondeu")
                    + " preferido=" + ptzPreferred
                    + " passosRelative=" + steps
                    + " tentativasMetodo=" + attempts
                    + " duracao=" + (System.currentTimeMillis() - started)
                    + "ms fila=" + (started - cmd.queuedAt) + "ms");
            if (cmd.cb != null && (ok != "movendo".equals(lastPtzOkState)
                    || !ok))
                cmd.cb.onResult(ok, ok ? "PTZ movendo."
                        : "PTZ sem resposta da camera.");
            lastPtzOkState = ok ? "movendo" : "erro";
        } catch (Exception e) {
            closePtzSocket();
            DiagLog.log("PTZ erro kind=" + cmd.kind + " latencia="
                    + (System.currentTimeMillis() - started) + "ms: " + e);
            lastPtzOkState = "erro";
            if (cmd.cb != null) cmd.cb.onResult(false, friendlyPtzError(e));
        }
    }


    private static String spaceAttr(String space) {
        return space == null || space.isEmpty() ? ""
                : " space=\"" + escape(space) + "\"";
    }

    private static String continuousBody(PtzCommand cmd) {
        return continuousBody(cmd, 6);
    }

    private static String continuousBody(PtzCommand cmd, int timeoutSec) {
        return continuousBodyMult(cmd, timeoutSec, 1.0f);
    }

    // v0.98: mult > 1 manda velocidade ACIMA do maximo
    // anunciado (empurrao curto demais em campo: cada comando
    // anda pouquissimo). Camera pode aceitar e andar mais,
    // clampar, ou Fault -- quem chama trata o fallback.
    private static String continuousBodyMult(PtzCommand cmd,
                                             int timeoutSec,
                                             float mult) {
        return "<tptz:ContinuousMove><tptz:ProfileToken>" + profileToken
                + "</tptz:ProfileToken><tptz:Velocity>"
                + "<tt:PanTilt x=\"" + fmt(cmd.pan * contPanMax * mult)
                + "\" y=\"" + fmt(cmd.tilt * contTiltMax * mult) + "\""
                + spaceAttr(contPanTiltSpace) + "/>"
                + "<tt:Zoom x=\"" + fmt(cmd.zoom * contZoomMax * mult)
                + "\"" + spaceAttr(contZoomSpace) + "/></tptz:Velocity>"
                + "<tptz:Timeout>PT" + timeoutSec
                + "S</tptz:Timeout></tptz:ContinuousMove>";
    }

    private static String ptzVel3RejectedKey = "";

    // v0.96 (modelo novo do Christian, supersede a carga):
    // "conforme eu pressionar o botao o app enviar varios
    // comando muito rapidamente pra ela girar". Campo v0.95:
    // ContinuousMove unico = um empurrao so (firmware limita o
    // movimento por comando). Agora, ENQUANTO o botao esta
    // pressionado, manda ContinuousMove na velocidade maxima a
    // cada ~175ms em pipeline na conexao keep-alive (nao espera
    // ACK de cada um). CAMPO: isso reiniciou a camera; v0.97
    // substitui por sequencial gentil (espera ACK, min 500ms).
    // Empurrao
    // atras de empurrao = giro continuo seguindo o dedo. Soltou
    // = Stop imediato. Sem carga, sem giro pos-soltar.
    private static volatile boolean ptzRapidHeld = false;
    private static volatile long ptzRapidDownAt = 0;

    public static void ptzRapidStop() { ptzRapidHeld = false; }

    private static boolean ptzMovePending() {
        synchronized (PTZ_LOCK) {
            return pendingStop != null || pendingMove != null;
        }
    }

    // Escreve um pedido PTZ sem ler a resposta (pipeline v0.96).
    private static boolean ptzWriteOnly(PtzCommand cmd, String body,
                                        boolean auth) {
        try {
            openPtzSocket(ptzUrl);
            java.net.URL u = new java.net.URL(ptzUrl);
            int port = u.getPort() < 0 ? 80 : u.getPort();
            byte[] payload = (auth ? soapEnvelope(cmd.user, cmd.pass, body)
                    : soapEnvelopeMode(cmd.user, cmd.pass, body, 4))
                    .getBytes("UTF-8");
            String path = u.getPath() == null || u.getPath().isEmpty()
                    ? "/" : u.getPath();
            String head = "POST " + path + " HTTP/1.1\r\nHost: "
                    + u.getHost() + ":" + port
                    + "\r\nContent-Type: application/soap+xml; charset=utf-8"
                    + "\r\nContent-Length: " + payload.length
                    + (auth ? "\r\nAuthorization: Basic "
                            + android.util.Base64.encodeToString(
                                    (cmd.user + ":" + cmd.pass)
                                            .getBytes("UTF-8"),
                                    android.util.Base64.NO_WRAP) : "")
                    + "\r\nConnection: keep-alive\r\n\r\n";
            OutputStream out = ptzOut;
            if (out == null) return false;
            out.write(head.getBytes("UTF-8"));
            out.write(payload);
            out.flush();
            return true;
        } catch (Exception e) {
            closePtzSocket();
            return false;
        }
    }

    // Thread leitora do pipeline PTZ: conta ACKs/Faults das
    // respostas sem travar a escrita dos comandos rapidos.
    private static Thread startPtzReader(
            final java.util.concurrent.atomic.AtomicInteger acked,
            final java.util.concurrent.atomic.AtomicInteger faults,
            final boolean[] readerAlive) {
        final BufferedInputStream in = ptzIn;
        if (in == null) { readerAlive[0] = false; return null; }
        try { if (ptzSocket != null) ptzSocket.setSoTimeout(0); }
        catch (Exception ignored) {}
        readerAlive[0] = true;
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    while (true) {
                        String resp = readHttpResponse(in);
                        if (resp == null) break;
                        if (resp.contains("Fault")) faults.incrementAndGet();
                        else acked.incrementAndGet();
                    }
                } catch (Exception ignored) {
                } finally {
                    readerAlive[0] = false;
                }
            }
        }, "nvcat-ptz-reader");
        t.setDaemon(true);
        t.start();
        return t;
    }

    // v1.01: sequencial gentil da v0.97/v0.99 (quantidade de
    // Christian ("bote a quantidade de comandos igual a de
    // antes"): campo v0.98 (2 em voo/350ms) girou inconsistente
    // (leitor EOF, gestos parando). Um ContinuousMove por vez,
    // espera ACK (timeout 900ms), intervalo minimo 500ms entre
    // envios, max 1 reconexao por gesto. Velocidade 50.0 (ordem do Christian: "velocidade 50.00"; 20.0 melhorou bastante)
    // (empurrao curto); Fault volta 1.0 no mesmo gesto e lembra.
    // Soltou = Stop. Toque = 1 comando.
    private static void executePtzRapid(PtzCommand cmd, long started) {
        String key = cmd.ip + ":" + cmd.port;
        if (!key.equals(ptzPreferredKey)) {
            ptzPreferredKey = key; ptzPreferred = "";
        }
        boolean auth = !"cont-noauth".equals(ptzPreferred);
        float velMult = key.equals(ptzVel3RejectedKey) ? 1.0f : 50.0f;
        String body = continuousBodyMult(cmd, 6, velMult);
        DiagLog.log("PTZ sequencial inicio pan=" + fmt(cmd.pan)
                + " tilt=" + fmt(cmd.tilt) + " zoom=" + fmt(cmd.zoom)
                + " velMult=" + fmt(velMult)
                + " velPan=" + fmt(cmd.pan * contPanMax * velMult)
                + " velTilt=" + fmt(cmd.tilt * contTiltMax * velMult)
                + " intervaloMin=500ms esperaACK timeout=900ms"
                + " preferido=" + ptzPreferred);
        int sent = 0, acked = 0, faults = 0, errors = 0, reconnects = 0;
        boolean stoppedForSafety = false;
        boolean tapOnly = !ptzRapidHeld;
        boolean announced = false;
        boolean authFlipTried = !ptzPreferred.isEmpty();
        long lastSendAt = 0;
        while (ptzRapidHeld || sent == 0) {
            long now = System.currentTimeMillis();
            if (lastSendAt != 0 && now - lastSendAt < 500) {
                try { Thread.sleep(Math.min(50, 500 - (now - lastSendAt))); }
                catch (Exception ignored) {}
                if (!ptzRapidHeld && sent > 0) break;
                continue;
            }
            long t0 = System.currentTimeMillis();
            lastSendAt = t0;
            sent++;
            try {
                String resp = ptzSoapFast(ptzUrl, cmd.user, cmd.pass,
                        body, false, auth, 900);
                if (resp.contains("Fault")) {
                    faults++;
                    closePtzSocket();
                    if (velMult > 1.0f) {
                        velMult = 1.0f;
                        ptzVel3RejectedKey = key;
                        body = continuousBodyMult(cmd, 6, velMult);
                        DiagLog.log("PTZ sequencial velocidade 50.0"
                                + " recusada (Fault); voltando 1.0"
                                + " no mesmo gesto e lembrando");
                    } else if (!authFlipTried) {
                        authFlipTried = true;
                        auth = !auth;
                        DiagLog.log("PTZ sequencial Fault; tentando"
                                + " outra auth=" + auth);
                    } else {
                        stoppedForSafety = true;
                        break;
                    }
                } else {
                    acked++;
                    ptzPreferred = auth ? "cont-auth" : "cont-noauth";
                    DiagLog.log("PTZ sequencial cmd=" + sent
                            + " ACK http=HTTP/1.1 200 OK latencia="
                            + (System.currentTimeMillis() - t0) + "ms"
                            + " velMult=" + fmt(velMult));
                    if (!announced && cmd.cb != null) {
                        announced = true;
                        cmd.cb.onResult(true,
                                "Girando na velocidade maxima\u2026");
                    }
                }
            } catch (Exception e) {
                errors++;
                closePtzSocket();
                DiagLog.log("PTZ sequencial cmd=" + sent
                        + " sem resposta latencia="
                        + (System.currentTimeMillis() - t0) + "ms: " + e);
                if (acked == 0 && !authFlipTried) {
                    authFlipTried = true;
                    auth = !auth;
                } else if (reconnects < 1 && ptzRapidHeld) {
                    reconnects++;
                    DiagLog.log("PTZ sequencial reconexao unica 1/1;"
                            + " proximo comando reabre a conexao");
                } else {
                    if (ptzRapidHeld) {
                        stoppedForSafety = true;
                        DiagLog.log("PTZ sequencial segunda falha no"
                                + " gesto; parando para proteger a camera");
                    }
                    break;
                }
            }
            if (tapOnly) break;
        }
        finishPtzRapid(cmd, started, sent, acked, faults, errors,
                reconnects, stoppedForSafety, auth, velMult);
    }

    private static void finishPtzRapid(PtzCommand cmd, long started,
                                       int sent, int acked, int faults,
                                       int errors, int reconnects,
                                       boolean stoppedForSafety,
                                       boolean auth, float velMult) {
        long stopSentAt = System.currentTimeMillis();
        String stopBody = "<tptz:Stop><tptz:ProfileToken>" + profileToken
                + "</tptz:ProfileToken><tptz:PanTilt>true</tptz:PanTilt>"
                + "<tptz:Zoom>true</tptz:Zoom></tptz:Stop>";
        String stopResp = null;
        if (acked > 0) stopResp = ptzTry(cmd, "Stop(sequencial)",
                stopBody, auth);
        closePtzSocket();
        ptzSent++;
        long gestoMs = Math.max(1, stopSentAt - started);
        DiagLog.log("PTZ sequencial fim enviados=" + sent + " ACKs=" + acked
                + " faults=" + faults + " erros=" + errors
                + " reconexoes=" + reconnects
                + " velMultFinal=" + fmt(velMult)
                + " intervaloMin=500ms taxaEfetiva="
                + String.format(Locale.US, "%.2f",
                        acked * 1000.0 / gestoMs)
                + " cmd/s duracaoGesto=" + gestoMs + "ms Stop="
                + (stopResp != null ? "OK" : "sem confirmacao")
                + " total=" + (System.currentTimeMillis() - started)
                + "ms");
        if (cmd.cb != null) {
            if (stoppedForSafety) cmd.cb.onResult(false,
                    "PTZ interrompido para proteger a camera.");
            else if (acked == 0) cmd.cb.onResult(false,
                    "PTZ sem resposta da camera.");
            else cmd.cb.onResult(true, "PTZ parado.");
        }
        lastPtzOkState = acked > 0 ? "parado" : "erro";
    }

    private static String ts(long ms) {
        return new SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
                .format(new Date(ms));
    }

    private static void executePtzCharge(PtzCommand cmd, long started) {
        String key = cmd.ip + ":" + cmd.port;
        if (!key.equals(ptzPreferredKey)) {
            ptzPreferredKey = key; ptzPreferred = "";
        }
        long durMs = Math.max(300, Math.min(15000, cmd.holdMs));
        int timeoutSec = (int) Math.ceil(durMs / 1000.0) + 6;
        DiagLog.log("PTZ carga solto apos " + cmd.holdMs
                + "ms -> girar " + durMs + "ms na velocidade maxima"
                + " pan=" + fmt(cmd.pan) + " tilt=" + fmt(cmd.tilt)
                + " zoom=" + fmt(cmd.zoom) + " timeout=PT" + timeoutSec
                + "S preferido=" + ptzPreferred);
        boolean auth = !"cont-noauth".equals(ptzPreferred);
        boolean contOk = false;
        long sentAt = 0, ackAt = 0;
        for (int attempt = 0; attempt < 2 && !contOk; attempt++) {
            sentAt = System.currentTimeMillis();
            DiagLog.log("PTZ carga ContinuousMove UNICO velPan="
                    + fmt(cmd.pan * contPanMax) + " velTilt="
                    + fmt(cmd.tilt * contTiltMax) + " velZoom="
                    + fmt(cmd.zoom * contZoomMax) + " duracao=" + durMs
                    + "ms auth=" + auth + " enviado=" + ts(sentAt));
            contOk = ptzTry(cmd, "ContinuousMove(carga)",
                    continuousBody(cmd, timeoutSec), auth) != null;
            ackAt = System.currentTimeMillis();
            if (!contOk) auth = !auth;
        }
        if (contOk) {
            ptzPreferred = auth ? "cont-auth" : "cont-noauth";
            long endAt = ackAt + durMs;
            DiagLog.log("PTZ carga ACK latencia=" + (ackAt - sentAt)
                    + "ms inicioGiro=" + ts(ackAt) + " fimPrevisto="
                    + ts(endAt) + " (" + durMs + "ms de giro)");
            if (cmd.cb != null) cmd.cb.onResult(true,
                    "Girando na velocidade maxima por "
                            + String.format(Locale.US, "%.1f", durMs / 1000f)
                            .replace('.', ',') + "s.");
            while (System.currentTimeMillis() < endAt && !ptzPending()) {
                long left = endAt - System.currentTimeMillis();
                try { Thread.sleep(Math.min(50, Math.max(1, left))); }
                catch (Exception ignored) {}
            }
            long stopSentAt = System.currentTimeMillis();
            String stopBody = "<tptz:Stop><tptz:ProfileToken>" + profileToken
                    + "</tptz:ProfileToken><tptz:PanTilt>true</tptz:PanTilt>"
                    + "<tptz:Zoom>true</tptz:Zoom></tptz:Stop>";
            String stopResp = ptzTry(cmd, "Stop(carga)", stopBody, auth);
            closePtzSocket();
            ptzSent++;
            DiagLog.log("PTZ carga fim giroReal=" + (stopSentAt - ackAt)
                    + "ms (alvo " + durMs + "ms) Stop enviado="
                    + ts(stopSentAt) + " resultado="
                    + (stopResp != null ? "OK" : "sem confirmacao")
                    + " total=" + (System.currentTimeMillis() - started)
                    + "ms");
            lastPtzOkState = "parado";
            return;
        }
        // Reserva: RelativeMove unico proporcional (so se o
        // ContinuousMove falhar nas duas auths).
        float frac = Math.min(1f, durMs / 3000f);
        long t0 = System.currentTimeMillis();
        String resp = null;
        try {
            resp = ptzSoapFast(ptzUrl, cmd.user, cmd.pass,
                    relativeBodyScaled(cmd, frac), false, true, 800);
        } catch (Exception e) {
            closePtzSocket();
            DiagLog.log("PTZ carga reserva RelativeMove sem resposta"
                    + " latencia=" + (System.currentTimeMillis() - t0)
                    + "ms: " + e);
        }
        if (resp != null && !resp.contains("Fault")) {
            ptzPreferred = "rel-auth";
            ptzSent++;
            DiagLog.log("PTZ carga reserva RelativeMove UNICO transPan="
                    + fmt(cmd.pan * frac * relPanMax) + " transTilt="
                    + fmt(cmd.tilt * frac * relTiltMax) + " http="
                    + httpStatusLine(resp) + " latencia="
                    + (System.currentTimeMillis() - t0) + "ms -> OK");
            lastPtzOkState = "movendo";
            if (cmd.cb != null) cmd.cb.onResult(true, "Girando.");
            return;
        }
        if (resp != null) closePtzSocket();
        lastPtzOkState = "erro";
        DiagLog.log("PTZ carga nenhum metodo respondeu (hold="
                + cmd.holdMs + "ms duracao=" + durMs + "ms)");
        if (cmd.cb != null) cmd.cb.onResult(false,
                "PTZ sem resposta da camera.");
    }

    private static String relativeBodyScaled(PtzCommand cmd, float frac) {
        return "<tptz:RelativeMove><tptz:ProfileToken>" + profileToken
                + "</tptz:ProfileToken><tptz:Translation>"
                + "<tt:PanTilt x=\"" + fmt(cmd.pan * frac * relPanMax)
                + "\" y=\"" + fmt(cmd.tilt * frac * relTiltMax) + "\""
                + spaceAttr(relPanTiltSpace) + "/>"
                + "<tt:Zoom x=\"" + fmt(cmd.zoom * frac * 0.5f * relZoomMax)
                + "\"" + spaceAttr(relZoomSpace) + "</tptz:Translation>"
                + "<tptz:Speed>"
                + "<tt:PanTilt x=\"" + fmt(speedPanMax) + "\" y=\""
                + fmt(speedTiltMax) + "\"" + spaceAttr(panTiltSpeedSpace) + "/>"
                + "<tt:Zoom x=\"" + fmt(speedZoomMax) + "\""
                + spaceAttr(zoomSpeedSpace) + "</tptz:Speed>"
                + "</tptz:RelativeMove>";
    }

    private static String relativeBody(PtzCommand cmd) {
        return "<tptz:RelativeMove><tptz:ProfileToken>" + profileToken
                + "</tptz:ProfileToken><tptz:Translation>"
                + "<tt:PanTilt x=\"" + fmt(cmd.pan * relPanMax)
                + "\" y=\"" + fmt(cmd.tilt * relTiltMax) + "\""
                + spaceAttr(relPanTiltSpace) + "/>"
                + "<tt:Zoom x=\"" + fmt(cmd.zoom * 0.5f * relZoomMax)
                + "\"" + spaceAttr(relZoomSpace) + "/></tptz:Translation>"
                + "<tptz:Speed>"
                + "<tt:PanTilt x=\"" + fmt(speedPanMax) + "\" y=\""
                + fmt(speedTiltMax) + "\"" + spaceAttr(panTiltSpeedSpace) + "/>"
                + "<tt:Zoom x=\"" + fmt(speedZoomMax) + "\""
                + spaceAttr(zoomSpeedSpace) + "/></tptz:Speed>"
                + "</tptz:RelativeMove>";
    }

    private static String fmt(float v) {
        return String.format(Locale.US, "%.2f", v);
    }

    public static void ptzPrewarm(String ip, int onvifPort, String user, String pass) {
        enqueuePtz(new PtzCommand(0, ip, onvifPort, user, pass, 0, 0, 0, null));
    }

    public static void ptzMove(String ip, int onvifPort, String user, String pass,
                               float pan, float tilt, float zoom, PtzCallback cb) {
        enqueuePtz(new PtzCommand(1, ip, onvifPort, user, pass, pan, tilt, zoom, cb));
    }

    // v0.96: apertou = comandos rapidos enquanto segura;
    // soltou = ptzRapidStop() e o loop manda Stop.
    public static void ptzRapidStart(String ip, int onvifPort, String user,
                                     String pass, float pan, float tilt,
                                     float zoom, PtzCallback cb) {
        ptzRapidHeld = true;
        ptzRapidDownAt = System.currentTimeMillis();
        enqueuePtz(new PtzCommand(4, ip, onvifPort, user, pass,
                pan, tilt, zoom, cb));
    }

    // v0.94: comando unico ao soltar, proporcional a carga.
    public static void ptzChargeMove(String ip, int onvifPort, String user,
                                     String pass, float pan, float tilt,
                                     float zoom, long holdMs,
                                     PtzCallback cb) {
        enqueuePtz(new PtzCommand(3, ip, onvifPort, user, pass,
                pan, tilt, zoom, holdMs, cb));
    }

    public static void ptzStop(String ip, int onvifPort, String user, String pass,
                               PtzCallback cb) {
        enqueuePtz(new PtzCommand(2, ip, onvifPort, user, pass, 0, 0, 0, cb));
    }

    private static void closePtzSocket() {
        try { if (ptzSocket != null) ptzSocket.close(); } catch (Exception ignored) {}
        ptzSocket = null; ptzIn = null; ptzOut = null; ptzSocketKey = "";
    }

    private static void openPtzSocket(String url) throws Exception {
        java.net.URL u = new java.net.URL(url);
        int port = u.getPort() < 0 ? 80 : u.getPort();
        String key = u.getHost() + ":" + port;
        if (ptzSocket != null && ptzSocket.isConnected() && !ptzSocket.isClosed()
                && key.equals(ptzSocketKey)) return;
        closePtzSocket();
        ptzSocket = new Socket();
        ptzSocket.setTcpNoDelay(true);
        ptzSocket.connect(new InetSocketAddress(u.getHost(), port), 700);
        ptzSocket.setSoTimeout(900);
        ptzIn = new BufferedInputStream(ptzSocket.getInputStream());
        ptzOut = ptzSocket.getOutputStream();
        ptzSocketKey = key;
    }

    // v0.52 PTZ rapido: velocidade maxima (1.0), timeout longo
    // (PT6S) e renovacao so a cada 4s na UI. Renovar a cada
    // 700ms reiniciava a rampa de aceleracao da camera e o
    // movimento nunca chegava na velocidade cheia. Conexao
    // keep-alive reusada durante o gesto; fecha apos Stop
    // (socket ocioso era morto pela camera entre gestos).
    private static String ptzSoapFast(String url, String user, String pass,
                                      String body, boolean closeAfter)
            throws Exception {
        return ptzSoapFast(url, user, pass, body, closeAfter, true, 900);
    }

    // auth=false: envelope SEM WS-Security e SEM Authorization
    // (camera-hack: ContinuousMove sem auth em fw38 GWIPC).
    private static String ptzSoapFast(String url, String user, String pass,
                                      String body, boolean closeAfter,
                                      boolean auth, int timeoutMs)
            throws Exception {
        openPtzSocket(url);
        if (ptzSocket != null) ptzSocket.setSoTimeout(timeoutMs);
        java.net.URL u = new java.net.URL(url);
        int port = u.getPort() < 0 ? 80 : u.getPort();
        byte[] payload = (auth ? soapEnvelope(user, pass, body)
                : soapEnvelopeMode(user, pass, body, 4)).getBytes("UTF-8");
        String path = u.getPath() == null || u.getPath().isEmpty() ? "/" : u.getPath();
        String head = "POST " + path + " HTTP/1.1\r\nHost: " + u.getHost() + ":" + port
                + "\r\nContent-Type: application/soap+xml; charset=utf-8"
                + "\r\nContent-Length: " + payload.length
                + (auth ? "\r\nAuthorization: Basic "
                        + android.util.Base64.encodeToString(
                                (user + ":" + pass).getBytes("UTF-8"),
                                android.util.Base64.NO_WRAP) : "")
                + "\r\nConnection: " + (closeAfter ? "close" : "keep-alive") + "\r\n\r\n";
        ptzOut.write(head.getBytes("UTF-8"));
        ptzOut.write(payload);
        ptzOut.flush();
        String resp = readHttpResponse(ptzIn);
        if (resp == null || resp.trim().isEmpty())
            throw new java.io.EOFException("resposta PTZ vazia");
        if (closeAfter) closePtzSocket();
        return resp;
    }

    // v0.41: um socket novo por comando PTZ, fechado no fim
    // (Connection: close). O keep-alive persistente morria entre
    // gestos e todo Stop seguinte caia em EOF, mesmo com retry,
    // porque a camera so aceita uma conexao ONVIF por vez.
    // Renovacao do gesto e a cada 700ms: handshake LAN e barato.
    private static String ptzSoapFresh(String url, String user, String pass,
                                       String body) throws Exception {
        closePtzSocket();
        java.net.URL u = new java.net.URL(url);
        int port = u.getPort() < 0 ? 80 : u.getPort();
        Socket s = new Socket();
        try {
            s.setTcpNoDelay(true);
            s.connect(new InetSocketAddress(u.getHost(), port), 900);
            s.setSoTimeout(1500);
            byte[] payload = soapEnvelope(user, pass, body).getBytes("UTF-8");
            String path = u.getPath() == null || u.getPath().isEmpty()
                    ? "/" : u.getPath();
            String head = "POST " + path + " HTTP/1.1\r\nHost: "
                    + u.getHost() + ":" + port
                    + "\r\nContent-Type: application/soap+xml; charset=utf-8"
                    + "\r\nContent-Length: " + payload.length
                    + "\r\nConnection: close\r\n\r\n";
            OutputStream out = s.getOutputStream();
            out.write(head.getBytes("UTF-8"));
            out.write(payload);
            out.flush();
            String resp = readHttpResponse(
                    new BufferedInputStream(s.getInputStream()));
            if (resp == null || resp.trim().isEmpty())
                throw new java.io.EOFException("resposta PTZ vazia");
            return resp;
        } finally {
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    private static String readHttpResponse(BufferedInputStream in) throws Exception {
        ByteArrayOutputStream header = new ByteArrayOutputStream();
        int matched = 0;
        int b;
        while ((b = in.read()) >= 0) {
            header.write(b);
            if ((matched == 0 || matched == 2) && b == '\r') matched++;
            else if ((matched == 1 || matched == 3) && b == '\n') matched++;
            else matched = b == '\r' ? 1 : 0;
            if (matched == 4) break;
            if (header.size() > 16384) throw new Exception("cabecalho HTTP grande demais");
        }
        if (header.size() == 0) throw new java.io.EOFException("conexao PTZ fechada");
        String head = new String(header.toByteArray(), "UTF-8");
        String lower = head.toLowerCase(Locale.US);
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        if (lower.contains("transfer-encoding: chunked")) {
            while (true) {
                String line = readLine(in);
                if (line == null) break;
                int size = Integer.parseInt(line.trim().split(";")[0], 16);
                if (size <= 0) {
                    // trailers ate linha vazia
                    String t;
                    while ((t = readLine(in)) != null && t.length() > 0) {}
                    break;
                }
                copyExact(in, body, size);
                readLine(in); // CRLF do chunk
            }
        } else {
            int len = -1;
            Matcher m = Pattern.compile("content-length:\\s*(\\d+)").matcher(lower);
            if (m.find()) len = Integer.parseInt(m.group(1));
            if (len >= 0) copyExact(in, body, len);
            else {
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) body.write(buf, 0, n);
                closePtzSocket();
            }
        }
        if (lower.contains("connection: close")) closePtzSocket();
        return head + new String(body.toByteArray(), "UTF-8");
    }

    private static String readLine(BufferedInputStream in) throws Exception {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int b;
        boolean any = false;
        while ((b = in.read()) >= 0) {
            any = true;
            if (b == '\n') break;
            if (b != '\r') line.write(b);
        }
        return any ? new String(line.toByteArray(), "UTF-8") : null;
    }

    private static void copyExact(BufferedInputStream in, ByteArrayOutputStream out,
                                  int count) throws Exception {
        byte[] buf = new byte[Math.min(4096, Math.max(1, count))];
        int left = count;
        while (left > 0) {
            int n = in.read(buf, 0, Math.min(buf.length, left));
            if (n < 0) throw new java.io.EOFException("resposta PTZ incompleta");
            out.write(buf, 0, n);
            left -= n;
        }
    }

    private static synchronized void ensureProfile(String ip, int port, String user, String pass)
            throws Exception {
        String deviceUrl = "http://" + ip + ":" + port + "/onvif/device_service";
        String key = ip + ":" + port;
        if (profileToken != null && ptzUrl != null && key.equals(ptzCacheKey)) return;
        ptzCacheKey = key;
        profileToken = null;
        // Capacidades: acha o endereco do servico PTZ (ou usa padrao).
        ptzUrl = "http://" + ip + ":" + port + "/onvif/ptz_service";
        try {
            String caps = soap(deviceUrl, user, pass,
                    "<tds:GetCapabilities><tds:Category>All</tds:Category></tds:GetCapabilities>", 700);
            Matcher m = Pattern.compile("(?s)<[^>]*PTZ[^>]*>.*?<[^>]*XAddr[^>]*>([^<]+)<")
                    .matcher(caps);
            if (m.find()) ptzUrl = m.group(1).trim();
        } catch (Exception ignored) {}
        String mediaUrl = "http://" + ip + ":" + port + "/onvif/media_service";
        String profiles = soap(mediaUrl, user, pass, "<trt:GetProfiles/>");
        DiagLog.log("PTZ GetProfiles " + ip + ": " + CamRecorder.summarizeOnvif(profiles));
        // Prefere o perfil que declara PTZConfiguration; o primeiro token
        // pode ser de um perfil sem PTZ (a camera ignora/recusa o comando).
        Matcher blocks = Pattern.compile(
                "(?s)<[^>]*Profiles[^>]*token=\"([^\"]+)\"[^>]*>(.*?)</[^>]*Profiles>")
                .matcher(profiles);
        String first = null;
        while (blocks.find()) {
            if (first == null) first = blocks.group(1);
            if (blocks.group(2).contains("PTZConfiguration")) {
                profileToken = blocks.group(1);
                break;
            }
        }
        if (profileToken == null) {
            Matcher pm = Pattern.compile("token=\"([^\"]+)\"").matcher(profiles);
            if (pm.find()) profileToken = pm.group(1);
            else if (first != null) profileToken = first;
        }
        if (profileToken == null)
            throw new Exception("perfil ONVIF nao encontrado (PTZ indisponivel?)");
        // Token da PTZConfiguration do perfil escolhido.
        String ptzCfgToken = null;
        Matcher blocks2 = Pattern.compile(
                "(?s)<[^>]*Profiles[^>]*token=\"([^\"]+)\"[^>]*>(.*?)</[^>]*Profiles>")
                .matcher(profiles);
        while (blocks2.find()) {
            if (!profileToken.equals(blocks2.group(1))) continue;
            Matcher cm = Pattern.compile(
                    "PTZConfiguration[^>]*token=\"([^\"]+)\"")
                    .matcher(blocks2.group(2));
            if (cm.find()) ptzCfgToken = cm.group(1);
        }
        relativeUnsupported = false;
        queryPtzOptions(user, pass, ptzCfgToken);
        DiagLog.log("PTZ perfil=" + profileToken + " url=" + ptzUrl
                + " cfg=" + ptzCfgToken
                + " velMax pan=" + fmt(contPanMax) + " tilt=" + fmt(contTiltMax)
                + " zoom=" + fmt(contZoomMax)
                + " relMax pan=" + fmt(relPanMax) + " tilt=" + fmt(relTiltMax)
                + " speedMax pan=" + fmt(speedPanMax)
                + " contSpace=" + contPanTiltSpace);
    }

    // GetConfigurationOptions: espacos e limites reais de
    // velocidade/translacao. Best-effort: sem resposta, generico.
    private static void queryPtzOptions(String user, String pass,
                                        String cfgToken) {
        contPanMax = contTiltMax = contZoomMax = 1f;
        relPanMax = relTiltMax = relZoomMax = 1f;
        speedPanMax = speedTiltMax = speedZoomMax = 1f;
        contPanTiltSpace = "http://www.onvif.org/ver10/tptz/PanTiltSpaces/VelocityGenericSpace";
        contZoomSpace = "http://www.onvif.org/ver10/tptz/ZoomSpaces/VelocityGenericSpace";
        relPanTiltSpace = "http://www.onvif.org/ver10/tptz/PanTiltSpaces/TranslationGenericSpace";
        relZoomSpace = "http://www.onvif.org/ver10/tptz/ZoomSpaces/TranslationGenericSpace";
        panTiltSpeedSpace = ""; zoomSpeedSpace = "";
        if (cfgToken == null) {
            DiagLog.log("PTZ GetConfigurationOptions: sem token de "
                    + "configuracao; usando espacos genericos.");
            return;
        }
        try {
            String resp = soap(ptzUrl, user, pass,
                    "<tptz:GetConfigurationOptions>"
                    + "<tptz:ConfigurationToken>" + escape(cfgToken)
                    + "</tptz:ConfigurationToken>"
                    + "</tptz:GetConfigurationOptions>", 700);
            if (resp.contains("Fault")) {
                DiagLog.log("PTZ GetConfigurationOptions recusado; "
                        + "usando espacos genericos.");
                return;
            }
            String[] cpt = spaceBlock(resp, "ContinuousPanTiltVelocitySpace");
            if (cpt != null) {
                contPanTiltSpace = cpt[0];
                contPanMax = rangeMax(cpt[1], "XRange", 1f);
                contTiltMax = rangeMax(cpt[1], "YRange", 1f);
            }
            String[] cz = spaceBlock(resp, "ContinuousZoomVelocitySpace");
            if (cz != null) {
                contZoomSpace = cz[0];
                contZoomMax = rangeMax(cz[1], "XRange", 1f);
            }
            String[] rpt = spaceBlock(resp, "RelativePanTiltTranslationSpace");
            if (rpt != null) {
                relPanTiltSpace = rpt[0];
                relPanMax = rangeMax(rpt[1], "XRange", 1f);
                relTiltMax = rangeMax(rpt[1], "YRange", 1f);
            }
            String[] rz = spaceBlock(resp, "RelativeZoomTranslationSpace");
            if (rz != null) {
                relZoomSpace = rz[0];
                relZoomMax = rangeMax(rz[1], "XRange", 1f);
            }
            String[] spt = spaceBlock(resp, "PanTiltSpeedSpace");
            if (spt != null) {
                panTiltSpeedSpace = spt[0];
                speedPanMax = rangeMax(spt[1], "XRange", 1f);
                speedTiltMax = rangeMax(spt[1], "YRange", 1f);
            }
            String[] sz = spaceBlock(resp, "ZoomSpeedSpace");
            if (sz != null) {
                zoomSpeedSpace = sz[0];
                speedZoomMax = rangeMax(sz[1], "XRange", 1f);
            }
            DiagLog.log("PTZ opcoes: " + CamRecorder.summarizeOnvif(resp));
        } catch (Exception e) {
            DiagLog.log("PTZ GetConfigurationOptions indisponivel ("
                    + e.getMessage() + "); usando espacos genericos.");
        }
    }

    private static String[] spaceBlock(String xml, String name) {
        Matcher m = Pattern.compile("(?s)<[^>]*" + name + "[^>]*>(.*?)</[^>]*"
                + name + ">").matcher(xml);
        if (!m.find()) return null;
        String inner = m.group(1);
        Matcher uri = Pattern.compile("(?s)<[^>]*URI[^>]*>([^<]+)<").matcher(inner);
        if (!uri.find()) return null;
        return new String[]{uri.group(1).trim(), inner};
    }

    private static float rangeMax(String inner, String range, float def) {
        Matcher m = Pattern.compile("(?s)<[^>]*" + range + "[^>]*>(.*?)</[^>]*"
                + range + ">").matcher(inner);
        if (!m.find()) return def;
        Matcher mx = Pattern.compile("(?s)<[^>]*Max[^>]*>([^<]+)<")
                .matcher(m.group(1));
        if (!mx.find()) return def;
        try {
            float v = Math.abs(Float.parseFloat(mx.group(1).trim()));
            return v > 0 ? v : def;
        } catch (Exception e) { return def; }
    }

    // v0.35: pede quadro-chave (SetSynchronizationPoint) em todos
    // os perfis de midia. Camera 4: substream H.264 sem IDR por
    // 85+ quadros; algumas firmwares so mandam IDR sob pedido.
    // Best-effort em thread propria: fault/erro so vai para o log,
    // nunca trava o ao vivo (o fallback para o principal cobre).
    public static void requestKeyframe(final String ip, final int port,
                                       final String user, final String pass,
                                       final String label) {
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    String mediaUrl = "http://" + ip + ":" + port
                            + "/onvif/media_service";
                    String profiles = soap(mediaUrl, user, pass,
                            "<trt:GetProfiles/>");
                    java.util.Set<String> tokens =
                            new java.util.LinkedHashSet<String>();
                    Matcher m = Pattern.compile(
                            "<[^>]*Profiles[^>]*token=\"([^\"]+)\"")
                            .matcher(profiles);
                    while (m.find()) tokens.add(m.group(1));
                    if (tokens.isEmpty()) {
                        DiagLog.log(label + " ONVIF SetSynchronizationPoint: "
                                + "nenhum perfil de midia encontrado.");
                        return;
                    }
                    for (String token : tokens) {
                        try {
                            String resp = soap(mediaUrl, user, pass,
                                    "<trt:SetSynchronizationPoint>"
                                    + "<trt:ProfileToken>" + escape(token)
                                    + "</trt:ProfileToken>"
                                    + "</trt:SetSynchronizationPoint>");
                            boolean fault = resp.contains("Fault");
                            DiagLog.log(label
                                    + " ONVIF SetSynchronizationPoint perfil="
                                    + token + (fault
                                            ? " recusado (fault)"
                                            : " aceito"));
                        } catch (Exception e) {
                            DiagLog.log(label
                                    + " ONVIF SetSynchronizationPoint perfil="
                                    + token + " erro: " + e.getMessage());
                        }
                    }
                } catch (Exception e) {
                    DiagLog.log(label + " ONVIF SetSynchronizationPoint "
                            + "indisponivel: " + e.getMessage());
                }
            }
        }).start();
    }

    public interface LightCallback {
        void onResult(boolean ok, String detail);
    }

    // v0.86: sonda de luz LED. Na v0.85 o SetImagingSettings
    // IrCutFilter=OFF voltou "sem resposta" e o LED branco da
    // Yoosee nao acendeu: resposta vazia NAO e confirmacao.
    // Agora: descobre os servicos reais (GetServices/GetCapabilities
    // -> XAddr de Imaging/DeviceIO/PTZ), le opcoes (GetOptions,
    // GetRelayOutputs, nos PTZ/auxiliares) com log detalhado e tenta
    // os candidatos plausiveis em ordem, parando no primeiro com
    // resposta SOAP de verdade (sem Fault). Sem confirmacao, o
    // estado visual nao muda e o toast diz isso com honestidade.
    private static final java.util.Map<String, String[]> lightSvcCache =
            new java.util.HashMap<String, String[]>();

    private static class Probe {
        String resp = "";
        boolean confirmed = false;
        boolean fault = false;
    }

    private static Probe probe(String url, String user, String pass,
                               String label, String body, int timeoutMs) {
        // v0.87: servicos que ficam mudos (Imaging/DeviceIO/PTZ)
        // sao tentados com cada variante de autenticacao ate uma
        // responder de verdade; servico que ja responde na primeira
        // nao gera tentativas extras.
        String[] authNames = {"wsse-digest", "wsse-texto",
                "wsse-digest+http-basic", "http-digest",
                "http-basic-sem-wsse"};
        Probe last = new Probe();
        for (int mode = 0; mode < authNames.length; mode++) {
            Probe pr = new Probe();
            try {
                pr.resp = soapAuth(url, user, pass, body, timeoutMs, mode);
                pr.fault = pr.resp.contains("Fault");
                pr.confirmed = !pr.fault && pr.resp.trim().length() > 0
                        && pr.resp.contains("Response");
                DiagLog.log("Luz LED sonda " + label + " auth="
                        + authNames[mode] + " http=" + httpStatusLine(pr.resp)
                        + " -> " + (pr.confirmed ? "CONFIRMADO"
                           : pr.fault ? "Fault" : "sem resposta")
                        + " :: " + CamRecorder.summarizeOnvif(pr.resp));
            } catch (Exception e) {
                DiagLog.log("Luz LED sonda " + label + " auth="
                        + authNames[mode] + " -> erro: " + e.getMessage());
            }
            last = pr;
            if (pr.confirmed || pr.fault) return pr;
            // Resposta HTTP nao-401 sem corpo SOAP: auth nao e o
            // problema; nao adianta variar.
            String status = httpStatusLine(pr.resp);
            if (status.startsWith("HTTP/") && !status.contains("401")
                    && pr.resp.trim().length() > 0) return pr;
        }
        return last;
    }

    private static String xaddrFor(String servicesXml, String nsPart) {
        // <tds:Service><tds:Namespace>...imaging...</tds:Namespace>
        // <tds:XAddr>http://ip:porta/caminho</tds:XAddr></tds:Service>
        Matcher m = Pattern.compile("(?s)<[^>]*Service[^>]*>(.*?)</[^>]*Service>")
                .matcher(servicesXml);
        while (m.find()) {
            String block = m.group(1);
            if (block.toLowerCase(Locale.US).contains(nsPart)) {
                Matcher x = Pattern.compile("(?s)<[^>]*XAddr[^>]*>([^<]+)<")
                        .matcher(block);
                if (x.find()) return x.group(1).trim();
            }
        }
        return null;
    }


    // v0.88: comando proprietario RTSP (OPTIONS anuncia
    // USER_CMD_SET). Sem documentacao publica GWIPC/Yoosee:
    // sonda variantes Content-type plausiveis, log por tentativa.
    private static String rtspCmd(String ip, String method, String contentType,
                                  String user, String pass) throws Exception {
        String resp = rtspCmdOnce(ip, method, contentType, "");
        String first = resp == null ? "" : resp.split("\r?\n")[0];
        if (first.contains("401")) {
            String challenge = headerVal(resp, "WWW-Authenticate");
            String realm = challengeVal(challenge, "realm");
            String nonce = challengeVal(challenge, "nonce");
            String uri = "rtsp://" + ip + "/onvif1";
            String ha1 = md5hex(user + ":" + realm + ":" + pass);
            String ha2 = md5hex(method + ":" + uri);
            String response = md5hex(ha1 + ":" + nonce + ":" + ha2);
            String auth = "Digest username=\"" + user + "\", realm=\""
                    + realm + "\", nonce=\"" + nonce + "\", uri=\""
                    + uri + "\", response=\"" + response + "\"";
            resp = rtspCmdOnce(ip, method, contentType, auth);
        }
        return resp;
    }
    private static String rtspCmdOnce(String ip, String method,
            String contentType, String authorization) throws Exception {
        Socket s = new Socket();
        try {
            s.setTcpNoDelay(true);
            s.connect(new InetSocketAddress(ip, 554), 700);
            s.setSoTimeout(500);
            String req = method + " rtsp://" + ip + "/onvif1 RTSP/1.0\n"
                    + "CSeq: 1\nAccept: application/sdp\n"
                    + (authorization.isEmpty() ? ""
                            : "Authorization: " + authorization + "\n")
                    + "Content-type: " + contentType + "\n\n";
            OutputStream out = s.getOutputStream();
            out.write(req.getBytes("UTF-8")); out.flush();
            BufferedReader br = new BufferedReader(new InputStreamReader(
                    s.getInputStream(), Charset.forName("UTF-8")));
            StringBuilder sb = new StringBuilder();
            try {
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line).append("\n");
                    if (line.isEmpty() || sb.length() > 4096) break;
                }
            } catch (java.net.SocketTimeoutException ignored) {}
            return sb.toString();
        } finally { try { s.close(); } catch (Exception ignored) {} }
    }
    private static boolean rtspLight(String ip, String user, String pass,
                                     boolean on) {
        String v = on ? "ON" : "OFF";
        String[][] variants = {
            {"SET_PARAMETER", "lightCmd:" + v},
            {"USER_CMD_SET", "lightCmd:" + v},
            {"SET_PARAMETER", "ledCmd:" + v},
            {"USER_CMD_SET", "ledCmd:" + v},
            {"SET_PARAMETER", "lampCmd:" + v},
            {"SET_PARAMETER", "whiteLightCmd:" + v},
            {"SET_PARAMETER", "irCmd:" + v},
            {"USER_CMD_SET", "ptzCmd:LIGHT_" + v},
            {"SET_PARAMETER", "ptzCmd:LIGHT_" + v},
        };
        boolean any200 = false;
        for (String[] va : variants) {
            try {
                String resp = rtspCmd(ip, va[0], va[1], user, pass);
                String first = resp == null || resp.isEmpty()
                        ? "(sem resposta)" : resp.split("\r?\n")[0];
                DiagLog.log("Luz LED RTSP " + va[0] + " Content-type: "
                        + va[1] + " -> " + first);
                if (first.contains("200")) any200 = true;
            } catch (Exception e) {
                DiagLog.log("Luz LED RTSP " + va[0] + " " + va[1]
                        + " erro: " + e.getMessage());
            }
            try { Thread.sleep(700); } catch (Exception ignored) {}
        }
        return any200;
    }

    public static void setLight(final String ip, final int port,
                                final String user, final String pass,
                                final boolean on,
                                final LightCallback cb) {
        // v0.92: UMA tentativa curta por toque. A sonda antiga
        // (descoberta + 5 variantes de auth x ~12 comandos)
        // martelava a camera ate ela cair da rede e nunca
        // confirmou nada nestas GWIPC (Imaging mudo). Agora:
        // um unico SetImagingSettings IrCutFilter (OFF p/ ligar,
        // AUTO p/ desligar) no servico em cache ou no padrao,
        // timeout 1.5s, sem loop. Sem confirmacao SOAP de
        // verdade, estado nao muda e o toast diz isso.
        new Thread(new Runnable() {
            @Override public void run() {
                String detail = "sem confirmacao da camera";
                boolean ok = false;
                try {
                    String base = "http://" + ip + ":" + port;
                    String[] svc = lightSvcCache.get(ip + ":" + port);
                    String imagingUrl = svc != null ? svc[0]
                            : base + "/onvif/imaging_service";
                    String vsToken = svc != null && svc[4] != null
                            ? svc[4] : "VideoSourceToken";
                    String mode = on ? "OFF" : "AUTO";
                    String body = "<timg:SetImagingSettings>"
                            + "<timg:VideoSourceToken>" + escape(vsToken)
                            + "</timg:VideoSourceToken>"
                            + "<timg:ImagingSettings>"
                            + "<tt:IrCutFilter>" + mode + "</tt:IrCutFilter>"
                            + "</timg:ImagingSettings>"
                            + "<timg:ForcePersistence>false"
                            + "</timg:ForcePersistence>"
                            + "</timg:SetImagingSettings>";
                    String resp = soapAuth(imagingUrl, user, pass, body,
                            1500, 0);
                    boolean fault = resp.contains("Fault");
                    ok = !fault && resp.trim().length() > 0
                            && resp.contains("Response");
                    detail = ok ? "IrCutFilter=" + mode
                            + " confirmado pela camera"
                            : "sem confirmacao da camera";
                    DiagLog.log("Luz LED tentativa unica IrCutFilter="
                            + mode + " em " + ip + " http="
                            + httpStatusLine(resp) + " -> "
                            + (ok ? "CONFIRMADO"
                               : fault ? "Fault" : "sem resposta")
                            + " (uma tentativa so, sem sonda)");
                } catch (Exception e) {
                    detail = "sem confirmacao (" + e.getMessage() + ")";
                    DiagLog.log("Luz LED tentativa unica em " + ip
                            + " falhou: " + e.getMessage()
                            + " (uma tentativa so, sem sonda)");
                }
                if (cb != null) cb.onResult(ok, detail);
            }
        }, "nvcat-light").start();
    }

    // v0.87: hipotese de autenticacao. GetServices/GetProfiles/
    // GetVideoSources respondem, mas Imaging/DeviceIO/PTZ ficam
    // mudos: esses servicos podem exigir WS-Security bem formado
    // (prefixos wsse/wsu) ou HTTP Basic/Digest e descartar o resto.
    // Modos: 0=digest wsse, 1=PasswordText, 2=digest+HTTP Basic,
    // 3=HTTP Digest (desafio 401), 4=sem seguranca+HTTP Basic.
    static String soapEnvelope(String user, String pass, String body) throws Exception {
        return soapEnvelopeMode(user, pass, body, 0);
    }
    static String soapEnvelopeMode(String user, String pass, String body,
                                   int mode) throws Exception {
        String created = utcNow();
        byte[] nonce = new byte[16];
        new java.security.SecureRandom().nextBytes(nonce);
        MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
        sha1.update(nonce);
        sha1.update(created.getBytes("UTF-8"));
        sha1.update(pass.getBytes("UTF-8"));
        String digest = android.util.Base64.encodeToString(sha1.digest(),
                android.util.Base64.NO_WRAP);
        String nonceB64 = android.util.Base64.encodeToString(nonce,
                android.util.Base64.NO_WRAP);
        String security;
        if (mode == 4) {
            security = "";
        } else if (mode == 1) {
            security = "<s:Header><wsse:Security s:mustUnderstand=\"1\">"
                + "<wsse:UsernameToken><wsse:Username>" + escape(user)
                + "</wsse:Username>"
                + "<wsse:Password Type=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-username-token-profile-1.0#PasswordText\">"
                + escape(pass) + "</wsse:Password>"
                + "</wsse:UsernameToken></wsse:Security></s:Header>";
        } else {
            security = "<s:Header><wsse:Security s:mustUnderstand=\"1\">"
                + "<wsse:UsernameToken><wsse:Username>" + escape(user)
                + "</wsse:Username>"
                + "<wsse:Password Type=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-username-token-profile-1.0#PasswordDigest\">"
                + digest + "</wsse:Password>"
                + "<wsse:Nonce EncodingType=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-soap-message-security-1.0#Base64Binary\">"
                + nonceB64 + "</wsse:Nonce>"
                + "<wsu:Created>" + created + "</wsu:Created>"
                + "</wsse:UsernameToken></wsse:Security></s:Header>";
        }
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<s:Envelope xmlns:s=\"http://www.w3.org/2003/05/soap-envelope\""
                + " xmlns:tds=\"http://www.onvif.org/ver10/device/wsdl\""
                + " xmlns:trt=\"http://www.onvif.org/ver10/media/wsdl\""
                + " xmlns:tptz=\"http://www.onvif.org/ver20/ptz/wsdl\""
                + " xmlns:tt=\"http://www.onvif.org/ver10/schema\""
                + " xmlns:timg=\"http://www.onvif.org/ver20/imaging/wsdl\""
                + " xmlns:tmd=\"http://www.onvif.org/ver10/deviceIO/wsdl\""
                + " xmlns:wsse=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd\""
                + " xmlns:wsu=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-utility-1.0.xsd\">"
                + security + "<s:Body>" + body + "</s:Body></s:Envelope>";
    }

    static String soap(String url, String user, String pass, String body) throws Exception {
        return soap(url, user, pass, body, 1100);
    }

    static String soap(String url, String user, String pass, String body,
                       int timeoutMs) throws Exception {
        return soapAuth(url, user, pass, body, timeoutMs, 0);
    }

    private static String md5hex(String v) throws Exception {
        byte[] d = MessageDigest.getInstance("MD5").digest(v.getBytes("UTF-8"));
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format(Locale.US, "%02x", b & 0xff));
        return sb.toString();
    }
    private static String headerVal(String resp, String name) {
        Matcher m = Pattern.compile("(?im)^" + name + ":\\s*(.+)$").matcher(resp);
        return m.find() ? m.group(1).trim() : "";
    }
    private static String challengeVal(String challenge, String key) {
        Matcher m = Pattern.compile(key + "=\"([^\"]*)\"").matcher(challenge);
        return m.find() ? m.group(1) : "";
    }
    static String httpStatusLine(String resp) {
        if (resp == null || resp.trim().isEmpty()) return "sem resposta HTTP";
        return resp.split("\r?\n")[0].trim();
    }

    static String soapAuth(String url, String user, String pass, String body,
                           int timeoutMs, int mode) throws Exception {
        String resp = soapOnce(url, user, pass, body, timeoutMs, mode, "");
        if (mode == 3 && httpStatusLine(resp).contains("401")) {
            String challenge = headerVal(resp, "WWW-Authenticate");
            String realm = challengeVal(challenge, "realm");
            String nonce = challengeVal(challenge, "nonce");
            String qop = challengeVal(challenge, "qop");
            java.net.URL u = new java.net.URL(url);
            String uri = u.getPath();
            String ha1 = md5hex(user + ":" + realm + ":" + pass);
            String ha2 = md5hex("POST:" + uri);
            String cnonce = Long.toHexString(System.nanoTime());
            String response;
            String auth;
            if (qop.contains("auth")) {
                response = md5hex(ha1 + ":" + nonce + ":00000001:" + cnonce
                        + ":auth:" + ha2);
                auth = "Digest username=\"" + user + "\", realm=\"" + realm
                        + "\", nonce=\"" + nonce + "\", uri=\"" + uri
                        + "\", qop=auth, nc=00000001, cnonce=\"" + cnonce
                        + "\", response=\"" + response + "\"";
            } else {
                response = md5hex(ha1 + ":" + nonce + ":" + ha2);
                auth = "Digest username=\"" + user + "\", realm=\"" + realm
                        + "\", nonce=\"" + nonce + "\", uri=\"" + uri
                        + "\", response=\"" + response + "\"";
            }
            DiagLog.log("SOAP auth HTTP Digest: desafio 401 realm=" + realm
                    + " qop=" + qop + "; repetindo autenticado.");
            resp = soapOnce(url, user, pass, body, timeoutMs, 0, auth);
        }
        return resp;
    }

    private static String soapOnce(String url, String user, String pass,
                                   String body, int timeoutMs, int mode,
                                   String authorization) throws Exception {
        String env = soapEnvelopeMode(user, pass, body, mode == 3 ? 0 : mode);
        java.net.URL u = new java.net.URL(url);
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(u.getHost(),
                    u.getPort() < 0 ? 80 : u.getPort()), 900);
            s.setSoTimeout(timeoutMs);
            byte[] payload = env.getBytes("UTF-8");
            OutputStream out = s.getOutputStream();
            StringBuilder head = new StringBuilder();
            head.append("POST ").append(u.getPath()).append(" HTTP/1.1\r\n")
                .append("Host: ").append(u.getHost()).append(":")
                .append(u.getPort() < 0 ? 80 : u.getPort()).append("\r\n")
                .append("Content-Type: application/soap+xml; charset=utf-8\r\n")
                .append("Content-Length: ").append(payload.length).append("\r\n");
            if (!authorization.isEmpty())
                head.append("Authorization: ").append(authorization).append("\r\n");
            else if (mode == 2 || mode == 4)
                head.append("Authorization: Basic ")
                    .append(android.util.Base64.encodeToString(
                            (user + ":" + pass).getBytes("UTF-8"),
                            android.util.Base64.NO_WRAP)).append("\r\n");
            head.append("Connection: close\r\n\r\n");
            out.write(head.toString().getBytes("UTF-8"));
            out.write(payload);
            out.flush();
            BufferedReader br = new BufferedReader(
                    new InputStreamReader(s.getInputStream(),
                            Charset.forName("UTF-8")));
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[4096];
            int n;
            try {
                while ((n = br.read(buf)) > 0) sb.append(buf, 0, n);
            } catch (java.net.SocketTimeoutException e) {
                if (sb.length() == 0) throw e;
            }
            return sb.toString();
        } finally {
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    private static String utcNow() {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date());
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
