package com.christian.nvcat;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.Charset;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

// Prototipo "ao vivo de fora" fase 1 (17/12/2026, aprovado
// pelo Christian): transmissao SOB DEMANDA. O Viewer pede
// (pedido pelo Drive sondado no DriveStorage, ou direto na
// rede local nesta fase -- sem tunel VPN ainda), este modulo
// acorda, serve o segmento ABERTO (.mp4.part fragmentado) em
// crescimento p/ o Viewer tocar com poucos segundos de
// atraso (SegmentPlayer.setFollowGrow do lado de la), e
// desliga sozinho apos ~5 min sem espectadores (heartbeat).
// Nao transcodifica, nao entrega senha de camera, nao toca
// gravacao/identidade/Drive cap/alarme. Porta 8766 (site
// local continua 8765). Estado honesto: "escutando pedidos"
// != "transmitindo"; quem le o status sabe a diferenca.
// Fase 2 (v1.70-teste): o mesmo ouvinte recebe tambem pedidos
// de fora de casa, via proxy da rede privada (LiveVpn) --
// pedido vindo de 127.0.0.1 e o proxy, pedido de outro IP e
// rede local direta. O comportamento e o mesmo.
// Relay direto (v1.73-teste, ordem 17/12 apos atraso grande
// vs Yoosee): /live/quadros entrega quadro a quadro os
// Annex-B + AAC que a sessao de gravacao ja recebe, sem
// esperar fragmento/segmento. Fila limitada: se o Viewer
// ou a rede atrasarem, descarta ate o proximo keyframe em
// vez de acumular atraso. /live/segmento continua como
// fallback p/ Viewer antigo ou falha do relay.
public final class LiveServer {
    public static final int PORT = 8766;
    public static final long IDLE_STOP_MS = 5L * 60L * 1000L;
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final String PREFS = "nvcat";

    private static volatile Context appCtx = null;
    private static volatile ServerSocket serverSocket = null;
    private static volatile boolean listening = false;
    private static volatile boolean transmitting = false;
    private static volatile long transmittingSinceMs = 0;
    private static volatile long lastViewerMs = 0;
    private static volatile String lastError = "";
    private static volatile String wakeSource = "";
    private static final Map<String, Long> VIEWERS =
            new ConcurrentHashMap<String, Long>();
    // Teto de conexoes simultaneas: pedido repetido/muitos
    // espectadores nao esgotam threads/memoria do gravador.
    private static final Semaphore CLIENTES = new Semaphore(24);
    private static final java.util.Set<RelayClient> RELAYS =
            java.util.Collections.newSetFromMap(
                    new ConcurrentHashMap<RelayClient, Boolean>());
    private static final Map<Integer, Long> LAST_KEY_REQ =
            new ConcurrentHashMap<Integer, Long>();

    private LiveServer() {}

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // Funcao permitida nos Ajustes (padrao ligado no teste).
    public static boolean enabled(Context ctx) {
        return prefs(ctx).getBoolean("live_remote_enabled", true);
    }

    public static void setEnabled(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean("live_remote_enabled", on).apply();
        if (on) ensureListening(ctx);
        else stopAll("desligado nos Ajustes");
    }

    public static boolean listening() { return listening; }
    public static boolean transmitting() {
        return transmitting && viewersFresh() > 0;
    }
    public static String lastError() { return lastError; }
    public static long transmittingSinceMs() {
        return transmittingSinceMs;
    }

    public static int viewersFresh() {
        long now = System.currentTimeMillis();
        int n = 0;
        for (Map.Entry<String, Long> e : VIEWERS.entrySet()) {
            if (now - e.getValue() <= 90000L) n++;
            else VIEWERS.remove(e.getKey());
        }
        return n;
    }

    public static String statusText(Context ctx) {
        if (!enabled(ctx))
            return "Ao vivo de fora: desligado nos Ajustes.";
        if (!listening)
            return "Ao vivo de fora: nao estou escutando pedidos"
                    + (lastError.isEmpty() ? "." : " (" + lastError + ").");
        int n = viewersFresh();
        if (transmitting && n > 0)
            return "Ao vivo: transmitindo para " + n
                    + (n == 1 ? " pessoa" : " pessoas")
                    + ". Desliga sozinho sem espectadores.";
        return "Ao vivo: desligado, escutando pedidos do Viewer.";
    }

    // Garante o ouvinte de pedidos (barato: um socket parado).
    // Transmitir e outra coisa: so apos pedido/heartbeat.
    public static synchronized void ensureListening(Context ctx) {
        if (ctx == null) return;
        appCtx = ctx.getApplicationContext();
        if (!enabled(appCtx) || listening) return;
        try {
            final ServerSocket ss = new ServerSocket(PORT);
            serverSocket = ss;
            listening = true;
            lastError = "";
            Thread t = new Thread(new Runnable() {
                @Override public void run() { acceptLoop(ss); }
            }, "nvcat-live-accept");
            t.setDaemon(true);
            t.start();
            Thread idle = new Thread(new Runnable() {
                @Override public void run() { idleLoop(); }
            }, "nvcat-live-idle");
            idle.setDaemon(true);
            idle.start();
            DiagLog.log("Ao vivo: escutando pedidos na porta "
                    + PORT + " (rede local + rede privada).");
        } catch (Exception e) {
            listening = false;
            lastError = "porta " + PORT + " ocupada/indisponivel";
            DiagLog.log("Ao vivo: nao abri a porta " + PORT
                    + ": " + e.getClass().getSimpleName());
        }
    }

