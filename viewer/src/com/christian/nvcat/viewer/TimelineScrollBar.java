package com.christian.nvcat.viewer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

// v1.09-teste: barra de rolagem horizontal da linha do tempo
// (pedido do Christian 14/12: "uma barra scroll em baixo pra
// deslizar a Timeline da esquerda pra direita e da direita pra
// esquerda, ao lado dos botoes de zoom").
//
// O trilho representa o dia inteiro (24h); o polegar tem o
// tamanho proporcional a janela visivel (zoom 24h = trilho
// inteiro, 10min = polegarzinho) e a posicao proporcional ao
// inicio da janela (so como referencia de onde a janela esta
// no dia).
//
// v1.10-teste: o arrasto virou PUXADOR relativo (campo 14/12
// 13:24: "o scroll ta muito sensivel... funcionar como um
// puxador ao inves de puxar a timeline inteira de uma vez,
// tipo ir scrollando a tela, puxadas a puxadas"). Antes a
// posicao absoluta do polegar mapeava o dia inteiro: um
// arrastozinho no zoom 10min pulava horas. Agora vale o
// DESLOCAMENTO do dedo: puxar o trilho inteiro anda ~3
// janelas (10min -> ~30min por puxada cheia; 1h -> ~3h;
// 6h -> 1 janela), soltou e puxou de novo continua andando.
// Tocar no trilho nao teleporta: um toque fora do polegar
// anda meia janela na direcao do toque. Marcador no meio do
// trilho mostra o meio do dia (quando o polegar cruza ele,
// a janela esta no meio do dia). Deslizar a janela nao busca
// reproducao -- quem decide assistir e o toque na timeline
// da reproducao ou o botao "Reproduzir Gravação" nas
// Gravacoes.
public class TimelineScrollBar extends View {
    private TimelineView timeline;
    private int trackColor = Color.rgb(190, 216, 242);
    private int thumbColor = Color.rgb(37, 99, 235);
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private boolean dragging = false;
    // v1.10-teste: puxador relativo -- guarda onde o dedo
    // pousou e onde a janela estava; o deslocamento do dedo
    // (nao a posicao absoluta) move a janela.
    private float dragStartX = 0f;
    private long dragStartWindow = 0L;
    private boolean dragOnThumb = false;

    public TimelineScrollBar(Context ctx) {
        super(ctx);
        setFocusable(true);
        setFocusableInTouchMode(false);
        setContentDescription("Puxador da linha do tempo. "
                + "Puxe para deslizar pelo dia, puxada a puxada.");
    }

    public void bind(TimelineView tl, int track, int thumb) {
        timeline = tl;
        trackColor = track;
        thumbColor = thumb;
        if (tl != null) tl.setScrollBar(this);
        invalidate();
    }

    private float density() {
        return getResources().getDisplayMetrics().density;
    }

