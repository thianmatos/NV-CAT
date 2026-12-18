package com.christian.nvcat.viewer;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTimestamp;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.content.Context;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Process;
import android.os.Looper;
import android.view.Surface;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.ByteBuffer;

// Player proprio de segmentos (v0.21): MediaExtractor + MediaCodec
// direto na Surface, o mesmo decoder que ja funciona no ao vivo.
// O MediaPlayer recusava os segmentos H.265 da camera (erro
// 1/-2147483648, tela preta); aqui a gente controla csd, busca,
// velocidade e erro com registro detalhado. Se o arquivo nao
// validar, tenta reparar (SegmentRepair) uma vez e reproduz.
public class SegmentPlayer {
    public interface Listener {
        void onPrepared(long durationMs, int width, int height);
        // v0.38: pre-roll sem IDR (decodificando sem exibir).
        void onPreparing(boolean preparing);
        void onError(String friendly);
        void onCompletion();
    }

    private volatile File file;
    private final Context ctx;
    private volatile Uri uri;
    // Emenda gapless: o host entrega o proximo segmento e o
    // player continua no MESMO decoder/AudioTrack, sem EOS,
    // sem overlay, sem reabrir. Sem provider (galeria) ou se
    // qualquer etapa falhar, o caminho antigo (EOS ->
    // onCompletion -> host recria o player) continua intacto.
    public static class Next {
        public File file; public Uri uri;
        public long startWallMs; public Object tag;
        public Next(File f, Uri u, long startWallMs, Object tag) {
            file = f; uri = u; this.startWallMs = startWallMs;
            this.tag = tag;
        }
    }
    public interface NextProvider {
        // Chamado em thread de prefetch (pode bloquear/baixar).
        Next nextAfter(File current);
        // Chamado na UI quando a emenda aconteceu.
        void onSpliced(Next next);
    }
    private volatile NextProvider nextProvider;
    private volatile long curStartWallMs = 0;
    private volatile long ptsOffsetUs = 0;
    public void setNextProvider(NextProvider p, long startWallMs) {
        nextProvider = p; curStartWallMs = startWallMs;
    }
    private static class PreparedNext {
        Next next; byte[] data; Fmp4.Info info;
    }
    private volatile PreparedNext preparedNext;
    private volatile boolean prefetching = false;
    private volatile boolean prefetchDone = false;
    private final Surface surface;
    private final Listener listener;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean stopFlag = false;
    private volatile boolean paused = false;
    private volatile boolean playing = false;
    private volatile float speed = 1f;
    private volatile long durationUs = 0;
    private volatile long positionUs = 0;
    // Relogio continuo do pacing (basePts + elapsed*speed),
    // publicado pelo Pacing a cada ancora/rebase. E a posicao
    // que o audio segue: positionUs so muda no quadro exibido
    // (degrau de ~66ms a 15fps) e antes era publicado ANTES do
    // sleep de ritmo e do render, entao o audio via um PTS ate
    // ~200ms no futuro (esperaMax dos logs) e, com o gate de
    // +80ms, alimentava amostras ate ~280ms cedo demais; o
    // buffer de 0.5s do AudioTrack + latencia de hardware
    // empurravam para atrasado em outros momentos. Sem
    // compensacao, o offset variava dos dois lados.
    // clockBasePtsUs=-1 = sem relogio (pausa/busca/pre-roll/
    // troca de velocidade): audio fica mudo ate o proximo
    // quadro exibido ancorar de novo.
    private volatile long clockBasePtsUs = -1;
    private volatile long clockBaseWallNs = 0;
    private final Object clockLock = new Object();

    private long clockPositionUs() {
        synchronized (clockLock) {
            if (clockBasePtsUs < 0) return positionUs;
            long elapsedUs =
                    (System.nanoTime() - clockBaseWallNs) / 1000;
            long pos = clockBasePtsUs + (long) (elapsedUs * speed);
            // Decoder travado/borda ao vivo: o relogio nao corre
            // alem do ultimo quadro exibido +500ms; sem isso o
            // audio avancava sozinho sobre a imagem congelada.
            // (500ms > maior delta normal entre quadros, entao
            // nao segura o audio em reproducao saudavel.)
            long cap = positionUs + 500000;
            return pos > cap ? cap : pos;
        }
    }

    private boolean clockValid() {
        synchronized (clockLock) { return clockBasePtsUs >= 0; }
    }

    // {basePtsUs, baseWallNs} atomico, ou null sem relogio.
    private long[] clockSnapshot() {
        synchronized (clockLock) {
            if (clockBasePtsUs < 0) return null;
            return new long[] {clockBasePtsUs, clockBaseWallNs};
        }
    }
    private volatile boolean firstFrameShown = false;
    private volatile long seekToUs = -1;
    // v0.27: segmento ainda gravando (.part fMP4): ao alcancar o
    // ultimo fragmento inteiro, relê o arquivo e continua nos
    // fragmentos novos; quando fecha, termina e o auto-avanco
    // da tela entra no proximo segmento.
    private volatile boolean followGrow = false;
    // v0.51: camera antiga (sem quadro-chave) manual no Editar.
    // O caminho legado tambem liga sozinho quando o segmento
    // H.264 nao tem IDR de verdade. Cameras normais (H.265 com
    // IDR) nunca entram aqui.
    private volatile boolean legacyManual = false;
    private Thread thread;

    public SegmentPlayer(File file, Surface surface, Listener listener) {
        this(null, file, null, surface, listener);
    }

    // Segmento na pasta publica Download/Gravações NV-CAT: reproduz pelo Uri
    // do MediaStore (o Android pode negar leitura direta do caminho
    // mesmo sendo arquivo do proprio app).
    public SegmentPlayer(Context ctx, File file, Uri uri, Surface surface,
                         Listener listener) {
        this.ctx = ctx == null ? null : ctx.getApplicationContext();
        this.file = file;
        this.uri = uri;
        this.surface = surface;
        this.listener = listener;
    }

    public void start() {
        if (thread != null) return;
        thread = new Thread(new Runnable() {
            @Override public void run() {
                // Ritmo de exibicao nao pode esperar thread de
                // download/preload/UI: prioridade de display.
                try { Process.setThreadPriority(
                        Process.THREAD_PRIORITY_DISPLAY); }
                catch (Exception ignored) {}
                runLoop();
            }
        }, "nvcat-segment-player");
        thread.start();
    }

    public void pause() { paused = true; }
    public void resume() { paused = false; }
    public boolean isPlaying() { return playing && !paused; }
    public boolean isPaused() { return paused; }
    public void setSpeed(float s) {
        float ns = Math.max(0.1f, s);
        if (ns == speed) return;
        speed = ns;
        // O relogio antigo foi ancorado na velocidade anterior;
        // sem invalidar, clockPositionUs saltava (elapsed inteiro
        // reescalado) e o audio reposicionava errado ao voltar
        // para 1x. O proximo quadro reancora (Pacing.onFrame).
        synchronized (clockLock) { clockBasePtsUs = -1; }
    }
    public long durationMs() { return durationUs / 1000; }
    public long positionMs() { return Math.max(0, positionUs - ptsOffsetUs) / 1000; }
    public void seekToMs(long ms) { seekToUs = Math.max(0, ms * 1000); }
    public void setFollowGrow(boolean follow) { followGrow = follow; }
    // Mudo do ao vivo (grade sempre muda; tela cheia segue
    // o botao Audio). Padrao ligado: gravacoes intactas.
    private volatile boolean muted = false;
    private volatile AudioTrack audioTrackRef;
    public void setMuted(boolean m) {
        muted = m;
        AudioTrack t = audioTrackRef;
        if (t != null) {
            try { t.setVolume(m ? 0f : 1f); }
            catch (Exception ignored) {}
        }
    }
    public boolean isMuted() { return muted; }
    public void setLegacyCamera(boolean legacy) { legacyManual = legacy; }
    public boolean isFollowingGrow() { return followGrow; }

    public void release() {
        stopFlag = true;
        paused = false;
        if (thread != null) {
            try { thread.join(1500); } catch (Exception ignored) {}
            thread = null;
        }
        playing = false;
    }

    private void postError(final String msg) {
        ui.post(new Runnable() {
            @Override public void run() { listener.onError(msg); }
        });
    }

