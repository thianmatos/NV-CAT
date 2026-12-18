package com.christian.nvcat;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.util.Base64;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

// v1.12-teste: site local (fase 1 do site companheiro aprovado
// pelo Christian). O proprio app serve, so na rede de casa, uma
// pagina de reproducao das gravacoes LOCAIS com a timeline do
// dia. Separacao dura: login local = somente segmentos guardados
// neste aparelho; este servidor NUNCA acessa nuvem/Drive (quem
// fala com o Drive e o DriveStorage, p/ presenca/manifesto).
//
// SOB DEMANDA (ajuste do Christian): o servidor so liga quando
// o site principal (login Google) pede -- o site grava
// request-local.json no Drive, o DriveStorage confere a cada
// ~1 min e chama activateRemote() aqui. Desliga sozinho apos
// 30 min sem acesso local (teto absoluto de 2 h por ativacao).
// O interruptor manual nos Ajustes continua como override/teste
// (sem expiracao). Ativacao pelo site vem ligada por padrao,
// mas so funciona com Drive conectado + senha definida; sem
// senha, nao liga e a presenca avisa needsPassword.
// Ouvindo na porta 8765: GET / (pagina), POST /api/login (senha ->
// cookie de sessao + token), GET /api/manifest (JSON dos
// segmentos locais), GET /api/segment/<id> (streaming com HTTP
// Range), POST /api/logout, GET /api/ping. Id opaco (hash do
// caminho): nada de caminho arbitrario nem traversal -- so
// arquivo de segmento sob as raizes de gravacao conhecidas.
// Senha guardada so como hash com sal (nunca logada); sessao
// expira em 12h; tentativas de login limitadas por IP.
public final class LocalSiteServer {
    private LocalSiteServer() {}

    public static final int PORT = 8765;
    private static final String PREFS = "nvcat";
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final long SESSION_MS = 12L * 60L * 60L * 1000L;
    private static final int MAX_FAILS = 5;
    private static final long LOCK_MS = 60000L;
    // Janela da ativacao sob demanda: 30 min sem acesso local
    // desliga; teto absoluto de 2 h por pedido do site.
    public static final long IDLE_STOP_MS = 30L * 60L * 1000L;
    public static final long MAX_REMOTE_MS = 2L * 60L * 60L * 1000L;

    private static volatile Context appCtx = null;
    private static volatile ServerSocket serverSocket = null;
    private static volatile boolean running = false;
    private static volatile String lastError = "";
    // Modo da ligacao atual: "off", "manual" (override nos
    // Ajustes, sem expiracao) ou "remote" (pedido do site, com
    // janela). Tempos em epoch ms; expiresAt so vale no remote.
    private static volatile String mode = "off";
    private static volatile long activatedAtMs = 0;
    private static volatile long lastAccessMs = 0;
    private static volatile long expiresAtMs = 0;
    private static volatile String activatedNonce = "";
    // Pedido do site que chegou sem senha definida: se a senha
    // for criada logo em seguida (pedido ainda fresco), ativa.
    private static volatile String pendingNonce = "";
    private static volatile long pendingRequestedAtMs = 0;
    private static final Semaphore WORKERS = new Semaphore(12);
    // token -> expira em (epoch ms)
    private static final Map<String, Long> SESSIONS =
            new ConcurrentHashMap<String, Long>();
    // ip -> {falhas, bloqueadoAteMs}
    private static final Map<String, long[]> ATTEMPTS =
            new ConcurrentHashMap<String, long[]>();
    // id -> segmento (reconstruido a cada varredura)
    private static volatile Map<String, Seg> byId =
            new HashMap<String, Seg>();
    // caminho|tamanho|mtime -> codec (evita reler cabecalho)
    private static final Map<String, String> CODEC_CACHE =
            new ConcurrentHashMap<String, String>();

    static class Seg {
        String id;
        int channel; // 0-based, como no app
        String camName = "";
        File file;
        Uri uri; // entrada MediaStore da pasta publica, se houver
        long size;
        long modifiedMs;
        long startMs;
        long endMs;
        String codec = "";
    }

    // ---------- configuracao / ciclo de vida ----------
    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // Interruptor MANUAL (override/teste), desligado por padrao.
    public static boolean enabled(Context ctx) {
        return prefs(ctx).getBoolean("local_site_enabled", false);
    }

    // Permitir ativacao pelo site: LIGADO por padrao, mas so
    // tem efeito com Drive conectado + senha definida.
    public static boolean remoteEnabled(Context ctx) {
        return prefs(ctx).getBoolean("local_site_remote_enabled", true);
    }

    public static String mode() { return running ? mode : "off"; }
    public static long expiresAtMs() {
        return "remote".equals(mode()) ? expiresAtMs : 0;
    }
    public static long lastAccessMs() { return lastAccessMs; }
    public static String activatedNonce() { return activatedNonce; }

    public static boolean hasPassword(Context ctx) {
        return !prefs(ctx).getString("local_site_pass_hash", "").isEmpty();
    }

    public static boolean running() { return running; }
    public static String lastError() { return lastError; }

    public static String ip(Context ctx) {
        try { return Onvif.localIp(ctx); } catch (Exception e) { return ""; }
    }

