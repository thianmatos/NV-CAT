package com.christian.nvcat;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.view.Surface;
import android.view.TextureView;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.concurrent.ArrayBlockingQueue;

// Player embutido do NV-CAT v0.8.
// Correcoes das fotos do Christian (13/12/2026):
// - tela verde na grade: quadros antes do primeiro keyframe (IDR) eram
//   alimentados ao decoder, que exibia o buffer verde sem referencia.
//   Agora descarta ate o keyframe, injeta VPS/SPS/PPS em banda antes
//   dele e marca BUFFER_FLAG_KEY_FRAME. Se entrar quadro e nao sair
//   imagem, reseta o codec uma vez e registra no diagnostico.
// - imagem deitada/esticada: transformacao de aspecto (fit-center,
//   sem esticar) + rotacao ajustavel (0/90/180/270) por canal.
public class LiveView extends TextureView implements CamRecorder.FrameListener {
    private MediaCodec codec;
    private Surface surface;
    private volatile boolean configured = false;
    private volatile boolean released = false;
    private boolean hevc;
    private final HevcConfig cfg = new HevcConfig();
    private Queued pendingKey; // IDR aguardando VPS/SPS/PPS completos
    public volatile String state = "conectando\u2026";
    // v0.29: estado exibido derivado do ultimo quadro decodificado.
    // A foto 13/12 mostrava imagem visivel com rotulo
    // "decodificando": onConfig/onFrame sobrescreviam state depois
    // do "ao vivo". Se decodificou ha <3s, esta ao vivo, ponto.
    public String displayState() {
        if (lastDecodedAt > 0
                && System.currentTimeMillis() - lastDecodedAt < 3000)
            return "ao vivo";
        if (legacyCamera && framesOut == 0 && framesIn > 0)
            return "aquecendo c\u00e2mera antiga\u2026";
        return state;
    }
    private int width = 1280, height = 720;
    private int rotationDeg = 0;
    private volatile boolean sawKeyFrame = false;
    private volatile long firstFrameAt = 0;
    private volatile boolean codecResetTried = false;
    private volatile long lastResetAt = 0;
    private volatile int resetCount = 0;
    private static class Queued {
        byte[] data; boolean key; long pts;
        Queued(byte[] d, boolean k, long p) { data = d; key = k; pts = p; }
    }
    private final ArrayBlockingQueue<Queued> queue =
            new ArrayBlockingQueue<Queued>(MemProfile.frameQueue());
    private Thread pumpThread;
    public volatile long framesIn = 0;
    public volatile long framesOut = 0;
    public volatile long lastDecodedAt = 0;
    public volatile long framesDroppedPreKey = 0;
    public volatile String error = "";
    public volatile String codecName = "";
    // v0.35: camera 4 (13/12/2026) substream H.264 320x180 mandou
    // 85 quadros sem nenhum IDR (tipos 1/28): tudo descartado
    // pre-key, grade preta "decodificando". H.264 pode usar quadro
    // I nao-IDR/intra-refresh: sem IDR por ~2,5s, alimenta o
    // decoder mesmo assim em vez de descartar para sempre.
    private volatile boolean recoveryFeed = false;
    private volatile boolean recoveryLogged = false;
    // v0.41: canal/perfil conhecido sem IDR (intra-refresh, ex.
    // camera 4 principal H.264 1280x720): alimenta do quadro 0,
    // sem descartar ~38 quadros esperando um IDR que nao vem.
    private volatile boolean intraRefreshKnown = false;
    // v0.54 LEGADO ao vivo isolado: canal marcado "camera antiga"
    // no Editar (ou perfil aprendido sem IDR). So este canal muda:
    // alimenta desde o quadro 0, injeta SPS/PPS no primeiro quadro,
    // aquecimento longo sem resetar o decoder a cada 5s (reset
    // zerava o intra-refresh e a imagem nunca nascia) e status
    // honesto de aquecimento. Cameras 1-3 intocadas.
    private volatile boolean legacyCamera = false;
    private volatile boolean legacyNeedConfig = true;
    private volatile long legacyFeedStartAt = 0;
    public void setLegacyCamera(boolean legacy) {
        legacyCamera = legacy;
        if (legacy) {
            intraRefreshKnown = true;
            recoveryFeed = true;
            sawKeyFrame = true;
            legacyNeedConfig = true;
            if (framesOut == 0) state = "aquecendo c\u00e2mera antiga\u2026";
            DiagLog.log("Player LEGADO: canal antigo sem quadro-chave; "
                    + "alimentando o decoder desde o primeiro quadro.");
        }
    }
    public boolean isLegacyCamera() { return legacyCamera; }
    private volatile long codecFeedStartAt = 0;
    private volatile int codecGeneration = 0;

