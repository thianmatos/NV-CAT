package com.christian.nvcat.viewer;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

// MP4 fragmentado (fMP4) proprio, v0.26: ftyp + moov (mvex/trex,
// sem amostras) + pares moof/mdat a cada ~2s. Cada fragmento traz
// o proprio indice (tfdt/trun), entao queda de energia/app morto
// perde no maximo o fragmento aberto -- tudo que ja fechou continua
// tocavel. Sem dependencias Android: testavel fora do aparelho.
public class Fmp4 {
    public static final int TIMESCALE = 90000;
    private static final long FRAGMENT_US = 2000000L;

    // ---------------- escritor ----------------
    public static class Writer {
        private final FileOutputStream out;
        private final boolean hevc;
        private int sequence = 0;
        public int fragments = 0;
        public long samples = 0;
        public long bytes = 0;
        private final List<byte[]> fragData = new ArrayList<byte[]>();
        private final List<long[]> fragMeta = new ArrayList<long[]>();
        // meta: {ptsUs, durUs, chave}
        // v0.85: trilha de audio AAC (track 2). Sem audio, tudo
        // identico ao anterior (so video).
        private final int audioRate;
        private final int audioChannels;
        private final List<byte[]> fragAudioData = new ArrayList<byte[]>();
        private final List<long[]> fragAudioMeta = new ArrayList<long[]>();
        public long audioSamples = 0;
        private byte[] pendingData;
        private long pendingPts;
        private boolean pendingKey;
        // Audio pendente (1 quadro): a duracao dele no trun e o
        // que falta ate o PTS do proximo, igual ao video. Antes
        // era fixa (1024/rate): buraco de audio dentro do
        // fragmento sumia e o resto do fragmento tocava adiantado.
        private byte[] pendingAudioData;
        private long pendingAudioPts;
        // Estatisticas p/ log de sincronia no fechamento do
        // segmento (PTS ATRIBUIDOS, os que vao p/ o arquivo).
        public long firstVideoPtsUs = -1;
        public long lastVideoPtsUs = -1;
        public long firstAudioPtsUs = -1;
        public long lastAudioPtsUs = -1;
        public int audioPtsAnomalies = 0;
        private long fragStartPts = -1;
        private long fragDurUs = 0;
        // v0.31/v0.33: o timestamp RTP das cameras congelou
        // (dur=1s) e saltou (dur=217s) em campo; o escritor nao
        // confia mais nele nem "aprende" duracao de salto nenhum.
        public int ptsAnomalies = 0;
        public long durationUs = 0;

        public Writer(File file, boolean hevc, byte[] vps, byte[] sps,
                      byte[] pps, int width, int height) throws IOException {
            this(file, hevc, vps, sps, pps, width, height, 0, 0, null);
        }

        public Writer(File file, boolean hevc, byte[] vps, byte[] sps,
                      byte[] pps, int width, int height,
                      int audioRate, int audioChannels, byte[] asc)
                throws IOException {
            this.hevc = hevc;
            this.audioRate = audioRate;
            this.audioChannels = audioChannels;
            out = new FileOutputStream(file);
            byte[] head = concat(ftyp(hevc),
                    moov(hevc, vps, sps, pps, width, height,
                            audioRate, audioChannels, asc));
            out.write(head);
            bytes += head.length;
            out.flush();
            out.getFD().sync();
        }

        // Amostra Annex-B sem conjuntos de parametros (stripForMuxer).
        // v0.33: ptsUs e o relogio de PAREDE da chegada do quadro
        // (gravador) ou indice nominal (reparo/clipe) -- nunca o PTS
        // RTP da camera, que congelou (dur=1s) e depois saltou
        // (dur=217s/101 fragmentos num minuto de parede, porque a
        // duracao nominal "aprendida" de um salto era repetida).
        // Correcao de sincronia A/V (pos-v1.40): a duracao de cada
        // amostra e EXATAMENTE o que falta ate o PTS de parede da
        // proxima -- o trun so guarda duracoes e o PTS no arquivo e
        // tfdt + duracoes acumuladas, entao qualquer clamp aqui
        // vira drift da linha do tempo do video contra a parede
        // (e contra o audio, que sempre foi parede). O clamp
        // antigo [20ms,200ms] fazia: rajada pos-stall esticar o
        // video (audio adiantado) e buraco >200ms comprimir o
        // video (audio atrasado), com recuperacao lenta a cada
        // quadro. Agora: rajada comprime ate 1ms/quadro (minimo
        // p/ PTS estritamente crescente), buraco vira duracao
        // longa do quadro anterior (imagem congela, audio segue,
        // igual a parede). Teto de 30s e so sanidade contra
        // ptsUs absurdo de outro chamador; anomalia continua
        // contada nos limiares antigos p/ o log nao mudar de
        // significado. Reparo/clipe/conversor passam PTS nominal
        // ou de encoder: duracao exata preserva o que eles ja
        // calculavam (antes o clamp so distorcia fora de
        // [20ms,200ms]).
        private long timelineEndUs = 0;
        public void writeSample(byte[] annexB, long ptsUs, boolean key)
                throws IOException {
            byte[] lp = lengthPrefixed(annexB);
            if (lp.length == 0) return;
            if (pendingData != null) {
                long ideal = ptsUs - pendingPts;
                long dur = Math.max(1000L,
                        Math.min(30000000L, ideal));
                if (ideal < 33333L || ideal > 100000L) ptsAnomalies++;
                addToFragment(pendingData, pendingPts, dur, pendingKey);
                timelineEndUs = pendingPts + dur;
                durationUs = timelineEndUs;
                pendingPts = timelineEndUs;
            } else {
                // Primeiro quadro: PTS de parede como veio (~0 no
                // gravador), nunca forcado a 0 -- e a referencia
                // do offset inicial audio-video no log.
                pendingPts = Math.max(0, ptsUs);
                timelineEndUs = pendingPts;
                firstVideoPtsUs = pendingPts;
            }
            lastVideoPtsUs = pendingPts;
            pendingData = lp;
            pendingKey = key;
            samples++;
            if (fragDurUs >= FRAGMENT_US || fragData.size() >= 60)
                flushFragment();
        }

        // Amostra AAC crua (sem ADTS) com PTS na linha do tempo do
        // segmento (relogio de parede, igual ao video). Mesma
        // regra do video: segura 1 quadro e a duracao dele e o
        // que falta ate o PTS do proximo (minimo 1ms p/ PTS
        // crescente quando varios quadros chegam com o mesmo
        // relogio; buraco vira duracao longa = silencio no lugar
        // certo, em vez de empacotar o resto do fragmento
        // adiantado). PTS para tras (correcao anti-drift do
        // AudioPipe) e absorvido pelo minimo e se corrige no
        // quadro seguinte, sem deslocar o resto do segmento.
        public void writeAudioSample(byte[] aac, long ptsUs) {
            if (audioRate <= 0 || aac == null || aac.length == 0) return;
            long nominal = 1024L * 1000000L / audioRate;
            if (pendingAudioData != null) {
                long ideal = ptsUs - pendingAudioPts;
                long dur = Math.max(1000L,
                        Math.min(30000000L, ideal));
                if (Math.abs(ideal - nominal) > nominal / 2)
                    audioPtsAnomalies++;
                fragAudioData.add(pendingAudioData);
                fragAudioMeta.add(new long[]{pendingAudioPts, dur, 1});
                pendingAudioPts = pendingAudioPts + dur;
            } else {
                pendingAudioPts = Math.max(0, ptsUs);
                firstAudioPtsUs = pendingAudioPts;
            }
            lastAudioPtsUs = pendingAudioPts;
            pendingAudioData = aac;
            audioSamples++;
        }
        public boolean hasAudio() { return audioRate > 0; }
        public int audioRate() { return audioRate; }
        public long audioFrameDurUs() {
            return audioRate > 0 ? 1024L * 1000000L / audioRate : 0;
        }

