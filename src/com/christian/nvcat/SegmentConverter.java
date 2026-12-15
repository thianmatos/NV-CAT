package com.christian.nvcat;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.view.Surface;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

// v1.22: converte segmento de camera antiga sem quadro-chave
// (intra-refresh): decodifica aquecido e re-encoda H.264 com IDR
// de verdade, p/ tocar no site/app. So roda no canal em que o
// usuario ligou "Converter gravacao (tela preta)".
public final class SegmentConverter {
    private SegmentConverter() {}

    // Retorna arquivo convertido ou null (original intacto).
    public static File convert(File in) {
        long t0 = System.currentTimeMillis();
        File out = new File(in.getParentFile(), in.getName() + ".conv.mp4");
        MediaCodec decoder = null, encoder = null;
        Surface surface = null;
        Fmp4.Writer writer = null;
        try {
            byte[] data = Fmp4.readAll(in);
            Fmp4.Info info = data == null ? null : Fmp4.parse(data);
            DiagLog.log("Conversao inicio " + in.getName()
                    + " playable=" + (info != null && info.playable())
                    + " hevc=" + (info != null && info.hevc)
                    + " amostras=" + (info == null ? -1 : info.samples.size())
                    + " csd=" + (info == null || info.csd == null ? -1 : info.csd.length));
            if (info == null || !info.playable() || info.hevc) return null;
            HevcConfig cfg = HevcConfig.configFromAnnexB(info.csd, false);
            if (!cfg.complete(false)) {
                DiagLog.log("Conversao sem config completa sps="
                        + (cfg.sps == null ? -1 : cfg.sps.length)
                        + " pps=" + (cfg.pps == null ? -1 : cfg.pps.length));
                return null;
            }

            MediaFormat encFmt = MediaFormat.createVideoFormat(
                    MediaFormat.MIMETYPE_VIDEO_AVC, info.width, info.height);
            encFmt.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            encFmt.setInteger(MediaFormat.KEY_BIT_RATE, 2000000);
            encFmt.setInteger(MediaFormat.KEY_FRAME_RATE, 15);
            encFmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
            encoder = MediaCodec.createEncoderByType(
                    MediaFormat.MIMETYPE_VIDEO_AVC);
            encoder.configure(encFmt, null, null,
                    MediaCodec.CONFIGURE_FLAG_ENCODE);
            surface = encoder.createInputSurface();
            encoder.start();

            MediaFormat decFmt = MediaFormat.createVideoFormat(
                    MediaFormat.MIMETYPE_VIDEO_AVC, info.width, info.height);
            decFmt.setByteBuffer("csd-0", ByteBuffer.wrap(
                    HevcConfig.annexB(cfg.sps)));
            decFmt.setByteBuffer("csd-1", ByteBuffer.wrap(
                    HevcConfig.annexB(cfg.pps)));
            decoder = MediaCodec.createDecoderByType(
                    MediaFormat.MIMETYPE_VIDEO_AVC);
            decoder.configure(decFmt, surface, null, 0);
            decoder.start();

            // Pre-roll: cauda (30s) do segmento anterior ORIGINAL
            // aquece o decoder intra-refresh; sem isso o convertido
            // nasce verde ate a imagem se formar (~20s).
            List<Object[]> feed = new ArrayList<Object[]>();
            long warmUs = 0;
            boolean prevExists = false;
            try {
                File[] sib = in.getParentFile().listFiles();
                File prev = null;
                if (sib != null) for (File f : sib) {
                    String n = f.getName();
                    if (!n.endsWith(".mp4") && !n.endsWith(".mp4.orig"))
                        continue;
                    String base = n.replace(".orig", "");
                    if (base.compareTo(in.getName()) >= 0) continue;
                    if (prev == null || base.compareTo(
                            prev.getName().replace(".orig", "")) > 0
                            || (base.equals(prev.getName().replace(".orig", ""))
                                && n.endsWith(".orig")))
                        prev = f;
                }
                if (prev != null) {
                    prevExists = true;
                    byte[] pdata = Fmp4.readAll(prev);
                    Fmp4.Info pinfo = pdata == null ? null
                            : Fmp4.parse(pdata);
                    if (pinfo != null && pinfo.playable() && !pinfo.hevc
                            && !pinfo.samples.isEmpty()) {
                        long pDur = pinfo.samples.get(
                                pinfo.samples.size() - 1).ptsUs;
                        long from = Math.max(0, pDur - 30000000L);
                        for (Fmp4.Sample ps : pinfo.samples) {
                            if (ps.ptsUs < from) continue;
                            feed.add(new Object[]{
                                    Fmp4.sampleToAnnexB(pdata, ps, false),
                                    ps.ptsUs - from});
                        }
                        if (!feed.isEmpty()) {
                            warmUs = pDur - from + 66666L;
                            DiagLog.log("Conversao pre-roll " + prev.getName()
                                    + " " + feed.size() + " quadros");
                        }
                    }
                }
            } catch (Exception e) {
                DiagLog.log("Conversao pre-roll falhou " + in.getName()
                        + ": " + e);
            }
            // Ha segmento anterior mas o pre-roll nao veio: converter
            // frio grava o verde no arquivo (campo 15/12 05:03, ultimo
            // segmento de 1s). Melhor manter o original: o player do
            // app aquece com o anterior na reproducao.
            if (prevExists && warmUs == 0) {
                DiagLog.log("Conversao recusada sem pre-roll "
                        + in.getName() + " (original mantido)");
                try { decoder.stop(); } catch (Exception ignored) {}
                try { decoder.release(); } catch (Exception ignored) {}
                try { encoder.stop(); } catch (Exception ignored) {}
                try { encoder.release(); } catch (Exception ignored) {}
                if (surface != null) surface.release();
                return null;
            }
            final long warm = warmUs;
            for (Fmp4.Sample sm : info.samples)
                feed.add(new Object[]{
                        Fmp4.sampleToAnnexB(data, sm, false),
                        sm.ptsUs + warm});

            List<Object[]> buffered = new ArrayList<Object[]>();
            int inIdx = 0, audioIdx = 0;
            boolean inputDone = false, decoderDone = false, encoderDone = false;
            boolean syncRequested = false;
            long deadline = t0 + 180000;
            MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
            while (!encoderDone && System.currentTimeMillis() < deadline) {
                if (!inputDone) {
                    int idx = decoder.dequeueInputBuffer(10000);
                    if (idx >= 0) {
                        ByteBuffer buf = decoder.getInputBuffer(idx);
                        buf.clear();
                        if (inIdx < feed.size()) {
                            Object[] item = feed.get(inIdx++);
                            byte[] frame = (byte[]) item[0];
                            long pts = (Long) item[1];
                            if (warm > 0 && pts >= warm
                                    && !syncRequested) {
                                syncRequested = true;
                                try {
                                    android.os.Bundle b =
                                            new android.os.Bundle();
                                    b.putInt(MediaCodec
                                            .PARAMETER_KEY_REQUEST_SYNC_FRAME,
                                            0);
                                    encoder.setParameters(b);
                                } catch (Exception ignored) {}
                            }
                            buf.put(frame, 0, Math.min(frame.length,
                                    buf.remaining()));
                            decoder.queueInputBuffer(idx, 0,
                                    Math.min(frame.length, buf.capacity()),
                                    pts, 0);
                        } else {
                            decoder.queueInputBuffer(idx, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        }
                    }
                }
                int dOut = decoder.dequeueOutputBuffer(bi, 10000);
                if (dOut >= 0) {
                    boolean eos = (bi.flags
                            & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    decoder.releaseOutputBuffer(dOut, bi.size > 0);
                    if (eos) {
                        decoderDone = true;
                        encoder.signalEndOfInputStream();
                    }
                }
                int eOut = encoder.dequeueOutputBuffer(bi, 10000);
                if (eOut == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = encoder.getOutputFormat();
                    // Encoder AVC: csd-0=SPS, csd-1=PPS separados.
                    java.io.ByteArrayOutputStream csdAll =
                            new java.io.ByteArrayOutputStream();
                    for (String k : new String[]{"csd-0", "csd-1"}) {
                        ByteBuffer csd = of.getByteBuffer(k);
                        if (csd == null) continue;
                        byte[] b = new byte[csd.remaining()];
                        csd.get(b);
                        try { csdAll.write(b); } catch (Exception ignored) {}
                    }
                    HevcConfig ecfg = HevcConfig.configFromAnnexB(
                            csdAll.toByteArray(), false);
                    if (!ecfg.complete(false)) {
                        DiagLog.log("Conversao encoder sem config completa");
                        return null;
                    }
                    writer = info.audioRate > 0
                            ? new Fmp4.Writer(out, false, null, ecfg.sps,
                                    ecfg.pps, info.width, info.height,
                                    info.audioRate, info.audioChannels,
                                    info.audioAsc)
                            : new Fmp4.Writer(out, false, null, ecfg.sps,
                                    ecfg.pps, info.width, info.height);
                    for (Object[] b : buffered)
                        audioIdx = writeOut(writer, info, data, audioIdx,
                                (byte[]) b[0], (Long) b[1], (Boolean) b[2]);
                    buffered.clear();
                } else if (eOut >= 0) {
                    boolean eos = (bi.flags
                            & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    if (bi.size > 0 && (bi.flags
                            & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        ByteBuffer buf = encoder.getOutputBuffer(eOut);
                        byte[] frame = new byte[bi.size];
                        buf.position(bi.offset);
                        buf.get(frame);
                        boolean key = (bi.flags
                                & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                        long outPts = bi.presentationTimeUs - warm;
                        if (outPts >= 0) {
                            if (writer == null)
                                buffered.add(new Object[]{frame,
                                        outPts, key});
                            else
                                audioIdx = writeOut(writer, info, data,
                                        audioIdx, frame, outPts, key);
                        }
                    }
                    encoder.releaseOutputBuffer(eOut, false);
                    if (eos) encoderDone = true;
                }
            }
            if (writer == null || !encoderDone) {
                DiagLog.log("Conversao incompleta writer="
                        + (writer != null) + " encoderDone=" + encoderDone);
                return null;
            }
            // Audio restante
            while (audioIdx < info.audioSamples.size()) {
                Fmp4.Sample a = info.audioSamples.get(audioIdx++);
                writer.writeAudioSample(slice(data, a), a.ptsUs);
            }
            writer.close();
            Fmp4.Info check = Fmp4.parse(out);
            if (!check.playable() || check.samples.size() < 10) {
                DiagLog.log("Conversao saida invalida amostras="
                        + check.samples.size());
                return null;
            }
            DiagLog.log("Conversao segmento " + in.getName() + ": "
                    + info.samples.size() + " amostras -> "
                    + check.samples.size() + " em "
                    + (System.currentTimeMillis() - t0) + "ms, "
                    + out.length() + " bytes.");
            return out;
        } catch (Exception e) {
            DiagLog.log("Conversao segmento falhou (" + in.getName()
                    + "): " + e + " (original mantido)");
            return null;
        } finally {
            try { if (decoder != null) { decoder.stop(); decoder.release(); } }
            catch (Exception ignored) {}
            try { if (encoder != null) { encoder.stop(); encoder.release(); } }
            catch (Exception ignored) {}
            if (surface != null) surface.release();
        }
    }

    private static int writeOut(Fmp4.Writer writer, Fmp4.Info info,
                                byte[] data, int audioIdx, byte[] frame,
                                long ptsUs, boolean key) throws Exception {
        while (audioIdx < info.audioSamples.size()
                && info.audioSamples.get(audioIdx).ptsUs <= ptsUs) {
            Fmp4.Sample a = info.audioSamples.get(audioIdx++);
            writer.writeAudioSample(slice(data, a), a.ptsUs);
        }
        writer.writeSample(HevcConfig.stripForMuxer(frame, false),
                Math.max(0, ptsUs), key);
        return audioIdx;
    }

    private static byte[] slice(byte[] data, Fmp4.Sample s) {
        byte[] out = new byte[s.size];
        System.arraycopy(data, s.offset, out, 0, s.size);
        return out;
    }
}
