package com.christian.nvcat.viewer;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

// Player do relay direto de quadros (Viewer Teste v0.68,
// 17/12/2026): recebe Annex-B + AAC quadro a quadro do
// gravador e decodifica na hora, sem arquivo, sem fragmento
// e sem margem de segundos. Baixa latencia manda:
// - fila de video curta; se represar, descarta ate o
//   proximo keyframe em vez de tocar imagem velha;
// - saida do decoder com ritmo FLUIDO (escolha do
//   Christian): sleep-pacing igual ao SegmentPlayer das
//   Gravacoes (v1.01, 18/12/2026) -- segurar o quadro ate
//   o instante-alvo da cadencia nominal e liberar na hora.
//   Antes (v0.75-v1.00) o render era agendado ~2s no futuro
//   via releaseOutputBuffer com timestamp: a fila rasa da
//   TextureView descartava quadros em silencio e o olho via
//   ~5fps com 15/s decodificados (campo 18/12/2026).
// - audio mutado nao decodifica nem acumula; ao desmutar
//   comeca do audio atual.
// O caminho por segmento continua no ViewerActivity como
// fallback (gravador antigo/falha do relay).
public final class LiveRelayPlayer {
    public interface Listener {
        void onFirstFrame();
        void onError(String friendly);
    }

    private static class Queued {
        byte[] data;
        boolean key;
        long ptsUs;
        long captureMs;
        long enqueueNano;
        Queued(byte[] d, boolean k, long p, long c) {
            data = d; key = k; ptsUs = p; captureMs = c;
            enqueueNano = System.nanoTime();
        }
    }

    private static class AudioQueued {
        byte[] data;
        long captureMs;
        AudioQueued(byte[] d, long c) { data = d; captureMs = c; }
    }

    private final int canal;
    private final Surface surface;
    private final Listener listener;
    private final HevcConfig cfg = new HevcConfig();
    private final ArrayBlockingQueue<Queued> queue =
            new ArrayBlockingQueue<Queued>(90);
    private final ArrayBlockingQueue<AudioQueued> audioQueue =
            new ArrayBlockingQueue<AudioQueued>(60);

    private volatile boolean released = false;
    private volatile boolean configured = false;
    private volatile boolean hevc = false;
    private volatile int width = 1280, height = 720;
    private volatile boolean noIdrKnown = false;
    private volatile boolean sawKeyFrame = false;
    private volatile boolean muted = true;
    private volatile long firstFrameAt = 0;
    private volatile long codecFeedStartAt = 0;
    private volatile long lastResetAt = 0;
    private volatile int codecGeneration = 0;

    public volatile long framesIn = 0;
    public volatile long framesOut = 0;
    public volatile long framesDropped = 0;
    public volatile long audioIn = 0;
    public volatile long audioDropped = 0;
    public volatile long lastDecodedAt = 0;
    public volatile long lastCaptureMs = 0;
    public volatile long lastArrivalAgeMs = -1;
    public volatile String codecName = "";

    private MediaCodec codec;
    private Thread pumpThread;
    // Ritmo de exibicao por CADENCIA NOMINAL (v0.77): o PTS
    // da camera e irregular (dejitter das gravacoes mede
    // anomalias de centenas de ms); agendar pelo PTS bruto
    // reproduzia o tranco. Agora cada quadro sai no
    // compasso medio estimado (EMA do intervalo, clamp
    // 40-100ms), igual ao dejitter do player de gravacoes.
    private long nextRenderNano = 0;
    private long lastOutPtsUs = -1;
    private double intervalEmaMs = 66.7;
    // Colchao inicial do sleep-pacing: a fila de entrada
    // (90 quadros) e o colchao de verdade; 700ms de espera
    // no primeiro quadro enche ~10 quadros p/ absorver
    // rajada sem o descarte silencioso do timestamp futuro.
    private static final long PACING_BUFFER_MS = 700;
    private static final long PACING_REBASE_LATE_MS = 250;
    // Prova de campo (v1.01): quadros realmente EXIBIDOS
    // (onSurfaceTextureUpdated), intervalos entre exibicoes
    // e rebases -- o log de 10s compara decodificados x
    // exibidos. Antes ninguem media a ponta da tela.
    public volatile long framesDisplayed = 0;
    public volatile long displayDeltaCurto = 0;   // <33ms
    public volatile long displayDeltaNormal = 0;  // 33-100ms
    public volatile long displayDeltaLongo = 0;   // >100ms
    public volatile long displayDeltaMaxMs = 0;
    public volatile long pacingRebases = 0;
    public volatile long ptsFabricados = 0;
    public volatile long ptsResets = 0;
    private volatile long lastDisplayedNano = 0;

