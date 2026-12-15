package com.christian.nvcat.viewer;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

// Conjuntos de parametros H.264/H.265 (VPS/SPS/PPS) extraidos do SDP
// (sprop-*) e/ou em banda no fluxo Annex-B. Sem dependencias Android:
// testavel fora do aparelho com um fluxo HEVC sintetico.
//
// Causa do bug v0.7 (log 13/12/2026, camera .33): o SDP trazia so
// sprop-sps/sprop-pps (vps=false) e o VPS (NAL 32) vinha em banda,
// mas o player configurava o MediaCodec antes de ve-lo e nunca era
// avisado. O decoder MediaTek aceitava a config e nao produzia
// nenhum quadro (entraram centenas, sairam 0, reset em loop).
// Regra v0.8: HEVC so configura com VPS+SPS+PPS completos.
public class HevcConfig {
    public byte[] vps, sps, pps;

    public boolean complete(boolean hevc) {
        return hevc ? (vps != null && sps != null && pps != null)
                : (sps != null && pps != null);
    }

    public String describe() {
        return "vps=" + (vps != null) + " sps=" + (sps != null)
                + " pps=" + (pps != null);
    }

    // Incorpora conjuntos vindos do SDP sem apagar os ja conhecidos.
    public boolean merge(byte[] v, byte[] s, byte[] p) {
        boolean changed = false;
        if (v != null && !Arrays.equals(v, vps)) { vps = v; changed = true; }
        if (s != null && !Arrays.equals(s, sps)) { sps = s; changed = true; }
        if (p != null && !Arrays.equals(p, pps)) { pps = p; changed = true; }
        return changed;
    }

    // Varre um access unit Annex-B e captura VPS(32)/SPS(33)/PPS(34)
    // do HEVC ou SPS(7)/PPS(8) do H.264. Retorna true se algo mudou.
    public boolean extractFromAnnexB(byte[] frame, boolean hevc) {
        if (frame == null) return false;
        boolean changed = false;
        for (byte[] nal : splitAnnexB(frame)) {
            if (nal.length == 0) continue;
            int t = nalType(nal, hevc);
            if (hevc && t == 32 && !Arrays.equals(nal, vps)) { vps = nal; changed = true; }
            else if (hevc && t == 33 && !Arrays.equals(nal, sps)) { sps = nal; changed = true; }
            else if (hevc && t == 34 && !Arrays.equals(nal, pps)) { pps = nal; changed = true; }
            else if (!hevc && t == 7 && !Arrays.equals(nal, sps)) { sps = nal; changed = true; }
            else if (!hevc && t == 8 && !Arrays.equals(nal, pps)) { pps = nal; changed = true; }
        }
        return changed;
    }