    public static String localUrl(Context ctx) {
        String ip = ip(ctx);
        return ip == null || ip.isEmpty() ? "" : "http://" + ip + ":" + PORT + "/";
    }

    public static void setEnabled(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean("local_site_enabled", on).apply();
        DiagLog.log("Site local: manual "
                + (on ? "ligado" : "desligado") + " nos Ajustes.");
        if (!on && running && "remote".equals(mode)) {
            // Override do usuario: desligar na mao mata tambem a
            // janela aberta pelo site.
            synchronized (LocalSiteServer.class) { stopLocked(); }
            DiagLog.log("Site local: janela do site encerrada "
                    + "pelo desligamento manual.");
        }
        sync(ctx);
        DriveStorage.schedulePresence(ctx, true);
    }

    public static void setRemoteEnabled(Context ctx, boolean on) {
        prefs(ctx).edit()
                .putBoolean("local_site_remote_enabled", on).apply();
        DiagLog.log("Site local: ativacao pelo site "
                + (on ? "permitida" : "bloqueada") + " nos Ajustes.");
        if (!on && running && "remote".equals(mode)
                && !enabled(ctx)) {
            synchronized (LocalSiteServer.class) { stopLocked(); }
            DiagLog.log("Site local: janela do site encerrada "
                    + "(ativacao bloqueada nos Ajustes).");
        }
        sync(ctx);
        DriveStorage.schedulePresence(ctx, true);
    }

    // Guarda so hash com sal (SHA-256 iterado). A senha em si
    // nunca e salva nem logada. Trocar a senha derruba as
    // sessoes abertas no navegador.
    public static void setPassword(Context ctx, String password) {
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        String hash = hashPassword(password, salt);
        prefs(ctx).edit()
                .putString("local_site_pass_salt",
                        Base64.encodeToString(salt, Base64.NO_WRAP))
                .putString("local_site_pass_hash", hash)
                .apply();
        SESSIONS.clear();
        DiagLog.log("Site local: senha definida/alterada "
                + "(sessoes do navegador encerradas).");
        // Pedido do site esperando senha e ainda fresco: ativa
        // agora, sem o site precisar pedir de novo.
        if (remoteEnabled(ctx) && !pendingNonce.isEmpty()
                && System.currentTimeMillis() - pendingRequestedAtMs
                        < 5L * 60L * 1000L) {
            String nonce = pendingNonce;
            pendingNonce = "";
            activateRemote(ctx, nonce);
        }
        sync(ctx);
        DriveStorage.schedulePresence(ctx, true);
    }