    public void onDisplayed() {
        long now = System.nanoTime();
        long prev = lastDisplayedNano;
        lastDisplayedNano = now;
        framesDisplayed++;
        if (prev > 0) {
            long deltaMs = (now - prev) / 1000000L;
            if (deltaMs < 33) displayDeltaCurto++;
            else if (deltaMs > 100) displayDeltaLongo++;
            else displayDeltaNormal++;
            if (deltaMs > displayDeltaMaxMs)
                displayDeltaMaxMs = deltaMs;
        }
    }

    public String pacingStats() {
        long alvoMs = nextRenderNano == 0 ? -1
                : (nextRenderNano - System.nanoTime()) / 1000000L;
        return "exibidos=" + framesDisplayed
                + " intervalos<33/33-100/>100ms="
                + displayDeltaCurto + "/" + displayDeltaNormal
                + "/" + displayDeltaLongo
                + " intervaloMax=" + displayDeltaMaxMs + "ms"
                + " ema=" + Math.round(intervalEmaMs) + "ms"
                + " alvoEm=" + alvoMs + "ms"
                + " rebases=" + pacingRebases
                + " ptsFabricados=" + ptsFabricados
                + " ptsResets=" + ptsResets;
    }

    private volatile int audioRate = 0;
    private volatile int audioChannels = 0;
    private volatile byte[] audioAsc = null;
    private MediaCodec audioCodec;
    private AudioTrack audioTrack;
    private Thread audioThread;
    private volatile int audioGeneration = 0;

    public LiveRelayPlayer(int canal, Surface surface,
                           Listener listener) {
        this.canal = canal;
        this.surface = surface;
        this.listener = listener;
    }

    public int queueSize() { return queue.size(); }
    public boolean isMuted() { return muted; }

    public synchronized void onConfig(boolean hevcIn,
            byte[] vps, byte[] sps, byte[] pps, int w, int h,
            boolean noIdr, int rate, int channels, byte[] asc) {
        if (released) return;
        boolean codecChanged = configured && hevc != hevcIn;
        boolean sizeChanged = configured
                && ((w > 0 && w != width) || (h > 0 && h != height));
        boolean wasComplete = configured && cfg.complete(hevc);
        hevc = hevcIn;
        if (w > 0) width = w;
        if (h > 0) height = h;
        noIdrKnown = noIdr;
        boolean cfgChanged = cfg.merge(vps, sps, pps);
        codecName = (hevc ? "H.265" : "H.264") + " "
                + width + "x" + height + " " + cfg.describe();
        if (!configured || codecChanged || sizeChanged) {
            sawKeyFrame = noIdrKnown;
            framesOut = 0;
            firstFrameAt = 0;
            queue.clear();
            if ((codecChanged || sizeChanged) && codec != null) {
                DiagLog.log("Ao vivo relay canal " + canal
                        + ": config mudou, recriando decoder.");
                releaseVideoCodec();
            }
        } else if (cfgChanged && codec != null && framesOut == 0
                && !wasComplete) {
            releaseVideoCodec();
            sawKeyFrame = noIdrKnown;
            queue.clear();
        }
        configured = true;
        DiagLog.log("Ao vivo relay canal " + canal
                + ": config " + codecName
                + (cfg.complete(hevc) ? " completa"
                        : " aguardando conjuntos em banda")
                + (noIdrKnown ? " sem IDR conhecido" : "")
                + " audio=" + rate + "Hz x" + channels + ".");
        if (rate > 0 && channels > 0 && asc != null
                && asc.length > 0) {
            boolean audioChanged = rate != audioRate
                    || channels != audioChannels
                    || !java.util.Arrays.equals(asc, audioAsc);
            audioRate = rate;
            audioChannels = channels;
            audioAsc = asc.clone();
            if (audioChanged) releaseAudioCodec();
        }
        maybeStartCodec();
    }