    // csd-0 do MediaCodec: VPS+SPS+PPS em Annex-B, nesta ordem.
    public byte[] csd0(boolean hevc) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            if (hevc && vps != null) out.write(annexB(vps));
            if (sps != null) out.write(annexB(sps));
            if (pps != null) out.write(annexB(pps));
        } catch (Exception ignored) {}
        return out.toByteArray();
    }

    // Quadro-chave pronto para o decoder: conjuntos de parametros
    // canonicos primeiro, depois o access unit sem duplicar os
    // conjuntos que ja vieram em banda.
    public byte[] keyFrameWithConfig(byte[] frame, boolean hevc) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            out.write(csd0(hevc));
            for (byte[] nal : splitAnnexB(frame)) {
                int t = nalType(nal, hevc);
                boolean param = hevc ? (t == 32 || t == 33 || t == 34)
                        : (t == 7 || t == 8);
                if (!param) out.write(annexB(nal));
            }
        } catch (Exception ignored) {}
        return out.toByteArray();
    }

    public static int nalType(byte[] nal, boolean hevc) {
        if (nal == null || nal.length == 0) return -1;
        return hevc ? ((nal[0] >> 1) & 0x3F) : (nal[0] & 0x1F);
    }

    public static boolean isKeyNal(int t, boolean hevc) {
        // HEVC: BLA(16,17,18), IDR(19,20), CRA(21). H.264: IDR(5).
        return hevc ? (t >= 16 && t <= 21) : t == 5;
    }

    public static List<byte[]> splitAnnexB(byte[] data) {
        List<byte[]> out = new ArrayList<byte[]>();
        if (data == null) return out;
        int i = 0;
        int nalStart = -1;
        while (i + 3 <= data.length) {
            boolean sc4 = i + 4 <= data.length && data[i] == 0 && data[i + 1] == 0
                    && data[i + 2] == 0 && data[i + 3] == 1;
            boolean sc3 = data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 1;
            if (sc4 || sc3) {
                if (nalStart >= 0 && i > nalStart)
                    out.add(Arrays.copyOfRange(data, nalStart, i));
                i += sc4 ? 4 : 3;
                nalStart = i;
            } else {
                i++;
            }
        }
        if (nalStart >= 0 && nalStart < data.length)
            out.add(Arrays.copyOfRange(data, nalStart, data.length));
        return out;
    }

    public static byte[] annexB(byte[] nal) {
        byte[] out = new byte[nal.length + 4];
        out[3] = 1;
        System.arraycopy(nal, 0, out, 4, nal.length);
        return out;
    }

    // Dimensoes reais do SPS H.265. O SDP da camera declara
    // 1280x720, mas o stream principal e 1920x1080 (formato de
    // saida do decoder no log 13/12/2026) -- o MP4 nascia com a
    // trilha declarada 720p e amostras 1080p, e o MediaPlayer
    // recusava o segmento (erro 1/-2147483648). SPS manda.
    public static int[] parseHevcSpsDimensions(byte[] sps) {
        // Encoders divergem nos bits reservados de sub-camada do
        // profile_tier_level (x265 nao os escreve como a leitura
        // literal da norma sugere): tenta as duas leituras e fica
        // com a dimensao plausivel.
        int[] a = tryParseHevcSps(sps, false);
        if (plausible(a)) return a;
        int[] b = tryParseHevcSps(sps, true);
        if (plausible(b)) return b;
        return a[0] > 0 ? a : b;
    }

    private static boolean plausible(int[] wh) {
        return wh[0] >= 176 && wh[1] >= 144 && wh[0] <= 7680 && wh[1] <= 4320
                && wh[0] % 8 == 0 && wh[1] % 8 == 0;
    }

    private static int[] tryParseHevcSps(byte[] sps, boolean skipReserved) {
        try {
            if (sps == null || sps.length < 4) return new int[]{0, 0};
            // remove emulation prevention e o cabecalho NAL de 2 bytes
            ByteArrayOutputStream clean = new ByteArrayOutputStream();
            for (int i = 2; i < sps.length; i++) {
                if (i + 2 < sps.length && sps[i] == 0 && sps[i + 1] == 0 && sps[i + 2] == 3) {
                    clean.write(0); clean.write(0); i += 2;
                } else clean.write(sps[i]);
            }
            Bits br = new Bits(clean.toByteArray());
            br.u(4); // sps_video_parameter_set_id
            int maxSub = br.u(3); // sps_max_sub_layers_minus1
            br.u(1); // sps_temporal_id_nesting_flag
            // profile_tier_level(1, maxSub)
            br.u(2); br.u(1); br.u(5); // space, tier, profile_idc
            br.u(32); // profile_compatibility_flags
            br.u(4); // progressive/interlaced/non-packed/frame-only
            br.u(32); br.u(12); // reserved_zero_44bits
            br.u(8); // general_level_idc
            boolean[] subProfile = new boolean[8];
            boolean[] subLevel = new boolean[8];
            for (int i = 0; i < maxSub; i++) {
                subProfile[i] = br.u(1) == 1;
                subLevel[i] = br.u(1) == 1;
            }
            if (skipReserved && maxSub < 8) br.u(2 * (8 - maxSub));
            for (int i = 0; i < maxSub; i++) {
                if (subProfile[i]) {
                    br.u(2); br.u(1); br.u(5); br.u(32); br.u(4);
                    br.u(32); br.u(12);
                }
                if (subLevel[i]) br.u(8);
            }
            br.ue(); // sps_seq_parameter_set_id
            int chroma = br.ue();
            if (chroma == 3) br.u(1); // separate_colour_plane_flag
            int width = br.ue();
            int height = br.ue();
            if (br.u(1) == 1) { // conformance_window_flag
                int left = br.ue(), right = br.ue();
                int top = br.ue(), bottom = br.ue();
                int subW = (chroma == 1 || chroma == 2) ? 2 : 1;
                int subH = chroma == 1 ? 2 : 1;
                width -= (left + right) * subW;
                height -= (top + bottom) * subH;
            }
            if (width <= 0 || height <= 0 || width > 8192 || height > 8192)
                return new int[]{0, 0};
            return new int[]{width, height};
        } catch (Exception e) {
            return new int[]{0, 0};
        }
    }

    private static class Bits {
        private final byte[] data;
        private int pos = 0;
        Bits(byte[] data) { this.data = data; }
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
    }

    // Amostra pronta para o MediaMuxer/MP4: Annex-B SEM conjuntos de
    // parametros (eles vivem no hvcC/avcC via csd), sem AUD e sem
    // filler. Parametro repetido dentro da amostra confunde alguns
    // extratores/decoders; o padrao MP4 e so no cabecalho.
    public static byte[] stripForMuxer(byte[] frameAnnexB, boolean hevc) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] nal : splitAnnexB(frameAnnexB)) {
            if (nal.length == 0) continue;
            int t = nalType(nal, hevc);
            if (hevc && (t == 32 || t == 33 || t == 34 || t == 35 || t == 38)) continue;
            if (!hevc && (t == 7 || t == 8 || t == 9 || t == 12)) continue;
            try { out.write(annexB(nal)); } catch (Exception ignored) {}
        }
        return out.toByteArray();
    }

    // Normaliza uma amostra vinda de MP4 (length-prefixed de 4 bytes,
    // como o MediaExtractor entrega, ou Annex-B) para Annex-B limpo.
    public static byte[] normalizeSampleToAnnexB(byte[] sample, boolean hevc) {
        if (sample == null || sample.length == 0) return new byte[0];
        boolean annexB = sample.length >= 4 && sample[0] == 0 && sample[1] == 0
                && (sample[2] == 1 || (sample[2] == 0 && sample[3] == 1));
        if (annexB) return stripForMuxer(sample, hevc);
        ByteArrayOutputStream frame = new ByteArrayOutputStream();
        int p = 0;
        while (p + 4 <= sample.length) {
            int n = ((sample[p] & 0xFF) << 24) | ((sample[p + 1] & 0xFF) << 16)
                    | ((sample[p + 2] & 0xFF) << 8) | (sample[p + 3] & 0xFF);
            p += 4;
            if (n <= 0 || p + n > sample.length) break;
            try {
                frame.write(new byte[]{0, 0, 0, 1});
                frame.write(sample, p, n);
            } catch (Exception ignored) {}
            p += n;
        }
        if (frame.size() == 0) return stripForMuxer(sample, hevc);
        return stripForMuxer(frame.toByteArray(), hevc);
    }

    // Conjuntos de parametros dentro de uma amostra/csd Annex-B.
    public static HevcConfig configFromAnnexB(byte[] data, boolean hevc) {
        HevcConfig c = new HevcConfig();
        c.extractFromAnnexB(data, hevc);
        return c;
    }
}
