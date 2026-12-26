package com.christian.nvcat.viewer;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.view.Surface;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

// Marca d'agua NV-CAT (14/12/2026, pedido do Christian estilo
// Yoosee): SOMENTE o logo branco (sem texto "NV-CAT" -- correcao
// v0.60) no canto inferior direito das FOTOS e dos TRECHOS
// EXPORTADOS. Os segmentos crus de gravacao
// NAO sao alterados (re-codificar 24h custaria CPU/bateria e
// arriscaria as cameras que funcionam); a marca entra so na
// copia que sai do app. Se a transcodificacao do trecho falhar,
// o chamador entrega o trecho original sem marca -- nunca perde
// a exportacao.
public final class Watermark {
    private Watermark() {}

    // ---------- foto ----------
    public static Bitmap applyToPhoto(Bitmap src, Context ctx) {
        if (src == null) return null;
        // A foto vem do TextureView no tamanho da tela (menor que
        // os 1920x1080 da gravacao); amplia para Full HD antes da
        // marca para o logo sair nitido (Christian, 17/12/2026).
        Bitmap base = src;
        if (src.getWidth() > 0 && src.getWidth() < 1920) {
            int nh = Math.max(1, Math.round(
                    src.getHeight() * 1920f / src.getWidth()));
            Bitmap scaled = Bitmap.createScaledBitmap(
                    src, 1920, nh, true);
            if (scaled != null) base = scaled;
        }
        Bitmap out = base.copy(Bitmap.Config.ARGB_8888, true);
        if (out == null) return src;
        Canvas c = new Canvas(out);
        drawMark(c, out.getWidth(), out.getHeight(), ctx);
        return out;
    }

    private static void drawMark(Canvas c, int w, int h, Context ctx) {
        float unit = Math.max(34f, h * 0.14f); // altura do logo (um tiquito maior, Christian 17/12)
        float margin = Math.max(10f, w * 0.018f);
        Bitmap logo = null;
        try {
            // Alta resolucao (v0.60): decodifica o PNG fonte
            // (624x646) SEM escala de densidade -- o drawable/
            // e tratado como mdpi e o decodeResource comum
            // ampliaria o bitmap no aparelho, borrando a marca.
            // Assim a reducao ate o tamanho final e feita pelo
            // Canvas com filtro, nitida em qualquer resolucao
            // de foto/trecho.
            BitmapFactory.Options opt = new BitmapFactory.Options();
            opt.inScaled = false;
            logo = BitmapFactory.decodeResource(ctx.getResources(),
                    R.drawable.logo_marca, opt);
        } catch (Exception ignored) {}
        float logoW = unit * 624f / 646f;
        float x = w - margin - logoW;
        float y = h - margin - unit;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        p.setAlpha(178);
        p.setShadowLayer(3f, 1f, 1f, Color.argb(160, 0, 0, 0));
        if (logo != null) {
            c.drawBitmap(logo, null, new RectF(x, y, x + logoW, y + unit), p);
        }
    }