    // v0.85: reproducao da trilha de audio AAC sincronizada com a
    // posicao do video (positionUs). Pausa/velocidade != 1 silenciam;
    // busca reposiciona. Falha de audio nunca derruba o video.
    private Thread audioThread;
    // Cadeia de audio da emenda: amostras ja deslocadas pelo
    // ptsOffset do segmento, cada uma com seu byte[] de origem.
    private static class AudioEntry {
        Fmp4.Sample sm; byte[] data;
        AudioEntry(Fmp4.Sample s, byte[] d) { sm = s; data = d; }
    }
    private final java.util.List<AudioEntry> audioChain =
            new java.util.ArrayList<AudioEntry>();
    private int audioChainBase = 0; // entradas ja podadas
    private int audioChainSize() {
        synchronized (audioChain) {
            return audioChainBase + audioChain.size();
        }
    }
    private AudioEntry audioEntryAt(int i) {
        synchronized (audioChain) {
            int j = i - audioChainBase;
            return j >= 0 && j < audioChain.size()
                    ? audioChain.get(j) : null;
        }
    }
    private int audioChainFirst() {
        synchronized (audioChain) { return audioChainBase; }
    }
    // Entrada podada na emenda (idx atrasado ou busca apos poda)
    // devolve null: nunca dereferenciar direto (NPE matava o
    // audio na virada). PTS ausente = futuro infinito.
    private long audioPtsAt(int i) {
        AudioEntry e = audioEntryAt(i);
        return e == null ? Long.MAX_VALUE : e.sm.ptsUs;
    }
    private void appendAudio(Fmp4.Info info, byte[] data, long offsetUs) {
        if (info.audioSamples == null || info.audioSamples.isEmpty())
            return;
        if (audioThread == null) {
            java.util.List<Fmp4.Sample> shifted =
                    new java.util.ArrayList<Fmp4.Sample>();
            for (Fmp4.Sample sm : info.audioSamples) {
                Fmp4.Sample c = new Fmp4.Sample();
                c.offset = sm.offset; c.size = sm.size;
                c.ptsUs = sm.ptsUs + offsetUs; c.key = sm.key;
                shifted.add(c);
            }
            startAudio(shifted, data, info.audioRate,
                    info.audioChannels, info.audioAsc);
            return;
        }
        synchronized (audioChain) {
            // Poda segmentos anteriores: sem isso a cadeia
            // segurava o byte[] de todo segmento emendado
            // (busca so volta dentro do segmento atual).
            int podadas = 0;
            while (podadas < audioChain.size()
                    && audioChain.get(podadas).sm.ptsUs < offsetUs)
                podadas++;
            if (podadas > 0) {
                audioChain.subList(0, podadas).clear();
                audioChainBase += podadas;
            }
            for (Fmp4.Sample sm : info.audioSamples) {
                Fmp4.Sample c = new Fmp4.Sample();
                c.offset = sm.offset; c.size = sm.size;
                c.ptsUs = sm.ptsUs + offsetUs; c.key = sm.key;
                audioChain.add(new AudioEntry(c, data));
            }
        }
    }
    // Ao vivo (followGrow): o segmento aberto cresceu e foi
    // relido -- as amostras de audio NOVAS precisam entrar na
    // cadeia, senao a thread de audio consome so as do parse
    // inicial e a transmissao fica muda ate a virada de
    // segmento (campo 17/12/2026: fila=0ms por dezenas de
    // segundos com o video seguindo). So o trecho novo entra
    // (sem duplicar) e o ja tocado e podado para nao segurar
    // uma copia do arquivo por crescimento.
    private void appendGrownAudio(Fmp4.Info info, byte[] data,
                                  int prevAudioCount, long offsetUs) {
        if (info.audioSamples == null || info.audioSamples.isEmpty())
            return;
        if (audioThread == null) {
            appendAudio(info, data, offsetUs);
            return;
        }
        synchronized (audioChain) {
            long lastPts = audioChain.isEmpty() ? Long.MIN_VALUE
                    : audioChain.get(audioChain.size() - 1).sm.ptsUs;
            int from = Math.max(0, Math.min(prevAudioCount,
                    info.audioSamples.size()));
            for (int i = from; i < info.audioSamples.size(); i++) {
                Fmp4.Sample sm = info.audioSamples.get(i);
                long pts = sm.ptsUs + offsetUs;
                if (pts <= lastPts) continue;
                Fmp4.Sample c = new Fmp4.Sample();
                c.offset = sm.offset; c.size = sm.size;
                c.ptsUs = pts; c.key = sm.key;
                audioChain.add(new AudioEntry(c, data));
                lastPts = pts;
            }
            long pruneBefore = positionUs - 10000000L;
            int podadas = 0;
            while (podadas < audioChain.size() - 1
                    && audioChain.get(podadas).sm.ptsUs < pruneBefore)
                podadas++;
            if (podadas > 0) {
                audioChain.subList(0, podadas).clear();
                audioChainBase += podadas;
            }
        }
    }
    private void startAudio(final java.util.List<Fmp4.Sample> samples,
                            final byte[] data, final int rate,
                            final int channels, final byte[] asc) {
        if (samples == null || samples.isEmpty() || rate <= 0) return;
        if (audioThread != null) return;
        synchronized (audioChain) {
            audioChain.clear(); audioChainBase = 0;
            for (Fmp4.Sample sm : samples)
                audioChain.add(new AudioEntry(sm, data));
        }
        audioThread = new Thread(new Runnable() {
            @Override public void run() {
                try { Process.setThreadPriority(
                        Process.THREAD_PRIORITY_URGENT_AUDIO); }
                catch (Exception ignored) {}
                MediaCodec dec = null;
                AudioTrack track = null;
                // Agregados do audio (log unico ao fim da thread):
                // bytes descartados em write parcial/erro e
                // quantas vezes pausou+flushou por pausa/
                // velocidade/busca.
                long audioDiscardedBytes = 0;
                int audioDiscardEvents = 0;
                int audioWriteErrors = 0;
                int audioMutes = 0;
                boolean audioMuted = true; // partida sincronizada abaixo
                // Sincronia A/V: latencia estimada escrita->audivel
                // (mixer+hardware), medida via AudioTrack
                // .getTimestamp e usada (a) para pular o audio
                // adiante ao (re)comecar uma epoca -- a amostra
                // de PTS P comeca a ser escrita quando o relogio
                // do video esta em P-latencia, para soar em P --
                // e (b) como lead de alimentacao (+40ms de margem
                // anti-underrun). Comeca em 100ms (tipico) e
                // converge pela medicao; sem medicao valida fica
                // no ultimo valor (fallback seguro, sem correcao).
                long latencyEstUs = 320000; // partida: latencia real observada ~200-450ms
                // Epoca = trecho continuo escrito apos um flush.
                // Mapeia frame do AudioTrack -> PTS para medir o
                // offset: epochHeadBase e o playbackHead na
                // primeira escrita da epoca (capturado pos-flush,
                // vale resete o contador ou nao), epochBasePtsUs
                // o PTS dessa primeira amostra de PCM.
                long epochBasePtsUs = -1;
                long epochHeadBase = -1;
                long epochFramesWritten = 0;
                long epochLatencyUsedUs = latencyEstUs;
                boolean epochValid = true;
                long lastFedPtsUs = -1;
                // Fim do conteudo ja alimentado (PTS efetivo):
                // amostra excedente/comprimida nao vira fila
                // audivel (correcao 18/12/2026).
                long fedContentEndUs = -1;
                int hardResyncStreak = 0;
                AudioTimestamp audioTs = new AudioTimestamp();
                long lastMeasureMs = 0;
                int syncMeasures = 0;
                int syncInvalid = 0;
                int syncCorrections = 0;
                long syncOffsetSumUs = 0;
                long syncOffsetMinUs = Long.MAX_VALUE;
                long syncOffsetMaxUs = Long.MIN_VALUE;
                long syncLastOffsetUs = 0;
                long syncLastQueuedMs = -1;
                int lateStreak = 0;
                long epochStartMs = 0;
                long lastWrittenPtsUs = -1;
                float audioRate = 1f;
                int earlyStreak = 0;
                try {
                    DiagLog.log("Playback audio: AAC " + rate + "Hz x"
                            + channels + " amostras=" + audioChainSize());
                    MediaFormat fmt = MediaFormat.createAudioFormat(
                            MediaFormat.MIMETYPE_AUDIO_AAC, rate, channels);
                    if (asc != null)
                        fmt.setByteBuffer("csd-0", ByteBuffer.wrap(asc));
                    dec = MediaCodec.createDecoderByType(
                            MediaFormat.MIMETYPE_AUDIO_AAC);
                    dec.configure(fmt, null, null, 0);
                    dec.start();
                    int chMask = channels > 1
                            ? AudioFormat.CHANNEL_OUT_STEREO
                            : AudioFormat.CHANNEL_OUT_MONO;
                    int minBuf = AudioTrack.getMinBufferSize(rate, chMask,
                            AudioFormat.ENCODING_PCM_16BIT);
                    track = new AudioTrack(
                            new AudioAttributes.Builder()
                                    .setUsage(AudioAttributes.USAGE_MEDIA)
                                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                    .build(),
                            new AudioFormat.Builder()
                                    .setSampleRate(rate)
                                    .setChannelMask(chMask)
                                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                    .build(),
                            Math.max(minBuf, rate * channels * 2), // 1s: margem anti-underrun
                            AudioTrack.MODE_STREAM,
                            AudioManager.AUDIO_SESSION_ID_GENERATE);
                    track.play();
                    audioTrackRef = track;
                    try { track.setVolume(muted ? 0f : 1f); }
                    catch (Exception ignored) {}
                    MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
                    int idx = 0;
                    long lastPos = -1;
                    while (!stopFlag) {
                        long pos = clockPositionUs();
                        if (idx < audioChainFirst())
                            idx = audioChainFirst();
                        // Lead folgado (+250ms, teto 750ms): alimentar
                        // cedo so aprofunda a fila do AudioTrack, o
                        // instante audivel de cada PTS nao muda
                        // (stream continuo) -- sync preservado e
                        // underrun (fila 0-80ms, gargalo camera 1)
                        // deixa de acontecer em stall/gap curto.
                        // Lead curto (18/12/2026): fila profunda
                        // virava atraso audivel em segmento com
                        // excesso de audio.
                        long leadUs = Math.max(40000, Math.min(350000,
                                latencyEstUs + 40000));
                        // Busca detectada: posicao saltou para tras ou
                        // muito alem da amostra atual.
                        if (lastPos >= 0 && (pos < lastPos - 500000 || pos > lastPos + 500000
                                || (idx < audioChainSize()
                                        && audioPtsAt(idx) > pos + 3000000))) {
                            // Amostra mais perto de pos+latencia:
                            // ela so fica audivel ~latencia depois
                            // de escrita, ou seja, em sincronia.
                            long target = pos + latencyEstUs;
                            idx = audioChainFirst();
                            while (idx + 1 < audioChainSize()
                                    && Math.abs(audioPtsAt(idx + 1) - target)
                                            <= Math.abs(audioPtsAt(idx) - target))
                                idx++;
                            epochBasePtsUs = -1;
                            lastWrittenPtsUs = -1;
                            fedContentEndUs = -1;
                            epochFramesWritten = 0;
                            epochValid = true;
                            epochLatencyUsedUs = latencyEstUs;
                            epochStartMs = System.currentTimeMillis();
                            audioRate = 1f;
                            lateStreak = 0;
                            earlyStreak = 0;
                            try { dec.flush(); } catch (Exception ignored) {}
                            try {
                                track.pause(); track.flush();
                                // Se esta mudo (pausa/velocidade/
                                // busca/pre-roll), quem retoma e o
                                // bloco de desmute abaixo; nao dar
                                // play aqui.
                                if (!paused && speed == 1f && seekToUs < 0
                                        && clockValid())
                                    track.play();
                            } catch (Exception ignored) {}
                        }
                        lastPos = pos;
                        if (paused || speed != 1f || seekToUs >= 0
                                || !firstFrameShown || !clockValid()) {
                            // Pause+flush de verdade: sem isso o
                            // buffer do AudioTrack continuava
                            // tocando apos pausar e voltava fora
                            // de sincronia ao retomar.
                            if (!audioMuted) {
                                audioMuted = true;
                                audioMutes++;
                                try { track.pause(); track.flush(); }
                                catch (Exception ignored) {}
                            }
                            sleepQuiet(40);
                            continue;
                        }
                        if (audioMuted) {
                            // Retomada sincronizada: descarta o
                            // que ficou no decoder/track e
                            // reposiciona na posicao atual do
                            // video (nao toca audio velho em
                            // velocidade para "alcancar").
                            audioMuted = false;
                            long target = pos + latencyEstUs;
                            idx = audioChainFirst();
                            while (idx + 1 < audioChainSize()
                                    && Math.abs(audioPtsAt(idx + 1) - target)
                                            <= Math.abs(audioPtsAt(idx) - target))
                                idx++;
                            epochBasePtsUs = -1;
                            lastWrittenPtsUs = -1;
                            fedContentEndUs = -1;
                            epochFramesWritten = 0;
                            epochValid = true;
                            epochLatencyUsedUs = latencyEstUs;
                            epochStartMs = System.currentTimeMillis();
                            lateStreak = 0;
                            earlyStreak = 0;
                            try { dec.flush(); } catch (Exception ignored) {}
                            try {
                                track.pause(); track.flush(); track.play();
                            } catch (Exception ignored) {}
                        }
                        boolean fed = false;
                        // PTS efetivo por conteudo (18/12/2026):
                        // cada amostra AAC vira sempre 64ms de PCM;
                        // em segmento com excesso/comprimido, dezenas
                        // venciam juntas e viravam fila audivel =
                        // atraso absurdo. Amostra cujo conteudo
                        // terminaria >400ms atras do video e podada
                        // antes de decodificar, igual player comum.
                        long frameDurUs = 1024000000L / rate;
                        while (idx < audioChainSize()) {
                            long pts = audioPtsAt(idx);
                            long effPts = Math.max(pts, fedContentEndUs);
                            // PTS muito atras do video = conteudo
                            // excedente: poda mesmo com effPts a
                            // frente (18/12/2026).
                            if (pts < pos - 400000) {
                                idx++; audioDiscardEvents++;
                                fedContentEndUs = pts;
                                continue;
                            }
                            if (effPts + frameDurUs < pos - 400000) {
                                idx++; audioDiscardEvents++; continue;
                            }
                            if (pts > pos + leadUs) break;
                            if (effPts > pos + 250000) break;
                            AudioEntry ae = audioEntryAt(idx);
                            if (ae == null) { idx = audioChainFirst(); continue; }
                            Fmp4.Sample sm = ae.sm;
                            int inIdx = dec.dequeueInputBuffer(5000);
                            if (inIdx < 0) break;
                            if (inIdx >= 0) {
                                ByteBuffer buf = dec.getInputBuffer(inIdx);
                                buf.clear();
                                buf.put(ae.data, sm.offset,
                                        Math.min(sm.size, buf.remaining()));
                                dec.queueInputBuffer(inIdx, 0,
                                        Math.min(sm.size, buf.capacity()),
                                        sm.ptsUs, 0);
                                lastFedPtsUs = sm.ptsUs;
                                fedContentEndUs = Math.max(sm.ptsUs,
                                        fedContentEndUs) + frameDurUs;
                                idx++;
                                fed = true;
                            }
                        }
                        boolean drained = false;
                        while (true) {
                            int oidx = dec.dequeueOutputBuffer(info, 0);
                            if (oidx < 0) break;
                            drained = true;
                            if (info.size > 0) {
                                if (!paused && speed == 1f) {
                                    ByteBuffer buf =
                                            dec.getOutputBuffer(oidx);
                                    byte[] pcm = new byte[info.size];
                                    buf.position(info.offset);
                                    buf.get(pcm);
                                    // WRITE_NON_BLOCKING pode aceitar
                                    // so parte: o resto e descartado
                                    // (nao bloqueia a sincronia), mas
                                    // agora e contado e logado.
                                    if (epochBasePtsUs < 0) {
                                        // Primeira escrita da epoca:
                                        // ancora frame->PTS. PTS do
                                        // decoder conferido contra o
                                        // relogio; fora de +-2s usa a
                                        // ultima amostra alimentada.
                                        epochHeadBase =
                                                track.getPlaybackHeadPosition()
                                                        & 0xffffffffL;
                                        long p = info.presentationTimeUs;
                                        epochBasePtsUs =
                                                (p >= pos - 2000000
                                                        && p <= pos + 2000000)
                                                ? p
                                                : (lastFedPtsUs >= 0
                                                        ? lastFedPtsUs : pos);
                                        epochFramesWritten = 0;
                                    }
                                    // Buraco de PTS no arquivo (duracao
                                    // longa no trun) vira silencio de
                                    // verdade: sem isso o PCM tocava
                                    // colado e tudo depois adiantava.
                                    if (lastWrittenPtsUs >= 0) {
                                        long gapUs = info.presentationTimeUs
                                                - lastWrittenPtsUs
                                                - 1024000000L / rate;
                                        // Salto >250ms e relogio, nao
                                        // buraco: nao inventa silencio
                                        // (18/12/2026).
                                        if (gapUs > 250000) epochValid = false;
                                        if (gapUs > 32000 && gapUs <= 250000) {
                                            int silBytes = (int) (gapUs * rate
                                                    / 1000000L) * 2 * channels;
                                            byte[] sil = new byte[Math.min(silBytes, 65536)];
                                            int left = silBytes;
                                            while (left > 0 && !stopFlag
                                                    && !paused && speed == 1f
                                                    && seekToUs < 0) {
                                                int w = track.write(sil, 0,
                                                        Math.min(left, sil.length),
                                                        AudioTrack.WRITE_BLOCKING);
                                                if (w <= 0) break;
                                                left -= w;
                                                epochFramesWritten += w / (2 * channels);
                                            }
                                        }
                                    }
                                    lastWrittenPtsUs = info.presentationTimeUs;
                                    int written = 0;
                                    while (written < pcm.length) {
                                        int w = track.write(pcm, written,
                                                pcm.length - written,
                                                AudioTrack.WRITE_BLOCKING);
                                        if (w <= 0) { written = w; break; }
                                        written += w;
                                    }
                                    if (written > 0)
                                        epochFramesWritten += written
                                                / (2 * channels);
                                    if (written < 0) {
                                        audioWriteErrors++;
                                        audioDiscardEvents++;
                                        audioDiscardedBytes += pcm.length;
                                        // PCM perdido quebra o mapa
                                        // frame->PTS: sem medicao
                                        // nesta epoca.
                                        epochValid = false;
                                    } else if (written < pcm.length) {
                                        audioDiscardEvents++;
                                        audioDiscardedBytes +=
                                                pcm.length - written;
                                        epochValid = false;
                                    }
                                } else {
                                    audioDiscardEvents++;
                                    audioDiscardedBytes += info.size;
                                }
                            }
                            dec.releaseOutputBuffer(oidx, false);
                        }
                        // Medicao do offset A/V ~1x/s: o timestamp
                        // diz em que instante de parede o frame F
                        // fica audivel; o relogio do video diz em
                        // que instante o PTS desse frame deveria
                        // soar. offset>0 = audio atrasado.
                        long nowMs = System.currentTimeMillis();
                        if (!audioMuted && epochValid && epochBasePtsUs >= 0
                                && epochFramesWritten > rate / 2
                                && nowMs - lastMeasureMs >= 1000) {
                            lastMeasureMs = nowMs;
                            boolean ok = false;
                            long offsetUs = 0;
                            long ptsAtFrame = -1;
                            try {
                                long head = track.getPlaybackHeadPosition()
                                        & 0xffffffffL;
                                long headDelta =
                                        (head - epochHeadBase) & 0xffffffffL;
                                boolean headOk =
                                        headDelta <= epochFramesWritten + rate;
                                if (headOk)
                                    syncLastQueuedMs =
                                            (epochFramesWritten - headDelta)
                                                    * 1000 / rate;
                                if (track.getTimestamp(audioTs)) {
                                    long frameDelta = audioTs.framePosition
                                            - epochHeadBase;
                                    long[] snap = clockSnapshot();
                                    // Validacao dura: contador fora da
                                    // epoca (flush/OEM que reseta so
                                    // um dos contadores), timestamp
                                    // velho/futuro demais ou offset
                                    // absurdo = medicao descartada,
                                    // latencia fica como esta.
                                    if (snap != null && headOk
                                            && frameDelta >= 0
                                            && frameDelta <= epochFramesWritten
                                            // Frame "apresentado" nao pode
                                            // estar >100ms a frente do
                                            // playbackHead nem >1s atras
                                            // dele (OEM que devolve a
                                            // fronteira escrita como
                                            // apresentada cai aqui).
                                            && frameDelta <= headDelta + rate / 10
                                            && frameDelta >= headDelta - rate
                                            && Math.abs(audioTs.nanoTime
                                                    - System.nanoTime())
                                                    < 1000000000L) {
                                        ptsAtFrame = epochBasePtsUs
                                                + frameDelta * 1000000L / rate;
                                        // Audio so toca em 1x (mudo
                                        // fora disso): parede do PTS
                                        // = base + (pts-basePts).
                                        long wallForPts = snap[1]
                                                + (ptsAtFrame - snap[0]) * 1000L;
                                        offsetUs = (audioTs.nanoTime
                                                - wallForPts) / 1000;
                                        ok = Math.abs(offsetUs) <= 3000000;
                                    }
                                }
                            } catch (Exception ignored) {}
                            if (ok && Math.abs(offsetUs) > 1500000) {
                                // Desvio absurdo: ressincronia dura
                                // (flush + reposiciona) em vez de
                                // ignorar/corrigir devagar.
                                if (++hardResyncStreak >= 2) {
                                    hardResyncStreak = 0;
                                    audioMuted = true;
                                    DiagLog.log("Playback audio sync "
                                            + "ressincronia dura offset="
                                            + (offsetUs / 1000) + "ms");
                                }
                                syncMeasures++;
                                syncLastOffsetUs = offsetUs;
                            } else if (ok) {
                                hardResyncStreak = 0;
                                syncMeasures++;
                                syncLastOffsetUs = offsetUs;
                                syncOffsetSumUs += offsetUs;
                                if (offsetUs < syncOffsetMinUs)
                                    syncOffsetMinUs = offsetUs;
                                if (offsetUs > syncOffsetMaxUs)
                                    syncOffsetMaxUs = offsetUs;
                                // Latencia real ~= usada na epoca +
                                // offset residual; aproxima metade
                                // do caminho por medicao (sem
                                // realimentar o proprio ajuste).
                                long candidate = Math.max(0, Math.min(1200000,
                                        epochLatencyUsedUs + offsetUs));
                                latencyEstUs += (candidate - latencyEstUs) / 2;
                                if (syncMeasures % 5 == 1
                                        || Math.abs(offsetUs) > 150000)
                                    DiagLog.log("Playback audio sync "
                                            + file.getName()
                                            + ": video=" + (pos / 1000)
                                            + "ms frameAudio="
                                            + (ptsAtFrame / 1000)
                                            + "ms offset="
                                            + (offsetUs >= 0 ? "+" : "")
                                            + (offsetUs / 1000)
                                            + "ms (+=audio atrasado)"
                                            + " latenciaEst="
                                            + (latencyEstUs / 1000)
                                            + "ms fila=" + syncLastQueuedMs
                                            + "ms lead=" + (leadUs / 1000)
                                            + "ms");
                                // Pipoco vinha do flush repetido:
                                // offset inicial (partida/dejitter)
                                // so ensina a latencia, sem corrigir
                                // nos primeiros 6s da epoca. Depois,
                                // limiar maior (300ms, 3 medicoes) e
                                // correcao suave por velocidade da
                                // track (sem flush audivel).
                                boolean grace = epochStartMs > 0
                                        && nowMs - epochStartMs < 6000;
                                if (grace || Math.abs(offsetUs) <= 300000) {
                                    lateStreak = 0;
                                    earlyStreak = 0;
                                } else if (offsetUs > 300000) {
                                    lateStreak++;
                                    earlyStreak = 0;
                                } else {
                                    earlyStreak++;
                                    lateStreak = 0;
                                }
                                float wantRate = 1f;
                                if (lateStreak >= 3) wantRate = 1.04f;
                                else if (earlyStreak >= 3) wantRate = 0.96f;
                                else if (audioRate != 1f
                                        && Math.abs(offsetUs) > 120000)
                                    wantRate = audioRate;
                                if (wantRate != audioRate) {
                                    audioRate = wantRate;
                                    if (wantRate != 1f) syncCorrections++;
                                    try {
                                        track.setPlaybackParams(track
                                                .getPlaybackParams()
                                                .setSpeed(wantRate));
                                    } catch (Exception ignored) {}
                                    DiagLog.log("Playback audio sync "
                                            + "correcao suave velocidade="
                                            + wantRate + " offset="
                                            + (offsetUs / 1000) + "ms");
                                }
                            } else {
                                syncInvalid++;
                                lateStreak = 0;
                                earlyStreak = 0;
                                if (syncInvalid == 1 || syncInvalid % 10 == 0)
                                    DiagLog.log("Playback audio sync sem "
                                            + "medicao valida (x"
                                            + syncInvalid + ", fila="
                                            + syncLastQueuedMs
                                            + "ms): mantendo latenciaEst="
                                            + (latencyEstUs / 1000) + "ms");
                            }
                        }
                        if (!fed && !drained) sleepQuiet(15);
                        if (idx >= audioChainSize() && !playing
                                && audioChainSize() > audioChainFirst() && pos > audioPtsAt(audioChainSize() - 1))
                            break;
                    }
                } catch (Exception e) {
                    DiagLog.log("Playback audio falhou (video continua): " + e);
                } finally {
                    if (audioDiscardedBytes > 0 || audioWriteErrors > 0
                            || audioMutes > 0 || syncMeasures > 0
                            || syncInvalid > 0)
                        DiagLog.log("Playback audio fim " + file.getName()
                                + ": descartados=" + audioDiscardedBytes
                                + "B em " + audioDiscardEvents
                                + " writes, errosWrite=" + audioWriteErrors
                                + ", pausas/flush=" + audioMutes
                                + ", sync medicoes=" + syncMeasures
                                + " invalidas=" + syncInvalid
                                + " correcoes=" + syncCorrections
                                + (syncMeasures > 0
                                        ? " offsetMedio="
                                                + (syncOffsetSumUs
                                                        / syncMeasures / 1000)
                                                + "ms offsetMin="
                                                + (syncOffsetMinUs / 1000)
                                                + "ms offsetMax="
                                                + (syncOffsetMaxUs / 1000)
                                                + "ms ultimo="
                                                + (syncLastOffsetUs / 1000)
                                                + "ms"
                                        : "")
                                + " latenciaEstFinal="
                                + (latencyEstUs / 1000)
                                + "ms filaFinal=" + syncLastQueuedMs + "ms");
                    audioTrackRef = null;
                    try { if (track != null) { track.stop(); track.release(); } }
                    catch (Exception ignored) {}
                    try { if (dec != null) { dec.stop(); dec.release(); } }
                    catch (Exception ignored) {}
                }
            }
        }, "nvcat-audio-player");
        audioThread.start();
    }