    public void onFrame(byte[] frame, boolean keyFrame,
                        long ptsUs, long captureMs) {
        if (released || frame == null || frame.length == 0) return;
        framesIn++;
        lastCaptureMs = captureMs;
        if (captureMs > 0)
            lastArrivalAgeMs = System.currentTimeMillis() - captureMs;
        if (firstFrameAt == 0)
            firstFrameAt = System.currentTimeMillis();
        synchronized (this) {
            if (cfg.extractFromAnnexB(frame, hevc)) {
                codecName = (hevc ? "H.265" : "H.264") + " "
                        + width + "x" + height + " "
                        + cfg.describe();
                DiagLog.log("Ao vivo relay canal " + canal
                        + ": conjuntos em banda "
                        + cfg.describe() + ".");
            }
        }
        if (!configured || !cfg.complete(hevc)) {
            framesDropped++;
            maybeStartCodec();
            return;
        }
        if (!sawKeyFrame && !keyFrame) {
            if (noIdrKnown && !hevc) {
                sawKeyFrame = true;
                keyFrame = true;
            } else if (!hevc && framesDropped > 30
                    && firstFrameAt > 0
                    && System.currentTimeMillis() - firstFrameAt
                            > 2500L) {
                // Intra-refresh sem marca previa: igual ao
                // player do gravador, alimenta mesmo assim.
                sawKeyFrame = true;
                keyFrame = true;
                DiagLog.log("Ao vivo relay canal " + canal
                        + ": H.264 sem IDR, alimentando decoder "
                        + "(intra-refresh).");
            } else {
                framesDropped++;
                return;
            }
        }
        if (keyFrame) sawKeyFrame = true;
        maybeStartCodec();
        Queued q = new Queued(frame, keyFrame, ptsUs, captureMs);
        // Fila represada = atraso nascendo. Descarta tudo e
        // recomeca no keyframe (este, se for chave; senao o
        // proximo). Imagem velha nao interessa ao vivo.
        // Fluido: so descarta com ~2,6s de fila (40 quadros
        // a 15fps); represada curta vira colchao, nao buraco.
        if (queue.size() >= 80) {
            int n = queue.size();
            queue.clear();
            framesDropped += n;
            DiagLog.log("Ao vivo relay canal " + canal
                    + ": fila represou (" + n
                    + "), descartando p/ recuperar a borda.");
            if (!keyFrame && !noIdrKnown) {
                sawKeyFrame = false;
                framesDropped++;
                return;
            }
        }
        if (!queue.offer(q)) {
            queue.clear();
            framesDropped++;
            if (keyFrame || noIdrKnown) queue.offer(q);
            else sawKeyFrame = false;
        }
    }

    public void onAudio(byte[] frame, long captureMs) {
        if (released || frame == null || frame.length == 0) return;
        audioIn++;
        if (muted) return; // nao acumula audio velho
        if (!audioQueue.offer(new AudioQueued(frame, captureMs))) {
            audioQueue.clear();
            audioDropped++;
            audioQueue.offer(new AudioQueued(frame, captureMs));
        }
        maybeStartAudio();
    }

    public void setMuted(boolean m) {
        muted = m;
        if (m) {
            audioQueue.clear();
            synchronized (this) { releaseAudioCodec(); }
        } else {
            audioQueue.clear();
            maybeStartAudio();
        }
    }

    private synchronized void maybeStartCodec() {
        if (released || !configured || surface == null
                || codec != null) return;
        if (!cfg.complete(hevc)) return;
        try {
            String mime = hevc ? "video/hevc" : "video/avc";
            MediaFormat format = MediaFormat.createVideoFormat(
                    mime, width, height);
            format.setInteger(MediaFormat.KEY_MAX_WIDTH,
                    Math.max(width, 1920));
            format.setInteger(MediaFormat.KEY_MAX_HEIGHT,
                    Math.max(height, 1080));
            if (hevc) {
                format.setByteBuffer("csd-0",
                        ByteBuffer.wrap(cfg.csd0(true)));
            } else {
                if (cfg.sps != null)
                    format.setByteBuffer("csd-0", ByteBuffer.wrap(
                            HevcConfig.annexB(cfg.sps)));
                if (cfg.pps != null)
                    format.setByteBuffer("csd-1", ByteBuffer.wrap(
                            HevcConfig.annexB(cfg.pps)));
            }
            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(format, surface, null, 0);
            codec.start();
            codecFeedStartAt = System.currentTimeMillis();
            DiagLog.log("Ao vivo relay canal " + canal
                    + ": decoder iniciado " + codecName
                    + " decoder=" + codec.getName() + ".");
            if (pumpThread == null || !pumpThread.isAlive()) {
                pumpThread = new Thread(new Runnable() {
                    @Override public void run() { pump(); }
                }, "viewer-relay-video" + canal);
                pumpThread.setDaemon(true);
                pumpThread.start();
            }
        } catch (Exception e) {
            DiagLog.log("Ao vivo relay canal " + canal
                    + ": erro ao iniciar decoder: " + e);
            if (listener != null)
                listener.onError("decoder relay: "
                        + e.getMessage());
        }
    }

