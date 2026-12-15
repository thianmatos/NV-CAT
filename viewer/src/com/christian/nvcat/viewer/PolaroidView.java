package com.christian.nvcat.viewer;

import android.content.Context;
import android.graphics.Color;
import android.view.View;

// Polaroid imprimindo, reaproveitada do NV-CAT (v0.68, desenhada
// em codigo): foto sai pela fenda em loop enquanto salva.
public class PolaroidView extends View {
    private final android.graphics.Paint paint =
            new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
    private final android.graphics.Path path = new android.graphics.Path();
    private final android.graphics.RectF rect = new android.graphics.RectF();
    private float progress = 0f;   // 0 dentro, 1 totalmente fora
    private float photoAlpha = 1f;
    private boolean printing = false;
    private long cycleStart = 0;
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!printing) return;
            long t = (System.currentTimeMillis() - cycleStart) % 1700;
            if (t < 1050) {           // saindo, ease-out
                float f = t / 1050f;
                progress = 1f - (1f - f) * (1f - f) * (1f - f);
                photoAlpha = 1f;
            } else if (t < 1450) {    // pausa impressa
                progress = 1f;
                photoAlpha = 1f;
            } else {                  // fade p/ reiniciar sem salto
                progress = 1f;
                photoAlpha = 1f - (t - 1450) / 250f;
            }
            invalidate();
            postDelayed(this, 16);
        }
    };

    PolaroidView(Context c) { super(c); }

    void startPrinting() {
        if (printing) return;
        printing = true;
        cycleStart = System.currentTimeMillis();
        post(tick);
    }

    void stopPrinting() {
        printing = false;
        removeCallbacks(tick);
    }

    @Override protected void onDetachedFromWindow() {
        stopPrinting();
        super.onDetachedFromWindow();
    }

    private void fill(int color) {
        paint.setStyle(android.graphics.Paint.Style.FILL);
        paint.setColor(color);
    }

    private void stroke(int color, float w) {
        paint.setStyle(android.graphics.Paint.Style.STROKE);
        paint.setStrokeWidth(w);
        paint.setStrokeJoin(android.graphics.Paint.Join.ROUND);
        paint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
        paint.setColor(color);
    }

    @Override protected void onDraw(android.graphics.Canvas cv) {
        float u = getWidth() / 136f;
        cv.save();
        cv.scale(u, u);
        int ink = Color.rgb(31, 42, 61);
        // --- foto impressa (atras do corpo) ---
        float cardX = 40f, cardW = 56f, cardH = 52f;
        float slotY = 98f;
        float cardTop = slotY - (1f - progress) * 50f;
        cv.save();
        // so aparece abaixo da fenda: nada vaza pelas laterais
        cv.clipRect(0, slotY - 2f, 136f, 152f);
        int a = Math.round(255f * photoAlpha);
        fill(Color.argb(a, 255, 255, 255));
        rect.set(cardX, cardTop, cardX + cardW, cardTop + cardH);
        cv.drawRoundRect(rect, 3f, 3f, paint);
        // imagem dentro da foto: ceu, sol e montanhas
        float ix = cardX + 5f, iy = cardTop + 5f;
        float iw = cardW - 10f, ih = cardH - 16f;
        fill(Color.argb(a, 199, 222, 240));
        rect.set(ix, iy, ix + iw, iy + ih);
        cv.drawRect(rect, paint);
        fill(Color.argb(a, 240, 110, 100));
        cv.drawCircle(ix + iw - 11f, iy + 10f, 4.5f, paint);
        fill(Color.argb(a, 96, 138, 184));
        path.reset();
        path.moveTo(ix, iy + ih);
        path.lineTo(ix + iw * 0.34f, iy + ih * 0.38f);
        path.lineTo(ix + iw * 0.55f, iy + ih * 0.66f);
        path.lineTo(ix + iw * 0.74f, iy + ih * 0.45f);
        path.lineTo(ix + iw, iy + ih);
        path.close();
        cv.drawPath(path, paint);
        stroke(Color.argb(a, 31, 42, 61), 2.4f);
        rect.set(cardX, cardTop, cardX + cardW, cardTop + cardH);
        cv.drawRoundRect(rect, 3f, 3f, paint);
        cv.restore();
        // --- corpo da camera ---
        fill(Color.rgb(247, 240, 226));
        rect.set(18f, 20f, 118f, 96f);
        cv.drawRoundRect(rect, 12f, 12f, paint);
        // saliencia superior vermelha
        fill(Color.rgb(240, 110, 100));
        rect.set(50f, 12f, 86f, 24f);
        cv.drawRoundRect(rect, 5f, 5f, paint);
        stroke(ink, 3f);
        rect.set(18f, 20f, 118f, 96f);
        cv.drawRoundRect(rect, 12f, 12f, paint);
        // flash e visor
        fill(Color.rgb(52, 66, 88));
        rect.set(28f, 32f, 44f, 41f);
        cv.drawRoundRect(rect, 3f, 3f, paint);
        rect.set(92f, 31f, 108f, 44f);
        cv.drawRoundRect(rect, 3f, 3f, paint);
        fill(Color.rgb(120, 160, 200));
        cv.drawCircle(100f, 37.5f, 3.4f, paint);
        // botoes laterais
        fill(Color.rgb(240, 110, 100));
        cv.drawCircle(36f, 62f, 6f, paint);
        stroke(ink, 2.4f);
        cv.drawCircle(36f, 62f, 6f, paint);
        fill(Color.rgb(52, 66, 88));
        cv.drawCircle(100f, 62f, 6f, paint);
        // faixa arco-iris ate a fenda
        int[] rainbow = {Color.rgb(240, 110, 100),
                Color.rgb(247, 178, 84), Color.rgb(250, 219, 96),
                Color.rgb(110, 190, 130), Color.rgb(96, 138, 184)};
        for (int i = 0; i < rainbow.length; i++) {
            fill(rainbow[i]);
            cv.drawRect(62f + i * 2.4f, 72f, 64.4f + i * 2.4f, 98f, paint);
        }
        // lente centrada
        fill(Color.rgb(52, 66, 88));
        cv.drawCircle(68f, 52f, 18f, paint);
        stroke(ink, 3f);
        cv.drawCircle(68f, 52f, 18f, paint);
        fill(Color.rgb(24, 34, 52));
        cv.drawCircle(68f, 52f, 12.5f, paint);
        fill(Color.rgb(96, 138, 184));
        cv.drawCircle(68f, 52f, 7f, paint);
        fill(Color.argb(220, 255, 255, 255));
        cv.drawCircle(63.5f, 47.5f, 2.6f, paint);
        // base com a fenda de onde a foto sai
        fill(Color.rgb(52, 66, 88));
        rect.set(18f, 86f, 118f, 102f);
        cv.drawRoundRect(rect, 7f, 7f, paint);
        stroke(ink, 3f);
        rect.set(18f, 86f, 118f, 102f);
        cv.drawRoundRect(rect, 7f, 7f, paint);
        fill(Color.rgb(24, 34, 52));
        rect.set(36f, 95f, 100f, 100f);
        cv.drawRoundRect(rect, 2.5f, 2.5f, paint);
        cv.restore();
    }
}