    public LiveView(Context ctx) {
        super(ctx);
        setSurfaceTextureListener(new SurfaceTextureListener() {
            @Override public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
                // v0.28: superficie nova (voltou para a aba) = codec
                // novo amarrado nela e espera pelo proximo
                // quadro-chave. Sem resetar sawKeyFrame/fila, o
                // decoder recebia quadros P sem referencia e a
                // grade ficava preta "decodificando".
                synchronized (LiveView.this) {
                    surface = new Surface(st);
                    framesOut = 0;
                    codecResetTried = false;
                    lastResetAt = 0;
                    // Se a fila ja comeca num quadro-chave ainda nao
                    // consumido (superficie chegou depois dele),
                    // preserva: imagem volta sem esperar o proximo
                    // GOP. Caso contrario, descarta e espera chave.
                    Queued head = queue.peek();
                    if (codec != null || head == null || !head.key) {
                        // Intra-refresh conhecido nao volta a
                        // esperar IDR a cada superficie nova.
                        sawKeyFrame = intraRefreshKnown;
                        firstFrameAt = 0;
                        queue.clear();
                        pendingKey = null;
                    }
                    state = "decodificando\u2026";
                }
                DiagLog.log("Player superficie disponivel " + w + "x" + h
                        + " (" + codecName + "); aguardando quadro-chave.");
                applyTransform();
                maybeStartCodec();
            }
            @Override public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {
                applyTransform();
            }
            @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                DiagLog.log("Player superficie destruida; liberando codec.");
                synchronized (LiveView.this) {
                    releaseCodec();
                    surface = null;
                    sawKeyFrame = intraRefreshKnown;
                    framesOut = 0;
                    lastDecodedAt = 0;
                    queue.clear();
                    pendingKey = null;
                }
                return true;
            }
            @Override public void onSurfaceTextureUpdated(SurfaceTexture st) {}
        });
    }

    public void setRotationDeg(int deg) {
        rotationDeg = ((deg % 360) + 360) % 360;
        applyTransform();
    }
    public int getRotationDeg() { return rotationDeg; }

    // Fit-center sem esticar + rotacao manual. TextureView por padrao
    // estica o buffer para a view inteira (imagem deformada/deitada).
    private void applyTransform() {
        int vw = getWidth(), vh = getHeight();
        if (vw <= 0 || vh <= 0 || width <= 0 || height <= 0) return;
        float videoAspect = (float) width / height;
        float viewAspect = (float) vw / vh;
        float sx = 1f, sy = 1f;
        boolean sideways = rotationDeg == 90 || rotationDeg == 270;
        float effAspect = sideways ? 1f / videoAspect : videoAspect;
        if (effAspect > viewAspect) sy = viewAspect / effAspect;
        else sx = effAspect / viewAspect;
        Matrix m = new Matrix();
        m.setScale(sx, sy, vw / 2f, vh / 2f);
        if (rotationDeg != 0) {
            // Gira em torno do centro compensando a escala da view.
            Matrix r = new Matrix();
            r.setRotate(rotationDeg, vw / 2f, vh / 2f);
            if (sideways) {
                float fix = (float) vh / vw;
                r.postScale(fix, 1f / fix, vw / 2f, vh / 2f);
            }
            m.postConcat(r);
        }
        setTransform(m);
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        applyTransform();
    }

    @Override
    public synchronized void onConfig(boolean hevcIn, byte[] vpsIn, byte[] spsIn,
                                      byte[] ppsIn, int w, int h,
                                      boolean noIdrKnown) {
        boolean codecChanged = configured && hevc != hevcIn;
        boolean sizeChanged = configured && ((w > 0 && w != width) || (h > 0 && h != height));
        boolean wasComplete = configured && cfg.complete(hevc);
        hevc = hevcIn;
        if (noIdrKnown && !hevcIn && !intraRefreshKnown) {
            legacyCamera = true;
            intraRefreshKnown = true;
            recoveryFeed = true;
            sawKeyFrame = true;
            DiagLog.log("Player: perfil conhecido sem IDR (intra-refresh); "
                    + "alimentando o decoder desde o primeiro quadro.");
        }
        boolean cfgChanged = cfg.merge(vpsIn, spsIn, ppsIn);
        if (w > 0) width = w;
        if (h > 0) height = h;
        codecName = (hevc ? "H.265" : "H.264") + " " + width + "x" + height
                + " " + cfg.describe();
        DiagLog.log("Player config: " + codecName
                + (cfg.complete(hevc) ? " (completa)" : " (aguardando conjuntos em banda)"));
        if (!configured || codecChanged || sizeChanged) {
            // v0.41: config do cache (canal/perfil) ja nasce certa;
            // so recria se codec/tamanho REALMENTE mudarem, e o
            // intra-refresh conhecido sobrevive a troca.
            sawKeyFrame = intraRefreshKnown;
            framesOut = 0;
            firstFrameAt = 0;
            codecResetTried = false;
            queue.clear();
            pendingKey = null;
            if ((codecChanged || sizeChanged) && codec != null) {
                DiagLog.log("Player: config mudou, recriando codec.");
                releaseCodec();
            }
        } else if (cfgChanged && codec != null && framesOut == 0
                && !wasComplete) {
            DiagLog.log("Player: conjuntos completados em banda (" + cfg.describe()
                    + "), recriando codec com csd-0 completo.");
            releaseCodec();
            sawKeyFrame = intraRefreshKnown;
            queue.clear();
        }
        // cfgChanged com config ja completa e mesmo tamanho: NAO
        // recria. Recriar zerava o progresso do intra-refresh da
        // camera 4 (imagem so apos 8s no log 13/12 12:20).
        configured = true;
        state = framesOut > 0 ? "ao vivo"
                : legacyCamera ? "aquecendo c\u00e2mera antiga\u2026"
                : "decodificando\u2026";
        applyTransform();
        maybeStartCodec();
        flushPendingKey();
    }

    @Override
    public void onFrame(byte[] frame, boolean keyFrame, long ptsUs) {
        if (released) return;
        framesIn++;
        if (firstFrameAt == 0) firstFrameAt = System.currentTimeMillis();
        // VPS/SPS/PPS em banda: o SDP da Yoosee so traz SPS/PPS; o VPS
        // (NAL 32) vem no fluxo. Sem ele o decoder MTK nao produz nada.
        synchronized (this) {
            if (cfg.extractFromAnnexB(frame, hevc)) {
                codecName = (hevc ? "H.265" : "H.264") + " " + width + "x" + height
                        + " " + cfg.describe();
                DiagLog.log("Player conjuntos em banda: " + cfg.describe()
                        + " (sem recriar codec: conjuntos guardados "
                        + "para a proxima abertura).");
                // v0.41: nunca recria por conjunto em banda se o
                // codec ja roda com config completa -- isso jogava
                // fora o intra-refresh acumulado. Se o codec ainda
                // nao nasceu (config incompleta), maybeStartCodec
                // abaixo ja nasce com o csd completo.
            }
        }
        if (!cfg.complete(hevc)) {
            if (keyFrame) pendingKey = new Queued(frame, true, ptsUs);
            else framesDroppedPreKey++;
            state = legacyCamera
                    ? "aguardando configura\u00e7\u00e3o da c\u00e2mera antiga\u2026"
                    : "decodificando\u2026";
            if (legacyCamera && framesDroppedPreKey % 150 == 1)
                DiagLog.log("Player LEGADO aguardando SPS/PPS completos ("
                        + cfg.describe() + ", descartados="
                        + framesDroppedPreKey + ").");
            return;
        }
        if (!sawKeyFrame && !keyFrame) {
            if ((legacyCamera || intraRefreshKnown) && !hevc && cfg.complete(false)) {
                recoveryFeed = true;
                sawKeyFrame = true;
                keyFrame = true;
            } else if (!hevc && cfg.complete(false) && framesDroppedPreKey > 30
                    && firstFrameAt > 0
                    && System.currentTimeMillis() - firstFrameAt > 2500) {
                recoveryFeed = true;
                sawKeyFrame = true;
                keyFrame = true; // sincroniza o decoder neste quadro
                if (!recoveryLogged) {
                    recoveryLogged = true;
                    DiagLog.log("Player H.264 sem IDR ha "
                            + ((System.currentTimeMillis() - firstFrameAt) / 1000)
                            + "s (" + framesDroppedPreKey
                            + " quadros descartados); alimentando o decoder "
                            + "mesmo assim (quadro I/intra-refresh).");
                }
            } else {
                framesDroppedPreKey++;
                return;
            }
        }
        if (keyFrame) sawKeyFrame = true;
        if (legacyCamera && !hevc && legacyNeedConfig) {
            // Primeiro quadro legado entra como chave: withConfig
            // injeta SPS/PPS (SDP) na frente dele.
            keyFrame = true;
            legacyNeedConfig = false;
            if (legacyFeedStartAt == 0)
                legacyFeedStartAt = System.currentTimeMillis();
            DiagLog.log("Player LEGADO primeiro quadro alimentado com "
                    + "SPS/PPS injetados; aquecendo intra-refresh.");
        }
        maybeStartCodec();
        flushPendingKey();
        Queued q = new Queued(frame, keyFrame, ptsUs);
        if (!queue.offer(q)) {
            queue.poll();
            queue.offer(q);
        }
    }

    private synchronized void flushPendingKey() {
        if (pendingKey != null && cfg.complete(hevc)) {
            sawKeyFrame = true;
            queue.offer(pendingKey);
            pendingKey = null;
        }
    }

    private synchronized void maybeStartCodec() {
        if (!configured || surface == null || codec != null || released) return;
        if (!cfg.complete(hevc)) {
            DiagLog.log("Player aguardando VPS/SPS/PPS completos antes de "
                    + "configurar o codec (" + cfg.describe() + ").");
            return;
        }
        try {
            String mime = hevc ? "video/hevc" : "video/avc";
            MediaFormat format = MediaFormat.createVideoFormat(mime, width, height);
            format.setInteger(MediaFormat.KEY_MAX_WIDTH, Math.max(width, 1920));
            format.setInteger(MediaFormat.KEY_MAX_HEIGHT, Math.max(height, 1080));
            if (hevc) {
                format.setByteBuffer("csd-0", ByteBuffer.wrap(cfg.csd0(true)));
            } else {
                if (cfg.sps != null) format.setByteBuffer("csd-0", ByteBuffer.wrap(HevcConfig.annexB(cfg.sps)));
                if (cfg.pps != null) format.setByteBuffer("csd-1", ByteBuffer.wrap(HevcConfig.annexB(cfg.pps)));
            }
            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(format, surface, null, 0);
            codec.start();
            codecFeedStartAt = System.currentTimeMillis();
            DiagLog.log("Player codec iniciado: " + codecName
                    + " decoder=" + codec.getName());
            if (pumpThread == null || !pumpThread.isAlive()) {
                pumpThread = new Thread(new Runnable() {
                    @Override public void run() { pump(); }
                });
                pumpThread.start();
            }
        } catch (Exception e) {
            error = "codec: " + e.getMessage();
            DiagLog.log("Player erro ao iniciar codec: " + e);
        }
    }

    private byte[] withConfig(Queued q) {
        if (!q.key) return q.data;
        return cfg.keyFrameWithConfig(q.data, hevc);
    }

    private void pump() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        long lastPts = 0;
        while (!released) {
            try {
                // Vigia da tela verde/preta: entra quadro, nao sai
                // imagem. v0.28: repete a cada ~4s (antes tentava
                // uma vez so e desistia, grade preta para sempre
                // ao voltar para a aba). So com superficie viva.
                long warmupMs = legacyCamera ? 20000 : 5000;
                long resetGapMs = legacyCamera ? 15000 : 5000;
                if (surface != null && framesOut == 0 && framesIn > 30
                        && (sawKeyFrame || recoveryFeed)
                        && codecFeedStartAt > 0
                        && System.currentTimeMillis() - codecFeedStartAt > warmupMs
                        && System.currentTimeMillis() - lastResetAt > resetGapMs) {
                    codecResetTried = true;
                    lastResetAt = System.currentTimeMillis();
                    resetCount++;
                    DiagLog.log("Player sem imagem (entraram " + framesIn
                            + " quadros, sairam 0; descartados pre-key="
                            + framesDroppedPreKey + "). Resetando codec ("
                            + resetCount + ") e aguardando quadro-chave.");
                    synchronized (this) {
                        releaseCodec();
                        // Intra-refresh: continua alimentando sem
                        // IDR apos o reset, nao volta a descartar.
                        sawKeyFrame = intraRefreshKnown || recoveryFeed;
                        if (legacyCamera) legacyNeedConfig = true;
                        queue.clear();
                        pendingKey = null;
                        maybeStartCodec();
                    }
                    // firstFrameAt nao zera: stuckWithoutImage()
                    // continua medindo desde o primeiro quadro para
                    // a grade poder cair para o stream principal.
                    continue;
                }
                Queued q = queue.poll(300, java.util.concurrent.TimeUnit.MILLISECONDS);
                MediaCodec c;
                int gen;
                synchronized (this) { c = codec; gen = codecGeneration; }
                if (q == null || c == null) {
                    if (c != null) drain(c, gen, info);
                    continue;
                }
                int inIndex = c.dequeueInputBuffer(100000);
                synchronized (this) {
                    if (gen != codecGeneration || c != codec) continue;
                }
                if (inIndex >= 0) {
                    ByteBuffer input = c.getInputBuffer(inIndex);
                    byte[] data = withConfig(q);
                    if (input != null && data.length <= input.remaining()) {
                        input.clear();
                        input.put(data);
                        long pts = q.pts > lastPts ? q.pts : lastPts + 40000;
                        lastPts = pts;
                        c.queueInputBuffer(inIndex, 0, data.length, pts,
                                q.key ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0);
                    } else {
                        c.queueInputBuffer(inIndex, 0, 0, lastPts, 0);
                    }
                }
                drain(c, gen, info);
            } catch (IllegalStateException e) {
                // v0.41: codec parado/trocado no meio do pump
                // (troca de tela) nao e erro do ao vivo.
                if (!released && surface != null && codec != null) {
                    DiagLog.log("Player pump: codec trocou durante "
                            + "o uso, seguindo (" + e.getMessage() + ").");
                }
                try { Thread.sleep(100); } catch (Exception ignored) {}
            } catch (Exception e) {
                if (!released) {
                    error = "player: " + e.getMessage();
                    DiagLog.log("Player erro no pump: " + e);
                }
                try { Thread.sleep(200); } catch (Exception ignored) {}
            }
        }
    }

    private void drain(MediaCodec c, int gen, MediaCodec.BufferInfo info) {
        if (c == null) return;
        int outIndex;
        while ((outIndex = c.dequeueOutputBuffer(info, 10000)) >= 0) {
            synchronized (this) {
                if (gen != codecGeneration || c != codec) return;
            }
            c.releaseOutputBuffer(outIndex, true);
            framesOut++;
            lastDecodedAt = System.currentTimeMillis();
            state = "ao vivo";
            if (framesOut == 1) {
                state = "ao vivo";
                DiagLog.log("Player primeira imagem decodificada: " + codecName);
            }
        }
        if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
            try { DiagLog.log("Player formato de saida: " + c.getOutputFormat()); }
            catch (Exception ignored) {}
        }
    }

    // v0.35: 4s (antes 8s + checagem unica aos 9s: o Christian
    // saiu da grade antes do fallback disparar).
    public boolean stuckWithoutImage() {
        return cfg.complete(hevc) && framesIn > 30 && framesOut == 0 && firstFrameAt > 0
                && System.currentTimeMillis() - firstFrameAt
                        > (legacyCamera ? 20000 : 4000);
    }

    // Quadros chegando mas nenhum quadro-chave ainda: hora de pedir
    // sincronizacao ONVIF a camera.
    public boolean noKeyStuck(long ms) {
        if (legacyCamera) return false;
        return framesIn > 20 && !sawKeyFrame && framesOut == 0
                && firstFrameAt > 0
                && System.currentTimeMillis() - firstFrameAt > ms;
    }

    public Bitmap snapshot() {
        try {
            return getBitmap();
        } catch (Exception e) {
            return null;
        }
    }

    // Resolucao real do stream decodificado (SDP/conjuntos em
    // banda). A foto usa isto para desfazer o esticamento do
    // getBitmap() (ver MainActivity.normalizePhotoAspect).
    public int streamWidth() { return width; }
    public int streamHeight() { return height; }

    public synchronized void releasePlayer() {
        released = true;
        releaseCodec();
    }

    private synchronized void releaseCodec() {
        codecGeneration++;
        MediaCodec c = codec;
        codec = null;
        codecFeedStartAt = 0;
        if (c != null) {
            try { c.stop(); } catch (Exception ignored) {}
            try { c.release(); } catch (Exception ignored) {}
        }
    }

    private static byte[] annexB(byte[] nal) {
        byte[] out = new byte[nal.length + 4];
        out[3] = 1;
        System.arraycopy(nal, 0, out, 4, nal.length);
        return out;
    }
}