    public static synchronized void stopAll(String why) {
        transmitting = false;
        VIEWERS.clear();
        for (RelayClient r : RELAYS) r.close();
        CamRecorder.stopAllFluida(why);
        listening = false;
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (Exception ignored) {}
        serverSocket = null;
        DiagLog.log("Ao vivo: parado (" + why + ").");
        if (appCtx != null) DriveStorage.schedulePresence(appCtx, true);
    }

    // Pedido de acordar (Drive ou rede local). Registra o
    // espectador e liga a transmissao.
    public static void wake(Context ctx, String viewerId,
                            String source) {
        if (ctx != null) appCtx = ctx.getApplicationContext();
        if (appCtx != null && !enabled(appCtx)) {
            DiagLog.log("Ao vivo: pedido ignorado (funcao "
                    + "desligada nos Ajustes).");
            return;
        }
        if (appCtx != null) ensureListening(appCtx);
        String id = viewerId == null || viewerId.isEmpty()
                ? "viewer" : viewerId;
        VIEWERS.put(id, System.currentTimeMillis());
        lastViewerMs = System.currentTimeMillis();
        if (!transmitting) {
            transmitting = true;
            transmittingSinceMs = System.currentTimeMillis();
            wakeSource = source == null ? "" : source;
            DiagLog.log("Ao vivo: transmissao ligada (pedido via "
                    + wakeSource + ").");
            if (appCtx != null)
                DriveStorage.schedulePresence(appCtx, true);
        }
    }

    public static void heartbeat(String viewerId) {
        String id = viewerId == null || viewerId.isEmpty()
                ? "viewer" : viewerId;
        VIEWERS.put(id, System.currentTimeMillis());
        lastViewerMs = System.currentTimeMillis();
        if (!transmitting) wake(appCtx, id, "heartbeat");
    }

    public static void bye(String viewerId) {
        if (viewerId != null) VIEWERS.remove(viewerId);
        DiagLog.log("Ao vivo: espectador saiu; restam "
                + viewersFresh() + ".");
    }

    // Desliga a transmissao apos IDLE_STOP_MS sem heartbeat.
    // O ouvinte de pedidos continua (acordar de novo e o
    // desenho); desligar tudo e o interruptor dos Ajustes.
    private static void idleLoop() {
        while (listening) {
            try { Thread.sleep(15000); }
            catch (InterruptedException e) { return; }
            if (transmitting && viewersFresh() == 0
                    && System.currentTimeMillis() - lastViewerMs
                            >= IDLE_STOP_MS) {
                transmitting = false;
                DiagLog.log("Ao vivo: transmissao desligada "
                        + "sozinha (sem espectadores ha ~5 min).");
                if (appCtx != null)
                    DriveStorage.schedulePresence(appCtx, true);
            }
        }
    }

    private static void acceptLoop(ServerSocket ss) {
        while (listening && !ss.isClosed()) {
            try {
                final Socket client = ss.accept();
                if (!CLIENTES.tryAcquire()) {
                    try { client.close(); }
                    catch (Exception ignored) {}
                    continue;
                }
                Thread t = new Thread(new Runnable() {
                    @Override public void run() {
                        try { handle(client); }
                        catch (Exception ignored) {}
                        try { client.close(); }
                        catch (Exception ignored) {}
                        CLIENTES.release();
                    }
                }, "nvcat-live-client");
                t.setDaemon(true);
                t.start();
            } catch (Exception e) {
                if (listening)
                    DiagLog.log("Ao vivo: accept falhou: "
                            + e.getClass().getSimpleName());
                return;
            }
        }
    }

