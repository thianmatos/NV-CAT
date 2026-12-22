package com.christian.nvcat;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.net.wifi.WifiManager;
import android.os.Environment;
import android.util.Base64;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.MulticastSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

// NVR simples: ate 10 canais ONVIF/RTSP (ex.: Yoosee), H.264/H.265 via
// RTP/UDP, gravando MP4 em segmentos de 5 minutos, sem re-encodar.
public class CamRecorder {
    public static final int MAX_CHANNELS = 10;

    // Conversoes da camera antiga em FILA UNICA serial: duas em
    // paralelo no aparelho fraco disputam codec/memoria, a grande
    // nao termina e a seguinte converte fria sem pre-roll do .orig
    // (verde gravado no arquivo; campo 15/12 05:03). Serializada,
    // cada conversao espera a anterior e usa o .orig contiguo.
    private static final java.util.concurrent.ExecutorService
            CONVERT_QUEUE = java.util.concurrent.Executors
                    .newSingleThreadExecutor();

    public static class Session {
        public volatile boolean running = false;
        public volatile boolean starting = false;
        public volatile boolean threadAlive = false;
        volatile boolean stopFlag = false;
        public volatile String currentFile = "";
        // v0.27: segmento aberto (fMP4) visivel na aba Gravacoes
        // apos o 1o fragmento fechado (~2s), sem atraso de 2 a frente.
        public volatile String currentPath = "";
        public volatile int currentFragments = 0;
        // v0.38: gravador ativo sobrevive a rotacao de segmento
        // (currentPath zera no fechamento/publicacao). So cai
        // quando a gravacao desliga ou a sessao encerra.
        public volatile boolean recorderActive = false;
        public volatile boolean liveOnly = false;
        public volatile String status = "";
        public volatile boolean motionOnly = false;
        int channel = 0;
        boolean cfgHevc;
        byte[] cfgVps, cfgSps, cfgPps;
        int cfgW, cfgH;
        boolean hasConfig = false;
        // v0.41: config pertence a um perfil; nunca entregar a do
        // substream (320x180) para a tela cheia (1280x720).
        volatile String cfgStreamPath = "";
        volatile boolean cfgNoIdr = false;
        // Sockets vivos da sessao, para acordar/fechar na hora ao
        // trocar de tela (antes a thread dormia no timeout UDP e
        // a camera ficava com a sessao RTSP presa).
        volatile Rtsp activeRtsp = null;
        volatile DatagramSocket activeUdp = null;
        volatile String activeRtspUrl = "";
        volatile long lastTeardownAtMs = 0;
        volatile String lastTeardownIp = "";
        volatile String streamPath = "";
        // Arbitragem v0.8: uma sessao RTSP por canal. Gravacao e ao
        // vivo sao desejos independentes sobre a mesma sessao; navegar
        // nao para a gravacao e ligar a gravacao nao derruba o ao vivo.
        volatile boolean wantRecord = false;
        volatile boolean wantLive = false;
        volatile String baseDir = "";
        volatile String camName = "", camIp = "", camUser = "", camPass = "";
        volatile String camMac = "";
        // v0.40: identidade verificada recente (MAC+IP+prova de
        // senha). A grade confirmou a camera 4 segundos antes e a
        // tela cheia re-verificava do zero: o ONVIF dela travou,
        // 25s de timeouts em todas as portas/modos, sessao morta
        // "decodificando" para sempre. Com verificacao recente do
        // MESMO canal/IP/credencial, a sessao nova reusa e confere
        // em segundo plano; divergencia derruba a sessao.
        volatile String verifiedMac = "";
        volatile String verifiedIp = "";
        volatile int verifiedCredHash = 0;
        volatile long verifiedAtMs = 0;
        volatile long passwordProofAtMs = 0;
        // Ao vivo sem MAC lido (ONVIF travado): imagem abre com a
        // prova de senha, mas NADA grava ate a identidade confirmar
        // em segundo plano.
        volatile boolean identityPending = false;
        volatile boolean identityVerifyRunning = false;
        volatile String recordStream = "", liveStream = "";
        // v0.85: audio da camera. Nasce MUTADO; o botao do painel
        // ao vivo desmuta. audioAvailable = SDP tinha trilha de
        // audio suportada e o SETUP dela foi aceito.
        public volatile boolean audioMuted = true;
        public volatile boolean audioAvailable = false;
        public volatile String audioCodec = "";
        volatile AudioPipe audioPipe = null;
        // Config AAC p/ relay direto (Viewer fora de casa).
        volatile int relayAudioRate = 0;
        volatile int relayAudioChannels = 0;
        volatile byte[] relayAudioAsc = null;
        volatile int generation = 0;
        public volatile long lastFrameAt = 0;
        public volatile long framesReceived = 0;
        public boolean online() {
            return threadAlive && lastFrameAt > 0
                    && System.currentTimeMillis() - lastFrameAt < 10000;
        }
        // v0.33: "gravando" de verdade = desejo + sessao viva +
        // segmento aberto. Status de card/contador deriva disto,
        // nunca de texto guardado (ficava "gravando" apos parar).
        public boolean recordingNow() {
            return wantRecord && !liveOnly && threadAlive && !stopFlag
                    && (recorderActive
                            || (currentPath != null && !currentPath.isEmpty()));
        }
        public boolean recordDesiredAlive() {
            return wantRecord && !liveOnly && threadAlive && !stopFlag;
        }
        volatile Context appContext;
        final StringBuilder logBuf = new StringBuilder();
    }

    private static final Session[] SESSIONS = new Session[MAX_CHANNELS];
    static {
        for (int i = 0; i < MAX_CHANNELS; i++) SESSIONS[i] = new Session();
    }

    public static void setAudioMuted(int channel, boolean muted) {
        Session s = session(channel);
        s.audioMuted = muted;
        AudioPipe pipe = s.audioPipe;
        if (pipe != null) pipe.setMuted(muted);
        DiagLog.log("[canal " + (channel + 1) + "] Audio ao vivo "
                + (muted ? "MUTADO" : "LIGADO") + ".");
    }
    public static boolean isAudioMuted(int channel) {
        return session(channel).audioMuted;
    }
    public static boolean audioAvailable(int channel) {
        return session(channel).audioAvailable;
    }

    // v0.90: passo PTZ na sessao RTSP viva deste IP (ao vivo ou
    // gravacao, tanto faz: e a mesma sessao autenticada).
    // Retorna CSeq enviado, ou -1 sem sessao tocando (grade sem
    // sessao, UDP, camera offline) p/ o chamador cair no ONVIF.
    public static int ptzSessionStep(String ip, String user,
                                     String pass, String dir) {
        // v0.92: DESATIVADO. Na v0.91 ptzCmd nesta sessao fez a
        // camera fechar o TCP do video. PTZ agora vai na sessao
        // de controle paralela (Onvif.runControlPtz). Nunca
        // mandar ptzCmd na sessao do ao vivo de novo.
        if (true) return -1;
        for (int i = 0; i < MAX_CHANNELS; i++) {
            Session s = SESSIONS[i];
            Rtsp r = s.activeRtsp;
            if (r == null || !r.playing || !r.interleaved) continue;
            if (ip == null || !ip.equals(s.camIp)) continue;
            String url = s.activeRtspUrl;
            if (url == null || url.isEmpty()) continue;
            return r.sendPtzCmd(url, dir, user, pass);
        }
        return -1;
    }

    // Ultima resposta de PTZ na sessao ("cseq|RTSP/1.0 ..."),
    // consumida pelo leitor interleaved; "" se nenhuma ainda.
    public static String ptzSessionLastResponse(String ip) {
        for (int i = 0; i < MAX_CHANNELS; i++) {
            Session s = SESSIONS[i];
            Rtsp r = s.activeRtsp;
            if (r != null && ip != null && ip.equals(s.camIp))
                return r.lastPtzResponse;
        }
        return "";
    }

    public static Session session(int channel) {
        return SESSIONS[Math.max(0, Math.min(MAX_CHANNELS - 1, channel))];
    }

    public static String log(int channel) {
        Session session = session(channel);
        synchronized (session.logBuf) { return session.logBuf.toString(); }
    }