    // Extrai as amostras de audio de um MP4 comum (trecho marcado)
    // para a mesma reproducao sincronizada.
    private void startAudioFromExtractor() {
        new Thread(new Runnable() {
            @Override public void run() {
                MediaExtractor ex = null;
                try {
                    ex = new MediaExtractor();
                    if (uri != null && ctx != null && !file.canRead())
                        ex.setDataSource(ctx, uri, null);
                    else ex.setDataSource(file.getAbsolutePath());
                    int track = -1;
                    MediaFormat fmt = null;
                    for (int i = 0; i < ex.getTrackCount(); i++) {
                        MediaFormat f = ex.getTrackFormat(i);
                        String mime = f.getString(MediaFormat.KEY_MIME);
                        if (mime != null && mime.startsWith("audio/")) {
                            track = i; fmt = f; break;
                        }
                    }
                    if (track < 0 || fmt == null) return;
                    ex.selectTrack(track);
                    int rate = fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                            ? fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 0;
                    int channels = fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                            ? fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 1;
                    byte[] asc = null;
                    if (fmt.containsKey("csd-0")) {
                        ByteBuffer bb = fmt.getByteBuffer("csd-0");
                        if (bb != null) {
                            asc = new byte[bb.remaining()];
                            bb.get(asc);
                        }
                    }
                    java.util.List<Fmp4.Sample> samples =
                            new java.util.ArrayList<Fmp4.Sample>();
                    ByteArrayOutputStream all = new ByteArrayOutputStream();
                    ByteBuffer buf = ByteBuffer.allocate(65536);
                    while (true) {
                        buf.clear();
                        int n = ex.readSampleData(buf, 0);
                        if (n < 0) break;
                        Fmp4.Sample sm = new Fmp4.Sample();
                        sm.offset = all.size();
                        sm.size = n;
                        sm.ptsUs = ex.getSampleTime();
                        sm.key = true;
                        byte[] raw = new byte[n];
                        buf.get(raw);
                        all.write(raw);
                        samples.add(sm);
                        ex.advance();
                    }
                    startAudio(samples, all.toByteArray(), rate, channels, asc);
                } catch (Exception e) {
                    DiagLog.log("Playback audio (extractor) falhou: " + e);
                } finally {
                    try { if (ex != null) ex.release(); }
                    catch (Exception ignored) {}
                }
            }
        }, "nvcat-audio-extract").start();
    }