        private void addToFragment(byte[] data, long pts, long dur, boolean key) {
            if (fragData.isEmpty()) { fragStartPts = pts; fragDurUs = 0; }
            fragData.add(data);
            fragMeta.add(new long[]{pts, dur, key ? 1 : 0});
            fragDurUs += dur;
        }

        public void flushFragment() throws IOException {
            if (fragData.isEmpty()) return;
            sequence++;
            long baseDecode = fragMeta.get(0)[0] * TIMESCALE / 1000000L;
            byte[] trunBody = trunBody(fragData, fragMeta, TIMESCALE, false);
            boolean withAudio = audioRate > 0 && !fragAudioData.isEmpty();
            byte[] audioTrun = withAudio
                    ? trunBody(fragAudioData, fragAudioMeta, audioRate, true)
                    : null;
            int mfhdSize = 16;
            int tfhdSize = 16;
            int tfdtSize = 20;
            int trunSize = 8 + trunBody.length;
            int trafSize = 8 + tfhdSize + tfdtSize + trunSize;
            int audioTrafSize = withAudio
                    ? 8 + tfhdSize + tfdtSize + 8 + audioTrun.length : 0;
            int moofSize = 8 + mfhdSize + trafSize + audioTrafSize;
            long videoBytes = 0;
            for (byte[] d : fragData) videoBytes += d.length;
            int dataOffset = moofSize + 8;
            int audioOffset = (int) (dataOffset + videoBytes);
            ByteArrayOutputStream moof = new ByteArrayOutputStream();
            writeBoxHeader(moof, moofSize, "moof");
            writeBoxHeader(moof, mfhdSize, "mfhd");
            writeU32(moof, 0);
            writeU32(moof, sequence);
            writeBoxHeader(moof, trafSize, "traf");
            writeBoxHeader(moof, tfhdSize, "tfhd");
            writeU32(moof, 0x020000);
            writeU32(moof, 1);
            writeBoxHeader(moof, tfdtSize, "tfdt");
            writeU32(moof, 0x01000000);
            writeU64(moof, baseDecode);
            writeBoxHeader(moof, trunSize, "trun");
            moof.write(trunBodyWithOffset(trunBody, dataOffset));
            if (withAudio) {
                long aBase = fragAudioMeta.get(0)[0] * audioRate / 1000000L;
                writeBoxHeader(moof, audioTrafSize, "traf");
                writeBoxHeader(moof, tfhdSize, "tfhd");
                writeU32(moof, 0x020000);
                writeU32(moof, 2); // track id do audio
                writeBoxHeader(moof, tfdtSize, "tfdt");
                writeU32(moof, 0x01000000);
                writeU64(moof, aBase);
                writeBoxHeader(moof, 8 + audioTrun.length, "trun");
                moof.write(trunBodyWithOffset(audioTrun, audioOffset));
            }
            long mdatSize = 8 + videoBytes;
            if (withAudio) for (byte[] d : fragAudioData) mdatSize += d.length;
            out.write(moof.toByteArray());
            ByteArrayOutputStream mh = new ByteArrayOutputStream();
            writeBoxHeader(mh, mdatSize, "mdat");
            out.write(mh.toByteArray());
            for (byte[] d : fragData) out.write(d);
            if (withAudio) for (byte[] d : fragAudioData) out.write(d);
            out.flush();
            out.getFD().sync();
            bytes += moofSize + mdatSize;
            fragments++;
            fragData.clear();
            fragMeta.clear();
            fragAudioData.clear();
            fragAudioMeta.clear();
            fragStartPts = -1;
            fragDurUs = 0;
        }

        private byte[] trunBody(List<byte[]> data, List<long[]> meta,
                                int timescale, boolean audio)
                throws IOException {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            writeU32(b, 0x000701); // data-offset + duracao + tamanho + flags
            writeU32(b, data.size());
            writeU32(b, 0); // data-offset, preenchido depois
            for (int i = 0; i < data.size(); i++) {
                long durTicks = Math.max(1, meta.get(i)[1] * timescale / 1000000L);
                writeU32(b, durTicks);
                writeU32(b, data.get(i).length);
                writeU32(b, audio ? 0x02000000L
                        : meta.get(i)[2] == 1 ? 0x02400000L : 0x01810000L);
            }
            return b.toByteArray();
        }

        private byte[] trunBodyWithOffset(byte[] body, int offset) {
            body[8] = (byte) (offset >> 24);
            body[9] = (byte) (offset >> 16);
            body[10] = (byte) (offset >> 8);
            body[11] = (byte) offset;
            return body;
        }

        public void close() throws IOException {
            if (pendingData != null) {
                addToFragment(pendingData, pendingPts, 66666L, pendingKey);
                timelineEndUs = pendingPts + 66666L;
                durationUs = timelineEndUs;
                pendingData = null;
            }
            if (pendingAudioData != null) {
                fragAudioData.add(pendingAudioData);
                fragAudioMeta.add(new long[]{pendingAudioPts,
                        audioFrameDurUs(), 1});
                pendingAudioData = null;
            }
            flushFragment();
            out.flush();
            out.getFD().sync();
            out.close();
        }

        public boolean hevc() { return hevc; }
    }

