package com.christian.nvcat;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaFormat;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

// v0.85: audio da camera (RTSP). Codecs aceitos: G.711 A-law
// (PCMA) / mu-law (PCMU) -- o comum nas Yoosee -- e AAC
// (MPEG4-GENERIC). G.711 e decodificado para PCM, tocado ao vivo
// (se nao mutado) e re-codificado para AAC para entrar no MP4
// fragmentado; AAC da camera entra cru no MP4 e e decodificado
// so para o ao vivo. Qualquer falha aqui NUNCA derruba o video:
// o chamador registra e segue sem audio.
public class AudioPipe {
    public interface AacSink {
        void onAac(byte[] frame, long nanoTime);
    }

    public static final int CODEC_NONE = 0;
    public static final int CODEC_PCMA = 1;
    public static final int CODEC_PCMU = 2;
    public static final int CODEC_AAC = 3;

    private final int codec;
    public final int sampleRate;
    public final int channels;
    public final byte[] asc;
    private final AacSink sink;
    private volatile boolean muted = true;
    private AudioTrack track;
    private MediaCodec encoder; // G.711 -> AAC
    private MediaCodec decoder; // AAC -> PCM (ao vivo)
    private boolean encoderFailed = false;
    private boolean decoderFailed = false;
    private long pcmSamplesFed = 0;
    // Acumulador PCM: encoder AAC so recebe quadros exatos de
    // 1024 amostras. Campo 15/12: segmento 63s tinha 1174
    // amostras AAC (esperado 984) = encoder emitindo quadro por
    // pedaco de pacote RTP, nao por 1024 amostras; cada quadro
    // decodifica 64ms mas o PTS avancava ~53ms, fila do player
    // crescia e o sync pipocava. Acumular resolve na origem.
    private byte[] pcmAcc = null;
    private int pcmAccLen = 0;
    private boolean firstPacketLogged = false;
    private long firstPcmNano = 0;
    private long nextPcmNano = 0; // legado
    private long lastRtpTs = -1;
    private int lastPayloadSamples = 0;
    private long lastPacketNano = 0;
    // Calibracao do relogio RTP de audio: campo 15/12, cameras
    // normais (payload 512 amostras) avancam o timestamp ~1,19x
    // mais rapido que as amostras entregues (delta 640/960 por
    // pacote de 512). Tratar delta-payload como buraco injetava
    // 11-14s de silencio por minuto, excesso 1,19x de quadros
    // AAC e anti-drift ~45/min. A teimosa (payload 320) tem
    // relogio certo (razao ~1,00). Logo o timestamp NAO esta em
    // unidades de amostra nessas cameras: mede-se a razao
    // delta/payload em janela e so o que passar dela e buraco.
    private double rtpClockRatio = 1.0;
    private long calibDeltaSum = 0;
    private long calibPayloadSum = 0;
    private boolean calibDone = false;
    private long silenceFilledSamples = 0;
    private long silenceEvents = 0;
    // Anti-drift simetrico: correcoes aplicadas e, p/ o lado
    // atrasado, desde quando o atraso passa do limiar (guarda
    // anti-stall: atraso que some na rajada de recuperacao nao
    // e corrigido, so o que persiste).
    private long driftCorrections = 0;
    private long driftCorrectedMs = 0;
    private long lagSinceNano = 0;
    private long lagStartTimelineNano = 0;
    public long packets = 0;
    public long aacFrames = 0;

    public long silenceFilledSamples() { return silenceFilledSamples; }
    public long silenceEvents() { return silenceEvents; }
    public long driftCorrections() { return driftCorrections; }
    public long driftCorrectedMs() { return driftCorrectedMs; }

    public AudioPipe(int codec, int sampleRate, int channels,
                     byte[] asc, AacSink sink) {
        this.codec = codec;
        this.sampleRate = sampleRate > 0 ? sampleRate : 8000;
        this.channels = channels > 0 ? channels : 1;
        this.asc = asc != null ? asc : ascFor(this.sampleRate, this.channels);
        this.sink = sink;
    }

    public String codecName() {
        switch (codec) {
            case CODEC_PCMA: return "G.711 A-law (PCMA)";
            case CODEC_PCMU: return "G.711 mu-law (PCMU)";
            case CODEC_AAC: return "AAC";
            default: return "nenhum";
        }
    }

    public void setMuted(boolean m) {
        muted = m;
        if (m) releaseTrack();
    }
    public boolean isMuted() { return muted; }

