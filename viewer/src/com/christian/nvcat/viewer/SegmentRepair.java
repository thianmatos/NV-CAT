package com.christian.nvcat.viewer;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

// Reparo de segmentos antigos (v0.21): remuxa o MP4 corrigindo a
// trilha (dimensoes reais do SPS, csd limpo, amostras sem conjuntos
// de parametros repetidos, PTS monotonico). Dois caminhos:
//  1) MediaExtractor le o arquivo -> copia amostras para um MP4 novo.
//  2) Extractor nem abre -> parser de caixas MP4 (moov/stbl/hvcC)
//     extrai as amostras direto do mdat e remuxa.
// So substitui o original depois de validar o arquivo reparado;
// se algo falhar, o original fica intacto.
public class SegmentRepair {

    public static class Result {
        public boolean ok = false;
        public boolean repaired = false;
        public String detail = "";
    }

    // Valida sem tocar no arquivo: extractor abre, tem trilha de
    // video, duracao > 0 e primeira amostra legivel.
    public static Result validate(File f) { return validate(f, 0); }

    // expectedWallMs > 0 (fechamento no gravador): a duracao do
    // arquivo tem que casar com o tempo de parede do segmento.
    // Campo v0.32: dur=217s/86s/143s para ~63s/63s/33s de parede
    // passava na validacao antiga -- agora reprova e repara.
    public static Result validate(File f, long expectedWallMs) {
        Result r = new Result();
        // v0.26 fragmentado: valida pelos fragmentos inteiros.
        // Cauda interrompida nao reprova -- e o caso da queda.
        Fmp4.Info fi = Fmp4.parse(f);
        if (fi.fragmented) {
            boolean wallOk = wallMatches(fi, expectedWallMs);
            r.ok = fi.playable() && !fi.brokenTiming() && wallOk;
            r.detail = fi.detail() + (wallOk ? ""
                    : " DURACAO!=PAREDE parede=" + (expectedWallMs / 1000)
                        + "s");
            return r;
        }
        MediaExtractor ex = new MediaExtractor();
        try {
            ex.setDataSource(f.getAbsolutePath());
            int track = videoTrack(ex);
            if (track < 0) { r.detail = "sem trilha de video"; return r; }
            ex.selectTrack(track);
            MediaFormat fmt = ex.getTrackFormat(track);
            long dur = fmt.containsKey(MediaFormat.KEY_DURATION)
                    ? fmt.getLong(MediaFormat.KEY_DURATION) : 0;
            int w = fmt.containsKey(MediaFormat.KEY_WIDTH) ? fmt.getInteger(MediaFormat.KEY_WIDTH) : 0;
            int h = fmt.containsKey(MediaFormat.KEY_HEIGHT) ? fmt.getInteger(MediaFormat.KEY_HEIGHT) : 0;
            ByteBuffer buf = ByteBuffer.allocate(1024 * 1024);
            int n = ex.readSampleData(buf, 0);
            r.detail = fmt.getString(MediaFormat.KEY_MIME) + " " + w + "x" + h
                    + " dur=" + (dur / 1000000) + "s primeiraAmostra=" + n;
            r.ok = dur > 0 && n > 0;
            return r;
        } catch (Exception e) {
            r.detail = "extractor: " + e.getMessage();
            return r;
        } finally {
            try { ex.release(); } catch (Exception ignored) {}
        }
    }