    private void pump() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        long lastPts = 0;
        long ptsOffset = 0;
        while (!released) {
            try {
                long warmupMs = noIdrKnown ? 20000L : 5000L;
                if (framesOut == 0 && framesIn > 30 && sawKeyFrame
                        && codecFeedStartAt > 0
                        && System.currentTimeMillis()
                                - codecFeedStartAt > warmupMs
                        && System.currentTimeMillis() - lastResetAt
                                > 5000L) {
                    lastResetAt = System.currentTimeMillis();
                    DiagLog.log("Ao vivo relay canal " + canal
                            + ": sem imagem (entraram " + framesIn
                            + ", sairam 0), resetando decoder.");
                    synchronized (this) {
                        releaseVideoCodec();
                        sawKeyFrame = noIdrKnown;
                        queue.clear();
                        maybeStartCodec();
                    }
                    continue;
                }
                Queued q = queue.poll(200, TimeUnit.MILLISECONDS);
                MediaCodec c;
                int gen;
                synchronized (this) { c = codec; gen = codecGeneration; }
                if (q == null || c == null) {
                    if (c != null) drain(c, gen, info);
                    continue;
                }
                // Quadro velho demais na fila (>3s): pula ate
                // um recente/keyframe. Abaixo disso, fluidez.
                long ageMs = (System.nanoTime() - q.enqueueNano)
                        / 1000000L;
                if (ageMs > 5000L && !q.key && !noIdrKnown) {
                    framesDropped++;
                    sawKeyFrame = false;
                    queue.clear();
                    continue;
                }
                int inIndex = c.dequeueInputBuffer(30000);
                synchronized (this) {
                    if (gen != codecGeneration || c != codec)
                        continue;
                }
                if (inIndex >= 0) {
                    ByteBuffer input = c.getInputBuffer(inIndex);
                    byte[] data = q.key
                            ? cfg.keyFrameWithConfig(q.data, hevc)
                            : q.data;
                    if (input != null
                            && data.length <= input.remaining()) {
                        input.clear();
                        input.put(data);
                        // v1.02: PTS que nao avanca (reset da
                        // sessao no gravador / reordenacao) NAO
                        // pode inventar +40ms: a EMA aprendia do
                        // proprio invento e pinava no piso de
                        // 40ms (campo 18/12: tela cheia canais
                        // 1/2 ema=40 rebases=11-14, canal 3
                        // ema=66 perfeito). Reset grande reancora
                        // o offset e os deltas reais seguintes
                        // voltam a mandar; tropeco pequeno avanca
                        // na cadencia nominal atual, neutro p/ EMA.
                        long emaUs = (long) (intervalEmaMs * 1000.0);
                        long pts = q.ptsUs + ptsOffset;
                        if (pts <= lastPts) {
                            if (lastPts - pts > 1000000L) {
                                ptsOffset = lastPts + emaUs - q.ptsUs;
                                pts = q.ptsUs + ptsOffset;
                                ptsResets++;
                            } else {
                                pts = lastPts + emaUs;
                                ptsFabricados++;
                            }
                        }
                        lastPts = pts;
                        c.queueInputBuffer(inIndex, 0,
                                data.length, pts,
                                q.key ? MediaCodec
                                        .BUFFER_FLAG_KEY_FRAME : 0);
                    } else {
                        c.queueInputBuffer(inIndex, 0, 0,
                                lastPts, 0);
                    }
                } else if (!q.key && !noIdrKnown) {
                    // Decoder sem entrada livre: nao represar.
                    framesDropped++;
                }
                drain(c, gen, info);
            } catch (IllegalStateException e) {
                if (!released) {
                    try { Thread.sleep(80); }
                    catch (Exception ignored) {}
                }
            } catch (Exception e) {
                if (!released) {
                    DiagLog.log("Ao vivo relay canal " + canal
                            + ": erro no pump: " + e);
                    try { Thread.sleep(150); }
                    catch (Exception ignored) {}
                }
            }
        }
    }

    private void drain(MediaCodec c, int gen,
                       MediaCodec.BufferInfo info) {
        int outIndex;
        while ((outIndex = c.dequeueOutputBuffer(info, 5000)) >= 0) {
            synchronized (this) {
                if (gen != codecGeneration || c != codec) return;
            }
            // Sleep-pacing na cadencia nominal (v1.01, igual
            // SegmentPlayer): segura o quadro decodificado
            // ate o instante-alvo e libera NA HORA. Sem
            // releaseOutputBuffer com timestamp futuro (a
            // TextureView descartava em silencio). Atraso
            // >250ms rebaseia sem rajada de recuperacao; alvo
            // longe demais no futuro (EMA derivou) reancora
            // no colchao inicial.
            long nowNano = System.nanoTime();
            long ptsUs = info.presentationTimeUs;
            if (lastOutPtsUs > 0 && ptsUs > lastOutPtsUs) {
                double deltaMs = (ptsUs - lastOutPtsUs) / 1000.0;
                if (deltaMs >= 20 && deltaMs <= 250)
                    intervalEmaMs = intervalEmaMs * 0.92
                            + deltaMs * 0.08;
                intervalEmaMs = Math.max(40,
                        Math.min(100, intervalEmaMs));
            }
            lastOutPtsUs = ptsUs;
            if (nextRenderNano == 0) {
                nextRenderNano = nowNano
                        + PACING_BUFFER_MS * 1000000L;
            } else if (nextRenderNano
                    < nowNano - PACING_REBASE_LATE_MS * 1000000L) {
                pacingRebases++;
                nextRenderNano = nowNano;
            } else if (nextRenderNano
                    > nowNano + 1500L * 1000000L) {
                pacingRebases++;
                nextRenderNano = nowNano
                        + PACING_BUFFER_MS * 1000000L;
            }
            long targetNano = nextRenderNano;
            nextRenderNano = targetNano
                    + (long) (intervalEmaMs * 1000000.0);
            // parkNanos acorda perto do alvo (Thread.sleep
            // estoura ms sob carga e cai no vsync seguinte);
            // trechos curtos p/ release responder na hora.
            while (!released) {
                long waitMs = (targetNano - System.nanoTime())
                        / 1000000L;
                if (waitMs <= 1) break;
                java.util.concurrent.locks.LockSupport
                        .parkNanos(Math.min(waitMs - 1, 30)
                                * 1000000L);
                if (Thread.interrupted()) break;
            }
            synchronized (this) {
                if (gen != codecGeneration || c != codec) return;
            }
            c.releaseOutputBuffer(outIndex, true);
            framesOut++;
            lastDecodedAt = System.currentTimeMillis();
            if (framesOut == 1) {
                DiagLog.log("Ao vivo relay canal " + canal
                        + ": primeira imagem decodificada "
                        + codecName + ".");
                if (listener != null) listener.onFirstFrame();
            }
        }
    }

    private synchronized void maybeStartAudio() {
        if (released || muted || audioCodec != null) return;
        if (audioRate <= 0 || audioChannels <= 0
                || audioAsc == null) return;
        try {
            MediaFormat format = MediaFormat.createAudioFormat(
                    "audio/mp4a-latm", audioRate, audioChannels);
            format.setByteBuffer("csd-0",
                    ByteBuffer.wrap(audioAsc));
            audioCodec = MediaCodec.createDecoderByType(
                    "audio/mp4a-latm");
            audioCodec.configure(format, null, null, 0);
            audioCodec.start();
            int channelMask = audioChannels >= 2
                    ? AudioFormat.CHANNEL_OUT_STEREO
                    : AudioFormat.CHANNEL_OUT_MONO;
            int minBuf = AudioTrack.getMinBufferSize(audioRate,
                    channelMask, AudioFormat.ENCODING_PCM_16BIT);
            int buf = Math.max(minBuf,
                    audioRate * audioChannels * 2 / 4);
            if (android.os.Build.VERSION.SDK_INT >= 23) {
                audioTrack = new AudioTrack.Builder()
                        .setAudioAttributes(
                                new AudioAttributes.Builder()
                                        .setUsage(AudioAttributes
                                                .USAGE_MEDIA)
                                        .setContentType(
                                                AudioAttributes
                                                        .CONTENT_TYPE_MOVIE)
                                        .build())
                        .setAudioFormat(new AudioFormat.Builder()
                                .setEncoding(AudioFormat
                                        .ENCODING_PCM_16BIT)
                                .setSampleRate(audioRate)
                                .setChannelMask(channelMask)
                                .build())
                        .setBufferSizeInBytes(buf)
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .build();
            } else {
                audioTrack = new AudioTrack(
                        AudioManager.STREAM_MUSIC, audioRate,
                        channelMask,
                        AudioFormat.ENCODING_PCM_16BIT, buf,
                        AudioTrack.MODE_STREAM);
            }
            audioTrack.play();
            DiagLog.log("Ao vivo relay canal " + canal
                    + ": audio AAC " + audioRate + "Hz x"
                    + audioChannels + " iniciado.");
            if (audioThread == null || !audioThread.isAlive()) {
                audioThread = new Thread(new Runnable() {
                    @Override public void run() { audioPump(); }
                }, "viewer-relay-audio" + canal);
                audioThread.setDaemon(true);
                audioThread.start();
            }
        } catch (Exception e) {
            DiagLog.log("Ao vivo relay canal " + canal
                    + ": erro ao iniciar audio: " + e);
            releaseAudioCodec();
        }
    }

    private void audioPump() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        long pts = 0;
        while (!released) {
            try {
                if (muted) {
                    Thread.sleep(120);
                    continue;
                }
                AudioQueued q = audioQueue.poll(200,
                        TimeUnit.MILLISECONDS);
                MediaCodec c;
                AudioTrack track;
                int gen;
                synchronized (this) {
                    c = audioCodec;
                    track = audioTrack;
                    gen = audioGeneration;
                }
                if (c == null || track == null) continue;
                if (q != null) {
                    // Audio muito atras do video: descarta.
                    if (lastCaptureMs > 0 && q.captureMs > 0
                            && q.captureMs < lastCaptureMs - 4500L) {
                        audioDropped++;
                    } else {
                        int inIndex = c.dequeueInputBuffer(20000);
                        synchronized (this) {
                            if (gen != audioGeneration
                                    || c != audioCodec)
                                continue;
                        }
                        if (inIndex >= 0) {
                            ByteBuffer input =
                                    c.getInputBuffer(inIndex);
                            if (input != null
                                    && q.data.length
                                            <= input.remaining()) {
                                input.clear();
                                input.put(q.data);
                                pts += 64000L;
                                c.queueInputBuffer(inIndex, 0,
                                        q.data.length, pts, 0);
                            } else {
                                c.queueInputBuffer(inIndex, 0, 0,
                                        pts, 0);
                            }
                        } else {
                            audioDropped++;
                        }
                    }
                }
                int outIndex;
                while ((outIndex = c.dequeueOutputBuffer(
                        info, 5000)) >= 0) {
                    synchronized (this) {
                        if (gen != audioGeneration
                                || c != audioCodec)
                            break;
                    }
                    ByteBuffer out = c.getOutputBuffer(outIndex);
                    if (out != null && info.size > 0 && !muted) {
                        byte[] pcm = new byte[info.size];
                        out.position(info.offset);
                        out.limit(info.offset + info.size);
                        out.get(pcm);
                        track.write(pcm, 0, pcm.length);
                    }
                    c.releaseOutputBuffer(outIndex, false);
                }
            } catch (Exception e) {
                if (!released) {
                    try { Thread.sleep(120); }
                    catch (Exception ignored) {}
                }
            }
        }
    }

    public void release() {
        released = true;
        queue.clear();
        audioQueue.clear();
        synchronized (this) {
            releaseVideoCodec();
            releaseAudioCodec();
        }
    }

    private synchronized void releaseVideoCodec() {
        codecGeneration++;
        nextRenderNano = 0;
        lastOutPtsUs = -1;
        MediaCodec c = codec;
        codec = null;
        codecFeedStartAt = 0;
        if (c != null) {
            try { c.stop(); } catch (Exception ignored) {}
            try { c.release(); } catch (Exception ignored) {}
        }
    }

    private synchronized void releaseAudioCodec() {
        audioGeneration++;
        MediaCodec c = audioCodec;
        AudioTrack t = audioTrack;
        audioCodec = null;
        audioTrack = null;
        if (t != null) {
            try { t.pause(); } catch (Exception ignored) {}
            try { t.flush(); } catch (Exception ignored) {}
            try { t.stop(); } catch (Exception ignored) {}
            try { t.release(); } catch (Exception ignored) {}
        }
        if (c != null) {
            try { c.stop(); } catch (Exception ignored) {}
            try { c.release(); } catch (Exception ignored) {}
        }
    }
}