    public synchronized void release() {
        releaseTrack();
        try { if (encoder != null) { encoder.stop(); encoder.release(); } }
        catch (Exception ignored) {}
        try { if (decoder != null) { decoder.stop(); decoder.release(); } }
        catch (Exception ignored) {}
        encoder = null;
        decoder = null;
    }

    private void releaseTrack() {
        try {
            if (track != null) {
                track.pause();
                track.flush();
                track.stop();
                track.release();
            }
        } catch (Exception ignored) {}
        track = null;
    }

    // Payload RTP de audio (sem cabecalho RTP).
    public synchronized void process(byte[] data, int offset, int len) { process(data, offset, len, -1); }
    public synchronized void process(byte[] data, int offset, int len, long rtpTs) {
        if (len <= 0 || codec == CODEC_NONE) return;
        packets++;
        try {
            if (codec == CODEC_PCMA || codec == CODEC_PCMU) {
                byte[] pcm = new byte[len * 2];
                for (int i = 0; i < len; i++) {
                    int v = codec == CODEC_PCMA
                            ? alawToPcm(data[offset + i] & 0xFF)
                            : mulawToPcm(data[offset + i] & 0xFF);
                    pcm[i * 2] = (byte) (v & 0xFF);
                    pcm[i * 2 + 1] = (byte) ((v >> 8) & 0xFF);
                }
                if (!firstPacketLogged) { firstPacketLogged = true;
                    DiagLog.log("Audio: 1o pacote PCMA payload=" + len
                            + " amostras rate=" + sampleRate + "Hz."); }
                if (!muted) playPcm(pcm);
                long agora = System.nanoTime();
                // TCP interleaved nao perde pacote: gap de chegada
                // e jitter, nao buraco de amostras. Preencher com
                // silencio somava atraso permanente a cada stall
                // (catraca v1.21). Timeline = contagem de amostras.
                // Buraco CONFIRMADO pelo timestamp RTP (camera
                // descartou amostras no stall): preenche silencio
                // exato. Jitter de chegada nao preenche (catraca).
                // Mas o relogio RTP dessas cameras anda ~1,19x
                // mais rapido que as amostras (ver calibracao
                // acima): o esperado por pacote e
                // payload*razao, nao payload. E so preenche
                // buraco grande (>64ms alem do esperado) e
                // corroborado pela parede: se os pacotes estao
                // chegando no ritmo normal, salto de timestamp
                // e relogio da camera, nao amostra descartada.
                int missing = 0;
                if (rtpTs >= 0 && lastRtpTs >= 0 && encoder != null) {
                    int delta = (int) (rtpTs - lastRtpTs);
                    if (delta > 0 && delta <= lastPayloadSamples * 4) {
                        calibDeltaSum += delta;
                        calibPayloadSum += lastPayloadSamples;
                        if (calibPayloadSum >= sampleRate * 5L) {
                            double r = (double) calibDeltaSum
                                    / calibPayloadSum;
                            if (r < 0.5) r = 0.5;
                            if (r > 2.0) r = 2.0;
                            double nova = calibDone
                                    ? (rtpClockRatio + r) / 2.0 : r;
                            if (!calibDone
                                    || Math.abs(nova - rtpClockRatio) > 0.02)
                                DiagLog.log("Audio: relogio RTP calibrado"
                                        + " razao=" + String.format(
                                                java.util.Locale.US,
                                                "%.3f", nova)
                                        + " (timestamp por amostra).");
                            rtpClockRatio = nova;
                            calibDone = true;
                            calibDeltaSum = 0;
                            calibPayloadSum = 0;
                        }
                    }
                    int m = (int) Math.round(delta
                            - lastPayloadSamples * rtpClockRatio);
                    if (m > 1024 && m <= sampleRate * 2
                            && lastPacketNano != 0) {
                        long chegadaAmostras = (agora - lastPacketNano)
                                * sampleRate / 1000000000L;
                        long teto = chegadaAmostras - lastPayloadSamples
                                + sampleRate / 4L;
                        if (teto > 1024)
                            missing = (int) Math.min(m, teto);
                    }
                }
                if (rtpTs >= 0) { lastRtpTs = rtpTs; lastPayloadSamples = len; }
                lastPacketNano = agora;
                // Ancora da timeline de amostras: chegada do
                // PRIMEIRO pacote menos a duracao dele (e do
                // silencio que o precede). Antes ancorava na
                // criacao do encoder AAC -- tempo de criacao do
                // codec + duracao do pacote viravam audio
                // adiantado permanente ate o anti-drift cortar.
                if (firstPcmNano == 0 && !encoderFailed) {
                    firstPcmNano = agora - (long) (missing + len)
                            * 1000000000L / sampleRate;
                }
                // Sem injecao de silencio por buraco (18/12/2026):
                // em TCP interleaved o stall represa e entrega em
                // rajada; silencio + audio real duplicava o
                // intervalo (segmento com 1206 amostras em 45s).
                // O anti-drift cuida do deslocamento.
                if (false && missing > 0) {
                    encodePcm(new byte[missing * channels * 2]);
                    silenceFilledSamples += missing;
                    silenceEvents++;
                    if (silenceFilledSamples % (sampleRate / 2) < missing)
                        DiagLog.log("Audio: silencio RTP +" + missing
                                + " amostras (total " + silenceFilledSamples + ").");
                }
                if (firstPcmNano != 0) {
                    long timelineNano = firstPcmNano
                            + pcmSamplesFed * 1000000000L / sampleRate;
                    if (timelineNano > agora + 250000000L) {
                        // Adiantado: impossivel p/ audio capturado
                        // (relogio da camera rapido, silencio a
                        // mais ou ancora errada): puxa p/ a parede
                        // na hora, como antes.
                        long shift = timelineNano - agora;
                        firstPcmNano -= shift;
                        driftCorrections++;
                        driftCorrectedMs -= shift / 1000000L;
                        lagSinceNano = 0;
                    } else if (timelineNano < agora - 400000000L) {
                        // Atrasado (antes: sem correcao nenhuma --
                        // relogio de audio lento da camera ou
                        // amostras descartadas sem gap RTP viravam
                        // atraso crescente, audio cada vez mais
                        // atrasado). Mas atraso logo apos stall e
                        // so rede: os pacotes represados chegam em
                        // rajada e a contagem alcanca a parede
                        // sozinha; corrigir ai seria a catraca
                        // v1.21 ao contrario. So corrige atraso
                        // que PERSISTE >3s de parede (relogio
                        // lento/descarte real), empurrando a
                        // timeline p/ parede-250ms de uma vez; o
                        // Writer transforma o salto em duracao
                        // longa do quadro anterior (silencio no
                        // lugar), sem deslocar o resto.
                        if (lagSinceNano == 0) {
                            lagSinceNano = agora;
                            lagStartTimelineNano = timelineNano;
                        } else if (agora - lagSinceNano > 3000000000L
                                && timelineNano - lagStartTimelineNano
                                        > (agora - lagSinceNano) * 6 / 5) {
                            // Timeline avancando >20% mais rapido
                            // que a parede = rajada de recuperacao
                            // ainda alcancando; reavalia depois em
                            // vez de corrigir no meio dela.
                            lagSinceNano = agora;
                            lagStartTimelineNano = timelineNano;
                        } else if (agora - lagSinceNano > 3000000000L) {
                            long shift = (agora - 250000000L)
                                    - timelineNano;
                            firstPcmNano += shift;
                            driftCorrections++;
                            driftCorrectedMs += shift / 1000000L;
                            lagSinceNano = 0;
                            DiagLog.log("Audio: anti-drift empurrou "
                                    + "timeline +" + (shift / 1000000L)
                                    + "ms (atraso persistente, total "
                                    + driftCorrectedMs + "ms em "
                                    + driftCorrections + " correcoes).");
                        }
                    } else {
                        lagSinceNano = 0;
                    }
                }
                encodePcm(pcm);
            } else if (codec == CODEC_AAC) {
                List<byte[]> aus = parseAacAus(data, offset, len);
                long now = System.nanoTime();
                // Varios AU num pacote: espaça pela duracao do
                // quadro (1024 amostras) p/ tras a partir da
                // chegada, em vez de todos com o mesmo relogio.
                long frameNano = 1024L * 1000000000L / sampleRate;
                for (int i = 0; i < aus.size(); i++) {
                    aacFrames++;
                    long nano = now - (aus.size() - 1 - i) * frameNano;
                    if (sink != null) sink.onAac(aus.get(i), nano);
                    if (!muted) decodeAac(aus.get(i));
                }
            }
        } catch (Exception e) {
            DiagLog.log("Audio: erro processando pacote " + codecName()
                    + ": " + e);
        }
    }

