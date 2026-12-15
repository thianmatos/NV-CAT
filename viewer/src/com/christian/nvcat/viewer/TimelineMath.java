package com.christian.nvcat.viewer;

import java.util.ArrayList;
import java.util.List;

// Matematica pura da linha do tempo (v0.28, estilo Yoosee):
// faixas de gravacao do dia, buracos vazios, janela com zoom e
// encaixe do horario tocado no segmento certo. Sem Android aqui
// para poder testar fora do aparelho.
public class TimelineMath {
    public static class Band {
        public long start;
        public long end;
        public boolean live;
        public Band(long s, long e, boolean l) { start = s; end = e; live = l; }
    }

    public static final long[] ZOOM_LEVELS = {
            24L * 3600000L, 6L * 3600000L, 3600000L, 10L * 60000L
    };

    // Junta segmentos vizinhos numa faixa continua quando o buraco
    // entre eles e pequeno (troca de segmento ~poucos segundos).
    // Buraco maior continua buraco: camera caiu/gravacao desligada.
    public static List<Band> merge(long[] starts, long[] ends,
                                   boolean[] live, long gapToleranceMs) {
        List<Band> out = new ArrayList<Band>();
        for (int i = 0; i < starts.length; i++) {
            long s = starts[i];
            long e = Math.max(ends[i], s + 1000);
            if (!out.isEmpty()) {
                Band last = out.get(out.size() - 1);
                if (s - last.end <= gapToleranceMs) {
                    if (e > last.end) last.end = e;
                    if (live[i]) last.live = true;
                    continue;
                }
            }
            out.add(new Band(s, e, live[i]));
        }
        return out;
    }

    // Janela [windowStart, +windowDur) sempre dentro do dia.
    public static long clampWindowStart(long dayStart, long windowStart,
                                        long windowDur) {
        long dayEnd = dayStart + 24L * 3600000L;
        if (windowDur >= 24L * 3600000L) return dayStart;
        if (windowStart < dayStart) return dayStart;
        if (windowStart + windowDur > dayEnd) return dayEnd - windowDur;
        return windowStart;
    }

    public static long clampZoom(long windowDur) {
        // v0.36: zoom so nos niveis discretos 24h/6h/1h/10min.
        // A pinca continua gerava janelas tipo 11h (foto 13/12),
        // com rotulo inesperado e marcas apertadas.
        long best = ZOOM_LEVELS[0];
        double bestDist = Double.MAX_VALUE;
        for (long level : ZOOM_LEVELS) {
            double dist = Math.abs(Math.log((double) windowDur / level));
            if (dist < bestDist) { bestDist = dist; best = level; }
        }
        return best;
    }

    // Proximo nivel de zoom (dir>0 aproxima, dir<0 afasta).
    public static long zoomStep(long windowDur, int dir) {
        if (dir > 0) {
            // Niveis em ordem decrescente: o primeiro menor que a
            // janela atual e o proximo zoom (24h->6h->1h->10min).
            for (int i = 0; i < ZOOM_LEVELS.length; i++)
                if (ZOOM_LEVELS[i] < windowDur - 1000) return ZOOM_LEVELS[i];
            return ZOOM_LEVELS[ZOOM_LEVELS.length - 1];
        }
        for (int i = ZOOM_LEVELS.length - 1; i >= 0; i--)
            if (ZOOM_LEVELS[i] > windowDur + 1000) return ZOOM_LEVELS[i];
        return ZOOM_LEVELS[0];
    }

    // Indice do segmento que contem o horario; se caiu num buraco,
    // o proximo segmento (pula para onde ha gravacao); se passou do
    // fim, o ultimo. -1 se nao ha segmento nenhum.
    public static int snapToSegment(long time, long[] starts, long[] ends) {
        if (starts.length == 0) return -1;
        for (int i = 0; i < starts.length; i++) {
            if (time < starts[i]) return i;
            if (time <= ends[i]) return i;
        }
        return starts.length - 1;
    }

    public static boolean inGap(long time, long[] starts, long[] ends) {
        for (int i = 0; i < starts.length; i++)
            if (time >= starts[i] && time <= ends[i]) return false;
        return true;
    }

    // Espacamento das marcas de relogio conforme o zoom.
    public static long tickStep(long windowDur) {
        if (windowDur > 12L * 3600000L) return 6L * 3600000L;
        if (windowDur > 3L * 3600000L) return 3600000L;
        if (windowDur > 30L * 60000L) return 10L * 60000L;
        return 2L * 60000L;
    }

    public static String zoomLabel(long windowDur) {
        if (windowDur >= 23L * 3600000L) return "24h";
        if (windowDur >= 3600000L) {
            long h = Math.round(windowDur / 3600000.0);
            return h + "h";
        }
        return Math.round(windowDur / 60000.0) + "min";
    }
}
