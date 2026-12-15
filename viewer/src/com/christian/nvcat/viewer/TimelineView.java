package com.christian.nvcat.viewer;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

// Linha do tempo do dia estilo Yoosee (v0.28): faixas coloridas
// onde ha gravacao, buraco vazio onde nao ha, borda vermelha no
// "gravando agora", arrastar/toque navega pelo relogio, pinca ou
// botoes +/- dao zoom (24h -> 6h -> 1h -> 10min). Soltar o dedo
// abre a reproducao naquele horario.
public class TimelineView extends View {
    public interface Listener {
        void onScrub(long timeMs);
        void onOpen(long timeMs);
        void onWindowChanged(long windowStart, long windowDur);
    }

    private long dayStart;
    private long windowStart;
    private long windowDur = TimelineMath.ZOOM_LEVELS[0];
    private long playhead;
    private List<TimelineMath.Band> bands = new ArrayList<TimelineMath.Band>();
    private Listener listener;
    private int trackColor = Color.rgb(226, 238, 250);
    private int fillColor = Color.rgb(211, 47, 47);
    private int liveColor = Color.rgb(211, 47, 47);
    private int textColor = Color.rgb(96, 112, 134);
    private int playheadColor = Color.rgb(23, 32, 48);
    private boolean scrubbing = false;
    private boolean tvSelector = false;
    // v1.09-teste: timeline so de exibicao (aba Gravacoes).
    // Toque/arrasto/pinca na trilha NAO busca nem abre
    // reproducao -- quem abre e o botao "Reproduzir Gravação";
    // zoom e barra de rolagem continuam funcionando.
    private boolean displayOnly = false;
    // Barra de rolagem sincronizada (v1.09-teste).
    private View scrollBar;
    // v1.09-teste: janela deslizada na mao (barra de rolagem)
    // nao e puxada de volta pelo playhead da reproducao; volta
    // a seguir sozinha quando o playhead reentra na janela.
    private boolean windowManual = false;
    private boolean pinching = false;
    private final ScaleGestureDetector scaleDetector;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final SimpleDateFormat tickFmt =
            new SimpleDateFormat("HH:mm", Locale.US);
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            // Borda do "gravando agora" anda sozinha.
            invalidate();
            postDelayed(this, 2000);
        }
    };

    public TimelineView(Context ctx) {
        super(ctx);
        setFocusable(true);
        setFocusableInTouchMode(false);
        scaleDetector = new ScaleGestureDetector(ctx,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override public boolean onScaleBegin(ScaleGestureDetector d) {
                        pinching = true;
                        return true;
                    }
                    @Override public boolean onScale(ScaleGestureDetector d) {
                        float factor = d.getScaleFactor();
                        if (factor <= 0) return true;
                        long focusTime = xToTime(d.getFocusX());
                        long newDur = TimelineMath.clampZoom(
                                Math.round(windowDur / factor));
                        if (newDur != windowDur) {
                            double frac = getWidth() <= 0 ? 0.5
                                    : (double) d.getFocusX() / getWidth();
                            windowDur = newDur;
                            windowStart = TimelineMath.clampWindowStart(
                                    dayStart,
                                    focusTime - Math.round(newDur * frac),
                                    windowDur);
                            notifyWindow();
                            invalidate();
                        }
                        return true;
                    }
                    @Override public void onScaleEnd(ScaleGestureDetector d) {
                        pinching = false;
                    }
                });
    }

    public void setListener(Listener l) { listener = l; }
    public void setDisplayOnly(boolean only) {
        displayOnly = only;
        if (only) scrubbing = false;
    }
    public boolean isDisplayOnly() { return displayOnly; }
    public void setScrollBar(View bar) { scrollBar = bar; }
    // TV v0.2: seletor cinza sombreado + zoom sutil ao focar.
    public void setTvSelector(boolean tv) { tvSelector = tv; }
    public void setColors(int track, int fill, int live, int text, int head) {
        trackColor = track; fillColor = fill; liveColor = live;
        textColor = text; playheadColor = head;
    }
    public void setData(long dayStartIn, List<TimelineMath.Band> bandsIn,
                        long windowStartIn, long windowDurIn, long playheadIn) {
        dayStart = dayStartIn;
        bands = bandsIn == null
                ? new ArrayList<TimelineMath.Band>() : bandsIn;
        windowDur = TimelineMath.clampZoom(windowDurIn);
        windowStart = TimelineMath.clampWindowStart(dayStart,
                windowStartIn, windowDur);
        playhead = Math.max(dayStart,
                Math.min(dayStart + 24L * 3600000L, playheadIn));
        invalidate();
        if (scrollBar != null) scrollBar.invalidate();
    }
    public boolean isScrubbing() { return scrubbing; }
    // v0.30: playhead acompanha a reproducao sem redesenhar a
    // janela; faixas crescem (gravando agora) sem perder zoom.
    public void setPlayhead(long timeMs) {
        if (scrubbing) return;
        playhead = Math.max(dayStart,
                Math.min(dayStart + 24L * 3600000L, timeMs));
        if (windowManual && playhead >= windowStart
                && playhead <= windowStart + windowDur)
            windowManual = false;
        if (!windowManual) keepPlayheadVisible();
        invalidate();
    }
    public void updateBands(List<TimelineMath.Band> bandsIn) {
        bands = bandsIn == null
                ? new ArrayList<TimelineMath.Band>() : bandsIn;
        invalidate();
    }
    // D-pad na reproducao: esquerda/direita anda pelo relogio e
    // avisa o scrub; quem confirma a busca e a tela (debounce).
    public void scrubBy(long deltaMs) {
        scrubbing = true;
        playhead = Math.max(dayStart, Math.min(
                dayStart + 24L * 3600000L, playhead + deltaMs));
        keepPlayheadVisible();
        if (listener != null) listener.onScrub(playhead);
        invalidate();
    }
    public void commitScrub() {
        scrubbing = false;
        if (listener != null) listener.onOpen(playhead);
    }
    public long getDayStart() { return dayStart; }
    public long getWindowStart() { return windowStart; }
    // v1.09-teste: desliza a janela (barra de rolagem) sem
    // mexer no playhead nem buscar reproducao.
    public void setWindowStart(long ws) {
        long clamped = TimelineMath.clampWindowStart(dayStart, ws,
                windowDur);
        if (clamped == windowStart) { invalidate(); return; }
        windowStart = clamped;
        windowManual = true;
        notifyWindow();
        invalidate();
    }
    public long getWindowDur() { return windowDur; }
    public long getPlayhead() { return playhead; }

    public void zoomStep(int dir) {
        long newDur = TimelineMath.zoomStep(windowDur, dir);
        if (newDur == windowDur) return;
        // Zoom centrado no playhead (ou no centro da janela).
        long center = (playhead >= windowStart
                && playhead <= windowStart + windowDur)
                ? playhead : windowStart + windowDur / 2;
        windowDur = newDur;
        windowStart = TimelineMath.clampWindowStart(dayStart,
                center - newDur / 2, windowDur);
        windowManual = playhead < windowStart
                || playhead > windowStart + windowDur;
        notifyWindow();
        invalidate();
    }

    public void goToNow() {
        long now = System.currentTimeMillis();
        playhead = now;
        windowManual = false;
        windowStart = TimelineMath.clampWindowStart(dayStart,
                now - windowDur + windowDur / 10, windowDur);
        if (listener != null) listener.onScrub(playhead);
        notifyWindow();
        invalidate();
    }

    private void notifyWindow() {
        if (listener != null) listener.onWindowChanged(windowStart, windowDur);
        if (scrollBar != null) scrollBar.invalidate();
    }

    private float timeToX(long t) {
        if (getWidth() <= 0) return 0;
        return (float) (t - windowStart) / (float) windowDur * getWidth();
    }
    private long xToTime(float x) {
        if (getWidth() <= 0) return windowStart;
        double frac = Math.max(0, Math.min(1, (double) x / getWidth()));
        return windowStart + Math.round(windowDur * frac);
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        removeCallbacks(ticker);
        postDelayed(ticker, 2000);
    }
    @Override protected void onDetachedFromWindow() {
        removeCallbacks(ticker);
        super.onDetachedFromWindow();
    }

    @Override protected void onFocusChanged(boolean gain, int dir,
            android.graphics.Rect prev) {
        super.onFocusChanged(gain, dir, prev);
        if (!gain) scrubbing = false;
        if (tvSelector) {
            if (gain) {
                android.view.ViewParent parent = getParent();
                while (parent instanceof android.view.ViewGroup) {
                    ((android.view.ViewGroup) parent)
                            .setClipChildren(false);
                    ((android.view.ViewGroup) parent)
                            .setClipToPadding(false);
                    parent = parent.getParent();
                }
                // sem bringToFront: seletor nao reordena nada
            }
            animate().scaleX(gain ? 1.02f : 1f)
                    .scaleY(gain ? 1.02f : 1f)
                    .setDuration(140).start();
            setElevation(gain ? 10 * getResources()
                    .getDisplayMetrics().density : 0);
        }
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (isFocused() && tvSelector) {
            // TV: contorno cinza sombreado (halo + fio cinza),
            // sem a borda azul grossa.
            float d = getResources().getDisplayMetrics().density;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(7 * d);
            paint.setColor(Color.argb(72, 110, 118, 130));
            canvas.drawRoundRect(new RectF(4 * d, 4 * d,
                    getWidth() - 4 * d, getHeight() - 4 * d),
                    14 * d, 14 * d, paint);
            paint.setStrokeWidth(2 * d);
            paint.setColor(Color.rgb(96, 104, 116));
            canvas.drawRoundRect(new RectF(4 * d, 4 * d,
                    getWidth() - 4 * d, getHeight() - 4 * d),
                    14 * d, 14 * d, paint);
            paint.setStyle(Paint.Style.FILL);
        } else if (isFocused()) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(6f);
            paint.setColor(Color.rgb(23, 92, 180));
            canvas.drawRoundRect(new RectF(3, 3, getWidth() - 3,
                    getHeight() - 3), 24f, 24f, paint);
            paint.setStyle(Paint.Style.FILL);
        }
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float density = getResources().getDisplayMetrics().density;
        float labelH = 18 * density;
        float trackTop = labelH + 4 * density;
        float trackBottom = h - 10 * density;
        float trackH = trackBottom - trackTop;
        // Trilha (buraco = sem gravacao).
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(trackColor);
        canvas.drawRoundRect(new RectF(0, trackTop, w, trackBottom),
                trackH / 3, trackH / 3, paint);
        // Faixas gravadas.
        long now = System.currentTimeMillis();
        for (TimelineMath.Band b : bands) {
            long end = b.live ? Math.max(b.end, now) : b.end;
            float x1 = Math.max(0, timeToX(b.start));
            float x2 = Math.min(w, timeToX(end));
            if (x2 <= 0 || x1 >= w) continue;
            if (x2 - x1 < 3 * density) x2 = x1 + 3 * density;
            paint.setColor(fillColor);
            canvas.drawRect(x1, trackTop, x2, trackBottom, paint);
            if (b.live) {
                // Borda vermelha viva na ponta que esta gravando.
                paint.setColor(liveColor);
                float edge = Math.min(w, Math.max(x2, timeToX(now)));
                canvas.drawRect(Math.max(x1, edge - 4 * density),
                        trackTop - 3 * density, edge,
                        trackBottom + 3 * density, paint);
            }
        }
        // Marcas de relogio.
        paint.setColor(textColor);
        paint.setTextSize(11 * density);
        long step = TimelineMath.tickStep(windowDur);
        // v0.36: espacamento minimo de ~54dp entre rotulos; se a
        // janela/largura nao comporta, dobra o passo (sem 02/03
        // sobrepostos nas bordas).
        while (step < 12L * 3600000L
                && w * step / (float) windowDur < 54 * density)
            step *= 2;
        long firstTick = dayStart
                + ((windowStart - dayStart + step - 1) / step) * step;
        float lastLabelRight = -1000;
        for (long t = firstTick; t <= windowStart + windowDur; t += step) {
            float x = timeToX(t);
            paint.setStrokeWidth(density);
            // v1.08-teste: risquinho do relogio ACIMA da trilha,
            // nunca dentro da faixa azul -- dentro ele parecia
            // uma marca de parada da reproducao (campo 14/12).
            canvas.drawLine(x, trackTop - 6 * density, x, trackTop, paint);
            String label = tickFmt.format(new Date(t));
            float tw = paint.measureText(label);
            float lx = Math.max(0, Math.min(w - tw, x - tw / 2));
            if (lx < lastLabelRight + 6 * density) continue;
            canvas.drawText(label, lx, labelH, paint);
            lastLabelRight = lx + tw;
        }
        // Playhead.
        float px = Math.max(0, Math.min(w, timeToX(playhead)));
        paint.setColor(playheadColor);
        paint.setStrokeWidth(2.5f * density);
        canvas.drawLine(px, trackTop - 4 * density, px,
                trackBottom + 4 * density, paint);
        paint.setStyle(Paint.Style.FILL);
        canvas.drawCircle(px, trackTop - 4 * density, 5 * density, paint);
        if (isFocused() && !tvSelector) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2 * density);
            canvas.drawRoundRect(new RectF(density, density,
                    w - density, h - density), 8 * density, 8 * density, paint);
            paint.setStyle(Paint.Style.FILL);
        }
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        // v1.09-teste: so exibicao -- o toque atravessa (a
        // pagina rola) e nada de busca/reproducao pela trilha.
        if (displayOnly) return false;
        scaleDetector.onTouchEvent(e);
        if (pinching || e.getPointerCount() > 1) {
            scrubbing = false;
            return true;
        }
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_MOVE:
                scrubbing = true;
                windowManual = false;
                if (getParent() != null)
                    getParent().requestDisallowInterceptTouchEvent(true);
                playhead = xToTime(e.getX());
                if (listener != null) listener.onScrub(playhead);
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
                playhead = xToTime(e.getX());
                if (listener != null) {
                    listener.onScrub(playhead);
                    if (scrubbing) listener.onOpen(playhead);
                }
                scrubbing = false;
                performClick();
                return true;
            case MotionEvent.ACTION_CANCEL:
                scrubbing = false;
                return true;
            default:
                return super.onTouchEvent(e);
        }
    }

    @Override public boolean performClick() {
        super.performClick();
        return true;
    }

    // TV box / D-pad: esquerda/direita anda pelo relogio,
    // OK abre a reproducao no horario.
    @Override public boolean onKeyDown(int keyCode, KeyEvent e) {
        // v1.09-teste: so exibicao no D-pad -- setas deslizam
        // a JANELA (igual a barra de rolagem), OK nao abre nada
        // (o botao "Reproduzir Gravação" e o caminho, tambem na TV).
        if (displayOnly) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                    || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                long step = Math.max(60000L, windowDur / 4)
                        * (keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                                ? -1 : 1);
                setWindowStart(windowStart + step);
                return true;
            }
            return super.onKeyDown(keyCode, e);
        }
        // Segurar acelera: passo x1/x2/x4/x8 conforme repete.
        long mult = e.getRepeatCount() < 6 ? 1
                : e.getRepeatCount() < 14 ? 2
                : e.getRepeatCount() < 28 ? 4 : 8;
        long stepMs = Math.max(10000, windowDur / 60) * mult;
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
            scrubbing = true;
            playhead = Math.max(dayStart, playhead - stepMs);
            keepPlayheadVisible();
            if (listener != null) listener.onScrub(playhead);
            invalidate();
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            scrubbing = true;
            playhead = Math.min(dayStart + 24L * 3600000L, playhead + stepMs);
            keepPlayheadVisible();
            if (listener != null) listener.onScrub(playhead);
            invalidate();
            return true;
        }
        if ((keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                || keyCode == KeyEvent.KEYCODE_ENTER)
                && e.getRepeatCount() == 0) {
            scrubbing = false;
            if (listener != null) listener.onOpen(playhead);
            return true;
        }
        return super.onKeyDown(keyCode, e);
    }

    private void keepPlayheadVisible() {
        if (playhead < windowStart || playhead > windowStart + windowDur) {
            windowStart = TimelineMath.clampWindowStart(dayStart,
                    playhead - windowDur / 2, windowDur);
            notifyWindow();
        }
    }
}