    private static void handle(Socket s) throws Exception {
        s.setSoTimeout(20000);
        BufferedReader br = new BufferedReader(
                new InputStreamReader(s.getInputStream(), UTF8));
        String line = br.readLine();
        if (line == null) return;
        String[] parts = line.split(" ");
        String method = parts.length > 0 ? parts[0] : "";
        String path = parts.length > 1 ? parts[1] : "/";
        int contentLength = 0;
        String rangeHeader = "";
        String h;
        while ((h = br.readLine()) != null && !h.isEmpty()) {
            String low = h.toLowerCase(Locale.US);
            if (low.startsWith("range:"))
                rangeHeader = h.substring(6).trim();
            if (low.startsWith("content-length:"))
                try {
                    contentLength = Integer.parseInt(
                            h.substring(15).trim());
                } catch (Exception ignored) {}
        }
        String body = "";
        if (contentLength > 0 && contentLength < 65536) {
            char[] buf = new char[contentLength];
            int read = 0;
            while (read < contentLength) {
                int n = br.read(buf, read, contentLength - read);
                if (n < 0) break;
                read += n;
            }
            body = new String(buf, 0, read);
        }
        OutputStream out = s.getOutputStream();
        String query = "";
        int q = path.indexOf('?');
        if (q >= 0) {
            query = path.substring(q + 1);
            path = path.substring(0, q);
        }
        if ("/live/status".equals(path)) {
            sendJson(out, 200, statusJson());
        } else if ("/live/wake".equals(path)
                || "/live/heartbeat".equals(path)) {
            String viewerId = jsonString(body, "viewerId");
            // Proxy da rede privada repassa de 127.0.0.1;
            // Viewer na mesma Wi-Fi chega pelo IP dele.
            boolean viaVpn = s.getInetAddress() != null
                    && s.getInetAddress().isLoopbackAddress();
            if ("/live/wake".equals(path))
                wake(appCtx, viewerId, viaVpn
                        ? "rede privada (fora de casa)"
                        : "rede local");
            else heartbeat(viewerId);
            sendJson(out, 200, statusJson());
        } else if ("/live/ptz".equals(path)) {
            handlePtz(out, body);
        } else if ("/live/bye".equals(path)) {
            bye(jsonString(body, "viewerId"));
            sendJson(out, 200, statusJson());
        } else if ("/live/quadros".equals(path)) {
            handleQuadros(s, out, query);
        } else if ("/live/segmento".equals(path)) {
            handleSegmento(out, query);
        } else if ("/gravacoes/indice".equals(path)) {
            handleGravacoesIndice(out, query);
        } else if ("/gravacoes/segmento".equals(path)) {
            handleGravacoesSegmento(out, query, rangeHeader);
        } else {
            sendJson(out, 404, "{\"erro\":\"rota desconhecida\"}");
        }
        out.flush();
    }


    // PTZ pelo Viewer (17/12/2026, ordem do Christian: painel
    // igual ao do gravador). O Viewer NUNCA recebe senha de
    // camera: ele pede aqui e quem executa e o gravador, com
    // o MESMO modelo do painel local (Onvif.ptzRapidStart
    // sequencial velocity 50, Stop ao soltar). So espectador
    // com heartbeat fresco move camera. Seguranca: se o
    // Viewer sumir segurando a seta (rede caiu), o vigia para
    // o PTZ apos ~4s sem renovacao (Viewer renova a cada 2s).
    private static volatile long lastPtzMs = 0;
    private static volatile boolean ptzHeldRemote = false;
    // Sequencia do gesto no Viewer (v1.74-teste): Stop de um
    // gesto antigo chegando depois do start do gesto novo
    // (troca rapida de direcao) e ignorado, nao mata a
    // inversao. Renovacao do mesmo gesto reusa o seq.
    private static volatile long lastPtzSeq = 0;
    private static volatile int ptzRemoteCanal = 0;
    private static volatile float ptzRemotePan = 0;
    private static volatile float ptzRemoteTilt = 0;

    private static void handlePtz(OutputStream out, String body)
            throws Exception {
        JSONObject req;
        try { req = new JSONObject(body == null ? "{}" : body); }
        catch (Exception e) { req = new JSONObject(); }
        String viewerId = req.optString("viewerId", "");
        Long visto = VIEWERS.get(viewerId);
        if (!transmitting() || visto == null
                || System.currentTimeMillis() - visto > 90000L) {
            sendJson(out, 409, "{\"erro\":\"sem transmissao/"
                    + "espectador; peca /live/wake antes\"}");
            return;
        }
        int canal = Math.max(1, Math.min(10,
                req.optInt("canal", 1)));
        int ch = canal - 1;
        String acao = req.optString("acao", "stop");
        long seq = req.optLong("seq", 0);
        if (seq > 0 && seq < lastPtzSeq) {
            DiagLog.log("Ao vivo: PTZ remoto " + acao
                    + " atrasado ignorado (seq=" + seq
                    + " < " + lastPtzSeq + ").");
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("ignorado", true);
            sendJson(out, 200, o);
            return;
        }
        if (seq > lastPtzSeq) lastPtzSeq = seq;
        Context ctx = appCtx;
        if ("start".equals(acao) && ctx != null) {
            float pan = (float) req.optDouble("pan", 0);
            float tilt = (float) req.optDouble("tilt", 0);
            float zoom = (float) req.optDouble("zoom", 0);
            String ip = prefs(ctx).getString(
                    "cam_ch" + ch + "_ip", "");
            if (ip.isEmpty()) {
                sendJson(out, 404, "{\"erro\":\"canal sem "
                        + "camera configurada\"}");
                return;
            }
            boolean primeira = !ptzHeldRemote;
            boolean mudouDirecao = !ptzHeldRemote
                    || canal != ptzRemoteCanal
                    || pan != ptzRemotePan
                    || tilt != ptzRemoteTilt;
            ptzHeldRemote = true;
            lastPtzMs = System.currentTimeMillis();
            // Renovacao do mesmo gesto NAO reinicia o loop
            // sequencial (antes cada renovacao de 2s enfileirava
            // um gesto novo); so gesto/direcao nova chama start.
            if (mudouDirecao) {
                ptzRemoteCanal = canal;
                ptzRemotePan = pan;
                ptzRemoteTilt = tilt;
                Onvif.ptzRapidStart(ip,
                        prefs(ctx).getInt("ch" + ch
                                + "_onvifPort", 5000),
                        prefs(ctx).getString("cam_ch" + ch
                                + "_user", "admin"),
                        prefs(ctx).getString("cam_ch" + ch
                                + "_pass", ""),
                        pan, tilt, zoom, null);
                DiagLog.log("Ao vivo: PTZ remoto canal " + canal
                        + " pan=" + pan + " tilt=" + tilt
                        + (primeira ? " (inicio)"
                                : " (troca de direcao)")
                        + " (Viewer, sem senha de camera).");
                if (primeira) startPtzWatchdog();
            }
        } else {
            ptzHeldRemote = false;
            ptzRemoteCanal = 0;
            ptzRemotePan = 0;
            ptzRemoteTilt = 0;
            Onvif.ptzRapidStop();
        }
        JSONObject o = new JSONObject();
        o.put("ok", true);
        o.put("canal", canal);
        o.put("acao", acao);
        sendJson(out, 200, o);
    }