    // RFC 3640 AAC-hbr: 2 bytes de tamanho dos AU-headers (bits),
    // depois headers (13 bits tamanho + 3 bits indice), depois AUs.
    static List<byte[]> parseAacAus(byte[] d, int off, int len) {
        List<byte[]> out = new ArrayList<byte[]>();
        if (len < 4) return out;
        int headerBits = ((d[off] & 0xFF) << 8) | (d[off + 1] & 0xFF);
        int headerBytes = (headerBits + 7) / 8;
        int auCount = headerBits / 16;
        if (auCount <= 0 || 2 + headerBytes > len) {
            // Sem AU-headers validos: trata o payload como um AU cru
            // (algumas cameras baratas mandam assim).
            byte[] au = new byte[len];
            System.arraycopy(d, off, au, 0, len);
            out.add(au);
            return out;
        }
        int[] sizes = new int[auCount];
        for (int i = 0; i < auCount; i++) {
            int bitPos = i * 16;
            int bytePos = off + 2 + bitPos / 8;
            int v = ((d[bytePos] & 0xFF) << 8)
                    | (bytePos + 1 < off + len ? d[bytePos + 1] & 0xFF : 0);
            sizes[i] = (v >> 3) & 0x1FFF;
        }
        int p = off + 2 + headerBytes;
        int end = off + len;
        for (int i = 0; i < auCount; i++) {
            int n = sizes[i];
            if (n <= 0 || p + n > end) break;
            byte[] au = new byte[n];
            System.arraycopy(d, p, au, 0, n);
            out.add(au);
            p += n;
        }
        return out;
    }