    private static Bitmap overlayBitmap(int w, int h, Context ctx) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        drawMark(new Canvas(b), w, h, ctx);
        return b;
    }

    // ---------- trecho exportado (transcodifica so a copia) ----------
    public static boolean transcodeClip(File in, File out, Context ctx) {
        MediaExtractor ex = null;
        MediaExtractor exAudio = null;
        MediaCodec dec = null, enc = null;
        MediaMuxer mux = null;
        Gl gl = null;
        SurfaceTexture st = null;
        Surface decSurface = null;
        try {
            ex = new MediaExtractor();
            ex.setDataSource(in.getAbsolutePath());
            int track = -1;
            MediaFormat fmt = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("video/")) {
                    track = i; fmt = f; break;
                }
            }
            if (track < 0 || fmt == null) return false;
            ex.selectTrack(track);
            // v0.85: trilha de audio (se houver) e copiada crua para
            // o trecho marcado -- marca d'agua nao pode calar o trecho.
            MediaFormat audioFmt = null;
            int audioTrack = -1;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    audioTrack = i; audioFmt = f; break;
                }
            }
            if (audioTrack >= 0) {
                exAudio = new MediaExtractor();
                exAudio.setDataSource(in.getAbsolutePath());
                exAudio.selectTrack(audioTrack);
                DiagLog.log("Marca d'agua: trecho com audio "
                        + audioFmt.getString(MediaFormat.KEY_MIME)
                        + ", copiando a trilha.");
            }
            int w = fmt.getInteger(MediaFormat.KEY_WIDTH);
            int h = fmt.getInteger(MediaFormat.KEY_HEIGHT);
            if (w <= 0 || h <= 0) return false;
            // Dimensoes pares para o encoder.
            int ew = w % 2 == 0 ? w : w - 1;
            int eh = h % 2 == 0 ? h : h - 1;

            MediaFormat encFmt = MediaFormat.createVideoFormat(
                    MediaFormat.MIMETYPE_VIDEO_AVC, ew, eh);
            encFmt.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            int br = fmt.containsKey(MediaFormat.KEY_BIT_RATE)
                    ? fmt.getInteger(MediaFormat.KEY_BIT_RATE) : 0;
            encFmt.setInteger(MediaFormat.KEY_BIT_RATE,
                    br > 0 ? Math.max(br, 2000000) : 6000000);
            encFmt.setInteger(MediaFormat.KEY_FRAME_RATE, 30);
            encFmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
            enc = MediaCodec.createEncoderByType(
                    MediaFormat.MIMETYPE_VIDEO_AVC);
            enc.configure(encFmt, null, null,
                    MediaCodec.CONFIGURE_FLAG_ENCODE);
            Surface encSurface = enc.createInputSurface();
            enc.start();

            gl = new Gl(encSurface, ew, eh, overlayBitmap(ew, eh, ctx));
            st = new SurfaceTexture(gl.videoTex);
            st.setDefaultBufferSize(w, h);
            decSurface = new Surface(st);
            dec = MediaCodec.createDecoderByType(
                    fmt.getString(MediaFormat.KEY_MIME));
            dec.configure(fmt, decSurface, null, 0);
            dec.start();

            mux = new MediaMuxer(out.getAbsolutePath(),
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int muxTrack = -1;
            int muxAudioTrack = -1;
            boolean audioDone = exAudio == null;
            ByteBuffer audioBuf = ByteBuffer.allocate(65536);
            boolean muxStarted = false;
            boolean inputDone = false, outputDone = false;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long deadline = System.currentTimeMillis() + 10 * 60 * 1000L;
            final boolean[] frameReady = {false};
            st.setOnFrameAvailableListener(new SurfaceTexture.OnFrameAvailableListener() {
                @Override public void onFrameAvailable(SurfaceTexture s) {
                    synchronized (frameReady) { frameReady[0] = true; frameReady.notifyAll(); }
                }
            });
            while (!outputDone) {
                if (System.currentTimeMillis() > deadline)
                    throw new Exception("timeout transcodificando trecho");
                if (!inputDone) {
                    int idx = dec.dequeueInputBuffer(10000);
                    if (idx >= 0) {
                        ByteBuffer buf = dec.getInputBuffer(idx);
                        int n = ex.readSampleData(buf, 0);
                        if (n < 0) {
                            dec.queueInputBuffer(idx, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            dec.queueInputBuffer(idx, 0, n,
                                    ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }
                int dIdx = dec.dequeueOutputBuffer(info, 10000);
                if (dIdx >= 0) {
                    boolean eos = (info.flags
                            & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    if (info.size > 0 || eos) {
                        dec.releaseOutputBuffer(dIdx, info.size > 0);
                        if (info.size > 0) {
                            synchronized (frameReady) {
                                long waitUntil = System.currentTimeMillis() + 2000;
                                while (!frameReady[0]
                                        && System.currentTimeMillis() < waitUntil)
                                    frameReady.wait(100);
                                frameReady[0] = false;
                            }
                            st.updateTexImage();
                            float[] m = new float[16];
                            st.getTransformMatrix(m);
                            gl.draw(m);
                            gl.setPresentationTime(info.presentationTimeUs * 1000L);
                            gl.swap();
                        }
                    } else {
                        dec.releaseOutputBuffer(dIdx, false);
                    }
                    if (eos) enc.signalEndOfInputStream();
                } else if (dIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    // formato do decoder; nada a fazer
                }
                // Copia amostras de audio ja vencidas pelo relogio
                // do video (mantem ordem cronologica no muxer).
                if (muxStarted && !audioDone && muxAudioTrack >= 0) {
                    for (int k = 0; k < 8; k++) {
                        long apts = exAudio.getSampleTime();
                        if (apts < 0) { audioDone = true; break; }
                        audioBuf.clear();
                        int n = exAudio.readSampleData(audioBuf, 0);
                        if (n < 0) { audioDone = true; break; }
                        MediaCodec.BufferInfo ai =
                                new MediaCodec.BufferInfo();
                        ai.offset = 0;
                        ai.size = n;
                        ai.presentationTimeUs = apts;
                        ai.flags = (exAudio.getSampleFlags()
                                & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                                ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                        audioBuf.position(0);
                        audioBuf.limit(n);
                        try {
                            mux.writeSampleData(muxAudioTrack, audioBuf, ai);
                        } catch (Exception e) {
                            DiagLog.log("Marca d'agua: audio nao entrou "
                                    + "no muxer: " + e);
                            audioDone = true;
                            break;
                        }
                        exAudio.advance();
                    }
                }
                // Drena o encoder.
                while (true) {
                    int eIdx = enc.dequeueOutputBuffer(info, 0);
                    if (eIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        if (muxStarted) throw new Exception("formato mudou 2x");
                        muxTrack = mux.addTrack(enc.getOutputFormat());
                        if (audioFmt != null)
                            muxAudioTrack = mux.addTrack(audioFmt);
                        mux.start();
                        muxStarted = true;
                    } else if (eIdx >= 0) {
                        ByteBuffer buf = enc.getOutputBuffer(eIdx);
                        if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0)
                            info.size = 0;
                        if (info.size > 0 && muxStarted && buf != null) {
                            buf.position(info.offset);
                            buf.limit(info.offset + info.size);
                            mux.writeSampleData(muxTrack, buf, info);
                        }
                        boolean eos = (info.flags
                                & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                        enc.releaseOutputBuffer(eIdx, false);
                        if (eos) { outputDone = true; break; }
                    } else break;
                }
            }
            // Resto do audio antes de fechar.
            if (muxStarted && !audioDone && muxAudioTrack >= 0) {
                while (true) {
                    long apts = exAudio.getSampleTime();
                    if (apts < 0) break;
                    audioBuf.clear();
                    int n = exAudio.readSampleData(audioBuf, 0);
                    if (n < 0) break;
                    MediaCodec.BufferInfo ai = new MediaCodec.BufferInfo();
                    ai.offset = 0; ai.size = n;
                    ai.presentationTimeUs = apts;
                    ai.flags = MediaCodec.BUFFER_FLAG_KEY_FRAME;
                    audioBuf.position(0);
                    audioBuf.limit(n);
                    try {
                        mux.writeSampleData(muxAudioTrack, audioBuf, ai);
                    } catch (Exception e) {
                        DiagLog.log("Marca d'agua: resto do audio "
                                + "nao entrou: " + e);
                        break;
                    }
                    exAudio.advance();
                }
            }
            if (muxStarted) mux.stop();
            DiagLog.log("Marca d'agua aplicada ao trecho exportado ("
                    + ew + "x" + eh + ").");
            return out.exists() && out.length() > 0;
        } catch (Exception e) {
            DiagLog.log("Marca d'agua do trecho falhou (entrega sem "
                    + "marca): " + e);
            return false;
        } finally {
            try { if (dec != null) { dec.stop(); dec.release(); } } catch (Exception ignored) {}
            try { if (enc != null) { enc.stop(); enc.release(); } } catch (Exception ignored) {}
            try { if (mux != null) mux.release(); } catch (Exception ignored) {}
            try { if (ex != null) ex.release(); } catch (Exception ignored) {}
            try { if (exAudio != null) exAudio.release(); } catch (Exception ignored) {}
            try { if (decSurface != null) decSurface.release(); } catch (Exception ignored) {}
            try { if (st != null) st.release(); } catch (Exception ignored) {}
            try { if (gl != null) gl.release(); } catch (Exception ignored) {}
        }
    }

    // GL minimo: quad do video (textura externa) + quad da marca
    // (textura 2D com alfa) sobre a superficie do encoder.
    private static final class Gl {
        EGLDisplay display; EGLContext context; EGLSurface surface;
        int program; int videoTex; int overlayTex;
        final FloatBuffer quad;
        Gl(Surface s, int w, int h, Bitmap overlay) {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            int[] ver = new int[2];
            EGL14.eglInitialize(display, ver, 0, ver, 1);
            int[] cfgAttr = {
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, 0x40, // ES2
                0x3142, 1, // EGL_RECORDABLE_ANDROID
                EGL14.EGL_NONE };
            EGLConfig[] cfgs = new EGLConfig[1];
            int[] num = new int[1];
            EGL14.eglChooseConfig(display, cfgAttr, 0, cfgs, 0, 1, num, 0);
            int[] ctxAttr = { EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE };
            context = EGL14.eglCreateContext(display, cfgs[0],
                    EGL14.EGL_NO_CONTEXT, ctxAttr, 0);
            int[] surfAttr = { EGL14.EGL_NONE };
            surface = EGL14.eglCreateWindowSurface(display, cfgs[0], s, surfAttr, 0);
            EGL14.eglMakeCurrent(display, surface, surface, context);
            GLES20.glViewport(0, 0, w, h);
            program = buildProgram();
            int[] tex = new int[2];
            GLES20.glGenTextures(2, tex, 0);
            videoTex = tex[0]; overlayTex = tex[1];
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, videoTex);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                    GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, overlayTex);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                    GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                    GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                    GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,
                    GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
            android.opengl.GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, overlay, 0);
            float[] q = { -1,-1, 1,-1, -1,1, 1,1 };
            quad = ByteBuffer.allocateDirect(q.length * 4)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer();
            quad.put(q).position(0);
        }
        private int shader(int type, String src) {
            int sh = GLES20.glCreateShader(type);
            GLES20.glShaderSource(sh, src);
            GLES20.glCompileShader(sh);
            return sh;
        }
        private int buildProgram() {
            String vs = "attribute vec4 aPos; attribute vec2 aUv;"
                    + "uniform mat4 uM; varying vec2 vUv;"
                    + "void main(){gl_Position=aPos;"
                    + "vUv=(uM*vec4(aUv,0.0,1.0)).xy;}";
            String fs = "#extension GL_OES_EGL_image_external : require\n"
                    + "precision mediump float; varying vec2 vUv;"
                    + "uniform samplerExternalOES uVideo;"
                    + "uniform sampler2D uOver; uniform float uMode;"
                    + "void main(){ if(uMode<0.5){"
                    + "gl_FragColor=texture2D(uVideo,vUv);}"
                    + "else{gl_FragColor=texture2D(uOver,vUv);} }";
            int p = GLES20.glCreateProgram();
            GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, vs));
            GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, fs));
            GLES20.glLinkProgram(p);
            return p;
        }
        void draw(float[] texMatrix) {
            GLES20.glUseProgram(program);
            int aPos = GLES20.glGetAttribLocation(program, "aPos");
            int aUv = GLES20.glGetAttribLocation(program, "aUv");
            int uM = GLES20.glGetUniformLocation(program, "uM");
            int uMode = GLES20.glGetUniformLocation(program, "uMode");
            int uVideo = GLES20.glGetUniformLocation(program, "uVideo");
            int uOver = GLES20.glGetUniformLocation(program, "uOver");
            float[] uv = { 0,0, 1,0, 0,1, 1,1 };
            FloatBuffer uvBuf = ByteBuffer.allocateDirect(uv.length * 4)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer();
            uvBuf.put(uv).position(0);
            GLES20.glEnableVertexAttribArray(aPos);
            GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, quad);
            GLES20.glEnableVertexAttribArray(aUv);
            GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, 0, uvBuf);
            // Video
            GLES20.glDisable(GLES20.GL_BLEND);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, videoTex);
            GLES20.glUniform1i(uVideo, 0);
            GLES20.glUniform1f(uMode, 0f);
            GLES20.glUniformMatrix4fv(uM, 1, false, texMatrix, 0);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
            // Marca (bitmap ja vem de cabeca para baixo em GL:
            // inverte V via matriz)
            GLES20.glEnable(GLES20.GL_BLEND);
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA,
                    GLES20.GL_ONE_MINUS_SRC_ALPHA);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, overlayTex);
            GLES20.glUniform1i(uOver, 1);
            GLES20.glUniform1f(uMode, 1f);
            float[] flip = new float[16];
            android.opengl.Matrix.setIdentityM(flip, 0);
            flip[5] = -1f; flip[13] = 1f;
            GLES20.glUniformMatrix4fv(uM, 1, false, flip, 0);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
            GLES20.glDisableVertexAttribArray(aPos);
            GLES20.glDisableVertexAttribArray(aUv);
        }
        void setPresentationTime(long ns) {
            android.opengl.EGLExt.eglPresentationTimeANDROID(
                    display, surface, ns);
        }
        void swap() { EGL14.eglSwapBuffers(display, surface); }
        void release() {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
            EGL14.eglDestroySurface(display, surface);
            EGL14.eglDestroyContext(display, context);
            EGL14.eglTerminate(display);
        }
    }
}