    private static void startPtzWatchdog() {
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                while (ptzHeldRemote) {
                    try { Thread.sleep(500); }
                    catch (InterruptedException e) { return; }
                    if (ptzHeldRemote
                            && System.currentTimeMillis()
                                    - lastPtzMs > 4000L) {
                        ptzHeldRemote = false;
                        ptzRemoteCanal = 0;
                        ptzRemotePan = 0;
                        ptzRemoteTilt = 0;
                        Onvif.ptzRapidStop();
                        DiagLog.log("Ao vivo: PTZ remoto parado "
                                + "pelo vigia (Viewer sumiu "
                                + "segurando a seta).");
                    }
                }
            }
        }, "nvcat-live-ptz-vigia");
        t.setDaemon(true);
        t.start();
    }

    private static String jsonString(String body, String key) {
        try {
            if (body == null || body.isEmpty()) return "";
            return new JSONObject(body).optString(key, "");
        } catch (Exception e) { return ""; }
    }

    private static String queryParam(String query, String key) {
        if (query == null) return "";
        for (String kv : query.split("&")) {
            int eq = kv.indexOf('=');
            if (eq > 0 && key.equals(kv.substring(0, eq))) {
                try {
                    return java.net.URLDecoder.decode(
                            kv.substring(eq + 1), "UTF-8");
                } catch (Exception e) {
                    return kv.substring(eq + 1);
                }
            }
        }
        return "";
    }

    public static JSONObject statusJson() throws Exception {
        JSONObject o = new JSONObject();
        o.put("versao", 1);
        // Handshake da descoberta local do Viewer (varredura
        // da sub-rede na porta 8766, campo 17/12/2026: sem
        // presence.json por 403 no Drive, Viewer nao achava
        // o gravador).
        o.put("app", "NV-CAT");
        o.put("servico", "ao-vivo");
        o.put("prototipo", true);
        o.put("transporte", "rede-local");
        o.put("escutando", listening);
        o.put("transmitindo", transmitting());
        o.put("espectadores", viewersFresh());
        o.put("desdeEpochMs", transmittingSinceMs);
        o.put("porta", PORT);
        o.put("relayQuadros", true);
        o.put("relayVersao", 1);
        // v1.77: grade/multicam em qualidade fluida (stream
        // secundario sob demanda); Viewer antigo ignora.
        o.put("relayFluida", true);
        // Gravacoes locais de fora (18/12/2026): Viewer
        // antigo ignora; novo pede /gravacoes/indice.
        o.put("gravacoesRemotas", true);
        // Bateria do gravador (21/12/2026): Viewer acompanha
        // % + na tomada/fora, local e pelo tunel.
        if (appCtx != null) {
            BatteryState.Info bat = BatteryState.read(appCtx);
            o.put("bateriaPct", bat.pct);
            o.put("bateriaTomada", bat.plugged);
            o.put("bateriaCarregando", bat.charging);
            o.put("bateriaAtualizadaEpochMs", bat.atMs);
        }
        o.put("gravacoesVersao", 1);
        JSONArray canais = new JSONArray();
        Context ctx = appCtx;
        for (int ch = 0; ch < 10; ch++) {
            boolean configured = ctx != null && prefs(ctx)
                    .getBoolean("ch" + ch + "_configured", false);
            CamRecorder.Session ses = CamRecorder.session(ch);
            if (!configured && !ses.recorderActive) continue;
            JSONObject c = new JSONObject();
            c.put("canal", ch + 1);
            c.put("nome", ctx == null ? "Câmera " + (ch + 1)
                    : prefs(ctx).getString("cam_ch" + ch + "_nome",
                            "Câmera " + (ch + 1)));
            c.put("ptz", configured);
            boolean gravando = ses.recorderActive
                    && ses.currentPath != null
                    && !ses.currentPath.isEmpty();
            c.put("gravando", gravando);
            c.put("configurado", configured);
            // Estado honesto p/ a grade do Viewer: gravando;
            // desconectada = quer gravar mas a camera nao
            // entrega segmento (reconectando/offline);
            // nao_gravando = gravacao desligada no canal.
            c.put("estado", gravando ? "gravando"
                    : ses.recordDesiredAlive()
                            ? "desconectada" : "nao_gravando");
            c.put("detalhe", ses.status == null ? ""
                    : ses.status.trim());
            c.put("arquivoAtual", ses.currentFile == null
                    ? "" : ses.currentFile);
            c.put("relayPronto", ses.recordDesiredAlive()
                    && ses.lastFrameAt > 0
                    && System.currentTimeMillis()
                            - ses.lastFrameAt < 10000L);
            c.put("relayEspectadores",
                    CamRecorder.relayListenerCount(ch));
            c.put("fluidaAtiva", CamRecorder.fluidaActive(ch));
            c.put("fluidaPronta", CamRecorder.fluidaReady(ch));
            c.put("fluidaEspectadores",
                    CamRecorder.fluidaListenerCount(ch));
            c.put("fluidaResolucao",
                    CamRecorder.fluidaResolution(ch));
            canais.put(c);
        }
        o.put("canais", canais);
        return o;
    }


    // ---------- Relay direto de quadros ----------
    // Protocolo binario simples sobre a resposta HTTP (sem
    // Content-Length, flush por mensagem):
    //   u8 tipo (1=config JSON, 2=video Annex-B, 3=audio AAC,
    //            4=ping)
    //   u8 flags (bit0 = keyframe)
    //   u16 reservado
    //   i64 ptsUs (video; 0 nos outros)
    //   i64 captureEpochMs (relogio do gravador na chegada
    //       do quadro; Viewer mede idade/ordem, sem fingir
    //       sincronia perfeita entre aparelhos)
    //   i32 tamanho do payload + payload
    // Baixa latencia manda: fila curta, TCP_NODELAY, flush
    // imediato e descarte ate keyframe se represar. Nunca
    // bloquear a thread da camera (callback so oferece na
    // fila) e nunca entregar senha de camera.
    private static class RelayMsg {
        final int type;
        final boolean key;
        final long ptsUs;
        final long captureMs;
        final byte[] payload;
        RelayMsg(int type, boolean key, long ptsUs,
                 long captureMs, byte[] payload) {
            this.type = type;
            this.key = key;
            this.ptsUs = ptsUs;
            this.captureMs = captureMs;
            this.payload = payload == null
                    ? new byte[0] : payload;
        }
    }

    private static class RelayClient
            implements CamRecorder.RelayListener {
        final int canal;
        final boolean wantAudio;
        final Socket socket;
        // v1.77: "fluida" (grade, secundario) ou "principal"
        // (tela cheia / fallback). fonteFluida diz de qual
        // lista sair no fim; muda se cair p/ principal.
        volatile String qualidade = "principal";
        volatile boolean fonteFluida = false;
        final ArrayBlockingQueue<RelayMsg> queue =
                new ArrayBlockingQueue<RelayMsg>(72);
        volatile boolean closed = false;
        volatile boolean configSent = false;
        volatile boolean needKey = true;
        volatile boolean noIdrKnown = false;
        volatile long queuedBytes = 0;
        volatile long framesOffered = 0;
        volatile long framesDropped = 0;
        volatile long audioDropped = 0;

        RelayClient(int canal, boolean wantAudio, Socket socket) {
            this.canal = canal;
            this.wantAudio = wantAudio;
            this.socket = socket;
        }

        void close() {
            closed = true;
            try { socket.close(); } catch (Exception ignored) {}
        }

        private boolean offer(RelayMsg m) {
            if (closed) return false;
            if (queue.offer(m)) {
                queuedBytes += m.payload.length;
                return true;
            }
            return false;
        }

        private void dropToKey(String why) {
            int n = queue.size();
            queue.clear();
            queuedBytes = 0;
            needKey = true;
            framesDropped += Math.max(1, n);
            DiagLog.log("Ao vivo relay canal " + canal
                    + ": fila represou (" + why
                    + "), descartando ate o proximo "
                    + "quadro-chave p/ nao acumular atraso.");
        }

        @Override public void onRelayConfig(boolean hevc,
                byte[] vps, byte[] sps, byte[] pps, int width,
                int height, boolean noIdr, int audioRate,
                int audioChannels, byte[] audioAsc) {
            if (closed) return;
            try {
                JSONObject o = new JSONObject();
                o.put("canal", canal);
                o.put("hevc", hevc);
                o.put("largura", width);
                o.put("altura", height);
                o.put("semIdr", noIdr);
                o.put("vps", b64(vps));
                o.put("sps", b64(sps));
                o.put("pps", b64(pps));
                o.put("audioRate", audioRate);
                o.put("audioChannels", audioChannels);
                o.put("audioAsc", b64(audioAsc));
                o.put("qualidade", qualidade);
                o.put("servidorEpochMs",
                        System.currentTimeMillis());
                byte[] payload = o.toString().getBytes(UTF8);
                // Config manda: limpa quadros velhos e recomeca
                // no proximo keyframe (ou ja, se intra-refresh).
                queue.clear();
                queuedBytes = 0;
                noIdrKnown = noIdr;
                needKey = !noIdr;
                configSent = true;
                offer(new RelayMsg(1, false, 0,
                        System.currentTimeMillis(), payload));
            } catch (Exception ignored) {}
        }

        @Override public void onRelayFrame(byte[] frame,
                boolean keyFrame, long ptsUs, long captureMs) {
            if (closed || !configSent) return;
            if (needKey && !keyFrame && !noIdrKnown) {
                framesDropped++;
                return;
            }
            if (keyFrame || noIdrKnown) needKey = false;
            framesOffered++;
            RelayMsg m = new RelayMsg(2, keyFrame, ptsUs,
                    captureMs, frame);
            if (queuedBytes > 3000000L || !offer(m)) {
                dropToKey("video");
                if (keyFrame) {
                    needKey = false;
                    offer(m);
                }
            }
        }

        @Override public void onRelayAudio(byte[] frame,
                                           long captureMs) {
            if (closed || !configSent || !wantAudio) return;
            if (needKey && !noIdrKnown) {
                audioDropped++;
                return;
            }
            RelayMsg m = new RelayMsg(3, false, 0,
                    captureMs, frame);
            if (!offer(m)) audioDropped++;
        }
    }

    private static String b64(byte[] b) {
        return b == null ? ""
                : Base64.encodeToString(b, Base64.NO_WRAP);
    }

    private static void requestRelayKeyframe(int canal) {
        Context ctx = appCtx;
        if (ctx == null) return;
        long now = System.currentTimeMillis();
        Long last = LAST_KEY_REQ.get(canal);
        if (last != null && now - last < 5000L) return;
        LAST_KEY_REQ.put(canal, now);
        int ch = canal - 1;
        String ip = prefs(ctx).getString("cam_ch" + ch + "_ip", "");
        if (ip.isEmpty()) return;
        Onvif.requestKeyframe(ip,
                prefs(ctx).getInt("ch" + ch + "_onvifPort", 5000),
                prefs(ctx).getString("cam_ch" + ch + "_user",
                        "admin"),
                prefs(ctx).getString("cam_ch" + ch + "_pass", ""),
                "[relay canal " + canal + "]");
    }

    private static void handleQuadros(Socket s, OutputStream out,
                                      String query)
            throws Exception {
        int canal = 1;
        try {
            canal = Integer.parseInt(queryParam(query, "canal"));
        } catch (Exception ignored) {}
        canal = Math.max(1, Math.min(10, canal));
        String viewerId = queryParam(query, "viewerId");
        boolean wantAudio = "1".equals(queryParam(query, "audio"));
        // Grade pede fluida; tela cheia (audio) e sempre
        // principal. Viewer antigo nao manda o parametro e
        // continua no principal, como antes.
        boolean querFluida = "fluida".equals(
                queryParam(query, "qualidade")) && !wantAudio;
        Long visto = VIEWERS.get(viewerId);
        if (!transmitting() || visto == null
                || System.currentTimeMillis() - visto > 90000L) {
            sendJson(out, 409, "{\"erro\":\"sem transmissao/"
                    + "espectador; peca /live/wake antes\"}");
            return;
        }
        CamRecorder.Session ses = CamRecorder.session(canal - 1);
        if (!ses.recordDesiredAlive()) {
            if (ses.wantRecord && ses.threadAlive) {
                sendJson(out, 409, "{\"erro\":\"sessao "
                        + "reconectando, tente de novo\"}");
            } else {
                sendJson(out, 404, "{\"erro\":\"canal nao esta "
                        + "gravando agora\"}");
            }
            return;
        }
        try { s.setTcpNoDelay(true); } catch (Exception ignored) {}
        try { s.setSoTimeout(0); } catch (Exception ignored) {}
        String head = "HTTP/1.1 200 OK\r\n"
                + "Content-Type: application/octet-stream\r\n"
                + "X-NVCAT-Relay: 1\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(UTF8));
        out.flush();
        RelayClient client = new RelayClient(canal, wantAudio, s);
        RELAYS.add(client);
        if (querFluida
                && CamRecorder.fluidaInCooldown(canal - 1)) {
            DiagLog.log("Ao vivo relay canal " + canal
                    + ": fluida em espera apos falha recente; "
                    + "grade usa principal por enquanto.");
            querFluida = false;
        }
        if (querFluida) {
            client.qualidade = "fluida";
            client.fonteFluida = true;
            CamRecorder.addFluidaListener(appCtx, canal - 1,
                    client);
        } else {
            CamRecorder.addRelayListener(canal - 1, client);
            requestRelayKeyframe(canal);
        }
        long started = System.currentTimeMillis();
        long sentVideo = 0, sentAudio = 0, sentBytes = 0;
        long lastPing = System.currentTimeMillis();
        DiagLog.log("Ao vivo relay canal " + canal
                + ": Viewer conectado (qualidade="
                + client.qualidade + ", audio=" + wantAudio
                + ", espectadoresRelay="
                + CamRecorder.relayListenerCount(canal - 1)
                + ", espectadoresGrade="
                + CamRecorder.fluidaListenerCount(canal - 1)
                + ").");
        try {
            DataOutputStream dos = new DataOutputStream(out);
            while (!client.closed && listening && transmitting()) {
                Long v = VIEWERS.get(viewerId);
                if (v == null
                        || System.currentTimeMillis() - v > 90000L)
                    break;
                if (!CamRecorder.session(canal - 1)
                        .recordDesiredAlive())
                    break;
                RelayMsg m = client.queue.poll(1000,
                        TimeUnit.MILLISECONDS);
                long now = System.currentTimeMillis();
                // Fallback honesto da fluida: secundario falhou
                // ou nao entregou video em 8s -> mesma conexao
                // passa a receber o principal (grade nao fica
                // preta esperando o secundario).
                if (client.fonteFluida && sentVideo == 0
                        && (CamRecorder.fluidaFailedAtMs(canal - 1)
                                >= started
                            || now - started > 8000L)) {
                    DiagLog.log("Ao vivo relay canal " + canal
                            + ": fluida sem video (falha="
                            + (CamRecorder.fluidaFailedAtMs(
                                    canal - 1) >= started)
                            + "); caindo p/ principal nesta "
                            + "conexao.");
                    CamRecorder.removeFluidaListener(canal - 1,
                            client);
                    client.fonteFluida = false;
                    client.qualidade = "principal";
                    client.queue.clear();
                    client.queuedBytes = 0;
                    client.configSent = false;
                    client.needKey = true;
                    CamRecorder.addRelayListener(canal - 1, client);
                    requestRelayKeyframe(canal);
                    continue;
                }
                if (m == null) {
                    if (now - lastPing >= 5000L) {
                        m = new RelayMsg(4, false, 0, now,
                                new byte[0]);
                        lastPing = now;
                    } else {
                        continue;
                    }
                } else {
                    client.queuedBytes = Math.max(0,
                            client.queuedBytes - m.payload.length);
                }
                dos.writeByte(m.type);
                dos.writeByte(m.key ? 1 : 0);
                dos.writeShort(0);
                dos.writeLong(m.ptsUs);
                dos.writeLong(m.captureMs);
                dos.writeInt(m.payload.length);
                if (m.payload.length > 0)
                    dos.write(m.payload);
                dos.flush();
                sentBytes += 24L + m.payload.length;
                if (m.type == 2) sentVideo++;
                else if (m.type == 3) sentAudio++;
            }
        } catch (Exception e) {
            DiagLog.log("Ao vivo relay canal " + canal
                    + ": conexao encerrou ("
                    + e.getClass().getSimpleName() + ").");
        } finally {
            if (client.fonteFluida)
                CamRecorder.removeFluidaListener(canal - 1, client);
            else
                CamRecorder.removeRelayListener(canal - 1, client);
            RELAYS.remove(client);
            client.close();
            DiagLog.log("Ao vivo relay canal " + canal
                    + ": fim qualidade=" + client.qualidade
                    + " apos "
                    + ((System.currentTimeMillis() - started)
                            / 1000L)
                    + "s video=" + sentVideo
                    + " audio=" + sentAudio
                    + " descartados=" + client.framesDropped
                    + " audioDescartados=" + client.audioDropped
                    + " bytes=" + sentBytes + ".");
        }
    }

    // Serve os bytes do segmento aberto a partir de "desde"
    // (tail): o Viewer baixa o comeco, toca com followGrow e
    // vai pedindo o resto conforme o arquivo cresce. Se o
    // arquivo pedido nao e mais o atual (rotacao), devolve o
    // atual desde o zero com X-Arquivo novo -- o Viewer
    // emenda trocando de arquivo.
    private static void handleSegmento(OutputStream out, String query)
            throws Exception {
        int canal = 1;
        long desde = 0;
        try {
            canal = Integer.parseInt(queryParam(query, "canal"));
        } catch (Exception ignored) {}
        try {
            desde = Long.parseLong(queryParam(query, "desde"));
        } catch (Exception ignored) {}
        String arquivoPedido = queryParam(query, "arquivo");
        canal = Math.max(1, Math.min(10, canal));
        CamRecorder.Session ses = CamRecorder.session(canal - 1);
        String path = ses.currentPath;
        if (!transmitting()) {
            sendJson(out, 409, "{\"erro\":\"transmissao desligada; "
                    + "peca /live/wake antes\"}");
            return;
        }
        if (path == null || path.isEmpty()
                || !ses.recorderActive) {
            // Gravacao desejada e sessao viva, mas sem segmento
            // aberto neste instante = virada de segmento.
            // 409 transitorio, nao "nao gravando" (campo
            // 17/12/2026: Viewer declarou camera parada com
            // gravacao ativa).
            if (ses.recordDesiredAlive()) {
                sendJson(out, 409, "{\"erro\":\"rotacao de "
                        + "segmento, tente de novo\"}");
            } else {
                sendJson(out, 404, "{\"erro\":\"canal nao esta "
                        + "gravando agora\"}");
            }
            return;
        }
        File f = new File(path);
        if (!f.isFile()) {
            sendJson(out, 409, "{\"erro\":\"segmento aberto "
                    + "ainda nao existe, tente de novo\"}");
            return;
        }
        String nome = f.getName();
        if (!nome.equals(arquivoPedido)) desde = 0;
        long tamanho = f.length();
        if (desde < 0 || desde > tamanho) desde = 0;
        long inicioMs = segmentStartMs(nome);
        StringBuilder head = new StringBuilder();
        head.append("HTTP/1.1 200 OK\r\n");
        head.append("Content-Type: video/mp4\r\n");
        head.append("Content-Length: ")
                .append(tamanho - desde).append("\r\n");
        head.append("X-Arquivo: ").append(nome).append("\r\n");
        head.append("X-Inicio-EpochMs: ").append(inicioMs)
                .append("\r\n");
        head.append("X-Tamanho: ").append(tamanho).append("\r\n");
        head.append("X-Desde: ").append(desde).append("\r\n");
        head.append("Cache-Control: no-store\r\n");
        head.append("Connection: close\r\n\r\n");
        out.write(head.toString().getBytes(UTF8));
        FileInputStream in = new FileInputStream(f);
        try {
            long skip = desde;
            while (skip > 0) {
                long skipped = in.skip(skip);
                if (skipped <= 0) break;
                skip -= skipped;
            }
            byte[] buf = new byte[65536];
            long restante = tamanho - desde;
            while (restante > 0) {
                int n = in.read(buf, 0,
                        (int) Math.min(buf.length, restante));
                if (n < 0) break;
                out.write(buf, 0, n);
                restante -= n;
            }
        } finally {
            in.close();
        }
    }

    // "2026-12-17_11-43-00.mp4.part" -> epoch ms do inicio.
    static long segmentStartMs(String nome) {
        try {
            String base = nome.replace(".mp4.part", "")
                    .replace(".mp4", "");
            return new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss",
                    Locale.US).parse(base).getTime();
        } catch (Exception e) { return 0; }
    }

    private static void sendJson(OutputStream out, int code,
                                 Object json) throws Exception {
        byte[] raw = json.toString().getBytes(UTF8);
        String head = "HTTP/1.1 " + code + " OK\r\n"
                + "Content-Type: application/json; charset=utf-8\r\n"
                + "Content-Length: " + raw.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(UTF8));
        out.write(raw);
    }

    // ---------- Gravacoes locais de fora (18/12/2026) ----------
    // Pedido do Christian: cliente so com armazenamento
    // local (microSD/pendrive) acessa as gravacoes de fora
    // sem Google Drive, pelo MESMO tunel privado do Ao
    // vivo. Mesmo modelo de autorizacao: so espectador com
    // wake/heartbeat fresco (quem esta na rede privada ou
    // na Wi-Fi da casa e acordou o gravador). Indice leve
    // (dias/canais/segmentos, sem baixar nada) e segmento
    // de 1 min sob demanda, servidos pelo LocalSiteServer
    // (id opaco, so sob raiz de gravacao, sem traversal,
    // sem config/senha de camera).
    private static boolean espectadorFresco(String viewerId) {
        Long visto = VIEWERS.get(viewerId);
        return transmitting() && visto != null
                && System.currentTimeMillis() - visto <= 90000L;
    }

    private static void handleGravacoesIndice(OutputStream out,
                                              String query)
            throws Exception {
        String viewerId = queryParam(query, "viewerId");
        if (appCtx == null || !enabled(appCtx)
                || !espectadorFresco(viewerId)) {
            sendJson(out, 409, "{\"erro\":\"sem transmissao/"
                    + "espectador; peca /live/wake antes\"}");
            return;
        }
        long t0 = System.currentTimeMillis();
        String json = LocalSiteServer.manifestJsonLeve(appCtx);
        DiagLog.log("Gravacoes de fora: indice local servido ("
                + json.length() + " chars em "
                + (System.currentTimeMillis() - t0) + "ms).");
        sendJson(out, 200, json);
    }

    private static void handleGravacoesSegmento(OutputStream out,
            String query, String rangeHeader) throws Exception {
        String viewerId = queryParam(query, "viewerId");
        if (appCtx == null || !enabled(appCtx)
                || !espectadorFresco(viewerId)) {
            sendJson(out, 409, "{\"erro\":\"sem transmissao/"
                    + "espectador; peca /live/wake antes\"}");
            return;
        }
        LocalSiteServer.servirSegmentoRemoto(appCtx, out,
                queryParam(query, "id"), rangeHeader);
    }
}