    private void playPcm(byte[] pcm) {
        try {
            if (track == null) {
                int chMask = channels > 1
                        ? AudioFormat.CHANNEL_OUT_STEREO
                        : AudioFormat.CHANNEL_OUT_MONO;
                int minBuf = AudioTrack.getMinBufferSize(sampleRate, chMask,
                        AudioFormat.ENCODING_PCM_16BIT);
                int bufSize = Math.max(minBuf, sampleRate); // ~0,5s
                track = new AudioTrack(
                        new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build(),
                        new AudioFormat.Builder()
                                .setSampleRate(sampleRate)
                                .setChannelMask(chMask)
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .build(),
                        bufSize, AudioTrack.MODE_STREAM,
                        AudioManager.AUDIO_SESSION_ID_GENERATE);
                track.play();
                DiagLog.log("Audio ao vivo: AudioTrack " + sampleRate
                        + "Hz x" + channels + " tocando.");
            }
            // Nao bloqueante: audio atrasado e descartado, nunca
            // segura o loop de video.
            track.write(pcm, 0, pcm.length, AudioTrack.WRITE_NON_BLOCKING);
        } catch (Exception e) {
            DiagLog.log("Audio ao vivo falhou: " + e);
            releaseTrack();
        }
    }

    private void encodePcm(byte[] pcm) {
        if (encoderFailed) return;
        try {
            if (encoder == null) {
                MediaFormat fmt = MediaFormat.createAudioFormat(
                        MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels);
                fmt.setInteger(MediaFormat.KEY_AAC_PROFILE,
                        android.media.MediaCodecInfo.CodecProfileLevel.AACObjectLC);
                fmt.setInteger(MediaFormat.KEY_BIT_RATE, 64000); // 32k deformava silencio (ruido de fita, 18/12/2026)
                fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384);
                encoder = MediaCodec.createEncoderByType(
                        MediaFormat.MIMETYPE_AUDIO_AAC);
                encoder.configure(fmt, null, null,
                        MediaCodec.CONFIGURE_FLAG_ENCODE);
                encoder.start();
                // Ancora ja posta na chegada do 1o pacote
                // (process); so poe aqui se algum caminho chamou
                // encodePcm sem passar por la.
                if (firstPcmNano == 0) firstPcmNano = System.nanoTime();
                DiagLog.log("Audio: codificador AAC " + sampleRate
                        + "Hz x" + channels + " para gravacao.");
            }
            // Acumula ate 1024 amostras/canal e so entao alimenta
            // o encoder: quadro AAC = 1024 amostras sempre, PTS
            // por contagem exata.
            int frameBytes = 1024 * channels * 2;
            if (pcmAcc == null) pcmAcc = new byte[frameBytes];
            int off = 0;
            while (off < pcm.length) {
                int n = Math.min(frameBytes - pcmAccLen,
                        pcm.length - off);
                System.arraycopy(pcm, off, pcmAcc, pcmAccLen, n);
                pcmAccLen += n;
                off += n;
                if (pcmAccLen < frameBytes) break;
                int idx = encoder.dequeueInputBuffer(10000);
                if (idx < 0) { drainEncoder(); idx = encoder.dequeueInputBuffer(10000); }
                if (idx >= 0) {
                    ByteBuffer buf = encoder.getInputBuffer(idx);
                    buf.clear();
                    buf.put(pcmAcc, 0, frameBytes);
                    long ptsUs = pcmSamplesFed * 1000000L / sampleRate;
                    pcmSamplesFed += 1024;
                    encoder.queueInputBuffer(idx, 0, frameBytes, ptsUs, 0);
                }
                pcmAccLen = 0;
                drainEncoder();
            }
            drainEncoder();
        } catch (Exception e) {
            encoderFailed = true;
            DiagLog.log("Audio: codificador AAC falhou (grava sem "
                    + "audio, ao vivo continua): " + e);
            try { if (encoder != null) { encoder.stop(); encoder.release(); } }
            catch (Exception ignored) {}
            encoder = null;
        }
    }

    private void drainEncoder() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (true) {
            int idx = encoder.dequeueOutputBuffer(info, 0);
            if (idx < 0) break;
            if (info.size > 0
                    && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                ByteBuffer buf = encoder.getOutputBuffer(idx);
                byte[] frame = new byte[info.size];
                buf.position(info.offset);
                buf.get(frame);
                aacFrames++;
                long nano = firstPcmNano + info.presentationTimeUs * 1000L;
                if (sink != null) sink.onAac(frame, nano);
            }
            encoder.releaseOutputBuffer(idx, false);
        }
    }

    private void decodeAac(byte[] au) {
        if (decoderFailed) return;
        try {
            if (decoder == null) {
                MediaFormat fmt = MediaFormat.createAudioFormat(
                        MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels);
                fmt.setByteBuffer("csd-0", ByteBuffer.wrap(asc));
                decoder = MediaCodec.createDecoderByType(
                        MediaFormat.MIMETYPE_AUDIO_AAC);
                decoder.configure(fmt, null, null, 0);
                decoder.start();
            }
            int idx = decoder.dequeueInputBuffer(0);
            if (idx >= 0) {
                ByteBuffer buf = decoder.getInputBuffer(idx);
                buf.clear();
                buf.put(au);
                decoder.queueInputBuffer(idx, 0, au.length, 0, 0);
            }
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            while (true) {
                int oidx = decoder.dequeueOutputBuffer(info, 0);
                if (oidx < 0) break;
                if (info.size > 0) {
                    ByteBuffer buf = decoder.getOutputBuffer(oidx);
                    byte[] pcm = new byte[info.size];
                    buf.position(info.offset);
                    buf.get(pcm);
                    playPcm(pcm);
                }
                decoder.releaseOutputBuffer(oidx, false);
            }
        } catch (Exception e) {
            decoderFailed = true;
            DiagLog.log("Audio: decodificador AAC ao vivo falhou: " + e);
            try { if (decoder != null) { decoder.stop(); decoder.release(); } }
            catch (Exception ignored) {}
            decoder = null;
        }
    }

    // ---------- G.711 ----------
    static int alawToPcm(int a) {
        a ^= 0x55;
        int sign = a & 0x80;
        int exp = (a >> 4) & 0x07;
        int mant = a & 0x0F;
        int v = exp == 0 ? (mant << 4) + 8
                : ((mant << 4) + 0x108) << (exp - 1);
        return sign != 0 ? v : -v;
    }

    static int mulawToPcm(int u) {
        u = ~u & 0xFF;
        int sign = u & 0x80;
        int exp = (u >> 4) & 0x07;
        int mant = u & 0x0F;
        int v = (((mant << 3) + 0x84) << exp) - 0x84;
        return sign != 0 ? -v : v;
    }

    // ---------- AudioSpecificConfig ----------
    private static final int[] RATES = {96000, 88200, 64000, 48000,
            44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350};

    public static byte[] ascFor(int rate, int channels) {
        int idx = 11; // 8000
        for (int i = 0; i < RATES.length; i++)
            if (RATES[i] == rate) { idx = i; break; }
        int v = (2 << 11) | (idx << 7) | ((channels & 0xF) << 3);
        return new byte[]{(byte) (v >> 8), (byte) v};
    }

    public static int rateFromAsc(byte[] asc) {
        if (asc == null || asc.length < 2) return 0;
        int idx = ((asc[0] & 0x07) << 1) | ((asc[1] >> 7) & 1);
        return idx < RATES.length ? RATES[idx] : 0;
    }

    public static int channelsFromAsc(byte[] asc) {
        if (asc == null || asc.length < 2) return 0;
        return (asc[1] >> 3) & 0xF;
    }
}