    // Geometria do polegar: [x1, x2] dentro do trilho.
    private float[] thumbRange() {
        float w = getWidth();
        float minThumb = 36 * density();
        if (timeline == null || w <= 0) return new float[]{0, w};
        long dayDur = 24L * 3600000L;
        long winDur = Math.min(dayDur, timeline.getWindowDur());
        float thumbW = Math.max(minThumb,
                Math.min(w, w * winDur / (float) dayDur));
        long maxStart = dayDur - winDur;
        float frac = maxStart <= 0 ? 0f
                : (timeline.getWindowStart() - timeline.getDayStart())
                        / (float) maxStart;
        frac = Math.max(0f, Math.min(1f, frac));
        float x1 = frac * (w - thumbW);
        return new float[]{x1, x1 + thumbW};
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float d = density();
        float trackH = 8 * d;
        float top = (h - trackH) / 2f;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(trackColor);
        canvas.drawRoundRect(new RectF(0, top, w, top + trackH),
                trackH / 2, trackH / 2, paint);
        float[] r = thumbRange();
        float thumbH = (dragging || isFocused() ? 16 : 13) * d;
        float tTop = (h - thumbH) / 2f;
        paint.setColor(thumbColor);
        canvas.drawRoundRect(new RectF(r[0], tTop, r[1], tTop + thumbH),
                thumbH / 2, thumbH / 2, paint);
        // Pegador: dois risquinhos no meio do polegar.
        if (r[1] - r[0] > 30 * d) {
            paint.setColor(Color.argb(200, 255, 255, 255));
            paint.setStrokeWidth(2 * d);
            float cx = (r[0] + r[1]) / 2f;
            canvas.drawLine(cx - 4 * d, h / 2f - 3.5f * d,
                    cx - 4 * d, h / 2f + 3.5f * d, paint);
            canvas.drawLine(cx + 4 * d, h / 2f - 3.5f * d,
                    cx + 4 * d, h / 2f + 3.5f * d, paint);
        }
        // v1.10-teste: marcador do meio do trilho (meio do
        // dia). Risco vertical atravessando a barra; branco
        // quando o polegar esta sobre ele (janela no meio),
        // escuro sobre o trilho vazio.
        float cxTrack = w / 2f;
        boolean thumbAtCenter = cxTrack >= r[0] && cxTrack <= r[1];
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(thumbAtCenter
                ? Color.argb(230, 255, 255, 255)
                : Color.argb(160, 70, 90, 120));
        float markW = 2.5f * d;
        float markH = 20 * d;
        canvas.drawRoundRect(new RectF(cxTrack - markW / 2f,
                (h - markH) / 2f, cxTrack + markW / 2f,
                (h + markH) / 2f), markW / 2f, markW / 2f, paint);
        if (isFocused()) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2 * d);
            paint.setColor(thumbColor);
            canvas.drawRoundRect(new RectF(d, d, w - d, h - d),
                    8 * d, 8 * d, paint);
            paint.setStyle(Paint.Style.FILL);
        }
    }

    // v1.10-teste: quanto tempo uma puxada cheia (dedo
    // atravessando o trilho inteiro) anda: ~3 janelas, com
    // teto de 1 janela nos zooms largos (6h -> 6h por puxada
    // cheia ja e bastante; 24h nao tem pra onde ir).
    private long fullPullMs() {
        long win = timeline.getWindowDur();
        long dayDur = 24L * 3600000L;
        if (win >= dayDur) return 0L;
        return win > 3600000L ? win : 3L * win;
    }

    // Puxada em andamento: janela = onde ela estava quando o
    // dedo pousou + deslocamento do dedo convertido em tempo.
    // Calcular sempre a partir do pouso (nao somar deltas)
    // evita tremida/acumulo de arredondamento.
    private void pullTo(float x) {
        if (timeline == null || getWidth() <= 0) return;
        double frac = (x - dragStartX) / (double) getWidth();
        long delta = Math.round(frac * (double) fullPullMs());
        timeline.setWindowStart(dragStartWindow + delta);
        invalidate();
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (timeline == null) return false;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                float[] r = thumbRange();
                float x = e.getX();
                dragOnThumb = x >= r[0] && x <= r[1];
                dragStartX = x;
                dragStartWindow = timeline.getWindowStart();
                dragging = true;
                if (getParent() != null)
                    getParent().requestDisallowInterceptTouchEvent(true);
                // Pousar nao move nada (antes o toque no trilho
                // teleportava o polegar pro dedo).
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_MOVE:
                if (dragging) pullTo(e.getX());
                return true;
            case MotionEvent.ACTION_UP: {
                float moved = Math.abs(e.getX() - dragStartX);
                // Toque seco fora do polegar: passo de meia
                // janela na direcao do toque (sem teleporte).
                if (dragging && !dragOnThumb
                        && moved < 6 * density()) {
                    float[] r = thumbRange();
                    float thumbCx = (r[0] + r[1]) / 2f;
                    long step = Math.max(60000L,
                            timeline.getWindowDur() / 2);
                    if (e.getX() < thumbCx) step = -step;
                    timeline.setWindowStart(
                            timeline.getWindowStart() + step);
                }
                dragging = false;
                invalidate();
                performClick();
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                invalidate();
                return true;
            default:
                return super.onTouchEvent(e);
        }
    }

    @Override public boolean performClick() {
        super.performClick();
        return true;
    }

    // D-pad (TV): esquerda/direita desliza a janela.
    @Override public boolean onKeyDown(int keyCode, KeyEvent e) {
        if (timeline != null
                && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                        || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)) {
            long step = Math.max(60000L, timeline.getWindowDur() / 4);
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) step = -step;
            timeline.setWindowStart(timeline.getWindowStart() + step);
            invalidate();
            return true;
        }
        return super.onKeyDown(keyCode, e);
    }

    @Override protected void onFocusChanged(boolean gain, int dir,
            android.graphics.Rect prev) {
        super.onFocusChanged(gain, dir, prev);
        invalidate();
    }
}