    private static int videoTrack(MediaExtractor ex) {
        for (int i = 0; i < ex.getTrackCount(); i++) {
            String mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("video/")) return i;
        }
        return -1;
    }

    private static boolean wallMatches(Fmp4.Info fi, long expectedWallMs) {
        if (expectedWallMs <= 0) return true;
        long durMs = fi.durationUs / 1000;
        long tol = Math.max(4000L, expectedWallMs * 15 / 100);
        return Math.abs(durMs - expectedWallMs) <= tol;
    }

    public static Result repair(File f) { return repair(f, 0); }

    public static Result repair(File f, long expectedWallMs) {
        Result r = new Result();
        // Fragmentado interrompido: corta a cauda parcial e fica
        // com os fragmentos inteiros. Nunca remuxa para MP4 comum.
        Fmp4.Info fi = Fmp4.parse(f);
        if (fi.fragmented) {
            if (!fi.playable()) {
                r.detail = "fragmentado sem fragmento inteiro: " + fi.detail();
                return r;
            }
            if (fi.brokenTiming() || !wallMatches(fi, expectedWallMs)) {
                // Amostras intactas, relogio quebrado: reescreve com
                // fragmentos/duracoes sintetizados e so substitui
                // depois de validar. Original intacto se falhar.
                File tmp = new File(f.getParentFile(),
                        f.getName() + ".repair.mp4");
                try {
                    if (tmp.exists()) tmp.delete();
                    byte[] data = Fmp4.readAll(f);
                    Fmp4.Info fixed = data == null ? null
                            : Fmp4.rewriteTiming(data, fi, tmp, expectedWallMs);
                    if (fixed == null) {
                        r.detail = "reindexar timing falhou: " + fi.detail();
                        if (tmp.exists()) tmp.delete();
                        return r;
                    }
                    File bak = new File(f.getParentFile(),
                            f.getName() + ".bak");
                    if (bak.exists()) bak.delete();
                    if (!f.renameTo(bak)) {
                        r.detail = "nao consegui afastar o original";
                        tmp.delete();
                        return r;
                    }
                    if (!tmp.renameTo(f)) {
                        bak.renameTo(f);
                        r.detail = "nao consegui colocar o reparado";
                        return r;
                    }
                    bak.delete();
                    r.ok = true;
                    r.repaired = true;
                    r.detail = "timing reindexado: " + fixed.detail();
                    return r;
                } catch (Exception e) {
                    r.detail = "reindexar timing: " + e.getMessage();
                    try { if (tmp.exists()) tmp.delete(); }
                    catch (Exception ignored) {}
                    return r;
                }
            }
            if (fi.fileBytes > fi.completeBytes) {
                try {
                    RandomAccessFile raf = new RandomAccessFile(f, "rw");
                    raf.setLength(fi.completeBytes);
                    raf.close();
                } catch (Exception e) {
                    r.detail = "cortar cauda: " + e.getMessage();
                    return r;
                }
            }
            Result v = validate(f);
            r.ok = v.ok;
            r.repaired = true;
            r.detail = "fragmentado recuperado: " + v.detail;
            return r;
        }
        File tmp = new File(f.getParentFile(), f.getName() + ".repair.mp4");
        try {
            if (tmp.exists()) tmp.delete();
            boolean done = remuxViaExtractor(f, tmp);
            if (!done) done = remuxViaBoxParser(f, tmp);
            if (!done) {
                r.detail = "remux nao produziu arquivo";
                if (tmp.exists()) tmp.delete();
                return r;
            }
            Result v = validate(tmp);
            if (!v.ok) {
                r.detail = "reparado nao validou: " + v.detail;
                tmp.delete();
                return r;
            }
            File bak = new File(f.getParentFile(), f.getName() + ".bak");
            if (bak.exists()) bak.delete();
            if (!f.renameTo(bak)) { r.detail = "nao consegui afastar o original"; tmp.delete(); return r; }
            if (!tmp.renameTo(f)) {
                bak.renameTo(f);
                r.detail = "nao consegui colocar o reparado no lugar";
                return r;
            }
            bak.delete();
            r.ok = true;
            r.repaired = true;
            r.detail = "reparado: " + v.detail;
            return r;
        } catch (Exception e) {
            r.detail = "reparo: " + e.getMessage();
            try { if (tmp.exists()) tmp.delete(); } catch (Exception ignored) {}
            return r;
        }
    }

    private static MediaFormat fixedFormat(String mime, boolean hevc,
                                           byte[] csd0, int declaredW, int declaredH) {
        int w = declaredW, h = declaredH;
        if (hevc && csd0 != null) {
            HevcConfig cfg = HevcConfig.configFromAnnexB(csd0, true);
            int[] wh = HevcConfig.parseHevcSpsDimensions(cfg.sps);
            if (wh[0] > 0) { w = wh[0]; h = wh[1]; }
        }
        if (w <= 0) w = 1280;
        if (h <= 0) h = 720;
        MediaFormat fmt = MediaFormat.createVideoFormat(mime, w, h);
        if (csd0 != null) fmt.setByteBuffer("csd-0", ByteBuffer.wrap(csd0));
        return fmt;
    }

    private static boolean remuxViaExtractor(File in, File out) {
        MediaExtractor ex = new MediaExtractor();
        MediaMuxer muxer = null;
        try {
            ex.setDataSource(in.getAbsolutePath());
            int track = videoTrack(ex);
            if (track < 0) return false;
            ex.selectTrack(track);
            MediaFormat src = ex.getTrackFormat(track);
            String mime = src.getString(MediaFormat.KEY_MIME);
            boolean hevc = mime != null && mime.contains("hevc");
            byte[] csd0 = null;
            if (src.containsKey("csd-0")) {
                ByteBuffer b = src.getByteBuffer("csd-0");
                csd0 = new byte[b.remaining()];
                b.get(csd0);
            }
            int w = src.containsKey(MediaFormat.KEY_WIDTH) ? src.getInteger(MediaFormat.KEY_WIDTH) : 0;
            int h = src.containsKey(MediaFormat.KEY_HEIGHT) ? src.getInteger(MediaFormat.KEY_HEIGHT) : 0;
            muxer = new MediaMuxer(out.getAbsolutePath(),
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int outTrack = muxer.addTrack(fixedFormat(mime, hevc, csd0, w, h));
            muxer.start();
            ByteBuffer buf = ByteBuffer.allocate(2 * 1024 * 1024);
            long lastPts = -1;
            int samples = 0;
            while (true) {
                buf.clear();
                int n = ex.readSampleData(buf, 0);
                if (n < 0) break;
                long pts = ex.getSampleTime();
                int flags = ex.getSampleFlags();
                byte[] raw = new byte[n];
                buf.position(0);
                buf.get(raw);
                byte[] clean = HevcConfig.normalizeSampleToAnnexB(raw, hevc);
                if (clean.length > 0) {
                    if (pts <= lastPts) pts = lastPts + 1000;
                    lastPts = pts;
                    MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
                    info.set(0, clean.length, pts,
                            (flags & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                                    ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0);
                    muxer.writeSampleData(outTrack, ByteBuffer.wrap(clean), info);
                    samples++;
                }
                if (!ex.advance()) break;
            }
            muxer.stop();
            return samples > 0;
        } catch (Exception e) {
            DiagLog.log("Reparo via extractor falhou: " + e.getMessage());
            return false;
        } finally {
            try { ex.release(); } catch (Exception ignored) {}
            try { if (muxer != null) muxer.release(); } catch (Exception ignored) {}
        }
    }

    // ---------- parser de caixas MP4 (fallback sem extractor) ----------
    // Le moov/trak/mdia/minf/stbl: hvcC/avcC (conjuntos), stsz
    // (tamanhos), stco/co64+stsc (onde as amostras moram), stts
    // (tempos), stss (quadros-chave), mdhd (escala de tempo).
    public static class BoxTrack {
        public boolean hevc;
        public byte[] csd0;
        public int width, height;
        public long timescale = 90000;
        public final List<long[]> samples = new ArrayList<long[]>();
        // cada amostra: {offset, tamanho, ptsUs, chave(0/1)}
    }

    public static BoxTrack parseMp4(File f) throws Exception {
        RandomAccessFile raf = new RandomAccessFile(f, "r");
        try {
            byte[] moov = null;
            long pos = 0;
            long len = raf.length();
            while (pos + 8 <= len) {
                raf.seek(pos);
                long size = readU32(raf);
                String type = readType(raf);
                long header = 8;
                if (size == 1) { size = raf.readLong(); header = 16; }
                else if (size == 0) size = len - pos;
                if (size < header) break;
                if ("moov".equals(type)) {
                    moov = new byte[(int) (size - header)];
                    raf.readFully(moov);
                    break;
                }
                pos += size;
            }
            if (moov == null) throw new Exception("sem moov");
            BoxTrack t = new BoxTrack();
            parseBoxes(moov, 0, moov.length, t, raf);
            if (t.samples.isEmpty()) throw new Exception("sem amostras no stbl");
            return t;
        } finally {
            try { raf.close(); } catch (Exception ignored) {}
        }
    }

    private static long readU32(RandomAccessFile raf) throws Exception {
        return raf.readInt() & 0xFFFFFFFFL;
    }

    private static String readType(RandomAccessFile raf) throws Exception {
        byte[] b = new byte[4];
        raf.readFully(b);
        return new String(b, "US-ASCII");
    }

    private static int u32(byte[] d, int o) {
        return ((d[o] & 0xFF) << 24) | ((d[o + 1] & 0xFF) << 16)
                | ((d[o + 2] & 0xFF) << 8) | (d[o + 3] & 0xFF);
    }

    private static long u64(byte[] d, int o) {
        return ((long) u32(d, o) << 32) | (u32(d, o + 4) & 0xFFFFFFFFL);
    }

    private static int u16(byte[] d, int o) {
        return ((d[o] & 0xFF) << 8) | (d[o + 1] & 0xFF);
    }

    private static void parseBoxes(byte[] d, int start, int end,
                                   BoxTrack t, RandomAccessFile raf) throws Exception {
        int p = start;
        List<Integer> sizes = new ArrayList<Integer>();
        List<Long> chunkOffsets = new ArrayList<Long>();
        List<int[]> stsc = new ArrayList<int[]>();
        List<long[]> stts = new ArrayList<long[]>();
        java.util.Set<Integer> sync = new java.util.HashSet<Integer>();
        while (p + 8 <= end) {
            long size = u32(d, p) & 0xFFFFFFFFL;
            String type = new String(d, p + 4, 4, "US-ASCII");
            int header = 8;
            if (size == 1) { size = u64(d, p + 8); header = 16; }
            else if (size == 0) size = end - p;
            if (size < header || p + size > end + 8) break;
            int body = p + header;
            int bodyEnd = (int) Math.min(end, p + size);
            if ("trak".equals(type) || "mdia".equals(type) || "minf".equals(type)
                    || "stbl".equals(type)) {
                parseBoxes(d, body, bodyEnd, t, raf);
            } else if ("mdhd".equals(type)) {
                int version = d[body] & 0xFF;
                t.timescale = version == 1 ? u32(d, body + 20) : u32(d, body + 12);
            } else if ("stsd".equals(type)) {
                parseStsd(d, body, bodyEnd, t);
            } else if ("stsz".equals(type)) {
                int sampleSize = u32(d, body + 4);
                int count = u32(d, body + 8);
                for (int i = 0; i < count; i++)
                    sizes.add(sampleSize != 0 ? sampleSize : u32(d, body + 12 + i * 4));
            } else if ("stco".equals(type)) {
                int count = u32(d, body + 4);
                for (int i = 0; i < count; i++)
                    chunkOffsets.add(u32(d, body + 8 + i * 4) & 0xFFFFFFFFL);
            } else if ("co64".equals(type)) {
                int count = u32(d, body + 4);
                for (int i = 0; i < count; i++)
                    chunkOffsets.add(u64(d, body + 8 + i * 8));
            } else if ("stsc".equals(type)) {
                int count = u32(d, body + 4);
                for (int i = 0; i < count; i++)
                    stsc.add(new int[]{u32(d, body + 8 + i * 12),
                            u32(d, body + 12 + i * 12)});
            } else if ("stts".equals(type)) {
                int count = u32(d, body + 4);
                for (int i = 0; i < count; i++)
                    stts.add(new long[]{u32(d, body + 8 + i * 8) & 0xFFFFFFFFL,
                            u32(d, body + 12 + i * 8) & 0xFFFFFFFFL});
            } else if ("stss".equals(type)) {
                int count = u32(d, body + 4);
                for (int i = 0; i < count; i++) sync.add(u32(d, body + 8 + i * 4));
            }
            p += size;
        }
        if (!sizes.isEmpty() && !chunkOffsets.isEmpty() && t.samples.isEmpty()) {
            // amostras por chunk segundo o stsc
            List<Long> offsets = new ArrayList<Long>();
            int sampleIdx = 0;
            for (int c = 0; c < chunkOffsets.size() && sampleIdx < sizes.size(); c++) {
                int perChunk = 1;
                for (int[] e : stsc) if (e[0] <= c + 1) perChunk = e[1];
                long off = chunkOffsets.get(c);
                for (int i = 0; i < perChunk && sampleIdx < sizes.size(); i++) {
                    offsets.add(off);
                    off += sizes.get(sampleIdx);
                    sampleIdx++;
                }
            }
            long ptsTicks = 0;
            int sttsIdx = 0;
            long sttsLeft = stts.isEmpty() ? 0 : stts.get(0)[0];
            long sttsDelta = stts.isEmpty() ? 0 : stts.get(0)[1];
            for (int i = 0; i < sizes.size() && i < offsets.size(); i++) {
                long ptsUs = t.timescale > 0 ? ptsTicks * 1000000L / t.timescale : i * 66666L;
                boolean key = sync.isEmpty() ? i == 0 : sync.contains(i + 1);
                t.samples.add(new long[]{offsets.get(i), sizes.get(i), ptsUs, key ? 1 : 0});
                ptsTicks += sttsDelta;
                if (--sttsLeft <= 0 && sttsIdx + 1 < stts.size()) {
                    sttsIdx++;
                    sttsLeft = stts.get(sttsIdx)[0];
                    sttsDelta = stts.get(sttsIdx)[1];
                }
            }
        }
    }

    private static void parseStsd(byte[] d, int body, int end, BoxTrack t) throws Exception {
        int count = u32(d, body + 4);
        int p = body + 8;
        for (int i = 0; i < count && p + 8 <= end; i++) {
            long size = u32(d, p) & 0xFFFFFFFFL;
            String type = new String(d, p + 4, 4, "US-ASCII");
            int entryEnd = (int) Math.min(end, p + size);
            if ("hvc1".equals(type) || "hev1".equals(type) || "avc1".equals(type)) {
                t.hevc = !"avc1".equals(type);
                // VisualSampleEntry: largura/altura nos bytes 24/26 do corpo
                if (p + 8 + 28 <= entryEnd) {
                    t.width = u16(d, p + 8 + 24);
                    t.height = u16(d, p + 8 + 26);
                }
                int q = p + 8 + 78; // caixas filhas apos o VisualSampleEntry
                while (q + 8 <= entryEnd) {
                    long cs = u32(d, q) & 0xFFFFFFFFL;
                    String ct = new String(d, q + 4, 4, "US-ASCII");
                    if (cs < 8) break;
                    if ("hvcC".equals(ct)) t.csd0 = csdFromHvcC(d, q + 8, (int) (q + cs));
                    else if ("avcC".equals(ct)) t.csd0 = csdFromAvcC(d, q + 8, (int) (q + cs));
                    q += cs;
                }
            }
            p += size;
        }
    }

    private static byte[] csdFromHvcC(byte[] d, int start, int end) throws Exception {
        // hvcC: 21 bytes fixos, lengthSizeMinusOne(1), numOfArrays(1),
        // depois arrays: tipo(1) + count(2) + [len(2)+nal]*
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int p = start + 22;
        if (p >= end) return null;
        int numArrays = d[p++] & 0xFF;
        for (int i = 0; i < numArrays && p + 3 <= end; i++) {
            p++; // array_completeness + NAL_unit_type
            int count = u16(d, p); p += 2;
            for (int j = 0; j < count && p + 2 <= end; j++) {
                int n = u16(d, p); p += 2;
                if (p + n > end) break;
                out.write(new byte[]{0, 0, 0, 1});
                out.write(d, p, n);
                p += n;
            }
        }
        return out.size() > 0 ? out.toByteArray() : null;
    }

    private static byte[] csdFromAvcC(byte[] d, int start, int end) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int p = start + 5;
        if (p >= end) return null;
        int numSps = d[p++] & 0x1F;
        for (int i = 0; i < numSps && p + 2 <= end; i++) {
            int n = u16(d, p); p += 2;
            out.write(new byte[]{0, 0, 0, 1});
            out.write(d, p, Math.min(n, end - p));
            p += n;
        }
        if (p < end) {
            int numPps = d[p++] & 0xFF;
            for (int i = 0; i < numPps && p + 2 <= end; i++) {
                int n = u16(d, p); p += 2;
                out.write(new byte[]{0, 0, 0, 1});
                out.write(d, p, Math.min(n, end - p));
                p += n;
            }
        }
        return out.size() > 0 ? out.toByteArray() : null;
    }

    private static boolean remuxViaBoxParser(File in, File out) {
        MediaMuxer muxer = null;
        RandomAccessFile raf = null;
        try {
            BoxTrack t = parseMp4(in);
            if (t.csd0 == null) return false;
            raf = new RandomAccessFile(in, "r");
            muxer = new MediaMuxer(out.getAbsolutePath(),
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int outTrack = muxer.addTrack(fixedFormat(
                    t.hevc ? "video/hevc" : "video/avc", t.hevc, t.csd0, t.width, t.height));
            muxer.start();
            long lastPts = -1;
            int written = 0;
            for (long[] s : t.samples) {
                byte[] raw = new byte[(int) s[1]];
                raf.seek(s[0]);
                raf.readFully(raw);
                byte[] clean = HevcConfig.normalizeSampleToAnnexB(raw, t.hevc);
                if (clean.length == 0) continue;
                long pts = s[2];
                if (pts <= lastPts) pts = lastPts + 1000;
                lastPts = pts;
                MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
                info.set(0, clean.length, pts,
                        s[3] == 1 ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0);
                muxer.writeSampleData(outTrack, ByteBuffer.wrap(clean), info);
                written++;
            }
            muxer.stop();
            DiagLog.log("Reparo via parser MP4: " + written + " amostras, "
                    + (t.hevc ? "H.265" : "H.264") + " " + t.width + "x" + t.height);
            return written > 0;
        } catch (Exception e) {
            DiagLog.log("Reparo via parser MP4 falhou: " + e.getMessage());
            return false;
        } finally {
            try { if (raf != null) raf.close(); } catch (Exception ignored) {}
            try { if (muxer != null) muxer.release(); } catch (Exception ignored) {}
        }
    }
}