    private static void log(Session session, String line) {
        DiagLog.log("[canal " + (session.channel + 1) + "] " + line);
        synchronized (session.logBuf) {
            session.logBuf.append(new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()))
                    .append("  ").append(line).append("\n");
            if (session.logBuf.length() > 200000)
                session.logBuf.delete(0, session.logBuf.length() - 200000);
        }
    }

    // v0.39: arvore de pastas (local + publica MediaStore) levava
    // ~14s no loop de quadros entre a decisao de gravar e o
    // gravador criado -- quadros perdidos. Agora: cache por
    // canal/dia e criacao em thread propria, pre-criada assim que
    // a identidade confirma (antes dos quadros); o escritor abre
    // imediatamente so com o mkdir local.
    private static final java.util.Set<String> TREE_CACHE =
            java.util.Collections.synchronizedSet(
                    new java.util.HashSet<String>());

    private static void precreateTreeAsync(final Session session,
            final String name, final File dynBase) {
        if (session.camMac == null || session.camMac.isEmpty()) return;
        final String key = dynBase.getAbsolutePath() + "|"
                + session.channel + "|" + session.camMac + "|"
                + StorageProtocol.dayName(System.currentTimeMillis());
        if (!TREE_CACHE.add(key)) return;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    StorageProtocol.ensureReadme(dynBase);
                    StorageProtocol.ensureTree(dynBase, session.channel,
                            name, session.camMac,
                            System.currentTimeMillis());
                    if (session.appContext != null
                            && NvrService.publicMode(session.appContext)) {
                        String tree = PublicStorage.ensureTree(
                                session.appContext, session.channel,
                                name, session.camMac);
                        log(session, "Pastas de gravacao (pre-criadas): "
                                + tree);
                    }
                } catch (Exception e) {
                    TREE_CACHE.remove(key);
                    log(session, "Pre-criar pastas falhou: " + e);
                }
            }
        }, "nvcat-tree").start();
    }

    // Pedido de gravacao (NvrService). Se ja ha sessao ao vivo no
    // mesmo stream, ela vira gravacao sem reconectar; se esta no
    // substream, faz handover limpo para o stream principal uma vez.
    public static void start(final Context ctx, final int channel, final String name,
                             final String ip, final String user, final String pass,
                             final String stream, final String baseDir) {
        final Session session = session(channel);
        session.channel = channel;
        session.appContext = ctx.getApplicationContext();
        session.wantRecord = true;
        session.baseDir = baseDir == null ? "" : baseDir;
        session.camName = name; session.camIp = ip;
        session.camUser = user; session.camPass = pass;
        session.recordStream = stream == null ? "" : stream;
        if (session.threadAlive) {
            // v0.28: sessao morrendo (saiu da aba ao vivo e voltou
            // rapido): stopFlag ligado mas thread ainda viva. Sem
            // relancar, ninguem sobe de novo e a grade fica preta
            // "decodificando" para sempre.
            if (session.stopFlag) {
                log(session, "Gravacao pedida com sessao encerrando; "
                        + "relancando ao terminar o fechamento.");
                restartSession(ctx, channel);
                return;
            }
            if (!session.liveOnly) return; // ja gravando: compartilha
            if (session.recordStream.equals(session.streamPath)) {
                session.liveOnly = false;
                log(session, "Gravacao assumiu a sessao ao vivo (sem reconectar).");
                return;
            }
            log(session, "Gravacao pede o stream principal; handover do ao vivo "
                    + session.streamPath + " -> " + session.recordStream);
            restartSession(ctx, channel);
            return;
        }
        session.liveOnly = false;
        launch(ctx, channel, name, ip, user, pass, stream);
    }

    private static void launch(final Context ctx, final int channel, final String name,
                               final String ip, final String user, final String pass,
                               final String stream) {
        final Session session = session(channel);
        session.channel = channel;
        synchronized (session) {
            if (session.threadAlive && session.stopFlag) {
                // Pedido chegou durante o fechamento: espera a
                // thread morrer e relanca uma unica vez.
                restartSession(ctx, channel);
                return;
            }
            if (session.threadAlive || session.running || session.starting) return;
            session.starting = true;
            session.status = "conectando\u2026";
            session.threadAlive = true;
            session.stopFlag = false;
            session.streamPath = stream == null ? "" : stream;
            session.hasConfig = false;
            session.cfgStreamPath = "";
        }
        log(session, "Sessao lancada (" + session.streamPath + ", gravacao="
                + session.wantRecord + ", ao vivo=" + session.wantLive + ").");
        new Thread(new Runnable() {
            @Override public void run() {
                String currentIp = ip;
                String curUser = user;
                String curPass = pass;
                int failCount = 0;
                while (!session.stopFlag) {
                    // Editar a camera atualiza session.camUser/camPass,
                    // mas esta thread nasceu com os valores antigos
                    // capturados (campo 17/12: senha nova editada e o
                    // canal seguiu tentando a velha). Recarrega a cada
                    // volta do loop.
                    if (!curPass.equals(session.camPass)
                            || !curUser.equals(session.camUser)) {
                        curUser = session.camUser;
                        curPass = session.camPass;
                        log(session, "Credenciais atualizadas pela "
                                + "edicao; usando as novas.");
                    }
                    boolean recordFailed = false;
                    long streamedFrames = 0;
                    if (currentIp == null || currentIp.trim().isEmpty()) {
                        log(session, "IP do canal vazio \u2014 indo direto para a varredura...");
                    } else {
                        long framesBefore = session.framesReceived;
                        try {
                            record(session, ctx, name, currentIp, curUser, curPass, stream,
                                    session.baseDir);
                            failCount = 0;
                        } catch (Exception e) {
                            recordFailed = true;
                            streamedFrames = session.framesReceived
                                    - framesBefore;
                            if (!session.stopFlag) {
                                log(session, "Conex\u00e3o caiu: " + e.getMessage());
                                session.status = "erro: " + e.getMessage();
                            }
                            failCount++;
                        }
                    }
                    session.running = false;
                    session.currentFile = "";
                    session.currentPath = "";
                    session.currentFragments = 0;
                    session.recorderActive = false;
                    if (session.stopFlag) break;
                    if (!session.wantRecord && !session.wantLive) break;
                    log(session, "Procurando a c\u00e2mera na rede para reconectar...");
                    String found = findCameraIp(ctx, session, channel, currentIp, curUser, curPass);
                    if (found != null && !found.isEmpty()) {
                        if (!found.equals(currentIp)) {
                            log(session, "C\u00e2mera encontrada em novo IP: " + found);
                            currentIp = found;
                            ctx.getSharedPreferences("nvcat", Context.MODE_PRIVATE).edit()
                                    .putString("cam_ch" + channel + "_ip", found).apply();
                        }
                        // Camera confirmada (MAC + DESCRIBE 200 na
                        // descoberta) depois de uma sessao que
                        // transmitiu de verdade: reconecta JA, sem a
                        // espera fixa de 5s que so aumentava o buraco
                        // (campo 15/12). Sessao que caiu logo no
                        // comeco mantem o backoff: camera que aceita
                        // DESCRIBE mas nao sustenta PLAY nao pode
                        // virar loop de reconexao martelando.
                        if (!recordFailed || streamedFrames >= 150) {
                            failCount = 0;
                            log(session, "C\u00e2mera confirmada; "
                                    + "reconectando j\u00e1, sem espera.");
                            continue;
                        }
                    }
                    int waitSec = Math.min(60, 5 * (1 << Math.min(failCount, 3)));
                    log(session, "Proxima tentativa em " + waitSec + "s...");
                    session.status = "reconectando em " + waitSec + "s";
                    for (int i = 0; i < waitSec * 2 && !session.stopFlag; i++) {
                        try { Thread.sleep(500); } catch (InterruptedException ignored) {}
                    }
                }
                session.running = false;
                session.starting = false;
                session.threadAlive = false;
                session.currentFile = "";
                session.currentPath = "";
                session.currentFragments = 0;
                session.recorderActive = false;
                session.status = "";
                log(session, session.wantRecord
                        ? "Sess\u00e3o encerrada (handover ou parada)."
                        : "Sess\u00e3o encerrada.");
                // v0.28: desejo (ao vivo/gravacao) pode ter voltado
                // enquanto a sessao fechava (troca rapida de aba).
                // Relanca aqui tambem; a guarda do launch impede
                // duplicar com o restartSession que estiver esperando.
                if (session.wantRecord || session.wantLive) {
                    log(session, "Desejo ativo apos fechamento; relancando sessao.");
                    session.liveOnly = !session.wantRecord;
                    String s2 = session.wantRecord ? session.recordStream
                            : session.liveStream;
                    launch(session.appContext != null
                                    ? session.appContext : ctx,
                            channel, session.camName, session.camIp,
                            session.camUser, session.camPass, s2);
                }
            }
        }).start();
    }

    // Handover limpo: encerra a sessao atual e relanca uma unica vez
    // com os desejos (gravacao/ao vivo) preservados. Geracao evita
    // relancamento duplicado se dois pedidos chegarem juntos.
    private static void restartSession(final Context ctx, final int channel) {
        final Session session = session(channel);
        final int gen = ++session.generation;
        session.stopFlag = true;
        new Thread(new Runnable() {
            @Override public void run() {
                for (int i = 0; i < 60 && session.threadAlive; i++) {
                    try { Thread.sleep(250); } catch (Exception ignored) {}
                }
                if (gen != session.generation) return;
                if (!session.wantRecord && !session.wantLive) return;
                session.liveOnly = !session.wantRecord;
                String stream = session.wantRecord ? session.recordStream
                        : session.liveStream;
                launch(ctx, channel, session.camName, session.camIp,
                        session.camUser, session.camPass, stream);
            }
        }).start();
    }

    // v0.54: interruptor manual legado do canal (Editar).
    static boolean manualLegacy(Session session) {
        try {
            return session.appContext != null
                    && session.appContext.getSharedPreferences(
                            "nvcat", Context.MODE_PRIVATE)
                            .getBoolean("ch" + session.channel
                                    + "_legacy", false);
        } catch (Exception e) { return false; }
    }

    public interface FrameListener {
        void onConfig(boolean hevc, byte[] vps, byte[] sps, byte[] pps,
                      int width, int height, boolean noIdrKnown);
        void onFrame(byte[] frame, boolean keyFrame, long ptsUs);
    }

    private static final FrameListener[] LISTENERS = new FrameListener[MAX_CHANNELS];

    // Relay direto de quadros (17/12/2026, ordem do Christian
    // apos atraso grande vs Yoosee): tap SEPARADO do listener
    // da interface. Quem assina recebe os mesmos quadros
    // Annex-B que a sessao ja montou + AAC ja codificado,
    // sem nova conexao com a camera e sem tocar gravacao,
    // identidade, muxer ou player local. Callback roda na
    // thread da sessao: implementacao TEM que ser nao
    // bloqueante (fila limitada + descarte no LiveServer).
    public interface RelayListener {
        void onRelayConfig(boolean hevc, byte[] vps, byte[] sps,
                           byte[] pps, int width, int height,
                           boolean noIdrKnown, int audioRate,
                           int audioChannels, byte[] audioAsc);
        void onRelayFrame(byte[] frame, boolean keyFrame,
                          long ptsUs, long captureMs);
        void onRelayAudio(byte[] frame, long captureMs);
    }

    private static final java.util.List<RelayListener>[]
            RELAY_LISTENERS = new java.util.List[MAX_CHANNELS];
    static {
        for (int i = 0; i < MAX_CHANNELS; i++)
            RELAY_LISTENERS[i] =
                    new java.util.concurrent.CopyOnWriteArrayList
                            <RelayListener>();
    }

    public static void addRelayListener(int channel,
                                        RelayListener listener) {
        int ch = Math.max(0, Math.min(MAX_CHANNELS - 1, channel));
        if (listener == null) return;
        if (!RELAY_LISTENERS[ch].contains(listener))
            RELAY_LISTENERS[ch].add(listener);
        Session session = session(ch);
        if (session.hasConfig) {
            try {
                listener.onRelayConfig(session.cfgHevc,
                        session.cfgVps, session.cfgSps,
                        session.cfgPps, session.cfgW,
                        session.cfgH,
                        session.cfgNoIdr
                                || (!session.cfgHevc
                                        && manualLegacy(session)),
                        session.relayAudioRate,
                        session.relayAudioChannels,
                        session.relayAudioAsc);
            } catch (Throwable ignored) {}
        }
    }

    public static void removeRelayListener(int channel,
                                           RelayListener listener) {
        int ch = Math.max(0, Math.min(MAX_CHANNELS - 1, channel));
        RELAY_LISTENERS[ch].remove(listener);
    }

    public static int relayListenerCount(int channel) {
        int ch = Math.max(0, Math.min(MAX_CHANNELS - 1, channel));
        return RELAY_LISTENERS[ch].size();
    }

    private static void notifyRelayConfig(Session session,
            boolean hevc, byte[] vps, byte[] sps, byte[] pps,
            int w, int h, boolean noIdrKnown) {
        for (RelayListener l : RELAY_LISTENERS[session.channel]) {
            try {
                l.onRelayConfig(hevc, vps, sps, pps, w, h,
                        noIdrKnown, session.relayAudioRate,
                        session.relayAudioChannels,
                        session.relayAudioAsc);
            } catch (Throwable ignored) {}
        }
    }

    private static void notifyRelayFrame(Session session,
            byte[] frame, boolean keyFrame, long ptsUs) {
        if (RELAY_LISTENERS[session.channel].isEmpty()) return;
        long captureMs = System.currentTimeMillis();
        for (RelayListener l : RELAY_LISTENERS[session.channel]) {
            try {
                l.onRelayFrame(frame, keyFrame, ptsUs, captureMs);
            } catch (Throwable ignored) {}
        }
    }

    private static void notifyRelayAudio(Session session,
                                         byte[] frame) {
        if (RELAY_LISTENERS[session.channel].isEmpty()) return;
        long captureMs = System.currentTimeMillis();
        for (RelayListener l : RELAY_LISTENERS[session.channel]) {
            try { l.onRelayAudio(frame, captureMs); }
            catch (Throwable ignored) {}
        }
    }


    // ---------- Qualidade Fluida do multicam (v1.77) ----------
    // Pedido do Christian 17/12/2026: "No multicam a resolucao
    // nao precisa estar tao alta". A GRADE do Viewer passa a
    // receber o stream secundario (/onvif2, caminho configurado
    // em Editar camera) por uma sessao RTSP separada e sob
    // demanda: so existe enquanto houver espectador de grade
    // no canal (+10s de folga), nunca grava, nunca toca a
    // sessao principal/identidade/Drive/alarme/PTZ. Tela cheia
    // continua no principal (tap da sessao de gravacao). Se o
    // secundario falhar, o LiveServer cai p/ o principal na
    // mesma conexao e este canal entra em espera de 60s antes
    // de tentar de novo (nunca martelar a camera). Identidade:
    // so abre com a sessao principal viva (MAC+senha ja provados
    // nela) usando o mesmo IP/credenciais ja provados; o
    // DESCRIBE do secundario prova a senha de novo. Senha nunca
    // sai do gravador nem vai p/ log.
    private static class FluidaState {
        volatile boolean threadAlive = false;
        volatile boolean ready = false;
        volatile long lastFrameAt = 0;
        volatile long failedAtMs = 0;
        volatile long emptySinceMs = 0;
        volatile boolean hevc = false;
        volatile byte[] vps, sps, pps;
        volatile int w = 0, h = 0;
        volatile boolean noIdr = false;
        volatile boolean hasConfig = false;
        volatile java.net.Socket socket = null;
    }

    private static final java.util.List<RelayListener>[]
            FLUIDA_LISTENERS = new java.util.List[MAX_CHANNELS];
    private static final FluidaState[] FLUIDA =
            new FluidaState[MAX_CHANNELS];
    static {
        for (int i = 0; i < MAX_CHANNELS; i++) {
            FLUIDA_LISTENERS[i] =
                    new java.util.concurrent.CopyOnWriteArrayList
                            <RelayListener>();
            FLUIDA[i] = new FluidaState();
        }
    }

    public static int fluidaListenerCount(int channel) {
        int ch = Math.max(0, Math.min(MAX_CHANNELS - 1, channel));
        return FLUIDA_LISTENERS[ch].size();
    }

    public static boolean fluidaReady(int channel) {
        int ch = Math.max(0, Math.min(MAX_CHANNELS - 1, channel));
        FluidaState f = FLUIDA[ch];
        return f.ready && f.lastFrameAt > 0
                && System.currentTimeMillis() - f.lastFrameAt
                        < 10000L;
    }

    public static boolean fluidaActive(int channel) {
        int ch = Math.max(0, Math.min(MAX_CHANNELS - 1, channel));
        return FLUIDA[ch].threadAlive;
    }

    public static String fluidaResolution(int channel) {
        int ch = Math.max(0, Math.min(MAX_CHANNELS - 1, channel));
        FluidaState f = FLUIDA[ch];
        return f.hasConfig && f.w > 0 ? f.w + "x" + f.h : "";
    }

    // Falha recente = nao tentar de novo ja (LiveServer usa o
    // principal enquanto isso).
    public static boolean fluidaInCooldown(int channel) {
        int ch = Math.max(0, Math.min(MAX_CHANNELS - 1, channel));
        FluidaState f = FLUIDA[ch];
        return !f.threadAlive && f.failedAtMs > 0
                && System.currentTimeMillis() - f.failedAtMs
                        < 60000L;
    }

    public static long fluidaFailedAtMs(int channel) {
        int ch = Math.max(0, Math.min(MAX_CHANNELS - 1, channel));
        return FLUIDA[ch].failedAtMs;
    }

    // Registra espectador de grade e acorda a sessao secundaria
    // se preciso. Config ja conhecida e entregue na hora.
    public static void addFluidaListener(Context ctx, int channel,
                                         RelayListener listener) {
        int ch = Math.max(0, Math.min(MAX_CHANNELS - 1, channel));
        if (listener == null) return;
        if (!FLUIDA_LISTENERS[ch].contains(listener))
            FLUIDA_LISTENERS[ch].add(listener);
        FluidaState f = FLUIDA[ch];
        f.emptySinceMs = 0;
        if (f.hasConfig) {
            try {
                listener.onRelayConfig(f.hevc, f.vps, f.sps, f.pps,
                        f.w, f.h, f.noIdr, 0, 0, null);
            } catch (Throwable ignored) {}
        }
        ensureFluidaThread(ctx, ch);
    }

    public static void removeFluidaListener(int channel,
                                            RelayListener listener) {
        int ch = Math.max(0, Math.min(MAX_CHANNELS - 1, channel));
        FLUIDA_LISTENERS[ch].remove(listener);
        if (FLUIDA_LISTENERS[ch].isEmpty())
            FLUIDA[ch].emptySinceMs = System.currentTimeMillis();
    }

    public static void stopAllFluida(String why) {
        for (int ch = 0; ch < MAX_CHANNELS; ch++) {
            FLUIDA_LISTENERS[ch].clear();
            FluidaState f = FLUIDA[ch];
            // Sem folga: parada forcada nao vira "falha".
            f.emptySinceMs = System.currentTimeMillis() - 20000L;
            java.net.Socket s = f.socket;
            if (s != null) {
                try { s.close(); } catch (Exception ignored) {}
            }
        }
        DiagLog.log("Ao vivo fluida: sessoes secundarias "
                + "encerrando (" + why + ").");
    }

    private static void ensureFluidaThread(final Context ctx,
                                           final int ch) {
        final FluidaState f = FLUIDA[ch];
        synchronized (f) {
            if (f.threadAlive) return;
            f.threadAlive = true;
        }
        final Context app = ctx == null ? null
                : ctx.getApplicationContext();
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    fluidaLoop(app, ch, f);
                } finally {
                    synchronized (f) { f.threadAlive = false; }
                    f.ready = false;
                    f.socket = null;
                }
            }
        }, "nvcat-fluida-canal" + (ch + 1));
        t.setDaemon(true);
        t.start();
    }

    private static boolean fluidaWanted(int ch, FluidaState f) {
        if (!FLUIDA_LISTENERS[ch].isEmpty()) return true;
        return f.emptySinceMs > 0
                && System.currentTimeMillis() - f.emptySinceMs
                        < 10000L;
    }

    private static void fluidaLoop(Context ctx, int ch,
                                   FluidaState f) {
        Session session = session(ch);
        String tag = "[canal " + (ch + 1) + " fluida] ";
        if (ctx == null) {
            f.failedAtMs = System.currentTimeMillis();
            DiagLog.log(tag + "sem contexto; grade usa principal.");
            return;
        }
        android.content.SharedPreferences prefs =
                ctx.getSharedPreferences("nvcat",
                        Context.MODE_PRIVATE);
        String ip = prefs.getString("cam_ch" + ch + "_ip", "");
        String user = prefs.getString("cam_ch" + ch + "_user",
                "admin");
        String pass = prefs.getString("cam_ch" + ch + "_pass", "");
        String pathSub = prefs.getString("ch" + ch + "_pathSub",
                "/onvif2");
        String pathMain = prefs.getString("ch" + ch + "_pathMain",
                "/onvif1");
        if (pathSub == null) pathSub = "";
        pathSub = pathSub.trim();
        if (!pathSub.isEmpty() && !pathSub.startsWith("/"))
            pathSub = "/" + pathSub;
        if (ip == null || ip.trim().isEmpty()
                || pathSub.isEmpty()
                || pathSub.equals(pathMain)) {
            f.failedAtMs = System.currentTimeMillis();
            DiagLog.log(tag + "sem stream secundario valido ("
                    + "caminho='" + pathSub + "'); grade usa "
                    + "principal.");
            return;
        }
        if (!session.recordDesiredAlive()) {
            f.failedAtMs = System.currentTimeMillis();
            DiagLog.log(tag + "sessao principal nao esta "
                    + "gravando; nao abro secundaria.");
            return;
        }
        String url = "rtsp://" + ip + ":554" + pathSub;
        Rtsp rtsp = null;
        long started = System.currentTimeMillis();
        long frames = 0, bytes = 0;
        try {
            DiagLog.log(tag + "abrindo sessao secundaria "
                    + sanitizeUrl(url) + " (grade/multicam; "
                    + "principal e gravacao intactos).");
            int prefKind = prefs.getInt(
                    "cam_ch" + ch + "_describe_kind", -1);
            java.util.List<Variant> variants =
                    buildDescribeVariants(url, ip, user, pass,
                            prefKind);
            // So as formas mais provaveis: secundario e
            // opcional, nao vale varrer a escada inteira
            // martelando a camera; falhou, grade usa principal.
            if (variants.size() > 3)
                variants = variants.subList(0, 3);
            DescribeResult dr = describeWithFallbacks(session, ctx,
                    ip, url, user, pass, variants);
            rtsp = dr.rtsp;
            f.socket = rtsp.socket;
            url = normalizeSetupBase(dr.uri, ip);
            rtsp.base = url;
            String resp = dr.resp;
            String sdp = resp.substring(resp.indexOf("\n\n") + 2);
            boolean hevc = sdp.toUpperCase(Locale.US)
                    .contains("H265")
                    || sdp.toUpperCase(Locale.US).contains("HEVC");
            String control = null;
            byte[] vps = null, sps = null, pps = null;
            boolean inVideo = false;
            for (String l : sdp.split("\n")) {
                l = l.trim();
                if (l.startsWith("m=video")) inVideo = true;
                else if (l.startsWith("m=")) inVideo = false;
                if (!inVideo) continue;
                if (l.startsWith("a=control:"))
                    control = l.substring(10).trim();
                if (l.contains("sprop-vps="))
                    vps = decodeSprop(l.substring(
                            l.indexOf("sprop-vps=") + 10));
                if (l.contains("sprop-sps="))
                    sps = decodeSprop(l.substring(
                            l.indexOf("sprop-sps=") + 10));
                if (l.contains("sprop-pps="))
                    pps = decodeSprop(l.substring(
                            l.indexOf("sprop-pps=") + 10));
                if (l.contains("sprop-parameter-sets=")) {
                    String v = l.substring(l.indexOf(
                            "sprop-parameter-sets=") + 21)
                            .split(";")[0].trim();
                    String[] parts = v.split(",");
                    if (parts.length >= 3) {
                        vps = decodeSprop(parts[0]);
                        sps = decodeSprop(parts[1]);
                        pps = decodeSprop(parts[2]);
                    } else if (parts.length >= 2) {
                        sps = decodeSprop(parts[0]);
                        pps = decodeSprop(parts[1]);
                    }
                }
            }
            String trackUrl = trackUrlFor(url, control, ip);
            DiagLog.log(tag + "SETUP secundario em "
                    + sanitizeUrl(trackUrl) + " (control="
                    + (control == null ? "-" : control) + ").");
            // Digest refeito por metodo/uri, como na principal.
            fluidaDigest(rtsp, user, pass, "SETUP", trackUrl);
            String setup = rtsp.request("SETUP", trackUrl,
                    "Transport: RTP/AVP/TCP;unicast;"
                            + "interleaved=0-1\r\n");
            if (setup.contains("400")) {
                invalidateDescribePref(ctx, ch);
                String absTrack = trackUrlFor(
                        "rtsp://" + ip + ":554" + pathSub, control, ip);
                if (!absTrack.equals(trackUrl)) {
                    trackUrl = absTrack;
                    url = normalizeSetupBase(
                            "rtsp://" + ip + ":554" + pathSub, ip);
                    rtsp.base = url;
                    fluidaDigest(rtsp, user, pass, "SETUP", trackUrl);
                    setup = rtsp.request("SETUP", trackUrl,
                            "Transport: RTP/AVP/TCP;unicast;"
                                    + "interleaved=0-1\r\n");
                }
            }
            if (!setup.contains("200"))
                throw new Exception("SETUP secundario recusado: "
                        + setup.split("\n")[0]);
            rtsp.interleaved = true;
            fluidaDigest(rtsp, user, pass, "PLAY", url);
            String play = rtsp.request("PLAY", url,
                    "Range: npt=0.000-\r\n");
            if (!play.contains("200"))
                throw new Exception("PLAY secundario recusado: "
                        + play.split("\n")[0]);
            learnDescribePref(ctx, ch, dr, url);
            rtsp.playing = true;
            try { rtsp.socket.setSoTimeout(8000); }
            catch (Exception ignored) {}
            int[] wh = hevc
                    ? HevcConfig.parseHevcSpsDimensions(sps)
                    : (sps != null ? parseSps(sps)
                            : sdpDimensions(sdp));
            if (wh[0] <= 0 || wh[1] <= 0) wh = sdpDimensions(sdp);
            if (wh[0] <= 0 || wh[1] <= 0) wh = new int[]{640, 360};
            CachedConfig known = cachedConfig(session, ip, pathSub);
            boolean noIdr = known != null && known.noIdr && !hevc;
            f.hevc = hevc; f.vps = vps; f.sps = sps; f.pps = pps;
            f.w = wh[0]; f.h = wh[1]; f.noIdr = noIdr;
            f.hasConfig = true;
            DiagLog.log(tag + "config " + (hevc ? "H.265" : "H.264")
                    + " " + wh[0] + "x" + wh[1]
                    + " vps/sps/pps=" + (vps != null) + "/"
                    + (sps != null) + "/" + (pps != null)
                    + (noIdr ? " sem IDR conhecido" : "")
                    + " (DESCRIBE " + dr.label + ").");
            notifyFluidaConfig(ch, f);
            ByteArrayOutputStream fuBuffer =
                    new ByteArrayOutputStream();
            java.util.List<byte[]> pendingNals =
                    new java.util.ArrayList<byte[]>();
            long pendingTs = -1, firstTs = -1;
            long lastPacket = System.currentTimeMillis();
            long lastKeepalive = lastPacket;
            long lastStats = lastPacket;
            long keyCount = 0;
            long streamStart = lastPacket;
            boolean announced = false;
            while (fluidaWanted(ch, f)
                    && session.recordDesiredAlive()) {
                byte[] data;
                try {
                    data = rtsp.readInterleaved();
                } catch (Exception e) {
                    if (!fluidaWanted(ch, f)) break;
                    if (System.currentTimeMillis() - lastPacket
                            > 15000L)
                        throw new Exception("sem video do "
                                + "secundario ha 15s");
                    throw e;
                }
                lastPacket = System.currentTimeMillis();
                if (lastPacket - lastKeepalive > 30000L) {
                    lastKeepalive = lastPacket;
                    rtsp.sendOnly("OPTIONS", url);
                }
                int len = data.length;
                if (len < 12 || rtsp.lastChannel != 0) continue;
                boolean marker = (data[1] & 0x80) != 0;
                long rtpTs = ((long) (data[4] & 0xFF) << 24)
                        | ((data[5] & 0xFF) << 16)
                        | ((data[6] & 0xFF) << 8)
                        | (data[7] & 0xFF);
                int offset = 12 + (data[0] & 0x0F) * 4;
                if ((data[0] & 0x10) != 0 && len > offset + 4) {
                    int extLen = ((data[offset + 2] & 0xFF) << 8)
                            | (data[offset + 3] & 0xFF);
                    offset += 4 + extLen * 4;
                }
                if (offset >= len) continue;
                if (pendingTs >= 0 && rtpTs != pendingTs
                        && !pendingNals.isEmpty())
                    pendingNals.clear();
                pendingTs = rtpTs;
                int nalType = hevc ? ((data[offset] >> 1) & 0x3F)
                        : (data[offset] & 0x1F);
                boolean cfgChanged = false;
                if (!hevc && nalType == 7 && !Arrays.equals(sps,
                        Arrays.copyOfRange(data, offset, len))) {
                    sps = Arrays.copyOfRange(data, offset, len);
                    cfgChanged = true;
                }
                if (!hevc && nalType == 8 && !Arrays.equals(pps,
                        Arrays.copyOfRange(data, offset, len))) {
                    pps = Arrays.copyOfRange(data, offset, len);
                    cfgChanged = true;
                }
                if (hevc && nalType == 32 && !Arrays.equals(vps,
                        Arrays.copyOfRange(data, offset, len))) {
                    vps = Arrays.copyOfRange(data, offset, len);
                    cfgChanged = true;
                }
                if (hevc && nalType == 33 && !Arrays.equals(sps,
                        Arrays.copyOfRange(data, offset, len))) {
                    sps = Arrays.copyOfRange(data, offset, len);
                    cfgChanged = true;
                }
                if (hevc && nalType == 34 && !Arrays.equals(pps,
                        Arrays.copyOfRange(data, offset, len))) {
                    pps = Arrays.copyOfRange(data, offset, len);
                    cfgChanged = true;
                }
                if (cfgChanged) {
                    int[] bw = hevc
                            ? HevcConfig.parseHevcSpsDimensions(sps)
                            : (sps != null ? parseSps(sps)
                                    : new int[]{0, 0});
                    if (bw[0] > 0) { wh = bw; }
                    f.vps = vps; f.sps = sps; f.pps = pps;
                    f.w = wh[0]; f.h = wh[1];
                    DiagLog.log(tag + "conjuntos em banda: "
                            + wh[0] + "x" + wh[1] + ".");
                    notifyFluidaConfig(ch, f);
                }
                if (hevc && nalType == 48) {
                    int p2 = offset + 2;
                    while (p2 + 2 <= len) {
                        int n = ((data[p2] & 0xFF) << 8)
                                | (data[p2 + 1] & 0xFF);
                        p2 += 2;
                        if (p2 + n > len) break;
                        byte[] nal = Arrays.copyOfRange(data, p2,
                                p2 + n);
                        int t = (nal[0] >> 1) & 0x3F;
                        if (t == 32) { vps = nal; f.vps = vps; }
                        if (t == 33) { sps = nal; f.sps = sps; }
                        if (t == 34) { pps = nal; f.pps = pps; }
                        pendingNals.add(nal);
                        p2 += n;
                    }
                } else if (hevc && nalType == 49) {
                    if (len < offset + 3) continue;
                    int fuHeader = data[offset + 2] & 0xFF;
                    boolean start = (fuHeader & 0x80) != 0;
                    boolean end = (fuHeader & 0x40) != 0;
                    if (start) {
                        fuBuffer.reset();
                        fuBuffer.write((data[offset] & 0x81)
                                | ((fuHeader & 0x3F) << 1));
                        fuBuffer.write(data[offset + 1]);
                    }
                    fuBuffer.write(data, offset + 3,
                            len - offset - 3);
                    if (end) pendingNals.add(fuBuffer.toByteArray());
                } else if (hevc) {
                    pendingNals.add(Arrays.copyOfRange(data, offset,
                            len));
                } else if (nalType >= 1 && nalType <= 23) {
                    pendingNals.add(Arrays.copyOfRange(data, offset,
                            len));
                } else if (nalType == 24) {
                    int p = offset + 1;
                    while (p + 2 <= len) {
                        int n = ((data[p] & 0xFF) << 8)
                                | (data[p + 1] & 0xFF);
                        p += 2;
                        if (p + n > len) break;
                        byte[] nal = Arrays.copyOfRange(data, p,
                                p + n);
                        if ((nal[0] & 0x1F) == 7) {
                            sps = nal; f.sps = sps;
                        }
                        if ((nal[0] & 0x1F) == 8) {
                            pps = nal; f.pps = pps;
                        }
                        pendingNals.add(nal);
                        p += n;
                    }
                } else if (nalType == 28) {
                    if (len < offset + 2) continue;
                    int fuHeader = data[offset + 1] & 0xFF;
                    boolean start = (fuHeader & 0x80) != 0;
                    boolean end = (fuHeader & 0x40) != 0;
                    if (start) {
                        fuBuffer.reset();
                        fuBuffer.write((data[offset] & 0xE0)
                                | (fuHeader & 0x1F));
                    }
                    fuBuffer.write(data, offset + 2,
                            len - offset - 2);
                    if (end) pendingNals.add(fuBuffer.toByteArray());
                }
                if (!marker || pendingNals.isEmpty()) continue;
                ByteArrayOutputStream frame =
                        new ByteArrayOutputStream();
                boolean keyFrame = false;
                for (byte[] nal : pendingNals) {
                    int t = hevc ? ((nal[0] >> 1) & 0x3F)
                            : (nal[0] & 0x1F);
                    if (HevcConfig.isKeyNal(t, hevc)) {
                        keyFrame = true;
                        keyCount++;
                    }
                    frame.write(new byte[]{0, 0, 0, 1});
                    frame.write(nal);
                }
                pendingNals.clear();
                byte[] frameBytes = frame.toByteArray();
                frames++;
                bytes += frameBytes.length;
                if (firstTs < 0) firstTs = rtpTs;
                long ptsUs = (long) (int) (rtpTs - firstTs)
                        * 1000000L / 90000L;
                if (ptsUs < 0) ptsUs = 0;
                f.lastFrameAt = System.currentTimeMillis();
                if (!announced) {
                    announced = true;
                    f.ready = true;
                    f.failedAtMs = 0;
                    DiagLog.log(tag + "primeiro quadro do "
                            + "secundario (" + wh[0] + "x" + wh[1]
                            + ", chave=" + keyFrame + "); grade "
                            + "em qualidade fluida.");
                }
                if (!hevc && keyFrame && f.noIdr) {
                    f.noIdr = false;
                    notifyFluidaConfig(ch, f);
                } else if (!hevc && !keyFrame && !f.noIdr
                        && keyCount == 0 && frames >= 30
                        && System.currentTimeMillis() - streamStart
                                > 2000L) {
                    f.noIdr = true;
                    DiagLog.log(tag + "secundario sem IDR ha 2s; "
                            + "intra-refresh conhecido, grade "
                            + "alimenta sem esperar chave.");
                    notifyFluidaConfig(ch, f);
                }
                long captureMs = System.currentTimeMillis();
                for (RelayListener l : FLUIDA_LISTENERS[ch]) {
                    try {
                        l.onRelayFrame(frameBytes, keyFrame, ptsUs,
                                captureMs);
                    } catch (Throwable ignored) {}
                }
                if (captureMs - lastStats >= 30000L) {
                    lastStats = captureMs;
                    long secs = Math.max(1,
                            (captureMs - started) / 1000L);
                    DiagLog.log(tag + "quadros=" + frames
                            + " ~" + (frames / secs) + "fps bytes="
                            + bytes + " espectadoresGrade="
                            + FLUIDA_LISTENERS[ch].size() + ".");
                }
            }
            DiagLog.log(tag + "sessao secundaria encerrada ("
                    + (FLUIDA_LISTENERS[ch].isEmpty()
                            ? "sem espectadores de grade"
                            : "sessao principal parou")
                    + ") apos "
                    + ((System.currentTimeMillis() - started)
                            / 1000L)
                    + "s quadros=" + frames + " bytes=" + bytes
                    + ".");
        } catch (Exception e) {
            f.failedAtMs = System.currentTimeMillis();
            DiagLog.log(tag + "secundario falhou: "
                    + e.getMessage() + " -- grade cai p/ "
                    + "principal; nova tentativa em 60s.");
        } finally {
            f.ready = false;
            if (rtsp != null) {
                // TEARDOWN proprio: nunca tocar campos da sessao
                // principal (activeRtsp/lastTeardown sao dela).
                rtsp.playing = false;
                try {
                    if (rtsp.interleaved)
                        rtsp.sendOnly("TEARDOWN", url);
                } catch (Exception ignored) {}
                try { rtsp.socket.close(); }
                catch (Exception ignored) {}
            }
            f.socket = null;
        }
    }

    private static void fluidaDigest(Rtsp rtsp, String user,
                                     String pass, String method,
                                     String uri) throws Exception {
        if (!rtsp.authHeader.startsWith("Digest")) return;
        String realm = grab(rtsp.authHeader, "realm=\"", "\"");
        String nonce = grab(rtsp.authHeader, "nonce=\"", "\"");
        if (realm == null || nonce == null) return;
        String ha1 = md5(user + ":" + realm + ":" + pass);
        String ha2 = md5(method + ":" + uri);
        String response = md5(ha1 + ":" + nonce + ":" + ha2);
        rtsp.authHeader = "Digest username=\"" + user
                + "\", realm=\"" + realm + "\", nonce=\"" + nonce
                + "\", uri=\"" + uri + "\", response=\""
                + response + "\"";
    }

    private static void notifyFluidaConfig(int ch, FluidaState f) {
        for (RelayListener l : FLUIDA_LISTENERS[ch]) {
            try {
                l.onRelayConfig(f.hevc, f.vps, f.sps, f.pps, f.w,
                        f.h, f.noIdr, 0, 0, null);
            } catch (Throwable ignored) {}
        }
    }

    // v0.41: cache de config por canal+IP+perfil (memoria + prefs).
    // A tela cheia da camera 4 nascia com a config velha do
    // substream, recriava o codec ao chegar a do principal,
    // descartava 38 quadros esperando IDR e so mostrava imagem
    // apos 8s. Com o cache ela nasce 1280x720 sem-IDR conhecida
    // e alimenta o decoder do primeiro quadro.
    static class CachedConfig {
        boolean hevc; byte[] vps, sps, pps; int w, h;
        boolean noIdr; long updatedAtMs;
    }
    private static final java.util.Map<String, CachedConfig> CONFIG_CACHE =
            new java.util.concurrent.ConcurrentHashMap<String, CachedConfig>();

    private static String configKey(int channel, String ip, String stream) {
        return channel + "|" + (ip == null ? "" : ip) + "|"
                + (stream == null ? "" : stream);
    }

    private static String b64(byte[] b) {
        return b == null ? "" : Base64.encodeToString(b, Base64.NO_WRAP);
    }
    private static byte[] unb64(String v) {
        if (v == null || v.isEmpty()) return null;
        try { return Base64.decode(v, Base64.NO_WRAP); }
        catch (Exception e) { return null; }
    }

    private static void cacheConfig(Session session, String ip, String stream,
                                    boolean hevc, byte[] vps, byte[] sps,
                                    byte[] pps, int w, int h, Boolean noIdr) {
        if (stream == null || stream.isEmpty() || w <= 0 || h <= 0) return;
        String key = configKey(session.channel, ip, stream);
        CachedConfig c = CONFIG_CACHE.get(key);
        if (c == null) { c = new CachedConfig(); CONFIG_CACHE.put(key, c); }
        boolean changed = c.hevc != hevc || c.w != w || c.h != h
                || !Arrays.equals(c.vps, vps) || !Arrays.equals(c.sps, sps)
                || !Arrays.equals(c.pps, pps)
                || (noIdr != null && c.noIdr != noIdr.booleanValue());
        c.hevc = hevc;
        c.vps = vps == null ? null : vps.clone();
        c.sps = sps == null ? null : sps.clone();
        c.pps = pps == null ? null : pps.clone();
        c.w = w; c.h = h;
        if (noIdr != null) c.noIdr = noIdr.booleanValue();
        c.updatedAtMs = System.currentTimeMillis();
        session.cfgNoIdr = c.noIdr;
        if (!changed || session.appContext == null) return;
        try {
            String pk = "cfgcache_" + session.channel + "_"
                    + stream.replaceAll("[^A-Za-z0-9]", "_");
            session.appContext.getSharedPreferences("nvcat",
                    Context.MODE_PRIVATE).edit()
                    .putString(pk + "_ip", ip == null ? "" : ip)
                    .putBoolean(pk + "_hevc", hevc)
                    .putInt(pk + "_w", w).putInt(pk + "_h", h)
                    .putBoolean(pk + "_noidr", c.noIdr)
                    .putString(pk + "_vps", b64(c.vps))
                    .putString(pk + "_sps", b64(c.sps))
                    .putString(pk + "_pps", b64(c.pps))
                    .apply();
        } catch (Exception ignored) {}
    }

    private static CachedConfig cachedConfig(Session session, String ip,
                                             String stream) {
        if (stream == null || stream.isEmpty()) return null;
        CachedConfig c = CONFIG_CACHE.get(
                configKey(session.channel, ip, stream));
        if (c != null) return c;
        if (session.appContext == null) return null;
        try {
            android.content.SharedPreferences prefs =
                    session.appContext.getSharedPreferences("nvcat",
                            Context.MODE_PRIVATE);
            String pk = "cfgcache_" + session.channel + "_"
                    + stream.replaceAll("[^A-Za-z0-9]", "_");
            String savedIp = prefs.getString(pk + "_ip", "");
            if (savedIp == null || !savedIp.equals(ip == null ? "" : ip))
                return null;
            int w = prefs.getInt(pk + "_w", 0);
            int h = prefs.getInt(pk + "_h", 0);
            if (w <= 0 || h <= 0) return null;
            c = new CachedConfig();
            c.hevc = prefs.getBoolean(pk + "_hevc", false);
            c.w = w; c.h = h;
            c.noIdr = prefs.getBoolean(pk + "_noidr", false);
            c.vps = unb64(prefs.getString(pk + "_vps", ""));
            c.sps = unb64(prefs.getString(pk + "_sps", ""));
            c.pps = unb64(prefs.getString(pk + "_pps", ""));
            CONFIG_CACHE.put(configKey(session.channel, ip, stream), c);
            return c;
        } catch (Exception e) { return null; }
    }

    public static void setListener(int channel, FrameListener listener) {
        setListener(channel, listener, null, null);
    }

    public static void setListener(int channel, FrameListener listener,
                                   String stream, String ip) {
        int ch = Math.max(0, Math.min(MAX_CHANNELS - 1, channel));
        LISTENERS[ch] = listener;
        if (listener == null) return;
        Session session = session(ch);
        // Sessao viva e saudavel: config dela e a que esta fluindo
        // (gravacao compartilhada manda, mesmo se pediram outro
        // perfil). Sessao morrendo ou perfil diferente: cache do
        // perfil pedido, nunca a config velha do outro perfil.
        boolean liveSession = session.hasConfig && session.threadAlive
                && !session.stopFlag
                && (stream == null || stream.equals(session.cfgStreamPath)
                        || !session.liveOnly);
        if (liveSession) {
            listener.onConfig(session.cfgHevc, session.cfgVps,
                    session.cfgSps, session.cfgPps, session.cfgW,
                    session.cfgH, session.cfgNoIdr
                            || (!session.cfgHevc && manualLegacy(session)));
            return;
        }
        CachedConfig c = cachedConfig(session, ip, stream);
        if (c != null) {
            log(session, "Config em cache do perfil " + stream + ": "
                    + (c.hevc ? "H.265" : "H.264") + " " + c.w + "x" + c.h
                    + (c.noIdr ? " sem IDR conhecido (intra-refresh)" : "")
                    + " -- decoder nasce certo, sem esperar o SDP.");
            listener.onConfig(c.hevc, c.vps, c.sps, c.pps, c.w, c.h,
                    c.noIdr || (!c.hevc && manualLegacy(session)));
        }
    }

    // Acorda a thread da sessao fechando o UDP: ela sai do receive
    // na hora e faz o TEARDOWN RTSP em vez de dormir ate 5s com a
    // camera segurando a sessao anterior.
    private static void wakeSession(Session session) {
        DatagramSocket udp = session.activeUdp;
        if (udp != null) {
            try { udp.close(); } catch (Exception ignored) {}
        }
        Rtsp r = session.activeRtsp;
        if (r != null && r.interleaved && r.socket != null) {
            try { r.socket.close(); } catch (Exception ignored) {}
        }
    }

    // Pedido de ao vivo (grade/tela cheia). Se o canal ja esta
    // gravando, compartilha a sessao da gravacao (stream principal)
    // sem reconectar; navegar nunca para a gravacao.
    public static void startLive(Context ctx, int channel, String name, String ip,
                                 String user, String pass, String stream) {
        Session session = session(channel);
        session.channel = channel;
        session.appContext = ctx.getApplicationContext();
        session.wantLive = true;
        session.liveStream = stream == null ? "" : stream;
        if (!session.wantRecord) {
            session.camName = name; session.camIp = ip;
            session.camUser = user; session.camPass = pass;
        }
        if (session.threadAlive) {
            // v0.28 (bug da foto 10:29): saiu da aba Ao vivo, a
            // sessao foi marcada para parar (stopFlag) mas a thread
            // leva ate ~5s para morrer (timeout do UDP). Voltar
            // nesse intervalo caia no "mesmo stream, nao reconecta"
            // e a sessao morria sem ninguem relancar: grade preta
            // "decodificando" para sempre. Agora relanca ao fechar.
            if (session.stopFlag) {
                log(session, "Ao vivo pedido com sessao encerrando; "
                        + "relancando ao terminar o fechamento.");
                restartSession(ctx, channel);
                return;
            }
            if (!session.liveOnly) {
                log(session, "Ao vivo compartilhando a sessao da gravacao ("
                        + session.streamPath + "), sem reconectar.");
                return;
            }
            if (session.liveStream.equals(session.streamPath)) return;
            log(session, "Trocando stream ao vivo: " + session.streamPath
                    + " -> " + session.liveStream);
            restartSession(ctx, channel);
            return;
        }
        session.liveOnly = !session.wantRecord;
        launch(ctx, channel, name, ip, user, pass,
                session.wantRecord ? session.recordStream : stream);
    }

    // Saiu da tela ao vivo: so encerra se nao houver gravacao pedida.
    public static void stopLive(int channel) {
        Session session = session(channel);
        session.wantLive = false;
        setListener(channel, null);
        if (session.wantRecord) {
            log(session, "Ao vivo fechado; gravacao continua na mesma sessao.");
            return;
        }
        session.generation++;
        session.stopFlag = true;
        session.starting = false;
        session.running = false;
        session.status = "";
        wakeSession(session);
        log(session, "Ao vivo fechado; sessao encerrando (thread viva="
                + session.threadAlive + ").");
    }

    public static void stopRecording(int channel) {
        Session session = session(channel);
        session.channel = channel;
        boolean was = session.wantRecord;
        session.wantRecord = false;
        session.recorderActive = false;
        // v0.31: liveOnly=true sempre, para o loop de quadros fechar
        // o segmento no proximo quadro mesmo se a sessao continuar
        // para o ao vivo. Geracao++ cancela relancamento pendente.
        session.liveOnly = true;
        session.generation++;
        if (session.wantLive && session.threadAlive) {
            session.status = "ao vivo";
            log(session, "Gravacao DESLIGADA (era=" + was
                    + "); ao vivo continua, segmento fecha ja.");
            return;
        }
        session.stopFlag = true;
        session.starting = false;
        session.running = false;
        session.status = "";
        wakeSession(session);
        log(session, "Gravacao DESLIGADA (era=" + was
                + "); sessao encerrando (thread viva="
                + session.threadAlive + ").");
    }

    // Desliga a gravacao de TODOS os canais, configurados ou nao:
    // sessao orfa de canal removido nao pode continuar gravando.
    public static void stopAllRecording() {
        for (int ch = 0; ch < MAX_CHANNELS; ch++) stopRecording(ch);
    }

    public static String sessionStreamPath(int channel) {
        return session(channel).streamPath;
    }

    public static void stop(int channel) {
        Session session = session(channel);
        session.channel = channel;
        session.wantRecord = false;
        session.recorderActive = false;
        session.wantLive = false;
        session.liveOnly = true;
        session.generation++;
        session.stopFlag = true;
        session.starting = false;
        session.running = false;
        session.status = "";
        wakeSession(session);
        log(session, "Sessao parada por completo (gravacao e ao vivo).");
    }

    public static void stopAllSessions() {
        for (int ch = 0; ch < MAX_CHANNELS; ch++) stop(ch);
    }

    // "Fixar senha": o canal fica vinculado a senha da camera, nao ao IP.
    // Quando o IP muda, varre a rede, testa a senha fixada em cada camera
    // (DESCRIBE RTSP com Digest) e adota o IP da camera que aceita a
    // senha. Cada camera tem sua propria senha, entao a senha aceita JA
    // identifica a camera — mas a identidade OFICIAL do canal e o MAC
    // (ver §5a do relatorio de pesquisa): o IP guardado e so o ultimo
    // IP visto (lastSeenIp), mutavel a cada reconcile.
    static boolean pinPasswordOn(Context ctx, int channel) {
        return ctx.getSharedPreferences("nvcat", Context.MODE_PRIVATE)
                .getBoolean("cam_ch" + channel + "_pin_password", false);
    }

    // ---------- Identidade do canal: MAC e a chave primaria ----------
    // GARANTIA DE SEGURANCA (exigencia do Christian, 11/12/2026): um
    // canal SO grava uma camera depois de identifica-la positivamente
    // como sendo a sua — MAC igual ao registrado E prova de senha por
    // DESCRIBE RTSP 200. Sem isso o canal fica OFFLINE; um canal vazio
    // e sempre melhor que um canal trocado (camera 1 gravando no 4).
    // Excecao unica: primeira vinculacao (nenhum MAC registrado ainda)
    // — a prova de senha sozinha estabelece a vinculo e o MAC da camera
    // provada e capturado como identidade. Depois que um MAC esta
    // registrado, um MAC diferente significa OUTRA camera: nao grava,
    // nao sobrescreve o MAC registrado, fica offline e registra
    // "câmera encontrada não é a deste canal (MAC diferente do registrado)".
    static final String MAC_MISMATCH_MSG =
            "câmera encontrada não é a deste canal (MAC diferente do registrado)";

    // Normaliza um MAC para minusculas com dois pontos (aa:bb:cc:dd:ee:ff).
    // Aceita com/sem separadores; qualquer outra coisa volta "" (ausente).
    static String normalizeMac(String raw) {
        if (raw == null) return "";
        String hex = raw.replaceAll("[^0-9A-Fa-f]", "");
        if (hex.length() != 12) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 12; i += 2) {
            if (i > 0) sb.append(':');
            sb.append(Character.toLowerCase(hex.charAt(i)));
            sb.append(Character.toLowerCase(hex.charAt(i + 1)));
        }
        return sb.toString();
    }

    // Serial "0000000"/vazio (comum nestas Yoosee) nao e identidade:
    // trata como ausente. Serial so serve de exibicao/desempate.
    static boolean isUselessSerial(String serial) {
        if (serial == null) return true;
        String s = serial.trim();
        if (s.isEmpty()) return true;
        for (int i = 0; i < s.length(); i++)
            if (s.charAt(i) != '0') return false;
        return true;
    }

    static String storedMac(Context ctx, int channel) {
        if (ctx == null) return "";
        return normalizeMac(ctx.getSharedPreferences("nvcat", Context.MODE_PRIVATE)
                .getString("cam_ch" + channel + "_mac", ""));
    }

    // v1.13: registro compartilhado MAC -> IP entre canais.
    // Quando os IPs rodam (DHCP), cada canal le o MAC de OUTRA
    // camera no seu IP antigo; sem compartilhar, cada um varria a
    // rede inteira sozinho. Agora toda leitura ONVIF de MAC (portao
    // de identidade, conferencia em segundo plano, candidatas da
    // descoberta, WS-Discovery) anota MAC->IP aqui, persistido.
    // O registro e SO uma dica de onde procurar primeiro: a adocao
    // continua exigindo MAC conferindo + prova DESCRIBE 200, pelas
    // mesmas regras de sempre. Nunca grava a camera errada.
    private static final java.util.Map<String, String> MAC_IP_REGISTRY =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<String, Long> MAC_IP_SEEN =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static volatile boolean macIpRegistryLoaded = false;
    private static final String MAC_IP_PREF = "mac_ip_registry_v1";
    private static final long MAC_IP_MAX_AGE_MS = 30L * 24 * 3600 * 1000;

    private static boolean plausibleIp(String ip) {
        if (ip == null) return false;
        String[] parts = ip.trim().split("\\.");
        if (parts.length != 4) return false;
        for (String p : parts) {
            try {
                int v = Integer.parseInt(p);
                if (v < 0 || v > 255) return false;
            } catch (Exception e) { return false; }
        }
        return true;
    }

    private static synchronized void loadMacIpRegistry(Context ctx) {
        if (macIpRegistryLoaded || ctx == null) return;
        macIpRegistryLoaded = true;
        try {
            String raw = ctx.getSharedPreferences("nvcat", Context.MODE_PRIVATE)
                    .getString(MAC_IP_PREF, "");
            long now = System.currentTimeMillis();
            for (String entry : raw.split(";")) {
                String[] f = entry.split("\\|");
                if (f.length != 3) continue;
                String mac = normalizeMac(f[0]);
                long ts;
                try { ts = Long.parseLong(f[2]); } catch (Exception e) { continue; }
                if (mac.isEmpty() || !plausibleIp(f[1])) continue;
                if (now - ts > MAC_IP_MAX_AGE_MS) continue;
                MAC_IP_REGISTRY.put(mac, f[1].trim());
                MAC_IP_SEEN.put(mac, ts);
            }
        } catch (Exception ignored) {
        }
    }

    // Anota "este MAC foi lido neste IP agora". Chamado de qualquer
    // canal/sonda; escrita em disco so quando muda algo de verdade.
    static void noteMacIp(Context ctx, String mac, String ip) {
        String norm = normalizeMac(mac);
        if (ctx == null || norm.isEmpty() || !plausibleIp(ip)) return;
        ip = ip.trim();
        loadMacIpRegistry(ctx);
        long now = System.currentTimeMillis();
        String prev = MAC_IP_REGISTRY.get(norm);
        Long seen = MAC_IP_SEEN.get(norm);
        if (ip.equals(prev) && seen != null && now - seen < 60000) return;
        MAC_IP_REGISTRY.put(norm, ip);
        MAC_IP_SEEN.put(norm, now);
        // Persiste (no maximo 64 entradas, as mais recentes).
        try {
            java.util.List<String> macs = new java.util.ArrayList<>(MAC_IP_REGISTRY.keySet());
            java.util.Collections.sort(macs, new java.util.Comparator<String>() {
                @Override public int compare(String a, String b) {
                    long ta = MAC_IP_SEEN.containsKey(a) ? MAC_IP_SEEN.get(a) : 0;
                    long tb = MAC_IP_SEEN.containsKey(b) ? MAC_IP_SEEN.get(b) : 0;
                    return Long.compare(tb, ta);
                }
            });
            StringBuilder sb = new StringBuilder();
            int n = 0;
            for (String m : macs) {
                if (++n > 64) break;
                if (sb.length() > 0) sb.append(';');
                sb.append(m).append('|').append(MAC_IP_REGISTRY.get(m))
                        .append('|').append(MAC_IP_SEEN.get(m));
            }
            ctx.getSharedPreferences("nvcat", Context.MODE_PRIVATE).edit()
                    .putString(MAC_IP_PREF, sb.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    // IP onde este MAC foi visto por ultimo (qualquer canal), ou "".
    static String registryIpForMac(Context ctx, String mac) {
        String norm = normalizeMac(mac);
        if (ctx == null || norm.isEmpty()) return "";
        loadMacIpRegistry(ctx);
        String ip = MAC_IP_REGISTRY.get(norm);
        return ip == null ? "" : ip;
    }

    // Candidatas rapidas da descoberta, em ordem: (1) IP do registro
    // para o MAC deste canal; (2) ultimos IPs vistos dos OUTROS
    // canais; (3) IPs do registro dos MACs dos outros canais. E o
    // cenario "IPs rodaram": a camera certa esta num desses poucos
    // enderecos, sem precisar varrer 1-254. So mesmo prefixo /24,
    // sem repetir o IP ja tentado no Passo 0.
    static java.util.List<String> earlyCandidateIps(Context ctx, int channel,
            String storedMac, String knownIp, String prefix) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (ctx == null) return out;
        loadMacIpRegistry(ctx);
        java.util.Set<String> seen = new java.util.HashSet<>();
        if (knownIp != null && !knownIp.isEmpty()) seen.add(knownIp.trim());
        String reg = registryIpForMac(ctx, storedMac);
        if (plausibleIp(reg) && reg.startsWith(prefix) && seen.add(reg)) out.add(reg);
        for (int j = 0; j < MAX_CHANNELS; j++) {
            if (j == channel) continue;
            String ip = ctx.getSharedPreferences("nvcat", Context.MODE_PRIVATE)
                    .getString("cam_ch" + j + "_ip", "");
            if (ip != null) ip = ip.trim();
            if (plausibleIp(ip) && ip.startsWith(prefix) && seen.add(ip)) out.add(ip);
        }
        for (int j = 0; j < MAX_CHANNELS; j++) {
            if (j == channel) continue;
            String ip = registryIpForMac(ctx, storedMac(ctx, j));
            if (plausibleIp(ip) && ip.startsWith(prefix) && seen.add(ip)) out.add(ip);
        }
        return out;
    }

    static void storeMac(Context ctx, int channel, String mac) {
        String norm = normalizeMac(mac);
        if (ctx == null || norm.isEmpty()) return;
        boolean ok = ctx.getSharedPreferences("nvcat", Context.MODE_PRIVATE).edit()
                .putString("cam_ch" + channel + "_mac", norm).commit();
        DiagLog.log("[canal " + (channel + 1) + "] MAC gravado: " + norm
                + " commit=" + ok + " leitura=" + storedMac(ctx, channel));
    }

    // Janela de reuso da identidade verificada: a transicao
    // grade -> tela cheia acontece em segundos; 10 min cobre
    // navegar e voltar sem reabrir a porta para camera trocada
    // (IP e credencial precisam ser os mesmos, e a conferencia
    // em segundo plano roda mesmo reusando).
    private static final long VERIFIED_REUSE_MS = 10 * 60 * 1000L;

    private static int credHash(String user, String pass) {
        return (user + "|" + pass).hashCode();
    }

    private static boolean recentVerified(Session session, String storedMac,
                                          String ip, String user, String pass) {
        long now = System.currentTimeMillis();
        return storedMac != null && !storedMac.isEmpty()
                && storedMac.equalsIgnoreCase(session.verifiedMac)
                && ip != null && ip.equals(session.verifiedIp)
                && credHash(user, pass) == session.verifiedCredHash
                && now - session.verifiedAtMs < VERIFIED_REUSE_MS
                && now - session.passwordProofAtMs < VERIFIED_REUSE_MS;
    }

    private static void markVerified(Session session, String mac, String ip,
                                     String user, String pass) {
        session.verifiedMac = normalizeMac(mac);
        session.verifiedIp = ip;
        session.verifiedCredHash = credHash(user, pass);
        session.verifiedAtMs = System.currentTimeMillis();
        session.identityPending = false;
    }

    private static void clearVerified(Session session) {
        session.verifiedMac = "";
        session.verifiedIp = "";
        session.verifiedAtMs = 0;
        session.passwordProofAtMs = 0;
    }

    // Conferencia de identidade em segundo plano (reuso ou ao vivo
    // pendente): nao bloqueia a imagem. MAC diferente = camera
    // trocou: derruba a sessao na hora. MAC nao lido: tenta de
    // novo algumas vezes; pendente continua sem gravar.
    private static void verifyIdentityAsync(final Session session,
            final String ip, final String user, final String pass,
            final int onvifPort, final String storedMac) {
        synchronized (session) {
            if (session.identityVerifyRunning) return;
            session.identityVerifyRunning = true;
        }
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    for (int attempt = 1; attempt <= 3; attempt++) {
                        if (attempt > 1) {
                            try { Thread.sleep(5000); }
                            catch (InterruptedException ignored) {}
                        }
                        if (session.stopFlag
                                && !session.wantLive && !session.wantRecord)
                            return;
                        Fingerprint fp = fingerprintCamera(ip, user, pass,
                                onvifPort);
                        noteMacIp(session.appContext, fp.mac, ip);
                        if (!fp.mac.isEmpty()
                                && fp.mac.equalsIgnoreCase(storedMac)) {
                            markVerified(session, fp.mac, ip, user, pass);
                            log(session, "Identidade conferida em segundo "
                                    + "plano: MAC " + fp.mac
                                    + " confere com o registrado.");
                            return;
                        }
                        if (!fp.mac.isEmpty()) {
                            clearVerified(session);
                            session.identityPending = false;
                            session.status = "erro: " + MAC_MISMATCH_MSG;
                            log(session, MAC_MISMATCH_MSG + " (MAC em " + ip
                                    + ": " + fp.mac + "; MAC registrado: "
                                    + storedMac + ") — sessao encerrada "
                                    + "pela conferencia em segundo plano.");
                            session.stopFlag = true;
                            return;
                        }
                        log(session, "Conferencia de identidade em segundo "
                                + "plano: MAC nao lido (tentativa " + attempt
                                + "/3)"
                                + (session.identityPending
                                        ? " — ao vivo segue, gravacao "
                                                + "bloqueada ate confirmar."
                                        : " — reuso mantido, sem bloquear."));
                    }
                } finally {
                    session.identityVerifyRunning = false;
                }
            }
        }, "nvcat-identity").start();
    }

    static String storedSerial(Context ctx, int channel) {
        if (ctx == null) return "";
        String s = ctx.getSharedPreferences("nvcat", Context.MODE_PRIVATE)
                .getString("cam_ch" + channel + "_serial", "");
        return isUselessSerial(s) ? "" : s.trim();
    }

    // Outro canal ja reivindica este MAC? Nunca adotar uma camera que
    // outro canal ja declarou como sua — evita a troca entre canais.
    static int otherChannelClaimsMac(Context ctx, int channel, String mac) {
        String norm = normalizeMac(mac);
        if (ctx == null || norm.isEmpty()) return -1;
        for (int j = 0; j < MAX_CHANNELS; j++) {
            if (j == channel) continue;
            if (norm.equals(storedMac(ctx, j))) return j;
        }
        return -1;
    }

    // Impressao digital de uma camera candidata (so leitura ONVIF — o
    // firmware responde sem autenticacao, entao isto e IDENTIFICACAO,
    // nunca prova de senha; a prova e o DESCRIBE RTSP).
    static class Fingerprint {
        String mac = "";       // HwAddress da interface habilitada
        String serial = "";    // "" quando "0000000"/ausente
        String manufacturer = "";
        String model = "";
        String firmware = "";
        String diag = ""; // resumo da resposta ONVIF (sem senha)
        String rawIdentity() {
            String id = mac;
            if (!serial.isEmpty()) id = (id.isEmpty() ? "" : id + "|") + serial;
            return id;
        }
    }

    // Le MAC/serial/modelo via ONVIF GetNetworkInterfaces (interface
    // habilitada primeiro) + GetDeviceInformation. Nunca envia operacao
    // de escrita ONVIF (documentado: trava o firmware ate o power-cycle).
    static Fingerprint fingerprintCamera(String ip, String user, String pass) {
        return fingerprintCamera(ip, user, pass, 5000);
    }

    // v0.7: digest WS-Security com Created em UTC (o antigo usava
    // horario local e o digest nascia invalido).
    // v0.40: leitura RAPIDA e enxuta. A versao anterior tentava
    // 2 corpos x 3 modos x ate 3 portas (incl. 80) com timeout de
    // 3,5s cada: ONVIF travado = ~25s de tela preta na transicao
    // grade -> tela cheia (log 13/12/2026 12:13). Agora: so a
    // porta configurada (5000 se outra), modo 0 e, se a camera
    // RESPONDER sem MAC (fault/autorizacao), modo 1 uma vez.
    // Timeout estourou = ONVIF travado: para na hora, quem chama
    // decide (reuso/pendente/segundo plano). Porta 80 so se for a
    // configurada.
    private static final int IDENTITY_TIMEOUT_MS = 1200;

    static Fingerprint fingerprintCamera(String ip, String user, String pass, int port) {
        Fingerprint fp = new Fingerprint();
        StringBuilder diag = new StringBuilder();
        int[] ports = port == 5000 ? new int[]{5000}
                : new int[]{port, 5000};
        outer:
        for (int pt : ports) {
            for (int mode = 0; mode <= 1; mode++) {
                try {
                    String net = onvifCallMode(ip, pt, user, pass,
                            "<tds:GetNetworkInterfaces/>", mode,
                            IDENTITY_TIMEOUT_MS);
                    String mac = net == null ? "" : extractEnabledMac(net);
                    diag.append("porta ").append(pt).append(" modo ").append(mode)
                            .append(": ").append(summarizeOnvif(net))
                            .append(mac.isEmpty() ? "" : " MAC=" + mac).append("; ");
                    if (!mac.isEmpty()) { fp.mac = mac; break outer; }
                    if (net != null && net.contains("GetNetworkInterfacesResponse"))
                        break outer; // respondeu, mas sem HwAddress
                } catch (Exception e) {
                    diag.append("porta ").append(pt).append(" modo ").append(mode)
                            .append(": erro ").append(e.getMessage()).append("; ");
                    // Timeout/conexao recusada: repetir modo/porta
                    // so multiplica a espera com o ONVIF travado.
                    break outer;
                }
            }
        }
        // GetDeviceInformation so com a camera responsiva (MAC
        // lido); com ONVIF travado seria outro timeout a toa.
        if (!fp.mac.isEmpty()) try {
            String info = onvifCallMode(ip, port, user, pass,
                    "<tds:GetDeviceInformation/>", 0, IDENTITY_TIMEOUT_MS);
            if (info != null) {
                String serial = extractTag(info, "SerialNumber");
                if (serial.isEmpty()) serial = extractTag(info, "HardwareId");
                if (!isUselessSerial(serial)) fp.serial = serial.trim();
                fp.manufacturer = extractTag(info, "Manufacturer");
                fp.model = extractTag(info, "Model");
                fp.firmware = extractTag(info, "FirmwareVersion");
                diag.append("info: ").append(summarizeOnvif(info)).append("; ");
            }
        } catch (Exception e) {
            diag.append("info erro ").append(e.getMessage()).append("; ");
        }
        fp.diag = diag.toString();
        DiagLog.log("Identidade ONVIF " + ip + ": MAC="
                + (fp.mac.isEmpty() ? "(vazio)" : fp.mac)
                + " serial=" + (fp.serial.isEmpty() ? "(vazio)" : fp.serial)
                + " modelo=" + fp.manufacturer + " " + fp.model
                + " | " + fp.diag);
        return fp;
    }

    // Resumo seguro da resposta ONVIF para o diagnostico: status, Fault,
    // presenca de tags. Nunca inclui senha/digest.
    static String summarizeOnvif(String xml) {
        if (xml == null || xml.isEmpty()) return "sem resposta";
        StringBuilder sb = new StringBuilder();
        sb.append(xml.length()).append(" bytes");
        if (xml.contains("Fault")) {
            String fault = extractTag(xml, "Text");
            if (fault.isEmpty()) fault = extractTag(xml, "faultstring");
            sb.append(" FAULT").append(fault.isEmpty() ? "" : " (" + fault + ")");
        }
        if (xml.contains("HwAddress")) sb.append(" com HwAddress");
        if (xml.contains("GetNetworkInterfacesResponse")) sb.append(" GetNetworkInterfacesResponse");
        if (xml.contains("GetDeviceInformationResponse")) sb.append(" GetDeviceInformationResponse");
        if (xml.contains("NotAuthorized") || xml.contains("Sender not Authorized"))
            sb.append(" NAO-AUTORIZADO");
        return sb.toString();
    }

    // Extrai o HwAddress da interface de rede HABILITADA; se nenhuma
    // trouxer o flag Enabled, usa o primeiro HwAddress encontrado.
    // (Algumas cameras expoem dois MACs — AP vs cliente Wi-Fi; o da
    // interface habilitada e o que vale, como no Home Assistant.)
    private static String extractEnabledMac(String xml) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?s)<[^>]*:?HwAddress[^>]*>([^<]+)<").matcher(xml);
        String first = "";
        while (m.find()) {
            String mac = normalizeMac(m.group(1));
            if (mac.isEmpty()) continue;
            if (first.isEmpty()) first = mac;
            int start = Math.max(0, m.start() - 1200);
            String before = xml.substring(start, m.start());
            int en = before.lastIndexOf("Enabled");
            if (en >= 0) {
                String tail = before.substring(en);
                if (tail.contains(">true<") || tail.contains(">1<")) return mac;
            }
        }
        return first;
    }

    // ATENCAO (v1.7 / v6.86): GetDeviceInformation NAO prova a senha
    // nestas cameras. O firmware Yoosee/Gwelltimes (38.x) aceita TODAS
    // as consultas ONVIF na porta 5000 sem validar o WS-Security:
    // GetDeviceInformation, GetCapabilities, GetProfiles, GetStreamUri
    // e GetNetworkInterfaces respondem para qualquer um, com senha
    // certa, errada ou sem senha nenhuma. Prova nos logs do Christian:
    // a 192.168.10.30 "aceitou" uma senha que pertence a 192.168.10.33.
    // Por isso este metodo serve SO como sinal de "o ONVIF respondeu"
    // (diagnostico). A prova de senha e o DESCRIBE RTSP com Digest
    // (probeRtspAuth): so a senha certa devolve 200.
    static boolean onvifInfoOk(String ip, String user, String pass) {
        try {
            String info = onvifCall(ip, user, pass,
                    "<GetDeviceInformation xmlns=\"http://www.onvif.org/ver10/device/wsdl\"/>");
            if (info == null || info.isEmpty()) return false;
            if (info.contains("Fault") || info.contains("NotAuthorized")) return false;
            return info.contains("GetDeviceInformationResponse")
                    || info.contains("SerialNumber") || info.contains("HardwareId")
                    || info.contains("Manufacturer");
        } catch (Exception e) {
            return false;
        }
    }

    // Varre a sub-rede procurando a camera (porta ONVIF 5000) e confirma
    // a identidade pelo numero de serie ONVIF salvo do canal.
    //
    // CORRECAO v1.5 / v6.84 — por que so a 192.168.10.30 era testada,
    // e por que o MAC/serial nao pode ser o juiz: a v1.3, sem serial
    // registrado, adotava a PRIMEIRA camera que respondia e registrava
    // A IDENTIDADE DELA como sendo a do canal. Com varias Yoosee
    // trocando de IP, o serial guardado podia ser de outra camera — e
    // dai todo check de identidade rejeitava a camera 1 de verdade, e
    // o record() ainda se recusava a gravar dela. Agora a senha fixada
    // (unica por camera) e a UNICA identidade que decide; MAC/serial
    // e so diagnostico no console e o registro e atualizado, nunca
    // usado como bloqueio.
    // a versao anterior testava as cameras em sequencia e DESCARTAVA EM
    // SILENCIO (continue, sem nenhuma linha no console) toda camera cuja
    // identidade viesse vazia E cuja senha fosse recusada. Mas
    // cameraIdentity() e onvifInfoOk() usam a senha SALVA NO CANAL: para
    // qualquer camera que nao seja a deste canal, a senha esta errada e a
    // identidade volta vazia — entao so a camera que ja aceitava a senha
    // aparecia no console e as demais pareciam nem existir. Alem disso a
    // varredura sequencial (254 x 250 ms + ate ~36 s de chamadas ONVIF por
    // camera) demorava minutos. Agora a varredura e paralela, registra
    // TODA camera que responde na porta 5000 (inclusive as que recusam a
    // senha) e usa o DESCRIBE RTSP como prova da senha.
    // CORRECAO v1.7 / v6.86 — a "senha aceita" da v1.5 era falsa: o
    // probe usava GetDeviceInformation, e o firmware Yoosee/Gwelltimes
    // responde ONVIF sem validar senha nenhuma (GetDeviceInformation,
    // GetProfiles, GetStreamUri, GetNetworkInterfaces — tudo sem
    // autenticacao). A .30 "aceitou" uma senha que pertence a .33. A
    // UNICA prova de senha agora e o DESCRIBE RTSP com Digest (200 =
    // senha certa; 401 apos o Digest = senha errada). O GetStreamUri
    // continua sendo registrado, mas so como diagnostico.
    // Um registro estruturado por camera candidata por varredura
    // (relatorio §5c). NUNCA contem senha, Authorization, nonce ou
    // resposta Digest, nem URL com credenciais.
    private static class ScanHit {
        String ip; String identity;
        boolean infoOk; boolean streamOk; boolean rtspOk;
        String streamNote; String rtspNote;
        // Identidade (ONVIF: impressao digital, nunca prova de senha)
        String mac = ""; String serial = "";
        String manufacturer = ""; String model = ""; String firmware = "";
        boolean identityWeak = false; // sem MAC legivel
        // Alcance / descoberta
        boolean tcp5000 = false; long tcp5000Ms = -1;
        boolean tcp554 = false;
        boolean wsSeen = false; String wsXAddr = ""; String wsScopeMac = "";
        // Prova RTSP (a UNICA prova de senha)
        String rtspAuth = "unknown"; // enforced | absent | unknown
        String anonDescribe = "";    // status do DESCRIBE anonimo (controle)
        String describeVariant = ""; // forma+estilo que deu 200
        boolean sdpPresent = false;
        String matchBasis = "none";  // mac+rtsp-proof | mac-only | password-only | none
        ScanHit(String ip) {
            this.ip = ip; this.identity = "";
            this.streamNote = ""; this.rtspNote = "";
        }
        // A UNICA prova de senha: DESCRIBE RTSP 200 com Digest.
        // GetDeviceInformation e GetStreamUri respondem sem senha neste
        // firmware Yoosee/Gwelltimes e nunca contam como prova.
        boolean proofOk() { return rtspOk; }

        // Uma linha estruturada por candidata por varredura (§5c).
        String recordLine(String runId) {
            return "registro[" + runId + "] ip=" + ip
                    + " tcp5000=" + (tcp5000 ? "open(" + tcp5000Ms + "ms)" : "closed")
                    + " tcp554=" + (tcp554 ? "open" : "closed")
                    + " wsDiscovery=" + (wsSeen ? "seen(" + wsXAddr + ")" : "not-seen")
                    + " onvif={mac=" + (mac.isEmpty() ? "-" : mac)
                    + ",serial=" + (serial.isEmpty() ? "-" : serial)
                    + ",model=" + (model.isEmpty() ? "-" : model)
                    + ",fw=" + (firmware.isEmpty() ? "-" : firmware) + "}"
                    + " rtsp={options=na,describeAnonimo=" + (anonDescribe.isEmpty() ? "-" : anonDescribe)
                    + ",auth=" + rtspAuth
                    + ",variante=" + (describeVariant.isEmpty() ? "-" : describeVariant)
                    + ",comSenha=" + rtspNote
                    + ",sdp=" + (sdpPresent ? "sim" : "nao") + "}"
                    + " match=" + matchBasis;
        }
    }

    private static String subnetPrefix(Context ctx, String knownIp) {
        String ip = Onvif.localIp(ctx);
        if (!ip.isEmpty()) return ip.substring(0, ip.lastIndexOf('.') + 1);
        if (knownIp != null && knownIp.contains("."))
            return knownIp.substring(0, knownIp.lastIndexOf('.') + 1);
        return null;
    }

    // Prova de senha via ONVIF GetStreamUri (GetProfiles + GetStreamUri).
    // NESTE firmware NAO prova nada: o servico ONVIF responde sem
    // validar senha, entao uma camera errada tambem "responde o endereço
    // do stream". Registra-se o resultado so como diagnostico; a decisao
    // usa apenas o RTSP (proofOk).
    static void probeStreamAuth(ScanHit hit, String ip, String user, String pass) {
        try {
            String uri = onvifStreamUri(ip, user, pass, false);
            if (uri != null && uri.startsWith("rtsp://")) {
                hit.streamOk = true;
                hit.streamNote = "respondeu o endereço do stream (não prova senha neste firmware)";
            } else {
                hit.streamNote = "resposta sem endereço de stream";
            }
        } catch (Exception e) {
            String m = e.getMessage() == null ? "" : e.getMessage();
            if (m.equals("sem perfis") || m.equals("sem Uri"))
                hit.streamNote = "senha recusada no ONVIF (Fault/sem Uri)";
            else
                hit.streamNote = "erro no ONVIF (" + m + ")";
        }
    }

    // OPTIONS silencioso (sem log de sessao), igual ao optionsHandshake:
    // alguns servidores RTSP devolvem 400 para um DESCRIBE que chega
    // sem um OPTIONS antes na mesma conexao.
    private static void rtspOptionsQuiet(Rtsp rtsp, String uri, String user, String pass) throws Exception {
        String resp = rtsp.request("OPTIONS", uri, null);
        if (resp.contains("401")) {
            String realm = grab(resp, "realm=\"", "\"");
            String nonce = grab(resp, "nonce=\"", "\"");
            if (realm != null && nonce != null) {
                String ha1 = md5(user + ":" + realm + ":" + pass);
                String ha2 = md5("OPTIONS:" + uri);
                String response = md5(ha1 + ":" + nonce + ":" + ha2);
                rtsp.authHeader = "Digest username=\"" + user + "\", realm=\"" + realm
                        + "\", nonce=\"" + nonce + "\", uri=\"" + uri
                        + "\", response=\"" + response + "\"";
            } else {
                rtsp.authHeader = "Basic " + Base64.encodeToString(
                        (user + ":" + pass).getBytes("UTF-8"), Base64.NO_WRAP);
            }
            resp = rtsp.request("OPTIONS", uri, null);
        }
        rtsp.authHeader = "";
        rtsp.session = "";
    }

    // A PROVA de senha: DESCRIBE RTSP com Digest (OPTIONS antes, como
    // no describeWithFallbacks). So a senha certa devolve 200: 401 apos
    // o Digest = senha recusada; 400 = pedido recusado pelo servidor
    // (URI/caminho malformado — NUNCA "senha errada", tenta variantes).
    // Uma conexao TCP reutilizada por URI para OPTIONS->DESCRIBE (nunca
    // um storm de conexoes); TEARDOWN/fechamento sempre no finally.
    // Antes da escada de estilos, um DESCRIBE ANONIMO de controle
    // classifica o RTSP: 200 anonimo = auth ausente (a camera nao impoe
    // autenticacao neste caminho — a senha nao pode ser provada nele);
    // 401 anonimo = auth imposta. O 200 anonimo NUNCA conta como prova.
    static void probeRtspAuth(Context ctx, int channel, ScanHit hit, String ip, String user, String pass) {
        probeRtspAuth(ctx, channel, hit, ip, user, pass, false);
    }

    static void probeRtspAuth(Context ctx, int channel, ScanHit hit, String ip, String user, String pass,
                              boolean quick) {
        String[] uris = new String[]{
            "rtsp://" + ip + ":554/onvif1",
            "rtsp:/" + ip + "/onvif1",
            "rtsp://" + ip + ":554/onvif2",
        };
        // Mesmos estilos do record(): Basic preventivo e sem Accept sao
        // tentados aqui tambem — sem eles o probe nao provaria a senha
        // nesta camera (o DESCRIBE padrao devolve 400 mesmo com a senha
        // certa). O estilo vencedor fica guardado para o record().
        java.util.List<Integer> styles = describeStyleOrder(ctx, channel);
        if (quick) {
            // Caminho rapido (IP guardado): so /onvif1, estilo preferido
            // + padrao, timeout curto. Se falhar, a varredura completa decide.
            uris = new String[]{uris[0]};
            java.util.List<Integer> q = new java.util.ArrayList<>();
            if (!styles.isEmpty()) q.add(styles.get(0));
            if (!q.contains(DSTYLE_PLAIN)) q.add(DSTYLE_PLAIN);
            styles = q;
        }
        String lastNote = "sem resposta";
        for (int i = 0; i < uris.length; i++) {
            Rtsp rtsp = null;
            try {
                rtsp = openRtspTimeout(ip, 554, quick ? 4000 : 6000);
                try { rtspOptionsQuiet(rtsp, uris[0], user, pass); } catch (Exception ignored) {}
                // DESCRIBE anonimo de controle (mesma conexao): classifica
                // se este caminho impoe autenticacao. 200 aqui = auth
                // ausente; nunca e prova de senha.
                if (i == 0) {
                    try {
                        rtsp.authHeader = "";
                        String anon = rtsp.request("DESCRIBE", uris[i],
                                "Accept: application/sdp\r\n");
                        hit.anonDescribe = anonStatus(anon);
                        if (anon.contains("200")) {
                            hit.rtspAuth = "absent";
                            hit.sdpPresent = anon.contains("application/sdp");
                        } else if (anon.contains("401")) {
                            hit.rtspAuth = "enforced";
                        }
                    } catch (Exception ignored) {
                    }
                }
                for (int si = 0; si < styles.size(); si++) {
                    int style = styles.get(si);
                    try {
                        String resp = describeWithStyle(rtsp, uris[i], user, pass, style);
                        if (resp != null && resp.contains("200")) {
                            hit.rtspOk = true;
                            hit.sdpPresent = resp.contains("application/sdp");
                            hit.describeVariant = (i == 1 ? "rtsp:/ip/onvif1"
                                    : (i == 2 ? "absoluta /onvif2" : "absoluta /onvif1"))
                                    + " + " + describeStyleLabel(style);
                            hit.rtspNote = "DESCRIBE 200 (senha ACEITA, estilo: "
                                    + describeStyleLabel(style) + ")";
                            if (ctx != null) ctx.getSharedPreferences("nvcat", Context.MODE_PRIVATE).edit()
                                    .putInt("cam_ch" + channel + "_describe_style", style).apply();
                            return;
                        }
                        if (resp == null) lastNote = "sem resposta";
                        else if (resp.contains("401")) lastNote = "senha recusada (401)";
                        else if (resp.contains("400")) lastNote = "pedido recusado (400 — URI/caminho, não senha)";
                        else {
                            String s = sanitizeResp(resp);
                            lastNote = "recusado: " + (s.length() > 120 ? s.substring(0, 120) : s);
                        }
                        lastNote += " [" + describeStyleLabel(style) + "]";
                    } catch (Exception e) {
                        String m = e.getMessage() == null ? "" : e.getMessage();
                        lastNote = "erro (" + (m.length() > 120 ? m.substring(0, 120) : m) + ")"
                                + " [" + describeStyleLabel(style) + "]";
                        try { rtsp.socket.close(); } catch (Exception ignored) {}
                        rtsp = openRtspTimeout(ip, 554, quick ? 4000 : 6000);
                        try { rtspOptionsQuiet(rtsp, uris[0], user, pass); } catch (Exception ignored) {}
                    }
                }
            } catch (Exception e) {
                String m = e.getMessage() == null ? "" : e.getMessage();
                lastNote = "erro (" + (m.length() > 120 ? m.substring(0, 120) : m) + ")";
            } finally {
                if (rtsp != null) {
                    try { rtsp.request("TEARDOWN", uris[i], null); } catch (Exception ignored) {}
                    try { rtsp.socket.close(); } catch (Exception ignored) {}
                }
            }
        }
        hit.rtspNote = lastNote;
    }

    private static String anonStatus(String resp) {
        if (resp == null) return "sem-resposta";
        if (resp.contains("200")) return "200";
        if (resp.contains("401")) return "401";
        if (resp.contains("400")) return "400";
        if (resp.contains("404")) return "404";
        String first = resp.split("\n")[0].trim();
        return first.length() > 40 ? first.substring(0, 40) : first;
    }

    // Descoberta + vinculo do canal a camera (relatorio §5b, com a
    // garantia de seguranca: MAC + prova DESCRIBE, ou offline).
    // Ordem: (0) ultimo IP visto, caminho rapido; (1) WS-Discovery
    // multicast; (2) varredura suave (5000, depois 554 nos que
    // responderam); (3) impressao digital ONVIF + prova RTSP por
    // candidata. Nunca adota "a primeira câmera que respondeu", nunca
    // grava de um IP so porque ele responde, nunca adota uma camera
    // que outro canal ja reivindica.
    private static String findCameraIp(Context ctx, Session session, int channel, String knownIp,
                                       String user, String pass) {
        String runId = new SimpleDateFormat("HHmmss", Locale.US).format(new Date());
        try {
            String storedMac = storedMac(ctx, channel);
            boolean pin = pinPasswordOn(ctx, channel);
            String prefix;
            try {
                prefix = subnetPrefix(ctx, knownIp == null ? "" : knownIp);
            } catch (Exception e) {
                log(session, "Sem rede local para a varredura (IP local desconhecido).");
                session.status = "sem rede local";
                return null;
            }
            log(session, "Descoberta canal " + (channel + 1) + " [run " + runId + "]: "
                    + (storedMac.isEmpty()
                            ? "sem MAC registrado — primeira vinculacao sera pela senha"
                            : "MAC registrado " + storedMac)
                    + (pin ? " | senha fixada" : " | senha do canal") + ".");

            // ---- Passo 0: caminho rapido no ultimo IP visto ----
            // So vale se o MAC conferir E a senha for provada; um IP
            // pode ter sido reatribuido a outra camera.
            if (knownIp != null && !knownIp.isEmpty()) {
                log(session, "Passo 0: tentando o último IP visto " + knownIp
                        + " (só vale se o MAC conferir E a senha for provada)...");
                ScanHit fast = tryCandidate(ctx, channel, knownIp, user, pass, null, true);
                log(session, fast.recordLine(runId));
                String verdict = adoptionVerdict(ctx, channel, storedMac, fast);
                if (verdict.equals("adopt") || verdict.equals("adopt-weak")) {
                    return adoptCandidate(ctx, session, channel, storedMac, fast);
                }
                log(session, "Passo 0 falhou em " + knownIp + ": " + verdictText(verdict, fast));
            }

            // ---- Passo 0b: registro compartilhado + IPs dos outros
            // canais (v1.13) ----
            // Se os IPs rodaram, a camera certa quase certamente esta
            // num destes poucos enderecos (outro canal ja leu o MAC
            // dela la, ou e o IP antigo de um canal vizinho). Tentativa
            // sequencial e suave, uma por vez; adocao pelas MESMAS
            // regras (MAC + DESCRIBE 200). So depois disso varre.
            java.util.Set<String> triedEarly = new java.util.HashSet<>();
            java.util.List<String> early = earlyCandidateIps(ctx, channel,
                    storedMac, knownIp, prefix);
            if (!early.isEmpty())
                log(session, "Passo 0b: tentando " + early.size()
                        + " endereco(s) conhecido(s) (registro MAC->IP + outros canais): "
                        + joinIps(early));
            for (String candidate : early) {
                if (session.stopFlag) return null;
                triedEarly.add(candidate);
                ScanHit hit = tryCandidate(ctx, channel, candidate, user, pass, null, true);
                log(session, hit.recordLine(runId));
                String verdict = adoptionVerdict(ctx, channel, storedMac, hit);
                if (verdict.equals("adopt") || verdict.equals("adopt-weak")) {
                    log(session, "Passo 0b achou a câmera em " + candidate
                            + " (sem varredura).");
                    return adoptCandidate(ctx, session, channel, storedMac, hit);
                }
                log(session, "Passo 0b: " + candidate + " nao e a camera deste canal: "
                        + verdictText(verdict, hit));
                try { Thread.sleep(150); } catch (InterruptedException ignored) {}
            }

            // ---- Passo 1: WS-Discovery (multicast ONVIF) ----
            WsResult ws = wsDiscovery(ctx, session, prefix);
            if (ws == null) ws = new WsResult();
            for (Map.Entry<String, String> e : ws.scopeMacByIp.entrySet())
                noteMacIp(ctx, e.getValue(), e.getKey());

            // ---- Passo 2: varredura suave na porta ONVIF 5000 ----
            // Concorrencia limitada (12) e timeout 600 ms: varredura
            // pesada trava estas cameras baratas e gera falsos 400.
            if (pin) log(session, "Senha fixada: varrendo " + prefix + "1-254 atras da câmera, testando a senha IP por IP...");
            else log(session, "Varrendo " + prefix + "1-254 atras da câmera (varredura suave)...");
            final java.util.List<String> responding = java.util.Collections.synchronizedList(
                    new java.util.ArrayList<String>());
            java.util.concurrent.ExecutorService pool =
                    java.util.concurrent.Executors.newFixedThreadPool(12);
            final java.util.concurrent.CountDownLatch latch =
                    new java.util.concurrent.CountDownLatch(254);
            for (int i = 1; i < 255; i++) {
                final String candidate = prefix + i;
                pool.execute(new Runnable() {
                    @Override public void run() {
                        long ms = tcpProbeMs(candidate, 5000, 600);
                        if (ms >= 0) responding.add(candidate);
                        latch.countDown();
                    }
                });
            }
            pool.shutdown();
            while (!latch.await(500, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                if (session.stopFlag) { pool.shutdownNow(); return null; }
            }
            if (session.stopFlag) return null;
            // Candidatas: quem respondeu 5000 + quem o WS-Discovery viu
            // (mesmo sem responder 5000 — o RTSP ainda pode provar).
            java.util.Set<String> candSet = new java.util.HashSet<>();
            candSet.addAll(responding);
            for (String wip : ws.ips)
                if (wip != null && wip.startsWith(prefix)) candSet.add(wip);
            if (knownIp != null && !knownIp.isEmpty()) candSet.remove(knownIp);
            candSet.removeAll(triedEarly); // ja provadas no Passo 0b
            final java.util.List<String> candidates = new java.util.ArrayList<>(candSet);
            java.util.Collections.sort(candidates, new java.util.Comparator<String>() {
                @Override public int compare(String a, String b) {
                    int la = Integer.parseInt(a.substring(a.lastIndexOf('.') + 1));
                    int lb = Integer.parseInt(b.substring(b.lastIndexOf('.') + 1));
                    return la - lb;
                }
            });
            if (candidates.isEmpty()) {
                log(session, triedEarly.isEmpty()
                        ? "Varredura concluída: nenhuma câmera respondeu na porta 5000 em "
                                + prefix + "1-254 e o WS-Discovery não viu nenhuma. Confira se as câmeras estão ligadas e no mesmo Wi-Fi."
                        : "Varredura concluída: só responderam os endereços já tentados no Passo 0b, "
                                + "e nenhum é a câmera deste canal.");
                session.status = "nenhuma câmera na rede";
                return null;
            }
            log(session, "Varredura: " + candidates.size() + " candidata(s): " + joinIps(candidates)
                    + (ws.ips.isEmpty() ? "" : " (WS-Discovery viu: " + joinIps(ws.ips) + ")"));

            // ---- Passo 3: impressao digital + prova por candidata ----
            // 8 fios, com pequena pausa entre candidatas; sem SETUP/PLAY
            // na descoberta e sem nenhuma escrita ONVIF.
            final java.util.List<ScanHit> hits = java.util.Collections.synchronizedList(
                    new java.util.ArrayList<ScanHit>());
            java.util.concurrent.ExecutorService pool2 =
                    java.util.concurrent.Executors.newFixedThreadPool(8);
            final java.util.concurrent.CountDownLatch latch2 =
                    new java.util.concurrent.CountDownLatch(candidates.size());
            final WsResult wsFinal = ws;
            for (int k = 0; k < candidates.size(); k++) {
                final String candidate = candidates.get(k);
                final int stagger = k;
                pool2.execute(new Runnable() {
                    @Override public void run() {
                        try { Thread.sleep(50L * (stagger % 8)); } catch (InterruptedException ignored) {}
                        ScanHit hit = tryCandidate(ctx, channel, candidate, user, pass, wsFinal, false);
                        hits.add(hit);
                        latch2.countDown();
                    }
                });
            }
            pool2.shutdown();
            while (!latch2.await(500, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                if (session.stopFlag) { pool2.shutdownNow(); return null; }
            }
            if (session.stopFlag) return null;
            java.util.Collections.sort(hits, new java.util.Comparator<ScanHit>() {
                @Override public int compare(ScanHit a, ScanHit b) {
                    int la = Integer.parseInt(a.ip.substring(a.ip.lastIndexOf('.') + 1));
                    int lb = Integer.parseInt(b.ip.substring(b.ip.lastIndexOf('.') + 1));
                    return la - lb;
                }
            });

            // ---- Decisao (garantia de seguranca) ----
            java.util.List<ScanHit> adoptable = new java.util.ArrayList<>();
            for (ScanHit hit : hits) {
                String verdict = adoptionVerdict(ctx, channel, storedMac, hit);
                hit.matchBasis = verdict.equals("adopt")
                        ? (hit.rtspAuth.equals("absent") ? "mac-only" : "mac+rtsp-proof")
                        : verdict.equals("adopt-weak") ? "password-only" : "none";
                log(session, hit.recordLine(runId));
                if (verdict.equals("adopt") || verdict.equals("adopt-weak")) {
                    adoptable.add(hit);
                } else {
                    log(session, "Candidata " + hit.ip + " descartada: " + verdictText(verdict, hit));
                }
            }
            if (adoptable.size() == 1) {
                return adoptCandidate(ctx, session, channel, storedMac, adoptable.get(0));
            }
            if (adoptable.size() > 1) {
                // Desempate pelo MAC registrado (so um pode ser a camera do canal).
                for (ScanHit hit : adoptable)
                    if (!storedMac.isEmpty() && storedMac.equalsIgnoreCase(hit.mac))
                        return adoptCandidate(ctx, session, channel, storedMac, hit);
                StringBuilder sb = new StringBuilder();
                for (ScanHit h : adoptable) sb.append(h.ip).append(" ");
                log(session, "Varias câmeras provaram a senha (" + sb.toString().trim()
                        + ") e nenhuma confere com o MAC registrado — nenhuma foi adotada. "
                        + "Cada câmera precisa da sua própria senha no app Yoosee.");
                session.status = "várias câmeras com a mesma senha";
                return null;
            }
            log(session, "Nenhuma câmera na rede foi identificada como a deste canal "
                    + "(MAC registrado " + (storedMac.isEmpty() ? "ausente" : storedMac)
                    + " + prova DESCRIBE). O canal fica OFFLINE — vazio e melhor que trocado. "
                    + "Confira a senha do canal e se a câmera esta ligada.");
            session.status = "câmera não encontrada; canal offline";
            return null;
        } catch (Exception ignored) {
        }
        return null;
    }

    private static String joinIps(java.util.List<String> ips) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ips.size(); i++) {
            if (i > 0) sb.append(" ");
            sb.append(ips.get(i));
        }
        return sb.toString();
    }

    // Sonda TCP com timeout; devolve os ms ou -1 (fechado/timeout).
    private static long tcpProbeMs(String ip, int port, int timeoutMs) {
        Socket probe = new Socket();
        long start = System.currentTimeMillis();
        try {
            probe.connect(new java.net.InetSocketAddress(ip, port), timeoutMs);
            return System.currentTimeMillis() - start;
        } catch (Exception ignored) {
            return -1;
        } finally {
            try { probe.close(); } catch (Exception ignored) {}
        }
    }

    // v0.47: auto-vinculacao — canal configurado sem MAC gravado
    // (instalacao nova, dados limpos ou vinculo nunca capturado)
    // vincula sozinho em segundo plano: leitura ONVIF do MAC +
    // prova de senha DESCRIBE, sem exigir abrir o ao vivo. Nunca
    // sobrescreve MAC existente nem adota MAC de outro canal.
    static boolean autoBindMac(Context ctx, int channel, String ip,
                               String user, String pass) {
        if (ctx == null || ip == null || ip.isEmpty()) return false;
        if (!storedMac(ctx, channel).isEmpty()) return true;
        try {
            ScanHit hit = tryCandidate(ctx, channel, ip, user, pass, null, false);
            String verdict = adoptionVerdict(ctx, channel, "", hit);
            if ("adopt".equals(verdict) && !hit.mac.isEmpty()) {
                storeMac(ctx, channel, hit.mac);
                DiagLog.log("[canal " + (channel + 1) + "] MAC " + hit.mac
                        + " vinculado automaticamente (auto-vinculacao v0.47).");
                return true;
            }
            DiagLog.log("[canal " + (channel + 1) + "] auto-vinculacao nao concluiu: "
                    + verdict + " mac=" + (hit.mac.isEmpty() ? "(nao lido)" : hit.mac));
        } catch (Exception e) {
            DiagLog.log("[canal " + (channel + 1) + "] auto-vinculacao falhou: " + e);
        }
        return false;
    }

    // Uma candidata: TCP 5000/554, impressao digital ONVIF e prova RTSP.
    // Nunca registra senha, Authorization, nonce ou URL com credenciais.
    private static ScanHit tryCandidate(Context ctx, int channel, String ip, String user, String pass,
                                        WsResult ws, boolean quick) {
        ScanHit hit = new ScanHit(ip);
        if (ws != null && ws.ips.contains(ip)) {
            hit.wsSeen = true;
            hit.wsXAddr = ws.xaddrByIp.get(ip) == null ? "" : ws.xaddrByIp.get(ip);
            hit.wsScopeMac = ws.scopeMacByIp.get(ip) == null ? "" : ws.scopeMacByIp.get(ip);
        }
        long ms5000 = tcpProbeMs(ip, 5000, quick ? 400 : 600);
        hit.tcp5000 = ms5000 >= 0;
        hit.tcp5000Ms = ms5000;
        hit.tcp554 = tcpProbeMs(ip, 554, quick ? 400 : 600) >= 0;
        try {
            Fingerprint fp = fingerprintCamera(ip, user, pass);
            hit.mac = fp.mac;
            hit.serial = fp.serial;
            hit.manufacturer = fp.manufacturer;
            hit.model = fp.model;
            hit.firmware = fp.firmware;
            hit.identity = fp.rawIdentity();
            hit.identityWeak = fp.mac.isEmpty();
            noteMacIp(ctx, fp.mac, ip);
        } catch (Exception ignored) {
        }
        try {
            hit.infoOk = onvifInfoOk(ip, user, pass);
            if (!quick) probeStreamAuth(hit, ip, user, pass);
        } catch (Exception ignored) {
        }
        try {
            probeRtspAuth(ctx, channel, hit, ip, user, pass, quick);
        } catch (Exception ignored) {
        }
        return hit;
    }

    // Veredito de adocao de uma candidata — a garantia de seguranca:
    // "adopt" = MAC confere com o registrado (ou nao ha MAC registrado
    // ainda, e a prova de senha estabelece a primeira vinculacao) E
    // DESCRIBE 200 com a senha do canal, E nenhum outro canal reivindica
    // esse MAC. Qualquer outra coisa = nao adota, canal fica offline.
    static String adoptionVerdict(Context ctx, int channel, String storedMac, ScanHit hit) {
        if (!hit.proofOk()) return "no-proof";
        if (!storedMac.isEmpty()) {
            if (hit.mac.isEmpty()) return "mac-unreadable";
            if (!hit.mac.equalsIgnoreCase(storedMac)) return "mac-mismatch";
            return "adopt";
        }
        // Sem MAC registrado: primeira vinculacao pela prova de senha.
        if (!hit.mac.isEmpty()) {
            int claimedBy = otherChannelClaimsMac(ctx, channel, hit.mac);
            if (claimedBy >= 0) return "claimed-by-other";
            return "adopt";
        }
        return "adopt-weak"; // prova de senha, mas sem MAC para capturar
    }

    static String verdictText(String verdict, ScanHit hit) {
        if (verdict.equals("mac-mismatch"))
            return MAC_MISMATCH_MSG + " (MAC encontrado: "
                    + (hit.mac.isEmpty() ? "não lido" : hit.mac) + ") — canal fica OFFLINE.";
        if (verdict.equals("mac-unreadable"))
            return "MAC da câmera não pode ser lido neste IP — sem confirmar a identidade, o canal fica OFFLINE.";
        if (verdict.equals("no-proof"))
            return "senha não provada (RTSP DESCRIBE: " + hit.rtspNote + ").";
        if (verdict.equals("claimed-by-other"))
            return "esta câmera (MAC " + hit.mac + ") já pertence a outro canal — não adotada.";
        return verdict;
    }

    // Adota a candidata vencedora: registra o MAC na primeira vinculacao
    // (nunca sobrescreve um MAC ja registrado) e atualiza o ultimo IP
    // visto. O IP guardado e so lastSeenIp — a identidade e o MAC.
    static String adoptCandidate(Context ctx, Session session, int channel, String storedMac, ScanHit hit) {
        if (storedMac.isEmpty() && !hit.mac.isEmpty()) {
            storeMac(ctx, channel, hit.mac);
            log(session, "MAC " + hit.mac + " registrado para este canal (primeira vinculacao pela senha). "
                    + "Daqui em diante só esta câmera (este MAC) vale para o canal.");
        }
        if (!hit.serial.isEmpty()) {
            ctx.getSharedPreferences("nvcat", Context.MODE_PRIVATE).edit()
                    .putString("cam_ch" + channel + "_serial", hit.serial).apply();
        }
        if (!hit.mac.isEmpty() && hit.rtspAuth.equals("absent")) {
            log(session, "Aviso: a câmera em " + hit.ip + " NÃO impõe autenticação RTSP (DESCRIBE anônimo 200) — "
                    + "a senha não pode ser provada nela; o vinculo vale pelo MAC " + hit.mac + ".");
        }
        if (hit.identityWeak)
            log(session, "Aviso: identidade fraca em " + hit.ip + " (MAC não lido) — vinculo pela senha apenas; "
                    + "o MAC sera capturado na próxima reconexão.");
        ctx.getSharedPreferences("nvcat", Context.MODE_PRIVATE).edit()
                .putString("cam_ch" + channel + "_ip", hit.ip).apply();
        log(session, "Câmera confirmada para o canal " + (channel + 1) + " em " + hit.ip
                + " (MAC " + (hit.mac.isEmpty() ? "não lido" : hit.mac)
                + " + DESCRIBE 200, " + hit.describeVariant + ").");
        return hit.ip;
    }

    private static class WsResult {
        java.util.List<String> ips = new java.util.ArrayList<>();
        Map<String, String> xaddrByIp = new HashMap<>();
        Map<String, String> scopeMacByIp = new HashMap<>();
    }

    // Passo 1 — WS-Discovery: Probe multicast ONVIF (239.255.255.250:3702,
    // tipo NetworkVideoTransmitter). Precisa do MulticastLock, senao o
    // Android descarta o multicast em silencio. 3 probes em ~4s; coleta
    // XAddrs + MAC de scopes. Nem toda Yoosee responde — por isso a
    // varredura suave continua existindo como retaguarda.
    private static WsResult wsDiscovery(Context ctx, Session session, String prefix) {
        WsResult result = new WsResult();
        WifiManager.MulticastLock lock = null;
        MulticastSocket sock = null;
        try {
            if (ctx != null) {
                try {
                    WifiManager wm = (WifiManager) ctx.getApplicationContext()
                            .getSystemService(Context.WIFI_SERVICE);
                    if (wm != null) {
                        lock = wm.createMulticastLock("cam-ws-discovery");
                        lock.setReferenceCounted(true);
                        lock.acquire();
                    }
                } catch (Exception ignored) {
                }
            }
            sock = new MulticastSocket();
            sock.setSoTimeout(1300);
            InetAddress group = InetAddress.getByName("239.255.255.250");
            try { sock.joinGroup(group); } catch (Exception ignored) {}
            long deadline = System.currentTimeMillis() + 4200;
            for (int probe = 0; probe < 3; probe++) {
                String id = UUID.randomUUID().toString();
                String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                        + "<s:Envelope xmlns:s=\"http://www.w3.org/2003/05/soap-envelope\" "
                        + "xmlns:a=\"http://schemas.xmlsoap.org/ws/2004/08/addressing\" "
                        + "xmlns:d=\"http://schemas.xmlsoap.org/ws/2005/04/discovery\">"
                        + "<s:Header><a:Action>http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</a:Action>"
                        + "<a:MessageID>urn:uuid:" + id + "</a:MessageID>"
                        + "<a:To>urn:schemas-xmlsoap-org:ws:2005:04:discovery</a:To></s:Header>"
                        + "<s:Body><d:Probe><d:Types>dn:NetworkVideoTransmitter</d:Types></d:Probe></s:Body></s:Envelope>";
                byte[] data = xml.getBytes("UTF-8");
                sock.send(new DatagramPacket(data, data.length, group, 3702));
                while (System.currentTimeMillis() < deadline) {
                    byte[] buf = new byte[8192];
                    DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                    try {
                        sock.receive(pkt);
                    } catch (java.net.SocketTimeoutException e) {
                        break;
                    }
                    String resp = new String(pkt.getData(), 0, pkt.getLength(), "UTF-8");
                    java.util.regex.Matcher xm = java.util.regex.Pattern
                            .compile("http://(\\d+\\.\\d+\\.\\d+\\.\\d+):(\\d+)").matcher(resp);
                    String foundIp = null;
                    while (xm.find()) {
                        foundIp = xm.group(1);
                        if (!result.ips.contains(foundIp)) result.ips.add(foundIp);
                        if (!result.xaddrByIp.containsKey(foundIp))
                            result.xaddrByIp.put(foundIp, "http://" + foundIp + ":" + xm.group(2));
                    }
                    java.util.regex.Matcher sm = java.util.regex.Pattern
                            .compile("onvif://www\\.onvif\\.org/mac/([0-9A-Fa-f:]{17})").matcher(resp);
                    if (foundIp != null && sm.find()) {
                        String scopeMac = normalizeMac(sm.group(1));
                        if (!scopeMac.isEmpty() && !result.scopeMacByIp.containsKey(foundIp))
                            result.scopeMacByIp.put(foundIp, scopeMac);
                    }
                }
                if (System.currentTimeMillis() >= deadline) break;
            }
            if (result.ips.isEmpty()) {
                log(session, "WS-Discovery: nenhuma câmera respondeu ao multicast "
                        + "(algumas Yoosee não respondem — a varredura cobre).");
            } else {
                log(session, "WS-Discovery: " + result.ips.size() + " câmera(s) responderam: "
                        + joinIps(result.ips));
            }
        } catch (Exception e) {
            log(session, "WS-Discovery falhou (" + (e.getMessage() == null ? "" : e.getMessage())
                    + ") — seguindo para a varredura.");
        } finally {
            if (sock != null) {
                try { sock.leaveGroup(InetAddress.getByName("239.255.255.250")); } catch (Exception ignored) {}
                try { sock.close(); } catch (Exception ignored) {}
            }
            if (lock != null) {
                try { if (lock.isHeld()) lock.release(); } catch (Exception ignored) {}
            }
        }
        return result;
    }

    // Compara identidades "MAC|serial": so declara "câmera diferente"
    // quando um campo presente dos dois lados discorda. Se um lado nao
    // informou MAC ou serial (Yoosee as vezes devolve serial vazio), a
    // comparacao e inconclusiva e nao bloqueia.
    static boolean identityMatches(String saved, String found) {
        if (saved == null || saved.isEmpty() || found == null || found.isEmpty()) return true;
        String savedMac = macPart(saved), foundMac = macPart(found);
        if (!savedMac.isEmpty() && !foundMac.isEmpty()
                && !savedMac.equalsIgnoreCase(foundMac)) return false;
        String savedSerial = serialPart(saved), foundSerial = serialPart(found);
        if (!savedSerial.isEmpty() && !foundSerial.isEmpty()
                && !savedSerial.equals(foundSerial)) return false;
        return true;
    }

    private static String macPart(String identity) {
        for (String part : identity.split("\\|"))
            if (part.contains(":")) return part.trim();
        return "";
    }

    private static String serialPart(String identity) {
        String[] parts = identity.split("\\|");
        return parts.length > 1 ? parts[parts.length - 1].trim() : "";
    }

    private static String cameraIdentity(String ip, String user, String pass) {
        return fingerprintCamera(ip, user, pass).rawIdentity();
    }

    private static String extractTag(String xml, String tag) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("<[^>]*" + tag + "[^>]*>([^<]+)<").matcher(xml);
        return m.find() ? m.group(1).trim() : "";
    }

    // ---------- DESCRIBE robusto (Yoosee / RtspServer barato) ----------
    static class Variant {
        int kind; String uri; String label;
        Variant(int kind, String uri, String label) { this.kind = kind; this.uri = uri; this.label = label; }
    }

    static class DescribeResult {
        Rtsp rtsp; String resp; String uri; String label; int kind; int style;
        DescribeResult(Rtsp rtsp, String resp, String uri, String label) {
            this(rtsp, resp, uri, label, -1, -1);
        }
        DescribeResult(Rtsp rtsp, String resp, String uri, String label, int kind, int style) {
            this.rtsp = rtsp; this.resp = resp; this.uri = uri; this.label = label;
            this.kind = kind; this.style = style;
        }
    }

    // v2.03: a forma que o DESCRIBE aceita NAO pode virar base do
    // SETUP/PLAY sem normalizar. Campo 22/12/2026 camera 1: DESCRIBE
    // somente "/onvif1" aceito, preferencia aprendida, SETUP montado
    // sobre a forma curta recusado 400 para sempre (Yoosee normal,
    // reiniciar camera nao apaga preferencia do gravador).
    static String normalizeSetupBase(String uri, String ip) {
        if (uri == null || uri.trim().isEmpty())
            return "rtsp://" + ip + ":554/onvif1";
        String u = uri.trim();
        if (u.startsWith("/")) return "rtsp://" + ip + ":554" + u;
        if (u.startsWith("rtsp:/") && !u.startsWith("rtsp://")) {
            String rest = u.substring(6);
            while (rest.startsWith("/")) rest = rest.substring(1);
            int slash = rest.indexOf('/');
            String host = slash < 0 ? rest : rest.substring(0, slash);
            String path = slash < 0 ? "/onvif1" : rest.substring(slash);
            if (host.isEmpty()) host = ip;
            return "rtsp://" + host + ":554" + path;
        }
        return absoluteNoUserinfoUri(u, ip);
    }

    static String trackUrlFor(String base, String control, String ip) {
        String b = normalizeSetupBase(base, ip);
        if (control == null || control.equals("*")) return b;
        String c = control.trim();
        if (c.startsWith("rtsp://")) return absoluteNoUserinfoUri(c, ip);
        if (c.startsWith("/")) return "rtsp://" + ip + ":554" + c;
        return b + (b.endsWith("/") ? "" : "/") + c;
    }

    // So aprende a forma depois de SETUP+PLAY aceitos. Se o DESCRIBE
    // foi na forma curta, aprende a forma absoluta equivalente.
    static void learnDescribePref(Context ctx, int channel, DescribeResult dr, String setupBase) {
        if (ctx == null || dr == null) return;
        int kind = dr.kind;
        if (kind == 1) kind = 7;
        else if (kind == 5) kind = 8;
        else if (kind == 2) kind = setupBase != null && setupBase.contains("/onvif2") ? 8 : 7;
        else if (kind == 6) kind = 8;
        if (kind < 0) return;
        ctx.getSharedPreferences("nvcat", Context.MODE_PRIVATE).edit()
                .putInt("cam_ch" + channel + "_describe_kind", kind)
                .putInt("cam_ch" + channel + "_describe_style", dr.style).apply();
    }

    static void invalidateDescribePref(Context ctx, int channel) {
        if (ctx == null) return;
        ctx.getSharedPreferences("nvcat", Context.MODE_PRIVATE).edit()
                .remove("cam_ch" + channel + "_describe_kind")
                .remove("cam_ch" + channel + "_describe_style").apply();
    }

    static String sanitizeUrl(String url) {
        if (url == null) return "";
        return url.replaceAll("://[^@/]+@", "://");
    }

    // Percent-encode de usuario/senha para embutir numa URL (RFC 3986):
    // tudo que nao for "unreserved" vira %XX, em UTF-8. Sem isso, uma
    // senha com @ : / # ? quebra o parse da URI e o servidor devolve 400.
    static String encodeUserinfo(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        try {
            for (byte b : s.getBytes("UTF-8")) {
                int c = b & 0xFF;
                if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                        || c == '-' || c == '_' || c == '.' || c == '~') sb.append((char) c);
                else sb.append(String.format("%%%02X", c));
            }
        } catch (Exception ignored) {}
        return sb.toString();
    }

    // Devolve a URL com o userinfo (se houver) percent-encoded; sem
    // userinfo, devolve a URL como esta. Nunca se envia usuario/senha
    // crus numa linha de requisicao RTSP.
    static String encodeUserinfoInUrl(String url) {
        if (url == null) return "";
        int schemeEnd = url.indexOf("://");
        if (schemeEnd < 0) return url;
        int slashAfter = url.indexOf('/', schemeEnd + 3);
        int at = url.lastIndexOf('@', slashAfter < 0 ? url.length() : slashAfter);
        if (at <= schemeEnd) return url;
        String userinfo = url.substring(schemeEnd + 3, at);
        int colon = userinfo.indexOf(':');
        String enc = colon < 0 ? encodeUserinfo(userinfo)
                : encodeUserinfo(userinfo.substring(0, colon)) + ":"
                        + encodeUserinfo(userinfo.substring(colon + 1));
        return url.substring(0, schemeEnd + 3) + enc + url.substring(at);
    }

    // Extrai host e caminho de uma URL RTSP, ignorando qualquer
    // userinfo embutido (que pode conter @ na senha e confundir regex).
    // Retorna {host, path}; usa o IP do canal se a URL nao trouxer host.
    static String[] parseRtspHostPath(String url, String ip) {
        String clean = url == null ? "" : url.trim();
        int schemeEnd = clean.indexOf("://");
        if (schemeEnd >= 0) {
            int slashAfter = clean.indexOf('/', schemeEnd + 3);
            int at = clean.lastIndexOf('@', slashAfter < 0 ? clean.length() : slashAfter);
            if (at > schemeEnd) clean = clean.substring(0, schemeEnd + 3) + clean.substring(at + 1);
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^rtsp://([^:/]+)(?::(\\d+))?(/.*)?$").matcher(clean);
        String host = ip;
        String path = "/onvif1";
        if (m.find()) {
            if (m.group(1) != null && !m.group(1).isEmpty()) host = m.group(1);
            if (m.group(3) != null && !m.group(3).isEmpty()) path = m.group(3);
        }
        return new String[]{host, path};
    }

    // A forma padrao absoluta COM porta e SEM usuario: a URI usada no
    // OPTIONS e a primeira tentativa de DESCRIBE.
    static String absoluteNoUserinfoUri(String url, String ip) {
        String[] hp = parseRtspHostPath(url, ip);
        return "rtsp://" + hp[0] + ":554" + hp[1];
    }

    private static String sanitizeResp(String resp) {
        if (resp == null) return "";
        String r = sanitizeUrl(resp).replace("\n", " / ").replace("\r", "");
        return r.length() > 600 ? r.substring(0, 600) + "..." : r;
    }

    private static Rtsp openRtsp(String ip, int port) throws Exception {
        return openRtspTimeout(ip, port, 10000);
    }

    private static Rtsp openRtspTimeout(String ip, int port, int timeoutMs) throws Exception {
        Rtsp rtsp = new Rtsp();
        rtsp.socket = new Socket();
        rtsp.socket.connect(new java.net.InetSocketAddress(ip, port), timeoutMs);
        rtsp.socket.setSoTimeout(timeoutMs);
        rtsp.in = new java.io.BufferedInputStream(rtsp.socket.getInputStream(), 65536);
        rtsp.out = rtsp.socket.getOutputStream();
        return rtsp;
    }

    // Formas de DESCRIBE, em ordem. 7=absoluta COM porta e SEM usuario
    // (rtsp://ip:554/onvif1) — a forma padrao, tentada PRIMEIRO agora:
    // ela nunca tinha sido tentada, e e a que o servidor Yoosee mais
    // provavelmente aceita. O servidor devolve 400 para a URL com
    // usuario/senha embutidos (pior se a senha tiver caracteres
    // especiais como @ : / # ?, que quebram o parse da URI) e fecha a
    // conexao para a forma sem porta. A autenticacao vai SEMPRE pelo
    // cabecalho Authorization (Digest apos 401), nunca crua na URL.
    // 0=URL original absoluta (userinfo percent-encoded), 1=somente o
    // caminho, 2="rtsp:/ip/caminho" (estilo BlueIris/Yoosee),
    // 3=absoluta sem porta/usuario, 4=absoluta com usuario/senha
    // (percent-encoded), 5/6=mesmas formas no /onvif2, 8=absoluta com
    // porta e sem usuario no /onvif2.
    static java.util.List<Variant> buildDescribeVariants(String url, String ip,
            String user, String pass, int prefKind) {
        String[] hp = parseRtspHostPath(url, ip);
        String host = hp[0];
        String path = hp[1];
        String path2 = path.startsWith("/onvif1") ? "/onvif2" + path.substring(7) : null;
        java.util.List<Variant> out = new java.util.ArrayList<>();
        addVariant(out, 7, "rtsp://" + host + ":554" + path, "absoluta com porta e sem usuário");
        addVariant(out, 0, encodeUserinfoInUrl(url), "URL original (absoluta)");
        addVariant(out, 1, path, "somente o caminho (" + path + ")");
        addVariant(out, 2, "rtsp:/" + host + path, "rtsp:/ip/caminho (estilo BlueIris/Yoosee)");
        addVariant(out, 3, "rtsp://" + host + path, "absoluta sem porta e sem usuário");
        if (user != null && !user.isEmpty())
            addVariant(out, 4, "rtsp://" + encodeUserinfo(user) + ":"
                    + encodeUserinfo(pass == null ? "" : pass)
                    + "@" + host + ":554" + path, "absoluta com usuário e senha");
        if (path2 != null) {
            addVariant(out, 5, path2, "somente o caminho (" + path2 + ")");
            addVariant(out, 6, "rtsp:/" + host + path2, "rtsp:/ip/onvif2");
            addVariant(out, 8, "rtsp://" + host + ":554" + path2,
                    "absoluta com porta e sem usuário (/onvif2)");
        }
        if (prefKind >= 0 && prefKind != 1 && prefKind != 5 && prefKind != 2 && prefKind != 6) {
            java.util.List<Variant> first = new java.util.ArrayList<>();
            java.util.List<Variant> rest = new java.util.ArrayList<>();
            for (Variant v : out) (v.kind == prefKind ? first : rest).add(v);
            first.addAll(rest);
            return first;
        }
        return out;
    }

    private static void addVariant(java.util.List<Variant> out, int kind, String uri, String label) {
        if (uri == null || uri.isEmpty()) return;
        for (Variant v : out) if (v.uri.equals(uri)) return;
        out.add(new Variant(kind, uri, label));
    }

    // Estilos de DESCRIBE (foto do console 11/12/2026 12:06): o OPTIONS
    // na mesma URI/conexao devolve 200, mas TODO DESCRIBE devolve 400 —
    // entao a forma da URI NAO era a causa. O que muda entre o OPTIONS
    // (200) e o DESCRIBE (400): o DESCRIBE vai sem Authorization e COM
    // o cabecalho "Accept: application/sdp". Hipoteses: (a) este servidor
    // exige autenticacao no DESCRIBE mas devolve 400 em vez de 401 quando
    // ela falta — nosso codigo so autenticava apos um 401, entao nunca
    // mandava a senha; (b) o cabecalho Accept e rejeitado por ele. Por
    // isso o DESCRIBE agora tenta, para cada forma de URI: sem auth +
    // com Accept (0), Basic preventivo + com Accept (1), sem auth + sem
    // Accept (2), Basic preventivo + sem Accept (3). O estilo que
    // funcionar fica guardado por canal (cam_ch<i>_describe_style) e e
    // tentado primeiro da proxima vez.
    static final int DSTYLE_PLAIN = 0;
    static final int DSTYLE_BASIC = 1;
    static final int DSTYLE_NO_ACCEPT = 2;
    static final int DSTYLE_BASIC_NO_ACCEPT = 3;

    static String describeStyleLabel(int style) {
        switch (style) {
            case DSTYLE_BASIC: return "Basic preventivo";
            case DSTYLE_NO_ACCEPT: return "sem Accept";
            case DSTYLE_BASIC_NO_ACCEPT: return "Basic preventivo sem Accept";
            default: return "padrao";
        }
    }

    static java.util.List<Integer> describeStyleOrder(Context ctx, int channel) {
        int pref = ctx == null ? -1 : ctx.getSharedPreferences("nvcat", Context.MODE_PRIVATE)
                .getInt("cam_ch" + channel + "_describe_style", -1);
        java.util.List<Integer> order = new java.util.ArrayList<>();
        if (pref >= 0 && pref <= 3) order.add(pref);
        int[] all = new int[]{DSTYLE_PLAIN, DSTYLE_BASIC, DSTYLE_NO_ACCEPT, DSTYLE_BASIC_NO_ACCEPT};
        for (int i = 0; i < all.length; i++) if (!order.contains(all[i])) order.add(all[i]);
        return order;
    }

    private static String describeWithStyle(Rtsp rtsp, String uri, String user, String pass, int style) throws Exception {
        boolean basic = style == DSTYLE_BASIC || style == DSTYLE_BASIC_NO_ACCEPT;
        boolean accept = style == DSTYLE_PLAIN || style == DSTYLE_BASIC;
        rtsp.authHeader = basic ? "Basic " + Base64.encodeToString(
                (user + ":" + pass).getBytes("UTF-8"), Base64.NO_WRAP) : "";
        String resp = rtsp.request("DESCRIBE", uri, accept ? "Accept: application/sdp\r\n" : null);
        if (resp.contains("401")) {
            String realm = grab(resp, "realm=\"", "\"");
            String nonce = grab(resp, "nonce=\"", "\"");
            if (realm != null && nonce != null) {
                String ha1 = md5(user + ":" + realm + ":" + pass);
                String ha2 = md5("DESCRIBE:" + uri);
                String response = md5(ha1 + ":" + nonce + ":" + ha2);
                rtsp.authHeader = "Digest username=\"" + user + "\", realm=\"" + realm
                        + "\", nonce=\"" + nonce + "\", uri=\"" + uri
                        + "\", response=\"" + response + "\"";
            } else {
                rtsp.authHeader = "Basic " + Base64.encodeToString(
                        (user + ":" + pass).getBytes("UTF-8"), Base64.NO_WRAP);
            }
            resp = rtsp.request("DESCRIBE", uri, accept ? "Accept: application/sdp\r\n" : null);
        }
        return resp;
    }

    private static String describeOnce(Rtsp rtsp, String uri, String user, String pass) throws Exception {
        return describeWithStyle(rtsp, uri, user, pass, DSTYLE_PLAIN);
    }

    // OPTIONS antes do primeiro DESCRIBE, como fazem BlueIris/VLC:
    // alguns servidores RTSP devolvem 400 para um DESCRIBE que chega
    // sem um OPTIONS antes na mesma conexao. Negocia Digest/Basic se
    // vier 401 (a senha vai so no cabecalho Authorization, nunca na
    // URI). Melhor esforco: se falhar, o DESCRIBE ainda e tentado.
    private static void optionsHandshake(Session session, Rtsp rtsp, String uri,
                                         String user, String pass) throws Exception {
        String resp = rtsp.request("OPTIONS", uri, null);
        if (resp.contains("401")) {
            String realm = grab(resp, "realm=\"", "\"");
            String nonce = grab(resp, "nonce=\"", "\"");
            if (realm != null && nonce != null) {
                String ha1 = md5(user + ":" + realm + ":" + pass);
                String ha2 = md5("OPTIONS:" + uri);
                String response = md5(ha1 + ":" + nonce + ":" + ha2);
                rtsp.authHeader = "Digest username=\"" + user + "\", realm=\"" + realm
                        + "\", nonce=\"" + nonce + "\", uri=\"" + uri
                        + "\", response=\"" + response + "\"";
            } else {
                rtsp.authHeader = "Basic " + Base64.encodeToString(
                        (user + ":" + pass).getBytes("UTF-8"), Base64.NO_WRAP);
            }
            resp = rtsp.request("OPTIONS", uri, null);
        }
        log(session, "OPTIONS (" + sanitizeUrl(uri) + "): " + sanitizeResp(resp));
        rtsp.authHeader = ""; // o DESCRIBE faz sua propria negociacao
        rtsp.session = ""; // a sessao do OPTIONS nao vale para o DESCRIBE
    }

    private static DescribeResult describeWithFallbacks(Session session, Context ctx, String ip,
            String url, String user, String pass, java.util.List<Variant> variants) throws Exception {
        java.util.regex.Matcher pm = java.util.regex.Pattern
                .compile("^rtsp://(?:[^@/]+@)?[^:/]+:(\\d+)/").matcher(url == null ? "" : url);
        int port = pm.find() ? Integer.parseInt(pm.group(1)) : 554;
        String lastResp = "";
        String optionsUri = absoluteNoUserinfoUri(url, ip);
        // v0.41: respiro apos o TEARDOWN da sessao anterior na
        // mesma camera -- ela segura o slot RTSP por um instante
        // e o OPTIONS seguinte caia em timeout (volta grade
        // 13/12 12:21, camera 4). Timeout curto (3,5s, era 10s):
        // camera travada falha rapido e a reconexao tenta de novo,
        // em vez de prender a thread por dezenas de segundos.
        cooldownAfterTeardown(session, ip);
        Rtsp rtsp = openRtspTimeout(ip, port, 3500);
        boolean optionsTimeout = false;
        try {
            optionsHandshake(session, rtsp, optionsUri, user, pass);
        } catch (Exception e) {
            optionsTimeout = isTimeout(e);
            log(session, "OPTIONS falhou: " + (e.getMessage() == null ? "" : e.getMessage())
                    + " -- fechando e repetindo uma vez em conexao nova.");
            try { rtsp.socket.close(); } catch (Exception ignored) {}
            sleepQuiet(700);
            if (session.stopFlag) throw new Exception("sessao encerrada durante a conexao");
            rtsp = openRtspTimeout(ip, port, 3500);
            try {
                optionsHandshake(session, rtsp, optionsUri, user, pass);
                optionsTimeout = false;
            } catch (Exception e2) {
                if (optionsTimeout && isTimeout(e2)) {
                    try { rtsp.socket.close(); } catch (Exception ignored) {}
                    throw new Exception("camera nao respondeu ao OPTIONS "
                            + "(sessao anterior presa nela?); "
                            + "tentando de novo na reconexao");
                }
                // Erro que nao e timeout: segue para o DESCRIBE.
            }
        }
        // Mesma conexao do OPTIONS e reutilizada no DESCRIBE (o OPTIONS
        // que acabou de dar 200 foi nela); so reabre se a conexao cair.
        java.util.List<Integer> styles = describeStyleOrder(ctx, session.channel);
        int describeTimeouts = 0;
        for (Variant v : variants) {
            if (session.stopFlag) {
                try { rtsp.socket.close(); } catch (Exception ignored) {}
                throw new Exception("sessao encerrada durante a conexao");
            }
            for (int si = 0; si < styles.size(); si++) {
                int style = styles.get(si);
                String vlabel = v.label + " + " + describeStyleLabel(style);
                try {
                    log(session, "Tentando DESCRIBE (" + vlabel + "): DESCRIBE "
                            + sanitizeUrl(v.uri) + " RTSP/1.0");
                    String resp = describeWithStyle(rtsp, v.uri, user, pass, style);
                    if (resp.contains("200")) {
                        // v2.03: nao aprende aqui; DESCRIBE aceito nao
                        // prova SETUP/PLAY. Aprende apos PLAY.
                        return new DescribeResult(rtsp, resp, v.uri, vlabel, v.kind, style);
                    }
                    lastResp = resp;
                    log(session, "DESCRIBE recusado (" + vlabel + "): " + sanitizeResp(resp));
                } catch (Exception e) {
                    lastResp = e.getMessage() == null ? "" : e.getMessage();
                    log(session, "DESCRIBE falhou (" + vlabel + "): " + lastResp);
                    try { rtsp.socket.close(); } catch (Exception ignored) {}
                    if (isTimeout(e) && ++describeTimeouts >= 2) {
                        // Camera travada: nao varre todas as formas
                        // a 3,5s cada. Falha rapido; a reconexao
                        // espera e tenta a sessao inteira de novo.
                        throw new Exception("camera nao respondeu ao "
                                + "DESCRIBE (timeout repetido); "
                                + "tentando de novo na reconexao");
                    }
                    sleepQuiet(700);
                    if (session.stopFlag)
                        throw new Exception("sessao encerrada durante a conexao");
                    rtsp = openRtspTimeout(ip, port, 3500);
                    try {
                        optionsHandshake(session, rtsp, optionsUri, user, pass);
                    } catch (Exception ignored) {
                        // Segue para o DESCRIBE mesmo sem OPTIONS.
                    }
                }
            }
        }
        try { rtsp.socket.close(); } catch (Exception ignored) {}
        throw new Exception("Câmera recusou o DESCRIBE em todas as formas. Ultima resposta: "
                + sanitizeResp(lastResp));
    }

    private static boolean isTimeout(Exception e) {
        return e instanceof java.net.SocketTimeoutException
                || (e.getMessage() != null
                        && e.getMessage().toLowerCase(Locale.US)
                                .contains("timed out"));
    }

    private static void sleepQuiet(long ms) {
        try { Thread.sleep(ms); } catch (Exception ignored) {}
    }

    private static void cooldownAfterTeardown(Session session, String ip) {
        if (ip != null && ip.equals(session.lastTeardownIp)
                && session.lastTeardownAtMs > 0) {
            long since = System.currentTimeMillis()
                    - session.lastTeardownAtMs;
            if (since < 1200) {
                log(session, "Respiro de " + (1200 - since)
                        + "ms apos o TEARDOWN anterior em " + ip
                        + " antes de reconectar.");
                sleepQuiet(1200 - since);
            }
        }
    }

    // TEARDOWN de verdade, sempre: timeout curto para nao prender
    // a thread, fecha UDP e socket, marca o instante para o
    // respiro da proxima sessao na mesma camera.
    private static void teardownRtsp(Session session, Rtsp rtsp,
                                     DatagramSocket udp, String url,
                                     String ip) {
        long t0 = System.currentTimeMillis();
        String result = "sem sessao";
        if (rtsp != null) rtsp.playing = false;
        if (rtsp != null && rtsp.socket != null
                && !rtsp.socket.isClosed()) {
            try {
                if (rtsp.interleaved) {
                    rtsp.sendOnly("TEARDOWN", url);
                    result = "enviado (TCP interleaved)";
                } else {
                    rtsp.socket.setSoTimeout(700);
                    String resp = rtsp.request("TEARDOWN", url, null);
                    result = resp.split("\n")[0].trim();
                }
            } catch (Exception e) {
                result = "sem resposta (" + e.getMessage() + ")";
            }
            try { rtsp.socket.shutdownInput(); } catch (Exception ignored) {}
            try { rtsp.socket.shutdownOutput(); } catch (Exception ignored) {}
            try { rtsp.socket.close(); } catch (Exception ignored) {}
        }
        if (udp != null) {
            try { udp.close(); } catch (Exception ignored) {}
        }
        if (session.activeRtsp == rtsp) session.activeRtsp = null;
        if (session.activeUdp == udp) session.activeUdp = null;
        session.activeRtspUrl = "";
        session.lastTeardownAtMs = System.currentTimeMillis();
        session.lastTeardownIp = ip == null ? "" : ip;
        log(session, "TEARDOWN RTSP em " + ip + ": " + result
                + " (" + (System.currentTimeMillis() - t0)
                + "ms); socket fechado.");
    }

    // ---------- RTSP ----------
    private static class Rtsp {
        Socket socket;
        java.io.InputStream in;
        boolean interleaved = false;
        OutputStream out;
        int cseq = 0;
        String session = "";
        String authHeader = "";
        String base;
        // v0.57: RTP interleaved que chegou ANTES da resposta do
        // PLAY (camera comeca a enviar video junto/antes do 200).
        // Guardado aqui e entregue ao pipeline depois, em ordem.
        // Cada item: 1 byte de canal interleaved + pacote RTP.
        final java.util.ArrayDeque<byte[]> earlyRtp = new java.util.ArrayDeque<>();
        int earlyRtpCount = 0;
        int lastChannel = 0; // canal do ultimo readInterleaved
        // v0.90: PTZ dentro da sessao RTSP autenticada (hipotese
        // YooFree). A thread PTZ escreve no MESMO socket do ao
        // vivo; writeLock serializa TODAS as escritas (request,
        // keepalive, PTZ) para nunca entrelacar bytes de dois
        // pedidos. A leitura continua so da thread da sessao:
        // readInterleaved ja consome respostas RTSP no fluxo.
        final Object writeLock = new Object();
        volatile boolean playing = false; // PLAY aceito, fluxo vivo
        // CSeq -> metodo dos pedidos sem leitura sincrona
        // (keepalive/PTZ); a resposta e casada em readInterleaved.
        final java.util.concurrent.ConcurrentHashMap<Integer, String>
                pendingMethods =
                new java.util.concurrent.ConcurrentHashMap<Integer, String>();
        volatile String lastPtzResponse = ""; // "cseq|RTSP/1.0 200 OK"

        String request(String method, String url, String extra) throws Exception {
            synchronized (writeLock) {
                cseq++;
                StringBuilder sb = new StringBuilder();
                sb.append(method).append(" ").append(url).append(" RTSP/1.0\r\n");
                sb.append("CSeq: ").append(cseq).append("\r\n");
                sb.append("User-Agent: MeuAndroidCam\r\n");
                if (!session.isEmpty()) sb.append("Session: ").append(session).append("\r\n");
                if (!authHeader.isEmpty()) sb.append("Authorization: ").append(authHeader).append("\r\n");
                if (extra != null) sb.append(extra);
                sb.append("\r\n");
                out.write(sb.toString().getBytes("UTF-8"));
                out.flush();
            }
            String status = readLineSkippingInterleaved(method);
            if (status == null) throw new Exception("Câmera fechou a conexão");
            // v0.57: PLAY inferido (RTP ja fluindo sem resposta
            // textual): nao ha cabecalhos para ler; o fluxo segue
            // direto para o pipeline via earlyRtp/readInterleaved.
            if (status.contains("(inferido:")) return status + "\n\n";
            StringBuilder headers = new StringBuilder(status).append("\n");
            int len = 0;
            String line;
            while ((line = readLineSkippingInterleaved(method)) != null && !line.isEmpty()) {
                headers.append(line).append("\n");
                String low = line.toLowerCase(Locale.US);
                if (low.startsWith("content-length:"))
                    len = Integer.parseInt(line.substring(15).trim());
                if (low.startsWith("session:"))
                    session = line.substring(8).trim().split(";")[0];
            }
            String body = "";
            if (len > 0) {
                byte[] buf = new byte[len];
                int read = 0;
                while (read < len) {
                    int n = in.read(buf, read, len - read);
                    if (n < 0) break;
                    read += n;
                }
                body = new String(buf, 0, read, "UTF-8");
            }
            return headers.toString() + "\n" + body;
        }
        // v0.57: le uma linha de resposta RTSP pulando frames
        // interleaved ($ canal len16) que a camera enviou antes/
        // junto da resposta (log 14/12: PLAY "recusado" era video
        // binario). Frames do canal 0 (RTP) sao bufferizados em
        // earlyRtp e entregues ao pipeline em readInterleaved();
        // canal 1 (RTCP) descartado. Se a camera nunca mandar a
        // resposta do PLAY mas ja estiver enviando RTP em volume,
        // o PLAY e dado como aceito (inferido) em vez de derrubar
        // a sessao. Fora do modo interleaved, comportamento igual
        // ao anterior (readLineRaw puro).
        String readLineSkippingInterleaved(String method) throws Exception {
            if (!interleaved) return readLineRaw();
            long deadline = System.currentTimeMillis() + 8000;
            while (true) {
                int c = in.read();
                if (c < 0) return null;
                if (c == '$') {
                    int ch = in.read();
                    int hi = in.read(), lo = in.read();
                    if (ch < 0 || hi < 0 || lo < 0)
                        throw new Exception("Fluxo TCP truncado");
                    int flen = (hi << 8) | lo;
                    byte[] pkt = new byte[flen];
                    int read = 0;
                    while (read < flen) {
                        int n = in.read(pkt, read, flen - read);
                        if (n < 0) throw new Exception("Fluxo TCP truncado");
                        read += n;
                    }
                    if (ch == 0 || ch == 2) {
                        byte[] tagged = new byte[pkt.length + 1];
                        tagged[0] = (byte) ch;
                        System.arraycopy(pkt, 0, tagged, 1, pkt.length);
                        earlyRtp.add(tagged);
                        earlyRtpCount++;
                        // teto de memoria: ~1200 pacotes; alem disso
                        // descarta os mais antigos (o decoder ressincroniza
                        // no proximo quadro-chave; legado continua do
                        // intra-refresh).
                        while (earlyRtp.size() > 1200) earlyRtp.poll();
                    }
                    if ("PLAY".equals(method) && earlyRtpCount >= 60
                            && System.currentTimeMillis() > deadline - 5000) {
                        // 3s+ de RTP sem resposta textual: camera ja
                        // esta transmitindo; PLAY aceito de fato.
                        return "RTSP/1.0 200 OK (inferido: camera ja enviando RTP, "
                                + earlyRtpCount + " pacotes antes da resposta)";
                    }
                    if (System.currentTimeMillis() > deadline
                            && "PLAY".equals(method) && earlyRtpCount > 0) {
                        return "RTSP/1.0 200 OK (inferido: camera ja enviando RTP, "
                                + earlyRtpCount + " pacotes antes da resposta)";
                    }
                    continue;
                }
                // primeiro byte da linha: le o resto
                StringBuilder line = new StringBuilder();
                if (c != '\r' && c != '\n') line.append((char) c);
                if (c == '\n') return line.toString();
                int d;
                while ((d = in.read()) >= 0) {
                    if (d == '\n') break;
                    if (d != '\r') line.append((char) d);
                }
                return line.toString();
            }
        }
        String readLineRaw() throws Exception {
            StringBuilder sb = new StringBuilder();
            int c;
            boolean any = false;
            while ((c = in.read()) >= 0) {
                any = true;
                if (c == '\n') break;
                if (c != '\r') sb.append((char) c);
            }
            if (!any) return null;
            return sb.toString();
        }
        // TV v0.4: le um pacote RTP interleaved ($ canal len16).
        // Respostas RTSP (keepalive) no meio do fluxo sao puladas.
        byte[] readInterleaved() throws Exception {
            byte[] early = earlyRtp.poll();
            if (early != null) {
                lastChannel = early[0] & 0xFF;
                byte[] pkt = new byte[early.length - 1];
                System.arraycopy(early, 1, pkt, 0, pkt.length);
                return pkt;
            }
            while (true) {
                int c = in.read();
                if (c < 0) throw new Exception("Camera fechou a conexao TCP");
                if (c == '$') {
                    int ch = in.read();
                    int hi = in.read(), lo = in.read();
                    if (ch < 0 || hi < 0 || lo < 0)
                        throw new Exception("Fluxo TCP truncado");
                    int len = (hi << 8) | lo;
                    byte[] pkt = new byte[len];
                    int read = 0;
                    while (read < len) {
                        int n = in.read(pkt, read, len - read);
                        if (n < 0) throw new Exception("Fluxo TCP truncado");
                        read += n;
                    }
                    if (ch == 0 || ch == 2) { // 0 video, 2 audio
                        lastChannel = ch;
                        return pkt;
                    } // 1/3 = RTCP, ignora
                } else if (c == 'R') {
                    // resposta RTSP: consome ate linha vazia + body
                    String first = "R" + readLineRaw();
                    int len = 0; String line; int respCseq = -1;
                    while ((line = readLineRaw()) != null && !line.isEmpty()) {
                        String low = line.toLowerCase(Locale.US);
                        if (low.startsWith("content-length:"))
                            len = Integer.parseInt(line.substring(15).trim());
                        if (low.startsWith("cseq:"))
                            try { respCseq = Integer.parseInt(
                                    line.substring(5).trim()); }
                            catch (Exception ignored) {}
                    }
                    while (len > 0) {
                        byte[] skip = new byte[Math.min(len, 4096)];
                        int n = in.read(skip, 0, skip.length);
                        if (n < 0) break;
                        len -= n;
                    }
                    // v0.90: casa a resposta com o pedido (keepalive
                    // some em silencio; PTZ loga, e o diagnostico
                    // da hipotese sessao).
                    String m = respCseq >= 0
                            ? pendingMethods.remove(respCseq) : null;
                    if (m != null && m.startsWith("SET_PARAMETER")) {
                        lastPtzResponse = respCseq + "|" + first;
                        DiagLog.log("PTZ sessao resposta CSeq=" + respCseq
                                + " (" + m + "): " + first);
                    }
                }
                // outros bytes: ressincroniza procurando $ ou R
            }
        }
        void sendOnly(String method, String url) {
            try {
                synchronized (writeLock) {
                    cseq++;
                    pendingMethods.put(cseq, method);
                    StringBuilder sb = new StringBuilder();
                    sb.append(method).append(" ").append(url).append(" RTSP/1.0\r\n");
                    sb.append("CSeq: ").append(cseq).append("\r\n");
                    if (!session.isEmpty()) sb.append("Session: ").append(session).append("\r\n");
                    if (!authHeader.isEmpty()) sb.append("Authorization: ").append(authHeader).append("\r\n");
                    sb.append("\r\n");
                    out.write(sb.toString().getBytes("UTF-8"));
                    out.flush();
                }
            } catch (Exception ignored) {}
        }
        // v0.90: passo PTZ dentro da sessao autenticada que ja
        // esta tocando (hipotese YooFree; codigo original, so o
        // formato do protocolo): SET_PARAMETER no mesmo socket,
        // CSeq crescente, Session do SETUP, Digest recalculado
        // para SET_PARAMETER+url (o authHeader guardado e do
        // PLAY, nao serve), "Content-type: ptzCmd: DIR" com
        // espaco. Nao le resposta: quem consome e o
        // readInterleaved da thread da sessao (loga a resposta).
        // Retorna o CSeq enviado, ou -1 se nao escreveu.
        int sendPtzCmd(String url, String dir, String user, String pass) {
            try {
                // v0.91: bytes identicos aos do cliente que funciona
                // nessas cameras (formato de protocolo, codigo
                // original): URL SEM a porta :554 e SEM header
                // Authorization. Na v0.90 mandavamos rtsp://ip:554/...
                // com Digest recalculado e a camera respondeu 200
                // generico sem mover; o cliente de referencia abre a
                // sessao sem DESCRIBE/sem auth e o PTZ sai limpo:
                // SET_PARAMETER rtsp://ip/onvif1, CSeq, Session,
                // Content-type: ptzCmd: DIR. Uma variavel por vez:
                // so o pedido PTZ muda, sessao de video intacta.
                String ptzUrl = url.replaceFirst(
                        "^(rtsp://[^/:]+):554(/.*)$", "$1$2");
                String auth = "";
                synchronized (writeLock) {
                    if (!playing || socket == null || socket.isClosed())
                        return -1;
                    cseq++;
                    pendingMethods.put(cseq, "SET_PARAMETER ptzCmd: " + dir);
                    StringBuilder sb = new StringBuilder();
                    sb.append("SET_PARAMETER ").append(ptzUrl)
                            .append(" RTSP/1.0\r\n");
                    sb.append("CSeq: ").append(cseq).append("\r\n");
                    if (!session.isEmpty())
                        sb.append("Session: ").append(session).append("\r\n");
                    if (!auth.isEmpty())
                        sb.append("Authorization: ").append(auth).append("\r\n");
                    sb.append("Content-type: ptzCmd: ").append(dir)
                            .append("\r\n");
                    sb.append("\r\n");
                    out.write(sb.toString().getBytes("UTF-8"));
                    out.flush();
                    return cseq;
                }
            } catch (Exception e) {
                DiagLog.log("PTZ sessao ptzCmd: " + dir
                        + " erro ao escrever: " + e);
                return -1;
            }
        }
    }

    private static String md5(String s) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        byte[] d = md.digest(s.getBytes("UTF-8"));
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static void record(final Session session, Context ctx, String name, String ip, String user,
                               String pass, String stream, String baseDir) throws Exception {
        session.audioMuted = true; // toda sessao nasce mutada
        if (ip == null || ip.trim().isEmpty())
            throw new Exception("IP do canal vazio — configure o IP ou marque 'Fixar senha' para a varredura achar a câmera.");
        String path = stream.startsWith("/") ? stream : "/" + stream;
        String url = "rtsp://" + ip + ":554" + path;
        // PORTAO DE IDENTIDADE (garantia de seguranca): confirma que
        // a camera neste IP E a deste canal. MAC registrado e
        // diferente = OUTRA camera: nao grava, nao sobrescreve o
        // MAC registrado, aborta (o loop de reconexao procura a
        // camera certa; o canal fica OFFLINE em vez de trocar).
        // Sem MAC registrado ainda, a prova de senha (DESCRIBE,
        // abaixo) decide a primeira vinculacao.
        // v0.40: verificacao RECENTE do mesmo canal/IP/credencial
        // (grade -> tela cheia em segundos) e reusada sem bloquear
        // a imagem, com conferencia em segundo plano. Sem reuso e
        // MAC nao lido: gravacao continua bloqueada, mas o AO VIVO
        // abre com a prova de senha e a identidade confirma em
        // segundo plano (pendente = nao grava). Antes, ONVIF
        // travado derrubava a tela cheia por 25s+ e matava a sessao.
        int onvifPort = ctx == null ? 5000 : ctx.getSharedPreferences("nvcat",
                Context.MODE_PRIVATE).getInt("ch" + session.channel + "_onvifPort", 5000);
        String storedMac = storedMac(ctx, session.channel);
        boolean liveOnlyWanted = session.wantLive && !session.wantRecord;
        boolean reuse = recentVerified(session, storedMac, ip, user, pass);
        Fingerprint fp = new Fingerprint();
        boolean identityPendingNow = false;
        if (reuse) {
            fp.mac = storedMac;
            log(session, "Identidade reusada da verificacao de ha "
                    + ((System.currentTimeMillis() - session.verifiedAtMs) / 1000)
                    + "s (MAC " + storedMac + " em " + ip
                    + ", senha provada); conferindo em segundo plano.");
            verifyIdentityAsync(session, ip, user, pass, onvifPort, storedMac);
        } else {
            session.status = "confirmando identidade\u2026";
            fp = fingerprintCamera(ip, user, pass, onvifPort);
            // Mesmo sendo outra camera neste IP, a leitura alimenta o
            // registro compartilhado: o canal dono dela acha o IP novo
            // sem varredura (v1.13).
            noteMacIp(ctx, fp.mac, ip);
            if (!storedMac.isEmpty()) {
                if (fp.mac.isEmpty()) {
                    if (!liveOnlyWanted)
                        throw new Exception("identidade da câmera em " + ip
                                + " não confirmada (MAC não lido) — gravação bloqueada para não trocar de câmera");
                    identityPendingNow = true;
                    session.identityPending = true;
                    session.status = "identidade pendente \u2014 ao vivo sem gravar";
                    log(session, "MAC nao lido em " + ip + " (ONVIF sem "
                            + "resposta): ao vivo abre com a prova de senha, "
                            + "gravacao bloqueada ate a identidade confirmar "
                            + "em segundo plano.");
                    verifyIdentityAsync(session, ip, user, pass, onvifPort,
                            storedMac);
                } else if (!fp.mac.equalsIgnoreCase(storedMac)) {
                    log(session, MAC_MISMATCH_MSG + " (MAC em " + ip + ": " + fp.mac
                            + "; MAC registrado: " + storedMac + ") — gravação bloqueada.");
                    throw new Exception(MAC_MISMATCH_MSG);
                } else {
                    log(session, "Identidade confirmada: MAC " + fp.mac + " confere com o registrado.");
                }
            } else if (!fp.mac.isEmpty()) {
                log(session, "Sem MAC registrado ainda — a prova de senha (DESCRIBE) vai decidir; "
                        + "se aceita, o MAC " + fp.mac + " sera registrado para este canal.");
            } else {
                log(session, "Sem MAC registrado e MAC não lido em " + ip
                        + " (identidade fraca) — a prova de senha (DESCRIBE) vai decidir.");
            }
        }
        if (!fp.serial.isEmpty() && ctx != null) {
            ctx.getSharedPreferences("nvcat", Context.MODE_PRIVATE).edit()
                    .putString("cam_ch" + session.channel + "_serial", fp.serial).apply();
        }
        // Endereco real do stream via ONVIF, so quando o ONVIF esta
        // responsivo: com reuso/pendente ele pode estar travado e o
        // endereco padrao (rtsp://ip:554/onvifN) ja funciona.
        if (!reuse && !identityPendingNow) {
            try {
                String onvifUrl = onvifStreamUri(ip, user, pass, path.contains("2"));
                if (onvifUrl != null && onvifUrl.startsWith("rtsp://")) {
                    url = onvifUrl;
                    log(session, "ONVIF respondeu o endereço do stream.");
                }
            } catch (Exception e) {
                log(session, "ONVIF não respondeu (" + e.getMessage() + "), usando endereço padrão.");
            }
        }
        session.status = "conectando \u00e0 c\u00e2mera\u2026";
        log(session, "Conectando em " + sanitizeUrl(url) + " ...");
        // DESCRIBE com tentativas em varias formas. Confirmado em
        // 11/12/2026: as senhas das cameras tem caracteres especiais, e
        // embutir a senha crua na URL quebra o parse da URI no servidor
        // RTSP barato da Yoosee (HiSilicon RtspServer) — por isso todo
        // DESCRIBE com usuario/senha na URL devolvia 400, enquanto o
        // ONVIF aceitava a mesma senha (ela vai no corpo SOAP, nunca
        // numa URL). A primeira forma agora e a absoluta COM porta e
        // SEM usuario (rtsp://ip:554/onvif1), com a senha so no
        // cabecalho Authorization (Digest apos 401), e um OPTIONS e
        // enviado antes do primeiro DESCRIBE, como fazem BlueIris/VLC.
        // Tenta cada forma uma vez, nesta ordem, e guarda a que
        // funcionou para tentar ela primeiro da proxima vez.
        // Correcao 11/12/2026 12:06: o OPTIONS devolve 200 na mesma URI
        // em que todo DESCRIBE devolve 400 — a forma da URI NAO era a
        // causa. O DESCRIBE vai sem Authorization e com Accept, e este
        // servidor parece exigir autenticacao no DESCRIBE sem desafiar
        // com 401 (ou rejeita o Accept). Por isso cada forma de URI
        // agora tenta tambem Basic preventivo e/ou sem Accept.
        int prefKind = ctx.getSharedPreferences("nvcat", Context.MODE_PRIVATE)
                .getInt("cam_ch" + session.channel + "_describe_kind", -1);
        java.util.List<Variant> variants = buildDescribeVariants(url, ip, user, pass, prefKind);
        DescribeResult dr = describeWithFallbacks(session, ctx, ip, url, user, pass, variants);
        Rtsp rtsp = dr.rtsp;
        // v0.41: daqui em diante TODA saida (erro, timeout, parada)
        // passa pelo TEARDOWN no finally. Antes, excecao no
        // SETUP/PLAY/timeout vazava o socket e a camera segurava
        // a sessao, recusando a proxima conexao.
        DatagramSocket udp = null;
        AudioPipe audioPipeF = null;
        try {
        String resp = dr.resp;
        url = normalizeSetupBase(dr.uri, ip); // v2.03: SETUP/PLAY sempre absolutos
        rtsp.base = url;
        log(session, "DESCRIBE aceito com: " + dr.label);
        // Prova de senha OK (DESCRIBE 200): se ainda nao ha MAC registrado,
        // captura o MAC desta camera como identidade do canal (primeira
        // vinculacao). Um MAC ja registrado nunca e sobrescrito aqui.
        if (storedMac.isEmpty() && fp.mac.isEmpty()) {
            // Imagem ao vivo provada, mas MAC vazio: tenta de novo agora
            // que a camera ja aceitou a senha (pode ter estado ocupada).
            log(session, "Senha provada, mas MAC ainda vazio. Repetindo leitura ONVIF...");
            Fingerprint fp2 = fingerprintCamera(ip, user, pass, onvifPort);
            noteMacIp(ctx, fp2.mac, ip);
            if (!fp2.mac.isEmpty()) fp = fp2;
            else log(session, "MAC continua vazio apos a prova de senha. Motivo: " + fp2.diag);
        }
        session.camMac = !fp.mac.isEmpty() ? fp.mac : storedMac;
        if (storedMac.isEmpty() && !fp.mac.isEmpty()) {
            storeMac(ctx, session.channel, fp.mac);
            storedMac = fp.mac;
            log(session, "MAC " + fp.mac + " registrado para este canal (primeira vinculacao pela senha).");
        }
        // v0.40: prova de senha fresca + MAC conferido = identidade
        // verificada reusavel na proxima transicao (grade/tela
        // cheia). Pendente (MAC nao lido) NAO marca: so a
        // conferencia em segundo plano pode liberar a gravacao.
        session.passwordProofAtMs = System.currentTimeMillis();
        if (!identityPendingNow && !storedMac.isEmpty()
                && storedMac.equalsIgnoreCase(fp.mac))
            markVerified(session, storedMac, ip, user, pass);
        String sdp = resp.substring(resp.indexOf("\n\n") + 2);
        log(session, "Câmera respondeu. Preparando gravação...");
        // v0.39: pastas pre-criadas em paralelo, antes dos quadros.
        if (session.wantRecord) {
            File preBase = (baseDir == null || baseDir.isEmpty())
                    ? Environment.getExternalStorageDirectory()
                    : new File(baseDir);
            precreateTreeAsync(session, name, preBase);
        }

        // faixa de video e parametros H.264
        String control = null;
        // v0.85: trilha de audio do SDP (m=audio), se houver.
        String audioControl = null;
        int audioCodec = AudioPipe.CODEC_NONE;
        int audioRate = 0, audioChannels = 1;
        byte[] audioAsc = null;
        String audioSdpDesc = "";
        byte[] sps = null, pps = null, vps = null;
        boolean hevc = sdp.toUpperCase(Locale.US).contains("H265") || sdp.toUpperCase(Locale.US).contains("HEVC");
        boolean inVideo = false;
        boolean inAudio = false;
        for (String l : sdp.split("\n")) {
            l = l.trim();
            if (l.startsWith("m=video")) { inVideo = true; inAudio = false; }
            else if (l.startsWith("m=audio")) { inAudio = true; inVideo = false; }
            else if (l.startsWith("m=")) { inVideo = false; inAudio = false; }
            if (inAudio) {
                if (l.startsWith("a=control:"))
                    audioControl = l.substring(10).trim();
                String up = l.toUpperCase(Locale.US);
                if (up.contains("A=RTpMAP:".toUpperCase(Locale.US))
                        || up.startsWith("A=RTPMAP:")) {
                    // a=rtpmap:8 PCMA/8000  |  a=rtpmap:97 MPEG4-GENERIC/16000/1
                    String v = l.substring(l.indexOf(' ') + 1).trim();
                    audioSdpDesc = v;
                    String[] parts = v.split("/");
                    String codecNameSdp = parts[0].trim().toUpperCase(Locale.US);
                    if (parts.length > 1) {
                        try { audioRate = Integer.parseInt(parts[1].trim()); }
                        catch (Exception ignored) {}
                    }
                    if (parts.length > 2) {
                        try { audioChannels = Integer.parseInt(parts[2].trim()); }
                        catch (Exception ignored) {}
                    }
                    if (codecNameSdp.equals("PCMA")) audioCodec = AudioPipe.CODEC_PCMA;
                    else if (codecNameSdp.equals("PCMU")) audioCodec = AudioPipe.CODEC_PCMU;
                    else if (codecNameSdp.equals("MPEG4-GENERIC") || codecNameSdp.equals("AAC"))
                        audioCodec = AudioPipe.CODEC_AAC;
                }
                if (up.contains("CONFIG=")) {
                    String hex = l.substring(up.indexOf("CONFIG=") + 7)
                            .split(";")[0].trim();
                    try {
                        audioAsc = new byte[hex.length() / 2];
                        for (int i = 0; i < audioAsc.length; i++)
                            audioAsc[i] = (byte) Integer.parseInt(
                                    hex.substring(i * 2, i * 2 + 2), 16);
                    } catch (Exception ignored) { audioAsc = null; }
                }
                continue;
            }
            if (!inVideo) continue;
            if (l.startsWith("a=control:")) control = l.substring(10).trim();
            if (l.contains("sprop-vps=")) {
                vps = decodeSprop(l.substring(l.indexOf("sprop-vps=") + 10));
            }
            if (l.contains("sprop-sps=")) {
                sps = decodeSprop(l.substring(l.indexOf("sprop-sps=") + 10));
            }
            if (l.contains("sprop-pps=")) {
                pps = decodeSprop(l.substring(l.indexOf("sprop-pps=") + 10));
            }
            if (l.contains("sprop-parameter-sets=")) {
                String v = l.substring(l.indexOf("sprop-parameter-sets=") + 21).split(";")[0].trim();
                String[] parts = v.split(",");
                if (parts.length >= 3) {
                    vps = decodeSprop(parts[0]);
                    sps = decodeSprop(parts[1]);
                    pps = decodeSprop(parts[2]);
                } else if (parts.length >= 2) {
                    sps = decodeSprop(parts[0]);
                    pps = decodeSprop(parts[1]);
                }
            }
        }
        String trackUrl = trackUrlFor(url, control, ip);
        log(session, "SETUP em " + sanitizeUrl(trackUrl)
                + " (control=" + (control == null ? "-" : control)
                + ", DESCRIBE " + sanitizeUrl(dr.uri) + ").");

        String audioTrackUrl = null;
        if (audioControl != null && !audioControl.equals("*")) {
            audioTrackUrl = trackUrlFor(url, audioControl, ip);
        } else if (audioCodec != AudioPipe.CODEC_NONE) {
            audioTrackUrl = url;
        }
        if (audioCodec != AudioPipe.CODEC_NONE && audioAsc != null) {
            int r = AudioPipe.rateFromAsc(audioAsc);
            if (r > 0) audioRate = r;
            int c = AudioPipe.channelsFromAsc(audioAsc);
            if (c > 0) audioChannels = c;
        }
        // Fila de quadros AAC prontos para o muxer (preenchida pelo
        // AudioPipe no proprio loop; drenada a cada quadro de video
        // POR JANELA DE PTS do segmento -- ver drainAudioWindow).
        // Teto de 300 quadros (~19s a 16kHz): estouro descarta o
        // mais antigo e CONTA (antes descartava em silencio, uma
        // das causas de amostrasAudio variar tanto por segmento).
        final java.util.ArrayDeque<Object[]> pendingAac =
                new java.util.ArrayDeque<Object[]>();
        final long[] aacCapDropped = new long[1];
        AudioPipe audioPipe = null;
        if (audioCodec != AudioPipe.CODEC_NONE) {
            audioPipe = new AudioPipe(audioCodec, audioRate, audioChannels,
                    audioAsc, new AudioPipe.AacSink() {
                        @Override public void onAac(byte[] frame, long nano) {
                            pendingAac.add(new Object[]{frame, nano});
                            notifyRelayAudio(session, frame);
                            while (pendingAac.size() > 300) {
                                pendingAac.poll();
                                aacCapDropped[0]++;
                            }
                        }
                    });
            audioPipe.setMuted(session.audioMuted);
            session.audioPipe = audioPipe;
            session.relayAudioRate = audioPipe.sampleRate;
            session.relayAudioChannels = audioPipe.channels;
            session.relayAudioAsc = audioPipe.asc == null
                    ? null : audioPipe.asc.clone();
            log(session, "Audio no SDP: " + audioSdpDesc + " -> "
                    + audioPipe.codecName() + " " + audioPipe.sampleRate
                    + "Hz x" + audioPipe.channels
                    + " (mutado=" + session.audioMuted + ").");
        } else {
            session.audioAvailable = false;
            session.audioCodec = "";
            session.relayAudioRate = 0;
            session.relayAudioChannels = 0;
            session.relayAudioAsc = null;
            log(session, "Audio: camera sem trilha de audio suportada"
                    + (audioSdpDesc.isEmpty() ? " no SDP."
                            : " (" + audioSdpDesc + ").")
                    + " Video segue normal.");
        }
        audioPipeF = audioPipe;
        boolean audioActive = false;

        // v1.14: porta UDP par sem nunca bindar porta especifica.
        // Antes: se a efemera sorteada era impar, tentava porta+1
        // direto -- se outro canal/sessao ocupava essa porta, o
        // bind falhava (EADDRINUSE) e derrubava a sessao inteira,
        // mesmo quando o transporte seria TCP interleaved e o UDP
        // nem seria usado (campo 14/12/2026, canal 1 perdeu ~36s).
        // Agora sorteia outra efemera ate cair uma par.
        udp = null;
        int clientPort = -1;
        for (int tent = 0; tent < 20 && udp == null; tent++) {
            DatagramSocket cand = new DatagramSocket();
            int p = cand.getLocalPort();
            if (p % 2 == 0) { udp = cand; clientPort = p; }
            else cand.close();
        }
        if (udp == null) throw new Exception("sem porta UDP par livre");
        udp.setSoTimeout(5000);
        session.activeRtsp = rtsp;
        session.activeUdp = udp;
        session.activeRtspUrl = url;
        // digest precisa ser refeito por metodo/uri
        if (rtsp.authHeader.startsWith("Digest")) {
            String realm = grab(rtsp.authHeader, "realm=\"", "\"");
            String nonce = grab(rtsp.authHeader, "nonce=\"", "\"");
            String ha1 = md5(user + ":" + realm + ":" + pass);
            String ha2 = md5("SETUP:" + trackUrl);
            String response = md5(ha1 + ":" + nonce + ":" + ha2);
            rtsp.authHeader = "Digest username=\"" + user + "\", realm=\"" + realm
                    + "\", nonce=\"" + nonce + "\", uri=\"" + trackUrl
                    + "\", response=\"" + response + "\"";
        }
        // TV v0.4: box fraca + Wi-Fi = perda UDP vira verde/roxo.
        // Na TV o transporte padrao e TCP interleaved (confiavel,
        // sem perda); UDP so como fallback se a camera recusar.
        // Celular inalterado (UDP).
        boolean tvBox = ctx != null && (ctx.getPackageName().endsWith(".tv")
                || ctx.getPackageName().endsWith(".teste")); // TV + teste celular; oficial intacto
        // v0.85: audio so entra pelo TCP interleaved (canal 2); com
        // trilha de audio, tenta TCP primeiro mesmo fora da TV/teste.
        boolean wantTcp = tvBox || audioPipeF != null;
        boolean useTcp = false;
        String setup = null;
        if (wantTcp) {
            try {
                setup = rtsp.request("SETUP", trackUrl,
                        "Transport: RTP/AVP/TCP;unicast;interleaved=0-1\r\n");
                if (setup.contains("200")) {
                    useTcp = true;
                    rtsp.interleaved = true;
                    log(session, "Transporte TV: TCP interleaved (sem perda UDP).");
                } else {
                    log(session, "SETUP TCP recusado (" + setup.split("\n")[0]
                            + ") em " + sanitizeUrl(trackUrl) + ".");
                    if (setup.contains("400")) {
                        invalidateDescribePref(ctx, session.channel);
                        String absBase = "rtsp://" + ip + ":554" + path;
                        String absTrack = trackUrlFor(absBase, control, ip);
                        if (!absTrack.equals(trackUrl)) {
                            trackUrl = absTrack;
                            url = normalizeSetupBase(absBase, ip);
                            rtsp.base = url;
                            session.activeRtspUrl = url;
                            if (rtsp.authHeader.startsWith("Digest")) {
                                String realm2 = grab(rtsp.authHeader, "realm=\"", "\"");
                                String nonce2 = grab(rtsp.authHeader, "nonce=\"", "\"");
                                String ha12 = md5(user + ":" + realm2 + ":" + pass);
                                String ha22 = md5("SETUP:" + trackUrl);
                                String response2 = md5(ha12 + ":" + nonce2 + ":" + ha22);
                                rtsp.authHeader = "Digest username=\"" + user + "\", realm=\"" + realm2
                                        + "\", nonce=\"" + nonce2 + "\", uri=\"" + trackUrl
                                        + "\", response=\"" + response2 + "\"";
                            }
                            log(session, "SETUP 400: preferencia invalidada, "
                                    + "tentando forma absoluta " + sanitizeUrl(trackUrl) + ".");
                            setup = rtsp.request("SETUP", trackUrl,
                                    "Transport: RTP/AVP/TCP;unicast;interleaved=0-1\r\n");
                            if (setup.contains("200")) {
                                useTcp = true;
                                rtsp.interleaved = true;
                            } else setup = null;
                        } else setup = null;
                    } else setup = null;
                    if (!useTcp) log(session, "fallback UDP com jitter buffer.");
                }
            } catch (Exception e) {
                log(session, "SETUP TCP falhou (" + e.getMessage()
                        + "); fallback UDP com jitter buffer.");
                setup = null;
            }
        }
        if (!useTcp) {
            setup = rtsp.request("SETUP", trackUrl,
                    "Transport: RTP/AVP/UDP;unicast;client_port=" + clientPort + "-" + (clientPort + 1) + "\r\n");
            if (!setup.contains("200")) {
                if (setup.contains("400")) invalidateDescribePref(ctx, session.channel);
                throw new Exception("SETUP recusado: " + setup.split("\n")[0]
                        + " em " + sanitizeUrl(trackUrl));
            }
            if (tvBox) log(session, "Transporte TV: UDP (fallback).");
        }
        // v0.85: SETUP da trilha de audio (interleaved 2-3). Falha
        // aqui NAO derruba o video: segue sem audio, com log.
        if (audioPipeF != null && useTcp && audioTrackUrl != null) {
            try {
                if (rtsp.authHeader.startsWith("Digest")) {
                    String realm = grab(rtsp.authHeader, "realm=\"", "\"");
                    String nonce = grab(rtsp.authHeader, "nonce=\"", "\"");
                    String ha1 = md5(user + ":" + realm + ":" + pass);
                    String ha2 = md5("SETUP:" + audioTrackUrl);
                    String response = md5(ha1 + ":" + nonce + ":" + ha2);
                    rtsp.authHeader = "Digest username=\"" + user
                            + "\", realm=\"" + realm + "\", nonce=\""
                            + nonce + "\", uri=\"" + audioTrackUrl
                            + "\", response=\"" + response + "\"";
                }
                String aSetup = rtsp.request("SETUP", audioTrackUrl,
                        "Transport: RTP/AVP/TCP;unicast;interleaved=2-3\r\n");
                if (aSetup.contains("200")) {
                    audioActive = true;
                    session.audioAvailable = true;
                    session.audioCodec = audioPipeF.codecName();
                    log(session, "Audio: SETUP aceito (interleaved 2-3), "
                            + audioPipeF.codecName() + " "
                            + audioPipeF.sampleRate + "Hz.");
                } else {
                    log(session, "Audio: SETUP recusado ("
                            + aSetup.split("\n")[0]
                            + "); segue so video.");
                }
            } catch (Exception e) {
                log(session, "Audio: SETUP falhou (" + e.getMessage()
                        + "); segue so video.");
            }
        } else if (audioPipeF != null) {
            log(session, "Audio: transporte UDP sem canal de audio; "
                    + "segue so video nesta sessao.");
        }
        if (rtsp.authHeader.startsWith("Digest")) {
            String realm = grab(rtsp.authHeader, "realm=\"", "\"");
            String nonce = grab(rtsp.authHeader, "nonce=\"", "\"");
            String ha1 = md5(user + ":" + realm + ":" + pass);
            String ha2 = md5("PLAY:" + url);
            String response = md5(ha1 + ":" + nonce + ":" + ha2);
            rtsp.authHeader = "Digest username=\"" + user + "\", realm=\"" + realm
                    + "\", nonce=\"" + nonce + "\", uri=\"" + url
                    + "\", response=\"" + response + "\"";
        }
        String play = rtsp.request("PLAY", url, "Range: npt=0.000-\r\n");
        if (!play.contains("200")) throw new Exception("PLAY recusado: " + play.split("\n")[0]);
        learnDescribePref(ctx, session.channel, dr, url);
        rtsp.playing = true; // v0.90: sessao viva p/ PTZ na sessao
        // Keepalive/TEARDOWN nao podem prender o loop por 10s.
        try { rtsp.socket.setSoTimeout(useTcp ? 8000 : 2500); } catch (Exception ignored) {}
        log(session, "Recebendo vídeo da câmera.");

        File base = (baseDir == null || baseDir.isEmpty())
                ? Environment.getExternalStorageDirectory() : new File(baseDir);
        // Protocolo de pastas v0.21: NV-CAT/canal01_<nome>_<mac6>/
        // AAAA-MM-DD/segmentos -- identidade estavel por canal+MAC,
        // nunca por IP; legado continua legivel (StorageProtocol).
        File dir = StorageProtocol.segmentsDir(base, session.channel, name,
                session.camMac, System.currentTimeMillis());
        dir.mkdirs();

        // Dimensoes: SPS manda. O SDP declara 1280x720 mas o stream
        // principal e 1920x1080 -- trilha MP4 com dimensao errada
        // fazia o player recusar o segmento (v0.20).
        int[] wh = hevc ? HevcConfig.parseHevcSpsDimensions(sps)
                : (sps != null ? parseSps(sps) : sdpDimensions(sdp));
        if (wh[0] <= 0 || wh[1] <= 0) wh = sdpDimensions(sdp);
        if (wh[0] <= 0 || wh[1] <= 0) wh = new int[]{1280, 720};
        log(session, "Codec: " + (hevc ? "H.265" : "H.264") + "  Resolucao: " + wh[0] + "x" + wh[1]
                + "  stream=" + session.streamPath
                + "  vps/sps/pps=" + (vps != null) + "/" + (sps != null) + "/" + (pps != null));
        final byte[] sdpSps = sps == null ? null : sps.clone();
        final byte[] sdpPps = pps == null ? null : pps.clone();
        log(session, "Config SDP: sps=" + (sdpSps == null ? 0 : sdpSps.length)
                + "B hash=" + (sdpSps == null ? "-" : Integer.toHexString(
                        java.util.Arrays.hashCode(sdpSps)))
                + " pps=" + (sdpPps == null ? 0 : sdpPps.length) + "B");
        session.cfgHevc = hevc;
        session.cfgVps = vps;
        session.cfgSps = sps;
        session.cfgPps = pps;
        session.cfgW = wh[0];
        session.cfgH = wh[1];
        session.hasConfig = true;
        session.cfgStreamPath = path;
        CachedConfig known = cachedConfig(session, ip, path);
        session.cfgNoIdr = known != null && known.noIdr && !hevc;
        // v0.54 LEGADO ao vivo: manual (Editar) OU aprendido sem
        // IDR. So este canal; cameras 1-3 nao mudam.
        boolean legacyLive = !hevc
                && (session.cfgNoIdr || manualLegacy(session));
        if (legacyLive) log(session, "LEGADO ao vivo: camera antiga "
                + "sem quadro-chave (manual=" + manualLegacy(session)
                + ", aprendido=" + session.cfgNoIdr + "); quadros "
                + "alimentam o decoder desde o primeiro, sem esperar IDR.");
        cacheConfig(session, ip, path, hevc, vps, sps, pps,
                wh[0], wh[1], session.cfgNoIdr ? Boolean.TRUE : null);
        FrameListener listener0 = LISTENERS[session.channel];
        if (listener0 != null) listener0.onConfig(hevc, vps, sps, pps,
                wh[0], wh[1], legacyLive);
        notifyRelayConfig(session, hevc, vps, sps, pps,
                wh[0], wh[1], legacyLive);

        Fmp4.Writer muxer = null;
        long segmentStart = 0;
        // Ultimo quadro ESCRITO no segmento aberto: se a conexao
        // cair, a parede do parcial termina aqui, nao no timeout
        // (8s depois) -- senao a validacao compararia duracao do
        // arquivo com parede inflada e "repararia" esticando o
        // video. So o fechamento parcial usa; rotacao normal nao.
        long segmentLastFrameMs = 0;
        long segmentLastFrameNano = 0;
        long segmentPtsBase = 0;
        long segmentWallNano = 0;
        // Dejitter de video (ver samplePts abaixo): estado do
        // relogio suavizado do segmento aberto.
        long prevFrameRtpTs = -1;
        long prevSamplePts = -1;
        long prevWallUs = -1;
        long nominalFrameUs = 66666;
        long dejitterReanchors = 0;
        boolean segmentPtsWarned = false;
        // Estatisticas de audio do segmento aberto p/ o log de
        // sincronia no fechamento: descartados antes da janela,
        // e retratos (snapshot) dos contadores cumulativos do
        // AudioPipe/fila no inicio do segmento.
        long segAudioDroppedBefore = 0;
        long segAacCapDropStart = 0;
        long segSilenceStart = 0;
        long segDriftCorrStart = 0;
        long firstTs = -1;
        ByteArrayOutputStream fuBuffer = new ByteArrayOutputStream();
        List<byte[]> pendingNals = new ArrayList<>();
        long pendingTs = -1;
        byte[] buf = new byte[MemProfile.low() ? 16384 : 65536];
        long lastPacket = System.currentTimeMillis();
        long lastKeepalive = System.currentTimeMillis();
        boolean announced = false;
        int segmentMaxFrame = 0;
        long segmentSamples = 0;
        // Autocura teimosa: quadros-chave ESCRITOS neste segmento.
        // Zero aqui + zero IDR verdadeiro no arquivo fechado de
        // ~60s = confirmacao forte (ver maybeAutoHealTeimosa).
        long segmentKeyFrames = 0;
        // Autocura teimosa: algum NAL tipo 5 (IDR) passou pelo
        // FIO neste segmento, em qualquer forma (single, FU-A
        // interno, STAP-A interno)? A varredura do arquivo
        // (Fmp4.trueKeyframePts) achou 13-15 "IDR" por segmento
        // da teimosa com chave=0 e tipos [1,7,28] no fio
        // (15/12/2026) -- falsos positivos que vetavam a
        // autocura para sempre. O fio manda: 60s sem nenhum
        // tipo 5 e confirmacao, o arquivo so informa.
        boolean segmentIdrWire = false;
        boolean bandVps = false, bandSps = false, bandPps = false;
        String treeDay = "";
        File segmentFile = null;
        long packetCount = 0;
        long frameCount = 0;
        long keyCount = 0;
        // v0.36: H.264 sem IDR (camera 4): espera no maximo ~3s
        // pedindo sincronizacao ONVIF; depois grava intra-refresh.
        long noIdrWaitStart = 0;
        long lastSyncRequest = 0;
        long lastWaitLog = 0;
        boolean segmentNoIdr = false;
        long streamStart = System.currentTimeMillis();
        long lastStats = System.currentTimeMillis();
        java.util.Set<Integer> nalTypes = new java.util.HashSet<>();
        // TV v0.4: perda/reordenacao. Seq RTP rastreado; buraco =
        // quadro incompleto descartado (nunca alimenta decoder/
        // muxer corrompido), espera IDR e pede sincronizacao.
        // UDP na TV passa por jitter/reorder buffer.
        int expectedSeq = -1;
        long lostPackets = 0, droppedFrames = 0;
        boolean waitKeyTv = tvBox && hevc && !legacyLive;
        boolean frameCorrupt = false;
        long lastSyncTv = 0;
        java.util.TreeMap<Long, byte[]> jitter = new java.util.TreeMap<>();
        long jitterSince = 0;
        long expectedKey = -1, pktKey = -1;
        int lastRawSeq = -1; long seqEpoch = 0;

        try {
        while (!session.stopFlag) {
            byte[] pktData;
            int pktLen;
            try {
                if (useTcp) {
                    pktData = rtsp.readInterleaved();
                    pktLen = pktData.length;
                } else if (tvBox) {
                    // jitter/reorder: segura ate sequencia fechar ou
                    // 300ms / 96 pacotes, o que vier primeiro.
                    udp.setSoTimeout(100);
                    while (true) {
                        if (!jitter.isEmpty()) {
                            long first = jitter.firstKey();
                            boolean ready = expectedKey < 0
                                    || first == expectedKey
                                    || jitter.size() >= MemProfile.jitterPackets()
                                    || System.currentTimeMillis() - jitterSince > MemProfile.jitterMs();
                            if (ready) {
                                pktData = jitter.remove(first);
                                pktLen = pktData.length;
                                pktKey = first;
                                expectedKey = first + 1;
                                break;
                            }
                        }
                        DatagramPacket dp = new DatagramPacket(buf, buf.length);
                        try {
                            udp.receive(dp);
                        } catch (java.net.SocketTimeoutException te) {
                            if (session.stopFlag) { pktData = null; pktLen = 0; break; }
                            if (System.currentTimeMillis() - lastPacket > 15000)
                                throw new Exception("Sem vídeo da câmera há 15s (timeout)");
                            continue;
                        }
                        lastPacket = System.currentTimeMillis();
                        int sq = ((dp.getData()[2] & 0xFF) << 8) | (dp.getData()[3] & 0xFF);
                        if (jitter.isEmpty()) jitterSince = System.currentTimeMillis();
                        if (lastRawSeq >= 0 && sq < lastRawSeq - 32768) seqEpoch++;
                        lastRawSeq = sq;
                        long key = seqEpoch * 65536L + sq;
                        if (expectedKey >= 0 && key < expectedKey)
                            continue; // duplicado/atrasado
                        jitter.put(key, Arrays.copyOf(dp.getData(), dp.getLength()));
                    }
                    if (pktData == null) break;
                } else {
                    DatagramPacket packet = new DatagramPacket(buf, buf.length);
                    udp.receive(packet);
                    pktData = packet.getData();
                    pktLen = packet.getLength();
                }
            } catch (Exception e) {
                if (session.stopFlag) break;
                if (System.currentTimeMillis() - lastPacket > 15000)
                    throw new Exception("Sem vídeo da câmera há 15s (timeout)");
                if (useTcp) throw e;
                continue;
            }
            lastPacket = System.currentTimeMillis();
            packetCount++;
            // perda de sequencia (TV): marca quadro corrompido
            // (audio tem sequencia propria: fora desta conta)
            if (tvBox && pktLen >= 4
                    && !(useTcp && rtsp.lastChannel == 2)) {
                int sq = ((pktData[2] & 0xFF) << 8) | (pktData[3] & 0xFF);
                if (expectedSeq >= 0) {
                    int gap = (sq - expectedSeq) & 0xFFFF;
                    if (gap > 0 && gap < 32768) {
                        lostPackets += gap;
                        frameCorrupt = true;
                        log(session, "Perda RTP: " + gap + " pacote(s) "
                                + "(total " + lostPackets + "); quadro "
                                + "incompleto sera descartado.");
                    }
                }
                expectedSeq = (sq + 1) & 0xFFFF;
            }
            if (System.currentTimeMillis() - lastKeepalive > 30000) {
                lastKeepalive = System.currentTimeMillis();
                try {
                    if (rtsp.interleaved) rtsp.sendOnly("OPTIONS", url);
                    else rtsp.request("OPTIONS", url, null);
                } catch (Exception ignored) {}
            }
            byte[] data = pktData;
            int len = pktLen;
            if (len < 12) continue;
            // v0.85: pacote de audio (canal interleaved 2): processa
            // e continua -- nunca entra no pipeline de video nem na
            // deteccao de perda (sequencia propria).
            if (audioActive && useTcp && rtsp.lastChannel == 2) {
                int acc = data[0] & 0x0F;
                boolean aext = (data[0] & 0x10) != 0;
                int aoff = 12 + acc * 4;
                if (aext && len > aoff + 4) {
                    int extLen = ((data[aoff + 2] & 0xFF) << 8)
                            | (data[aoff + 3] & 0xFF);
                    aoff += 4 + extLen * 4;
                }
                if (aoff < len && audioPipeF != null) {
                    long aRtpTs = ((long) (data[4] & 0xFF) << 24) | ((data[5] & 0xFF) << 16)
                            | ((data[6] & 0xFF) << 8) | (data[7] & 0xFF);
                    audioPipeF.process(data, aoff, len - aoff, aRtpTs);
                }
                continue;
            }
            int cc = data[0] & 0x0F;
            boolean ext = (data[0] & 0x10) != 0;
            boolean marker = (data[1] & 0x80) != 0;
            long rtpTs = ((long) (data[4] & 0xFF) << 24) | ((data[5] & 0xFF) << 16)
                    | ((data[6] & 0xFF) << 8) | (data[7] & 0xFF);
            int offset = 12 + cc * 4;
            if (ext && len > offset + 4) {
                int extLen = ((data[offset + 2] & 0xFF) << 8) | (data[offset + 3] & 0xFF);
                offset += 4 + extLen * 4;
            }
            if (offset >= len) continue;
            // Timestamp novo com AU parcial pendente (marker perdido):
            // descarta o parcial em vez de fundir dois quadros num so,
            // o que corrompia a amostra do MP4.
            if (pendingTs >= 0 && rtpTs != pendingTs && !pendingNals.isEmpty())
                pendingNals.clear();
            pendingTs = rtpTs;
            int nalType = hevc ? ((data[offset] >> 1) & 0x3F) : (data[offset] & 0x1F);
            nalTypes.add(nalType);
            // v0.35: log com o tipo INTERNO dos pacotes de
            // fragmentacao/agregacao. FU-A(28)/FU(49) escondiam se
            // o IDR vinha fragmentado (camera 4: tipos [1,28] nao
            // dizia se dentro do 28 havia um 5).
            if (!hevc && nalType == 28 && len > offset + 1) {
                nalTypes.add(data[offset + 1] & 0x1F);
                if ((data[offset + 1] & 0x1F) == 5) segmentIdrWire = true;
            }
            if (!hevc && nalType == 5) segmentIdrWire = true;
            if (hevc && nalType == 49 && len > offset + 2)
                nalTypes.add(data[offset + 2] & 0x3F);
            if (!hevc && nalType == 24) {
                int pp = offset + 1;
                while (pp + 2 <= len) {
                    int nn = ((data[pp] & 0xFF) << 8) | (data[pp + 1] & 0xFF);
                    pp += 2;
                    if (pp + nn > len || nn <= 0) break;
                    nalTypes.add(data[pp] & 0x1F);
                    if ((data[pp] & 0x1F) == 5) segmentIdrWire = true;
                    pp += nn;
                }
            }
            if (hevc && nalType == 48) {
                int pp = offset + 2;
                while (pp + 2 <= len) {
                    int nn = ((data[pp] & 0xFF) << 8) | (data[pp + 1] & 0xFF);
                    pp += 2;
                    if (pp + nn > len || nn <= 0) break;
                    nalTypes.add((data[pp] >> 1) & 0x3F);
                    pp += nn;
                }
            }
            if (System.currentTimeMillis() - lastStats > 5000) {
                lastStats = System.currentTimeMillis();
                log(session, "Pacotes: " + packetCount + "  quadros: " + frameCount
                        + "  chave: " + keyCount
                        + (tvBox ? "  transporte=" + (useTcp ? "TCP" : "UDP")
                                + " perdidos=" + lostPackets
                                + " quadrosDescartados=" + droppedFrames : "")
                        + (legacyLive ? "  LEGADO" : "")
                        + "  tipos: " + nalTypes
                        + "  vps/sps/pps: " + (vps != null) + "/" + (sps != null) + "/" + (pps != null));
            }
            boolean cfgChanged = false;
            // v0.25: conjunto em banda SEMPRE substitui o do SDP.
            // O SDP das cameras traz SPS truncado (10 bytes no log
            // 13/12/2026); o muxer nascia com csd invalido, dimensao
            // 1280x720 falsa e muxer.stop() lancava excecao em toda
            // rotacao -> todo segmento era descartado como
            // "incompleto" e nenhuma pasta era publicada.
            if (!hevc && nalType == 7 && !Arrays.equals(sps, Arrays.copyOfRange(data, offset, len))) { sps = Arrays.copyOfRange(data, offset, len); cfgChanged = true; }
            if (!hevc && nalType == 8 && !Arrays.equals(pps, Arrays.copyOfRange(data, offset, len))) { pps = Arrays.copyOfRange(data, offset, len); cfgChanged = true; }
            if (hevc && nalType == 32 && !Arrays.equals(vps, Arrays.copyOfRange(data, offset, len))) { vps = Arrays.copyOfRange(data, offset, len); cfgChanged = true; }
            if (hevc && nalType == 33 && !Arrays.equals(sps, Arrays.copyOfRange(data, offset, len))) { sps = Arrays.copyOfRange(data, offset, len); cfgChanged = true; }
            if (hevc && nalType == 34 && !Arrays.equals(pps, Arrays.copyOfRange(data, offset, len))) { pps = Arrays.copyOfRange(data, offset, len); cfgChanged = true; }
            if (hevc && nalType == 32) bandVps = true;
            if (hevc && nalType == 33) bandSps = true;
            if (hevc && nalType == 34) bandPps = true;
            if (!hevc && nalType == 7) bandSps = true;
            if (!hevc && nalType == 8) bandPps = true;
            if (cfgChanged) {
                int[] bandWh = hevc ? HevcConfig.parseHevcSpsDimensions(sps)
                        : (sps != null ? parseSps(sps) : new int[]{0,0});
                if (bandWh[0] > 0) { wh = bandWh; session.cfgW = wh[0]; session.cfgH = wh[1]; }
                session.cfgVps = vps; session.cfgSps = sps; session.cfgPps = pps;
                log(session, "Conjuntos em banda: vps=" + (vps != null)
                        + " sps=" + (sps != null) + " pps=" + (pps != null)
                        + " tamanhos=" + (vps==null?0:vps.length) + "/"
                        + (sps==null?0:sps.length) + "/" + (pps==null?0:pps.length)
                        + " dimensaoSPS=" + wh[0] + "x" + wh[1]
                        + " spsHash=" + (sps == null ? "-"
                                : Integer.toHexString(
                                        java.util.Arrays.hashCode(sps)))
                        + (sdpSps != null && sps != null
                                && !java.util.Arrays.equals(sdpSps, sps)
                                ? " (SPS em banda DIFERE do SDP; banda manda)"
                                : " (SPS confere com o SDP)"));
                session.cfgStreamPath = path;
                cacheConfig(session, ip, path, hevc, vps, sps, pps,
                        wh[0], wh[1], null);
                FrameListener l0 = LISTENERS[session.channel];
                if (l0 != null) l0.onConfig(hevc, vps, sps, pps,
                        wh[0], wh[1], legacyLive);
                notifyRelayConfig(session, hevc, vps, sps, pps,
                        wh[0], wh[1], legacyLive);
            }

            if (hevc && nalType == 48) { // AP (aggregation)
                int p2 = offset + 2;
                while (p2 + 2 <= len) {
                    int n = ((data[p2] & 0xFF) << 8) | (data[p2 + 1] & 0xFF);
                    p2 += 2;
                    if (p2 + n > len) break;
                    byte[] nal = Arrays.copyOfRange(data, p2, p2 + n);
                    int t = (nal[0] >> 1) & 0x3F;
                    if (t == 32 && !Arrays.equals(vps, nal)) { vps = nal; session.cfgVps = vps; }
                    if (t == 33 && !Arrays.equals(sps, nal)) { sps = nal; session.cfgSps = sps;
                        int[] bw = HevcConfig.parseHevcSpsDimensions(sps);
                        if (bw[0] > 0) { wh = bw; session.cfgW = wh[0]; session.cfgH = wh[1]; } }
                    if (t == 34 && !Arrays.equals(pps, nal)) { pps = nal; session.cfgPps = pps; }
                    if (t == 32) bandVps = true;
                    if (t == 33) bandSps = true;
                    if (t == 34) bandPps = true;
                    pendingNals.add(nal);
                    p2 += n;
                }
            } else if (hevc && nalType == 49) { // FU
                if (len < offset + 3) continue;
                int fuHeader = data[offset + 2] & 0xFF;
                boolean start = (fuHeader & 0x80) != 0;
                boolean end = (fuHeader & 0x40) != 0;
                if (tvBox && !start && fuBuffer.size() == 0) frameCorrupt = true;
                if (start) {
                    fuBuffer.reset();
                    fuBuffer.write((data[offset] & 0x81) | ((fuHeader & 0x3F) << 1));
                    fuBuffer.write(data[offset + 1]);
                }
                fuBuffer.write(data, offset + 3, len - offset - 3);
                if (end) pendingNals.add(fuBuffer.toByteArray());
            } else if (hevc) {
                pendingNals.add(Arrays.copyOfRange(data, offset, len));
            } else if (nalType >= 1 && nalType <= 23) {
                pendingNals.add(Arrays.copyOfRange(data, offset, len));
            } else if (nalType == 24) { // STAP-A
                int p = offset + 1;
                while (p + 2 <= len) {
                    int n = ((data[p] & 0xFF) << 8) | (data[p + 1] & 0xFF);
                    p += 2;
                    if (p + n > len) break;
                    byte[] nal = Arrays.copyOfRange(data, p, p + n);
                    if ((nal[0] & 0x1F) == 7) { sps = nal; bandSps = true; }
                    if ((nal[0] & 0x1F) == 8) { pps = nal; bandPps = true; }
                    pendingNals.add(nal);
                    p += n;
                }
            } else if (nalType == 28) { // FU-A
                if (len < offset + 2) continue;
                int fuHeader = data[offset + 1] & 0xFF;
                boolean start = (fuHeader & 0x80) != 0;
                boolean end = (fuHeader & 0x40) != 0;
                if (tvBox && !start && fuBuffer.size() == 0) frameCorrupt = true;
                if (start) {
                    fuBuffer.reset();
                    fuBuffer.write((data[offset] & 0xE0) | (fuHeader & 0x1F));
                }
                fuBuffer.write(data, offset + 2, len - offset - 2);
                if (end) pendingNals.add(fuBuffer.toByteArray());
            }

            if (!marker || pendingNals.isEmpty()) continue;
            frameCount++;

            // monta o frame (access unit) em Annex-B
            ByteArrayOutputStream frame = new ByteArrayOutputStream();
            boolean keyFrame = false;
            for (byte[] nal : pendingNals) {
                int t = hevc ? ((nal[0] >> 1) & 0x3F) : (nal[0] & 0x1F);
                if (HevcConfig.isKeyNal(t, hevc)) { keyFrame = true; keyCount++; }
                frame.write(new byte[]{0, 0, 0, 1});
                frame.write(nal);
            }
            pendingNals.clear();
            if (tvBox && frameCorrupt) {
                frameCorrupt = false;
                droppedFrames++;
                if (legacyLive || (!hevc && keyCount == 0)) {
                    if (!legacyLive) {
                        legacyLive = true;
                        session.cfgNoIdr = true;
                        log(session, "LEGADO auto-detectado no quadro "
                                + "incompleto (H.264, chave=0); sem "
                                + "esperar IDR daqui em diante.");
                    }
                    // v0.54: legado descarta SO este quadro e segue
                    // alimentando (intra-refresh recupera). Antes,
                    // waitKeyTv ligava esperando um IDR que nunca
                    // vem e descartava TODOS os quadros seguintes,
                    // inclusive antes de aprender o perfil sem IDR.
                    if (droppedFrames % 30 == 1)
                        log(session, "LEGADO quadro incompleto "
                                + "descartado (" + droppedFrames
                                + "); seguindo sem esperar IDR.");
                    continue;
                }
                if (hevc || !session.cfgNoIdr) waitKeyTv = true;
                long nowSync = System.currentTimeMillis();
                if (nowSync - lastSyncTv > 3000) {
                    lastSyncTv = nowSync;
                    log(session, "Quadro corrompido descartado; "
                            + "aguardando IDR e pedindo sincronizacao ONVIF.");
                    Onvif.requestKeyframe(ip, onvifPort, user, pass,
                            "[canal " + (session.channel + 1) + "]");
                }
                continue;
            }
            if (tvBox && waitKeyTv && !keyFrame && !legacyLive) {
                droppedFrames++;
                continue;
            }
            if (tvBox && keyFrame) waitKeyTv = false;
            byte[] frameBytes = frame.toByteArray();
            if (frameBytes.length > segmentMaxFrame) segmentMaxFrame = frameBytes.length;
            if (firstTs < 0) firstTs = rtpTs;
            session.lastFrameAt = System.currentTimeMillis();
            session.framesReceived++;
            long ptsUs = (long) (int) (rtpTs - firstTs) * 1000000L / 90000L;
            if (ptsUs < 0) ptsUs = 0;
            // v0.41: aprende o perfil sem IDR (camera 4): 2s de
            // quadros H.264 sem nenhum chave = intra-refresh
            // conhecido, guardado no cache para a proxima abertura
            // alimentar o decoder do quadro 0. IDR de verdade
            // limpa a marca.
            if (!hevc && keyFrame && session.cfgNoIdr) {
                session.cfgNoIdr = false;
                cacheConfig(session, ip, path, hevc, vps, sps, pps,
                        wh[0], wh[1], Boolean.FALSE);
            } else if (!hevc && !keyFrame && !session.cfgNoIdr
                    && keyCount == 0 && frameCount >= 30
                    && System.currentTimeMillis() - streamStart > 2000) {
                session.cfgNoIdr = true;
                legacyLive = true;
                log(session, "Perfil " + path + " sem IDR ha 2s ("
                        + frameCount + " quadros, chave=0): marcado "
                        + "intra-refresh conhecido no cache.");
                cacheConfig(session, ip, path, hevc, vps, sps, pps,
                        wh[0], wh[1], Boolean.TRUE);
                FrameListener lk = LISTENERS[session.channel];
                if (lk != null) lk.onConfig(hevc, vps, sps, pps,
                        wh[0], wh[1], true);
                notifyRelayConfig(session, hevc, vps, sps, pps,
                        wh[0], wh[1], true);
            }
            FrameListener listener = LISTENERS[session.channel];
            if (listener != null) listener.onFrame(frameBytes, keyFrame, ptsUs);
            notifyRelayFrame(session, frameBytes, keyFrame, ptsUs);
            session.running = true;
            session.starting = false;
            // v0.31: o desejo manda a cada quadro. Se a gravacao foi
            // desligada, fecha o segmento e nao grava mais, mesmo
            // que liveOnly estivesse obsoleto.
            if (!session.wantRecord) session.liveOnly = true;
            // v0.40: identidade pendente (MAC nao lido) nunca grava,
            // mesmo se a gravacao for pedida nesta sessao; quando a
            // conferencia em segundo plano confirma, a gravacao
            // assume a sessao se o stream for o principal.
            if (session.identityPending) session.liveOnly = true;
            else if (session.wantRecord && session.liveOnly
                    && session.recordStream.equals(session.streamPath))
                session.liveOnly = false;
            session.status = session.stopFlag ? ""
                    : session.identityPending
                            ? "ao vivo \u00b7 identidade pendente (sem gravar)"
                            : session.liveOnly ? "ao vivo" : "\u25cf gravando";
            if (session.liveOnly) {
                noIdrWaitStart = 0;
                session.recorderActive = false;
                if (muxer != null) {
                    segAudioDroppedBefore += drainAudioWindow(muxer,
                            pendingAac, segmentWallNano,
                            System.nanoTime());
                    closeSegment(muxer, segmentFile, session, segmentSamples,
                        System.currentTimeMillis() - segmentStart, false,
                        hevc, segmentKeyFrames, segmentIdrWire, segAudioDroppedBefore,
                        aacCapDropped[0] - segAacCapDropStart,
                        audioPipeF == null ? 0
                                : audioPipeF.silenceFilledSamples()
                                        - segSilenceStart,
                        audioPipeF == null ? 0
                                : audioPipeF.driftCorrections()
                                        - segDriftCorrStart);
                    muxer = null; segmentFile = null;
                    // Gravacao desligada: audio daqui em diante nao
                    // e de segmento nenhum; nao deixar represado
                    // p/ despejar no proximo.
                    pendingAac.clear();
                    log(session, "Segmento fechado (gravacao desligada, ao vivo continua).");
                }
                continue;
            }

            // v1.19: rotacao sem buraco. Antes o segmento fechava
            // DEPOIS de gravar o quadro-chave dos 60s, e o novo so
            // nascia no proximo quadro-chave (4-7s depois nas
            // cameras 1-3, campo A01 14/12). Agora fecha ANTES: o
            // quadro-chave atual e o primeiro do segmento novo.
            // Legado sem IDR ja rotacionava sem buraco e nao muda.
            if (muxer != null && !segmentNoIdr && keyFrame
                    && segmentSamples > 0
                    && System.currentTimeMillis() - segmentStart > 60 * 1000) {
                boolean discard = session.motionOnly && segmentMaxFrame < 12000;
                // Janela de audio do segmento que fecha termina
                // AGORA (chegada do quadro-chave que abre o
                // proximo): drena so o que tem PTS dentro dela;
                // quadro com PTS futuro fica na fila p/ o proximo
                // segmento, em vez de ser despejado aqui ou
                // clampado em 0 la (atribuicao antiga por
                // drenagem, nao por PTS).
                segAudioDroppedBefore += drainAudioWindow(muxer,
                        pendingAac, segmentWallNano, System.nanoTime());
                closeSegment(muxer, segmentFile, session, segmentSamples,
                        System.currentTimeMillis() - segmentStart, discard,
                        hevc, segmentKeyFrames, segmentIdrWire, segAudioDroppedBefore,
                        aacCapDropped[0] - segAacCapDropStart,
                        audioPipeF == null ? 0
                                : audioPipeF.silenceFilledSamples()
                                        - segSilenceStart,
                        audioPipeF == null ? 0
                                : audioPipeF.driftCorrections()
                                        - segDriftCorrStart);
                muxer = null; segmentFile = null;
                if (discard)
                    log(session, "Segmento sem movimento descartado.");
            }

            if (muxer == null) {
                // v0.51: manual legado deste canal (Editar). So
                // afeta este canal; auto-detectado sem IDR abaixo.
                boolean manualLegacy = false;
                try {
                    manualLegacy = !hevc && session.appContext != null
                            && session.appContext.getSharedPreferences(
                                    "nvcat", Context.MODE_PRIVATE)
                                    .getBoolean("ch" + session.channel
                                            + "_legacy", false);
                } catch (Exception ignored) {}
                // v0.37: a porta antiga exigia SPS+PPS EM BANDA antes
                // de qualquer log/decisao. A camera 4 manda SPS (7)
                // mas nunca PPS (8) em banda -- tipos [1,7,28] -- e
                // o caminho sem IDR da v0.36, que ficava DEPOIS
                // dessa porta, nunca disparou. O SDP dela traz
                // SPS/PPS validos (o ao vivo decodifica com eles).
                boolean bandConfig = bandSps && bandPps && (!hevc || bandVps);
                boolean csdConfig = sps != null && pps != null
                        && (!hevc || vps != null);
                long nowMs = System.currentTimeMillis();
                if (noIdrWaitStart == 0) {
                    noIdrWaitStart = nowMs;
                    lastWaitLog = nowMs;
                    log(session, "Gravador aguardando "
                            + (hevc ? "quadro-chave/config" : "IDR/config")
                            + ": banda vps/sps/pps=" + bandVps + "/"
                            + bandSps + "/" + bandPps
                            + " csd(SDP/banda)=" + csdConfig
                            + " chave=" + keyFrame);
                    if (!hevc && !keyFrame) {
                        lastSyncRequest = nowMs;
                        log(session, "Pedindo sincronizacao ONVIF "
                                + "(gravacao H.264 sem IDR).");
                        Onvif.requestKeyframe(ip, onvifPort, user, pass,
                                "[canal " + (session.channel + 1) + "]");
                    }
                } else if (nowMs - lastWaitLog >= 1000) {
                    lastWaitLog = nowMs;
                    log(session, "Gravador aguardando IDR ha "
                            + ((nowMs - noIdrWaitStart) / 1000)
                            + "s: banda sps/pps=" + bandSps + "/"
                            + bandPps + " csd=" + csdConfig
                            + " chave=" + keyFrame);
                }
                if (hevc) {
                    if (!bandConfig || !keyFrame) continue;
                } else {
                    if (!keyFrame && nowMs - lastSyncRequest >= 5000) {
                        lastSyncRequest = nowMs;
                        log(session, "Pedindo sincronizacao ONVIF de novo "
                                + "(H.264 ainda sem IDR).");
                        Onvif.requestKeyframe(ip, onvifPort, user, pass,
                                "[canal " + (session.channel + 1) + "]");
                    }
                    if (!csdConfig) {
                        if (nowMs - noIdrWaitStart >= 3000)
                            log(session, "Sem SPS/PPS nem no SDP nem em "
                                    + "banda: impossivel montar o MP4, "
                                    + "aguardando config da camera.");
                        continue;
                    }
                    if (!keyFrame && !manualLegacy
                            && nowMs - noIdrWaitStart < 3000)
                        continue;
                }
                boolean intraStart = !hevc && !keyFrame;
                log(session, intraStart
                        ? "Iniciando gravacao H.264 SEM IDR apos "
                                + ((nowMs - noIdrWaitStart) / 1000)
                                + "s (intra-refresh, config "
                                + (bandConfig ? "em banda" : "do SDP")
                                + ", tempo de parede)."
                        : "Iniciando gravacao com quadro-chave (config "
                                + (bandConfig ? "em banda" : "do SDP") + ").");
                File dynBase = session.baseDir == null || session.baseDir.isEmpty()
                        ? base : new File(session.baseDir);
                dir = StorageProtocol.segmentsDir(dynBase, session.channel, name,
                        session.camMac, System.currentTimeMillis());
                dir.mkdirs();
                // v0.39: arvore completa fora do loop (cache/async);
                // escritor abre ja, sem perder quadros esperando
                // MediaStore.
                precreateTreeAsync(session, name, dynBase);
                // SPS em banda pode ter chegado depois do SDP: dimensao
                // da trilha sempre a do SPS atual.
                int[] spsWh = hevc ? HevcConfig.parseHevcSpsDimensions(sps)
                        : parseSps(sps);
                if (spsWh[0] > 0) wh = spsWh;
                segmentNoIdr = intraStart || manualLegacy;
                noIdrWaitStart = 0;
                String stamp = new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(new Date());
                File file = new File(dir, stamp + ".mp4.part");
                segmentFile = file;
                segmentMaxFrame = 0;
                segmentSamples = 0;
                segmentKeyFrames = 0;
                segmentIdrWire = false;
                // v0.26: MP4 fragmentado proprio (moof/mdat a cada
                // ~2s, sync por fragmento). Queda perde so o
                // fragmento aberto; o resto continua tocavel.
                muxer = audioActive && audioPipeF != null
                        ? new Fmp4.Writer(file, hevc, vps, sps, pps,
                                wh[0], wh[1], audioPipeF.sampleRate,
                                audioPipeF.channels, audioPipeF.asc)
                        : new Fmp4.Writer(file, hevc, vps, sps, pps,
                                wh[0], wh[1]);
                log(session, "Gravador criado: MP4 fragmentado " + (hevc ? "H.265" : "H.264")
                        + (muxer.hasAudio() ? " + audio AAC "
                                + audioPipeF.sampleRate + "Hz" : " sem audio")
                        + " "
                        + wh[0] + "x" + wh[1] + " csd vps/sps/pps="
                        + (vps == null ? 0 : vps.length) + "/"
                        + (sps == null ? 0 : sps.length) + "/"
                        + (pps == null ? 0 : pps.length) + " bytes");
                segmentStart = System.currentTimeMillis();
                segmentWallNano = System.nanoTime();
                segmentLastFrameMs = segmentStart;
                segmentLastFrameNano = segmentWallNano;
                prevFrameRtpTs = -1;
                prevSamplePts = -1;
                prevWallUs = -1;
                dejitterReanchors = 0;
                segmentPtsWarned = false;
                segmentPtsBase = ptsUs;
                segAudioDroppedBefore = 0;
                segAacCapDropStart = aacCapDropped[0];
                segSilenceStart = audioPipeF == null ? 0
                        : audioPipeF.silenceFilledSamples();
                segDriftCorrStart = audioPipeF == null ? 0
                        : audioPipeF.driftCorrections();
                session.currentFile = file.getName();
                session.currentPath = file.getAbsolutePath();
                session.recorderActive = true;
                session.currentFragments = 0;
                session.running = true;
                session.starting = false;
                if (!announced) {
                    if (session.appContext != null
                            && NvrService.publicMode(session.appContext)) {
                        log(session, "Gravando: cada segmento fechado vai para "
                                + PublicStorage.ROOT_PATH + "/"
                                + StorageProtocol.channelDirName(session.channel, name,
                                        session.camMac) + "/<dia>/segmentos/");
                    } else {
                        log(session, "Gravando em " + dir.getAbsolutePath() + "/");
                    }
                    announced = true;
                }
                else log(session, "Novo segmento: " + file.getName());
                // v0.39: poda fora do loop de quadros.
                final File pruneBase = base;
                final int pruneCh = session.channel;
                final Context pruneCtx = session.appContext;
                new Thread(new Runnable() {
                    @Override public void run() {
                        pruneOld(pruneCtx, pruneBase, pruneCh);
                    }
                }, "nvcat-prune").start();
            }

            // v0.33: o tempo do segmento e o relogio de PAREDE da
            // chegada dos quadros. O PTS RTP da camera congelou
            // (dur=1s) e saltou (dur=217s/101 fragmentos num minuto)
            // em campo -- ele virou so diagnostico no log.
            long frameNano = System.nanoTime();
            long wallUs = (frameNano - segmentWallNano) / 1000;
            long rtpSegUs = Math.max(0, ptsUs - segmentPtsBase);
            if (!segmentPtsWarned
                    && Math.abs(rtpSegUs - wallUs) > 5000000) {
                segmentPtsWarned = true;
                log(session, "PTS RTP divergiu do relogio: ptsSegmento="
                        + (rtpSegUs / 1000000) + "s parede="
                        + (wallUs / 1000000)
                        + "s -- ignorando, parede manda");
            }
            // Dejitter: PTS do arquivo NAO e mais a chegada de
            // parede crua. Chegada tem jitter de Wi-Fi/TCP e do
            // proprio gravador (fsync de fragmento, upload): nos
            // registros de 15/12, 65-90% dos quadros tinham
            // delta fora de [33,100]ms p/ nominal de 66ms, e a
            // reproducao fiel a isso e rajada+congelamento
            // ("gargalos rapidos"). O audio ja era dejitterizado
            // (timeline por contagem de amostras); o video agora
            // usa o delta RTP da camera (cadencia de captura)
            // quando sao, com PLL suave p/ a parede (corrige
            // 1/8 do erro, teto 12ms/quadro) p/ nao driftar do
            // audio. RTP congelado/saltando (visto em campo:
            // dur=1s/217s) cai p/ nominal aprendido + PLL, nunca
            // manda sozinho. Buraco real nos DOIS relogios
            // (>500ms: camera caiu) reancora na parede --
            // congelamento fiel, sync preservado.
            long samplePts;
            if (prevSamplePts < 0) {
                samplePts = wallUs;
            } else {
                long wallDelta = wallUs - prevWallUs;
                long rtpDeltaUs = prevFrameRtpTs < 0 ? -1
                        : (long) (int) (rtpTs - prevFrameRtpTs)
                                * 1000000L / 90000L;
                boolean rtpSane = rtpDeltaUs >= 5000
                        && rtpDeltaUs <= 500000;
                if (rtpSane && rtpDeltaUs >= 20000
                        && rtpDeltaUs <= 200000)
                    nominalFrameUs = nominalFrameUs * 7 / 8
                            + rtpDeltaUs / 8;
                if (wallDelta > 500000
                        && (rtpDeltaUs > 500000 || !rtpSane)) {
                    samplePts = wallUs;
                    dejitterReanchors++;
                } else {
                    long step = rtpSane ? rtpDeltaUs : nominalFrameUs;
                    long predicted = prevSamplePts + step;
                    long corr = (wallUs - predicted) / 8;
                    if (corr > 12000) corr = 12000;
                    if (corr < -12000) corr = -12000;
                    samplePts = Math.max(prevSamplePts + 1000,
                            predicted + corr);
                }
            }
            prevFrameRtpTs = rtpTs;
            prevSamplePts = samplePts;
            prevWallUs = wallUs;
            // Amostra MP4 sem conjuntos de parametros/AUD repetidos:
            // eles vivem no hvcC (csd). Repetir dentro da amostra
            // confundia o extrator do player.
            byte[] sampleBytes = HevcConfig.stripForMuxer(frameBytes, hevc);
            if (sampleBytes.length == 0) continue;
            if (segmentNoIdr && segmentSamples == 0
                    && sps != null && pps != null) {
                // v0.51 LEGADO: SPS/PPS (SDP ou banda) embutidos na
                // primeira amostra do segmento, alem do csd do
                // moov -- o player legado entra com config garantida
                // mesmo sem IDR. Segmentos normais intocados.
                ByteArrayOutputStream withCfg = new ByteArrayOutputStream();
                try {
                    withCfg.write(new byte[]{0, 0, 0, 1}); withCfg.write(sps);
                    withCfg.write(new byte[]{0, 0, 0, 1}); withCfg.write(pps);
                    withCfg.write(sampleBytes);
                    sampleBytes = withCfg.toByteArray();
                    log(session, "LEGADO: SPS/PPS embutidos na "
                            + "primeira amostra do segmento.");
                } catch (Exception ignored) {}
            }
            try {
                // Segmento intra-refresh: primeira amostra e uma a
                // cada ~2s marcadas sync para busca/player entrarem
                // perto do horario (decoder recupera por intra-refresh).
                // v0.38: sync falso a cada 2s fazia a busca cair no
                // meio do intra-refresh (tela verde). So a primeira
                // amostra e sync; o player pre-decodifica (pre-roll).
                boolean syncSample = keyFrame
                        || (segmentNoIdr && segmentSamples == 0);
                muxer.writeSample(sampleBytes, samplePts, syncSample);
                // Audio por JANELA DE PTS, nao por drenagem: so
                // entra neste segmento quadro com PTS em
                // [inicio do segmento, relogio deste quadro de
                // video). Antes drenava a fila inteira sem teto
                // (backlog pos-stall despejado no segmento errado,
                // amostrasAudio 709..1157 p/ ~63s) e clampava
                // PTS negativo em 0 (pilha de quadros em 0
                // deslocando o comeco). Quadro futuro (timeline
                // de amostras ate +250ms a frente da parede) fica
                // na fila; quadro anterior a janela (chegou tarde
                // p/ o segmento dele, ex. atraso do encoder AAC
                // na rotacao) e descartado e contado, nunca
                // despejado no proximo.
                segAudioDroppedBefore += drainAudioWindow(muxer,
                        pendingAac, segmentWallNano, frameNano);
                segmentSamples++;
                segmentLastFrameMs = System.currentTimeMillis();
                segmentLastFrameNano = frameNano;
                if (keyFrame) segmentKeyFrames++;
                session.currentFragments = muxer.fragments;
            } catch (Exception e) {
                log(session, "Erro ao gravar frame: " + e.getMessage());
            }

            if (segmentNoIdr
                    && System.currentTimeMillis() - segmentStart > 60 * 1000) {
                boolean discard = session.motionOnly && segmentMaxFrame < 12000;
                segAudioDroppedBefore += drainAudioWindow(muxer,
                        pendingAac, segmentWallNano, System.nanoTime());
                closeSegment(muxer, segmentFile, session, segmentSamples,
                        System.currentTimeMillis() - segmentStart, discard,
                        hevc, segmentKeyFrames, segmentIdrWire, segAudioDroppedBefore,
                        aacCapDropped[0] - segAacCapDropStart,
                        audioPipeF == null ? 0
                                : audioPipeF.silenceFilledSamples()
                                        - segSilenceStart,
                        audioPipeF == null ? 0
                                : audioPipeF.driftCorrections()
                                        - segDriftCorrStart);
                muxer = null; segmentFile = null;
                if (discard)
                    log(session, "Segmento sem movimento descartado.");
            }
        }
        if (muxer != null) {
            segAudioDroppedBefore += drainAudioWindow(muxer,
                    pendingAac, segmentWallNano, System.nanoTime());
            closeSegment(muxer, segmentFile, session, segmentSamples,
                    System.currentTimeMillis() - segmentStart, false,
                    hevc, segmentKeyFrames, segmentIdrWire, segAudioDroppedBefore,
                    aacCapDropped[0] - segAacCapDropStart,
                    audioPipeF == null ? 0
                            : audioPipeF.silenceFilledSamples()
                                    - segSilenceStart,
                    audioPipeF == null ? 0
                            : audioPipeF.driftCorrections()
                                    - segDriftCorrStart);
            muxer = null; segmentFile = null;
        }
        } catch (Exception e) {
            // Queda (timeout/erro de leitura) com segmento aberto:
            // fecha e publica o parcial pelo MESMO caminho da
            // rotacao normal (valida, converte se legado, Drive/
            // publica), em vez de abandonar o .part e perder o
            // minuto inteiro (campo 15/12: 5 quedas, ~5 segmentos
            // perdidos). Parede = ultimo quadro escrito, sem o
            // tempo do timeout. Falha aqui so loga: nunca mascara
            // a excecao original nem trava a reconexao.
            if (muxer != null) {
                try {
                    log(session, "Conex\u00e3o caiu com segmento aberto ("
                            + (segmentFile == null ? "?"
                                    : segmentFile.getName())
                            + ", " + segmentSamples
                            + " amostras): fechando e publicando o "
                            + "parcial em vez de descartar.");
                    segAudioDroppedBefore += drainAudioWindow(muxer,
                            pendingAac, segmentWallNano,
                            segmentLastFrameNano);
                    closeSegment(muxer, segmentFile, session,
                            segmentSamples,
                            Math.max(0, segmentLastFrameMs - segmentStart),
                            false, hevc, segmentKeyFrames,
                            segmentIdrWire, segAudioDroppedBefore,
                            aacCapDropped[0] - segAacCapDropStart,
                            audioPipeF == null ? 0
                                    : audioPipeF.silenceFilledSamples()
                                            - segSilenceStart,
                            audioPipeF == null ? 0
                                    : audioPipeF.driftCorrections()
                                            - segDriftCorrStart);
                } catch (Exception closeError) {
                    log(session, "Fechar o parcial falhou: "
                            + closeError.getMessage()
                            + " (arquivo mantido; reconexao segue).");
                }
                muxer = null; segmentFile = null;
            }
            throw e;
        }
        } finally {
            if (audioPipeF != null) {
                log(session, "Audio: fim da sessao, pacotes="
                        + audioPipeF.packets + " quadrosAAC="
                        + audioPipeF.aacFrames + ".");
                audioPipeF.release();
                if (session.audioPipe == audioPipeF) session.audioPipe = null;
            }
            session.audioAvailable = false;
            session.relayAudioRate = 0;
            session.relayAudioChannels = 0;
            session.relayAudioAsc = null;
            teardownRtsp(session, rtsp, udp, url, ip);
        }
    }

    // ---------- autocura da camera teimosa (sem IDR) ----------
    // Confirmacao FORTE, nunca palpite de 2s: segmento H.264
    // FECHADO e validado, ~60s de parede E de arquivo, muitas
    // amostras, zero quadro-chave escrito ao vivo E zero IDR
    // verdadeiro na varredura do arquivo (Fmp4.trueKeyframePts,
    // a mesma que rejeita IDR falso de fragmento). So entao:
    //   - sem opt-out: liga ch<N>_legacy + ch<N>_convert sozinho
    //     e marca ch<N>_teimosa_auto (alerta na Home/Editar);
    //   - com opt-out (usuario desligou um dos toggles na mao):
    //     NAO religa nada; so marca detectada p/ o alerta
    //     "detectada sem conversao" ficar visivel;
    //   - ja ligado na mao: marca detectada, auto=false (nao
    //     finge que foi o app).
    // Ja detectada e resolvida (opt-out ou legado+conversao
    // ligados) nao varre de novo: nada de reler arquivo a cada
    // minuto no aparelho fraco. H.265 e segmento com IDR ao
    // vivo nem chegam a varredura. Qualquer erro aqui e so log:
    // fechar/publicar o segmento nunca depende da autocura.
    private static void maybeAutoHealTeimosa(Session session, File done,
                                             long wallMs, boolean hevc,
                                             long segmentKeyFrames,
                                             boolean segmentIdrWire) {
        try {
            if (hevc || segmentKeyFrames > 0 || session.appContext == null)
                return;
            if (wallMs < 50000 || wallMs > 75000) return;
            android.content.SharedPreferences prefs =
                    session.appContext.getSharedPreferences(
                            "nvcat", Context.MODE_PRIVATE);
            String pk = "ch" + session.channel;
            boolean detected = prefs.getBoolean(
                    pk + "_teimosa_detected", false);
            boolean optout = prefs.getBoolean(
                    pk + "_teimosa_optout", false);
            boolean legacy = prefs.getBoolean(pk + "_legacy", false);
            boolean convert = prefs.getBoolean(pk + "_convert", false);
            if (detected && (optout || (legacy && convert))) return;
            byte[] data = Fmp4.readAll(done);
            if (data == null) return;
            Fmp4.Info info = Fmp4.parse(data);
            // Duracao do arquivo so vale se o relogio dela nao
            // estiver quebrado; correctedDurationUs() assume
            // ~15fps e rejeitaria teimosa a 5 ou 30fps para
            // sempre. Timing quebrado: parede (ja gated 50-75s)
            // + amostras + IDR=0 carregam a confirmacao.
            long fileMs = info.brokenTiming() ? wallMs
                    : info.durationUs / 1000;
            if (info.hevc || !info.playable()
                    || fileMs < 50000 || fileMs > 75000
                    || info.samples.size() < 120) {
                log(session, "Autocura teimosa: candidato rejeitado "
                        + done.getName() + " hevc=" + info.hevc
                        + " durArquivo=" + (fileMs / 1000) + "s parede="
                        + (wallMs / 1000) + "s amostras="
                        + info.samples.size() + " timingQuebrado="
                        + info.brokenTiming()
                        + " (exige H.264 ~60s).");
                return;
            }
            java.util.List<Long> idr = Fmp4.trueKeyframePts(data, info);
            if (!idr.isEmpty() && segmentIdrWire) {
                log(session, "Autocura teimosa: candidato rejeitado "
                        + done.getName() + ": IDR no fio e no arquivo="
                        + idr.size() + "; nada muda.");
                return;
            }
            if (!idr.isEmpty())
                log(session, "Autocura teimosa: varredura do arquivo "
                        + "achou " + idr.size() + " \"IDR\" mas nenhum "
                        + "NAL tipo 5 passou pelo fio em "
                        + (wallMs / 1000) + "s (chave=0): falsos "
                        + "positivos da varredura, o fio manda.");
            // Confirmado: ~60s de H.264 sem nenhum IDR.
            android.content.SharedPreferences.Editor ed = prefs.edit()
                    .putBoolean(pk + "_teimosa_detected", true)
                    .putLong(pk + "_teimosa_detected_at",
                            System.currentTimeMillis());
            String evidence = done.getName() + " durArquivo="
                    + (fileMs / 1000) + "s parede=" + (wallMs / 1000)
                    + "s amostras=" + info.samples.size()
                    + " IDR=0 legado=" + legacy + " conversao=" + convert
                    + " optout=" + optout;
            if (optout) {
                ed.putBoolean(pk + "_teimosa_auto", false);
                boolean saved = ed.commit();
                log(session, "TEIMOSA DETECTADA sem conversao (opt-out "
                        + "manual respeitado, nada religado): " + evidence
                        + " salvo=" + saved + ". Alerta na Home/Editar; "
                        + "ligar um toggle na mao limpa o opt-out.");
            } else if (legacy && convert) {
                ed.putBoolean(pk + "_teimosa_auto", false);
                boolean saved = ed.commit();
                log(session, "TEIMOSA DETECTADA ja ligada manualmente "
                        + "(legado+conversao ja estavam ligados): "
                        + evidence + " salvo=" + saved + ".");
            } else {
                ed.putBoolean(pk + "_legacy", true)
                        .putBoolean(pk + "_convert", true)
                        .putBoolean(pk + "_teimosa_auto", true);
                boolean saved = ed.commit();
                log(session, "TEIMOSA DETECTADA: autocura ligou camera "
                        + "antiga + conversao automaticamente neste "
                        + "canal: " + evidence + " salvo=" + saved
                        + ". Este segmento ja entra na conversao; "
                        + "desligar na mao grava opt-out e nao religa "
                        + "sozinho.");
            }
        } catch (Exception e) {
            log(session, "Autocura teimosa falhou (segmento intacto): "
                    + e);
        }
    }

    // Drena p/ o muxer so o audio com PTS (nanoTime da timeline
    // de amostras/chegada) dentro da janela [startNano, endNano)
    // do segmento. Quadro futuro fica na fila (pode ser do
    // proximo segmento); quadro anterior a janela e descartado
    // e contado no retorno (chegou tarde p/ o segmento dele --
    // atraso do encoder AAC na rotacao, backlog pos-stall de
    // segmento ja fechado). Nunca clamp em 0, nunca despeja
    // backlog no segmento errado. A fila nao e estritamente
    // ordenada (correcao anti-drift puxa PTS p/ tras), entao
    // varre tudo em vez de parar no primeiro futuro; a fila e
    // pequena no regime normal (drenada a cada quadro de video).
    // Sem trilha de audio no muxer: limpa e conta tudo.
    private static long drainAudioWindow(Fmp4.Writer muxer,
            java.util.ArrayDeque<Object[]> pending,
            long startNano, long endNano) {
        if (muxer == null || pending.isEmpty()) return 0;
        if (!muxer.hasAudio()) {
            long n = pending.size();
            pending.clear();
            return n;
        }
        long dropped = 0;
        java.util.Iterator<Object[]> it = pending.iterator();
        while (it.hasNext()) {
            Object[] item = it.next();
            long aNano = (Long) item[1];
            if (aNano < startNano) {
                it.remove();
                dropped++;
            } else if (aNano < endNano) {
                it.remove();
                muxer.writeAudioSample((byte[]) item[0],
                        (aNano - startNano) / 1000);
            }
            // aNano >= endNano: futuro, fica p/ a proxima janela.
        }
        return dropped;
    }

    // Fecha o muxer, valida e so entao renomeia .part -> .mp4 e
    // publica. v0.25: segmento com amostras NUNCA e descartado --
    // se o stop() falhar ou a validacao reprovar, tenta reparo e,
    // em ultimo caso, mantem o arquivo para reparo manual, sempre
    // logando o motivo. Descarte so sem amostras/arquivo vazio.
    // audioDroppedBefore/Cap, silenceSamples e driftCorrections
    // sao os contadores DESTE segmento (p/ o log de sincronia).
    private static File closeSegment(Fmp4.Writer muxer, File part,
                                     final Session session, long samples,
                                     long wallMs, boolean discard,
                                     boolean hevc, long segmentKeyFrames,
                                     boolean segmentIdrWire,
                                     long audioDroppedBefore,
                                     long audioDroppedCap,
                                     long silenceSamples,
                                     long driftCorrections) {
        // Fechando: sai do estado "gravando agora"; o fechado entra
        // na lista pela varredura assim que renomeia/publica.
        if (part != null && part.getName().equals(session.currentFile)) {
            session.currentFile = "";
            session.currentPath = "";
            session.currentFragments = 0;
        }
        if (!session.wantRecord) session.status =
                session.wantLive && !session.stopFlag ? "ao vivo" : "";
        String stopError = null;
        int fragments = muxer == null ? 0 : muxer.fragments;
        try { if (muxer != null) muxer.close(); }
        catch (Exception e) { stopError = String.valueOf(e); }
        if (muxer != null) fragments = muxer.fragments;
        if (part == null) return null;
        long len = part.length();
        log(session, "Fechando segmento " + part.getName() + ": amostras="
                + samples + " bytes=" + len + " fragmentos=" + fragments
                + " durEscritor=" + (muxer == null ? 0
                        : muxer.durationUs / 1000000) + "s parede="
                + (wallMs / 1000) + "s anomaliasPts="
                + (muxer == null ? 0 : muxer.ptsAnomalies)
                + (stopError == null ? " fechamento=ok" : " fechamento=ERRO " + stopError));
        // Log de sincronia A/V do segmento (1 linha/segmento):
        // offsetInicial = 1o PTS audio - 1o PTS video (+ audio
        // comeca depois do video); amostrasAudio real/esperado
        // (esperado = duracao do escritor x rate/1024);
        // driftFim = ultimo PTS audio - ultimo PTS video
        // (perto de 0 = sincronizado no fim; os dois quadros
        // finais duram ~64-66ms, entao nao somar duracao);
        // silencioRTP = amostras preenchidas por gap RTP
        // confirmado neste segmento; descartados = antes da
        // janela + estouro da fila; antiDrift = correcoes da
        // timeline de amostras neste segmento.
        if (muxer != null && muxer.hasAudio()) {
            long expected = muxer.durationUs * muxer.audioRate()
                    / 1024000000L;
            log(session, "Audio segmento " + part.getName()
                    + ": offsetInicial="
                    + (muxer.firstAudioPtsUs < 0
                            || muxer.firstVideoPtsUs < 0 ? "semAudio"
                            : ((muxer.firstAudioPtsUs
                                    - muxer.firstVideoPtsUs) / 1000)
                                    + "ms")
                    + " amostrasAudio=" + muxer.audioSamples + "/"
                    + expected
                    + " driftFim="
                    + (muxer.lastAudioPtsUs < 0
                            || muxer.lastVideoPtsUs < 0 ? "semAudio"
                            : ((muxer.lastAudioPtsUs
                                    - muxer.lastVideoPtsUs) / 1000)
                                    + "ms")
                    + " silencioRTP=" + silenceSamples + " amostras ("
                    + (muxer.audioRate() > 0
                            ? silenceSamples * 1000 / muxer.audioRate()
                            : 0) + "ms)"
                    + " descartados="
                    + (audioDroppedBefore + audioDroppedCap)
                    + " (antesJanela=" + audioDroppedBefore
                    + " filaCheia=" + audioDroppedCap + ")"
                    + " anomaliasAudio=" + muxer.audioPtsAnomalies
                    + " antiDrift=" + driftCorrections);
        } else if (muxer != null) {
            log(session, "Audio segmento " + part.getName()
                    + ": sem trilha de audio descartados="
                    + (audioDroppedBefore + audioDroppedCap));
        }
        if (samples <= 0 || len < 1024) {
            log(session, "Segmento descartado (sem conteudo): " + part.getName()
                    + " amostras=" + samples + " bytes=" + len
                    + (stopError == null ? "" : " stop=" + stopError));
            part.delete();
            return null;
        }
        String name = part.getName();
        File done = name.endsWith(".part")
                ? new File(part.getParentFile(), name.substring(0, name.length() - 5))
                : part;
        if (done.exists()) done.delete();
        if (!part.renameTo(done)) {
            log(session, "Nao consegui renomear " + part.getAbsolutePath()
                    + " -> " + done.getAbsolutePath() + "; arquivo mantido.");
            return part;
        }
        SegmentRepair.Result val = SegmentRepair.validate(done, wallMs);
        log(session, "Validacao do segmento " + done.getName() + ": ok="
                + val.ok + " (" + val.detail + ")");
        if (!val.ok) {
            SegmentRepair.Result rep = SegmentRepair.repair(done, wallMs);
            log(session, "Reparo do segmento " + done.getName() + ": ok="
                    + rep.ok + " reparado=" + rep.repaired
                    + " (" + rep.detail + ")");
            if (!rep.ok) {
                log(session, "Segmento mantido para reparo (nao descartado): "
                        + done.getAbsolutePath());
                return done;
            }
        }
        // Autocura teimosa: confirmacao forte neste segmento
        // fechado liga legado+conversao (salvo opt-out manual)
        // ANTES da decisao de converter abaixo -- o segmento que
        // confirma ja e convertido, nao so os seguintes.
        maybeAutoHealTeimosa(session, done, wallMs, hevc,
                segmentKeyFrames, segmentIdrWire);
        if (discard) {
            if (!PublicStorage.deleteByPath(session.appContext,
                    done.getAbsolutePath())) done.delete();
            return null;
        }
        // v1.22: conversao da camera antiga (tela preta) em thread
        // propria, antes de enfileirar/publicar; loop de quadros
        // nunca espera a conversao.
        boolean convert = false;
        try {
            convert = session.appContext != null && session.appContext
                    .getSharedPreferences("nvcat", Context.MODE_PRIVATE)
                    .getBoolean("ch" + session.channel + "_convert", false);
        } catch (Exception ignored) {}
        if (convert) {
            final File toConvert = done;
            CONVERT_QUEUE.execute(new Runnable() {
                @Override public void run() {
                    File converted = SegmentConverter.convert(toConvert);
                    if (converted != null) {
                        File bak = new File(toConvert.getParentFile(),
                                toConvert.getName() + ".orig");
                        if (toConvert.renameTo(bak)
                                && converted.renameTo(toConvert)) {
                            // .orig fica p/ aquecer a conversao do
                            // proximo segmento; apaga os mais velhos.
                            try {
                                File[] sib = toConvert.getParentFile()
                                        .listFiles();
                                if (sib != null) for (File f : sib)
                                    if (f.getName().endsWith(".mp4.orig")
                                            && !f.getName().equals(
                                                    bak.getName()))
                                        f.delete();
                            } catch (Exception ignored) {}
                            log(session, "Segmento convertido (quadro-chave): "
                                    + toConvert.getName());
                        } else {
                            bak.renameTo(toConvert);
                            converted.delete();
                        }
                    }
                    finishClosedSegment(toConvert, session);
                }
            });
            return done;
        }
        return finishClosedSegment(done, session);
    }

    private static File finishClosedSegment(File done, final Session session) {
        // v1.04-teste: Google Drive -- segmento fechado entra na
        // fila persistente de upload (DriveStorage). No modo Drive
        // ele fica no interno aguardando subir (copia local nao e
        // apagada nesta versao de teste); com backup ligado em
        // outro armazenamento, enfileira e segue o fluxo normal
        // (na pasta publica o arquivo local some ao publicar, por
        // isso o backup so vale fora dela).
        if (session.appContext != null
                && DriveStorage.active(session.appContext)) {
            if (NvrService.driveMode(session.appContext)) {
                DriveStorage.enqueue(session.appContext, done,
                        session.channel, session.camName);
                log(session, "Segmento pronto p/ fila do Drive: "
                        + done.getAbsolutePath() + " (" + done.length()
                        + " bytes)");
                return done;
            }
            if (!NvrService.publicMode(session.appContext)) {
                DriveStorage.enqueue(session.appContext, done,
                        session.channel, session.camName);
            }
        }
        if (session.appContext != null
                && NvrService.publicMode(session.appContext)) {
            // v0.38: publicar (copia MediaStore) levava ~20s e
            // BLOQUEAVA o loop de quadros na rotacao: lastFrameAt
            // congelava ("quadros ha 13s"), currentPath zerado e
            // Home dizia "ligando gravacao" com tudo gravando.
            // Publica em thread propria; o loop segue gravando.
            final File toPublish = done;
            new Thread(new Runnable() {
                @Override public void run() {
                    PublicStorage.ensureTree(session.appContext,
                            session.channel, session.camName, session.camMac);
                    PublicStorage.Entry pub = PublicStorage.publish(
                            session.appContext, toPublish,
                            PublicStorage.relativeDirFor(toPublish),
                            "video/mp4");
                    if (pub != null) {
                        log(session, "Segmento pronto na pasta publica: "
                                + pub.displayPath() + " (" + pub.size
                                + " bytes)");
                        toPublish.delete();
                        PublicStorage.pruneChannel(session.appContext,
                                session.channel);
                    } else {
                        log(session, "Nao consegui publicar na pasta "
                                + "publica; segmento mantido em "
                                + toPublish.getAbsolutePath());
                    }
                }
            }, "nvcat-publish-" + (session.channel + 1)).start();
            return done;
        }
        log(session, "Segmento pronto: " + done.getAbsolutePath()
                + " (" + done.length() + " bytes)");
        return done;
    }

    private static byte[] decodeSprop(String raw) {
        if (raw == null) return null;
        String v = raw.split(";")[0].trim().replace("\"", "").replace(" ", "");
        if (v.isEmpty()) return null;
        try { return Base64.decode(v, Base64.DEFAULT); }
        catch (Exception e) { return null; }
    }

    private static byte[] annexB(byte[] nal) {
        byte[] out = new byte[nal.length + 4];
        out[3] = 1;
        System.arraycopy(nal, 0, out, 4, nal.length);
        return out;
    }


    // ---------- ONVIF (porta 5000, igual ao Generic ONVIF do IP Cam Viewer) ----------
    static String onvifStreamUri(String ip, String user, String pass,
                                         boolean subStream) throws Exception {
        String profiles = onvifCall(ip, user, pass,
                "<trt:GetProfiles xmlns:trt=\"http://www.onvif.org/ver10/media/wsdl\"/>",
                1500);
        java.util.List<String> tokens = new java.util.ArrayList<>();
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("Profiles[^>]*token=\"([^\"]+)\"").matcher(profiles);
        while (m.find()) tokens.add(m.group(1));
        if (tokens.isEmpty()) throw new Exception("sem perfis");
        String token = tokens.get(subStream && tokens.size() > 1 ? 1 : 0);
        String body = "<trt:GetStreamUri xmlns:trt=\"http://www.onvif.org/ver10/media/wsdl\">"
                + "<trt:StreamSetup><tt:Stream xmlns:tt=\"http://www.onvif.org/ver10/schema\">RTP-Unicast</tt:Stream>"
                + "<tt:Transport xmlns:tt=\"http://www.onvif.org/ver10/schema\"><tt:Protocol>UDP</tt:Protocol></tt:Transport></trt:StreamSetup>"
                + "<trt:ProfileToken>" + token + "</trt:ProfileToken></trt:GetStreamUri>";
        String resp = onvifCall(ip, user, pass, body, 1500);
        java.util.regex.Matcher um = java.util.regex.Pattern
                .compile("<[^>]*:?Uri>([^<]+)</").matcher(resp);
        if (!um.find()) throw new Exception("sem Uri");
        return um.group(1).replace("&amp;", "&").trim();
    }

    private static String onvifCall(String ip, String user, String pass, String body) throws Exception {
        return onvifCallMode(ip, 5000, user, pass, body, 0);
    }

    private static String onvifCall(String ip, String user, String pass,
                                    String body, int timeoutMs) throws Exception {
        return onvifCallMode(ip, 5000, user, pass, body, 0, timeoutMs);
    }

    // mode 0 = UsernameToken digest (Created em UTC, como manda o
    // WS-Security), 1 = sem header de seguranca, 2 = PasswordText.
    static String onvifCallMode(String ip, int port, String user, String pass,
                                String body, int mode) throws Exception {
        return onvifCallMode(ip, port, user, pass, body, mode, 3500);
    }

    static String onvifCallMode(String ip, int port, String user, String pass,
                                String body, int mode, int timeoutMs)
            throws Exception {
        byte[] nonce = new byte[16];
        new java.security.SecureRandom().nextBytes(nonce);
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        fmt.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        String created = fmt.format(new Date());
        MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
        sha1.update(nonce);
        sha1.update(created.getBytes("UTF-8"));
        sha1.update(pass.getBytes("UTF-8"));
        String digest = Base64.encodeToString(sha1.digest(), Base64.NO_WRAP);
        String nonceB64 = Base64.encodeToString(nonce, Base64.NO_WRAP);
        String header = "";
        if (mode == 0) {
            header = "<s:Header><Security xmlns=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd\">"
                    + "<UsernameToken><Username>" + escapeXml(user) + "</Username>"
                    + "<Password Type=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-username-token-profile-1.0#PasswordDigest\">"
                    + digest + "</Password>"
                    + "<Nonce EncodingType=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-soap-message-security-1.0#Base64Binary\">"
                    + nonceB64 + "</Nonce>"
                    + "<Created xmlns=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-utility-1.0.xsd\">"
                    + created + "</Created></UsernameToken></Security></s:Header>";
        } else if (mode == 2) {
            header = "<s:Header><Security xmlns=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd\">"
                    + "<UsernameToken><Username>" + escapeXml(user) + "</Username>"
                    + "<Password Type=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-username-token-profile-1.0#PasswordText\">"
                    + escapeXml(pass) + "</Password></UsernameToken></Security></s:Header>";
        }
        String soap = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<s:Envelope xmlns:s=\"http://www.w3.org/2003/05/soap-envelope\""
                + " xmlns:tds=\"http://www.onvif.org/ver10/device/wsdl\""
                + " xmlns:trt=\"http://www.onvif.org/ver10/media/wsdl\""
                + " xmlns:tt=\"http://www.onvif.org/ver10/schema\">"
                + header + "<s:Body>" + body + "</s:Body></s:Envelope>";
        java.net.HttpURLConnection conn = (java.net.HttpURLConnection)
                new java.net.URL("http://" + ip + ":" + port + "/onvif/device_service").openConnection();
        conn.setConnectTimeout(timeoutMs);
        conn.setReadTimeout(timeoutMs);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/soap+xml; charset=utf-8");
        OutputStream os = conn.getOutputStream();
        os.write(soap.getBytes("UTF-8"));
        os.close();
        int code = conn.getResponseCode();
        java.io.InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while (in != null && (n = in.read(buf)) > 0) out.write(buf, 0, n);
        String resp = out.toString("UTF-8");
        if (code >= 400 && resp.isEmpty()) resp = "HTTP " + code;
        else if (code >= 400) resp = "HTTP " + code + " " + resp;
        return resp;
    }

    private static String escapeXml(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;")
                .replace(">", "&gt;");
    }


    // Foto atual da camera via ONVIF GetSnapshotUri (para o site ao vivo)
    public static byte[] snapshot(String ip, String user, String pass) throws Exception {
        String profiles = onvifCall(ip, user, pass,
                "<trt:GetProfiles xmlns:trt=\"http://www.onvif.org/ver10/media/wsdl\"/>");
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("Profiles[^>]*token=\"([^\"]+)\"").matcher(profiles);
        if (!m.find()) throw new Exception("sem perfis");
        String resp = onvifCall(ip, user, pass,
                "<trt:GetSnapshotUri xmlns:trt=\"http://www.onvif.org/ver10/media/wsdl\">"
                + "<trt:ProfileToken>" + m.group(1) + "</trt:ProfileToken></trt:GetSnapshotUri>");
        java.util.regex.Matcher um = java.util.regex.Pattern
                .compile("<[^>]*:?Uri>([^<]+)</").matcher(resp);
        if (!um.find()) throw new Exception("câmera sem foto ONVIF");
        String uri = um.group(1).replace("&amp;", "&").trim();
        java.net.HttpURLConnection conn = (java.net.HttpURLConnection)
                new java.net.URL(uri).openConnection();
        conn.setConnectTimeout(6000);
        conn.setReadTimeout(6000);
        conn.setRequestProperty("Authorization", "Basic " + Base64.encodeToString(
                (user + ":" + pass).getBytes("UTF-8"), Base64.NO_WRAP));
        java.io.InputStream in = conn.getInputStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }

    // Retencao local (protocolo v0.21 + reserva 16/12/2026):
    // manter pelo menos 5 GB livres no volume apagando as copias
    // locais mais antigas de TODOS os canais (data da gravacao)
    // ate liberar, + teto ~10 GB de segmentos por camera neste
    // volume somando layout novo e legado. Nunca apaga: segmento
    // aberto (.part nao entra na varredura), recente (<10 min),
    // o mais novo de cada canal, foto/exportacao/log, nem copia
    // que ainda nao subiu pro Drive quando ele esta ativo
    // (DriveStorage.RetencaoLocal). Serializada: os 4 canais
    // chamam a cada segmento e, sem trava, cada um apagaria a
    // reserva inteira do seu canal (overshoot). Dentro da trava
    // o livre e relido, entao quem chega depois ve a reserva ja
    // restaurada e nao apaga nada.
    private static final Object PRUNE_LOCK = new Object();
    private static String pruneUltimoVolume = "";
    private static long pruneUltimaVarreduraMs = 0;
    private static long pruneUltimoAvisoMs = 0;

    private static void pruneOld(Context ctx, File volumeBase,
                                 int channel) {
        synchronized (PRUNE_LOCK) {
            try {
                android.os.StatFs stat = new android.os.StatFs(
                        volumeBase.getAbsolutePath());
                long free = stat.getAvailableBytes();
                long reserva = StorageProtocol.reservaLivreBytes(
                        stat.getTotalBytes());
                long agora = System.currentTimeMillis();
                // Varredura recursiva de milhares de arquivos a
                // cada minuto x 4 canais pesava no aparelho fraco:
                // no maximo uma a cada 45 s por volume; com o
                // livre ok, so p/ o teto por canal, a cada 5 min.
                if (volumeBase.getAbsolutePath()
                                .equals(pruneUltimoVolume)
                        && (agora - pruneUltimaVarreduraMs < 45 * 1000
                            || (free >= reserva
                                && agora - pruneUltimaVarreduraMs
                                        < 5 * 60 * 1000)))
                    return;
                pruneUltimoVolume = volumeBase.getAbsolutePath();
                pruneUltimaVarreduraMs = agora;

                List<File> segs = new ArrayList<File>();
                for (File root : new File[]{
                        new File(volumeBase, "NV-CAT"),
                        new File(volumeBase, "MeuAndroidCam")}) {
                    for (File f : StorageProtocol.scanSegments(root)) {
                        String path = f.getAbsolutePath()
                                .replace('\\', '/');
                        if (path.contains("/exportacoes/")
                                || path.contains("/fotos/")
                                || path.contains("/logs/")) continue;
                        if (StorageProtocol.channelOf(f) >= 0)
                            segs.add(f);
                    }
                }
                if (segs.size() <= 1) return;
                // Data da GRAVACAO (nome do arquivo), nao
                // lastModified: reparo/conversao/copia renova o
                // mtime e faria um segmento antigo parecer novo
                // (mesmo erro do teto do Drive, 16/12/2026).
                java.util.Collections.sort(segs,
                        new java.util.Comparator<File>() {
                    @Override public int compare(File a, File b) {
                        int c = Long.compare(
                                StorageProtocol.segmentStartMs(a,
                                        a.lastModified()),
                                StorageProtocol.segmentStartMs(b,
                                        b.lastModified()));
                        return c != 0 ? c : a.getAbsolutePath()
                                .compareTo(b.getAbsolutePath());
                    }
                });
                // Mais novo de cada canal: nunca apagar.
                java.util.Set<String> maisNovos =
                        new java.util.HashSet<String>();
                for (int i = segs.size() - 1; i >= 0; i--) {
                    File f = segs.get(i);
                    if (maisNovos.add("ch"
                            + StorageProtocol.channelOf(f)))
                        maisNovos.add(f.getAbsolutePath());
                }
                DriveStorage.RetencaoLocal ret =
                        DriveStorage.retencaoLocal(ctx);
                // Pasta publica nao enfileira no fechamento: exigir
                // confirmacao do Drive travaria a poda p/ sempre.
                boolean exigirDrive = ctx == null
                        || !NvrService.publicMode(ctx);
                long totalCanal = 0;
                for (File f : segs)
                    if (StorageProtocol.channelOf(f) == channel)
                        totalCanal += f.length();
                long maxCanal = 10L * 1024 * 1024 * 1024;

                int apagados = 0, protegidos = 0, falhas = 0;
                long liberado = 0;
                String primeiro = "", ultimo = "";
                for (File f : segs) {
                    if (free >= reserva && totalCanal <= maxCanal)
                        break;
                    // So o teto do canal apertou: os outros canais
                    // nao entram (reserva ja esta ok).
                    if (free >= reserva
                            && StorageProtocol.channelOf(f) != channel)
                        continue;
                    long start = StorageProtocol.segmentStartMs(f,
                            f.lastModified());
                    if (maisNovos.contains(f.getAbsolutePath())
                            || agora - start
                                    < StorageProtocol.RECENTE_PROTEGIDO_MS
                            || !ret.podeApagar(
                                    StorageProtocol.channelOf(f), start,
                                    exigirDrive)) {
                        protegidos++;
                        continue;
                    }
                    long len = f.length();
                    if (!f.delete()) { falhas++; continue; }
                    apagados++;
                    liberado += len;
                    free += len;
                    if (StorageProtocol.channelOf(f) == channel)
                        totalCanal -= len;
                    if (primeiro.isEmpty()) primeiro = f.getName();
                    ultimo = f.getName();
                }
                if (apagados > 0) {
                    DiagLog.log("Retencao local: apaguei " + apagados
                            + " copia(s) antiga(s) (" + primeiro
                            + " .. " + ultimo + "), liberados "
                            + NvrService.formatBytes(liberado)
                            + "; livre agora ~"
                            + NvrService.formatBytes(free)
                            + " (reserva "
                            + NvrService.formatBytes(reserva) + ")"
                            + (protegidos > 0
                                    ? "; " + protegidos
                                            + " protegido(s) pulado(s)"
                                    : "")
                            + (falhas > 0
                                    ? "; " + falhas + " falha(s)"
                                    : "") + ".");
                } else if (free < reserva
                        && agora - pruneUltimoAvisoMs > 30 * 60 * 1000) {
                    // Nao conseguiu liberar: tudo que sobrou e
                    // protegido (nao subiu/recente). Avisa no log
                    // sem spam; o reenvio/upload resolve.
                    pruneUltimoAvisoMs = agora;
                    DiagLog.log("Retencao local: livre "
                            + NvrService.formatBytes(free)
                            + " abaixo da reserva "
                            + NvrService.formatBytes(reserva)
                            + ", mas nada apagavel ("
                            + protegidos + " protegido(s): nao subiu "
                            + "pro Drive, na fila ou recente).");
                }
            } catch (Exception ignored) {
            }
        }
    }

    private static String grab(String text, String start, String end) {
        int i = text.indexOf(start);
        if (i < 0) return null;
        int j = text.indexOf(end, i + start.length());
        if (j < 0) return null;
        return text.substring(i + start.length(), j);
    }

    // Dimensoes do SDP (a=framesize / a=x-dimensions): essencial no
    // H.265, cujo SPS o parseSps (H.264) nao sabe ler — ele devolvia
    // 1280x720 fixo e o decoder era configurado errado (verde/deitado).
    private static int[] sdpDimensions(String sdp) {
        try {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("(?i)(?:framesize|x-dimensions)[:=]\\s*\\d+\\s+(\\d+)\\s*[-x]\\s*(\\d+)")
                    .matcher(sdp);
            if (m.find()) return new int[]{Integer.parseInt(m.group(1)),
                    Integer.parseInt(m.group(2))};
            m = java.util.regex.Pattern.compile("(?i)(\\d{3,4})x(\\d{3,4})").matcher(sdp);
            if (m.find()) return new int[]{Integer.parseInt(m.group(1)),
                    Integer.parseInt(m.group(2))};
        } catch (Exception ignored) {}
        return new int[]{0, 0};
    }

    // dimensoes a partir do SPS (H.264)
    private static int[] parseSps(byte[] sps) {
        try {
            ByteArrayOutputStream clean = new ByteArrayOutputStream();
            for (int i = 1; i < sps.length; i++) {
                if (i + 2 < sps.length && sps[i] == 0 && sps[i + 1] == 0 && sps[i + 2] == 3) {
                    clean.write(0); clean.write(0); i += 2;
                } else clean.write(sps[i]);
            }
            BitReader br = new BitReader(clean.toByteArray());
            int profile = br.u(8);
            br.u(8); br.u(8);
            br.ue(); // sps id
            int chroma = 1;
            if (profile == 100 || profile == 110 || profile == 122 || profile == 244
                    || profile == 44 || profile == 83 || profile == 86 || profile == 118
                    || profile == 128 || profile == 138 || profile == 139 || profile == 134) {
                chroma = br.ue();
                if (chroma == 3) br.u(1);
                br.ue(); br.ue();
                br.u(1);
                if (br.u(1) == 1) {
                    int n = chroma != 3 ? 8 : 12;
                    for (int i = 0; i < n; i++) {
                        if (br.u(1) == 1) {
                            int size = i < 6 ? 16 : 64;
                            int last = 8, next = 8;
                            for (int k = 0; k < size; k++) {
                                if (next != 0) {
                                    int delta = br.se();
                                    next = (last + delta + 256) % 256;
                                }
                                last = next == 0 ? last : next;
                            }
                        }
                    }
                }
            }
            br.ue(); // log2_max_frame_num
            int pocType = br.ue();
            if (pocType == 0) br.ue();
            else if (pocType == 1) {
                br.u(1); br.se(); br.se();
                int n = br.ue();
                for (int i = 0; i < n; i++) br.se();
            }
            br.ue(); // max_num_ref_frames
            br.u(1); // gaps
            int widthMbs = br.ue() + 1;
            int heightMap = br.ue() + 1;
            int frameMbsOnly = br.u(1);
            if (frameMbsOnly == 0) br.u(1);
            br.u(1); // direct_8x8
            int cropLeft = 0, cropRight = 0, cropTop = 0, cropBottom = 0;
            if (br.u(1) == 1) {
                cropLeft = br.ue(); cropRight = br.ue();
                cropTop = br.ue(); cropBottom = br.ue();
            }
            int subWidth = chroma == 1 || chroma == 2 ? 2 : 1;
            int subHeight = chroma == 1 ? 2 : 1;
            int width = widthMbs * 16 - (cropLeft + cropRight) * subWidth;
            int height = (2 - frameMbsOnly) * heightMap * 16
                    - (cropTop + cropBottom) * subHeight * (2 - frameMbsOnly);
            if (width > 0 && height > 0) return new int[]{width, height};
        } catch (Exception ignored) {}
        return new int[]{1280, 720};
    }

    private static class BitReader {
        private final byte[] data;
        private int pos = 0;
        BitReader(byte[] data) { this.data = data; }
        int u(int n) {
            int v = 0;
            for (int i = 0; i < n; i++) {
                int byteIdx = pos / 8;
                int bit = byteIdx < data.length
                        ? (data[byteIdx] >> (7 - pos % 8)) & 1 : 0;
                v = (v << 1) | bit;
                pos++;
            }
            return v;
        }
        int ue() {
            int zeros = 0;
            while (u(1) == 0 && zeros < 32) zeros++;
            return (1 << zeros) - 1 + u(zeros);
        }
        int se() {
            int v = ue();
            return (v % 2 == 0) ? -(v / 2) : (v + 1) / 2;
        }
    }
}