    private static byte[] lengthPrefixed(byte[] annexB) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] nal : HevcConfig.splitAnnexB(annexB)) {
            if (nal.length == 0) continue;
            writeU32(out, nal.length);
            out.write(nal);
        }
        return out.toByteArray();
    }

    // ---------------- cabecalho ----------------
    private static byte[] ftyp(boolean hevc) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        writeBoxHeader(b, 32, "ftyp");
        b.write("isom".getBytes("US-ASCII"));
        writeU32(b, 0x200);
        b.write("iso6".getBytes("US-ASCII"));
        b.write("isom".getBytes("US-ASCII"));
        b.write((hevc ? "hev1" : "avc1").getBytes("US-ASCII"));
        b.write("dash".getBytes("US-ASCII"));
        return b.toByteArray();
    }

    private static byte[] moov(boolean hevc, byte[] vps, byte[] sps,
                               byte[] pps, int w, int h,
                               int audioRate, int audioChannels, byte[] asc)
            throws IOException {
        ByteArrayOutputStream mvhd = new ByteArrayOutputStream();
        writeU32(mvhd, 0);
        writeU32(mvhd, 0); writeU32(mvhd, 0); // creation/modification
        writeU32(mvhd, TIMESCALE);
        writeU32(mvhd, 0); // duration (fragmentado: 0)
        writeU32(mvhd, 0x00010000); // rate 1.0
        mvhd.write(new byte[]{0x01, 0x00, 0, 0, 0, 0, 0, 0}); // volume+reserved
        writeU32(mvhd, 0); writeU32(mvhd, 0);
        int[] matrix = {0x00010000, 0, 0, 0, 0x00010000, 0, 0, 0, 0x40000000};
        for (int m : matrix) writeU32(mvhd, m);
        for (int i = 0; i < 6; i++) writeU32(mvhd, 0);
        writeU32(mvhd, audioRate > 0 ? 3 : 2); // next track id

        ByteArrayOutputStream tkhd = new ByteArrayOutputStream();
        writeU32(tkhd, 7); // enabled|in_movie|in_preview
        writeU32(tkhd, 0); writeU32(tkhd, 0);
        writeU32(tkhd, 1); // track id
        writeU32(tkhd, 0);
        writeU32(tkhd, 0); // duration
        writeU32(tkhd, 0); writeU32(tkhd, 0);
        tkhd.write(new byte[]{0, 0, 0, 0, 0, 0, 0, 0}); // layer/altgroup/volume/res
        for (int m : matrix) writeU32(tkhd, m);
        writeU32(tkhd, (long) w << 16);
        writeU32(tkhd, (long) h << 16);

        ByteArrayOutputStream mdhd = new ByteArrayOutputStream();
        writeU32(mdhd, 0);
        writeU32(mdhd, 0); writeU32(mdhd, 0);
        writeU32(mdhd, TIMESCALE);
        writeU32(mdhd, 0);
        mdhd.write(new byte[]{0x55, (byte) 0xC4, 0, 0}); // 'und'

        ByteArrayOutputStream hdlr = new ByteArrayOutputStream();
        writeU32(hdlr, 0);
        writeU32(hdlr, 0);
        hdlr.write("vide".getBytes("US-ASCII"));
        writeU32(hdlr, 0); writeU32(hdlr, 0); writeU32(hdlr, 0);
        hdlr.write("VideoHandler\0".getBytes("US-ASCII"));

        ByteArrayOutputStream vmhd = new ByteArrayOutputStream();
        writeU32(vmhd, 1); // flags=1
        vmhd.write(new byte[8]);

        ByteArrayOutputStream url = new ByteArrayOutputStream();
        writeU32(url, 1); // self-contained
        ByteArrayOutputStream dref = new ByteArrayOutputStream();
        writeU32(dref, 0);
        writeU32(dref, 1);
        dref.write(box("url ", url.toByteArray()));
        ByteArrayOutputStream dinf = new ByteArrayOutputStream();
        dinf.write(box("dref", dref.toByteArray()));

        // stsd com hvc1/avc1 + hvcC/avcC, tabelas vazias (fragmentado)
        ByteArrayOutputStream entry = new ByteArrayOutputStream();
        entry.write(new byte[6]); // reserved
        entry.write(new byte[]{0, 1}); // data reference index
        entry.write(new byte[16]); // pre_defined/reserved
        entry.write((byte) (w >> 8)); entry.write((byte) w);
        entry.write((byte) (h >> 8)); entry.write((byte) h);
        writeU32(entry, 0x00480000); // horizresolution 72dpi
        writeU32(entry, 0x00480000);
        writeU32(entry, 0);
        entry.write(new byte[]{0, 1}); // frame count
        entry.write(new byte[32]); // compressorname
        entry.write(new byte[]{0, 0x18}); // depth
        entry.write(new byte[]{(byte) 0xFF, (byte) 0xFF});
        entry.write(box(hevc ? "hvcC" : "avcC",
                hevc ? hvcC(vps, sps, pps) : avcC(sps, pps)));
        ByteArrayOutputStream stsd = new ByteArrayOutputStream();
        writeU32(stsd, 0);
        writeU32(stsd, 1);
        stsd.write(box(hevc ? "hvc1" : "avc1", entry.toByteArray()));
        ByteArrayOutputStream stbl = new ByteArrayOutputStream();
        stbl.write(box("stsd", stsd.toByteArray()));
        stbl.write(emptyTable("stts"));
        stbl.write(emptyTable("stsc"));
        ByteArrayOutputStream stsz = new ByteArrayOutputStream();
        writeU32(stsz, 0); writeU32(stsz, 0); writeU32(stsz, 0);
        stbl.write(box("stsz", stsz.toByteArray()));
        stbl.write(emptyTable("stco"));

        ByteArrayOutputStream minf = new ByteArrayOutputStream();
        minf.write(box("vmhd", vmhd.toByteArray()));
        minf.write(box("dinf", dinf.toByteArray()));
        minf.write(box("stbl", stbl.toByteArray()));
        ByteArrayOutputStream mdia = new ByteArrayOutputStream();
        mdia.write(box("mdhd", mdhd.toByteArray()));
        mdia.write(box("hdlr", hdlr.toByteArray()));
        mdia.write(box("minf", minf.toByteArray()));
        ByteArrayOutputStream trak = new ByteArrayOutputStream();
        trak.write(box("tkhd", tkhd.toByteArray()));
        trak.write(box("mdia", mdia.toByteArray()));

        byte[] audioTrak = audioRate > 0
                ? audioTrak(audioRate, audioChannels, asc) : null;
        ByteArrayOutputStream mehd = new ByteArrayOutputStream();
        writeU32(mehd, 0);
        writeU32(mehd, 0);
        ByteArrayOutputStream trex = new ByteArrayOutputStream();
        writeU32(trex, 0);
        writeU32(trex, 1); // track id
        writeU32(trex, 1); // default sample description
        writeU32(trex, 0); // default duration
        writeU32(trex, 0); // default size
        writeU32(trex, 0x01810000L); // default flags (nao-chave)
        ByteArrayOutputStream mvex = new ByteArrayOutputStream();
        mvex.write(box("mehd", mehd.toByteArray()));
        mvex.write(box("trex", trex.toByteArray()));
        if (audioRate > 0) {
            ByteArrayOutputStream trex2 = new ByteArrayOutputStream();
            writeU32(trex2, 0);
            writeU32(trex2, 2);
            writeU32(trex2, 1);
            writeU32(trex2, 0);
            writeU32(trex2, 0);
            writeU32(trex2, 0x02000000L);
            mvex.write(box("trex", trex2.toByteArray()));
        }

        ByteArrayOutputStream moov = new ByteArrayOutputStream();
        moov.write(box("mvhd", mvhd.toByteArray()));
        moov.write(box("trak", trak.toByteArray()));
        if (audioTrak != null) moov.write(audioTrak);
        moov.write(box("mvex", mvex.toByteArray()));
        return box("moov", moov.toByteArray());
    }

    // Trak de audio AAC (mp4a + esds com AudioSpecificConfig).
    private static byte[] audioTrak(int rate, int channels, byte[] asc)
            throws IOException {
        int[] matrix = {0x00010000, 0, 0, 0, 0x00010000, 0, 0, 0, 0x40000000};
        ByteArrayOutputStream tkhd = new ByteArrayOutputStream();
        writeU32(tkhd, 7);
        writeU32(tkhd, 0); writeU32(tkhd, 0);
        writeU32(tkhd, 2);
        writeU32(tkhd, 0);
        writeU32(tkhd, 0);
        writeU32(tkhd, 0); writeU32(tkhd, 0);
        tkhd.write(new byte[]{0, 0, 0, 0, 0, 1, 0, 0}); // volume 1.0
        for (int m : matrix) writeU32(tkhd, m);
        writeU32(tkhd, 0); writeU32(tkhd, 0);
        ByteArrayOutputStream mdhd = new ByteArrayOutputStream();
        writeU32(mdhd, 0);
        writeU32(mdhd, 0); writeU32(mdhd, 0);
        writeU32(mdhd, rate); // timescale = sample rate
        writeU32(mdhd, 0);
        mdhd.write(new byte[]{0x55, (byte) 0xC4, 0, 0});
        ByteArrayOutputStream hdlr = new ByteArrayOutputStream();
        writeU32(hdlr, 0);
        writeU32(hdlr, 0);
        hdlr.write("soun".getBytes("US-ASCII"));
        writeU32(hdlr, 0); writeU32(hdlr, 0); writeU32(hdlr, 0);
        hdlr.write("SoundHandler\0".getBytes("US-ASCII"));
        ByteArrayOutputStream smhd = new ByteArrayOutputStream();
        writeU32(smhd, 0);
        smhd.write(new byte[4]);
        ByteArrayOutputStream url = new ByteArrayOutputStream();
        writeU32(url, 1);
        ByteArrayOutputStream dref = new ByteArrayOutputStream();
        writeU32(dref, 0);
        writeU32(dref, 1);
        dref.write(box("url ", url.toByteArray()));
        ByteArrayOutputStream dinf = new ByteArrayOutputStream();
        dinf.write(box("dref", dref.toByteArray()));
        // mp4a entry + esds
        ByteArrayOutputStream entry = new ByteArrayOutputStream();
        entry.write(new byte[6]);
        entry.write(new byte[]{0, 1});
        entry.write(new byte[8]);
        entry.write((byte) (channels >> 8)); entry.write((byte) channels);
        entry.write(new byte[]{0, 16}); // sample size
        entry.write(new byte[4]);
        writeU32(entry, (long) rate << 16);
        entry.write(box("esds", esds(asc)));
        ByteArrayOutputStream stsd = new ByteArrayOutputStream();
        writeU32(stsd, 0);
        writeU32(stsd, 1);
        stsd.write(box("mp4a", entry.toByteArray()));
        ByteArrayOutputStream stbl = new ByteArrayOutputStream();
        stbl.write(box("stsd", stsd.toByteArray()));
        stbl.write(emptyTable("stts"));
        stbl.write(emptyTable("stsc"));
        ByteArrayOutputStream stsz = new ByteArrayOutputStream();
        writeU32(stsz, 0); writeU32(stsz, 0); writeU32(stsz, 0);
        stbl.write(box("stsz", stsz.toByteArray()));
        stbl.write(emptyTable("stco"));
        ByteArrayOutputStream minf = new ByteArrayOutputStream();
        minf.write(box("smhd", smhd.toByteArray()));
        minf.write(box("dinf", dinf.toByteArray()));
        minf.write(box("stbl", stbl.toByteArray()));
        ByteArrayOutputStream mdia = new ByteArrayOutputStream();
        mdia.write(box("mdhd", mdhd.toByteArray()));
        mdia.write(box("hdlr", hdlr.toByteArray()));
        mdia.write(box("minf", minf.toByteArray()));
        ByteArrayOutputStream trak = new ByteArrayOutputStream();
        trak.write(box("tkhd", tkhd.toByteArray()));
        trak.write(box("mdia", mdia.toByteArray()));
        return box("trak", trak.toByteArray());
    }

    private static byte[] esds(byte[] asc) throws IOException {
        if (asc == null || asc.length == 0) asc = new byte[]{0x15, (byte) 0x88};
        ByteArrayOutputStream decSpecific = new ByteArrayOutputStream();
        decSpecific.write(0x05);
        decSpecific.write(asc.length);
        decSpecific.write(asc);
        ByteArrayOutputStream decConfig = new ByteArrayOutputStream();
        decConfig.write(0x04);
        decConfig.write(13 + decSpecific.size());
        decConfig.write(0x40); // MPEG-4 AAC
        decConfig.write(0x15); // audio stream
        decConfig.write(new byte[]{0, 0x10, 0}); // bufferSizeDB
        writeU32(decConfig, 64000);
        writeU32(decConfig, 64000);
        decConfig.write(decSpecific.toByteArray());
        ByteArrayOutputStream sl = new ByteArrayOutputStream();
        sl.write(0x06); sl.write(1); sl.write(0x02);
        ByteArrayOutputStream es = new ByteArrayOutputStream();
        writeU32(es, 0); // version/flags
        es.write(0x03);
        es.write(3 + decConfig.size() + sl.size());
        es.write(new byte[]{0, 2, 0}); // ES_ID=2, flags
        es.write(decConfig.toByteArray());
        es.write(sl.toByteArray());
        return es.toByteArray();
    }

    private static byte[] emptyTable(String type) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        writeU32(b, 0);
        writeU32(b, 0);
        return box(type, b.toByteArray());
    }

    // hvcC a partir dos conjuntos reais em banda. Os campos de perfil
    // vem do profile_tier_level do SPS (apos remover emulation
    // prevention): 1 byte ids + 1 perfil + 4 compat + 6 constraint
    // + 1 nivel = 13 bytes apos o cabecalho NAL de 2 bytes.
    static byte[] hvcC(byte[] vps, byte[] sps, byte[] pps) throws IOException {
        byte[] clean = removeEmulation(sps);
        int maxSub = clean.length > 2 ? ((clean[2] >> 1) & 0x7) : 0;
        int nesting = clean.length > 2 ? (clean[2] & 1) : 1;
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(1); // configurationVersion
        b.write(clean.length > 3 ? clean[3] : 1); // space/tier/profile
        for (int i = 0; i < 4; i++) b.write(clean.length > 4 + i ? clean[4 + i] : 0);
        for (int i = 0; i < 6; i++) b.write(clean.length > 8 + i ? clean[8 + i] : 0);
        b.write(clean.length > 14 ? clean[14] : 120); // level
        b.write(0xF0); b.write(0); // min_spatial_segmentation
        b.write(0xFC); // parallelismType
        b.write(0xFD); // chromaFormat=1
        b.write(0xF8); // bitDepthLumaMinus8=0
        b.write(0xF8); // bitDepthChromaMinus8=0
        b.write(0); b.write(0); // avgFrameRate
        b.write(((maxSub + 1) << 3) | (nesting << 2) | 3); // lengthSize=4
        b.write(3); // numOfArrays
        writeArray(b, 32, vps);
        writeArray(b, 33, sps);
        writeArray(b, 34, pps);
        return b.toByteArray();
    }

    private static void writeArray(ByteArrayOutputStream b, int type, byte[] nal)
            throws IOException {
        b.write(0x80 | type);
        b.write(0); b.write(1);
        if (nal == null) { b.write(0); b.write(0); return; }
        b.write((byte) (nal.length >> 8)); b.write((byte) nal.length);
        b.write(nal);
    }

    static byte[] avcC(byte[] sps, byte[] pps) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(1);
        b.write(sps != null && sps.length > 1 ? sps[1] : 66);
        b.write(sps != null && sps.length > 2 ? sps[2] : 0);
        b.write(sps != null && sps.length > 3 ? sps[3] : 30);
        b.write(0xFF); // lengthSizeMinusOne=3
        b.write(0xE1); // numSPS=1
        if (sps != null) {
            b.write((byte) (sps.length >> 8)); b.write((byte) sps.length);
            b.write(sps);
        }
        b.write(1); // numPPS
        if (pps != null) {
            b.write((byte) (pps.length >> 8)); b.write((byte) pps.length);
            b.write(pps);
        }
        return b.toByteArray();
    }

    private static byte[] removeEmulation(byte[] nal) {
        if (nal == null) return new byte[0];
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i < nal.length; i++) {
            if (i + 2 < nal.length && nal[i] == 0 && nal[i + 1] == 0
                    && nal[i + 2] == 3) {
                out.write(0); out.write(0); i += 2;
            } else out.write(nal[i]);
        }
        return out.toByteArray();
    }

    // ---------------- leitura/validacao ----------------
    public static class Sample {
        public int offset, size;
        public long ptsUs;
        public boolean key;
    }

    public static class Info {
        public boolean fragmented = false;
        public boolean hevc = true;
        public int width, height;
        public byte[] csd; // Annex-B VPS/SPS/PPS ou SPS/PPS
        public int fragments = 0;
        public long durationUs = 0;
        public long completeBytes = 0; // ate o fim do ultimo fragmento inteiro
        public long fileBytes = 0;
        public final List<Sample> samples = new ArrayList<Sample>();
        // v0.85: trilha de audio AAC (track 2), se houver.
        public final List<Sample> audioSamples = new ArrayList<Sample>();
        public int audioRate = 0;
        public int audioChannels = 0;
        public byte[] audioAsc = null;
        public boolean playable() { return fragmented && fragments > 0
                && !samples.isEmpty(); }
        // v0.31/v0.33: amostras intactas mas relogio quebrado nos
        // DOIS sentidos (campo: 961 amostras dur=1s/19s e depois
        // dur=86s/143s/217s para ~63s de parede). Essas cameras
        // gravam a ~15fps (66ms/amostra); media fora de
        // [40ms, 85ms] nao e o tempo real do segmento.
        // Duracao real do audio pela contagem de amostras AAC
        // (1024 amostras por quadro), sem confiar no PTS.
        public long audioDurationUs() {
            if (audioRate <= 0 || audioSamples.isEmpty()) return 0;
            return audioSamples.size() * 1024L * 1000000L / audioRate;
        }
        // Segmento a ~10fps (98ms/amostra) com video casando com
        // o audio NAO esta quebrado: e a camera entregando menos
        // quadros (campo 20/12/2026, canais 2 e 3: 660 amostras
        // em 65s de parede e 65s de audio). Recomprimir pra 15fps
        // nominais espremia o video pra 43s e o audio atrasava
        // sem parar. Coerente = media plausivel (30-150ms) e
        // video x audio dentro de max(4s, 15%).
        public boolean timingCoerenteComAudio() {
            long aud = audioDurationUs();
            if (aud <= 0 || samples.isEmpty()) return false;
            long porAmostra = durationUs / samples.size();
            if (porAmostra < 30000L || porAmostra > 150000L)
                return false;
            long tol = Math.max(4000000L, aud * 15 / 100);
            return Math.abs(durationUs - aud) <= tol;
        }
        public boolean brokenTiming() {
            if (timingCoerenteComAudio()) return false;
            return playable() && samples.size() > 90
                    && (durationUs < samples.size() * 40000L
                        || durationUs > samples.size() * 85000L);
        }
        public long nominalDurUs() { return 66666L; }
        // Alvo do reparo em memoria: com audio plausivel, espalha
        // o video pela duracao real do audio (completa o v1.20,
        // que so tinha corrigido o reparo do gravador). Audio
        // inflado demais (media fora de 30-150ms/amostra) nao
        // estica o video: cai no nominal de 15fps, como antes.
        // Sem audio, comportamento antigo intacto.
        public long targetNominalDurUs() {
            long aud = audioDurationUs();
            if (aud > 0 && !samples.isEmpty()) {
                long porAmostra = aud / samples.size();
                if (porAmostra >= 30000L && porAmostra <= 150000L)
                    return porAmostra;
            }
            return nominalDurUs();
        }
        public long correctedDurationUs() {
            return brokenTiming() ? samples.size() * targetNominalDurUs()
                    : durationUs;
        }
        public String detail() {
            return "fragmentado " + (hevc ? "H.265" : "H.264") + " "
                    + width + "x" + height + " fragmentos=" + fragments
                    + " amostras=" + samples.size()
                    + (audioRate > 0 ? " audio=AAC " + audioRate + "Hz x"
                            + audioChannels + " amostrasAudio="
                            + audioSamples.size() : " semAudio")
                    + " dur=" + (durationUs / 1000000) + "s"
                    + (brokenTiming() ? " TIMING-QUEBRADO durCorrigida="
                        + (correctedDurationUs() / 1000000) + "s" : "")
                    + (fileBytes > completeBytes
                        ? " caudaInterrompida=" + (fileBytes - completeBytes) + "B"
                        : "");
        }
    }

    public static Info parse(File f) {
        try {
            byte[] data = readAll(f);
            if (data == null) return new Info();
            return parse(data);
        } catch (Exception e) {
            return new Info();
        }
    }

    public static byte[] readAll(File f) throws IOException {
        if (f == null || !f.exists() || f.length() > 512L * 1024 * 1024)
            return null;
        FileInputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        } finally { in.close(); }
    }

    // Varre as caixas de topo; fragmento so conta se moof+mdat
    // estiverem inteiros no arquivo. Cauda truncada e ignorada --
    // e exatamente o caso da queda de energia.
    public static Info parse(byte[] d) {
        Info info = new Info();
        if (d == null) return info;
        info.fileBytes = d.length;
        long pos = 0;
        long pendingMoofEnd = -1;
        List<Sample> pendingSamples = null;
        List<Sample> pendingAudio = null;
        long pendingDurEnd = 0;
        while (pos + 8 <= d.length) {
            long size = u32(d, (int) pos);
            String type = typeAt(d, (int) pos);
            long header = 8;
            if (size == 1) {
                if (pos + 16 > d.length) break;
                size = u64(d, (int) pos + 8);
                header = 16;
            } else if (size == 0) size = d.length - pos;
            if (size < header) break;
            if (pos + size > d.length) break; // caixa truncada: para aqui
            int body = (int) (pos + header);
            int end = (int) (pos + size);
            if ("moov".equals(type)) {
                parseMoov(d, body, end, info);
                info.completeBytes = pos + size;
            } else if ("ftyp".equals(type)) {
                info.completeBytes = pos + size;
            } else if ("moof".equals(type)) {
                info.fragmented = true;
                pendingSamples = new ArrayList<Sample>();
                pendingAudio = new ArrayList<Sample>();
                pendingDurEnd = parseMoof(d, body, end, pos,
                        pendingSamples, pendingAudio, info);
                pendingMoofEnd = pos + size;
            } else if ("mdat".equals(type)) {
                if (pendingSamples != null && pendingMoofEnd == pos) {
                    boolean allInside = true;
                    for (Sample s : pendingSamples)
                        if (s.offset < body || s.offset + s.size > end)
                            allInside = false;
                    if (pendingAudio != null)
                        for (Sample s : pendingAudio)
                            if (s.offset < body || s.offset + s.size > end)
                                allInside = false;
                    if (allInside && !pendingSamples.isEmpty()) {
                        info.samples.addAll(pendingSamples);
                        if (pendingAudio != null)
                            info.audioSamples.addAll(pendingAudio);
                        info.fragments++;
                        if (pendingDurEnd > info.durationUs)
                            info.durationUs = pendingDurEnd;
                        info.completeBytes = pos + size;
                    }
                }
                pendingSamples = null;
                pendingAudio = null;
                pendingMoofEnd = -1;
            }
            pos += size;
        }
        if (info.fragments == 0) info.fragmented = hasMoof(d);
        return info;
    }

    // Reindexa em memoria: PTS sintetizado por indice de amostra.
    // Player e exportacao de trecho usam isto em segmento ja
    // gravado com relogio quebrado, sem tocar no arquivo (que pode
    // estar na pasta publica, sem escrita direta).
    public static boolean fixBrokenTiming(Info info) {
        if (info == null || !info.brokenTiming()) return false;
        long nominal = info.targetNominalDurUs();
        for (int i = 0; i < info.samples.size(); i++)
            info.samples.get(i).ptsUs = i * nominal;
        info.durationUs = info.samples.size() * nominal;
        return true;
    }

    // Reescreve o segmento com fragmentos/duracoes corretos a
    // partir das amostras intactas. Retorna o Info do novo arquivo
    // ou null se nao deu.
    public static Info rewriteTiming(byte[] data, Info info, File out) {
        return rewriteTiming(data, info, out, 0);
    }

    public static Info rewriteTiming(byte[] data, Info info, File out,
                                     long expectedWallMs) {
        try {
            HevcConfig cfg = HevcConfig.configFromAnnexB(info.csd, info.hevc);
            if (!cfg.complete(info.hevc)) return null;
            // v1.20: reparo usa o tempo de PAREDE real do segmento.
            // Antes assumia 15fps fixos: segmento de 61s com 610
            // amostras (camera entregou ~10fps) virava 40s e o
            // video tocava acelerado, com pulinhos (campo 14/12).
            long nominal = info.nominalDurUs();
            if (expectedWallMs > 0 && !info.samples.isEmpty()) {
                long porAmostra = expectedWallMs * 1000L
                        / info.samples.size();
                if (porAmostra >= 30000L && porAmostra <= 150000L)
                    nominal = porAmostra;
            }
            // v1.23: reparo PRESERVA o audio. Antes o Writer nascia
            // sem trilha de audio e todo segmento reparado saia
            // mudo (campo 15/12: 230 reparos na noite = gravacoes
            // sem audio). Audio ja vem com PTS de parede correto;
            // intercala pela linha do tempo nominal do video.
            boolean temAudio = info.audioRate > 0
                    && !info.audioSamples.isEmpty();
            Writer w = new Writer(out, info.hevc, cfg.vps, cfg.sps,
                    cfg.pps, info.width, info.height,
                    temAudio ? info.audioRate : 0,
                    temAudio ? info.audioChannels : 0,
                    temAudio ? info.audioAsc : null);
            java.util.List<Sample> aud = new java.util.ArrayList<Sample>(
                    info.audioSamples);
            java.util.Collections.sort(aud,
                    new java.util.Comparator<Sample>() {
                        @Override public int compare(Sample a, Sample b) {
                            return Long.compare(a.ptsUs, b.ptsUs);
                        }
                    });
            int ai = 0;
            for (int i = 0; i < info.samples.size(); i++) {
                while (ai < aud.size() && aud.get(ai).ptsUs <= i * nominal) {
                    Sample a = aud.get(ai++);
                    if (a.offset >= 0 && a.size > 0
                            && a.offset + a.size <= data.length) {
                        byte[] aac = new byte[a.size];
                        System.arraycopy(data, a.offset, aac, 0, a.size);
                        w.writeAudioSample(aac, a.ptsUs);
                    }
                }
                Sample s = info.samples.get(i);
                byte[] frame = sampleToAnnexB(data, s, info.hevc);
                if (frame.length == 0) continue;
                w.writeSample(frame, i * nominal, s.key);
            }
            while (ai < aud.size()) {
                Sample a = aud.get(ai++);
                if (a.offset >= 0 && a.size > 0
                        && a.offset + a.size <= data.length) {
                    byte[] aac = new byte[a.size];
                    System.arraycopy(data, a.offset, aac, 0, a.size);
                    w.writeAudioSample(aac, a.ptsUs);
                }
            }
            w.close();
            Info check = parse(out);
            boolean durOk = !check.brokenTiming()
                    || (expectedWallMs > 0 && Math.abs(
                            check.durationUs / 1000 - expectedWallMs)
                            <= Math.max(4000L, expectedWallMs * 15 / 100));
            return check.playable() && durOk ? check : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean hasMoof(byte[] d) {
        long pos = 0;
        while (pos + 8 <= d.length) {
            long size = u32(d, (int) pos);
            if (size < 8) break;
            if ("moof".equals(typeAt(d, (int) pos))) return true;
            if (pos + size > d.length) break;
            pos += size;
        }
        return false;
    }

    private static void parseMoov(byte[] d, int start, int end, Info info) {
        int p = start;
        while (p + 8 <= end) {
            long size = u32(d, p);
            String type = typeAt(d, p);
            if (size < 8 || p + size > end) break;
            int body = p + 8;
            int boxEnd = (int) (p + size);
            if ("trak".equals(type) || "mdia".equals(type)
                    || "minf".equals(type) || "stbl".equals(type)) {
                parseMoov(d, body, boxEnd, info);
            } else if ("stsd".equals(type)) {
                parseStsd(d, body, boxEnd, info);
            } else if ("mvex".equals(type)) {
                info.fragmented = true;
            }
            p += size;
        }
    }

    private static void parseStsd(byte[] d, int body, int end, Info info) {
        if (body + 8 > end) return;
        int count = (int) u32(d, body + 4);
        int p = body + 8;
        for (int i = 0; i < count && p + 8 <= end; i++) {
            long size = u32(d, p);
            String type = typeAt(d, p);
            if (size < 8) break;
            int entryEnd = (int) Math.min(end, p + size);
            if ("mp4a".equals(type)) {
                int body0 = p + 8;
                if (body0 + 28 <= entryEnd) {
                    info.audioChannels = u16(d, body0 + 16);
                    info.audioRate = (int) (u32(d, body0 + 24) >> 16);
                }
                int q = body0 + 28;
                while (q + 8 <= entryEnd) {
                    long cs = u32(d, q);
                    String ct = typeAt(d, q);
                    if (cs < 8) break;
                    if ("esds".equals(ct))
                        info.audioAsc = ascFromEsds(d, q + 8,
                                (int) Math.min(entryEnd, q + cs));
                    q += cs;
                }
            } else if ("hvc1".equals(type) || "hev1".equals(type)
                    || "avc1".equals(type)) {
                info.hevc = !"avc1".equals(type);
                if (p + 8 + 28 <= entryEnd) {
                    info.width = u16(d, p + 8 + 24);
                    info.height = u16(d, p + 8 + 26);
                }
                int q = p + 8 + 78;
                while (q + 8 <= entryEnd) {
                    long cs = u32(d, q);
                    String ct = typeAt(d, q);
                    if (cs < 8) break;
                    if ("hvcC".equals(ct))
                        info.csd = csdFromHvcC(d, q + 8, (int) (q + cs));
                    else if ("avcC".equals(ct))
                        info.csd = csdFromAvcC(d, q + 8, (int) (q + cs));
                    q += cs;
                }
            }
            p += size;
        }
    }

    private static byte[] ascFromEsds(byte[] d, int start, int end) {
        // procura o descritor 0x05 (DecoderSpecificInfo = ASC)
        for (int i = start; i + 2 < end; i++) {
            if ((d[i] & 0xFF) == 0x05) {
                int len = d[i + 1] & 0xFF;
                if (len > 0 && len <= 16 && i + 2 + len <= end) {
                    byte[] asc = new byte[len];
                    System.arraycopy(d, i + 2, asc, 0, len);
                    return asc;
                }
            }
        }
        return null;
    }

    private static byte[] csdFromHvcC(byte[] d, int start, int end) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int p = start + 22;
        if (p >= end) return null;
        int numArrays = d[p++] & 0xFF;
        for (int i = 0; i < numArrays && p + 3 <= end; i++) {
            p++;
            int count = u16(d, p); p += 2;
            for (int j = 0; j < count && p + 2 <= end; j++) {
                int n = u16(d, p); p += 2;
                if (p + n > end) break;
                try {
                    out.write(new byte[]{0, 0, 0, 1});
                    out.write(d, p, n);
                } catch (Exception ignored) {}
                p += n;
            }
        }
        return out.size() > 0 ? out.toByteArray() : null;
    }

    private static byte[] csdFromAvcC(byte[] d, int start, int end) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int p = start + 5;
        if (p >= end) return null;
        int numSps = d[p++] & 0x1F;
        for (int i = 0; i < numSps && p + 2 <= end; i++) {
            int n = u16(d, p); p += 2;
            try {
                out.write(new byte[]{0, 0, 0, 1});
                out.write(d, p, Math.min(n, end - p));
            } catch (Exception ignored) {}
            p += n;
        }
        if (p < end) {
            int numPps = d[p++] & 0xFF;
            for (int i = 0; i < numPps && p + 2 <= end; i++) {
                int n = u16(d, p); p += 2;
                try {
                    out.write(new byte[]{0, 0, 0, 1});
                    out.write(d, p, Math.min(n, end - p));
                } catch (Exception ignored) {}
                p += n;
            }
        }
        return out.size() > 0 ? out.toByteArray() : null;
    }

    // Le traf/tfdt/trun; retorna o fim (pts+duracao) do fragmento.
    private static long parseMoof(byte[] d, int start, int end, long moofPos,
                                  List<Sample> out, List<Sample> audioOut,
                                  Info info) {
        long baseDecode = 0;
        long durEndUs = 0;
        int p = start;
        while (p + 8 <= end) {
            long size = u32(d, p);
            String type = typeAt(d, p);
            if (size < 8 || p + size > end) break;
            int body = p + 8;
            int boxEnd = (int) (p + size);
            if ("traf".equals(type)) {
                int trackId = 1;
                long trafBase = 0;
                int q = body;
                while (q + 8 <= boxEnd) {
                    long qs = u32(d, q);
                    String qt = typeAt(d, q);
                    if (qs < 8 || q + qs > boxEnd) break;
                    int qb = q + 8;
                    if ("tfhd".equals(qt)) {
                        trackId = (int) u32(d, qb + 4);
                    } else if ("tfdt".equals(qt)) {
                        int version = d[qb] & 0xFF;
                        trafBase = version == 1 ? u64(d, qb + 4)
                                : u32(d, qb + 4);
                        baseDecode = trafBase;
                    } else if ("trun".equals(qt)) {
                        boolean audio = trackId == 2;
                        int timescale = audio && info.audioRate > 0
                                ? info.audioRate : TIMESCALE;
                        long e2 = parseTrun(d, qb, (int) (q + qs),
                                moofPos, trafBase,
                                audio ? audioOut : out, timescale);
                        if (!audio && e2 > durEndUs) durEndUs = e2;
                    }
                    q += qs;
                }
            }
            p += size;
        }
        return durEndUs;
    }

    private static long parseTrun(byte[] d, int body, int end, long moofPos,
                                  long baseDecode, List<Sample> out,
                                  int timescale) {
        long flags = u32(d, body) & 0xFFFFFF;
        int count = (int) u32(d, body + 4);
        int p = body + 8;
        long dataOffset = -1;
        if ((flags & 0x000001) != 0) { dataOffset = (int) u32(d, p); p += 4; }
        if ((flags & 0x000004) != 0) p += 4; // first-sample-flags
        boolean hasDur = (flags & 0x000100) != 0;
        boolean hasSize = (flags & 0x000200) != 0;
        boolean hasFlags = (flags & 0x000400) != 0;
        boolean hasCto = (flags & 0x000800) != 0;
        long offset = dataOffset >= 0 ? moofPos + dataOffset : 0;
        long decode = baseDecode;
        long durEnd = 0;
        for (int i = 0; i < count && p + 4 <= end; i++) {
            long dur = 0;
            int size = 0;
            long sflags = 0x01810000L;
            if (hasDur) { dur = u32(d, p); p += 4; }
            if (hasSize) { size = (int) u32(d, p); p += 4; }
            if (hasFlags) { sflags = u32(d, p); p += 4; }
            if (hasCto) p += 4;
            Sample s = new Sample();
            s.offset = (int) offset;
            s.size = size;
            s.ptsUs = decode * 1000000L / timescale;
            s.key = (sflags & 0x00010000L) == 0;
            out.add(s);
            offset += size;
            decode += dur;
            long endUs = decode * 1000000L / timescale;
            if (endUs > durEnd) durEnd = endUs;
        }
        return durEnd;
    }

    // v0.40: IDR de verdade nas amostras. A varredura anterior
    // contava qualquer NAL com tipo 5 e achou "IDR=17" num
    // segmento da camera 4 gravado com chave=0 (intra-refresh,
    // nenhum IDR): o player confiou, pre-roll virou ~0 e a tela
    // verde voltou. Agora a amostra so conta se o AVCC fechar
    // EXATO (comprimentos somam o tamanho da amostra), o IDR for
    // o primeiro slice, com nal_ref_idc != 0, tamanho plausivel e
    // cabecalho de slice valido (first_mb_in_slice=0,
    // slice_type I=2/7, pps_id pequeno). FU-A (28) vale pelo tipo
    // INTERNO do FU header, nunca pelo 28. SPS/PPS/SEI/AUD antes
    // do slice sao ignorados.
    public static String lastKeyframeScanDetail = "";
    // v0.43: indices das amostras-chave verdadeiras (H.265:
    // primeiro slice BLA/IDR/CRA NAL 16-21, AVCC exato).
    public static final java.util.List<Integer> lastKeyframeIndices =
            new ArrayList<Integer>();

    public static List<Long> trueKeyframePts(byte[] d, Info info) {
        List<Long> out = new ArrayList<Long>();
        lastKeyframeScanDetail = "";
        lastKeyframeIndices.clear();
        if (d == null || info == null) return out;
        // v0.42: campo IDR=4 num segmento chave=0 -- fragmentos
        // falsos (split em start-code embutido no slice) passavam
        // no cabecalho basico. IDR de verdade tem frame_num=0
        // (bits apos pps_id, largura do SPS) e idr_pic_id ue(v).
        int log2MaxFrameNum = info.hevc ? 0
                : spsLog2MaxFrameNum(info.csd);
        StringBuilder detail = new StringBuilder();
        int cand = 0;
        for (int si = 0; si < info.samples.size(); si++) {
            Sample sm = info.samples.get(si);
            int p = sm.offset;
            int end = Math.min(d.length, sm.offset + sm.size);
            boolean exact = sm.size > 0 && end == sm.offset + sm.size;
            boolean sawSlice = false;
            boolean idr = false;
            boolean badPrefix = false;
            while (exact && p < end) {
                if (p + 4 > end) { exact = false; break; }
                long n = u32(d, p);
                p += 4;
                if (n <= 0 || p + n > end) { exact = false; break; }
                int hdr = d[p] & 0xFF;
                if (info.hevc) {
                    int t = (hdr >> 1) & 0x3F;
                    if (t >= 16 && t <= 21 && !sawSlice) idr = true;
                    if (t <= 21) sawSlice = true;
                } else {
                    if ((hdr & 0x80) != 0) { exact = false; break; }
                    int t = hdr & 0x1F;
                    if (t == 28) { // FU-A: vale o tipo interno
                        if (n >= 2) {
                            int fu = d[p + 1] & 0xFF;
                            int inner = fu & 0x1F;
                            if (inner == 5 && (fu & 0x80) != 0 && !sawSlice
                                    && !badPrefix
                                    && (hdr & 0x60) != 0 && n >= 16
                                    && validIdrSliceHeader(d, p + 2,
                                            (int) (p + n), log2MaxFrameNum))
                                idr = true;
                            else if (inner == 5 && cand < 8) {
                                cand++;
                                detail.append(" [amostra ").append(si)
                                    .append(" FU5 n=").append(n)
                                    .append(" sawSlice=").append(sawSlice)
                                    .append(" badPrefix=").append(badPrefix)
                                    .append(" hdrOk=").append(
                                        validIdrSliceHeader(d, p + 2,
                                            (int) (p + n), log2MaxFrameNum))
                                    .append("] rejeitado");
                            }
                            if (inner == 1 || inner == 5) sawSlice = true;
                        }
                    } else if (t == 5) {
                        if (!sawSlice && !badPrefix
                                && (hdr & 0x60) != 0 && n >= 16
                                && validIdrSliceHeader(d, p + 1,
                                        (int) (p + n), log2MaxFrameNum))
                            idr = true;
                        else if (cand < 8) {
                            cand++;
                            detail.append(" [amostra ").append(si)
                                .append(" tipo5 n=").append(n)
                                .append(" sawSlice=").append(sawSlice)
                                .append(" badPrefix=").append(badPrefix)
                                .append(" hdrOk=").append(
                                    validIdrSliceHeader(d, p + 1,
                                        (int) (p + n), log2MaxFrameNum))
                                .append("] rejeitado");
                        }
                        sawSlice = true;
                    } else if (t == 1) {
                        sawSlice = true;
                    } else if (t != 6 && t != 7 && t != 8 && t != 9) {
                        // NAL estranho antes do slice: fragmento
                        // falso de split, nao access unit limpo.
                        if (!sawSlice) badPrefix = true;
                    }
                }
                p += n;
            }
            if (exact && p == end && idr) {
                out.add(sm.ptsUs);
                lastKeyframeIndices.add(si);
                if (cand < 8) {
                    cand++;
                    detail.append(" [amostra ").append(si)
                        .append(" pts=").append(sm.ptsUs / 1000000)
                        .append("s] IDR aceito");
                }
            }
        }
        lastKeyframeScanDetail = detail.toString();
        return out;
    }

    // log2_max_frame_num do SPS (Annex-B do csd): profile_idc,
    // flags, level, sps_id ue, [chroma/bitdepth se perfil alto],
    // log2_max_frame_num_minus4 ue. Retorna 4..16 ou 0 se falhar.
    private static int spsLog2MaxFrameNum(byte[] csd) {
        try {
            if (csd == null) return 0;
            for (byte[] nal : HevcConfig.splitAnnexB(csd)) {
                if (nal.length < 4 || (nal[0] & 0x1F) != 7) continue;
                ByteArrayOutputStream clean = new ByteArrayOutputStream();
                for (int i = 1; i < nal.length; i++) {
                    if (i + 2 < nal.length && nal[i] == 0
                            && nal[i + 1] == 0 && nal[i + 2] == 3) {
                        clean.write(0); clean.write(0); i += 2;
                    } else clean.write(nal[i]);
                }
                byte[] r = clean.toByteArray();
                if (r.length < 4) return 0;
                int profile = r[0] & 0xFF;
                int[] pos = {24}; // profile+flags+level
                if (ue(r, pos) < 0) return 0; // sps_id
                if (profile == 100 || profile == 110 || profile == 122
                        || profile == 244 || profile == 44
                        || profile == 83 || profile == 86
                        || profile == 118 || profile == 128
                        || profile == 138 || profile == 139
                        || profile == 134 || profile == 135) {
                    int chroma = ue(r, pos);
                    if (chroma == 3) pos[0]++; // separate_colour_plane
                    if (ue(r, pos) < 0) return 0; // bit_depth_luma-8
                    if (ue(r, pos) < 0) return 0; // bit_depth_chroma-8
                    pos[0]++; // qpprime_y_zero_transform_bypass
                    int scaling = (r[pos[0] / 8]
                            >> (7 - pos[0] % 8)) & 1;
                    pos[0]++;
                    if (scaling != 0) return 0; // raro; nao arrisca
                }
                int minus4 = ue(r, pos);
                if (minus4 < 0 || minus4 > 12) return 0;
                return minus4 + 4;
            }
        } catch (Exception ignored) {}
        return 0;
    }

    // Cabecalho de slice H.264 (RBSP sem emulation prevention):
    // first_mb_in_slice ue(v)=0, slice_type ue(v) I (2 ou 7),
    // pic_parameter_set_id ue(v) pequeno. Fragmento falso de
    // slice (split em start-code embutido) nao passa nisso.
    private static boolean validIdrSliceHeader(byte[] d, int start,
            int end, int log2MaxFrameNum) {
        try {
            ByteArrayOutputStream clean = new ByteArrayOutputStream();
            for (int i = start; i < end && clean.size() < 16; i++) {
                if (i + 2 < end && d[i] == 0 && d[i + 1] == 0
                        && d[i + 2] == 3) {
                    clean.write(0); clean.write(0); i += 2;
                } else clean.write(d[i]);
            }
            byte[] rbsp = clean.toByteArray();
            int[] pos = {0};
            int firstMb = ue(rbsp, pos);
            int sliceType = ue(rbsp, pos);
            int ppsId = ue(rbsp, pos);
            if (firstMb != 0 || (sliceType != 2 && sliceType != 7)
                    || ppsId < 0 || ppsId > 3) return false;
            // v0.42: frame_num (largura do SPS) de IDR e 0 e vem
            // idr_pic_id ue(v) em seguida. Fragmento falso quase
            // nunca acerta os dois. Sem SPS legivel, mantem o
            // criterio anterior (nao piora camera normal).
            if (log2MaxFrameNum >= 4) {
                int frameNum = 0;
                for (int i = 0; i < log2MaxFrameNum; i++) {
                    int byteIdx = pos[0] / 8;
                    if (byteIdx >= rbsp.length) return false;
                    frameNum = (frameNum << 1)
                            | ((rbsp[byteIdx] >> (7 - pos[0] % 8)) & 1);
                    pos[0]++;
                }
                if (frameNum != 0) return false;
                int idrPicId = ue(rbsp, pos);
                if (idrPicId < 0 || idrPicId > 65535) return false;
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static int ue(byte[] d, int[] pos) {
        int zeros = 0;
        while (true) {
            int byteIdx = pos[0] / 8;
            if (byteIdx >= d.length) return -1;
            int bit = (d[byteIdx] >> (7 - pos[0] % 8)) & 1;
            pos[0]++;
            if (bit == 1) break;
            if (++zeros > 16) return -1;
        }
        int value = (1 << zeros) - 1;
        for (int i = 0; i < zeros; i++) {
            int byteIdx = pos[0] / 8;
            if (byteIdx >= d.length) return -1;
            value += ((d[byteIdx] >> (7 - pos[0] % 8)) & 1)
                    << (zeros - 1 - i);
            pos[0]++;
        }
        return value;
    }

    // Amostra length-prefixed -> Annex-B limpo para o MediaCodec.
    public static byte[] sampleToAnnexB(byte[] d, Sample s, boolean hevc) {
        ByteArrayOutputStream frame = new ByteArrayOutputStream();
        int p = s.offset;
        int end = Math.min(d.length, s.offset + s.size);
        while (p + 4 <= end) {
            int n = (int) u32(d, p);
            p += 4;
            if (n <= 0 || p + n > end) break;
            try {
                frame.write(new byte[]{0, 0, 0, 1});
                frame.write(d, p, n);
            } catch (Exception ignored) {}
            p += n;
        }
        return HevcConfig.stripForMuxer(frame.toByteArray(), hevc);
    }

    // ---------------- utilidades de caixa ----------------
    private static byte[] box(String type, byte[] body) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        writeBoxHeader(b, body.length + 8L, type);
        b.write(body);
        return b.toByteArray();
    }

    private static void writeBoxHeader(ByteArrayOutputStream b, long size,
                                       String type) throws IOException {
        writeU32(b, size);
        b.write(type.getBytes("US-ASCII"));
    }

    private static void writeU32(ByteArrayOutputStream b, long v) {
        b.write((byte) (v >> 24));
        b.write((byte) (v >> 16));
        b.write((byte) (v >> 8));
        b.write((byte) v);
    }

    private static void writeU64(ByteArrayOutputStream b, long v) {
        writeU32(b, v >> 32);
        writeU32(b, v);
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = new byte[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    private static long u32(byte[] d, int o) {
        if (o < 0 || o + 4 > d.length) return 0;
        return ((long) (d[o] & 0xFF) << 24) | ((d[o + 1] & 0xFF) << 16)
                | ((d[o + 2] & 0xFF) << 8) | (d[o + 3] & 0xFF);
    }

    private static long u64(byte[] d, int o) {
        return (u32(d, o) << 32) | u32(d, o + 4);
    }

    private static int u16(byte[] d, int o) {
        if (o < 0 || o + 2 > d.length) return 0;
        return ((d[o] & 0xFF) << 8) | (d[o + 1] & 0xFF);
    }

    private static String typeAt(byte[] d, int boxPos) {
        try {
            return new String(d, boxPos + 4, 4, "US-ASCII");
        } catch (Exception e) {
            return "";
        }
    }
}