    private static String hashPassword(String password, byte[] salt) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            sha.update(salt);
            byte[] h = sha.digest(password.getBytes(UTF8));
            for (int i = 0; i < 60000; i++) {
                sha.reset();
                sha.update(h);
                h = sha.digest(salt);
            }
            return Base64.encodeToString(h, Base64.NO_WRAP);
        } catch (Exception e) {
            return "";
        }
    }

    private static boolean checkPassword(Context ctx, String password) {
        if (password == null) return false;
        String stored = prefs(ctx).getString("local_site_pass_hash", "");
        String saltB64 = prefs(ctx).getString("local_site_pass_salt", "");
        if (stored.isEmpty() || saltB64.isEmpty()) return false;
        try {
            byte[] salt = Base64.decode(saltB64, Base64.NO_WRAP);
            String got = hashPassword(password, salt);
            return MessageDigest.isEqual(
                    got.getBytes(UTF8), stored.getBytes(UTF8));
        } catch (Exception e) {
            return false;
        }
    }

    // Idempotente: abertura do app, servico de gravacao, Ajustes.
    // Manual ligado + senha = ouve sem expiracao. Janela remota
    // aberta continua ate expirar (sync nao a derruba).
    public static synchronized boolean sync(Context ctx) {
        if (ctx == null) return running;
        appCtx = ctx.getApplicationContext();
        boolean manualWant = enabled(appCtx) && hasPassword(appCtx);
        if (manualWant && !running) {
            startLocked();
            if (running) {
                mode = "manual";
                activatedAtMs = System.currentTimeMillis();
                lastAccessMs = activatedAtMs;
                expiresAtMs = 0;
            }
        } else if (manualWant && running && "remote".equals(mode)) {
            mode = "manual";
            expiresAtMs = 0;
            DiagLog.log("Site local: janela do site virou manual "
                    + "(sem expiracao).");
        } else if (!manualWant && running && "manual".equals(mode)) {
            stopLocked();
        } else if (running && "remote".equals(mode)) {
            checkExpiryLocked(appCtx);
        }
        return running;
    }

    // Pedido fresco do site (via DriveStorage): abre/renova a
    // janela. Sem senha nao liga: guarda o pedido pendente e
    // retorna false (presenca avisa needsPassword).
    public static synchronized boolean activateRemote(Context ctx,
                                                      String nonce) {
        if (ctx == null) return false;
        appCtx = ctx.getApplicationContext();
        if (!remoteEnabled(appCtx)) return false;
        long now = System.currentTimeMillis();
        if (!hasPassword(appCtx)) {
            pendingNonce = nonce == null ? "" : nonce;
            pendingRequestedAtMs = now;
            DiagLog.log("Site local: site pediu ativacao, mas nao "
                    + "ha senha definida; nao liguei.");
            return false;
        }
        pendingNonce = "";
        activatedNonce = nonce == null ? "" : nonce;
        if (running && "manual".equals(mode)) {
            DiagLog.log("Site local: site pediu ativacao e o "
                    + "servidor ja estava ligado (manual).");
            return true;
        }
        if (!running) {
            startLocked();
            if (!running) return false;
            activatedAtMs = now;
        }
        mode = "remote";
        lastAccessMs = now;
        expiresAtMs = now + MAX_REMOTE_MS;
        DiagLog.log("Site local: ativado pelo site (janela de "
                + "30 min sem uso, teto de 2 h).");
        return true;
    }

    // Desliga a janela remota vencida. Chamado pelo ciclo do
    // DriveStorage (~30 s) e pelo sync. Retorna true se parou.
    public static synchronized boolean checkExpiry(Context ctx) {
        if (ctx != null) appCtx = ctx.getApplicationContext();
        return checkExpiryLocked(appCtx);
    }

    private static boolean checkExpiryLocked(Context ctx) {
        if (!running || !"remote".equals(mode)) return false;
        long now = System.currentTimeMillis();
        boolean idle = now - lastAccessMs >= IDLE_STOP_MS;
        boolean capped = expiresAtMs > 0 && now >= expiresAtMs;
        if (!idle && !capped) return false;
        stopLocked();
        DiagLog.log("Site local: desligado sozinho ("
                + (capped ? "teto de 2 h da ativacao"
                          : "30 min sem acesso local") + ").");
        if (ctx != null) DriveStorage.schedulePresence(ctx, true);
        return true;
    }

    private static void startLocked() {
        try {
            ServerSocket ss = new ServerSocket();
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress(PORT));
            serverSocket = ss;
            running = true;
            lastError = "";
            DiagLog.log("Site local: ouvindo na porta " + PORT
                    + " (so rede local, gravacoes locais).");
            Thread t = new Thread(new Runnable() {
                @Override public void run() { acceptLoop(ss); }
            }, "nvcat-site-accept");
            t.setDaemon(true);
            t.start();
        } catch (Exception e) {
            running = false;
            serverSocket = null;
            lastError = "Nao consegui abrir a porta " + PORT
                    + " (" + e.getClass().getSimpleName() + ").";
            DiagLog.log("Site local: falha ao abrir a porta "
                    + PORT + ": " + e);
        }
    }

    private static void stopLocked() {
        running = false;
        mode = "off";
        expiresAtMs = 0;
        SESSIONS.clear();
        ServerSocket ss = serverSocket;
        serverSocket = null;
        if (ss != null) {
            try { ss.close(); } catch (Exception ignored) {}
        }
        DiagLog.log("Site local: servidor parado.");
    }

    private static void acceptLoop(ServerSocket ss) {
        while (running && !ss.isClosed()) {
            Socket s = null;
            try {
                s = ss.accept();
                if (!WORKERS.tryAcquire()) {
                    try {
                        writeSimple(s.getOutputStream(), 503,
                                "application/json; charset=utf-8",
                                "{\"error\":\"ocupado\"}", null, false);
                    } catch (Exception ignored) {}
                    try { s.close(); } catch (Exception ignored) {}
                    continue;
                }
                final Socket client = s;
                Thread t = new Thread(new Runnable() {
                    @Override public void run() {
                        try { handle(client); }
                        catch (Exception ignored) {
                        } finally {
                            WORKERS.release();
                            try { client.close(); }
                            catch (Exception ignored) {}
                        }
                    }
                }, "nvcat-site-client");
                t.setDaemon(true);
                t.start();
            } catch (Exception e) {
                if (running && !ss.isClosed())
                    DiagLog.log("Site local: accept falhou: " + e);
                if (s != null) {
                    try { s.close(); } catch (Exception ignored) {}
                }
            }
        }
    }

    // ---------- varredura dos segmentos locais ----------
    private static List<File> recordingRoots(Context ctx) {
        List<File> roots = new ArrayList<File>();
        for (NvrService.Volume v : NvrService.recordingVolumes(ctx)) {
            roots.add(v.recordingsDir());
            roots.add(new File(v.base, "MeuAndroidCam"));
        }
        try {
            File ext = android.os.Environment
                    .getExternalStorageDirectory();
            if (ext != null) {
                roots.add(new File(ext, "NV-CAT"));
                roots.add(new File(ext, "MeuAndroidCam"));
            }
        } catch (Exception ignored) {}
        roots.add(new File(PublicStorage.ROOT_PATH));
        roots.add(new File(PublicStorage.OLD_ROOT_PATH));
        return roots;
    }

    // So segmento de gravacao: pasta segmentos/ ou legado raso
    // direto na pasta do canal. Foto/trecho exportado fica fora.
    static boolean isSegmentPath(File f) {
        String p = f.getAbsolutePath().replace('\\', '/');
        if (p.contains("/fotos/") || p.contains("/exportacoes/"))
            return false;
        if (!p.toLowerCase(Locale.US).endsWith(".mp4")) return false;
        if (p.contains("/segmentos/")) return true;
        File parent = f.getParentFile();
        return parent != null
                && StorageProtocol.parseChannelDir(parent.getName()) >= 0;
    }

    private static String segmentId(File f) {
        try {
            String path;
            try { path = f.getCanonicalPath(); }
            catch (Exception e) { path = f.getAbsolutePath(); }
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            byte[] h = sha.digest(path.getBytes(UTF8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 16; i++)
                sb.append(String.format(Locale.US, "%02x", h[i] & 0xff));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static String camName(Context ctx, int channel) {
        return prefs(ctx).getString("cam_ch" + channel + "_nome",
                "Câmera " + (channel + 1));
    }

    // Mesma fonte da aba Gravacoes: pasta publica (MediaStore)
    // primeiro, depois as raizes dos volumes/legado, sem
    // duplicar o mesmo segmento. So fechados (.mp4, sem .part).
    static List<Seg> scanSegments(Context ctx) {
        return scanSegments(ctx, true);
    }

    // comCodec=false: indice leve p/ o Viewer de fora
    // (18/12/2026) -- nao abre cabecalho de milhares de
    // arquivos no A01 so p/ listar dias/segmentos.
    static List<Seg> scanSegments(Context ctx,
                                  boolean comCodec) {
        List<Seg> out = new ArrayList<Seg>();
        Set<String> seen = new HashSet<String>();
        for (PublicStorage.Entry e : PublicStorage.querySegments(ctx)) {
            File f = e.file();
            if (!isSegmentPath(f)) continue;
            int ch = StorageProtocol.channelOf(f);
            if (ch < 0) continue;
            if (!seen.add(ch + "|" + f.getName() + "|" + e.size)) continue;
            Seg s = new Seg();
            s.channel = ch;
            s.file = f;
            s.uri = e.uri;
            s.size = e.size;
            s.modifiedMs = e.modifiedMs;
            out.add(s);
        }
        for (File root : recordingRoots(ctx)) {
            for (File f : StorageProtocol.scanSegments(root)) {
                if (!isSegmentPath(f)) continue;
                int ch = StorageProtocol.channelOf(f);
                if (ch < 0) continue;
                long size = f.length();
                if (!seen.add(ch + "|" + f.getName() + "|" + size))
                    continue;
                Seg s = new Seg();
                s.channel = ch;
                s.file = f;
                s.size = size;
                s.modifiedMs = f.lastModified();
                out.add(s);
            }
        }
        for (Seg s : out) {
            s.id = segmentId(s.file);
            s.camName = camName(ctx, s.channel);
            s.startMs = StorageProtocol.segmentStartMs(s.file,
                    s.modifiedMs);
            s.codec = comCodec ? codecOf(ctx, s) : "";
        }
        Collections.sort(out, new Comparator<Seg>() {
            @Override public int compare(Seg a, Seg b) {
                if (a.channel != b.channel)
                    return a.channel - b.channel;
                return Long.compare(a.startMs, b.startMs);
            }
        });
        for (int i = 0; i < out.size(); i++) {
            Seg s = out.get(i);
            long next = 0;
            if (i + 1 < out.size()
                    && out.get(i + 1).channel == s.channel)
                next = out.get(i + 1).startMs;
            s.endMs = StorageProtocol.segmentEndMs(s.startMs,
                    s.modifiedMs, next);
        }
        Map<String, Seg> map = new HashMap<String, Seg>();
        for (Seg s : out) if (!s.id.isEmpty()) map.put(s.id, s);
        byId = map;
        Collections.sort(out, new Comparator<Seg>() {
            @Override public int compare(Seg a, Seg b) {
                return Long.compare(a.startMs, b.startMs);
            }
        });
        return out;
    }

    private static String codecOf(Context ctx, Seg s) {
        String key = s.file.getAbsolutePath() + "|" + s.size
                + "|" + s.modifiedMs;
        String cached = CODEC_CACHE.get(key);
        if (cached != null) return cached;
        String codec = "";
        InputStream in = null;
        try {
            in = openSegmentStream(ctx, s);
            codec = StorageProtocol.sniffCodec(in);
            in = null; // sniffCodec fecha o fluxo
        } catch (Exception ignored) {
        } finally {
            if (in != null) {
                try { in.close(); } catch (Exception ignored) {}
            }
        }
        CODEC_CACHE.put(key, codec);
        return codec;
    }

    // Arquivo direto quando o caminho responde; senao a entrada
    // do MediaStore (pasta publica no armazenamento com escopo).
    private static InputStream openSegmentStream(Context ctx, Seg s)
            throws Exception {
        if (s.file != null && s.file.isFile() && s.file.length() > 0)
            return new FileInputStream(s.file);
        if (s.uri != null) {
            InputStream in = ctx.getContentResolver()
                    .openInputStream(s.uri);
            if (in != null) return in;
        }
        return new FileInputStream(s.file);
    }

    // Traversal: o arquivo servido tem que estar sob uma raiz de
    // gravacao conhecida, mesmo que o id seja forjado.
    private static boolean underKnownRoot(Context ctx, File f) {
        try {
            String path = f.getCanonicalPath();
            for (File root : recordingRoots(ctx)) {
                String r;
                try { r = root.getCanonicalPath(); }
                catch (Exception e) { r = root.getAbsolutePath(); }
                if (path.startsWith(r + File.separator)) return true;
            }
        } catch (Exception ignored) {}
        return false;
    }

    static String appVersion(Context ctx) {
        try {
            return ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "";
        }
    }

    private static String esc(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"') sb.append("\\\"");
            else if (c == '\\') sb.append("\\\\");
            else if (c == '\n') sb.append("\\n");
            else if (c == '\r') sb.append("\\r");
            else if (c == '\t') sb.append("\\t");
            else if (c < 0x20)
                sb.append(String.format(Locale.US, "\\u%04x", (int) c));
            else sb.append(c);
        }
        return sb.toString();
    }

    // Indice leve das gravacoes locais p/ o Viewer pelo
    // tunel privado (18/12/2026, pedido do Christian:
    // microSD/pendrive como principal, sem Drive). Mesmo
    // formato do manifest do site local, sem codec.
    static String manifestJsonLeve(Context ctx) {
        return manifestJson(ctx, false);
    }

    private static String manifestJson(Context ctx) {
        return manifestJson(ctx, true);
    }

    private static String manifestJson(Context ctx,
                                       boolean comCodec) {
        List<Seg> segs = scanSegments(ctx, comCodec);
        Set<Integer> channels = new HashSet<Integer>();
        SharedPreferences p = prefs(ctx);
        for (int ch = 0; ch < 10; ch++)
            if (p.getBoolean("ch" + ch + "_configured", false))
                channels.add(ch);
        for (Seg s : segs) channels.add(s.channel);
        List<Integer> sorted = new ArrayList<Integer>(channels);
        Collections.sort(sorted);
        StringBuilder sb = new StringBuilder();
        sb.append("{\"versao\":1");
        sb.append(",\"aparelho\":\"").append(esc(Build.MODEL)).append('"');
        sb.append(",\"appVersion\":\"")
                .append(esc(appVersion(ctx))).append('"');
        sb.append(",\"timezone\":\"")
                .append(esc(TimeZone.getDefault().getID())).append('"');
        sb.append(",\"generatedAtEpochMs\":")
                .append(System.currentTimeMillis());
        sb.append(",\"canais\":[");
        for (int i = 0; i < sorted.size(); i++) {
            int ch = sorted.get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"canal\":").append(ch + 1)
                    .append(",\"channel\":").append(ch + 1)
                    .append(",\"nome\":\"").append(esc(camName(ctx, ch)))
                    .append("\"}");
        }
        sb.append("],\"segmentos\":[");
        for (int i = 0; i < segs.size(); i++) {
            Seg s = segs.get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"id\":\"").append(s.id).append('"');
            sb.append(",\"canal\":").append(s.channel + 1);
            sb.append(",\"channel\":").append(s.channel + 1);
            sb.append(",\"nome\":\"").append(esc(s.camName)).append('"');
            sb.append(",\"inicioEpochMs\":").append(s.startMs);
            sb.append(",\"startEpochMs\":").append(s.startMs);
            sb.append(",\"fimEpochMs\":").append(s.endMs);
            sb.append(",\"endEpochMs\":").append(s.endMs);
            sb.append(",\"duracaoMs\":").append(s.endMs - s.startMs);
            sb.append(",\"bytes\":").append(s.size);
            sb.append(",\"codec\":\"").append(esc(s.codec)).append('"');
            sb.append('}');
        }
        sb.append("]}");
        return sb.toString();
    }

    // ---------- HTTP ----------
    private static class Req {
        String method = "";
        String path = "";
        final Map<String, String> headers =
                new HashMap<String, String>();
        String body = "";
        String remoteIp = "";
    }

    private static Req readRequest(InputStream rawIn, String remoteIp)
            throws Exception {
        InputStream in = new BufferedInputStream(rawIn);
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        int state = 0; // procura \r\n\r\n
        int b;
        while (head.size() < 16384 && (b = in.read()) >= 0) {
            head.write(b);
            if ((state == 0 || state == 2) && b == '\r') state++;
            else if ((state == 1 || state == 3) && b == '\n') {
                state++;
                if (state == 4) break;
            } else state = b == '\r' ? 1 : 0;
        }
        String text = new String(head.toByteArray(), UTF8);
        String[] lines = text.split("\r\n");
        if (lines.length == 0) return null;
        Req r = new Req();
        String[] first = lines[0].split(" ");
        if (first.length < 2) return null;
        r.method = first[0].toUpperCase(Locale.US);
        r.path = first[1];
        int q = r.path.indexOf('?');
        if (q >= 0) r.path = r.path.substring(0, q);
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon <= 0) continue;
            r.headers.put(lines[i].substring(0, colon).trim()
                            .toLowerCase(Locale.US),
                    lines[i].substring(colon + 1).trim());
        }
        int len = 0;
        try {
            len = Integer.parseInt(
                    r.headers.containsKey("content-length")
                            ? r.headers.get("content-length") : "0");
        } catch (Exception ignored) {}
        if (len > 0 && len <= 16384) {
            byte[] buf = new byte[len];
            int off = 0;
            while (off < len) {
                int n = in.read(buf, off, len - off);
                if (n < 0) break;
                off += n;
            }
            r.body = new String(buf, 0, off, UTF8);
        }
        r.remoteIp = remoteIp == null ? "" : remoteIp;
        return r;
    }

    private static String reason(int code) {
        switch (code) {
            case 200: return "OK";
            case 206: return "Partial Content";
            case 400: return "Bad Request";
            case 401: return "Unauthorized";
            case 404: return "Not Found";
            case 405: return "Method Not Allowed";
            case 416: return "Range Not Satisfiable";
            case 429: return "Too Many Requests";
            case 500: return "Internal Server Error";
            case 503: return "Service Unavailable";
            default: return "OK";
        }
    }

    private static void writeHead(OutputStream out, int code,
                                  String contentType, long length,
                                  List<String> extra) throws Exception {
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.1 ").append(code).append(' ')
                .append(reason(code)).append("\r\n");
        sb.append("Content-Type: ").append(contentType).append("\r\n");
        sb.append("Content-Length: ").append(length).append("\r\n");
        sb.append("Cache-Control: no-store\r\n");
        sb.append("X-Content-Type-Options: nosniff\r\n");
        sb.append("Connection: close\r\n");
        if (extra != null)
            for (String h : extra) sb.append(h).append("\r\n");
        sb.append("\r\n");
        out.write(sb.toString().getBytes(UTF8));
    }

    private static void writeSimple(OutputStream out, int code,
                                    String contentType, String body,
                                    List<String> extra,
                                    boolean headOnly) throws Exception {
        byte[] bytes = body.getBytes(UTF8);
        writeHead(out, code, contentType, bytes.length, extra);
        if (!headOnly) out.write(bytes);
        out.flush();
    }

    private static void writeJson(OutputStream out, int code, String json,
                                  List<String> extra, boolean headOnly)
            throws Exception {
        writeSimple(out, code, "application/json; charset=utf-8",
                json, extra, headOnly);
    }

    // Range: null = sem cabecalho; {-1,-1} = invalido/insatisfazivel;
    // senao {inicio, fimInclusive} ja limitado ao tamanho.
    static long[] parseRange(String header, long total) {
        if (header == null || header.trim().isEmpty()) return null;
        String h = header.trim().toLowerCase(Locale.US);
        if (!h.startsWith("bytes=")) return new long[]{-1, -1};
        String spec = h.substring(6).trim();
        if (spec.contains(",")) spec = spec.split(",")[0].trim();
        int dash = spec.indexOf('-');
        if (dash < 0 || total <= 0) return new long[]{-1, -1};
        try {
            String a = spec.substring(0, dash).trim();
            String b = spec.substring(dash + 1).trim();
            long start, end;
            if (a.isEmpty()) {
                long suffix = Long.parseLong(b);
                if (suffix <= 0) return new long[]{-1, -1};
                start = Math.max(0, total - suffix);
                end = total - 1;
            } else {
                start = Long.parseLong(a);
                end = b.isEmpty() ? total - 1
                        : Math.min(Long.parseLong(b), total - 1);
            }
            if (start < 0 || start >= total || end < start)
                return new long[]{-1, -1};
            return new long[]{start, end};
        } catch (Exception e) {
            return new long[]{-1, -1};
        }
    }

    private static String sessionToken(Req r) {
        String auth = r.headers.get("authorization");
        if (auth != null && auth.toLowerCase(Locale.US)
                .startsWith("bearer "))
            return auth.substring(7).trim();
        String cookie = r.headers.get("cookie");
        if (cookie != null) {
            for (String part : cookie.split(";")) {
                String p = part.trim();
                if (p.startsWith("nvcat_session="))
                    return p.substring("nvcat_session=".length());
            }
        }
        return "";
    }

    private static boolean authorized(Req r) {
        String token = sessionToken(r);
        if (token.isEmpty()) return false;
        Long exp = SESSIONS.get(token);
        if (exp == null) return false;
        if (System.currentTimeMillis() > exp) {
            SESSIONS.remove(token);
            return false;
        }
        return true;
    }

    private static String extractPassword(Req r) {
        String body = r.body == null ? "" : r.body.trim();
        if (body.startsWith("{")) {
            int i = body.indexOf("\"password\"");
            if (i < 0) return "";
            int colon = body.indexOf(':', i);
            if (colon < 0) return "";
            int start = body.indexOf('"', colon);
            if (start < 0) return "";
            StringBuilder sb = new StringBuilder();
            for (int j = start + 1; j < body.length(); j++) {
                char c = body.charAt(j);
                if (c == '\\' && j + 1 < body.length()) {
                    char n = body.charAt(++j);
                    if (n == 'n') sb.append('\n');
                    else if (n == 't') sb.append('\t');
                    else if (n == 'r') sb.append('\r');
                    else if (n == 'u' && j + 4 < body.length()) {
                        try {
                            sb.append((char) Integer.parseInt(
                                    body.substring(j + 1, j + 5), 16));
                            j += 4;
                        } catch (Exception e) { sb.append(n); }
                    } else sb.append(n);
                } else if (c == '"') {
                    break;
                } else sb.append(c);
            }
            return sb.toString();
        }
        for (String pair : body.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && pair.substring(0, eq).equals("password")) {
                try {
                    return URLDecoder.decode(
                            pair.substring(eq + 1), "UTF-8");
                } catch (Exception e) {
                    return pair.substring(eq + 1);
                }
            }
        }
        return "";
    }

    private static void handle(Socket s) throws Exception {
        s.setSoTimeout(30000);
        String remoteIp = "";
        try { remoteIp = s.getInetAddress().getHostAddress(); }
        catch (Exception ignored) {}
        handleStreams(s.getInputStream(), s.getOutputStream(), remoteIp);
    }

    // Nucleo do pedido (fluxos), separado do socket.
    static void handleStreams(InputStream in, OutputStream out,
                              String remoteIp) throws Exception {
        Context ctx = appCtx;
        Req r = readRequest(in, remoteIp);
        if (r == null || ctx == null) {
            writeJson(out, 400, "{\"error\":\"pedido invalido\"}",
                    null, false);
            return;
        }
        // Acesso local de verdade renova a janela sob demanda
        // (ping nao conta: e so sonda de presenca).
        if (!"/api/ping".equals(r.path))
            lastAccessMs = System.currentTimeMillis();
        boolean headOnly = "HEAD".equals(r.method);
        if (!"GET".equals(r.method) && !"POST".equals(r.method)
                && !headOnly) {
            writeJson(out, 405, "{\"error\":\"metodo nao suportado\"}",
                    null, false);
            return;
        }
        if ("/".equals(r.path) || "/index.html".equals(r.path)) {
            writeSimple(out, 200, "text/html; charset=utf-8",
                    LocalSitePage.HTML, null, headOnly);
            return;
        }
        if ("/api/ping".equals(r.path)) {
            writeJson(out, 200,
                    "{\"ok\":true,\"app\":\"NV-CAT\",\"versao\":1}",
                    null, headOnly);
            return;
        }
        if ("/api/login".equals(r.path)) {
            if (!"POST".equals(r.method)) {
                writeJson(out, 405, "{\"error\":\"use POST\"}",
                        null, false);
                return;
            }
            handleLogin(ctx, r, out);
            return;
        }
        if ("/api/logout".equals(r.path)) {
            SESSIONS.remove(sessionToken(r));
            List<String> extra = new ArrayList<String>();
            extra.add("Set-Cookie: nvcat_session=; HttpOnly; Path=/; "
                    + "Max-Age=0; SameSite=Lax");
            writeJson(out, 200, "{\"ok\":true}", extra, false);
            return;
        }
        if ("/api/manifest".equals(r.path)) {
            if (!authorized(r)) {
                writeJson(out, 401,
                        "{\"error\":\"faca login com a senha do site local\"}",
                        null, headOnly);
                return;
            }
            writeJson(out, 200, manifestJson(ctx), null, headOnly);
            return;
        }
        if (r.path.startsWith("/api/segment/")) {
            if (!authorized(r)) {
                writeJson(out, 401,
                        "{\"error\":\"faca login com a senha do site local\"}",
                        null, headOnly);
                return;
            }
            String id = r.path.substring("/api/segment/".length());
            handleSegment(ctx, r, out, id, headOnly);
            return;
        }
        writeJson(out, 404, "{\"error\":\"nao encontrado\"}",
                null, headOnly);
    }

    private static void handleLogin(Context ctx, Req r, OutputStream out)
            throws Exception {
        long now = System.currentTimeMillis();
        long[] att = ATTEMPTS.get(r.remoteIp);
        if (att != null && now < att[1]) {
            long secs = Math.max(1, (att[1] - now) / 1000);
            writeJson(out, 429,
                    "{\"error\":\"Muitas tentativas. Espere "
                            + secs + "s e tente de novo.\"}",
                    null, false);
            return;
        }
        String password = extractPassword(r);
        if (!checkPassword(ctx, password)) {
            long fails = (att == null ? 0 : att[0]) + 1;
            long lockUntil = fails >= MAX_FAILS ? now + LOCK_MS : 0;
            ATTEMPTS.put(r.remoteIp, new long[]{fails, lockUntil});
            DiagLog.log("Site local: login recusado de " + r.remoteIp
                    + " (tentativa " + fails + ").");
            writeJson(out, 401, "{\"error\":\"Senha incorreta.\"}",
                    null, false);
            return;
        }
        ATTEMPTS.remove(r.remoteIp);
        byte[] raw = new byte[32];
        new SecureRandom().nextBytes(raw);
        String token = Base64.encodeToString(raw,
                Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        // Limpa sessoes vencidas antes de guardar a nova.
        for (Map.Entry<String, Long> e
                : new ArrayList<Map.Entry<String, Long>>(
                        SESSIONS.entrySet()))
            if (now > e.getValue()) SESSIONS.remove(e.getKey());
        SESSIONS.put(token, now + SESSION_MS);
        List<String> extra = new ArrayList<String>();
        extra.add("Set-Cookie: nvcat_session=" + token
                + "; HttpOnly; Path=/; Max-Age=" + (SESSION_MS / 1000)
                + "; SameSite=Lax");
        DiagLog.log("Site local: login aceito de " + r.remoteIp + ".");
        writeJson(out, 200,
                "{\"ok\":true,\"token\":\"" + token
                        + "\",\"expiresInMs\":" + SESSION_MS + "}",
                extra, false);
    }

    private static void handleSegment(Context ctx, Req r,
                                      OutputStream out, String id,
                                      boolean headOnly) throws Exception {
        if (id == null || !id.matches("[0-9a-f]{32}")) {
            writeJson(out, 404, "{\"error\":\"segmento nao encontrado\"}",
                    null, headOnly);
            return;
        }
        Seg seg = byId.get(id);
        if (seg == null) {
            scanSegments(ctx);
            seg = byId.get(id);
        }
        if (seg == null || !underKnownRoot(ctx, seg.file)
                || !isSegmentPath(seg.file)) {
            writeJson(out, 404, "{\"error\":\"segmento nao encontrado\"}",
                    null, headOnly);
            return;
        }
        long total = seg.size;
        if (seg.file.isFile() && seg.file.length() > 0)
            total = seg.file.length();
        if (total <= 0) {
            writeJson(out, 404, "{\"error\":\"segmento vazio\"}",
                    null, headOnly);
            return;
        }
        long[] range = parseRange(r.headers.get("range"), total);
        if (range != null && range[0] < 0) {
            List<String> extra = new ArrayList<String>();
            extra.add("Content-Range: bytes */" + total);
            writeJson(out, 416, "{\"error\":\"faixa invalida\"}",
                    extra, headOnly);
            return;
        }
        long start = range == null ? 0 : range[0];
        long end = range == null ? total - 1 : range[1];
        long length = end - start + 1;
        List<String> extra = new ArrayList<String>();
        extra.add("Accept-Ranges: bytes");
        if (range != null)
            extra.add("Content-Range: bytes " + start + "-" + end
                    + "/" + total);
        writeHead(out, range == null ? 200 : 206, "video/mp4",
                length, extra);
        if (headOnly) {
            out.flush();
            return;
        }
        InputStream in = null;
        try {
            in = new BufferedInputStream(openSegmentStream(ctx, seg),
                    65536);
            long toSkip = start;
            while (toSkip > 0) {
                long skipped = in.skip(toSkip);
                if (skipped <= 0) {
                    if (in.read() < 0) break;
                    skipped = 1;
                }
                toSkip -= skipped;
            }
            byte[] buf = new byte[65536];
            long left = length;
            while (left > 0) {
                int n = in.read(buf, 0,
                        (int) Math.min(buf.length, left));
                if (n < 0) break;
                out.write(buf, 0, n);
                left -= n;
            }
            out.flush();
        } catch (Exception e) {
            // Navegador fechou/seekou: normal no streaming.
            DiagLog.log("Site local: streaming interrompido ("
                    + e.getClass().getSimpleName() + ").");
        } finally {
            if (in != null) {
                try { in.close(); } catch (Exception ignored) {}
            }
        }
    }

    // Serve UM segmento local pro Viewer pelo tunel privado
    // (18/12/2026). Id opaco (hash do caminho), mesma
    // protecao do site local: so arquivo sob raiz de
    // gravacao conhecida e com cara de segmento -- sem
    // path traversal, sem config/senha. Range suportado.
    static void servirSegmentoRemoto(Context ctx,
            OutputStream out, String id, String rangeHeader)
            throws Exception {
        if (id == null || !id.matches("[0-9a-f]{32}")) {
            writeJson(out, 404,
                    "{\"error\":\"segmento nao encontrado\"}",
                    null, false);
            return;
        }
        Seg seg = byId.get(id);
        if (seg == null) {
            scanSegments(ctx, false);
            seg = byId.get(id);
        }
        if (seg == null || !underKnownRoot(ctx, seg.file)
                || !isSegmentPath(seg.file)) {
            writeJson(out, 404,
                    "{\"error\":\"segmento nao encontrado\"}",
                    null, false);
            return;
        }
        long total = seg.size;
        if (seg.file.isFile() && seg.file.length() > 0)
            total = seg.file.length();
        if (total <= 0) {
            writeJson(out, 404,
                    "{\"error\":\"segmento vazio\"}",
                    null, false);
            return;
        }
        long[] range = parseRange(rangeHeader, total);
        if (range != null && range[0] < 0) {
            List<String> extra = new ArrayList<String>();
            extra.add("Content-Range: bytes */" + total);
            writeJson(out, 416,
                    "{\"error\":\"faixa invalida\"}",
                    extra, false);
            return;
        }
        long start = range == null ? 0 : range[0];
        long end = range == null ? total - 1 : range[1];
        long length = end - start + 1;
        List<String> extra = new ArrayList<String>();
        extra.add("Accept-Ranges: bytes");
        if (range != null)
            extra.add("Content-Range: bytes " + start + "-"
                    + end + "/" + total);
        writeHead(out, range == null ? 200 : 206, "video/mp4",
                length, extra);
        InputStream in = null;
        try {
            in = new BufferedInputStream(
                    openSegmentStream(ctx, seg), 65536);
            long toSkip = start;
            while (toSkip > 0) {
                long skipped = in.skip(toSkip);
                if (skipped <= 0) {
                    if (in.read() < 0) break;
                    skipped = 1;
                }
                toSkip -= skipped;
            }
            byte[] buf = new byte[65536];
            long left = length;
            while (left > 0) {
                int n = in.read(buf, 0,
                        (int) Math.min(buf.length, left));
                if (n < 0) break;
                out.write(buf, 0, n);
                left -= n;
            }
            out.flush();
            DiagLog.log("Gravacoes de fora: segmento canal "
                    + (seg.channel + 1) + " servido ("
                    + length + " bytes) pelo tunel/rede local.");
        } catch (Exception e) {
            DiagLog.log("Gravacoes de fora: streaming "
                    + "interrompido ("
                    + e.getClass().getSimpleName() + ").");
        } finally {
            if (in != null) {
                try { in.close(); } catch (Exception ignored) {}
            }
        }
    }
}