    private void runLoop() {
        // v0.26: fragmentado toca pelo leitor proprio (amostras dos
        // moof/mdat inteiros; cauda interrompida ignorada). Nao
        // depende do MediaExtractor aceitar fMP4 nem da duracao
        // zerada do moov.
        try {
            byte[] data = readSegmentBytes();
            if (data != null) {
                Fmp4.Info info = Fmp4.parse(data);
                if (info.fragmented) {
                    if (info.playable()) { runFmp4(data, info); return; }
                    DiagLog.log("Playback fragmentado sem fragmento inteiro: "
                            + info.detail());
                    postError("Este segmento foi interrompido antes do "
                            + "primeiro fragmento. Tente o próximo.");
                    return;
                }
            }
        } catch (Exception e) {
            DiagLog.log("Playback leitura fragmentado falhou, tentando "
                    + "extractor: " + e);
        }
        MediaExtractor ex = null;
        MediaCodec codec = null;
        final Pacing pacing = new Pacing();
        try {
            if (uri != null && ctx != null && !file.canRead()) {
                DiagLog.log("Playback pasta publica via MediaStore: "
                        + file.getName());
            } else {
            SegmentRepair.Result v = SegmentRepair.validate(file);
            DiagLog.log("Playback valida " + file.getName() + ": " + v.ok + " (" + v.detail + ")");
            if (!v.ok) {
                DiagLog.log("Playback tentando reparar " + file.getName() + "…");
                SegmentRepair.Result r = SegmentRepair.repair(file);
                DiagLog.log("Playback reparo: " + r.ok + " (" + r.detail + ")");
                if (!r.ok) {
                    postError("Este segmento está incompleto e não consegui reparar. "
                            + "Tente o próximo segmento.");
                    return;
                }
            }
            }
            ex = new MediaExtractor();
            if (uri != null && ctx != null && !file.canRead())
                ex.setDataSource(ctx, uri, null);
            else
                ex.setDataSource(file.getAbsolutePath());
            int track = -1;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                String mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("video/")) { track = i; break; }
            }
            if (track < 0) { postError("Segmento sem vídeo. Tente o próximo."); return; }
            ex.selectTrack(track);
            MediaFormat fmt = ex.getTrackFormat(track);
            String mime = fmt.getString(MediaFormat.KEY_MIME);
            durationUs = fmt.containsKey(MediaFormat.KEY_DURATION)
                    ? fmt.getLong(MediaFormat.KEY_DURATION) : 0;
            final int w = fmt.containsKey(MediaFormat.KEY_WIDTH)
                    ? fmt.getInteger(MediaFormat.KEY_WIDTH) : 0;
            final int h = fmt.containsKey(MediaFormat.KEY_HEIGHT)
                    ? fmt.getInteger(MediaFormat.KEY_HEIGHT) : 0;
            DiagLog.log("Playback " + file.getName() + ": " + mime + " " + w + "x" + h
                    + " dur=" + (durationUs / 1000000) + "s");
            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(fmt, surface, null, 0);
            codec.start();
            playing = true;
            startAudioFromExtractor();
            // v0.43: overlay ate o primeiro quadro decodificado.
            postPreparing(true);
            final long[] prepSince = {System.currentTimeMillis()};
            final boolean[] prepDone = {false};
            ui.post(new Runnable() {
                @Override public void run() {
                    listener.onPrepared(durationUs / 1000, w, h);
                }
            });

            ByteBuffer[] inBufs = codec.getInputBuffers();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            boolean outputDone = false;
            long lastOutputMs = System.currentTimeMillis();
            while (!stopFlag && !outputDone) {
                if (seekToUs >= 0) {
                    long target = seekToUs;
                    seekToUs = -1;
                    ex.seekTo(target, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                    codec.flush();
                    inputDone = false;
                    pacing.reset();
                    positionUs = target;
                    DiagLog.log("Playback busca -> " + (target / 1000000) + "s");
                }
                if (paused) {
                    pacing.reset();
                    sleepQuiet(40);
                    continue;
                }
                // Feed-ahead: enche a fila de entrada do decoder
                // (ate 4 por volta) em vez de 1 quadro por quadro
                // exibido. Antes, durante o sleep de ritmo o
                // decoder ficava sem trabalho e cada quadro novo
                // pagava a latencia inteira de decode na hora de
                // exibir -- gargalo rapido a cada engasgo.
                for (int fed = 0; fed < 4 && !inputDone; fed++) {
                    int inIdx = codec.dequeueInputBuffer(
                            fed == 0 ? 10000 : 0);
                    if (inIdx < 0) break;
                    if (inIdx >= 0) {
                        ByteBuffer buf = inBufs[inIdx];
                        buf.clear();
                        int n = ex.readSampleData(buf, 0);
                        if (n < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            long pts = ex.getSampleTime();
                            int flags = (ex.getSampleFlags()
                                    & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                                    ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                            codec.queueInputBuffer(inIdx, 0, n, pts, flags);
                            ex.advance();
                        }
                    }
                }
                int outIdx = codec.dequeueOutputBuffer(info, 10000);
                if (inputDone && outIdx < 0
                        && System.currentTimeMillis() - lastOutputMs > 2000) {
                    // Decoder (MTK) nem sempre entrega o buffer EOS:
                    // sem isso o fim nunca avisava e o auto-avanco
                    // pro proximo segmento nao acontecia (v0.25).
                    DiagLog.log("Playback fim por drenagem (sem EOS) em "
                            + file.getName());
                    outputDone = true;
                }
                if (!prepDone[0] && System.currentTimeMillis()
                        - prepSince[0] > 6000) {
                    prepDone[0] = true;
                    postPreparing(false);
                    DiagLog.log("Playback overlay liberado por timeout "
                            + "(extractor, sem quadro em 6s)");
                }
                if (outIdx >= 0) {
                    lastOutputMs = System.currentTimeMillis();
                    if (!prepDone[0]
                            && (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) == 0) {
                        prepDone[0] = true;
                        postPreparing(false);
                        DiagLog.log("Playback primeiro quadro (extractor) pts="
                                + (info.presentationTimeUs / 1000) + "ms");
                    }
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true;
                    } else {
                        // ritmo com rebase anti-rajada (ver Pacing);
                        // positionUs so apos o sleep, colado no
                        // render -- antes o audio via este PTS ate
                        // ~200ms antes de a imagem aparecer.
                        pacing.onFrame(info.presentationTimeUs);
                        if (seekToUs < 0)
                            positionUs = info.presentationTimeUs;
                        firstFrameShown = true;
                    }
                    codec.releaseOutputBuffer(outIdx, true);
                }
            }
            playing = false;
            if (!stopFlag) {
                ui.post(new Runnable() {
                    @Override public void run() { listener.onCompletion(); }
                });
            }
        } catch (Exception e) {
            playing = false;
            DiagLog.log("Playback erro em " + file.getName() + ": " + e);
            if (!stopFlag) postError("Não consegui reproduzir este segmento. "
                    + "Ele pode estar incompleto; tente o próximo.");
        } finally {
            pacing.logSummary("extractor");
            try { if (codec != null) { codec.stop(); codec.release(); } }
            catch (Exception ignored) {}
            try { if (ex != null) ex.release(); } catch (Exception ignored) {}
        }
    }

    private byte[] readSegmentBytes() throws Exception {
        if (file != null && file.canRead()) return Fmp4.readAll(file);
        if (uri != null && ctx != null) {
            InputStream in = ctx.getContentResolver().openInputStream(uri);
            if (in == null) return null;
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                return out.toByteArray();
            } finally { in.close(); }
        }
        return null;
    }

    // v0.38: segmento H.264 sem IDR de verdade (camera 4,
    // intra-refresh): nenhum quadro e ponto limpo de entrada.
    // Buscar no sync falso caia no meio da recuperacao = tela
    // verde. A saida e pre-decodificar ~20s antes do alvo
    // (incluindo a cauda do segmento anterior) descartando a
    // saida, igual ao ao vivo continuo que funciona.
    private static final long PREROLL_US = 20000000L;

    // v0.39: toda reproducao H.264 loga a decisao e sempre
    // pre-decodifica. v0.40: a contagem de IDR e a varredura
    // ESTRITA do Fmp4 (AVCC exato + cabecalho de slice valido):
    // a anterior contou 17 "IDR" num segmento sem nenhum
    // (chave=0), o pre-roll nao segurou e a tela verde voltou.

    private static class PreFrame {
        byte[] annexB; long ptsUs;
        PreFrame(byte[] a, long p) { annexB = a; ptsUs = p; }
    }

    // v0.42: PTS das amostras H.264 dessa camera tem anomalias
    // (campo: busca a 31s achou so 28 quadros em "18s"). O tempo
    // confiavel e o indice: ~15fps, duracao/amostras limitado.
    private static void normalizeIndexTiming(Fmp4.Info info) {
        if (info == null || info.samples.isEmpty()) return;
        long nominal = info.durationUs / info.samples.size();
        if (nominal < 40000 || nominal > 85000) nominal = 66666;
        for (int i = 0; i < info.samples.size(); i++)
            info.samples.get(i).ptsUs = i * nominal;
        info.durationUs = info.samples.size() * nominal;
    }

    private static long segmentStartMs(String name) {
        try {
            String n = name.replace(".mp4.part", "").replace(".mp4", "");
            java.text.SimpleDateFormat f =
                    new java.text.SimpleDateFormat("yyyy-MM-dd_HH-mm-ss",
                            java.util.Locale.US);
            f.setLenient(false);
            return f.parse(n).getTime();
        } catch (Exception e) { return -1; }
    }

    // Cauda do segmento anterior (mesma pasta, nome menor mais
    // recente) para o pre-roll quando o alvo esta no comeco.
    private java.util.List<PreFrame> previousTail(long needUs) {
        java.util.List<PreFrame> out = new java.util.ArrayList<PreFrame>();
        try {
            String cur = file == null ? "" : file.getName();
            String curBase = cur.endsWith(".part")
                    ? cur.substring(0, cur.length() - 5) : cur;
            // Canal pela pasta (canalNN_...): a cauda tem que ser
            // da MESMA camera, nunca de outro canal.
            String chanDir = "";
            String path = file == null ? "" : file.getAbsolutePath();
            for (String part : path.split("/"))
                if (part.startsWith("canal")) chanDir = part;
            File bestLocal = null;
            File parent = file == null ? null : file.getParentFile();
            File[] kids = parent == null ? null : parent.listFiles();
            if (kids != null) for (File k : kids) {
                String n = k.getName();
                if (!n.endsWith(".mp4") && !n.endsWith(".mp4.part"))
                    continue;
                String nb = n.endsWith(".part")
                        ? n.substring(0, n.length() - 5) : n;
                if (nb.compareTo(curBase) >= 0) continue;
                if (bestLocal == null || nb.compareTo(
                        bestLocal.getName().replace(".part", "")) > 0)
                    bestLocal = k;
            }
            // v0.39: o segmento fechado e publicado e o local
            // apagado -- a v0.38 so olhava a pasta local e nunca
            // achava o anterior. Busca tambem na pasta publica.
            PublicStorage.Entry bestPub = null;
            if (ctx != null) {
                for (PublicStorage.Entry e
                        : PublicStorage.querySegments(ctx)) {
                    if (!chanDir.isEmpty()
                            && !e.relPath.contains("/" + chanDir + "/"))
                        continue;
                    if (e.name.compareTo(curBase) >= 0) continue;
                    if (bestPub == null
                            || e.name.compareTo(bestPub.name) > 0)
                        bestPub = e;
                }
            }
            byte[] d = null;
            String srcName = null;
            boolean pubNewer = bestPub != null && (bestLocal == null
                    || bestPub.name.compareTo(bestLocal.getName()
                            .replace(".part", "")) > 0);
            if (pubNewer) {
                srcName = bestPub.name;
                InputStream in = ctx.getContentResolver()
                        .openInputStream(bestPub.uri);
                if (in != null) {
                    try {
                        ByteArrayOutputStream bos =
                                new ByteArrayOutputStream();
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) > 0)
                            bos.write(buf, 0, n);
                        d = bos.toByteArray();
                    } finally { in.close(); }
                }
            } else if (bestLocal != null && bestLocal.canRead()) {
                srcName = bestLocal.getName();
                d = Fmp4.readAll(bestLocal);
            }
            if (d == null) {
                DiagLog.log("Playback pre-roll anterior indisponivel: "
                        + "nenhum segmento anterior de " + chanDir
                        + " antes de " + curBase
                        + " (local=" + (bestLocal == null ? "nenhum"
                                : bestLocal.getName())
                        + ", publico=" + (bestPub == null ? "nenhum"
                                : bestPub.name) + ")");
                return out;
            }
            Fmp4.Info pi = Fmp4.parse(d);
            // v0.42: cauda so vale se CONTIGUA (fim do anterior a
            // <=3s do inicio deste). Campo: cauda de 20min antes
            // contaminou o intra-refresh e a tela nasceu verde.
            long curStart = segmentStartMs(curBase);
            long prevStart = segmentStartMs(srcName);
            if (pi.playable()) {
                Fmp4.fixBrokenTiming(pi);
                normalizeIndexTiming(pi);
            }
            long gapMs = (curStart < 0 || prevStart < 0) ? Long.MAX_VALUE
                    : curStart - (prevStart + pi.durationUs / 1000);
            if (gapMs > 3000 || gapMs < -3000) {
                DiagLog.log("Playback pre-roll anterior recusado: "
                        + srcName + " nao e contiguo a " + curBase
                        + " (gap=" + (gapMs == Long.MAX_VALUE
                                ? "desconhecido" : (gapMs / 1000) + "s")
                        + "); decodificando so deste segmento.");
                return out;
            }
            if (!pi.playable() || pi.hevc) {
                DiagLog.log("Playback pre-roll anterior indisponivel: "
                        + srcName + " playable=" + pi.playable()
                        + " hevc=" + pi.hevc);
                return out;
            }
            long from = pi.durationUs - needUs;
            for (Fmp4.Sample sm : pi.samples) {
                if (sm.ptsUs < from) continue;
                byte[] f = Fmp4.sampleToAnnexB(d, sm, false);
                if (f.length > 0)
                    out.add(new PreFrame(f, sm.ptsUs - pi.durationUs));
            }
            DiagLog.log("Playback pre-roll: cauda de " + srcName
                    + " (" + out.size() + " quadros, "
                    + (needUs / 1000000) + "s pedidos)");
        } catch (Exception e) {
            DiagLog.log("Playback pre-roll anterior falhou: " + e);
        }
        return out;
    }

    private void postPreparing(final boolean preparing) {
        ui.post(new Runnable() {
            @Override public void run() {
                listener.onPreparing(preparing);
            }
        });
    }

    private byte[] readNextBytes(Next nx) throws Exception {
        if (nx.file != null && nx.file.canRead())
            return Fmp4.readAll(nx.file);
        if (nx.uri != null && ctx != null) {
            InputStream in = ctx.getContentResolver()
                    .openInputStream(nx.uri);
            if (in == null) return null;
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[65536]; int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                return out.toByteArray();
            } finally { in.close(); }
        }
        return null;
    }

    private void runFmp4(byte[] dataIn, Fmp4.Info infoIn) {
        byte[] data = dataIn;
        Fmp4.Info info = infoIn;
        // v0.31: segmento ja gravado com relogio quebrado (961
        // amostras dur=1s) toca/busca pelo PTS sintetizado por
        // indice; arquivo na pasta publica nao precisa ser tocado.
        if (Fmp4.fixBrokenTiming(info))
            DiagLog.log("Playback timing reindexado em memoria: "
                    + file.getName() + " durCorrigida="
                    + (info.durationUs / 1000000) + "s amostras="
                    + info.samples.size());
        MediaCodec codec = null;
        final Pacing pacing = new Pacing();
        try {
            dejitterSamples(info, file.getName());
            durationUs = info.durationUs;
            final int w = info.width, h = info.height;
            DiagLog.log("Playback " + file.getName() + ": " + info.detail());
            String mime = info.hevc ? "video/hevc" : "video/avc";
            MediaFormat fmt = MediaFormat.createVideoFormat(mime, w, h);
            if (info.csd != null)
                fmt.setByteBuffer("csd-0", ByteBuffer.wrap(info.csd));
            // Dicas p/ o decoder nao economizar latencia/quadros:
            // frame-rate nominal do segmento, operating-rate 2x
            // (folga p/ recuperar atraso sem rajada) e prioridade
            // realtime. Chaves sao strings (API 29+); em aparelho
            // antigo sao ignoradas, nunca quebram a abertura.
            try {
                long nominalUs = info.samples.size() > 1
                        ? info.durationUs / info.samples.size() : 66666;
                int fps = nominalUs > 0
                        ? (int) Math.max(5, Math.min(60,
                                1000000 / nominalUs)) : 15;
                fmt.setInteger(MediaFormat.KEY_FRAME_RATE, fps);
                fmt.setInteger("operating-rate", fps * 2);
                fmt.setInteger("priority", 0);
            } catch (Exception ignored) {}
            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(fmt, surface, null, 0);
            codec.start();
            try {
                if (Build.VERSION.SDK_INT >= 30) {
                    Bundle params = new Bundle();
                    params.putInt(
                            MediaCodec.PARAMETER_KEY_LOW_LATENCY, 1);
                    codec.setParameters(params);
                }
            } catch (Exception ignored) {}
            playing = true;
            startAudio(info.audioSamples, data, info.audioRate,
                    info.audioChannels, info.audioAsc);
            ui.post(new Runnable() {
                @Override public void run() {
                    listener.onPrepared(durationUs / 1000, w, h);
                }
            });
            if (!info.hevc) {
                normalizeIndexTiming(info);
                durationUs = info.durationUs;
            }
            HevcConfig cfg = HevcConfig.configFromAnnexB(info.csd, info.hevc);
            java.util.List<Long> idrPts = Fmp4.trueKeyframePts(data, info);
            boolean noIdr = !info.hevc && idrPts.isEmpty();
            // v0.51 LEGADO ISOLADO: manual ou auto-detectado (sem
            // IDR). So H.264; H.265/cameras 1-3 intocadas.
            boolean legacy = !info.hevc && (legacyManual || noIdr);
            if (legacy)
                DiagLog.log("Playback LEGADO (camera antiga sem "
                        + "quadro-chave, manual=" + legacyManual
                        + " autoSemIdr=" + noIdr + "): decodifica do "
                        + "inicio em silencio, overlay sem timeout ate "
                        + "recuperacao completa.");
            // v0.39: decisao forcada e logada em TODA reproducao
            // H.264; pre-roll sempre (do ultimo IDR antes do alvo
            // ou de 20s antes, o que for mais tarde).
            if (!info.hevc)
                DiagLog.log("Playback decisao H.264 " + file.getName()
                        + ": IDR=" + idrPts.size() + " amostras="
                        + info.samples.size() + " dur="
                        + (info.durationUs / 1000000)
                        + "s -> pre-roll forcado de ate "
                        + (PREROLL_US / 1000000) + "s"
                        + (noIdr ? " (sem IDR, intra-refresh)" : "")
                        + ", overlay ate imagem pronta."
                        + Fmp4.lastKeyframeScanDetail);
            java.util.List<PreFrame> preroll =
                    new java.util.ArrayList<PreFrame>();
            int prerollIdx = 0;
            long renderFromUs = Long.MIN_VALUE;
            // v0.43: overlay nasce visivel na tela e SO o H.264
            // avisava pra tirar -- H.265 ficava preso em
            // "Preparando imagem..." mesmo decodificando. Agora
            // vale pra todo codec: sai no primeiro quadro
            // exibido (ou timeout de seguranca com log).
            boolean preparing = true;
            long preparingSince = System.currentTimeMillis();
            // v0.51 legado: quadros decodificados desde a busca e
            // meta de recuperacao do intra-refresh (~20s).
            int legacyDecoded = 0;
            int legacyRecoveryFrames = 0;
            boolean legacyNeedConfig = false;
            postPreparing(true);
            int silentFed = 0, silentDecoded = 0;
            int totalFed = 0, totalDecoded = 0;
            MediaCodec.BufferInfo outInfo = new MediaCodec.BufferInfo();
            int index = 0;
            if (!info.hevc && seekToUs < 0) seekToUs = 0;
            boolean inputDone = false;
            boolean outputDone = false;
            long lastOutputMs = System.currentTimeMillis();
            while (!stopFlag && !outputDone) {
                if (seekToUs >= 0) {
                    long target = seekToUs;
                    seekToUs = -1;
                    preroll.clear();
                    prerollIdx = 0;
                    renderFromUs = Long.MIN_VALUE;
                    if (!info.hevc) {
                        // v0.42: sem IDR, decodifica em silencio
                        // desde o INICIO do segmento (segmentos de
                        // 60s; avanco rapido sem ritmo) ate o alvo,
                        // com a cauda do anterior SO se contigua e
                        // o alvo estiver nos primeiros 20s. Com IDR
                        // de verdade, parte do ultimo IDR <= alvo.
                        // Overlay so sai quando o quadro do alvo
                        // (ou posterior, se faltou pre-roll) sai do
                        // decoder -- nunca por relogio.
                        long from = 0;
                        if (!noIdr && !legacy) {
                            for (long idr : idrPts)
                                if (idr <= target && idr > from) from = idr;
                        }
                        if (target < PREROLL_US && from == 0)
                            preroll.addAll(previousTail(PREROLL_US - target));
                        index = 0;
                        for (int i = 0; i < info.samples.size(); i++) {
                            Fmp4.Sample sm = info.samples.get(i);
                            if (sm.ptsUs < from) continue;
                            if (sm.ptsUs < target) {
                                byte[] f = Fmp4.sampleToAnnexB(
                                        data, sm, info.hevc);
                                if (f.length > 0)
                                    preroll.add(new PreFrame(f, sm.ptsUs));
                                index = i + 1;
                            } else break;
                        }
                        if (index >= info.samples.size())
                            index = info.samples.size() - 1;
                        long prerollSpanUs = preroll.isEmpty() ? 0
                                : target - preroll.get(0).ptsUs;
                        renderFromUs = target + ptsOffsetUs;
                        if (!legacy && noIdr && prerollSpanUs < PREROLL_US)
                            renderFromUs = target + ptsOffsetUs
                                    + (PREROLL_US - prerollSpanUs);
                        if (legacy) {
                            // Meta: ~20s de quadros DECODIFICADOS
                            // desde o inicio (pre-roll + seguintes).
                            // Na borda ao vivo o overlay segura e os
                            // quadros novos vao recuperando a imagem
                            // em silencio ate a meta; nunca libera
                            // por relogio (era a tela verde).
                            double fps = info.durationUs > 0
                                    ? info.samples.size() * 1000000.0
                                            / info.durationUs : 15;
                            if (fps < 10) fps = 10;
                            if (fps > 30) fps = 30;
                            legacyRecoveryFrames = (int) (20 * fps);
                            if (!followGrow) {
                                int available = preroll.size()
                                        + Math.max(0, info.samples.size()
                                                - index);
                                if (available > 0
                                        && legacyRecoveryFrames > available)
                                    legacyRecoveryFrames = available;
                            }
                            legacyDecoded = 0;
                            legacyNeedConfig = true;
                            DiagLog.log("Playback LEGADO busca -> "
                                    + (target / 1000000)
                                    + "s: meta de recuperacao "
                                    + legacyRecoveryFrames
                                    + " quadros decodificados (pre-roll "
                                    + preroll.size() + "), overlay sem "
                                    + "timeout, exibir so quadro valido "
                                    + ">= alvo apos a meta.");
                        }
                        silentFed = 0;
                        silentDecoded = 0;
                        preparing = true;
                        preparingSince = System.currentTimeMillis();
                        postPreparing(true);
                        DiagLog.log("Playback busca H.264 -> "
                                + (target / 1000000) + "s: decodificando "
                                + preroll.size() + " quadros em silencio ("
                                + (prerollSpanUs / 1000000)
                                + "s de pre-roll), amostra " + index
                                + ", exibir a partir de "
                                + (renderFromUs / 1000000) + "s"
                                + (renderFromUs > target
                                        ? " (pre-roll curto: segurando "
                                                + "overlay)" : ""));
                    } else {
                        // v0.43: busca H.265 parte do keyframe
                        // verdadeiro (NAL 16-21) anterior ao alvo e
                        // decodifica em silencio ate o alvo; exibir
                        // so do alvo em diante.
                        int targetIdx = info.samples.size() - 1;
                        for (int i = 0; i < info.samples.size(); i++)
                            if (info.samples.get(i).ptsUs >= target) {
                                targetIdx = i; break;
                            }
                        int keyIdx = 0;
                        for (int ki : Fmp4.lastKeyframeIndices)
                            if (ki <= targetIdx) keyIdx = ki;
                        for (int i = keyIdx; i < targetIdx; i++) {
                            Fmp4.Sample sm = info.samples.get(i);
                            byte[] f = Fmp4.sampleToAnnexB(data, sm, true);
                            if (f.length > 0)
                                preroll.add(new PreFrame(f, sm.ptsUs));
                        }
                        index = targetIdx;
                        renderFromUs = target + ptsOffsetUs;
                        silentFed = 0;
                        silentDecoded = 0;
                        preparing = true;
                        preparingSince = System.currentTimeMillis();
                        postPreparing(true);
                        DiagLog.log("Playback busca H.265 -> "
                                + (target / 1000000) + "s: keyframe amostra "
                                + keyIdx + " ("
                                + (info.samples.get(keyIdx).ptsUs / 1000000)
                                + "s, flagKey="
                                + info.samples.get(keyIdx).key
                                + "), silencio=" + preroll.size()
                                + " quadros, amostra alvo " + index
                                + ", keyframes=" + idrPts.size());
                    }
                    codec.flush();
                    inputDone = false;
                    pacing.reset();
                    positionUs = Math.max(0, target) + ptsOffsetUs;
                    lastOutputMs = System.currentTimeMillis();
                }
                if (preparing && System.currentTimeMillis()
                        - preparingSince > 8000) {
                    if (legacy) {
                        // Legado NUNCA libera overlay por timeout:
                        // liberar cedo = tela verde. So loga e espera
                        // a recuperacao (borda ao vivo inclusive).
                        preparingSince = System.currentTimeMillis();
                        DiagLog.log("Playback LEGADO aguardando "
                                + "recuperacao: decodificados "
                                + legacyDecoded + "/"
                                + legacyRecoveryFrames
                                + " (overlay mantido, sem timeout).");
                    } else {
                    preparing = false;
                    renderFromUs = Long.MIN_VALUE;
                    postPreparing(false);
                    DiagLog.log("Playback overlay liberado por timeout "
                            + "(8s sem quadro exibivel; alimentados="
                            + totalFed + " decodificados=" + totalDecoded
                            + " silencio=" + silentFed + "/"
                            + silentDecoded + ")");
                    }
                }
                if (paused) {
                    pacing.reset();
                    sleepQuiet(40);
                    continue;
                }
                if (!inputDone && index >= info.samples.size() && followGrow) {
                    // Borda ao vivo do segmento aberto: espera o
                    // proximo fragmento fechar (~2s) e relê. Se o
                    // .part sumiu, o segmento fechou: tenta o .mp4
                    // irmao; se ja publicou e apagou o local,
                    // encerra e a tela avanca pela lista nova.
                    sleepQuiet(400);
                    File src = file;
                    if (!src.exists()) {
                        String n = file.getName();
                        File closed = n.endsWith(".part")
                                ? new File(file.getParentFile(),
                                        n.substring(0, n.length() - 5))
                                : null;
                        if (closed != null && closed.exists()) src = closed;
                        else followGrow = false;
                    }
                    if (followGrow) {
                        try {
                            byte[] grown = Fmp4.readAll(src);
                            Fmp4.Info gi = Fmp4.parse(grown);
                            if (gi.playable()
                                    && gi.samples.size() > info.samples.size()) {
                                Fmp4.fixBrokenTiming(gi);
                                if (!gi.hevc) normalizeIndexTiming(gi);
                                int prevAudioCount = info.audioSamples == null
                                        ? 0 : info.audioSamples.size();
                                data = grown;
                                info = gi;
                                appendGrownAudio(info, data,
                                        prevAudioCount, ptsOffsetUs);
                                durationUs = info.durationUs;
                                // v0.40: IDR recalculado no segmento
                                // que cresceu (a decisao inicial era
                                // sobre os primeiros fragmentos).
                                idrPts = Fmp4.trueKeyframePts(data, info);
                                noIdr = !info.hevc && idrPts.isEmpty();
                                legacy = !info.hevc
                                        && (legacyManual || noIdr);
                                DiagLog.log("Playback gravando agora: "
                                        + info.fragments + " fragmentos, dur="
                                        + (durationUs / 1000000) + "s");
                            } else if (!file.exists()
                                    && src.getName().endsWith(".mp4")) {
                                followGrow = false; // fechado e ja lido inteiro
                            }
                        } catch (Exception e) {
                            DiagLog.log("Playback reler segmento aberto: " + e);
                        }
                    }
                }
                // Emenda gapless: faltando ~15s, pre-carrega e
                // parseia o proximo em thread separada (o host
                // pode baixar aqui); a virada so troca data/info
                // e segue alimentando o mesmo codec.
                if (nextProvider != null && !followGrow && !inputDone
                        && !prefetchDone && !prefetching
                        && index >= info.samples.size() - 225) {
                    prefetching = true;
                    final Fmp4.Info curInfo = info;
                    final File curFile = file;
                    Thread pf = new Thread(new Runnable() {
                        @Override public void run() {
                            try {
                                Next nx = nextProvider.nextAfter(curFile);
                                if (nx == null || nx.file == null) return;
                                byte[] d = readNextBytes(nx);
                                if (d == null) return;
                                Fmp4.Info ni = Fmp4.parse(d);
                                if (!ni.playable()) return;
                                Fmp4.fixBrokenTiming(ni);
                                dejitterSamples(ni, nx.file.getName());
                                if (!ni.hevc) normalizeIndexTiming(ni);
                                if (ni.hevc != curInfo.hevc
                                        || ni.width != curInfo.width
                                        || ni.height != curInfo.height) {
                                    DiagLog.log("Playback emenda recusada: "
                                            + "formato difere ("
                                            + ni.width + "x" + ni.height
                                            + " hevc=" + ni.hevc + ")");
                                    return;
                                }
                                PreparedNext pn = new PreparedNext();
                                pn.next = nx; pn.data = d; pn.info = ni;
                                preparedNext = pn;
                                DiagLog.log("Playback emenda pronta: "
                                        + nx.file.getName());
                            } catch (Exception e) {
                                DiagLog.log("Playback emenda prefetch "
                                        + "falhou (fallback EOS): " + e);
                            } finally {
                                prefetching = false;
                                prefetchDone = true;
                            }
                        }
                    }, "nvcat-splice-prefetch");
                    pf.setPriority(Thread.MIN_PRIORITY + 1);
                    pf.start();
                }
                // Feed-ahead igual ao caminho extractor (ver la):
                // decoder trabalha durante o sleep de ritmo.
                for (int fed = 0; fed < 4 && !inputDone
                        && !(followGrow
                                && index >= info.samples.size());
                        fed++) {
                    int inIdx = codec.dequeueInputBuffer(
                            fed == 0 ? 10000 : 0);
                    if (inIdx < 0) break;
                    if (inIdx >= 0) {
                        if (index >= info.samples.size()
                                && prerollIdx >= preroll.size()) {
                            PreparedNext pn = preparedNext;
                            if (pn != null && !stopFlag) {
                                // EMENDA: mesmo codec, sem EOS.
                                long prevDur = info.durationUs;
                                long gapUs = 0;
                                if (pn.next.startWallMs > 0
                                        && curStartWallMs > 0) {
                                    gapUs = (pn.next.startWallMs
                                            - curStartWallMs) * 1000
                                            - prevDur;
                                    if (gapUs < 0) gapUs = 0;
                                    if (gapUs > 2000000)
                                        gapUs = 2000000;
                                }
                                ptsOffsetUs += prevDur + gapUs;
                                data = pn.data;
                                info = pn.info;
                                file = pn.next.file;
                                uri = pn.next.uri;
                                curStartWallMs = pn.next.startWallMs;
                                durationUs = info.durationUs;
                                index = 0;
                                preparedNext = null;
                                prefetchDone = false;
                                cfg = HevcConfig.configFromAnnexB(
                                        info.csd, info.hevc);
                                idrPts = Fmp4.trueKeyframePts(data, info);
                                noIdr = !info.hevc && idrPts.isEmpty();
                                legacy = !info.hevc
                                        && (legacyManual || noIdr);
                                if (legacy) legacyNeedConfig = true;
                                appendAudio(info, data, ptsOffsetUs);
                                DiagLog.log("Playback emenda gapless -> "
                                        + file.getName() + " offset="
                                        + (ptsOffsetUs / 1000000)
                                        + "s gap=" + (gapUs / 1000)
                                        + "ms (mesmo decoder)");
                                final Next nx = pn.next;
                                ui.post(new Runnable() {
                                    @Override public void run() {
                                        if (nextProvider != null)
                                            nextProvider.onSpliced(nx);
                                    }
                                });
                                // ja alimenta o 1o quadro do novo
                                // segmento neste mesmo buffer
                                Fmp4.Sample first =
                                        info.samples.get(0);
                                byte[] ff = Fmp4.sampleToAnnexB(
                                        data, first, info.hevc);
                                if (first.key || legacy)
                                    ff = cfg.keyFrameWithConfig(
                                            ff, info.hevc);
                                ByteBuffer fb =
                                        codec.getInputBuffer(inIdx);
                                fb.clear(); fb.put(ff);
                                totalFed++;
                                codec.queueInputBuffer(inIdx, 0,
                                        ff.length,
                                        first.ptsUs + ptsOffsetUs,
                                        first.key ? MediaCodec
                                                .BUFFER_FLAG_KEY_FRAME
                                                : 0);
                                index = 1;
                                break;
                            }
                            codec.queueInputBuffer(inIdx, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else if (prerollIdx < preroll.size()) {
                            silentFed++;
                            totalFed++;
                            PreFrame pf = preroll.get(prerollIdx++);
                            boolean injectCfg = prerollIdx == 1
                                    || (legacy && legacyNeedConfig);
                            if (injectCfg) legacyNeedConfig = false;
                            byte[] pfBytes = injectCfg
                                    ? cfg.keyFrameWithConfig(pf.annexB,
                                            info.hevc)
                                    : pf.annexB;
                            ByteBuffer buf = codec.getInputBuffer(inIdx);
                            buf.clear();
                            buf.put(pfBytes);
                            codec.queueInputBuffer(inIdx, 0,
                                    pfBytes.length, pf.ptsUs + ptsOffsetUs, 0);
                        } else {
                            Fmp4.Sample sm = info.samples.get(index);
                            byte[] frame = Fmp4.sampleToAnnexB(data, sm, info.hevc);
                            if (sm.key || (legacy && legacyNeedConfig)) {
                                // Legado: SPS/PPS (SDP+csd) injetados
                                // no primeiro quadro alimentado, mesmo
                                // sem pre-roll e sem IDR.
                                frame = cfg.keyFrameWithConfig(frame, info.hevc);
                                legacyNeedConfig = false;
                            }
                            ByteBuffer buf = codec.getInputBuffer(inIdx);
                            buf.clear();
                            buf.put(frame);
                            totalFed++;
                            codec.queueInputBuffer(inIdx, 0, frame.length,
                                    sm.ptsUs + ptsOffsetUs, sm.key
                                            ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0);
                            index++;
                        }
                    }
                }
                int outIdx = codec.dequeueOutputBuffer(outInfo, 10000);
                if (inputDone && outIdx < 0
                        && System.currentTimeMillis() - lastOutputMs > 2000) {
                    DiagLog.log("Playback fim fragmentado por drenagem em "
                            + file.getName());
                    outputDone = true;
                }
                if (outIdx >= 0) {
                    lastOutputMs = System.currentTimeMillis();
                    if ((outInfo.flags
                            & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true;
                    } else if (outInfo.presentationTimeUs < renderFromUs
                            || (legacy && preparing
                                    && legacyDecoded + 1
                                            < legacyRecoveryFrames)) {
                        // Pre-roll / recuperacao legada: decodifica
                        // sem exibir. Legado so exibe quadro >= alvo
                        // DEPOIS da meta de recuperacao completa --
                        // nunca quadro verde/corrompido.
                        silentDecoded++;
                        totalDecoded++;
                        if (legacy && preparing) legacyDecoded++;
                        codec.releaseOutputBuffer(outIdx, false);
                        continue;
                    } else {
                        if (legacy && preparing) legacyDecoded++;
                        totalDecoded++;
                        if (preparing) {
                            preparing = false;
                            renderFromUs = Long.MIN_VALUE;
                            postPreparing(false);
                            DiagLog.log("Playback imagem preparada em "
                                    + ((outInfo.presentationTimeUs
                                            - ptsOffsetUs)
                                            / 1000000) + "s (silencio: "
                                    + silentFed + " alimentados, "
                                    + silentDecoded + " decodificados; total "
                                    + totalFed + " alimentados, "
                                    + totalDecoded + " decodificados)");
                        }
                        // ritmo com rebase anti-rajada (ver Pacing);
                        // pre-roll/legado nao passa aqui (release
                        // sem exibir acima), so quadro exibido.
                        // positionUs so apos o sleep, colado no
                        // render (ver caminho extractor).
                        pacing.onFrame(outInfo.presentationTimeUs);
                        if (seekToUs < 0)
                            positionUs = outInfo.presentationTimeUs;
                        firstFrameShown = true;
                    }
                    codec.releaseOutputBuffer(outIdx, true);
                }
            }
            playing = false;
            if (!stopFlag) {
                ui.post(new Runnable() {
                    @Override public void run() { listener.onCompletion(); }
                });
            }
        } catch (Exception e) {
            playing = false;
            DiagLog.log("Playback fragmentado erro em " + file.getName()
                    + ": " + e);
            if (!stopFlag) postError("Não consegui reproduzir este segmento. "
                    + "Ele pode estar incompleto; tente o próximo.");
        } finally {
            pacing.logSummary("fragmentado");
            try { if (codec != null) { codec.stop(); codec.release(); } }
            catch (Exception ignored) {}
        }
    }

    // Dejitter de PTS (segmentos ja gravados): o PTS no arquivo
    // e a CHEGADA de parede do quadro no gravador, nao a captura
    // na camera. Wi-Fi/TCP entrega em rajada e o gravador
    // bloqueia em fsync/upload: nos registros de 15/12, 65-90%
    // dos quadros tinham delta fora de [33,100]ms (nominal
    // 66ms) -- reproduzir fiel a isso e rajada de quadros
    // seguida de congelamento, os "gargalos rapidos". O audio
    // nao sofre: a timeline dele e contagem de amostras
    // (dejitterizada na origem). Aqui o video ganha o mesmo
    // tratamento em memoria, sem tocar no arquivo: PLL suave
    // (previsto = anterior + nominal; corrige 20% do erro p/
    // o PTS original). Simulado com jitter de rajada: desvio
    // dos deltas cai de ~51ms p/ ~10ms, offset maximo contra a
    // parede ~130ms transitorio (audio segue o relogio do
    // pacing, entao o offset A/V varia dentro disso e volta).
    // Buraco real (>500ms e >4x nominal: camera caiu) NAO e
    // suavizado -- reancora no PTS original, congelamento
    // fiel. Segmento novo do gravador ja nasce dejitterizado
    // (delta RTP); aqui o erro e ~0 e nada muda.
    private void dejitterSamples(Fmp4.Info info, String name) {
        int n = info.samples.size();
        if (n < 30 || info.durationUs <= 0) return;
        long nominal = info.durationUs / n;
        if (nominal < 20000 || nominal > 200000) return;
        int anomaliasAntes = 0, anomaliasDepois = 0;
        long maxOffsetUs = 0;
        long prevOrig = info.samples.get(0).ptsUs;
        long prevSmooth = prevOrig;
        for (int i = 1; i < n; i++) {
            Fmp4.Sample sm = info.samples.get(i);
            long orig = sm.ptsUs;
            long delta = orig - prevOrig;
            if (delta < 33000 || delta > 100000) anomaliasAntes++;
            long smooth;
            if (delta > 500000 && delta > nominal * 4) {
                smooth = orig; // buraco real: reancora
            } else {
                long predicted = prevSmooth + nominal;
                smooth = predicted + (orig - predicted) / 5;
                if (smooth <= prevSmooth) smooth = prevSmooth + 1000;
            }
            long sDelta = smooth - prevSmooth;
            if (sDelta < 33000 || sDelta > 100000) anomaliasDepois++;
            long off = Math.abs(smooth - orig);
            if (off > maxOffsetUs) maxOffsetUs = off;
            sm.ptsUs = smooth;
            prevOrig = orig;
            prevSmooth = smooth;
        }
        info.durationUs = prevSmooth + nominal;
        DiagLog.log("Playback dejitter PTS " + name
                + ": nominal=" + (nominal / 1000) + "ms anomalias "
                + anomaliasAntes + "->" + anomaliasDepois + "/" + n
                + " offsetMax=" + (maxOffsetUs / 1000) + "ms");
    }

    // Anti-tranco seguro: ritmo ancorado em (PTS, relogio). Se o
    // decoder atrasar mais de 250ms (engasgo, PTS saltando), a
    // ancora REBASEIA no quadro atual em vez de liberar os
    // seguintes em rajada para "recuperar" o relogio -- era a
    // rajada que virava tranco visivel. Sem feed-ahead e sem
    // releaseOutputBuffer com timestamp (risco no MTK): so o
    // sleep de ritmo muda. Estatisticas agregadas (sem log por
    // quadro) saem numa linha ao fim do segmento.
    private class Pacing {
        private long basePts = -1;
        private long baseWallNs = 0;
        int frames = 0;
        int rebases = 0;
        long maxLateMs = 0;
        long maxWaitMs = 0;
        long firstPtsUs = -1;
        long lastPtsUs = -1;
        private long prevPtsUs = -1;
        private float lastSpeed = 1f;
        int ptsBackwards = 0;
        int ptsBigGaps = 0;
        long maxPtsDeltaMs = 0;
        int deltaCurto = 0;   // <33ms: rajada
        int deltaNormal = 0;  // 33..100ms
        int deltaLongo = 0;   // >100ms: congelamento

        // Pausa/busca: so reancora no proximo quadro; as
        // estatisticas do segmento inteiro sao mantidas. O
        // relogio do audio invalida junto (mudo ate reancorar).
        void reset() {
            basePts = -1;
            synchronized (clockLock) { clockBasePtsUs = -1; }
        }

        // Ancora (primeiro quadro/rebase/velocidade): este quadro
        // e exibido logo em seguida, sem sleep, entao o relogio
        // do audio e positionUs nascem nele.
        private void anchor(long ptsUs) {
            basePts = ptsUs;
            baseWallNs = System.nanoTime();
            lastSpeed = speed;
            positionUs = ptsUs;
            synchronized (clockLock) {
                clockBaseWallNs = baseWallNs;
                clockBasePtsUs = ptsUs;
            }
        }

        void onFrame(long ptsUs) {
            frames++;
            lastPtsUs = ptsUs;
            if (firstPtsUs < 0) firstPtsUs = ptsUs;
            if (prevPtsUs >= 0) {
                long deltaMs = (ptsUs - prevPtsUs) / 1000;
                if (deltaMs <= 0) ptsBackwards++;
                else {
                    if (deltaMs > maxPtsDeltaMs) maxPtsDeltaMs = deltaMs;
                    if (deltaMs > 500) ptsBigGaps++;
                    if (deltaMs < 33) deltaCurto++;
                    else if (deltaMs > 100) deltaLongo++;
                    else deltaNormal++;
                }
            }
            prevPtsUs = ptsUs;
            if (basePts < 0 || speed != lastSpeed) {
                // Velocidade mudou: reancora aqui. Sem isso o
                // waitMs reescalava o trecho inteiro ja tocado
                // (sleep gigante ao voltar para 1x, ou rajada
                // rebaseada) e o relogio do audio saltava junto.
                anchor(ptsUs);
                return;
            }
            long wait = waitMs(ptsUs);
            if (wait < -250) {
                // Atraso >250ms: rebaseia e segue daqui, sem
                // tentar alcancar o relogio em rajada.
                rebases++;
                if (-wait > maxLateMs) maxLateMs = -wait;
                anchor(ptsUs);
                return;
            }
            if (wait < 0 && -wait > maxLateMs) maxLateMs = -wait;
            if (wait > maxWaitMs) maxWaitMs = wait;
            // parkNanos acorda muito mais perto do alvo que
            // Thread.sleep (que estoura varios ms sob carga e
            // fazia o quadro cair no vsync seguinte: 3 ou 5
            // vsyncs em vez de 4 a 15fps/60Hz = judder). Acorda
            // ~1ms antes e reavalia; nunca dorme o trecho todo
            // de uma vez p/ pausa/busca responderem na hora.
            while (wait > 1 && !stopFlag && !paused && seekToUs < 0) {
                long parkMs = Math.min(wait - 1, 30);
                java.util.concurrent.locks.LockSupport.parkNanos(
                        parkMs * 1000000L);
                if (Thread.interrupted()) break;
                wait = waitMs(ptsUs);
            }
            if (paused || seekToUs >= 0) reset();
        }

        private long waitMs(long ptsUs) {
            long shouldMs = (long) ((ptsUs - basePts) / 1000.0 / speed);
            long elapsedMs = (System.nanoTime() - baseWallNs) / 1000000;
            return shouldMs - elapsedMs;
        }

        void logSummary(String where) {
            if (frames == 0) return;
            DiagLog.log("Playback pacing " + where + " "
                    + file.getName() + ": quadros=" + frames
                    + " rebases=" + rebases
                    + " atrasoMax=" + maxLateMs + "ms"
                    + " esperaMax=" + maxWaitMs + "ms"
                    + " PTS=" + (firstPtsUs / 1000) + ".."
                    + (lastPtsUs / 1000) + "ms"
                    + " deltaMax=" + maxPtsDeltaMs + "ms"
                    + " gaps>500ms=" + ptsBigGaps
                    + " naoMonotonicos=" + ptsBackwards
                    + " deltas<33/33-100/>100ms=" + deltaCurto
                    + "/" + deltaNormal + "/" + deltaLongo);
        }
    }

    private static void sleepQuiet(long ms) {
        try { Thread.sleep(ms); } catch (Exception ignored) {}
    }
}
