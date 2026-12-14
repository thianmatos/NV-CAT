package com.christian.nvcat;

import android.app.Activity;
import android.app.Dialog;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.IntentFilter;
import android.database.Cursor;
import android.graphics.drawable.ColorDrawable;
import android.os.Environment;
import android.provider.Settings;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Vibrator;
import android.content.Context;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Window;
import android.view.WindowInsets;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.view.SurfaceView;
import android.view.SurfaceHolder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

// NV-CAT v0.18: diagnostico + correcoes funcionais; interface v0.3 preservada.
// v0.4: escolha de armazenamento (interno/removivel/todos) + interface pastel (referencia do Christian), player
// embutido, servidor NVR, PTZ ONVIF, identidade MAC + prova DESCRIBE.
public class MainActivity extends Activity {
    private static final String PREFS = "nvcat";
    private final Handler handler = new Handler();
    private int screen = 0; // 0 inicio, 1 ao vivo, 2 gravacoes, 3 ajustes, 4 canal, 5 fullscreen, 6 playback
    private int editChannel = -1;
    private int liveChannel = -1;
    private String playbackPath = "";
    private final List<LiveView> activePlayers = new ArrayList<LiveView>();
    private final List<Integer> liveOnlyChannels = new ArrayList<Integer>();
    private TextView statusLine;
    private TextView statOnline, statRecording;
    private Button recordToggle;
    private final List<File> playbackList = new ArrayList<File>();
    private int playbackIndex = -1;
    private float playbackSpeed = 1f;
    // v0.28 linha do tempo: janela/zoom/playhead sobrevivem ao
    // redesenho da aba; offset abre o segmento ja no horario tocado.
    private long tlDayStart = 0;
    private long tlWindowStart = 0;
    private long tlWindowDur = TimelineMath.ZOOM_LEVELS[0];
    private long tlPlayhead = 0;
    private long playbackStartOffsetMs = 0;
    private TimelineView timelineWidget;
    private TextView tlPlayheadLabel;
    private TextView tlZoomLabel;
    // v0.30: reproducao navega pela linha do tempo (sem botoes de
    // play); tela cheia paisagem imersiva preserva posicao/velocidade.
    private boolean playbackFullscreen = false;
    private boolean pbPanelVisible = true;
    private boolean playbackPendingRebuild = false;
    private boolean playbackResumePaused = false;
    private TimelineView pbTimeline;
    private ImageView pbOverlayIcon;
    private Runnable pbOverlayHide;
    private Runnable pbTogglePause;
    private Runnable pbScrubCommit;
    private boolean pbScrubbing = false;
    private long pbDayStart = 0;
    private long pbWindowStart = 0;
    private long pbWindowDur = 3600000L;
    private int pbTickerToken = 0;
    // Trecho da reproducao: marcadores no relogio da timeline;
    // exporta MP4 independente sem tocar na gravacao geral.
    private boolean clipCapturing = false;
    private boolean clipExporting = false;
    private long clipStartClockMs = 0;
    private int clipChannel = -1;
    private long clipDayStart = 0;
    private String lastClipUri = "";
    private String lastClipPath = "";
    private Button pbClipButton;
    private Button pbShareButton;
    // Apagar gravacoes (v0.23): a exclusao espera alguns segundos
    // com botao Desfazer; os segmentos pendentes somem da lista na
    // hora e so sao apagados de verdade quando o prazo vence.
    private final java.util.Set<String> pendingDeleteKeys =
            new java.util.HashSet<String>();
    // Tamanhos vindos do MediaStore: arquivo em Download/Gravações NV-CAT pode
    // nao responder length()/exists() pelo caminho cru (armazenamento
    // com escopo), entao o tamanho oficial e o da entrada publica.
    private final java.util.Map<String, Long> publicSizes =
            new java.util.HashMap<String, Long>();
    // v0.27 performance: varredura de gravacoes (MediaStore +
    // pastas recursivas) fora da thread da UI, com cache. Antes
    // cada abertura da aba fazia 3 varreduras sincronas no toque.
    private volatile List<File> recCacheAll = null;
    private volatile boolean recScanRunning = false;
    private volatile long recCacheAt = 0;
    private int recRefreshToken = 0;
    private List<File> pendingDeleteSegments;
    private String pendingDeleteLabel = "";
    private Runnable pendingDeleteRun;
    private SegmentPlayer segmentPlayer;
    private final java.util.Map<Integer, TextView> channelStateViews =
            new java.util.HashMap<Integer, TextView>();
    private final java.util.Map<Integer, TextView> channelStatusViews =
            new java.util.HashMap<Integer, TextView>();
    private boolean ptzModeTv = false;
    // TV v0.2: memoria de foco por tela, pilha de Back de um
    // nivel e direcao PTZ ativa (soltar a seta para).
    private final java.util.Map<Integer, String> tvFocusMemory =
            new java.util.HashMap<Integer, String>();
    private final java.util.List<Integer> tvBackStack =
            new java.util.ArrayList<Integer>();
    private boolean tvBackNavigating = false;
    private int ptzActiveKey = 0;
    private TextView tvLiveHint;
    private boolean fullscreenLandscape = true;
    private boolean controlPanelVisible = true;
    private Runnable ptzRenew;
    private Runnable autoHidePanel;
    private Runnable scheduleAutoHidePanel;
    private LinearLayout fullscreenTop;
    private FrameLayout.LayoutParams fullscreenTopParams;
    // Online/offline = camera alcancavel na rede (sonda leve periodica),
    // independente de a imagem estar sendo exibida ou gravando.
    private final java.util.Map<Integer, Boolean> reachable =
            new java.util.concurrent.ConcurrentHashMap<Integer, Boolean>();
    private final java.util.Map<Integer, Long> lastSeenAt =
            new java.util.concurrent.ConcurrentHashMap<Integer, Long>();
    private volatile boolean probing = false;
    // Atualizacao via GitHub Releases (logo clicavel + 1x/dia).
    private boolean updateChecking = false;
    private long pendingUpdateDownloadId = -1;
    private String pendingUpdateName = "";
    private BroadcastReceiver updateReceiver;
    private long lastProbeAt = 0;

    // ---------- tema / paleta pastel ----------
    private SharedPreferences prefs() { return getSharedPreferences(PREFS, MODE_PRIVATE); }
    private String appVersion() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (Exception e) { return "0.23"; }
    }
    private boolean isDark() {
        int mode = prefs().getInt("theme", 1);
        if (mode == 1) return false;
        if (mode == 2) return true;
        return (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }
    private int bg() { return isDark() ? Color.rgb(13, 20, 36) : Color.rgb(220, 233, 245); }
    private int card() { return isDark() ? Color.rgb(27, 39, 64) : Color.WHITE; }
    private int fg() { return isDark() ? Color.WHITE : Color.rgb(23, 32, 48); }
    private int muted() { return isDark() ? Color.rgb(168, 186, 208) : Color.rgb(96, 112, 134); }
    private int softBlue() { return isDark() ? Color.rgb(52, 84, 128) : Color.rgb(190, 216, 242); }
    private int softPeach() { return isDark() ? Color.rgb(112, 84, 58) : Color.rgb(250, 227, 200); }
    private int softPink() { return isDark() ? Color.rgb(112, 62, 72) : Color.rgb(248, 212, 216); }
    private int softGreen() { return isDark() ? Color.rgb(46, 96, 74) : Color.rgb(196, 232, 210); }
    private int accent() { return Color.rgb(239, 68, 68); }
    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
    // Barras do sistema na cor da tela: sem faixa preta cobrindo
    // botoes na vertical; na horizontal, pretas sobre o video.
    private void systemBars(int color, boolean lightBars) {
        try {
            Window w = getWindow();
            w.setStatusBarColor(color);
            w.setNavigationBarColor(color);
            int flags = w.getDecorView().getSystemUiVisibility();
            if (android.os.Build.VERSION.SDK_INT >= 23) {
                if (lightBars) flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                else flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            }
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                if (lightBars) flags |= 0x00000010; // LIGHT_NAVIGATION_BAR
                else flags &= ~0x00000010;
            }
            w.getDecorView().setSystemUiVisibility(flags);
        } catch (Exception ignored) {}
    }
    private boolean isTv() {
        // Variante NV-CAT TV: pacote .tv forca a interface de TV
        // mesmo se a box nao declarar uiMode television.
        if (getPackageName().endsWith(".tv")) return true;
        int ui = getResources().getConfiguration().uiMode & Configuration.UI_MODE_TYPE_MASK;
        return ui == Configuration.UI_MODE_TYPE_TELEVISION
                || getResources().getDisplayMetrics().widthPixels > dp(900);
    }
    // TV 32": texto maior para leitura a distancia.
    private float tvTextScale() { return isTv() ? 1.35f : 1f; }

    // ---------- TV v0.2: seletor do controle ----------
    // Zoom sutil animado (~1.06) + contorno cinza sombreado
    // (halo cinza translucido + fio cinza), igual em nav,
    // botoes, grade e cards. Substitui a borda azul grossa.
    private int tvGray() { return Color.rgb(96, 104, 116); }
    private android.graphics.drawable.Drawable tvFocusBg(int color, int radiusDp) {
        GradientDrawable halo = rounded(Color.argb(72, 110, 118, 130), radiusDp);
        GradientDrawable inner = rounded(color, radiusDp);
        inner.setStroke(dp(2), tvGray());
        android.graphics.drawable.LayerDrawable layers =
                new android.graphics.drawable.LayerDrawable(
                        new android.graphics.drawable.Drawable[]{halo, inner});
        int inset = dp(3);
        layers.setLayerInset(1, inset, inset, inset, inset);
        return layers;
    }
    private android.graphics.drawable.StateListDrawable pillBg(int color) {
        android.graphics.drawable.StateListDrawable states =
                new android.graphics.drawable.StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed},
                rounded(accent(), 999));
        if (isTv()) {
            states.addState(new int[]{android.R.attr.state_focused},
                    tvFocusBg(color, 999));
        } else {
            GradientDrawable focusedBg = rounded(color, 999);
            focusedBg.setStroke(dp(2), Color.rgb(56, 84, 124));
            states.addState(new int[]{android.R.attr.state_focused}, focusedBg);
        }
        states.addState(new int[]{}, rounded(color, 999));
        return states;
    }
    private void unclipParents(View v) {
        android.view.ViewParent parent = v.getParent();
        while (parent instanceof ViewGroup) {
            ((ViewGroup) parent).setClipChildren(false);
            ((ViewGroup) parent).setClipToPadding(false);
            parent = parent.getParent();
        }
    }
    // Seletor TV v0.3: efeito PURAMENTE visual. NUNCA
    // bringToFront() aqui: num LinearLayout isso move o filho
    // pro fim da fila e a nav/botoes trocavam de posicao
    // (video de campo 13/12). Scale e transform (nao reflui),
    // elevation so muda ordem de desenho, contorno e fundo.
    // Nada de layoutParams/tamanho/ordem no foco.
    private void animateTvFocus(final View v, boolean has, float scale) {
        if (!isTv()) return;
        if (has) unclipParents(v);
        v.animate().cancel();
        if (MemProfile.low()) {
            // Pouca RAM: seletor instantaneo, sem sombra/elevation.
            float s = has ? 1.03f : 1f;
            v.setScaleX(s); v.setScaleY(s); v.setElevation(0);
            return;
        }
        v.animate().scaleX(has ? scale : 1f).scaleY(has ? scale : 1f)
                .setDuration(140).start();
        v.setElevation(has ? dp(10) : 0);
    }
    // Sem animacao de layout em lugar nenhum na TV: foco nao
    // pode disparar reflow/reordenacao animada dos irmaos.
    private void killLayoutTransitions(View v) {
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            g.setLayoutTransition(null);
            for (int i = 0; i < g.getChildCount(); i++)
                killLayoutTransitions(g.getChildAt(i));
        }
    }
    private void tvCardFocus(final View v, final int baseColor,
                             final int radiusDp, final float scale) {
        if (!isTv()) return;
        v.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override public void onFocusChange(View view, boolean has) {
                view.setBackground(has ? tvFocusBg(baseColor, radiusDp)
                        : rounded(baseColor, radiusDp));
                animateTvFocus(view, has, scale);
            }
        });
    }
    private String tvFocusKey(View v, int index) {
        Object tag = v.getTag();
        if (tag instanceof String && !((String) tag).isEmpty())
            return "tag:" + tag;
        CharSequence desc = v.getContentDescription();
        if (desc != null && desc.length() > 0) return "desc:" + desc;
        if (v instanceof TextView) {
            CharSequence t = ((TextView) v).getText();
            if (t != null && t.length() > 0) return "text:" + t;
        }
        return "idx:" + index + ":" + v.getClass().getSimpleName();
    }
    private void collectFocusables(View v, java.util.List<View> out) {
        if (v == null || v.getVisibility() != View.VISIBLE) return;
        if (v.isFocusable() && v.isEnabled()) out.add(v);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++)
                collectFocusables(g.getChildAt(i), out);
        }
    }
    private void rememberTvFocus() {
        if (!isTv() || screen < 0) return;
        View f = getCurrentFocus();
        if (f == null) return;
        java.util.List<View> all = new ArrayList<View>();
        View root = getWindow() == null ? null
                : getWindow().getDecorView();
        collectFocusables(root, all);
        int idx = all.indexOf(f);
        tvFocusMemory.put(screen, tvFocusKey(f, idx < 0 ? 0 : idx));
    }
    private View findByTvKey(View root, String key) {
        if (key == null) return null;
        java.util.List<View> all = new ArrayList<View>();
        collectFocusables(root, all);
        for (int i = 0; i < all.size(); i++)
            if (key.equals(tvFocusKey(all.get(i), i))) return all.get(i);
        return null;
    }
    private View findByTvTag(View root, String tag) {
        return findByTvKey(root, "tag:" + tag);
    }
    private View findByTvTagPrefix(View root, String prefix) {
        java.util.List<View> all = new ArrayList<View>();
        collectFocusables(root, all);
        for (View v : all) {
            Object t = v.getTag();
            if (t instanceof String && ((String) t).startsWith(prefix))
                return v;
        }
        return null;
    }
    // Foco inicial de cada tela (TV): memoria da tela primeiro;
    // senao o alvo primario; senao o primeiro focavel do conteudo
    // (nunca a nav, salvo tela sem conteudo focavel).
    private void restoreTvFocus(final View root, final int which) {
        if (!isTv()) return;
        root.post(new Runnable() {
            @Override public void run() {
                if (screen != which) return;
                View target = findByTvKey(root, tvFocusMemory.get(which));
                if (target == null) {
                    if (which == 0) target = findByTvTag(root, "home_record");
                    else if (which == 1)
                        target = findByTvTagPrefix(root, "livecell_");
                    else if (which == 2) {
                        target = findByTvTag(root, "timeline_rec");
                        if (target == null)
                            target = findByTvTagPrefix(root, "rec_cam_");
                    } else if (which == 3)
                        target = findByTvTag(root,
                                "theme_" + prefs().getInt("theme", 1));
                    else if (which == 4)
                        target = findByTvTagPrefix(root, "field_");
                    else if (which == 6)
                        target = findByTvTag(root, "timeline_pb");
                    else if (which == 7)
                        target = findByTvTag(root, "diag_self");
                }
                if (target == null) {
                    java.util.List<View> all = new ArrayList<View>();
                    collectFocusables(root, all);
                    for (View v : all) {
                        Object t = v.getTag();
                        if (t instanceof String
                                && ((String) t).startsWith("nav_")) continue;
                        target = v;
                        break;
                    }
                    if (target == null && !all.isEmpty()) target = all.get(0);
                }
                if (target != null) target.requestFocus();
            }
        });
    }
    // Ordem previsivel onde o espacial tropeca: nav em cadeia
    // esquerda/direita (sem volta nas pontas), cima da nav volta
    // ao ultimo item do conteudo, baixo do ultimo item cai na
    // nav selecionada. Resto e espacial (grade, linhas, listas).
    private void wireTvFocusOrder(View root) {
        if (!isTv()) return;
        java.util.List<View> all = new ArrayList<View>();
        collectFocusables(root, all);
        java.util.List<View> nav = new ArrayList<View>();
        java.util.List<View> content = new ArrayList<View>();
        for (View v : all) {
            Object t = v.getTag();
            if (t instanceof String && ((String) t).startsWith("nav_"))
                nav.add(v);
            else content.add(v);
        }
        for (int i = 0; i < nav.size(); i++) {
            View item = nav.get(i);
            if (item.getId() == View.NO_ID) item.setId(View.generateViewId());
            item.setNextFocusLeftId(i > 0 ? nav.get(i - 1).getId()
                    : item.getId());
            item.setNextFocusRightId(i + 1 < nav.size()
                    ? nav.get(i + 1).getId() : item.getId());
            if (!content.isEmpty()) {
                View last = content.get(content.size() - 1);
                if (last.getId() == View.NO_ID)
                    last.setId(View.generateViewId());
                item.setNextFocusUpId(last.getId());
            }
        }
        if (!nav.isEmpty() && !content.isEmpty()) {
            View last = content.get(content.size() - 1);
            View selected = nav.get(Math.min(navSelectedIndex(),
                    nav.size() - 1));
            if (selected.getId() == View.NO_ID)
                selected.setId(View.generateViewId());
            last.setNextFocusDownId(selected.getId());
        }
        // Reproducao: cima da timeline = tela cheia, baixo = zoom -;
        // baixo do zoom = velocidade. Sem armadilha: cima sempre sai.
        View tl = findByTvTag(root, "timeline_pb");
        View fsBtn = findByTvTag(root, "pb_fs");
        View zoomOut = findByTvTag(root, "pb_zoom_out");
        View speed0 = findByTvTag(root, "pb_speed_0");
        if (tl != null && fsBtn != null) {
            if (fsBtn.getId() == View.NO_ID)
                fsBtn.setId(View.generateViewId());
            tl.setNextFocusUpId(fsBtn.getId());
        }
        if (tl != null) {
            if (tl.getId() == View.NO_ID) tl.setId(View.generateViewId());
            if (fsBtn != null) fsBtn.setNextFocusDownId(tl.getId());
            View hide = findByTvTag(root, "pb_hide");
            if (hide != null) hide.setNextFocusDownId(tl.getId());
            View show = findByTvTag(root, "pb_show");
            if (show != null) show.setNextFocusDownId(tl.getId());
            if (zoomOut != null) zoomOut.setNextFocusUpId(tl.getId());
            View zoomIn2 = findByTvTag(root, "pb_zoom_in");
            if (zoomIn2 != null) zoomIn2.setNextFocusUpId(tl.getId());
        }
        if (tl != null && zoomOut != null) {
            if (zoomOut.getId() == View.NO_ID)
                zoomOut.setId(View.generateViewId());
            tl.setNextFocusDownId(zoomOut.getId());
            if (speed0 != null) {
                if (speed0.getId() == View.NO_ID)
                    speed0.setId(View.generateViewId());
                zoomOut.setNextFocusDownId(speed0.getId());
                View zoomIn = findByTvTag(root, "pb_zoom_in");
                if (zoomIn != null) zoomIn.setNextFocusDownId(speed0.getId());
            }
        }
    }
    private long scrubStepMs(long windowDur, int repeatCount) {
        long base = Math.max(10000, windowDur / 60);
        long mult = repeatCount < 6 ? 1 : repeatCount < 14 ? 2
                : repeatCount < 28 ? 4 : 8;
        return base * mult;
    }
    private void stopPtz(boolean sendStop) {
        if (ptzRenew != null) {
            handler.removeCallbacks(ptzRenew);
            ptzRenew = null;
        }
        ptzActiveKey = 0;
        if (sendStop && liveChannel >= 0) {
            int ch = liveChannel;
            Onvif.ptzStop(chIp(ch), chOnvifPort(ch), chUser(ch),
                    chPass(ch), ptzCallback());
        }
    }

    // ---------- dados do canal ----------
    private String chName(int ch) { return prefs().getString("cam_ch" + ch + "_nome", "Câmera " + (ch + 1)); }
    private String chIp(int ch) { return prefs().getString("cam_ch" + ch + "_ip", ""); }
    private String chUser(int ch) { return prefs().getString("cam_ch" + ch + "_user", "admin"); }
    private String chPass(int ch) { return prefs().getString("cam_ch" + ch + "_pass", ""); }
    private String chMac(int ch) { return prefs().getString("cam_ch" + ch + "_mac", ""); }
    private String chPathMain(int ch) { return prefs().getString("ch" + ch + "_pathMain", "/onvif1"); }
    private String chPathSub(int ch) { return prefs().getString("ch" + ch + "_pathSub", "/onvif2"); }
    private int chOnvifPort(int ch) { return prefs().getInt("ch" + ch + "_onvifPort", 5000); }
    private boolean chConfigured(int ch) { return prefs().getBoolean("ch" + ch + "_configured", false); }
    private boolean chRecord(int ch) { return prefs().getBoolean("ch" + ch + "_record", false); }
    // v0.51: camera antiga sem quadro-chave (manual; o player
    // tambem auto-detecta segmento H.264 sem IDR).
    private boolean chLegacy(int ch) { return prefs().getBoolean("ch" + ch + "_legacy", false); }
    private List<Integer> configuredChannels() {
        List<Integer> out = new ArrayList<Integer>();
        for (int i = 0; i < CamRecorder.MAX_CHANNELS; i++) if (chConfigured(i)) out.add(i);
        return out;
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        MemProfile.init(this);
        DiagLog.log("NV-CAT v" + appVersion() + " abriu. Android " + android.os.Build.VERSION.RELEASE
                + " sdk=" + android.os.Build.VERSION.SDK_INT
                + " aparelho=" + android.os.Build.MODEL);
        final Thread.UncaughtExceptionHandler prev =
                Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override public void uncaughtException(Thread th, Throwable e) {
                DiagLog.log("CRASH " + th.getName() + ": " + e);
                for (StackTraceElement el : e.getStackTrace()) DiagLog.log("  " + el);
                if (prev != null) prev.uncaughtException(th, e);
            }
        });
        requestNeededPermissions();
        // v0.32: tira as gravacoes da galeria (.nomedia + MIME
        // generico nas linhas ja indexadas), em segundo plano.
        new Thread(new Runnable() {
            @Override public void run() {
                PublicStorage.hideFromGallery(MainActivity.this);
            }
        }, "nvcat-galeria").start();
        startReachabilityProbe();
        registerUpdateReceiver();
        showSplash();
        // Verificacao silenciosa no maximo 1x/dia, depois do splash.
        handler.postDelayed(new Runnable() {
            @Override public void run() { maybeSilentUpdateCheck(); }
        }, 4500);
    }
    private void requestNeededPermissions() {
        try {
            java.util.List<String> need = new ArrayList<String>();
            String[] perms = {"android.permission.ACCESS_FINE_LOCATION",
                    "android.permission.POST_NOTIFICATIONS"};
            for (String p : perms)
                if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) need.add(p);
            DiagLog.log("Permissoes faltando: " + need);
            if (!need.isEmpty())
                requestPermissions(need.toArray(new String[0]), 42);
        } catch (Exception e) { DiagLog.log("requestPermissions: " + e); }
    }
    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        DiagLog.log("Resultado permissoes: " + Arrays.toString(perms)
                + " " + Arrays.toString(res));
    }

    @Override protected void onDestroy() {
        if (updateReceiver != null) {
            try { unregisterReceiver(updateReceiver); } catch (Exception ignored) {}
            updateReceiver = null;
        }
        stopLivePlayers();
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        MemProfile.logHeap("onTrimMemory nivel=" + level);
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            // Solta caches leves; decoders da grade sao liberados
            // ao sair da tela (stopLivePlayers) e celulas acima
            // do teto nem criam decoder.
            tvFocusMemory.clear();
        }
    }

    @Override protected void onResume() {
        super.onResume();
        // Voltou da tela de permissao de instalacao com download
        // pronto: abre o instalador.
        if (pendingUpdateFile != null && canInstallPackages())
            launchUpdateInstaller();
    }

    // ---------- splash v0.2 (tamanho aprovado) ----------
    private void showSplash() {
        boolean dark = isDark();
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(dark ? Color.rgb(10, 15, 26) : Color.rgb(238, 244, 250));
        ImageView logo = new ImageView(this);
        logo.setImageResource(dark ? R.drawable.splash_white : R.drawable.splash_black);
        logo.setAdjustViewBounds(true);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int screenH = getResources().getDisplayMetrics().heightPixels;
        int logoW = Math.min((int) (screenW * 0.28f), dp(170));
        int logoH = Math.round(logoW * 833f / 547f);
        int maxH = (int) (screenH * 0.38f);
        if (logoH > maxH) { logoH = maxH; logoW = Math.round(logoH * 547f / 833f); }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(logoW, logoH);
        lp.gravity = Gravity.CENTER;
        root.addView(logo, lp);
        TextView credits = text("By @thianmatos", 14, muted(), false);
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        cp.bottomMargin = dp(48);
        root.addView(credits, cp);
        setContentView(root);
        if (MemProfile.low()) {
            logo.setAlpha(1f); credits.setAlpha(1f);
        } else {
            logo.setAlpha(0f); logo.setScaleX(0.92f); logo.setScaleY(0.92f);
            logo.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(900).start();
            credits.setAlpha(0f);
            credits.animate().alpha(1f).setStartDelay(450).setDuration(700).start();
        }
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                if (isFinishing()) return;
                // Primeira abertura: boas-vindas + tutorial, uma vez so.
                if (!prefs().getBoolean("tutorial_visto", false))
                    showOnboarding(0, 0);
                else showScreen(0);
            }
        }, 2000);
    }

    // ---------- boas-vindas + tutorial (primeira abertura) ----------
    // Painel no estilo aprovado pelo Christian: card branco
    // arredondado sobre fundo cinza-azulado claro, logo gato-camera,
    // pilulas pastel, botao preto. Boas-vindas fica ate tocar em
    // Avancar; paineis seguintes tem Pular Tutorial e Avancar.
    private int onboardingReturn = 0;
    private static final String[][] ONBOARDING = {
        // pilula, titulo, pilula2, corpo
        {"👋 Boas-vindas!", "Oi, eu sou o Christian Matos",
         "Criador do NV-CAT Local NVR",
         "Agradeço imensamente pela confiança no meu app de NVR local!\n\n"
         + "Ele foi desenvolvido com muito carinho para que você tenha "
         + "controle total, seguro e prático das suas gravações "
         + "diretamente no seu dispositivo.\n\n"
         + "Aproveite ao máximo o app!"},
        {"📷 O que é o NV-CAT", "Um NVR local e universal",
         "Sem conta · sem nuvem obrigatória",
         "O NV-CAT transforma este aparelho num gravador de câmeras "
         + "ONVIF/RTSP genéricas, de qualquer marca.\n\n"
         + "Tudo fica aqui: ao vivo, gravações e linha do tempo rodam "
         + "na sua rede local, sem servidor de terceiros e sem "
         + "assinatura."},
        {"➕ Adicionar câmera", "Identidade por MAC",
         "Nunca grava a câmera errada",
         "Busque na rede ou cadastre pelo IP, com usuário e senha da "
         + "câmera.\n\n"
         + "Cada canal fica amarrado ao MAC da câmera e exige a prova "
         + "de senha: se outro aparelho aparecer naquele IP, o canal "
         + "fica offline em vez de gravar a câmera errada."},
        {"🎥 Ao Vivo", "Grade, tela cheia e PTZ",
         "Toque numa câmera para ampliar",
         "Na grade você vê todas as câmeras de uma vez. Tocando numa, "
         + "ela abre em tela cheia no stream principal.\n\n"
         + "Câmeras com PTZ giram pelos controles na tela, e o botão de "
         + "ocultar some com a interface deixando só a imagem."},
        {"🔴 Gravação", "Um botão liga tudo",
         "Segmentos de 1 minuto",
         "O botão único da Home liga e desliga a gravação de todos os "
         + "canais de uma vez.\n\n"
         + "As gravações vão para a pasta Download/Gravações NV-CAT, "
         + "organizadas por câmera e dia, fora da galeria — fáceis de "
         + "achar no app Arquivos."},
        {"⏪ Reprodução", "Linha do tempo por relógio",
         "Arraste, aproxime, exporte",
         "Em Gravações, a linha do tempo mostra o dia pelo horário: "
         + "arraste para buscar, use pinça ou −/+ para o zoom e "
         + "● Agora para voltar à borda ao vivo.\n\n"
         + "Dá para mudar a velocidade e usar Gravar trecho para "
         + "exportar só o pedaço que interessa."},
        {"🔒 Segurança", "Senha e IP que muda",
         "Sua rede, suas regras",
         "Use uma senha própria em cada câmera: é ela que prova a "
         + "identidade junto com o MAC.\n\n"
         + "Se o roteador trocar o IP da câmera, o NV-CAT procura o "
         + "MAC dela na rede e reconecta sozinho no endereço novo."},
        {"💡 Dicas", "Para gravar sem dor de cabeça",
         "Reserva de IP + câmeras sem IDR",
         "Reserve o IP de cada câmera no roteador: a reconexão fica "
         + "instantânea e nada se perde.\n\n"
         + "Algumas câmeras baratas não mandam quadro-chave (IDR). O "
         + "NV-CAT reconhece esse caso e prepara a imagem em silêncio "
         + "antes de mostrar, sem tela verde."},
    };

    private void finishOnboarding() {
        prefs().edit().putBoolean("tutorial_visto", true).apply();
        DiagLog.log("Tutorial concluido/pulado; voltando para tela "
                + onboardingReturn);
        showScreen(onboardingReturn);
    }

    private TextView onboardingPill(String label, int bgColor) {
        TextView t = text(label, 13, Color.rgb(23, 32, 48), false);
        t.setBackground(rounded(bgColor, 999));
        t.setPadding(dp(12), dp(5), dp(12), dp(5));
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    private void showOnboarding(final int index, int returnScreen) {
        onboardingReturn = returnScreen;
        screen = -1;
        stopSegmentPlayer();
        stopLivePlayers();
        if (!isTv()) setRequestedOrientation(
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        systemBars(Color.rgb(232, 238, 244), true);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.rgb(232, 238, 244));
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setGravity(Gravity.CENTER);
        if (isTv()) outer.setPadding(
                Math.max(dp(48), dp(screenWidthDp() * 5 / 100)),
                Math.max(dp(28), dp(screenHeightDp() * 5 / 100)),
                Math.max(dp(48), dp(screenWidthDp() * 5 / 100)),
                Math.max(dp(28), dp(screenHeightDp() * 5 / 100)));
        else outer.setPadding(dp(18), dp(28), dp(18), dp(28));
        scroll.addView(outer, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        if (isTv()) card.setPadding(dp(36), dp(18), dp(36), dp(14));
        else card.setPadding(dp(28), dp(30), dp(28), dp(24));
        GradientDrawable cardBg = rounded(Color.rgb(244, 248, 252), 32);
        cardBg.setStroke(dp(1), Color.WHITE);
        card.setBackground(cardBg);
        card.setElevation(dp(6));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        if (isTv()) {
            cardLp.width = dp(640);
            // Altura travada na area segura 16:9: nunca vaza
            // topo/baixo; conteudo rola dentro se precisar.
            cardLp.height = dp(Math.max(300,
                    screenHeightDp() * 90 / 100));
        }
        cardLp.gravity = Gravity.CENTER_HORIZONTAL;
        outer.addView(card, cardLp);
        // TV: miolo rolavel (logo/textos), botoes fixos embaixo
        // do card, sempre visiveis.
        LinearLayout cardBody = card;
        if (isTv()) {
            ScrollView inner = new ScrollView(this);
            inner.setClipToPadding(false);
            cardBody = new LinearLayout(this);
            cardBody.setOrientation(LinearLayout.VERTICAL);
            inner.addView(cardBody, new ScrollView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            card.addView(inner, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }

        String[] panel = ONBOARDING[index];
        boolean welcome = index == 0;
        boolean last = index == ONBOARDING.length - 1;

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.splash_black);
        logo.setAdjustViewBounds(true);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int logoW = isTv() ? dp(welcome ? 84 : 60)
                : dp(welcome ? 150 : 92);
        int logoH = Math.round(logoW * 833f / 547f);
        LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(logoW, logoH);
        logoLp.gravity = Gravity.CENTER_HORIZONTAL;
        cardBody.addView(logo, logoLp);

        TextView pill = onboardingPill(panel[0], Color.rgb(190, 216, 242));
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pillLp.topMargin = dp(isTv() ? 10 : 22);
        cardBody.addView(pill, pillLp);

        TextView title = text(panel[1], 26, Color.rgb(17, 24, 39), true);
        if (isTv()) title.setTextSize(24);
        LinearLayout.LayoutParams titleLp = matchWrap(isTv() ? 8 : 12);
        cardBody.addView(title, titleLp);

        TextView pill2 = onboardingPill(panel[2], Color.rgb(250, 227, 200));
        LinearLayout.LayoutParams pill2Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pill2Lp.topMargin = dp(10);
        cardBody.addView(pill2, pill2Lp);

        TextView body = text(panel[3], 16, Color.rgb(31, 41, 55), false);
        if (isTv()) body.setTextSize(16);
        body.setLineSpacing(0, 1.18f);
        cardBody.addView(body, matchWrap(isTv() ? 10 : 18));

        // Pontinhos de progresso (boas-vindas + paineis).
        LinearLayout dots = new LinearLayout(this);
        dots.setOrientation(LinearLayout.HORIZONTAL);
        dots.setGravity(Gravity.CENTER);
        for (int i = 0; i < ONBOARDING.length; i++) {
            View dot = new View(this);
            dot.setBackground(rounded(i == index
                    ? Color.rgb(17, 24, 39) : Color.rgb(190, 205, 220), 999));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    dp(i == index ? 22 : 8), dp(8));
            if (i > 0) dlp.leftMargin = dp(6);
            dots.addView(dot, dlp);
        }
        LinearLayout.LayoutParams dotsLp = matchWrap(isTv() ? 12 : 24);
        card.addView(dots, dotsLp);

        if (welcome) {
            Button next = pillButton("Avançar", Color.rgb(17, 17, 17),
                    Color.WHITE);
            next.setTextSize(isTv() ? 17 : 16);
            LinearLayout.LayoutParams nlp = matchWrap(isTv() ? 10 : 18);
            nlp.height = dp(56);
            card.addView(next, nlp);
            actionButton(next, Color.rgb(17, 17, 17), Color.WHITE,
                    new Runnable() {
                        @Override public void run() {
                            showOnboarding(1, onboardingReturn);
                        }
                    });
            if (isTv()) next.requestFocus();
        } else {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            Button skip = pillButton("Pular Tutorial",
                    Color.rgb(220, 233, 245), Color.rgb(23, 32, 48));
            skip.setTextSize(isTv() ? 16 : 15);
            Button next = pillButton(last ? "Começar" : "Avançar",
                    Color.rgb(17, 17, 17), Color.WHITE);
            next.setTag("onboarding_next");
            next.setTextSize(isTv() ? 17 : 16);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    0, dp(56), 1f);
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                    0, dp(56), 1.2f);
            nlp.leftMargin = dp(12);
            row.addView(skip, slp);
            row.addView(next, nlp);
            card.addView(row, matchWrap(18));
            actionButton(skip, Color.rgb(220, 233, 245),
                    Color.rgb(23, 32, 48), new Runnable() {
                        @Override public void run() { finishOnboarding(); }
                    });
            actionButton(next, Color.rgb(17, 17, 17), Color.WHITE,
                    new Runnable() {
                        @Override public void run() {
                            if (last) finishOnboarding();
                            else showOnboarding(index + 1, onboardingReturn);
                        }
                    });
            if (isTv()) next.requestFocus();
        }

        TextView footer = text(
                "Desenvolvido com dedicação por Christian Matos • NV-CAT",
                12, Color.rgb(96, 112, 134), false);
        footer.setGravity(Gravity.CENTER);
        if (isTv()) footer.setTextSize(12);
        card.addView(footer, matchWrap(isTv() ? 8 : 16));

        if (isTv()) killLayoutTransitions(root);
        setContentView(root);
        DiagLog.log("Onboarding painel " + (index + 1) + "/"
                + ONBOARDING.length);
    }

    // ---------- componentes ----------
    private TextView text(String v, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(v); t.setTextSize(sp * tvTextScale()); t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private LinearLayout iconTitle(int iconRes, String label) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        ImageView icon = new ImageView(this);
        icon.setImageResource(iconRes);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        row.addView(icon, new LinearLayout.LayoutParams(dp(26), dp(26)));
        TextView t = text(label, 16, fg(), true);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tp.leftMargin = dp(9);
        row.addView(t, tp);
        return row;
    }
    private int screenWidthDp() {
        return Math.round(getResources().getDisplayMetrics().widthPixels
                / getResources().getDisplayMetrics().density);
    }
    private int screenHeightDp() {
        return Math.round(getResources().getDisplayMetrics().heightPixels
                / getResources().getDisplayMetrics().density);
    }
    private int clampDp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color); g.setCornerRadius(dp(radiusDp));
        return g;
    }
    private LinearLayout cardBox(int color) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(16), dp(18), dp(16));
        box.setBackground(rounded(color, 26));
        return box;
    }

    // Botao que desenha icone (sozinho ou com rotulo) geometricamente
    // centrado. O compound drawable do TextView fica encostado na
    // esquerda do botao (seta direita do pad colada no anel central,
    // Foto/Girar descentralizados) -- aqui o grupo icone+texto e
    // medido e desenhado no centro exato, nas duas orientacoes.
    private class IconButton extends Button {
        android.graphics.drawable.Drawable icon;
        int iconSizeDp = 22;
        boolean iconWithText = false;
        boolean tintedIcon = true;
        IconButton(Context c) { super(c); }
        @Override protected void onDraw(android.graphics.Canvas canvas) {
            // Icone+rotulo: compound drawable + desenho normal do
            // TextView (grupo centrado pelo gravity CENTER). O desenho
            // manual anterior escondia icone E texto no aparelho
            // (Ligar gravacao, Diagnostico, Foto/Girar vazios na v0.17).
            if (icon == null || iconWithText) { super.onDraw(canvas); return; }
            int sz = dp(iconSizeDp);
            int left = (getWidth() - sz) / 2;
            int top = (getHeight() - sz) / 2;
            icon.setBounds(left, top, left + sz, top + sz);
            icon.draw(canvas);
        }
    }
    private Button pillButton(String label, int color, int textColor) {
        Button b = new IconButton(this);
        b.setGravity(Gravity.CENTER);
        b.setText(label); b.setTextSize(15 * tvTextScale()); b.setTextColor(textColor);
        b.setAllCaps(false); b.setFocusable(true); b.setFocusableInTouchMode(false);
        b.setMinWidth(0); b.setMinimumWidth(0);
        b.setBackground(pillBg(color));
        if (isTv()) {
            b.setOnFocusChangeListener(new View.OnFocusChangeListener() {
                @Override public void onFocusChange(View v, boolean has) {
                    animateTvFocus(v, has, 1.06f);
                }
            });
        }
        b.setPadding(dp(16), dp(8), dp(16), dp(8));
        return b;
    }
    private void setBtnIcon(Button b, int res, int tint) {
        android.graphics.drawable.Drawable d = getDrawable(res);
        if (d != null && b instanceof IconButton) {
            d = d.mutate(); d.setTint(tint);
            IconButton ib = (IconButton) b;
            ib.icon = d; ib.iconSizeDp = 20; ib.iconWithText = true; ib.tintedIcon = true;
            d.setBounds(0, 0, dp(20), dp(20));
            b.setCompoundDrawables(d, null, null, null);
            b.setCompoundDrawablePadding(dp(8));
            b.invalidate();
        }
    }
    private void setBtnIconCenter(Button b, int res, int tint) {
        android.graphics.drawable.Drawable d = getDrawable(res);
        if (d != null && b instanceof IconButton) {
            d = d.mutate(); d.setTint(tint);
            IconButton ib = (IconButton) b;
            ib.icon = d; ib.iconSizeDp = 24; ib.iconWithText = false; ib.tintedIcon = true;
            b.setCompoundDrawables(null, null, null, null);
            b.invalidate();
        }
    }
    private void setBtnIconColor(Button b, int res) {
        android.graphics.drawable.Drawable d = getDrawable(res);
        if (d != null && b instanceof IconButton) {
            IconButton ib = (IconButton) b;
            d = d.mutate();
            ib.icon = d; ib.iconSizeDp = 26; ib.iconWithText = true; ib.tintedIcon = false;
            d.setBounds(0, 0, dp(26), dp(26));
            b.setCompoundDrawables(d, null, null, null);
            b.setCompoundDrawablePadding(dp(8));
            b.invalidate();
        }
    }
    private void buzz() {
        try {
            Vibrator v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            if (v != null && v.hasVibrator()) v.vibrate(28);
        } catch (Exception ignored) {}
    }
    private void pressedStyle(Button b, boolean pressed, int normalColor, int normalText) {
        b.setPressed(pressed);
        b.setBackground(pressed ? rounded(accent(), 999)
                : pillBg(normalColor));
        b.setTextColor(pressed ? Color.WHITE : normalText);
        if (b instanceof IconButton && ((IconButton) b).icon != null
                && ((IconButton) b).tintedIcon)
            ((IconButton) b).icon.setTint(pressed ? Color.WHITE : normalText);
        float baseScale = isTv() && b.hasFocus() ? 1.06f : 1f;
        b.setScaleX(pressed ? baseScale * 0.96f : baseScale);
        b.setScaleY(pressed ? baseScale * 0.96f : baseScale);
    }
    private Button feedbackButton(final Button b, final int normalColor, final int normalText) {
        b.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent e) {
                if (e.getAction() == MotionEvent.ACTION_DOWN) {
                    pressedStyle(b, true, normalColor, normalText); buzz();
                    if (scheduleAutoHidePanel != null) scheduleAutoHidePanel.run();
                } else if (e.getAction() == MotionEvent.ACTION_UP
                        || e.getAction() == MotionEvent.ACTION_CANCEL) {
                    pressedStyle(b, false, normalColor, normalText);
                }
                return false;
            }
        });
        return b;
    }
    // Botao de acao com toque explicito (ACTION_UP executa): nao depende
    // do click sintetizado nem briga com o toque no video atras do painel.
    private void actionButton(final Button b, final int normalColor,
                              final int normalText, final Runnable action) {
        b.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent e) {
                int a = e.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) {
                    pressedStyle(b, true, normalColor, normalText); buzz();
                    return true;
                }
                if (a == MotionEvent.ACTION_UP) {
                    pressedStyle(b, false, normalColor, normalText);
                    if (e.getX() >= 0 && e.getX() <= v.getWidth()
                            && e.getY() >= 0 && e.getY() <= v.getHeight())
                        action.run();
                    return true;
                }
                if (a == MotionEvent.ACTION_CANCEL) {
                    pressedStyle(b, false, normalColor, normalText);
                    return true;
                }
                return true;
            }
        });
        // TV/D-pad e acessibilidade continuam pelo click.
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { action.run(); }
        });
    }
    // Rotulo em uma linha so, sem quebrar palavra (nav, chips, tema).
    private Button oneLine(Button b, int sp) {
        b.setTextSize(sp * tvTextScale());
        b.setSingleLine(true);
        b.setMaxLines(1);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setIncludeFontPadding(false);
        return b;
    }
    // Caminho longo encurtado no meio: mantem comeco e fim legiveis.
    private String shortPath(String path) {
        if (path == null || path.length() <= 38) return path;
        int slash = path.lastIndexOf('/');
        String tail = slash >= 0 ? path.substring(slash) : path;
        int slash2 = slash > 0 ? path.lastIndexOf('/', slash - 1) : -1;
        if (slash2 > 0) tail = path.substring(slash2);
        int headEnd = path.indexOf('/', 1);
        String head = headEnd > 0 ? path.substring(0, headEnd) : "";
        return head + "/…" + tail;
    }
    private TextView exactPathLine(String path, int color) {
        TextView t = text("Pasta: " + path, 12, color, false);
        t.setTypeface(Typeface.MONOSPACE);
        t.setTextIsSelectable(true);
        return t;
    }
    private TextView pathLine(String path, int color) {
        TextView t = text("Pasta: " + shortPath(path), 12, color, false);
        t.setTypeface(Typeface.MONOSPACE);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        return t;
    }
    private LinearLayout.LayoutParams matchWrap(int topMargin) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(topMargin);
        return p;
    }
    private void toast(String msg) { Toast.makeText(this, msg, Toast.LENGTH_LONG).show(); }

    // ---------- estrutura com nav pill preta ----------
    private void showScreen(int which) {
        if (isTv()) {
            rememberTvFocus();
            if (screen == 5 && which != 5) stopPtz(true);
            if (!tvBackNavigating && screen >= 0 && which != screen) {
                boolean fromTop = screen >= 0 && screen <= 3;
                boolean toTop = which >= 0 && which <= 3;
                if (toTop) {
                    // Troca de aba ou volta pra cima: pilha zera,
                    // Back nao ressuscita tela de detalhe antiga.
                    tvBackStack.clear();
                } else if (fromTop || screen == 6 || screen == 7
                        || screen == 4) {
                    tvBackStack.add(screen);
                }
            }
            tvBackNavigating = false;
        }
        stopSegmentPlayer();
        stopLivePlayers();
        screen = which;
        boolean pbFs = which == 6 && playbackFullscreen;
        if (!isTv()) {
            if (which == 6) setRequestedOrientation(playbackFullscreen
                    ? ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                    : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
            else setRequestedOrientation(
                    ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        }
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(pbFs ? Color.BLACK : bg());
        if (pbFs) {
            // Imersivo: sem barras do sistema sobre o video.
            try {
                getWindow().getDecorView().setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
            } catch (Exception ignored) {}
        } else {
            try {
                int flags = getWindow().getDecorView()
                        .getSystemUiVisibility();
                flags &= ~(View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
                getWindow().getDecorView().setSystemUiVisibility(flags);
            } catch (Exception ignored) {}
            systemBars(bg(), !isDark());
        }
        ScrollView scroll = new ScrollView(this);
        scroll.setClipToPadding(false);
        if (isTv()) {
            // Seletor 1.06 nao pode ser cortado pelos pais.
            root.setClipChildren(false);
            scroll.setClipChildren(false);
        }
        scroll.setFillViewport(pbFs);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        // Overscan TV: 5% nas laterais (e topo), nav dentro da
        // area segura embaixo.
        int pad = isTv() ? Math.max(dp(48), dp(screenWidthDp() * 5 / 100)) : dp(20);
        if (isTv()) content.setClipChildren(false);
        if (pbFs) content.setPadding(0, 0, 0, 0);
        else content.setPadding(pad, isTv()
                ? Math.max(dp(40), dp(screenHeightDp() * 5 / 100))
                : dp(36), pad, dp(150));
        scroll.addView(content);
        root.addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (which == 0) buildHome(content);
        else if (which == 1) buildLive(content);
        else if (which == 2) buildRecordings(content);
        else if (which == 3) buildSettings(content);
        else if (which == 4) buildChannelForm(content);
        else if (which == 6) buildPlayback(content);
        else if (which == 7) buildDiagnostics(content);
        if (!pbFs) root.addView(bottomNav(), navParams());
        if (isTv()) killLayoutTransitions(root);
        setContentView(root);
        if (isTv()) {
            wireTvFocusOrder(root);
            restoreTvFocus(root, which);
        }
    }

    private FrameLayout.LayoutParams navParams() {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(
                isTv() ? dp(560) : ViewGroup.LayoutParams.MATCH_PARENT, dp(74));
        p.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        p.leftMargin = dp(18); p.rightMargin = dp(18);
        p.bottomMargin = isTv() ? Math.max(dp(24), dp(screenHeightDp() * 4 / 100)) : dp(16);
        return p;
    }

    // v0.29: pintura da nav centralizada. Bug da foto 13/12: os 4
    // itens azuis -- o toque pintava o fundo de azul pressionado e
    // NUNCA restaurava no ACTION_UP, e o requestFocus no celular
    // deixava o fundo de foco preso. Agora: exatamente UM
    // selecionado, pressionado so no item tocado e transiente,
    // repintura completa a cada mudanca.
    private int navSelectedIndex() {
        if (screen == 5) return 1;
        if (screen == 6) return 2;
        if (screen == 7) return 3;
        return screen >= 0 && screen <= 3 ? screen : 0;
    }
    private void paintNavItem(View item, boolean selected,
                              boolean pressed, boolean focused) {
        int bg = pressed ? Color.rgb(56, 84, 124)
                : (selected ? Color.rgb(28, 42, 62) : Color.TRANSPARENT);
        if (focused && isTv()) {
            item.setBackground(tvFocusBg(bg, 22));
        } else {
            item.setBackground(rounded(bg, 22));
        }
        if (!isTv()) {
            item.setScaleX(pressed ? 0.94f : 1f);
            item.setScaleY(pressed ? 0.94f : 1f);
        }
        // TV: escala e so do seletor (animateTvFocus); pintar
        // nao mexe em transform, tamanho nem ordem.
        item.invalidate();
    }
    private LinearLayout bottomNav() {
        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setGravity(Gravity.CENTER);
        nav.setPadding(dp(14), dp(8), dp(14), dp(8));
        // Seletor desenha por cima sem empurrar irmaos; ordem
        // fixa Home/Ao Vivo/Gravacoes/Ajustes, nunca reordena.
        nav.setClipChildren(false);
        nav.setClipToPadding(false);
        nav.setLayoutTransition(null);
        nav.setBackground(rounded(Color.BLACK, 999));
        String[] labels = {"Home", "Ao Vivo", "Gravações", "Ajustes"};
        int[] icons = {R.drawable.ic_nav_home, R.drawable.ic_nav_live,
                R.drawable.ic_nav_recordings, R.drawable.ic_nav_settings};
        int[] iconsSel = {R.drawable.ic_nav_home_selected,
                R.drawable.ic_nav_live_selected,
                R.drawable.ic_nav_recordings_selected,
                R.drawable.ic_nav_settings_selected};
        final int selectedIndex = navSelectedIndex();
        final View[] items = new View[labels.length];
        for (int i = 0; i < labels.length; i++) {
            final int target = i;
            final boolean selected = i == selectedIndex;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setFocusable(true);
            item.setFocusableInTouchMode(false);
            item.setClickable(true);
            item.setContentDescription(labels[i]
                    + (selected ? ", selecionado" : ""));
            item.setTag("nav_" + i);
            item.setPadding(dp(2), dp(4), dp(2), dp(2));
            items[i] = item;
            paintNavItem(item, selected, false, false);
            item.setOnFocusChangeListener(new View.OnFocusChangeListener() {
                public void onFocusChange(View v, boolean has) {
                    // TV: contorno cinza sombreado + zoom 1.06.
                    // Celular: nao pinta fundo (azul preso v0.27/28).
                    paintNavItem(v, target == selectedIndex, false, has);
                    animateTvFocus(v, has, 1.06f);
                }
            });
            ImageView icon = new ImageView(this);
            icon.setImageResource(selected ? iconsSel[i] : icons[i]);
            icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            int iconSize = isTv() ? dp(28) : dp(25);
            item.addView(icon, new LinearLayout.LayoutParams(iconSize, iconSize));
            TextView label = text(labels[i], isTv() ? 12 : 11,
                    selected ? Color.WHITE : Color.rgb(154, 163, 173), selected);
            label.setSingleLine(true);
            label.setMaxLines(1);
            label.setEllipsize(TextUtils.TruncateAt.END);
            label.setIncludeFontPadding(false);
            label.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(2);
            item.addView(label, lp);
            item.setOnTouchListener(new View.OnTouchListener() {
                @Override public boolean onTouch(View v, MotionEvent e) {
                    int a = e.getActionMasked();
                    if (a == MotionEvent.ACTION_DOWN) {
                        for (int j = 0; j < items.length; j++)
                            paintNavItem(items[j], j == selectedIndex,
                                    j == target, items[j].hasFocus());
                    } else if (a == MotionEvent.ACTION_UP
                            || a == MotionEvent.ACTION_CANCEL) {
                        for (int j = 0; j < items.length; j++)
                            paintNavItem(items[j], j == selectedIndex,
                                    false, items[j].hasFocus());
                    }
                    return false;
                }
            });
            item.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    DiagLog.log("Nav toque -> tela " + target);
                    handler.post(new Runnable() {
                        @Override public void run() { showScreen(target); }
                    });
                }
            });
            nav.addView(item, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            // Foco inicial da tela e decidido em restoreTvFocus
            // (memoria ou alvo primario), nao sempre a nav.
        }
        return nav;
    }


    // ---------- atualizacao (GitHub Releases) ----------
    // Logo do cabecalho clicavel + verificacao silenciosa 1x/dia.
    // Janela no estilo aprovado: card branco arredondado, logo,
    // pilula versao/tamanho, caixa "O que ha de novo", botoes
    // Atualizar depois (cinza) / Atualizar agora (preto).
    private static final String UPDATE_API =
            "https://api.github.com/repos/thianmatos/NV-CAT/releases/latest";

    private void maybeSilentUpdateCheck() {
        if (isFinishing()) return;
        if (!prefs().getBoolean("tutorial_visto", false)) return;
        long last = prefs().getLong("update_last_check", 0);
        pendingDownloadedApk(); // limpa pendente ja instalado
        if (System.currentTimeMillis() - last < 24L * 3600 * 1000) return;
        checkForUpdate(false);
    }

    private int[] parseVersion(String v) {
        if (v == null) return new int[]{0};
        String t = v.trim();
        if (t.startsWith("v") || t.startsWith("V")) t = t.substring(1);
        int dash = t.indexOf('-');
        if (dash >= 0) t = t.substring(0, dash);
        String[] parts = t.split("\\.");
        int[] out = new int[Math.max(1, parts.length)];
        for (int i = 0; i < parts.length; i++) {
            try { out[i] = Integer.parseInt(parts[i].replaceAll("[^0-9]", "")); }
            catch (Exception e) { out[i] = 0; }
        }
        return out;
    }
    private int compareVersions(String a, String b) {
        int[] va = parseVersion(a), vb = parseVersion(b);
        int n = Math.max(va.length, vb.length);
        for (int i = 0; i < n; i++) {
            int x = i < va.length ? va[i] : 0;
            int y = i < vb.length ? vb[i] : 0;
            if (x != y) return x < y ? -1 : 1;
        }
        return 0;
    }
    private String formatSize(long bytes) {
        if (bytes <= 0) return "";
        if (bytes < 1024 * 1024)
            return Math.max(1, Math.round(bytes / 1024f)) + " KB";
        float mb = bytes / (1024f * 1024f);
        if (mb < 10) return String.format(Locale.US, "%.1f MB", mb);
        return Math.round(mb) + " MB";
    }


    // Toque no logo: se ja existe atualizacao baixada e nao
    // instalada, oferece instalar; senao verifica no GitHub.
    private java.io.File pendingDownloadedApk() {
        String ver = prefs().getString("update_pending_version", "");
        String name = prefs().getString("update_pending_name", "");
        java.io.File dir = new java.io.File(getCacheDir(), "updates");
        java.io.File f = name.isEmpty() ? null : new java.io.File(dir, name);
        if (f == null || !f.exists() || f.length() == 0) {
            // Sem registro: procura APK no cache e le a versao do nome.
            java.io.File[] files = dir.listFiles();
            if (files != null) for (java.io.File x : files) {
                if (x.getName().toLowerCase(Locale.US).endsWith(".apk")
                        && x.length() > 0) { f = x; name = x.getName(); break; }
            }
            if (f == null || !f.exists()) return null;
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("v?(\\d+\\.\\d+(?:\\.\\d+)?)").matcher(name);
            ver = m.find() ? m.group(1) : "";
        }
        if (ver.isEmpty() || compareVersions(ver, appVersion()) <= 0) {
            // Ja instalada (ou desconhecida): limpa o pendente.
            try { f.delete(); } catch (Exception ignored) {}
            prefs().edit().remove("update_pending_version")
                    .remove("update_pending_name")
                    .remove("update_pending_url").apply();
            return null;
        }
        pendingUpdateFile = f;
        pendingUpdateName = name;
        pendingUpdateUrl = prefs().getString("update_pending_url", "");
        return f;
    }

    private void onLogoUpdateTap() {
        java.io.File f = pendingDownloadedApk();
        if (f == null) { checkForUpdate(true); return; }
        final String ver = prefs().getString("update_pending_version", "");
        final String url = pendingUpdateUrl;
        final String name = pendingUpdateName;
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(rounded(Color.WHITE, 28));
        card.setPadding(dp(28), dp(24), dp(28), dp(24));
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.splash_black);
        logo.setAdjustViewBounds(true);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int lw = dp(isTv() ? 56 : 64);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                lw, Math.round(lw * 833f / 547f));
        llp.gravity = Gravity.CENTER_HORIZONTAL;
        card.addView(logo, llp);
        TextView title = new TextView(this);
        title.setText("Atualização baixada");
        title.setTextSize(isTv() ? 26 : 23);
        title.setTextColor(Color.rgb(17, 24, 39));
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        card.addView(title, matchWrap(14));
        TextView sub = new TextView(this);
        sub.setText("A v" + ver + " já foi baixada e ainda não foi instalada.");
        sub.setTextSize(isTv() ? 17 : 15);
        sub.setTextColor(Color.rgb(55, 65, 81));
        sub.setGravity(Gravity.CENTER);
        card.addView(sub, matchWrap(10));
        final Button install = pillButton("Instalar agora",
                Color.rgb(17, 17, 17), Color.WHITE);
        install.setTextSize(isTv() ? 17 : 15);
        card.addView(install, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(isTv() ? 56 : 52)));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        final Button again = pillButton("Baixar novamente",
                Color.rgb(237, 242, 247), Color.rgb(17, 24, 39));
        again.setTextSize(isTv() ? 16 : 14);
        final Button later = pillButton("Depois",
                Color.rgb(237, 242, 247), Color.rgb(17, 24, 39));
        later.setTextSize(isTv() ? 16 : 14);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                0, dp(isTv() ? 52 : 48), 1f);
        alp.rightMargin = dp(10);
        row.addView(again, alp);
        row.addView(later, new LinearLayout.LayoutParams(
                0, dp(isTv() ? 52 : 48), 1f));
        card.addView(row, matchWrap(12));
        install.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dialog.dismiss();
                if (canInstallPackages()) launchUpdateInstaller();
                else requestInstallPermission();
            }
        });
        again.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dialog.dismiss();
                if (url != null && !url.isEmpty())
                    startUpdateDownload(url, name, ver);
                else checkForUpdate(true);
            }
        });
        later.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { dialog.dismiss(); }
        });
        int cardW = isTv()
                ? Math.min(dp(640), dp(screenWidthDp() * 82 / 100))
                : Math.min(dp(460), dp(screenWidthDp() - 36));
        FrameLayout outer = new FrameLayout(this);
        outer.setPadding(dp(18), dp(18), dp(18), dp(18));
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                cardW, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.gravity = Gravity.CENTER;
        outer.addView(card, clp);
        dialog.setContentView(outer);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(
                    new ColorDrawable(Color.TRANSPARENT));
            dialog.getWindow().setLayout(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT);
        }
        dialog.show();
        if (isTv()) install.requestFocus();
    }

    private void checkForUpdate(final boolean manual) {
        if (updateChecking) {
            if (manual) toast("Verificando atualização…");
            return;
        }
        updateChecking = true;
        if (manual) toast("Verificando atualização…");
        new Thread(new Runnable() {
            @Override public void run() {
                String tag = null, body = "", assetUrl = null, assetName = "";
                long assetSize = 0;
                String error = null;
                try {
                    HttpURLConnection c = (HttpURLConnection)
                            new URL(UPDATE_API).openConnection();
                    c.setConnectTimeout(8000);
                    c.setReadTimeout(8000);
                    c.setRequestProperty("Accept", "application/vnd.github+json");
                    c.setRequestProperty("User-Agent", "NV-CAT/" + appVersion());
                    int codeHttp = c.getResponseCode();
                    if (codeHttp != 200) throw new Exception("HTTP " + codeHttp);
                    BufferedReader r = new BufferedReader(new InputStreamReader(
                            c.getInputStream(), "UTF-8"));
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = r.readLine()) != null) sb.append(line);
                    r.close();
                    org.json.JSONObject j = new org.json.JSONObject(sb.toString());
                    tag = j.optString("tag_name", "");
                    body = j.optString("body", "");
                    org.json.JSONArray assets = j.optJSONArray("assets");
                    String bestUrl = null, bestName = "";
                    long bestSize = 0;
                    int bestScore = -1;
                    if (assets != null) {
                        for (int i = 0; i < assets.length(); i++) {
                            org.json.JSONObject a = assets.optJSONObject(i);
                            if (a == null) continue;
                            String name = a.optString("name", "");
                            if (!name.toLowerCase(Locale.US).endsWith(".apk")) continue;
                            String lower = name.toLowerCase(Locale.US);
                            // Canal pelo pacote: TV so asset tv, Teste
                            // so asset teste, oficial exclui os dois.
                            String pkg = getPackageName();
                            boolean isTvAsset = lower.contains("tv");
                            boolean isTesteAsset = lower.contains("teste");
                            if (pkg.endsWith(".tv")) { if (!isTvAsset) continue; }
                            else if (pkg.endsWith(".teste")) { if (!isTesteAsset) continue; }
                            else if (isTvAsset || isTesteAsset) continue;
                            int score = 2;
                            if (score > bestScore) {
                                bestScore = score;
                                bestUrl = a.optString("browser_download_url", null);
                                bestName = name;
                                bestSize = a.optLong("size", 0);
                            }
                        }
                    }
                    assetUrl = bestUrl; assetName = bestName; assetSize = bestSize;
                } catch (Exception e) {
                    error = String.valueOf(e.getMessage());
                }
                prefs().edit().putLong("update_last_check",
                        System.currentTimeMillis()).apply();
                final String fTag = tag, fBody = body, fUrl = assetUrl,
                        fName = assetName, fError = error;
                final long fSize = assetSize;
                handler.post(new Runnable() {
                    @Override public void run() {
                        updateChecking = false;
                        if (isFinishing()) return;
                        if (fError != null || fTag == null || fTag.isEmpty()) {
                            DiagLog.log("Atualizacao: falha na verificacao: " + fError);
                            if (manual)
                                toast("Não foi possível verificar a atualização agora.");
                            return;
                        }
                        String latest = fTag.startsWith("v")
                                ? fTag.substring(1) : fTag;
                        DiagLog.log("Atualizacao: instalada=" + appVersion()
                                + " ultima=" + latest);
                        if (compareVersions(latest, appVersion()) > 0
                                && fUrl != null && !fUrl.isEmpty()) {
                            showUpdateDialog(latest, fSize, fBody, fUrl, fName);
                        } else if (manual
                                && compareVersions(latest, appVersion()) > 0) {
                            DiagLog.log("Atualizacao: sem asset para o canal "
                                    + getPackageName());
                            toast("Ainda não há atualização publicada para esta versão.");
                        } else if (manual) {
                            toast("Você já está na versão mais recente");
                        }
                    }
                });
            }
        }, "nvcat-update").start();
    }

    private List<String> releaseBullets(String body) {
        List<String> out = new ArrayList<String>();
        if (body != null) {
            for (String raw : body.split("\n")) {
                String t = raw.trim();
                if (t.isEmpty() || t.startsWith("#") || t.startsWith("```")
                        || t.startsWith("![")) continue;
                t = t.replaceAll("^[-*•]\\s+", "");
                t = t.replace("**", "").replace("`", "");
                // Links markdown viram so o texto.
                t = t.replaceAll("\\[([^\\]]+)\\]\\([^)]+\\)", "$1");
                if (t.length() > 110) t = t.substring(0, 107) + "…";
                if (!t.isEmpty()) out.add(t);
                if (out.size() >= 6) break;
            }
        }
        if (out.isEmpty()) out.add("Correções e melhorias gerais");
        return out;
    }

    private void showUpdateDialog(final String version, long size,
                                  String body, final String url,
                                  final String assetName) {
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        FrameLayout outer = new FrameLayout(this);
        outer.setPadding(dp(18), dp(18), dp(18), dp(18));
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable cardBg = rounded(Color.WHITE, 28);
        cardBg.setStroke(dp(1), Color.rgb(226, 232, 240));
        card.setBackground(cardBg);
        card.setPadding(dp(isTv() ? 40 : 26), dp(isTv() ? 22 : 28),
                dp(isTv() ? 40 : 26), dp(isTv() ? 20 : 24));
        if (isTv()) card.setElevation(dp(12));

        ScrollView scroll = new ScrollView(this);
        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(inner);

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.splash_black);
        logo.setAdjustViewBounds(true);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int logoW = dp(isTv() ? 56 : 64);
        int logoH = Math.round(logoW * 833f / 547f);
        LinearLayout.LayoutParams logoLp =
                new LinearLayout.LayoutParams(logoW, logoH);
        logoLp.gravity = Gravity.CENTER_HORIZONTAL;
        inner.addView(logo, logoLp);

        TextView title = new TextView(this);
        title.setText("Nova atualização disponível");
        title.setTextSize(isTv() ? 26 : 23);
        title.setTextColor(Color.rgb(17, 24, 39));
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams titleLp = matchWrap(isTv() ? 10 : 16);
        inner.addView(title, titleLp);

        TextView pill = new TextView(this);
        String sizeText = formatSize(size);
        pill.setText("v" + version + (sizeText.isEmpty() ? "" : " • " + sizeText));
        pill.setTextSize(isTv() ? 15 : 14);
        pill.setTextColor(Color.rgb(55, 48, 38));
        pill.setBackground(rounded(Color.rgb(250, 238, 222), 999));
        pill.setPadding(dp(16), dp(6), dp(16), dp(6));
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pillLp.gravity = Gravity.CENTER_HORIZONTAL;
        pillLp.topMargin = dp(isTv() ? 8 : 12);
        inner.addView(pill, pillLp);

        LinearLayout notes = new LinearLayout(this);
        notes.setOrientation(LinearLayout.VERTICAL);
        notes.setBackground(rounded(Color.rgb(241, 245, 249), 18));
        notes.setPadding(dp(18), dp(14), dp(18), dp(14));
        TextView notesTitle = new TextView(this);
        notesTitle.setText("O que há de novo:");
        notesTitle.setTextSize(isTv() ? 17 : 16);
        notesTitle.setTextColor(Color.rgb(17, 24, 39));
        notesTitle.setTypeface(Typeface.DEFAULT_BOLD);
        notes.addView(notesTitle);
        for (String bullet : releaseBullets(body)) {
            TextView b = new TextView(this);
            b.setText("•  " + bullet);
            b.setTextSize(isTv() ? 16 : 15);
            b.setTextColor(Color.rgb(31, 41, 55));
            LinearLayout.LayoutParams blp = matchWrap(6);
            notes.addView(b, blp);
        }
        inner.addView(notes, matchWrap(isTv() ? 14 : 20));
        card.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        final Button later = pillButton("Atualizar depois",
                Color.rgb(237, 242, 247), Color.rgb(17, 24, 39));
        later.setTextSize(isTv() ? 17 : 15);
        final Button now = pillButton("Atualizar agora",
                Color.rgb(17, 17, 17), Color.WHITE);
        now.setTextSize(isTv() ? 17 : 15);
        LinearLayout.LayoutParams laterLp = new LinearLayout.LayoutParams(
                0, dp(isTv() ? 56 : 52), 1f);
        laterLp.rightMargin = dp(10);
        buttons.addView(later, laterLp);
        buttons.addView(now, new LinearLayout.LayoutParams(
                0, dp(isTv() ? 56 : 52), 1f));
        card.addView(buttons, matchWrap(isTv() ? 14 : 20));

        later.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { dialog.dismiss(); }
        });
        now.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dialog.dismiss();
                startUpdateDownload(url, assetName, version);
            }
        });

        int cardW = isTv()
                ? Math.min(dp(680), dp(screenWidthDp() * 82 / 100))
                : Math.min(dp(460), dp(screenWidthDp() - 36));
        FrameLayout.LayoutParams cardLp =
                new FrameLayout.LayoutParams(cardW,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.gravity = Gravity.CENTER;
        outer.addView(card, cardLp);
        dialog.setContentView(outer);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(
                    new ColorDrawable(Color.TRANSPARENT));
            dialog.getWindow().setLayout(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT);
        }
        dialog.show();
        if (isTv()) later.requestFocus();
    }

    private boolean canInstallPackages() {
        if (android.os.Build.VERSION.SDK_INT < 26) return true;
        try { return getPackageManager().canRequestPackageInstalls(); }
        catch (Exception e) { return false; }
    }

    // Download dentro do app (sem DownloadManager/pasta publica,
    // que travava silencioso no Android novo): progresso em %,
    // arquivo no cache e instalador via provedor proprio.
    private java.io.File pendingUpdateFile;
    private String pendingUpdateUrl = "";

    private void startUpdateDownload(final String url, String assetName,
                                     final String version) {
        final String name = (assetName == null || assetName.isEmpty())
                ? "NV-CAT-atualizacao.apk" : assetName;
        pendingUpdateName = name;
        pendingUpdateUrl = url;
        DiagLog.log("Atualizacao: download no app iniciado arquivo=" + name);
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCancelable(false);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(rounded(Color.WHITE, 28));
        card.setPadding(dp(28), dp(24), dp(28), dp(24));
        TextView title = new TextView(this);
        title.setText("Baixando atualização…");
        title.setTextSize(20);
        title.setTextColor(Color.rgb(17, 24, 39));
        title.setTypeface(Typeface.DEFAULT_BOLD);
        card.addView(title);
        final TextView pct = new TextView(this);
        pct.setText("0%");
        pct.setTextSize(28);
        pct.setTextColor(Color.rgb(17, 24, 39));
        pct.setTypeface(Typeface.DEFAULT_BOLD);
        pct.setGravity(Gravity.CENTER);
        card.addView(pct, matchWrap(14));
        final android.widget.ProgressBar bar =
                new android.widget.ProgressBar(this, null,
                        android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        card.addView(bar, matchWrap(10));
        dialog.setContentView(card);
        if (dialog.getWindow() != null)
            dialog.getWindow().setBackgroundDrawable(
                    new ColorDrawable(Color.TRANSPARENT));
        dialog.show();
        new Thread(new Runnable() {
            @Override public void run() {
                java.io.File out = null;
                try {
                    java.io.File dir = new java.io.File(getCacheDir(), "updates");
                    if (!dir.exists()) dir.mkdirs();
                    out = new java.io.File(dir, name);
                    HttpURLConnection c = (HttpURLConnection)
                            new URL(url).openConnection();
                    c.setConnectTimeout(15000);
                    c.setReadTimeout(30000);
                    c.setInstanceFollowRedirects(true);
                    c.setRequestProperty("User-Agent", "NV-CAT/" + appVersion());
                    int codeHttp = c.getResponseCode();
                    DiagLog.log("Atualizacao: HTTP " + codeHttp);
                    if (codeHttp != 200) throw new Exception("HTTP " + codeHttp);
                    long total = c.getContentLength();
                    java.io.InputStream in = c.getInputStream();
                    java.io.FileOutputStream fos =
                            new java.io.FileOutputStream(out);
                    byte[] buf = new byte[65536];
                    long done = 0;
                    int n, lastPct = -1;
                    while ((n = in.read(buf)) > 0) {
                        fos.write(buf, 0, n);
                        done += n;
                        final int p = total > 0
                                ? (int) (done * 100 / total) : -1;
                        final long doneNow = done;
                        if (p != lastPct) {
                            lastPct = p;
                            handler.post(new Runnable() {
                                @Override public void run() {
                                    if (p >= 0) {
                                        pct.setText(p + "%");
                                        bar.setProgress(p);
                                    } else {
                                        pct.setText(formatSize(doneNow));
                                    }
                                }
                            });
                        }
                    }
                    fos.close(); in.close();
                    if (total > 0 && done != total)
                        throw new Exception("tamanho " + done + "/" + total);
                    DiagLog.log("Atualizacao: download concluido bytes=" + done);
                    pendingUpdateFile = out;
                    // Persiste o pendente: se nao instalar agora, o
                    // toque no logo oferece instalar o ja baixado.
                    prefs().edit()
                            .putString("update_pending_version", version)
                            .putString("update_pending_name", name)
                            .putString("update_pending_url", url)
                            .apply();
                    handler.post(new Runnable() {
                        @Override public void run() {
                            dialog.dismiss();
                            if (canInstallPackages()) launchUpdateInstaller();
                            else requestInstallPermission();
                        }
                    });
                } catch (final Exception e) {
                    DiagLog.log("Atualizacao: download falhou: " + e);
                    handler.post(new Runnable() {
                        @Override public void run() {
                            dialog.dismiss();
                            toast("Não foi possível baixar. Abrindo no navegador…");
                            try {
                                startActivity(new Intent(Intent.ACTION_VIEW,
                                        Uri.parse(url)));
                            } catch (Exception ignored) {}
                        }
                    });
                }
            }
        }, "nvcat-update-download").start();
    }

    private void requestInstallPermission() {
        try {
            toast("Permita instalar apps pelo NV-CAT para concluir a atualização.");
            Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            DiagLog.log("Atualizacao: permissao instalacao: " + e);
        }
    }

    private void registerUpdateReceiver() {
        // Sem DownloadManager nao ha receiver; mantido vazio.
        updateReceiver = null;
    }

    private void launchUpdateInstaller() {
        try {
            if (pendingUpdateFile == null || !pendingUpdateFile.exists()) {
                DiagLog.log("Atualizacao: instalador sem arquivo");
                return;
            }
            Uri uri = new Uri.Builder().scheme("content")
                    .authority(getPackageName() + ".updatefiles")
                    .appendPath(pendingUpdateFile.getName()).build();
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_ACTIVITY_NEW_TASK);
            DiagLog.log("Atualizacao: abrindo instalador " + uri);
            startActivity(i);
            // Mantem o pendente: se cancelar o instalador, o logo
            // oferece instalar de novo sem baixar outra vez.
        } catch (Exception e) {
            DiagLog.log("Atualizacao: instalador falhou: " + e
                    + "; fallback navegador");
            toast("Não foi possível abrir o instalador. Abrindo no navegador…");
            try {
                startActivity(new Intent(Intent.ACTION_VIEW,
                        Uri.parse(pendingUpdateUrl)));
            } catch (Exception ignored) {}
        }
    }

    private void header(LinearLayout content, String title, String subtitle) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        ImageView logo = new ImageView(this);
        logo.setImageResource(isDark() ? R.drawable.splash_white : R.drawable.splash_black);
        logo.setAdjustViewBounds(true);
        // Logo clicavel: verifica atualizacao no GitHub.
        logo.setClickable(true);
        logo.setFocusable(true);
        logo.setFocusableInTouchMode(false);
        logo.setContentDescription("Verificar atualizações");
        logo.setTag("logo_update");
        logo.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onLogoUpdateTap(); }
        });
        if (isTv()) {
            logo.setOnFocusChangeListener(new View.OnFocusChangeListener() {
                @Override public void onFocusChange(View v, boolean has) {
                    v.setBackground(has ? tvFocusBg(Color.TRANSPARENT, 14) : null);
                    animateTvFocus(v, has, 1.08f);
                }
            });
        }
        row.addView(logo, new LinearLayout.LayoutParams(dp(34), dp(52)));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(12), 0, 0, 0);
        TextView titleView = text(title, 26, fg(), true);
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(titleView);
        TextView subtitleView = text(subtitle, 14, muted(), false);
        subtitleView.setMaxLines(2);
        subtitleView.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(subtitleView);
        row.addView(texts, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        content.addView(row, matchWrap(0));
    }

    // ---------- presenca na rede (online/offline) ----------
    private boolean channelOnline(int ch) {
        if (CamRecorder.session(ch).online()) return true;
        Boolean r = reachable.get(ch);
        return r != null && r.booleanValue();
    }
    private void startReachabilityProbe() {
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                probeReachability(false);
                handler.postDelayed(this, 15000);
            }
        }, 600);
    }
    private void probeReachability(boolean force) {
        long now = System.currentTimeMillis();
        if (probing || (!force && now - lastProbeAt < 5000)) return;
        final List<Integer> channels = configuredChannels();
        if (channels.isEmpty()) return;
        probing = true;
        lastProbeAt = now;
        new Thread(new Runnable() {
            @Override public void run() {
                for (int ch : channels) {
                    String ip = chIp(ch);
                    boolean ok = false;
                    if (ip != null && !ip.isEmpty()) {
                        // Sonda leve: so abre e fecha a porta, sem sessao RTSP.
                        ok = Onvif.tcpOpen(ip, chOnvifPort(ch), 700)
                                || Onvif.tcpOpen(ip, 554, 700);
                    }
                    Boolean prev = reachable.get(ch);
                    reachable.put(ch, ok);
                    if (ok) lastSeenAt.put(ch, System.currentTimeMillis());
                    if (prev == null || prev.booleanValue() != ok)
                        DiagLog.log("[canal " + (ch + 1) + "] rede: "
                                + (ok ? "online (alcancavel em " + ip + ")"
                                        : "offline (sem resposta em " + ip + ")"));
                }
                probing = false;
                handler.post(new Runnable() {
                    @Override public void run() { if (screen == 0) refreshHomeStats(); }
                });
            }
        }).start();
    }

    // ---------- Início ----------
    private void buildHome(LinearLayout content) {
        header(content, "NV-CAT", "Suas câmeras, do seu jeito · By @thianmatos");
        List<Integer> channels = configuredChannels();
        probeReachability(false);
        int recording = 0, online = 0;
        for (int ch : channels) {
            CamRecorder.Session s = CamRecorder.session(ch);
            if (channelOnline(ch)) online++;
            if (s.recordDesiredAlive()) recording++;
        }
        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(isTv() ? 4 : 2);
        content.addView(grid, matchWrap(18));
        addStat(grid, softBlue(), channels.size() + "", "câmeras configuradas");
        statOnline = addStat(grid, softGreen(), online + "", "online agora");
        statRecording = addStat(grid, softPink(), recording + "", "gravando");
        addStat(grid, softPeach(), storageFreeLabel(), "livres no armazenamento");

        LinearLayout actions = cardBox(card());
        content.addView(actions, matchWrap(16));
        actions.addView(text("Servidor NVR", 18, fg(), true));
        actions.addView(text("Gravação em segmentos de 1 minuto, identidade por MAC "
                + "+ prova de senha. Nunca grava a câmera errada.", 14, muted(), false));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(12), 0, 0);
        recordToggle = oneLine(pillButton("Ligar gravação", softPink(), fg()), 15);
        recordToggle.setTag("home_record");
        setBtnIcon(recordToggle, R.drawable.ic_record, fg());
        recordToggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (configuredChannels().isEmpty()) { toast("Adicione uma câmera primeiro."); return; }
                if (recordingDesired()) {
                    // v0.31: desligar desliga TUDO -- todos os canais
                    // (configurados ou nao), sessoes e servico. commit
                    // sincrono: se o processo morrer, o sticky nao
                    // religa gravacao com preferencia velha em disco.
                    SharedPreferences.Editor ed = prefs().edit();
                    for (int c = 0; c < CamRecorder.MAX_CHANNELS; c++)
                        ed.putBoolean("ch" + c + "_record", false);
                    ed.commit();
                    CamRecorder.stopAllSessions();
                    stopService(new Intent(MainActivity.this, NvrService.class));
                    DiagLog.log("Gravacao DESLIGADA pelo botao unico: "
                            + "todos os canais, sessoes e servico parados.");
                    toast("Gravação parada. Segmentos fechados ficam disponíveis.");
                } else {
                    SharedPreferences.Editor ed = prefs().edit();
                    for (int c : configuredChannels()) ed.putBoolean("ch" + c + "_record", true);
                    ed.apply();
                    DiagLog.log("Ligar gravacao: canais " + configuredChannels());
                    NvrService.startAll(MainActivity.this);
                    toast("NVR ligado para " + configuredChannels().size() + " canal(is).");
                }
                updateRecordToggle();
                refreshHomeStats();
                handler.postDelayed(new Runnable() {
                    @Override public void run() { if (screen == 0) refreshHomeStats(); }
                }, 1200);
            }
        });
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        row.addView(recordToggle, rp);
        actions.addView(row);
        actions.addView(text("Um toque liga. Gravando, o mesmo botão fica vermelho; "
                + "toque de novo para parar.", 13, muted(), false), matchWrap(8));
        updateRecordToggle();

        content.addView(text("Canais", 20, fg(), true), matchWrap(20));
        if (channels.isEmpty()) {
            LinearLayout empty = cardBox(card());
            content.addView(empty, matchWrap(10));
            empty.addView(text("Nenhuma câmera ainda", 17, fg(), true));
            empty.addView(text("Toque em adicionar e use a descoberta na rede ou "
                    + "digite o IP da câmera.", 14, muted(), false));
        }
        for (final int ch : channels) content.addView(channelCard(ch), matchWrap(12));
        Button add = oneLine(pillButton("+ Adicionar câmera", Color.BLACK, Color.WHITE), 15);
        add.setTag("home_add");
        add.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                for (int i = 0; i < CamRecorder.MAX_CHANNELS; i++) {
                    if (!chConfigured(i)) { editChannel = i; showScreen(4); return; }
                }
                toast("Limite de canais atingido.");
            }
        });
        LinearLayout.LayoutParams ap = matchWrap(16);
        ap.height = dp(54);
        content.addView(add, ap);
        Button diagBtn = oneLine(pillButton("Diagnóstico", Color.rgb(220,235,248), Color.rgb(36,54,77)), 16);
        diagBtn.setTag("home_diag");
        setBtnIconColor(diagBtn, R.drawable.ic_diag);
        diagBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showScreen(7); }
        });
        LinearLayout.LayoutParams dp2 = matchWrap(10);
        dp2.height = dp(54);
        content.addView(diagBtn, dp2);
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                if (screen != 0) return;
                refreshHomeStats();
                handler.postDelayed(this, 2000);
            }
        }, 1000);
    }

    private TextView addStat(GridLayout grid, int color, String value, String label) {
        LinearLayout box = cardBox(color);
        TextView valueView = text(value, value.length() > 4 ? 21 : 26, fg(), true);
        valueView.setSingleLine(true);
        valueView.setEllipsize(TextUtils.TruncateAt.END);
        box.addView(valueView);
        box.addView(text(label, 13, muted(), false));
        GridLayout.LayoutParams p = new GridLayout.LayoutParams();
        p.width = 0;
        p.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
        p.setMargins(dp(5), dp(5), dp(5), dp(5));
        grid.addView(box, p);
        return valueView;
    }

    private String storageFreeLabel() {
        try {
            if (NvrService.MODE_ALL.equals(NvrService.storageMode(this))) {
                long free = 0;
                for (NvrService.Volume v : NvrService.storageVolumes(this)) free += v.freeBytes;
                return NvrService.formatBytes(free);
            }
            NvrService.Volume v = NvrService.selectedVolume(this);
            if (v == null) v = NvrService.storageVolumes(this).get(0);
            return NvrService.formatBytes(v.freeBytes);
        } catch (Exception e) { return "—"; }
    }

    private String channelStateLabel(int ch) {
        CamRecorder.Session s = CamRecorder.session(ch);
        // v0.36: gravando = desejo (pref/sessao) + segmento aberto
        // ou quadros recentes na sessao de gravacao. "ao vivo" SO
        // quando a tela ao vivo esta aberta (wantLive); sessao de
        // gravacao com quadros nao e "ao vivo" (foto 13/12: canais
        // 1-3 gravando apareciam "ao vivo", canal 4 online).
        boolean desired = prefs().getBoolean("ch" + ch + "_record", false)
                || s.wantRecord;
        boolean segmentOpen = s.currentPath != null && !s.currentPath.isEmpty();
        // v0.38: recorderActive sobrevive a rotacao/publicacao.
        if (desired && s.threadAlive && !s.stopFlag
                && (segmentOpen || s.recorderActive))
            return "\u25cf gravando";
        if (desired && s.threadAlive && !s.stopFlag)
            return channelOnline(ch) || s.online()
                    ? "online \u00b7 ligando grava\u00e7\u00e3o\u2026"
                    : "conectando\u2026";
        if (s.wantLive && s.online()) return "ao vivo";
        if (channelOnline(ch)) {
            if (s.starting || s.threadAlive) return "online \u00b7 conectando\u2026";
            return "online \u00b7 na rede";
        }
        if (!reachable.containsKey(ch)) return "verificando rede\u2026";
        return "offline \u00b7 fora da rede";
    }

    // Linha de status do card: o texto da sessao so aparece se
    // ainda for verdade (sem "gravando"/"ao vivo" fantasma).
    private String channelStatusLine(int ch) {
        CamRecorder.Session s = CamRecorder.session(ch);
        String st = s.status == null ? "" : s.status.trim();
        if (st.isEmpty()) return "";
        if (st.contains("gravando") && !s.recordDesiredAlive()) return "";
        if (st.equals("ao vivo") && !s.online()) return "";
        // O rotulo principal ja diz gravando/ao vivo; nao repetir.
        if (st.contains("gravando") || st.equals("ao vivo")) return "";
        return st;
    }

    private boolean recordingDesired() {
        for (int ch = 0; ch < CamRecorder.MAX_CHANNELS; ch++) {
            if (prefs().getBoolean("ch" + ch + "_record", false)) return true;
            if (CamRecorder.session(ch).wantRecord) return true;
        }
        return false;
    }
    private void updateRecordToggle() {
        if (recordToggle == null) return;
        boolean rec = recordingDesired();
        recordToggle.setText(rec ? "\u25cf Gravando" : "Ligar gravação");
        recordToggle.setBackground(pillBg(rec ? accent() : softPink()));
        recordToggle.setTextColor(rec ? Color.WHITE : fg());
        setBtnIcon(recordToggle, R.drawable.ic_record, rec ? Color.WHITE : fg());
    }
    private final java.util.Set<Integer> autoBindTried =
            java.util.Collections.synchronizedSet(new java.util.HashSet<Integer>());
    private void maybeAutoBind(final int ch) {
        if (!chMac(ch).isEmpty() || chIp(ch).isEmpty()) return;
        if (!autoBindTried.add(ch)) return;
        new Thread(new Runnable() {
            @Override public void run() {
                boolean ok = CamRecorder.autoBindMac(
                        getApplicationContext(), ch, chIp(ch), chUser(ch), chPass(ch));
                if (!ok) autoBindTried.remove(ch);
                runOnUiThread(new Runnable() {
                    @Override public void run() { refreshHomeStats(); }
                });
            }
        }).start();
    }
    private void refreshHomeStats() {
        int recording = 0, online = 0;
        for (int ch : configuredChannels()) {
            maybeAutoBind(ch);
            CamRecorder.Session s = CamRecorder.session(ch);
            if (channelOnline(ch)) online++;
            if (s.recordDesiredAlive()) recording++;
            TextView v = channelStateViews.get(ch);
            if (v != null) {
                long ago = s.lastFrameAt == 0 ? -1
                        : (System.currentTimeMillis() - s.lastFrameAt) / 1000;
                v.setText(channelStateLabel(ch) + " \u00b7 "
                        + (chIp(ch).isEmpty() ? "sem IP" : chIp(ch))
                        + (chMac(ch).isEmpty() ? " \u00b7 MAC n\u00e3o vinculado"
                                : " \u00b7 MAC \u2026" + chMac(ch).substring(
                                        Math.max(0, chMac(ch).length() - 5)))
                        + (ago >= 0 && ago < 60 ? " \u00b7 quadros h\u00e1 " + ago + "s" : ""));
            }
            TextView sv = channelStatusViews.get(ch);
            if (sv != null) {
                String line = channelStatusLine(ch);
                sv.setText(line);
                sv.setVisibility(line.isEmpty() ? View.GONE : View.VISIBLE);
            }
        }
        if (statOnline != null) statOnline.setText(online + "");
        if (statRecording != null) statRecording.setText(recording + "");
        updateRecordToggle();
    }

    private LinearLayout channelCard(final int ch) {
        LinearLayout box = cardBox(card());
        CamRecorder.Session s = CamRecorder.session(ch);
        String state = channelStateLabel(ch);
        box.addView(text(chName(ch) + "  ·  canal " + (ch + 1), 17, fg(), true));
        TextView stateView = text(state + " · " + (chIp(ch).isEmpty() ? "sem IP" : chIp(ch))
                + (chMac(ch).isEmpty() ? " · MAC não vinculado"
                        : " · MAC …" + chMac(ch).substring(Math.max(0, chMac(ch).length() - 5))),
                14, muted(), false);
        channelStateViews.put(ch, stateView);
        box.addView(stateView);
        TextView statusView = text(channelStatusLine(ch), 13, muted(), false);
        if (channelStatusLine(ch).isEmpty())
            statusView.setVisibility(View.GONE);
        channelStatusViews.put(ch, statusView);
        box.addView(statusView);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(10), 0, 0);
        Button live = oneLine(pillButton("Ao vivo", softBlue(), fg()), 14);
        live.setTag("home_live_" + ch);
        live.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openFullscreen(ch); }
        });
        Button edit = oneLine(pillButton("Editar", softPeach(), fg()), 14);
        edit.setTag("home_edit_" + ch);
        edit.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { editChannel = ch; showScreen(4); }
        });
        row.addView(live);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.leftMargin = dp(10);
        row.addView(edit, p);
        box.addView(row);
        return box;
    }

    // ---------- Ao vivo (grade substream) ----------
    private void buildLive(LinearLayout content) {
        header(content, "Ao vivo", "Grade no substream · toque para tela cheia");
        List<Integer> channels = configuredChannels();
        if (channels.isEmpty()) {
            LinearLayout empty = cardBox(card());
            content.addView(empty, matchWrap(16));
            empty.addView(text("Nenhuma câmera configurada.", 16, fg(), true));
            return;
        }
        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(isTv() ? 2 : (channels.size() > 1 ? 2 : 1));
        content.addView(grid, matchWrap(16));
        int gridIndex = 0;
        for (final int ch : channels) {
            gridIndex++;
            LinearLayout cell = cardBox(card());
            cell.setPadding(dp(8), dp(8), dp(8), dp(8));
            FrameLayout frame = new FrameLayout(this);
            frame.setBackground(rounded(Color.BLACK, 18));
            // v0.35: substream sem quadro-chave conhecido (camera 4
            // H.264 sem IDR): grade ja abre no principal, sem 4s de
            // tela preta a cada visita. Lembrado por 7 dias e
            // limpo ao salvar/editar a camera.
            boolean gridMain = prefs().getLong("ch" + ch + "_gridMainAt", 0)
                    > System.currentTimeMillis() - 7L * 24 * 3600 * 1000;
            if (gridMain) DiagLog.log("[canal " + (ch + 1)
                    + "] Grade direto no stream principal (substream "
                    + "sem quadro-chave da ultima vez).");
            // TV v0.8 pouca RAM: acima do teto da faixa a celula
            // nao cria decoder nem sessao (OK abre tela cheia).
            final boolean overCap = isTv()
                    && gridIndex > MemProfile.gridDecoders();
            final LiveView player = overCap ? null
                    : startPlayer(ch, (gridMain || chLegacy(ch))
                            && !MemProfile.low());
            // v0.35: vigia da grade a cada 500ms (antes: checagem
            // unica aos 9s; o Christian saia antes e nunca caia).
            // ~1,5s sem quadro-chave: pede sincronizacao ONVIF.
            // ~4s sem imagem no substream: cai para o principal
            // (identidade/gravacao intactas: so o ao vivo troca,
            // e so quando nao esta gravando -- gravando ja
            // compartilha o principal).
            final boolean[] syncAsked = {false};
            final boolean[] fellBack = {gridMain};
            final long gridWatchStart = System.currentTimeMillis();
            handler.postDelayed(new Runnable() {
                @Override public void run() {
                    if (screen != 1 || player == null || player.framesOut > 0) return;
                    if (System.currentTimeMillis() - gridWatchStart > 30000)
                        return;
                    if (!syncAsked[0] && player.noKeyStuck(1500)) {
                        syncAsked[0] = true;
                        DiagLog.log("[canal " + (ch + 1)
                                + "] Sem quadro-chave no ao vivo ("
                                + player.codecName + ", entraram "
                                + player.framesIn
                                + "); pedindo sincronizacao ONVIF.");
                        Onvif.requestKeyframe(chIp(ch), chOnvifPort(ch),
                                chUser(ch), chPass(ch),
                                "[canal " + (ch + 1) + "]");
                    }
                    if (!fellBack[0] && player.stuckWithoutImage()
                            && CamRecorder.session(ch).liveOnly
                            && !chPathMain(ch).equals(
                                    CamRecorder.sessionStreamPath(ch))) {
                        fellBack[0] = true;
                        prefs().edit().putLong("ch" + ch + "_gridMainAt",
                                System.currentTimeMillis()).apply();
                        DiagLog.log("[canal " + (ch + 1) + "] Grade sem imagem no "
                                + "substream (" + player.codecName + ", entraram "
                                + player.framesIn + ", descartados pre-key="
                                + player.framesDroppedPreKey
                                + "). Usando stream principal.");
                        if (statusLine != null) statusLine.setText(
                                "Substream sem imagem; usando o stream principal.");
                        CamRecorder.startLive(MainActivity.this, ch, chName(ch),
                                chIp(ch), chUser(ch), chPass(ch), chPathMain(ch));
                        return;
                    }
                    handler.postDelayed(this, 500);
                }
            }, 500);
            if (player != null) frame.addView(player, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(isTv() ? Math.max(240, screenHeightDp() * 34 / 100) : 150)));
            TextView label = text(" " + chName(ch) + " ", 13, Color.WHITE, true);
            label.setSingleLine(true);
            label.setEllipsize(TextUtils.TruncateAt.END);
            label.setMaxWidth(dp(isTv() ? 260 : 150));
            label.setBackground(rounded(Color.argb(160, 0, 0, 0), 999));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.BOTTOM | Gravity.START;
            lp.leftMargin = dp(8); lp.bottomMargin = dp(8);
            frame.addView(label, lp);
            final TextView stateLabel = label;
            handler.postDelayed(new Runnable() {
                @Override public void run() {
                    if (screen != 1) return;
                    stateLabel.setText(" " + chName(ch) + " \u00b7 "
                            + (player == null
                                ? "pausada (pouca RAM) \u00b7 OK abre"
                                : liveStatusText(ch, player)) + " ");
                    handler.postDelayed(this, 500);
                }
            }, 300);
            cell.addView(frame);
            cell.setFocusable(true);
            cell.setFocusableInTouchMode(false);
            cell.setTag("livecell_" + ch);
            cell.setContentDescription("Ao vivo " + chName(ch)
                    + ", canal " + (ch + 1));
            tvCardFocus(cell, card(), 26, 1.06f);
            cell.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { openFullscreen(ch); }
            });
            GridLayout.LayoutParams p = new GridLayout.LayoutParams();
            p.width = 0;
            p.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
            p.setMargins(dp(5), dp(5), dp(5), dp(5));
            grid.addView(cell, p);
        }
        statusLine = text("Se uma câmera ficar preta, veja o diagnóstico do canal em Editar.",
                13, muted(), false);
        content.addView(statusLine, matchWrap(12));
    }

    // v0.40: status honesto do ao vivo. Sem imagem decodificada,
    // quem manda e o estado da sessao ("confirmando identidade…",
    // "conectando à câmera…", "identidade pendente…", erro,
    // reconectando) — nunca um "decodificando…" generico eterno
    // enquanto a sessao esta presa na identidade (foto 13/12).
    private String liveStatusText(int ch, LiveView player) {
        String disp = player.displayState();
        if ("ao vivo".equals(disp)) {
            String st = CamRecorder.session(ch).status;
            if (st != null && st.contains("identidade pendente"))
                return st;
            return disp;
        }
        String st = CamRecorder.session(ch).status;
        if (st != null && !st.trim().isEmpty()
                && !"ao vivo".equals(st.trim())
                && !"\u25cf gravando".equals(st.trim()))
            return st.trim();
        return disp;
    }

    private LiveView startPlayer(int ch, boolean mainStream) {
        LiveView player = new LiveView(this);
        // v0.54: legado manual vale tambem no ao vivo (grade e
        // tela cheia), nao so na reproducao/gravacao.
        if (chLegacy(ch)) player.setLegacyCamera(true);
        activePlayers.add(player);
        // v0.41: listener amarrado ao perfil pedido -- recebe a
        // config em cache DESSE perfil (ex. principal 1280x720
        // sem IDR), nunca a config velha do outro perfil.
        CamRecorder.setListener(ch, player,
                mainStream ? chPathMain(ch) : chPathSub(ch), chIp(ch));
        if (!liveOnlyChannels.contains(ch)) liveOnlyChannels.add(ch);
        // Arbitragem v0.8: se ja grava, compartilha a sessao; se ja
        // esta ao vivo no mesmo stream, nao reconecta.
        CamRecorder.startLive(this, ch, chName(ch), chIp(ch), chUser(ch), chPass(ch),
                mainStream ? chPathMain(ch) : chPathSub(ch));
        return player;
    }

    private void stopLivePlayers() {
        fullscreenPlayer = null;
        for (LiveView p : activePlayers) p.releasePlayer();
        activePlayers.clear();
        for (int ch : liveOnlyChannels) {
            // Navegar nao para a gravacao: stopLive so encerra a
            // sessao se nao houver gravacao pedida no canal.
            CamRecorder.stopLive(ch);
        }
        liveOnlyChannels.clear();
    }

    private void stopSegmentPlayer() {
        if (segmentPlayer != null) {
            segmentPlayer.release();
            segmentPlayer = null;
        }
    }

    // ---------- Tela cheia + PTZ (v0.11: referencia do Christian) ----------
    // Vertical: voltar circular, nome central, carimbo com ponto
    // vermelho, cartao de video arredondado com selo Live, faixa de
    // status, pad PTZ circular azul grande, zoom, Foto/Girar,
    // dica, sem barra inferior e sem botoes extras.
    // Horizontal: video cheio, pill de vidro no topo esquerdo, painel
    // de vidro translucido a direita, status em pill embaixo no centro.
    private LiveView fullscreenPlayer;
    private TextView fsTimestamp;
    private TextView fsTimestampLand;

    private void openFullscreen(final int ch) {
        if (isTv()) {
            rememberTvFocus();
            stopPtz(true);
            if (screen != 5 && screen >= 0) tvBackStack.add(screen);
        }
        stopLivePlayers();
        fullscreenPlayer = null;
        screen = 5;
        fullscreenLandscape = !isTv();
        controlPanelVisible = true;
        if (!isTv()) setRequestedOrientation(
                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
        Onvif.ptzPrewarm(chIp(ch), chOnvifPort(ch), chUser(ch), chPass(ch));
        liveChannel = ch;
        // TV: sem painel, as setas ja sao PTZ ao abrir; OK
        // liga/desliga. Celular: modo PTZ comeca desligado.
        ptzModeTv = isTv();
        buildFullscreen(ch);
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (screen == 5 && liveChannel >= 0) {
            fullscreenLandscape = newConfig.orientation
                    == Configuration.ORIENTATION_LANDSCAPE;
            buildFullscreen(liveChannel);
        }
        if (screen == 6 && playbackPendingRebuild) {
            // Orientacao trocou: reconstrói a reproducao ja na
            // proporcao nova, na posicao/velocidade guardadas.
            playbackPendingRebuild = false;
            showScreen(6);
        }
    }

    private boolean fsLandscape() {
        return getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
    }

    private String fsNow() {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                .format(new Date());
    }

    private void buildFullscreen(final int ch) {
        final boolean land = fsLandscape();
        fullscreenLandscape = land;
        LiveView player = fullscreenPlayer;
        if (player == null) {
            player = startPlayer(ch, true);
            player.setRotationDeg(prefs().getInt("ch" + ch + "_rotation", 0));
            fullscreenPlayer = player;
            // v0.35: tela cheia no principal sem quadro-chave em
            // ~2s tambem pede sincronizacao ONVIF.
            final LiveView fsPlayer = player;
            handler.postDelayed(new Runnable() {
                @Override public void run() {
                    if (screen == 5 && fsPlayer.noKeyStuck(1500)) {
                        DiagLog.log("[canal " + (ch + 1)
                                + "] Tela cheia sem quadro-chave ("
                                + fsPlayer.codecName
                                + "); pedindo sincronizacao ONVIF.");
                        Onvif.requestKeyframe(chIp(ch), chOnvifPort(ch),
                                chUser(ch), chPass(ch),
                                "[canal " + (ch + 1) + "]");
                    }
                }
            }, 2000);
        } else if (player.getParent() instanceof ViewGroup) {
            ((ViewGroup) player.getParent()).removeView(player);
        }
        final LiveView fPlayer = player;
        if (isTv()) buildFullscreenTv(ch, fPlayer);
        else if (land) buildFullscreenLandscape(ch, fPlayer);
        else buildFullscreenPortrait(ch, fPlayer);
        // Relogio do carimbo + estado do player, 1x por segundo.
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                if (screen != 5) return;
                if (fsTimestamp != null) fsTimestamp.setText(fsNow());
                if (fsTimestampLand != null)
                    fsTimestampLand.setText(fsNow());
                if (statusLine != null)
                    statusLine.setText(liveStatusText(ch, fPlayer));
                handler.postDelayed(this, 1000);
            }
        }, 400);
    }

    private Button circleButton(String label, int color, int textColor, int sizeDp) {
        Button b = pillButton(label, color, textColor);
        b.setPadding(0, 0, 0, 0);
        b.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        return b;
    }

    // Pad PTZ circular azul: setas nas bordas, anel central.
    private FrameLayout ptzPad(final int ch, int sizeDp) {
        FrameLayout pad = new FrameLayout(this);
        int blue = isDark() ? Color.rgb(64, 110, 168) : Color.rgb(106, 154, 205);
        pad.setBackground(rounded(blue, 999));
        pad.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        int arrow = Math.max(38, sizeDp / 3);
        addPadArrow(pad, ch, R.drawable.ic_arrow_up, 0f, 1f, Gravity.TOP | Gravity.CENTER_HORIZONTAL, arrow);
        addPadArrow(pad, ch, R.drawable.ic_arrow_down, 0f, -1f, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, arrow);
        addPadArrow(pad, ch, R.drawable.ic_arrow_left, -1f, 0f, Gravity.START | Gravity.CENTER_VERTICAL, arrow);
        addPadArrow(pad, ch, R.drawable.ic_arrow_right, 1f, 0f, Gravity.END | Gravity.CENTER_VERTICAL, arrow);
        // Anel central decorativo.
        View ring = new View(this);
        GradientDrawable ringBg = new GradientDrawable();
        ringBg.setShape(GradientDrawable.OVAL);
        ringBg.setColor(Color.TRANSPARENT);
        ringBg.setStroke(dp(3), Color.argb(220, 255, 255, 255));
        ring.setBackground(ringBg);
        int ringSize = sizeDp * 3 / 10;
        FrameLayout.LayoutParams rp = new FrameLayout.LayoutParams(dp(ringSize), dp(ringSize));
        rp.gravity = Gravity.CENTER;
        pad.addView(ring, rp);
        View dot = new View(this);
        dot.setBackground(rounded(Color.WHITE, 999));
        FrameLayout.LayoutParams dp2 = new FrameLayout.LayoutParams(dp(12), dp(12));
        dp2.gravity = Gravity.CENTER;
        pad.addView(dot, dp2);
        return pad;
    }

    private void addPadArrow(FrameLayout pad, int ch, int iconRes,
                             float pan, float tilt, int gravity, int sizeDp) {
        Button b = ptzHoldButton(ch, "", pan, tilt, 0f, Color.TRANSPARENT);
        b.setPadding(0, 0, 0, 0);
        b.setMinWidth(0); b.setMinimumWidth(0);
        b.setMinHeight(0); b.setMinimumHeight(0);
        b.setContentDescription("Mover câmera");
        setBtnIconCenter(b, iconRes, Color.WHITE);
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(dp(sizeDp), dp(sizeDp));
        p.gravity = gravity;
        // Respiro da borda: a seta nao encosta na circunferencia
        // nem no anel central.
        p.leftMargin = dp(6); p.rightMargin = dp(6);
        p.topMargin = dp(6); p.bottomMargin = dp(6);
        pad.addView(b, p);
    }

    private LinearLayout zoomRowFs(final int ch, int textColor, int btnColor) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.setPadding(dp(5), dp(5), dp(5), dp(5));
        row.setBackground(rounded(textColor == Color.WHITE || isDark() && btnColor != Color.WHITE
                ? Color.rgb(36,50,76) : Color.rgb(233,238,244), 999));
        // Simbolos como icone vetorial centrado (o texto -/+ era
        // espremido pelo padding do botao e quebrava na horizontal).
        int zSize = fsLandscape() && !isTv() ? 40 : 44;
        Button minus = ptzHoldButton(ch, "", 0f, 0f, -1f, btnColor);
        minus.setContentDescription("Zoom menos");
        minus.setPadding(0, 0, 0, 0);
        minus.setMinWidth(0); minus.setMinimumWidth(0);
        minus.setMinHeight(0); minus.setMinimumHeight(0);
        setBtnIconCenter(minus, R.drawable.ic_minus, textColor);
        ((IconButton) minus).iconSizeDp = 20;
        minus.setLayoutParams(new LinearLayout.LayoutParams(dp(zSize), dp(zSize)));
        row.addView(minus);
        TextView label = text("Zoom", 15, textColor, false);
        label.setGravity(Gravity.CENTER);
        label.setPadding(0, 0, 0, 0);
        label.setSingleLine(true);
        // Largura fixa e simetrica: minus e plus ficam a mesma
        // distancia do centro da pill, nas duas orientacoes.
        label.setLayoutParams(new LinearLayout.LayoutParams(dp(64), dp(zSize)));
        row.addView(label);
        Button plus = ptzHoldButton(ch, "", 0f, 0f, 1f, btnColor);
        plus.setContentDescription("Zoom mais");
        plus.setPadding(0, 0, 0, 0);
        plus.setMinWidth(0); plus.setMinimumWidth(0);
        plus.setMinHeight(0); plus.setMinimumHeight(0);
        setBtnIconCenter(plus, R.drawable.ic_plus, textColor);
        ((IconButton) plus).iconSizeDp = 20;
        plus.setLayoutParams(new LinearLayout.LayoutParams(dp(zSize), dp(zSize)));
        row.addView(plus);
        return row;
    }

    private LinearLayout fotoGirarRow(final int ch, final LiveView player,
                                      final boolean land) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        int fotoColor = land ? (isDark() ? Color.rgb(64, 110, 168)
                : Color.rgb(106, 154, 205)) : softPeach();
        int fotoText = land ? Color.WHITE : fg();
        Button snap = oneLine(pillButton("Foto", fotoColor, fotoText), 14);
        setBtnIcon(snap, R.drawable.ic_camera, fotoText);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                0, land ? dp(40) : dp(46), 1f);
        sp.rightMargin = dp(6);
        snap.setLayoutParams(sp);
        feedbackButton(snap, fotoColor, fotoText);
        snap.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { saveSnapshot(player, ch); }
        });
        row.addView(snap);
        int girarColor = land ? Color.argb(190, 255, 255, 255)
                : (isDark() ? Color.rgb(52, 64, 88) : Color.rgb(232, 236, 242));
        int girarText = land ? Color.rgb(23, 32, 48) : fg();
        Button rotate = oneLine(pillButton("Girar", girarColor, girarText), 14);
        setBtnIcon(rotate, R.drawable.ic_rotate, girarText);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                0, land ? dp(40) : dp(46), 1f);
        rp.leftMargin = dp(6);
        rotate.setLayoutParams(rp);
        // Um toque gira a INTERFACE inteira (botoes junto).
        actionButton(rotate, girarColor, girarText, new Runnable() {
            @Override public void run() {
                boolean nowLandscape = fsLandscape();
                fullscreenLandscape = !nowLandscape;
                setRequestedOrientation(fullscreenLandscape
                        ? ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                        : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
                DiagLog.log("Girar: interface -> "
                        + (fullscreenLandscape ? "horizontal" : "vertical"));
                toast(fullscreenLandscape ? "Interface na horizontal"
                        : "Interface na vertical");
            }
        });
        rotate.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                int deg = (player.getRotationDeg() + 90) % 360;
                player.setRotationDeg(deg);
                prefs().edit().putInt("ch" + ch + "_rotation", deg).apply();
                toast("Imagem girada " + deg + "° (guardado para este canal)");
                return true;
            }
        });
        row.addView(rotate);
        return row;
    }

    // TV v0.2 tela cheia ao vivo: painel de controle e modo
    // vertical MORREM aqui. So video + nome/carimbo + status +
    // dica, dentro do overscan de 5%. PTZ nas setas do controle
    // (soltar para), OK liga/desliga o PTZ, Back volta um nivel.
    // Nenhum controle focavel alem da raiz: sem armadilha de foco.
    private void buildFullscreenTv(final int ch, final LiveView player) {
        final FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        systemBars(Color.BLACK, false);
        root.setFocusable(true);
        root.setFocusableInTouchMode(false);
        root.setTag("live_fs");
        root.setContentDescription("Tela cheia " + chName(ch)
                + ". Setas movem a câmera, OK liga ou desliga o PTZ, "
                + "Back volta.");
        root.addView(player, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        player.setOnClickListener(null);
        player.setClickable(false);
        int safeX = Math.max(dp(32), dp(screenWidthDp() * 5 / 100));
        int safeY = Math.max(dp(24), dp(screenHeightDp() * 5 / 100));
        LinearLayout names = new LinearLayout(this);
        names.setOrientation(LinearLayout.VERTICAL);
        names.setBackground(rounded(Color.argb(150, 0, 0, 0), 18));
        names.setPadding(dp(16), dp(8), dp(16), dp(8));
        TextView title = text(chName(ch) + "  ·  canal " + (ch + 1),
                16, Color.WHITE, true);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        names.addView(title);
        fsTimestampLand = text(fsNow(), 12,
                Color.argb(220, 255, 255, 255), false);
        fsTimestampLand.setSingleLine(true);
        fsTimestamp = null;
        names.addView(fsTimestampLand);
        FrameLayout.LayoutParams npp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        npp.gravity = Gravity.TOP | Gravity.START;
        npp.leftMargin = safeX; npp.topMargin = safeY;
        root.addView(names, npp);
        statusLine = text(player.state, 13, Color.WHITE, false);
        statusLine.setSingleLine(true);
        statusLine.setEllipsize(TextUtils.TruncateAt.END);
        statusLine.setMaxWidth(dp(Math.max(240,
                screenWidthDp() * 55 / 100)));
        statusLine.setBackground(rounded(Color.argb(150, 0, 0, 0), 999));
        statusLine.setPadding(dp(14), dp(6), dp(14), dp(6));
        FrameLayout.LayoutParams stp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        stp.gravity = Gravity.BOTTOM | Gravity.START;
        stp.leftMargin = safeX; stp.bottomMargin = safeY;
        root.addView(statusLine, stp);
        tvLiveHint = text(ptzModeTv
                ? "PTZ ligado · setas movem · solte para parar · OK desliga · Back volta"
                : "PTZ desligado · OK liga o PTZ · Back volta",
                13, Color.WHITE, true);
        tvLiveHint.setSingleLine(true);
        tvLiveHint.setEllipsize(TextUtils.TruncateAt.END);
        tvLiveHint.setBackground(rounded(Color.argb(150, 0, 0, 0), 999));
        tvLiveHint.setPadding(dp(14), dp(6), dp(14), dp(6));
        FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        hp.gravity = Gravity.BOTTOM | Gravity.END;
        hp.rightMargin = safeX; hp.bottomMargin = safeY;
        root.addView(tvLiveHint, hp);
        setContentView(root);
        root.post(new Runnable() {
            @Override public void run() { root.requestFocus(); }
        });
        DiagLog.log("TV tela cheia canal " + (ch + 1)
                + ": sem painel, PTZ nas setas, Back volta.");
    }

    private void buildFullscreenPortrait(final int ch, final LiveView player) {
        final FrameLayout root = new FrameLayout(this);
        int rootColor = isDark() ? bg() : Color.rgb(238, 244, 250);
        root.setBackgroundColor(rootColor);
        systemBars(rootColor, !isDark());
        // Sem barra inferior do app e sem a barra do sistema por
        // cima dos botoes: o conteudo inteiro vive dentro dos
        // insets (status em cima, gesto/navegacao embaixo).
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets in) {
                v.setPadding(in.getSystemWindowInsetLeft(),
                        in.getSystemWindowInsetTop(),
                        in.getSystemWindowInsetRight(),
                        in.getSystemWindowInsetBottom());
                return in;
            }
        });
        ScrollView scroll = new ScrollView(this);
        scroll.setClipToPadding(false);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(Gravity.CENTER_HORIZONTAL);
        int sidePad = clampDp(screenWidthDp() / 18, 16, 24);
        content.setPadding(dp(sidePad), dp(16), dp(sidePad), dp(72));
        scroll.addView(content);
        root.addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Topo em linha (sem sobreposicao): voltar preto circular
        // a esquerda, nome ocupando o restante, respiro a direita.
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        final Button back = circleButton("", Color.BLACK, Color.WHITE, 48);
        back.setContentDescription("Voltar");
        setBtnIconCenter(back, R.drawable.ic_back, Color.WHITE);
        actionButton(back, Color.BLACK, Color.WHITE, new Runnable() {
            @Override public void run() {
                DiagLog.log("Voltar (vertical) -> Ao Vivo");
                showScreen(1);
            }
        });
        top.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));
        TextView title = text(chName(ch), 20, fg(), true);
        title.setGravity(Gravity.CENTER);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        top.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        View spacer = new View(this);
        top.addView(spacer, new LinearLayout.LayoutParams(dp(48), dp(48)));
        content.addView(top, matchWrap(0));

        LinearLayout stampRow = new LinearLayout(this);
        stampRow.setOrientation(LinearLayout.HORIZONTAL);
        stampRow.setGravity(Gravity.CENTER);
        View stampDot = new View(this);
        stampDot.setBackground(rounded(accent(), 999));
        LinearLayout.LayoutParams sdp = new LinearLayout.LayoutParams(dp(9), dp(9));
        sdp.rightMargin = dp(7);
        stampRow.addView(stampDot, sdp);
        fsTimestamp = text(fsNow(), 13, muted(), false);
        fsTimestampLand = null;
        stampRow.addView(fsTimestamp);
        content.addView(stampRow, matchWrap(2));

        // Cartao de video arredondado com selo Live.
        FrameLayout videoCard = new FrameLayout(this);
        videoCard.setBackground(rounded(Color.BLACK, 20));
        videoCard.setClipToOutline(true);
        int contentWdp = Math.min(screenWidthDp() - sidePad * 2, 460);
        int videoHdp = Math.min(Math.round(contentWdp * 9f / 16f),
                Math.round(screenHeightDp() * 0.34f));
        int videoH = dp(videoHdp);
        content.addView(videoCard, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, videoH));
        ((LinearLayout.LayoutParams) videoCard.getLayoutParams()).topMargin = dp(12);
        videoCard.addView(player, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout livePill = new LinearLayout(this);
        livePill.setOrientation(LinearLayout.HORIZONTAL);
        livePill.setGravity(Gravity.CENTER_VERTICAL);
        livePill.setBackground(rounded(Color.argb(140, 0, 0, 0), 999));
        livePill.setPadding(dp(10), dp(4), dp(10), dp(4));
        View liveDot = new View(this);
        liveDot.setBackground(rounded(accent(), 999));
        LinearLayout.LayoutParams ldp = new LinearLayout.LayoutParams(dp(8), dp(8));
        ldp.rightMargin = dp(6);
        livePill.addView(liveDot, ldp);
        livePill.addView(text("Live", 12, Color.WHITE, true));
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.BOTTOM | Gravity.END;
        lp.rightMargin = dp(10); lp.bottomMargin = dp(10);
        videoCard.addView(livePill, lp);

        // Faixa de status abaixo do video.
        statusLine = text(player.state, 13, muted(), false);
        statusLine.setGravity(Gravity.CENTER);
        statusLine.setSingleLine(true);
        statusLine.setEllipsize(TextUtils.TruncateAt.END);
        statusLine.setBackground(rounded(
                isDark() ? Color.rgb(36, 50, 76) : Color.rgb(240, 243, 247), 12));
        statusLine.setPadding(dp(12), dp(7), dp(12), dp(7));
        LinearLayout.LayoutParams stp = matchWrap(8);
        content.addView(statusLine, stp);

        final LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setGravity(Gravity.CENTER_HORIZONTAL);
        content.addView(controls, matchWrap(14));
        int portraitPad = isTv() ? 170
                : clampDp(Math.min(Math.round(screenHeightDp() * 0.20f),
                        screenWidthDp() - sidePad * 2 - 90), 124, 160);
        controls.addView(ptzPad(ch, portraitPad));
        LinearLayout.LayoutParams zp = matchWrap(12);
        zp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
        zp.gravity = Gravity.CENTER_HORIZONTAL;
        controls.addView(zoomRowFs(ch, fg(),
                isDark() ? Color.rgb(52, 64, 88) : Color.WHITE), zp);
        LinearLayout.LayoutParams fgP = matchWrap(12);
        fgP.height = dp(52);
        controls.addView(fotoGirarRow(ch, player, false), fgP);
        TextView hint = text(isTv()
                ? "OK: modo PTZ · setas movem · Back sai"
                : "Segure para mover · solte para parar",
                12, muted(), false);
        hint.setGravity(Gravity.CENTER);
        hint.setIncludeFontPadding(true);
        hint.setPadding(dp(8), dp(6), dp(8), dp(6));
        // Espaco proprio abaixo de Foto/Girar: a dica nunca fica
        // por cima dos botoes (marca vermelha do Christian).
        LinearLayout.LayoutParams hintP = matchWrap(16);
        hintP.height = ViewGroup.LayoutParams.WRAP_CONTENT;
        controls.addView(hint, hintP);

        int hideColorP = isDark() ? Color.rgb(36, 50, 76)
                : Color.rgb(226, 235, 245);
        final Button hidePanel = oneLine(pillButton("Ocultar painel",
                hideColorP, fg()), 13);
        LinearLayout.LayoutParams hpp = matchWrap(10);
        hpp.height = dp(46);
        controls.addView(hidePanel, hpp);
        final Button showPanel = oneLine(pillButton("Controles",
                Color.BLACK, Color.WHITE), 13);
        FrameLayout.LayoutParams shp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        shp.gravity = Gravity.BOTTOM | Gravity.END;
        shp.rightMargin = dp(16); shp.bottomMargin = dp(28); shp.height = dp(46);
        root.addView(showPanel, shp);
        final View topF = top;
        final View stampF = stampRow;
        final View statusF = statusLine;
        final Runnable applyVis = new Runnable() {
            @Override public void run() {
                // Ocultar esconde TODA a interface (topo, carimbo,
                // status e controles); ficam so o video com o selo
                // Live e o botao Controles para trazer tudo de volta.
                int vis = controlPanelVisible ? View.VISIBLE : View.GONE;
                topF.setVisibility(vis);
                stampF.setVisibility(vis);
                statusF.setVisibility(vis);
                controls.setVisibility(vis);
                showPanel.setVisibility(controlPanelVisible ? View.GONE : View.VISIBLE);
            }
        };
        actionButton(hidePanel, hideColorP, fg(), new Runnable() {
            @Override public void run() {
                controlPanelVisible = false; applyVis.run();
                DiagLog.log("Interface ocultada pelo botao (fica so o indicador ao vivo).");
            }
        });
        actionButton(showPanel, Color.BLACK, Color.WHITE, new Runnable() {
            @Override public void run() {
                controlPanelVisible = true; applyVis.run();
                DiagLog.log("Interface exibida pelo botao Controles.");
            }
        });
        // Tocar no video NAO alterna o painel: so o botao
        // Ocultar/Controles faz isso (pedido do Christian).
        player.setOnClickListener(null);
        player.setClickable(false);
        applyVis.run();
        // Tela cheia vertical SEM barra inferior: a nav principal
        // fica so nas telas principais (pedido do Christian).
        setContentView(root);
        back.requestFocus();
    }

    private void buildFullscreenLandscape(final int ch, final LiveView player) {
        final FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        systemBars(Color.BLACK, false);
        root.addView(player, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Pill de vidro topo esquerdo: voltar circular + nome e
        // carimbo, tudo dentro da pill e da margem segura.
        // FrameLayout com ancoras explicitas: nada sobreposto,
        // nada cortado na esquerda (bug da v0.15).
        final FrameLayout topPill = new FrameLayout(this);
        topPill.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        topPill.setBackground(rounded(Color.argb(165, 28, 36, 48), 999));
        final Button back = circleButton("", Color.BLACK, Color.WHITE, 44);
        back.setContentDescription("Voltar");
        back.setPadding(0, 0, 0, 0);
        setBtnIconCenter(back, R.drawable.ic_back, Color.WHITE);
        actionButton(back, Color.BLACK, Color.WHITE, new Runnable() {
            @Override public void run() {
                DiagLog.log("Voltar (horizontal) -> Ao Vivo");
                showScreen(1);
            }
        });
        FrameLayout.LayoutParams bpp = new FrameLayout.LayoutParams(dp(44), dp(44));
        bpp.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        bpp.leftMargin = dp(8);
        topPill.addView(back, bpp);
        LinearLayout names = new LinearLayout(this);
        names.setOrientation(LinearLayout.VERTICAL);
        names.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text(chName(ch), 16, Color.WHITE, true);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        names.addView(title);
        fsTimestampLand = text(fsNow(), 12, Color.argb(220, 255, 255, 255), false);
        fsTimestampLand.setSingleLine(true);
        fsTimestamp = null;
        names.addView(fsTimestampLand);
        FrameLayout.LayoutParams npp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        npp.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        npp.leftMargin = dp(64); npp.rightMargin = dp(18);
        topPill.addView(names, npp);
        int panelReserve = clampDp(Math.round(screenWidthDp() * 0.31f), 218, 252);
        int pillWdp = clampDp(screenWidthDp() - panelReserve - 64, 240, 340);
        final FrameLayout.LayoutParams tpp = new FrameLayout.LayoutParams(
                dp(pillWdp), dp(60));
        tpp.gravity = Gravity.TOP | Gravity.START;
        tpp.leftMargin = dp(16); tpp.topMargin = dp(14);
        root.addView(topPill, tpp);

        // Status em pill embaixo, no centro.
        statusLine = text(player.state, 13, Color.WHITE, false);
        statusLine.setSingleLine(true);
        statusLine.setEllipsize(TextUtils.TruncateAt.END);
        statusLine.setMaxWidth(dp(Math.max(180, screenWidthDp() - 300)));
        statusLine.setBackground(rounded(Color.argb(140, 40, 48, 60), 999));
        statusLine.setPadding(dp(14), dp(6), dp(14), dp(6));
        FrameLayout.LayoutParams stp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        stp.bottomMargin = dp(14);
        root.addView(statusLine, stp);

        // Painel de vidro translucido a direita.
        final LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER_HORIZONTAL);
        panel.setPadding(dp(12), dp(12), dp(12), dp(10));
        panel.setBackground(rounded(Color.argb(120, 235, 240, 246), 28));
        int landscapePad = isTv() ? 150
                : clampDp(screenHeightDp() - 176, 96, 138);
        panel.addView(ptzPad(ch, landscapePad));
        LinearLayout.LayoutParams zp = matchWrap(8);
        zp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
        zp.gravity = Gravity.CENTER_HORIZONTAL;
        panel.addView(zoomRowFs(ch, Color.rgb(23, 32, 48), Color.WHITE), zp);
        panel.addView(fotoGirarRow(ch, player, true), matchWrap(8));
        int hideColorL = Color.argb(190, 255, 255, 255);
        final Button hidePanel = oneLine(pillButton("Ocultar painel",
                hideColorL, Color.rgb(23, 32, 48)), 12);
        LinearLayout.LayoutParams hlp = matchWrap(8);
        hlp.height = dp(38);
        panel.addView(hidePanel, hlp);
        // Largura explicita + margem segura: nenhum controle cortado
        // na borda direita (Foto/Girar inteiros).
        int panelWdp = clampDp(Math.round(screenWidthDp() * 0.31f), 218, 252);
        int panelW = dp(panelWdp);
        stp.rightMargin = dp(panelWdp + 26);
        FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(
                panelW, ViewGroup.LayoutParams.WRAP_CONTENT);
        pp.gravity = Gravity.CENTER_VERTICAL | Gravity.END;
        pp.rightMargin = dp(12); pp.topMargin = dp(8); pp.bottomMargin = dp(8);
        root.addView(panel, pp);

        final Button showPanel = oneLine(pillButton("Controles",
                Color.argb(170, 0, 0, 0), Color.WHITE), 13);
        FrameLayout.LayoutParams shp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        shp.gravity = Gravity.BOTTOM | Gravity.END;
        shp.rightMargin = dp(14); shp.bottomMargin = dp(14);
        root.addView(showPanel, shp);
        final Runnable applyVis = new Runnable() {
            @Override public void run() {
                // Ocultar esconde TODA a interface (pill de voltar e
                // painel); ficam so o indicador ao vivo (status) e o
                // botao Controles para trazer tudo de volta.
                int vis = controlPanelVisible ? View.VISIBLE : View.GONE;
                topPill.setVisibility(vis);
                panel.setVisibility(vis);
                statusLine.setVisibility(View.VISIBLE);
                FrameLayout.LayoutParams sp =
                        (FrameLayout.LayoutParams) statusLine.getLayoutParams();
                sp.rightMargin = controlPanelVisible ? dp(panelWdp + 26) : dp(16);
                statusLine.setLayoutParams(sp);
                showPanel.setVisibility(controlPanelVisible ? View.GONE : View.VISIBLE);
            }
        };
        actionButton(hidePanel, hideColorL, Color.rgb(23, 32, 48), new Runnable() {
            @Override public void run() {
                controlPanelVisible = false; applyVis.run();
                DiagLog.log("Interface ocultada pelo botao (fica so o indicador ao vivo).");
            }
        });
        actionButton(showPanel, Color.argb(170, 0, 0, 0), Color.WHITE, new Runnable() {
            @Override public void run() {
                controlPanelVisible = true; applyVis.run();
                DiagLog.log("Interface exibida pelo botao Controles.");
            }
        });
        // Tocar no video NAO alterna o painel: so o botao
        // Ocultar/Controles faz isso (pedido do Christian).
        player.setOnClickListener(null);
        player.setClickable(false);
        applyVis.run();
        // Margens seguras reais (recorte da tela, gesto lateral):
        // pill, painel, status e Controles nunca sob as barras.
        final FrameLayout.LayoutParams ppF = pp;
        final FrameLayout.LayoutParams shpF = shp;
        final FrameLayout.LayoutParams stpF = stp;
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets in) {
                tpp.leftMargin = dp(16) + in.getSystemWindowInsetLeft();
                tpp.topMargin = dp(14) + in.getSystemWindowInsetTop();
                ppF.rightMargin = dp(12) + in.getSystemWindowInsetRight();
                ppF.topMargin = dp(8) + in.getSystemWindowInsetTop();
                ppF.bottomMargin = dp(8) + in.getSystemWindowInsetBottom();
                shpF.rightMargin = dp(14) + in.getSystemWindowInsetRight();
                shpF.bottomMargin = dp(14) + in.getSystemWindowInsetBottom();
                stpF.bottomMargin = dp(14) + in.getSystemWindowInsetBottom();
                topPill.setLayoutParams(tpp);
                panel.setLayoutParams(ppF);
                showPanel.setLayoutParams(shpF);
                statusLine.setLayoutParams(stpF);
                return in;
            }
        });
        panel.bringToFront();
        showPanel.bringToFront();
        topPill.bringToFront();
        back.bringToFront();
        setContentView(root);
        back.requestFocus();
    }

    private Button ptzHoldButton(final int ch, String label,
                                 final float pan, final float tilt, final float zoom,
                                 final int normal) {
        final Button b = pillButton(label, normal, Color.WHITE);
        b.setLayoutParams(new LinearLayout.LayoutParams(dp(56), dp(42)));
        b.setOnTouchListener(new View.OnTouchListener() {
            private Runnable renew;
            @Override public boolean onTouch(View v, MotionEvent e) {
                int action = e.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    pressedStyle(b, true, normal, Color.WHITE);
                    buzz();
                    if (scheduleAutoHidePanel != null) scheduleAutoHidePanel.run();
                    if (renew != null) handler.removeCallbacks(renew);
                    renew = new Runnable() {
                        @Override public void run() {
                            Onvif.ptzMove(chIp(ch), chOnvifPort(ch), chUser(ch), chPass(ch),
                                    pan, tilt, zoom, ptzCallback());
                            handler.postDelayed(this, 4000);
                        }
                    };
                    ptzRenew = renew;
                    renew.run();
                    return true;
                }
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    pressedStyle(b, false, normal, Color.WHITE);
                    if (renew != null) handler.removeCallbacks(renew);
                    if (ptzRenew == renew) ptzRenew = null;
                    Onvif.ptzStop(chIp(ch), chOnvifPort(ch), chUser(ch), chPass(ch),
                            ptzCallback());
                    return true;
                }
                return true;
            }
        });
        return b;
    }

    private Onvif.PtzCallback ptzCallback() {
        return new Onvif.PtzCallback() {
            @Override public void onResult(final boolean ok, final String message) {
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (statusLine != null) statusLine.setText("  " + message);
                    }
                });
            }
        };
    }

    private void saveSnapshot(LiveView player, int ch) {
        Bitmap bmp = player.snapshot();
        if (bmp == null) { toast("Foto ainda não disponível (aguardando imagem)."); return; }
        try {
            File base = NvrService.storageBase(this);
            StorageProtocol.ensureReadme(base);
            File dir = StorageProtocol.photosDir(base, ch, chName(ch), chMac(ch),
                    System.currentTimeMillis());
            dir.mkdirs();
            String name = new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US)
                    .format(new Date()) + ".jpg";
            File out = new File(dir, name);
            FileOutputStream fos = new FileOutputStream(out);
            bmp.compress(Bitmap.CompressFormat.JPEG, 90, fos);
            fos.close();
            if (NvrService.publicMode(this)) {
                PublicStorage.ensureReadme(this);
                PublicStorage.Entry pub = PublicStorage.publish(this, out,
                        PublicStorage.relativeDirFor(out), "image/jpeg");
                if (pub != null) {
                    out.delete();
                    toast("Foto salva em " + PublicStorage.HUMAN_PATH
                            + ": " + pub.displayPath());
                    return;
                }
            }
            toast("Foto salva: " + out.getAbsolutePath());
        } catch (Exception e) {
            toast("Erro ao salvar foto: " + e.getMessage());
        }
    }

    private void startPtzArrow(int ch, int keyCode) {
        float pan = 0, tilt = 0;
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) pan = -1f;
        else if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) pan = 1f;
        else if (keyCode == KeyEvent.KEYCODE_DPAD_UP) tilt = 1f;
        else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) tilt = -1f;
        else return;
        if (ptzActiveKey == keyCode && ptzRenew != null) return;
        if (ptzRenew != null) handler.removeCallbacks(ptzRenew);
        ptzActiveKey = keyCode;
        final float fPan = pan, fTilt = tilt;
        final int fCh = ch;
        ptzRenew = new Runnable() {
            @Override public void run() {
                Onvif.ptzMove(chIp(fCh), chOnvifPort(fCh), chUser(fCh),
                        chPass(fCh), fPan, fTilt, 0f, ptzCallback());
                handler.postDelayed(this, 4000);
            }
        };
        ptzRenew.run();
    }
    private void zapLiveChannel(int dir) {
        java.util.List<Integer> channels = configuredChannels();
        if (channels.size() < 2 || liveChannel < 0) return;
        int idx = channels.indexOf(liveChannel);
        if (idx < 0) idx = 0;
        int next = channels.get((idx + dir + channels.size())
                % channels.size());
        DiagLog.log("TV zap canal " + (liveChannel + 1)
                + " -> " + (next + 1));
        openFullscreen(next);
    }
    private boolean tvTimelineFocused() {
        View f = getCurrentFocus();
        return isTv() && f != null
                && ((screen == 6 && f == pbTimeline)
                        || (screen == 2 && f == timelineWidget));
    }

    private void jumpSegment(int dir) {
        if (playbackList.isEmpty() || playbackIndex < 0) return;
        int next = playbackIndex + dir;
        if (next < 0 || next >= playbackList.size()) {
            toast(dir > 0 ? "Último segmento." : "Primeiro segmento.");
            return;
        }
        playbackIndex = next;
        playbackPath = playbackList.get(next).getAbsolutePath();
        playbackStartOffsetMs = 0;
        DiagLog.log("TV media " + (dir > 0 ? "next" : "prev")
                + " segmento " + (next + 1) + "/" + playbackList.size());
        showScreen(6);
    }
    private boolean tvBackOneLevel() {
        if (!tvBackStack.isEmpty()) {
            int dest = tvBackStack.remove(tvBackStack.size() - 1);
            tvBackNavigating = true;
            showScreen(dest);
            return true;
        }
        return false;
    }

    // TV v0.2 teclas do controle + D-pad reproducao (v0.30):
    // timeline focada desliza nas setas (segurar acelera), OK
    // pausa; VOL +/- so vira zoom da linha do tempo com ela
    // focada (fora disso volume normal, sem interceptar);
    // midia play/pause/FF/RW/next/prev na reproducao; ao vivo
    // setas PTZ, OK liga/desliga, canal zap.
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int kc = event.getKeyCode();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        if (isTv() && (kc == KeyEvent.KEYCODE_VOLUME_UP
                || kc == KeyEvent.KEYCODE_VOLUME_DOWN)
                && tvTimelineFocused()) {
            if (down) {
                TimelineView tl = screen == 6 ? pbTimeline
                        : timelineWidget;
                if (tl != null) {
                    tl.zoomStep(kc == KeyEvent.KEYCODE_VOLUME_UP
                            ? 1 : -1);
                    DiagLog.log("TV VOL "
                            + (kc == KeyEvent.KEYCODE_VOLUME_UP
                                    ? "+" : "-")
                            + " zoom da linha do tempo -> "
                            + TimelineMath.zoomLabel(tl.getWindowDur()));
                }
            }
            return true;
        }
        if (isTv() && screen == 5 && liveChannel >= 0) {
            if (kc == KeyEvent.KEYCODE_DPAD_LEFT
                    || kc == KeyEvent.KEYCODE_DPAD_RIGHT
                    || kc == KeyEvent.KEYCODE_DPAD_UP
                    || kc == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (down && ptzModeTv)
                    startPtzArrow(liveChannel, kc);
                else if (!down && kc == ptzActiveKey)
                    stopPtz(true);
                return true;
            }
            if (down && event.getRepeatCount() == 0
                    && (kc == KeyEvent.KEYCODE_DPAD_CENTER
                            || kc == KeyEvent.KEYCODE_ENTER)) {
                ptzModeTv = !ptzModeTv;
                if (!ptzModeTv) stopPtz(true);
                if (tvLiveHint != null) tvLiveHint.setText(ptzModeTv
                        ? "PTZ ligado · setas movem · solte para parar · OK desliga · Back volta"
                        : "PTZ desligado · OK liga o PTZ · Back volta");
                DiagLog.log("TV PTZ " + (ptzModeTv ? "ligado" : "desligado")
                        + " pelo OK.");
                return true;
            }
            if (down && event.getRepeatCount() == 0
                    && (kc == KeyEvent.KEYCODE_CHANNEL_UP
                            || kc == KeyEvent.KEYCODE_MEDIA_NEXT)) {
                zapLiveChannel(1);
                return true;
            }
            if (down && event.getRepeatCount() == 0
                    && (kc == KeyEvent.KEYCODE_CHANNEL_DOWN
                            || kc == KeyEvent.KEYCODE_MEDIA_PREVIOUS)) {
                zapLiveChannel(-1);
                return true;
            }
        }
        if (isTv() && screen == 6 && down) {
            if (kc == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                    || kc == KeyEvent.KEYCODE_HEADSETHOOK) {
                if (event.getRepeatCount() == 0
                        && pbTogglePause != null) pbTogglePause.run();
                return true;
            }
            if (kc == KeyEvent.KEYCODE_MEDIA_PLAY) {
                if (event.getRepeatCount() == 0 && pbTogglePause != null
                        && (segmentPlayer == null
                                || segmentPlayer.isPaused()))
                    pbTogglePause.run();
                return true;
            }
            if (kc == KeyEvent.KEYCODE_MEDIA_PAUSE) {
                if (event.getRepeatCount() == 0 && pbTogglePause != null
                        && segmentPlayer != null
                        && !segmentPlayer.isPaused())
                    pbTogglePause.run();
                return true;
            }
            if ((kc == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
                    || kc == KeyEvent.KEYCODE_MEDIA_REWIND)
                    && pbTimeline != null) {
                long mult = event.getRepeatCount() < 6 ? 1
                        : event.getRepeatCount() < 14 ? 2
                        : event.getRepeatCount() < 28 ? 4 : 8;
                pbTimeline.scrubBy((kc
                        == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
                        ? 30000L : -30000L) * mult);
                if (pbScrubCommit != null) {
                    handler.removeCallbacks(pbScrubCommit);
                    handler.postDelayed(pbScrubCommit, 700);
                }
                return true;
            }
            if (kc == KeyEvent.KEYCODE_MEDIA_NEXT
                    && event.getRepeatCount() == 0) {
                jumpSegment(1);
                return true;
            }
            if (kc == KeyEvent.KEYCODE_MEDIA_PREVIOUS
                    && event.getRepeatCount() == 0) {
                jumpSegment(-1);
                return true;
            }
        }
        if (screen == 6 && pbTimeline != null
                && getCurrentFocus() == pbTimeline && down) {
            if (kc == KeyEvent.KEYCODE_DPAD_LEFT
                    || kc == KeyEvent.KEYCODE_DPAD_RIGHT) {
                long step = scrubStepMs(pbTimeline.getWindowDur(),
                        event.getRepeatCount());
                pbTimeline.scrubBy(kc == KeyEvent.KEYCODE_DPAD_LEFT
                        ? -step : step);
                if (pbScrubCommit != null) {
                    handler.removeCallbacks(pbScrubCommit);
                    handler.postDelayed(pbScrubCommit, 700);
                }
                return true;
            }
            if ((kc == KeyEvent.KEYCODE_DPAD_CENTER
                    || kc == KeyEvent.KEYCODE_ENTER)
                    && event.getRepeatCount() == 0) {
                if (pbTogglePause != null) pbTogglePause.run();
                return true;
            }
        }
        boolean handled = super.dispatchKeyEvent(event);
        if (isTv() && down && (kc == KeyEvent.KEYCODE_DPAD_LEFT
                || kc == KeyEvent.KEYCODE_DPAD_RIGHT
                || kc == KeyEvent.KEYCODE_DPAD_UP
                || kc == KeyEvent.KEYCODE_DPAD_DOWN)) {
            handler.post(new Runnable() {
                @Override public void run() {
                    View f = getCurrentFocus();
                    Object t = f == null ? null : f.getTag();
                    if (t instanceof String
                            && ((String) t).startsWith("dialog_")) return;
                    rememberTvFocus();
                }
            });
        }
        return handled;
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && isTv()) {
            if (event.getRepeatCount() > 0) return true;
            // Back recua UM nivel, nunca sequestrado: tela cheia
            // reproducao sai do fullscreen, ao vivo volta pra
            // grade/origem, detalhe volta pra origem, aba volta
            // pra Home, Home sai do app.
            if (screen == -1) {
                tvBackStack.clear();
                tvBackNavigating = true;
                showScreen(onboardingReturn);
                return true;
            }
            if (screen == 6 && playbackFullscreen) {
                togglePlaybackFullscreen();
                return true;
            }
            if (screen == 5) stopPtz(true);
            if (tvBackOneLevel()) return true;
            if (screen == 6) { showScreen(2); return true; }
            if (screen == 5) { showScreen(1); return true; }
            if (screen >= 1 && screen <= 3) { showScreen(0); return true; }
            if (screen == 4 || screen == 7) { showScreen(0); return true; }
            return super.onKeyDown(keyCode, event);
        }
        if (screen == 6 && keyCode == KeyEvent.KEYCODE_BACK) {
            if (playbackFullscreen) {
                togglePlaybackFullscreen();
            } else {
                showScreen(2);
            }
            return true;
        }
        if (screen == 5 && liveChannel >= 0) {
            int ch = liveChannel;
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                if (event.getRepeatCount() == 0) {
                    ptzModeTv = !ptzModeTv;
                    if (!ptzModeTv) stopPtz(true);
                    toast(ptzModeTv ? "Modo PTZ ligado (setas movem)" : "Modo PTZ desligado");
                }
                return true;
            }
            if (ptzModeTv && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                    || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                    || keyCode == KeyEvent.KEYCODE_DPAD_UP
                    || keyCode == KeyEvent.KEYCODE_DPAD_DOWN)) {
                if (event.getRepeatCount() == 0) buzz();
                startPtzArrow(ch, keyCode);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                if (ptzModeTv) {
                    ptzModeTv = false;
                    stopPtz(true);
                    return true;
                }
                showScreen(1);
                return true;
            }
        }
        if (keyCode == KeyEvent.KEYCODE_BACK && screen != 0) {
            showScreen(0);
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (screen == 5 && liveChannel >= 0
                && keyCode == ptzActiveKey
                && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                || keyCode == KeyEvent.KEYCODE_DPAD_UP
                || keyCode == KeyEvent.KEYCODE_DPAD_DOWN)) {
            stopPtz(true);
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }

    // ---------- Formulário do canal ----------
    private EditText field(LinearLayout box, String label, String value, boolean password) {
        box.addView(text(label, 14, muted(), true));
        EditText e = new EditText(this);
        e.setText(value);
        e.setTextColor(fg());
        e.setTextSize(16 * tvTextScale());
        e.setSingleLine(true);
        final int fieldBg = isDark() ? Color.rgb(36, 50, 76)
                : Color.rgb(240, 246, 252);
        e.setBackground(rounded(fieldBg, 16));
        e.setTag("field_" + label);
        if (isTv()) {
            e.setOnFocusChangeListener(new View.OnFocusChangeListener() {
                @Override public void onFocusChange(View v, boolean has) {
                    v.setBackground(has ? tvFocusBg(fieldBg, 16)
                            : rounded(fieldBg, 16));
                    animateTvFocus(v, has, 1.02f);
                }
            });
        }
        e.setPadding(dp(14), dp(10), dp(14), dp(10));
        if (password) e.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        LinearLayout.LayoutParams p = matchWrap(4);
        p.bottomMargin = dp(10);
        box.addView(e, p);
        return e;
    }

    private void buildChannelForm(LinearLayout content) {
        final int ch = editChannel;
        header(content, "Câmera · canal " + (ch + 1),
                "Senha única por câmera é a chave do canal");
        LinearLayout box = cardBox(card());
        content.addView(box, matchWrap(16));
        final EditText name = field(box, "Nome", chName(ch), false);
        final EditText ip = field(box, "IP ou host", chIp(ch), false);
        final EditText user = field(box, "Usuário", chUser(ch), false);
        final EditText pass = field(box, "Senha (única desta câmera)", chPass(ch), true);
        final EditText pathMain = field(box, "Stream principal", chPathMain(ch), false);
        final EditText pathSub = field(box, "Substream (grade)", chPathSub(ch), false);
        final EditText onvifPort = field(box, "Porta ONVIF", String.valueOf(chOnvifPort(ch)), false);
        onvifPort.setInputType(InputType.TYPE_CLASS_NUMBER);

        final TextView diag = text("", 14, muted(), false);
        diag.setPadding(0, dp(10), 0, dp(10));

        Button discover = oneLine(pillButton("Descobrir na rede", softBlue(), fg()), 14);
        setBtnIcon(discover, R.drawable.ic_search, fg());
        discover.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                diag.setText("Procurando câmeras na rede…");
                Onvif.discover(MainActivity.this, ip.getText().toString().trim(),
                        new Onvif.DiscoverCallback() {
                            @Override public void onLog(final String line) {
                                handler.post(new Runnable() {
                                    @Override public void run() {
                                        diag.setText(diag.getText() + "\n" + line);
                                    }
                                });
                            }
                            @Override public void onFound(final List<String> ips) {
                                handler.post(new Runnable() {
                                    @Override public void run() {
                                        if (ips.isEmpty()) {
                                            diag.setText(diag.getText()
                                                    + "\nNenhuma câmera encontrada. Confira Wi-Fi "
                                                    + "e se RTSP/ONVIF está ativo na câmera.");
                                        } else {
                                            diag.setText(diag.getText() + "\nEncontradas: " + ips
                                                    + "\nIP preenchido com a primeira; ajuste se preciso.");
                                            ip.setText(ips.get(0));
                                        }
                                    }
                                });
                            }
                        });
            }
        });
        box.addView(discover, matchWrap(6));

        Button diagnose = oneLine(pillButton("Diagnóstico de identidade", Color.rgb(220,235,248), Color.rgb(36,54,77)), 14);
        setBtnIconColor(diagnose, R.drawable.ic_diag);
        diagnose.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                final String ipV = ip.getText().toString().trim();
                if (ipV.isEmpty()) { toast("Preencha o IP primeiro."); return; }
                diag.setText("Diagnosticando " + ipV + "…");
                new Thread(new Runnable() {
                    @Override public void run() {
                        final String result = Onvif.diagnose(ipV,
                                user.getText().toString().trim(),
                                pass.getText().toString(), chMac(ch));
                        handler.post(new Runnable() {
                            @Override public void run() { diag.setText(result); }
                        });
                    }
                }).start();
            }
        });
        box.addView(diagnose, matchWrap(10));
        box.addView(diag);

        Button save = oneLine(pillButton("Salvar câmera", Color.BLACK, Color.WHITE), 15);
        save.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                int port = 5000;
                try { port = Integer.parseInt(onvifPort.getText().toString().trim()); }
                catch (Exception ignored) {}
                // v0.34: canal novo herda o estado GLOBAL da gravacao.
                // Global desligado -> nasce desligado, sem sessao RTSP
                // (so sonda de rede/identidade online). Global ligado
                // -> entra gravando junto. Editar preserva o canal.
                boolean isNew = !chConfigured(ch);
                boolean globalOn = false;
                for (int c = 0; c < CamRecorder.MAX_CHANNELS; c++) {
                    if (c == ch) continue;
                    if ((chConfigured(c) && chRecord(c))
                            || CamRecorder.session(c).wantRecord) globalOn = true;
                }
                boolean keepRecord = isNew ? globalOn : chRecord(ch);
                prefs().edit()
                        .putBoolean("ch" + ch + "_configured", true)
                        .putBoolean("ch" + ch + "_record", keepRecord)
                        .putString("cam_ch" + ch + "_nome", name.getText().toString().trim())
                        .putString("cam_ch" + ch + "_ip", ip.getText().toString().trim())
                        .putString("cam_ch" + ch + "_user", user.getText().toString().trim())
                        .putString("cam_ch" + ch + "_pass", pass.getText().toString())
                        .putString("ch" + ch + "_pathMain", pathMain.getText().toString().trim())
                        .putString("ch" + ch + "_pathSub", pathSub.getText().toString().trim())
                        .putInt("ch" + ch + "_onvifPort", port)
                        .putBoolean("ch" + ch + "_legacy", chLegacy(ch))
                        .remove("ch" + ch + "_gridMainAt")
                        .apply();
                DiagLog.log("Camera salva canal " + (ch + 1) + " ip=" + ip.getText()
                        + " novo=" + isNew + " globalGravando=" + globalOn
                        + " gravacao=" + keepRecord
                        + (isNew ? " (herdou o estado global)" : " (edicao preservou)"));
                if (keepRecord) NvrService.startAll(MainActivity.this);
                else {
                    // Sem sessao: so a sonda leve marca online na rede.
                    CamRecorder.stopRecording(ch);
                    probeReachability(true);
                }
                toast(keepRecord ? "Câmera salva (gravação ligada)."
                        : "Câmera salva (gravação desligada).");
                showScreen(0);
            }
        });
        LinearLayout.LayoutParams sp = matchWrap(10);
        sp.height = dp(54);
        box.addView(save, sp);

        Button recordToggle = pillButton(chRecord(ch)
                ? "Gravação deste canal: LIGADA (toque para desligar)"
                : "Gravação deste canal: desligada (toque para ligar)", softGreen(), fg());
        recordToggle.setTextSize(13 * tvTextScale());
        recordToggle.setGravity(Gravity.CENTER);
        recordToggle.setMaxLines(2);
        recordToggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                // v0.31: antes so mudava a preferencia e a sessao
                // continuava gravando. Agora para/inicia de verdade.
                boolean turnOn = !chRecord(ch);
                prefs().edit().putBoolean("ch" + ch + "_record", turnOn).commit();
                if (turnOn) {
                    DiagLog.log("Gravacao do canal " + (ch + 1) + " LIGADA em Editar.");
                    NvrService.startAll(MainActivity.this);
                } else {
                    DiagLog.log("Gravacao do canal " + (ch + 1) + " DESLIGADA em Editar.");
                    CamRecorder.stopRecording(ch);
                    boolean anyLeft = false;
                    for (int c = 0; c < CamRecorder.MAX_CHANNELS; c++)
                        if (chRecord(c)) anyLeft = true;
                    if (!anyLeft) stopService(
                            new Intent(MainActivity.this, NvrService.class));
                }
                showScreen(4);
            }
        });
        box.addView(recordToggle, matchWrap(10));

        // v0.51: interruptor manual da camera antiga. Isola o
        // caminho de reproducao/gravacao sem quadro-chave so
        // neste canal; os outros nao mudam.
        Button legacyToggle = pillButton(chLegacy(ch)
                ? "Câmera antiga (sem quadro-chave): LIGADA (toque para desligar)"
                : "Câmera antiga (sem quadro-chave): desligada (toque para ligar)",
                softBlue(), fg());
        legacyToggle.setTextSize(13 * tvTextScale());
        legacyToggle.setGravity(Gravity.CENTER);
        legacyToggle.setMaxLines(2);
        legacyToggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean turnOn = !chLegacy(ch);
                prefs().edit().putBoolean("ch" + ch + "_legacy", turnOn).commit();
                DiagLog.log("Camera antiga (sem quadro-chave) canal "
                        + (ch + 1) + " " + (turnOn ? "LIGADA" : "DESLIGADA")
                        + " em Editar.");
                toast(turnOn
                        ? "Câmera antiga ligada neste canal."
                        : "Câmera antiga desligada neste canal.");
                showScreen(4);
            }
        });
        box.addView(legacyToggle, matchWrap(10));
        box.addView(text("Ligue só para câmera antiga que não manda "
                + "quadro-chave (tela verde na reprodução). O app "
                + "também detecta sozinho; as outras câmeras não "
                + "são afetadas.", 12, muted(), false), matchWrap(10));

        if (!chMac(ch).isEmpty()) {
            Button unbind = oneLine(pillButton("Desvincular MAC registrado", softPink(), fg()), 14);
            unbind.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    prefs().edit().putString("cam_ch" + ch + "_mac", "").apply();
                    toast("MAC desvinculado. Próxima prova de senha registra o novo.");
                    showScreen(4);
                }
            });
            box.addView(unbind, matchWrap(10));
        }
        if (chConfigured(ch)) {
            Button remove = oneLine(pillButton("Remover câmera", softPink(), fg()), 14);
            remove.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    CamRecorder.stop(ch);
                    prefs().edit().putBoolean("ch" + ch + "_configured", false)
                            .putBoolean("ch" + ch + "_record", false).apply();
                    showScreen(0);
                }
            });
            box.addView(remove, matchWrap(10));
        }
        Button logBtn = oneLine(pillButton("Ver registro do canal", softBlue(), fg()), 14);
        logBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String log = CamRecorder.log(ch);
                diag.setText(log.isEmpty() ? "Sem registro ainda." : log);
            }
        });
        box.addView(logBtn, matchWrap(10));
    }

    // ---------- Gravações (padrão Yoosee: calendário + timeline) ----------
    private File recordingsRoot() {
        if (NvrService.publicMode(this)) return new File(PublicStorage.ROOT_PATH);
        return new File(NvrService.storageBase(this), "NV-CAT");
    }

    private boolean recoveredInterrupted = false;
    // v0.26: segmento fragmentado interrompido (queda/app morto)
    // volta como .mp4 tocavel ate o ultimo fragmento inteiro.
    private void recoverInterruptedParts() {
        if (recoveredInterrupted) return;
        recoveredInterrupted = true;
        java.util.Set<String> active = new java.util.HashSet<String>();
        for (int ch = 0; ch < CamRecorder.MAX_CHANNELS; ch++) {
            CamRecorder.Session sess = CamRecorder.session(ch);
            if (sess != null && sess.currentFile != null
                    && !sess.currentFile.isEmpty())
                active.add(sess.currentFile);
        }
        for (File root : recordingRoots()) recoverPartsIn(root, active, 0);
    }
    private void recoverPartsIn(File dir, java.util.Set<String> active,
                                int depth) {
        if (dir == null || depth > 6) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File f : kids) {
            if (f.isDirectory()) { recoverPartsIn(f, active, depth + 1); continue; }
            if (!f.getName().endsWith(".mp4.part")) continue;
            if (active.contains(f.getName())) continue;
            Fmp4.Info info = Fmp4.parse(f);
            if (!info.playable()) continue;
            try {
                if (info.fileBytes > info.completeBytes) {
                    java.io.RandomAccessFile raf =
                            new java.io.RandomAccessFile(f, "rw");
                    raf.setLength(info.completeBytes);
                    raf.close();
                }
                File done = new File(f.getParentFile(),
                        f.getName().substring(0, f.getName().length() - 5));
                if (!done.exists() && f.renameTo(done))
                    DiagLog.log("Segmento interrompido recuperado: "
                            + done.getAbsolutePath() + " (" + info.detail() + ")");
            } catch (Exception e) {
                DiagLog.log("Recuperar interrompido falhou "
                        + f.getName() + ": " + e);
            }
        }
    }
    // Varredura completa (pesada): so em thread de fundo.
    private List<File> scanAllRecordings() {
        recoverInterruptedParts();
        List<File> out = new ArrayList<File>();
        java.util.Set<String> seen = new java.util.HashSet<String>();
        // Pasta publica primeiro: se a copia migrada e o original da
        // pasta do app sao o mesmo segmento (nome+tamanho+canal),
        // aparece uma vez so, a da pasta facil de achar.
        java.util.Set<String> seenSegment = new java.util.HashSet<String>();
        publicSizes.clear();
        for (PublicStorage.Entry e : PublicStorage.querySegments(this)) {
            File f = e.file();
            publicSizes.put(f.getAbsolutePath(), e.size);
            String key;
            try { key = f.getCanonicalPath(); }
            catch (Exception ex) { key = f.getAbsolutePath(); }
            if (pendingDeleteKeys.contains(segmentKey(f))) continue;
            if (seen.add(key)) {
                out.add(f);
                seenSegment.add(StorageProtocol.channelOf(f) + "|"
                        + f.getName() + "|" + e.size);
            }
        }
        // Protocolo v0.21: varredura recursiva (canal/dia/segmentos)
        // e legado raso, sem apagar nem mover nada.
        for (File root : recordingRoots()) {
            for (File f : StorageProtocol.scanSegments(root)) {
                String key;
                try { key = f.getCanonicalPath(); }
                catch (Exception e) { key = f.getAbsolutePath(); }
                String segKey = StorageProtocol.channelOf(f) + "|"
                        + f.getName() + "|" + f.length();
                if (pendingDeleteKeys.contains(segmentKey(f))) continue;
                if (seen.add(key) && seenSegment.add(segKey)) out.add(f);
            }
        }
        Collections.sort(out, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return Long.compare(recModified(b), recModified(a));
            }
        });
        return out;
    }
    // Canal dono de um segmento em qualquer layout (novo
    // canal01_<nome>_<mac6>/dia/segmentos ou legado canal1_<nome>).
    // Data do segmento: nome AAAA-MM-DD_HH-MM-SS manda (arquivo da
    // pasta publica pode nao expor lastModified pelo caminho).
    private long recModified(File f) {
        try {
            String n = f.getName();
            if (n.length() >= 19)
                return new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US)
                        .parse(n.substring(0, 19)).getTime();
        } catch (Exception ignored) {}
        return f.lastModified();
    }
    private long recSize(File f) {
        Long pub = publicSizes.get(f.getAbsolutePath());
        if (pub != null && pub > 0) return pub;
        return f.length();
    }
    private int recordingChannelOf(File f) {
        return StorageProtocol.channelOf(f);
    }
    private boolean recordingDesiredFor(int ch) {
        if (ch < 0) return recordingDesired();
        // v0.33: estado real (desejo + sessao viva), nao a
        // preferencia guardada -- parar apaga o "gravando agora".
        return CamRecorder.session(ch).recordDesiredAlive();
    }
    // v0.27: com MP4 fragmentado nao ha mais atraso de 2 a frente.
    // Segmento fechado aparece na hora; o segmento aberto aparece
    // apos o 1o fragmento fechado (~2s) como "gravando agora" e
    // toca ate o ultimo fragmento inteiro.
    private boolean isInProgress(File f) {
        return f != null && f.getName().endsWith(".mp4.part");
    }
    private File inProgressSegment(int channel) {
        CamRecorder.Session sess = CamRecorder.session(channel);
        if (sess.currentPath == null || sess.currentPath.isEmpty()
                || sess.currentFragments < 1) return null;
        File f = new File(sess.currentPath);
        return f.exists() ? f : null;
    }
    // Cache da varredura: devolve o que tem (pode ser null na 1a
    // vez) e dispara atualizacao em fundo; se mudar e a aba
    // Gravacoes estiver aberta, redesenha.
    private List<File> cachedAllRecordings() {
        refreshRecordingsAsync();
        List<File> cache = recCacheAll;
        return cache == null ? null : new ArrayList<File>(cache);
    }
    private void refreshRecordingsAsync() { refreshRecordingsAsync(false); }
    private void refreshRecordingsAsync(boolean force) {
        if (recScanRunning) return;
        // Nao varrer sem parar competindo com a gravacao.
        if (!force && recCacheAll != null
                && System.currentTimeMillis() - recCacheAt < 2000) return;
        recScanRunning = true;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    final List<File> fresh = scanAllRecordings();
                    final List<File> old = recCacheAll;
                    recCacheAll = fresh;
                    recCacheAt = System.currentTimeMillis();
                    final boolean changed = old == null
                            || !recordingsSignature(old)
                                    .equals(recordingsSignature(fresh));
                    if (changed) {
                        handler.post(new Runnable() {
                            @Override public void run() {
                                if (screen == 2) showScreen(2);
                            }
                        });
                    }
                } catch (Exception e) {
                    DiagLog.log("Varredura de gravacoes falhou: " + e);
                } finally {
                    recScanRunning = false;
                }
            }
        }, "nvcat-rec-scan").start();
    }
    private String recordingsSignature(List<File> recs) {
        StringBuilder sb = new StringBuilder();
        for (File f : recs) sb.append(f.getName()).append(';');
        return sb.toString();
    }
    private List<File> listRecordings() {
        List<File> all = cachedAllRecordings();
        List<File> out = new ArrayList<File>();
        if (all != null) out.addAll(all);
        for (int ch = 0; ch < CamRecorder.MAX_CHANNELS; ch++) {
            File live = inProgressSegment(ch);
            if (live != null) out.add(0, live);
        }
        return out;
    }
    private List<File> listRecordings(int channel) {
        List<File> all = cachedAllRecordings();
        List<File> out = new ArrayList<File>();
        File live = inProgressSegment(channel);
        if (live != null) out.add(live);
        if (all != null) {
            for (File f : all)
                if (recordingChannelOf(f) == channel) out.add(f);
        }
        return out;
    }
    // Seletor de camera das Gravacoes: so canais configurados
    // (1 a 10 suportados, nunca os 10 de uma vez). Padrao = primeira
    // configurada; escolha persistida e normalizada se a camera
    // selecionada deixar de existir.
    private int selectedRecordingChannel(List<Integer> channels) {
        if (channels.isEmpty()) return -1;
        int saved = prefs().getInt("rec_channel", -1);
        int selected = channels.contains(saved) ? saved : channels.get(0);
        if (selected != saved)
            prefs().edit().putInt("rec_channel", selected).apply();
        return selected;
    }
    private String recordingSelectorState(int ch) {
        CamRecorder.Session s = CamRecorder.session(ch);
        if (s.recordDesiredAlive()) return "\u25cf gravando";
        if (channelOnline(ch))
            return chRecord(ch) ? "online \u00b7 grava\u00e7\u00e3o ligada"
                    : "online \u00b7 na rede";
        if (!reachable.containsKey(ch)) return "verificando rede\u2026";
        return chRecord(ch) ? "offline \u00b7 grava\u00e7\u00e3o ligada"
                : "offline \u00b7 fora da rede";
    }

    // ---------- apagar gravacoes (v0.23) ----------
    // Identidade de um segmento em qualquer armazenamento: canal +
    // nome (o nome carrega a data/hora do minuto, unico por canal).
    // A copia publica, a da pasta do app e a legada MeuAndroidCam
    // do mesmo segmento sao apagadas juntas, sem sobrar fantasma.
    private String segmentKey(File f) {
        return StorageProtocol.channelOf(f) + "|" + f.getName();
    }
    private List<File> recordingRoots() {
        List<File> roots = new ArrayList<File>();
        for (NvrService.Volume volume : NvrService.recordingVolumes(this)) {
            roots.add(volume.recordingsDir());
            // Legado do projeto antigo / log v0.18: MeuAndroidCam.
            roots.add(new File(volume.base, "MeuAndroidCam"));
        }
        try {
            File ext = android.os.Environment.getExternalStorageDirectory();
            if (ext != null) {
                roots.add(new File(ext, "NV-CAT"));
                roots.add(new File(ext, "MeuAndroidCam"));
            }
        } catch (Exception ignored) {}
        return roots;
    }
    private static class DeleteTargets {
        final List<File> files = new ArrayList<File>();
        final List<PublicStorage.Entry> entries =
                new ArrayList<PublicStorage.Entry>();
    }
    private DeleteTargets collectDeleteTargets(List<File> segments) {
        DeleteTargets t = new DeleteTargets();
        java.util.Set<String> keys = new java.util.HashSet<String>();
        for (File f : segments) keys.add(segmentKey(f));
        java.util.Set<String> seenPaths = new java.util.HashSet<String>();
        for (PublicStorage.Entry e : PublicStorage.querySegments(this)) {
            if (keys.contains(segmentKey(e.file()))) {
                t.entries.add(e);
                seenPaths.add(e.displayPath());
            }
        }
        for (File root : recordingRoots()) {
            for (File f : StorageProtocol.scanSegments(root)) {
                if (!keys.contains(segmentKey(f))) continue;
                String key;
                try { key = f.getCanonicalPath(); }
                catch (Exception ex) { key = f.getAbsolutePath(); }
                // Arquivo da pasta publica ja entra pela entrada
                // MediaStore (apagar pelo caminho cru falha no
                // armazenamento com escopo).
                if (seenPaths.contains(f.getAbsolutePath())) continue;
                if (seenPaths.add(key)) t.files.add(f);
            }
        }
        return t;
    }
    private void showDeleteDialog(String title, String message,
                                  String confirmLabel,
                                  final Runnable onConfirm) {
        final android.app.Dialog dialog = new android.app.Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = cardBox(card());
        box.setPadding(dp(22), dp(20), dp(22), dp(20));
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_trash);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        icon.setBackground(rounded(isDark() ? softPink()
                : Color.rgb(252, 232, 230), 999));
        icon.setPadding(dp(9), dp(9), dp(9), dp(9));
        titleRow.addView(icon, new LinearLayout.LayoutParams(dp(46), dp(46)));
        TextView t = text(title, 19, fg(), true);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tp.leftMargin = dp(12);
        titleRow.addView(t, tp);
        box.addView(titleRow);
        box.addView(text(message, 15, muted(), false), matchWrap(14));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button cancel = oneLine(pillButton("Cancelar", softBlue(), fg()), 15);
        cancel.setTag("dialog_cancel");
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { dialog.dismiss(); }
        });
        Button confirm = oneLine(pillButton(confirmLabel, accent(), Color.WHITE), 15);
        confirm.setTag("dialog_confirm");
        setBtnIcon(confirm, R.drawable.ic_trash, Color.WHITE);
        confirm.setContentDescription(confirmLabel);
        confirm.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dialog.dismiss();
                onConfirm.run();
            }
        });
        row.addView(cancel, new LinearLayout.LayoutParams(
                0, dp(52), 1f));
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, dp(52), 1f);
        cp.leftMargin = dp(10);
        row.addView(confirm, cp);
        box.addView(row, matchWrap(18));
        dialog.setContentView(box);
        try {
            Window w = dialog.getWindow();
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(
                    Color.TRANSPARENT));
            int width = Math.min(getResources().getDisplayMetrics().widthPixels
                    - (isTv() ? dp(screenWidthDp() * 10 / 100) : dp(40)),
                    dp(isTv() ? 680 : 520));
            w.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        } catch (Exception ignored) {}
        dialog.show();
        if (isTv()) {
            // Inicial seguro no controle: Cancelar, nao Apagar.
            cancel.post(new Runnable() {
                @Override public void run() { cancel.requestFocus(); }
            });
        }
    }
    private void confirmDeleteRecording(final File f, final int channel) {
        if (isInProgress(f)) {
            toast("Este segmento ainda está gravando e não pode ser apagado.");
            return;
        }
        String when = new SimpleDateFormat("dd/MM/yyyy 'as' HH:mm:ss",
                Locale.US).format(new Date(recModified(f)));
        showDeleteDialog("Apagar esta grava\u00e7\u00e3o?",
                chName(channel) + " \u00b7 canal " + (channel + 1) + "\n"
                        + when + " \u00b7 "
                        + NvrService.formatBytes(recSize(f)) + "\n"
                        + f.getName() + "\n\n"
                        + "Apaga de todos os armazenamentos (pasta "
                        + "p\u00fablica Download/Gravações NV-CAT, pasta do app e "
                        + "legado). Depois de confirmar, d\u00e1 pra "
                        + "desfazer por alguns segundos.",
                "Apagar",
                new Runnable() {
                    @Override public void run() {
                        List<File> one = new ArrayList<File>();
                        one.add(f);
                        scheduleDelete(one, "1 grava\u00e7\u00e3o apagada.");
                    }
                });
    }
    private void confirmDeleteRecordings(List<File> filteredIn,
                                         final int channel,
                                         String selectedDay) {
        // O segmento "gravando agora" nunca entra no lote.
        final List<File> filtered = new ArrayList<File>();
        for (File f : filteredIn) if (!isInProgress(f)) filtered.add(f);
        if (filtered.isEmpty()) {
            toast("Só há o segmento gravando agora; ele não pode ser apagado.");
            return;
        }
        long total = 0;
        for (File f : filtered) total += recSize(f);
        String scope = selectedDay.isEmpty()
                ? "de todos os dias"
                : "do dia " + selectedDay;
        showDeleteDialog("Apagar grava\u00e7\u00f5es?",
                filtered.size() + " grava\u00e7\u00e3o(\u00f5es) de "
                        + chName(channel) + " (canal " + (channel + 1)
                        + "), " + scope + ", total "
                        + NvrService.formatBytes(total) + ".\n\n"
                        + "Apaga de todos os armazenamentos (pasta "
                        + "p\u00fablica Download/Gravações NV-CAT, pasta do app e "
                        + "legado) e n\u00e3o tem volta depois do prazo "
                        + "de desfazer. O segmento gravando agora "
                        + "n\u00e3o entra.",
                "Apagar " + filtered.size(),
                new Runnable() {
                    @Override public void run() {
                        scheduleDelete(new ArrayList<File>(filtered),
                                filtered.size()
                                        + " grava\u00e7\u00f5es apagadas.");
                    }
                });
    }
    private void scheduleDelete(List<File> segmentsIn, String label) {
        List<File> segments = new ArrayList<File>();
        for (File f : segmentsIn) if (!isInProgress(f)) segments.add(f);
        if (segments.isEmpty()) return;
        if (recCacheAll != null) {
            java.util.Set<String> keys = new java.util.HashSet<String>();
            for (File f : segments) keys.add(segmentKey(f));
            List<File> kept = new ArrayList<File>();
            for (File f : recCacheAll)
                if (!keys.contains(segmentKey(f))) kept.add(f);
            recCacheAll = kept;
        }
        // Uma exclusao pendente por vez: a anterior e executada
        // antes de agendar a nova (nada fica preso no limbo).
        if (pendingDeleteRun != null) executePendingDelete(false);
        pendingDeleteSegments = segments;
        pendingDeleteLabel = label;
        pendingDeleteKeys.clear();
        for (File f : segments) pendingDeleteKeys.add(segmentKey(f));
        DiagLog.log("Gravacoes: exclusao agendada (" + segments.size()
                + " segmento(s)), desfazer por 8s.");
        pendingDeleteRun = new Runnable() {
            @Override public void run() { executePendingDelete(true); }
        };
        handler.postDelayed(pendingDeleteRun, 8000);
        if (screen == 2) showScreen(2);
    }
    private void undoDelete() {
        if (pendingDeleteRun != null) handler.removeCallbacks(pendingDeleteRun);
        pendingDeleteRun = null;
        pendingDeleteSegments = null;
        pendingDeleteKeys.clear();
        pendingDeleteLabel = "";
        recCacheAll = null;
        refreshRecordingsAsync(true);
        DiagLog.log("Gravacoes: exclusao desfeita pelo usuario.");
        toast("Exclus\u00e3o desfeita. Nada foi apagado.");
        if (screen == 2) showScreen(2);
    }
    private void executePendingDelete(boolean announce) {
        if (pendingDeleteRun != null) handler.removeCallbacks(pendingDeleteRun);
        pendingDeleteRun = null;
        List<File> segments = pendingDeleteSegments;
        pendingDeleteSegments = null;
        pendingDeleteKeys.clear();
        pendingDeleteLabel = "";
        if (segments == null || segments.isEmpty()) return;
        DeleteTargets t = collectDeleteTargets(segments);
        int deleted = 0, failed = 0;
        for (PublicStorage.Entry e : t.entries) {
            if (PublicStorage.delete(this, e)) {
                deleted++;
                DiagLog.log("Gravacoes: apagado (publico) " + e.displayPath());
            } else {
                failed++;
                DiagLog.log("Gravacoes: FALHOU apagar (publico) "
                        + e.displayPath());
            }
        }
        for (File f : t.files) {
            boolean ok = false;
            try { ok = f.delete(); } catch (Exception ignored) {}
            if (!ok && (f.getAbsolutePath().startsWith(PublicStorage.ROOT_PATH)
                    || f.getAbsolutePath().startsWith(PublicStorage.OLD_ROOT_PATH)))
                ok = PublicStorage.deleteByPath(this, f.getAbsolutePath());
            if (ok || !f.exists()) {
                deleted++;
                DiagLog.log("Gravacoes: apagado " + f.getAbsolutePath());
            } else {
                failed++;
                DiagLog.log("Gravacoes: FALHOU apagar " + f.getAbsolutePath());
            }
        }
        refreshRecordingsAsync(true);
        DiagLog.log("Gravacoes: exclusao concluida, " + deleted
                + " copia(s) apagada(s), " + failed + " falha(s).");
        if (announce) {
            toast(failed == 0
                    ? segments.size() + " grava\u00e7\u00e3o(\u00f5es) apagada(s)."
                    : "Apaguei " + deleted + " c\u00f3pia(s); " + failed
                            + " falharam (veja o Diagn\u00f3stico).");
        }
        if (screen == 2) showScreen(2);
    }

    private void buildRecordings(LinearLayout content) {
        header(content, "Gravações", "Escolha a câmera · segmentos de 1 min · aparecem na hora");
        if (pendingDeleteRun != null) {
            LinearLayout undoBox = cardBox(softPeach());
            content.addView(undoBox, matchWrap(14));
            LinearLayout undoRow = new LinearLayout(this);
            undoRow.setOrientation(LinearLayout.HORIZONTAL);
            undoRow.setGravity(Gravity.CENTER_VERTICAL);
            TextView undoText = text(pendingDeleteLabel, 15, fg(), true);
            undoRow.addView(undoText, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            Button undo = oneLine(pillButton("Desfazer", Color.BLACK,
                    Color.WHITE), 15);
            undo.setContentDescription("Desfazer exclusão das gravações");
            undo.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { undoDelete(); }
            });
            undoRow.addView(undo, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)));
            undoBox.addView(undoRow);
        }
        probeReachability(false);
        final List<Integer> channels = configuredChannels();
        final int selectedChannel = selectedRecordingChannel(channels);
        // Seletor de camera: somente as configuradas/conectadas,
        // nome + canal + estado online/gravando. Calendario, linha
        // do tempo, lista e player abaixo seguem esta escolha.
        LinearLayout selectorCard = cardBox(card());
        content.addView(selectorCard, matchWrap(16));
        selectorCard.addView(iconTitle(R.drawable.ic_camera, "Câmera das gravações"));
        if (channels.isEmpty()) {
            selectorCard.addView(text("Nenhuma câmera configurada ainda. "
                    + "Adicione uma câmera para ver as gravações dela aqui; "
                    + "o seletor mostra só as câmeras configuradas, "
                    + "não os 10 canais de uma vez.", 14, muted(), false),
                    matchWrap(8));
            Button addCam = oneLine(pillButton("+ Adicionar câmera",
                    Color.BLACK, Color.WHITE), 15);
            addCam.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    for (int i = 0; i < CamRecorder.MAX_CHANNELS; i++) {
                        if (!chConfigured(i)) { editChannel = i; showScreen(4); return; }
                    }
                    toast("Limite de canais atingido.");
                }
            });
            LinearLayout.LayoutParams acp = matchWrap(12);
            acp.height = dp(52);
            selectorCard.addView(addCam, acp);
            return;
        }
        selectorCard.addView(text(channels.size() == 1
                ? "1 câmera configurada"
                : channels.size() + " câmeras configuradas"
                        + " · toque para trocar a câmera das gravações",
                13, muted(), false), matchWrap(6));
        LinearLayout selectorRow = new LinearLayout(this);
        selectorRow.setOrientation(LinearLayout.HORIZONTAL);
        selectorRow.setGravity(Gravity.CENTER_VERTICAL);
        selectorRow.setPadding(0, dp(10), 0, dp(2));
        for (final int ch : channels) {
            boolean selected = ch == selectedChannel;
            CamRecorder.Session s = CamRecorder.session(ch);
            boolean recording = s.recordDesiredAlive();
            int bgColor = selected ? Color.BLACK
                    : (recording ? softPink() : softBlue());
            int txColor = selected ? Color.WHITE : fg();
            Button option = pillButton(chName(ch) + " · canal " + (ch + 1)
                    + "\n" + recordingSelectorState(ch), bgColor, txColor);
            option.setTextSize(14 * tvTextScale());
            option.setMinWidth(dp(150));
            option.setMaxWidth(dp(isTv() ? 340 : 280));
            option.setMaxLines(2);
            option.setEllipsize(TextUtils.TruncateAt.END);
            option.setPadding(dp(18), dp(8), dp(18), dp(8));
            option.setTag("rec_cam_" + ch);
            option.setContentDescription("Gravações de " + chName(ch)
                    + ", canal " + (ch + 1) + ", " + recordingSelectorState(ch)
                    + (selected ? ", selecionada" : ""));
            option.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (ch == selectedChannel) return;
                    prefs().edit().putInt("rec_channel", ch)
                            .putString("rec_day", "").apply();
                    DiagLog.log("Gravacoes: camera selecionada canal "
                            + (ch + 1) + " (" + chName(ch) + ")");
                    showScreen(2);
                }
            });
            LinearLayout.LayoutParams op = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(62));
            if (selectorRow.getChildCount() > 0) op.leftMargin = dp(8);
            selectorRow.addView(option, op);
        }
        android.widget.HorizontalScrollView selectorScroll =
                new android.widget.HorizontalScrollView(this);
        selectorScroll.setHorizontalScrollBarEnabled(false);
        selectorScroll.addView(selectorRow);
        selectorCard.addView(selectorScroll);
        // Resumo compacto apenas: escolher/abrir/copiar/migrar
        // armazenamento mora em Ajustes (v0.24). Tocar aqui leva la.
        LinearLayout storageCard = cardBox(softBlue());
        content.addView(storageCard, matchWrap(16));
        storageCard.addView(iconTitle(R.drawable.ic_floppy, "Onde grava"));
        storageCard.addView(text(NvrService.storageLabel(this)
                + " · livre: " + storageFreeLabel(), 14, muted(), false));
        storageCard.addView(text(NvrService.publicMode(this)
                ? PublicStorage.ROOT_PATH
                : recordingsRoot().getAbsolutePath(), 12, muted(), false));
        storageCard.addView(text("Mostrando " + chName(selectedChannel)
                + " (canal " + (selectedChannel + 1)
                + "), de todos os armazenamentos. "
                + "Toque para ajustar o armazenamento.",
                13, muted(), false));
        storageCard.setFocusable(true);
        storageCard.setFocusableInTouchMode(false);
        storageCard.setTag("rec_storage");
        tvCardFocus(storageCard, softBlue(), 26, 1.03f);
        storageCard.setContentDescription("Onde grava: "
                + NvrService.storageLabel(this)
                + ". Toque para ajustar o armazenamento.");
        storageCard.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showScreen(3); }
        });
        List<File> recs = listRecordings(selectedChannel);
        if (recCacheAll == null) {
            // 1a varredura em fundo: a aba abre na hora, sem travar
            // o toque; quando terminar, redesenha sozinha.
            LinearLayout loading = cardBox(card());
            content.addView(loading, matchWrap(16));
            loading.addView(text("Carregando gravações…", 15, fg(), true));
            loading.addView(text("Procurando segmentos de "
                    + chName(selectedChannel) + " nos armazenamentos.",
                    13, muted(), false));
            handler.postDelayed(new Runnable() {
                @Override public void run() {
                    if (screen == 2 && recCacheAll == null) showScreen(2);
                }
            }, 3000);
            return;
        }
        // Auto-atualizacao enquanto grava: confere a cada 2,5s se o
        // conjunto mudou (segmento novo/fechado/"gravando agora") e
        // so redesenha quando muda -- sem resetar a rolagem a toa.
        if (recordingDesiredFor(selectedChannel)) {
            final int token = ++recRefreshToken;
            final String sig = recordingsSignature(recs);
            handler.postDelayed(new Runnable() {
                @Override public void run() {
                    if (screen != 2 || token != recRefreshToken) return;
                    refreshRecordingsAsync();
                    String now = recordingsSignature(
                            listRecordings(selectedChannel));
                    if (!now.equals(sig)) { showScreen(2); return; }
                    handler.postDelayed(this, 2500);
                }
            }, 2500);
        }
        // Calendário simples: dias com gravação como chips (padrão Yoosee),
        // somente da camera selecionada.
        SimpleDateFormat dayFmt = new SimpleDateFormat("dd/MM", Locale.US);
        List<String> days = new ArrayList<String>();
        for (File f : recs) {
            String d = dayFmt.format(new Date(recModified(f)));
            if (!days.contains(d)) days.add(d);
        }
        String savedDay = prefs().getString("rec_day", "");
        if (!savedDay.isEmpty() && !days.contains(savedDay)) {
            savedDay = "";
            prefs().edit().putString("rec_day", "").apply();
        }
        final String selectedDay = savedDay;
        LinearLayout daysBox = cardBox(card());
        content.addView(daysBox, matchWrap(16));
        daysBox.addView(iconTitle(R.drawable.ic_calendar, "Dias com gravação"));
        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setGravity(Gravity.CENTER_VERTICAL);
        chips.setPadding(0, dp(10), 0, dp(2));
        Button all = oneLine(pillButton("Todos", selectedDay.isEmpty() ? Color.BLACK : softBlue(),
                selectedDay.isEmpty() ? Color.WHITE : fg()), 14);
        all.setPadding(dp(20), dp(8), dp(20), dp(8));
        all.setTag("rec_day_all");
        all.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                prefs().edit().putString("rec_day", "").apply();
                showScreen(2);
            }
        });
        chips.addView(all);
        for (final String d : days) {
            Button chip = oneLine(pillButton(d, d.equals(selectedDay) ? Color.BLACK : softBlue(),
                    d.equals(selectedDay) ? Color.WHITE : fg()), 14);
            chip.setPadding(dp(16), dp(8), dp(16), dp(8));
            chip.setTag("rec_day_" + d);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    prefs().edit().putString("rec_day", d).apply();
                    showScreen(2);
                }
            });
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            p.leftMargin = dp(8);
            chips.addView(chip, p);
        }
        if (days.isEmpty()) {
            TextView none = text("Nenhum dia ainda.", 14, muted(), false);
            none.setSingleLine(true);
            LinearLayout.LayoutParams np2 = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            np2.leftMargin = dp(14);
            chips.addView(none, np2);
        }
        android.widget.HorizontalScrollView chipsScroll =
                new android.widget.HorizontalScrollView(this);
        chipsScroll.setHorizontalScrollBarEnabled(false);
        chipsScroll.addView(chips);
        daysBox.addView(chipsScroll);
        // v0.28: linha do tempo navegavel estilo Yoosee. Faixas
        // coloridas = gravado, vazio = buraco, ponta vermelha =
        // gravando agora. Arrastar/toque anda pelo relogio, soltar
        // abre a reproducao naquele horario; pinca ou +/- zoom
        // 24h -> 6h -> 1h -> 10min.
        buildTimeline(daysBox, recs, selectedDay, selectedChannel);

        if (recs.isEmpty()) {
            LinearLayout empty = cardBox(card());
            content.addView(empty, matchWrap(16));
            empty.addView(text("Nenhuma gravação de " + chName(selectedChannel)
                    + " (canal " + (selectedChannel + 1) + ") ainda.",
                    16, fg(), true));
            empty.addView(text(recordingDesiredFor(selectedChannel)
                    ? "Gravando: o segmento atual aparece aqui em poucos "
                      + "segundos, assim que o primeiro fragmento fechar."
                    : "Ligue a gravação na tela Home. Os segmentos "
                      + "aparecem aqui na hora, sem esperar fechar.",
                    14, muted(), false));
            return;
        }
        SimpleDateFormat fmt = new SimpleDateFormat("dd/MM HH:mm", Locale.US);
        final List<File> filtered = new ArrayList<File>();
        for (File f : recs) {
            String d = dayFmt.format(new Date(recModified(f)));
            if (!selectedDay.isEmpty() && !selectedDay.equals(d)) continue;
            filtered.add(f);
        }
        // Cabecalho da lista + apagar em lote do filtro atual
        // (camera selecionada + dia selecionado ou Todos).
        LinearLayout listHead = new LinearLayout(this);
        listHead.setOrientation(LinearLayout.HORIZONTAL);
        listHead.setGravity(Gravity.CENTER_VERTICAL);
        TextView savedTitle = text("Gravações salvas (" + filtered.size() + ")",
                15, muted(), true);
        listHead.addView(savedTitle, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (!filtered.isEmpty()) {
            Button deleteAll = oneLine(pillButton("Apagar gravações",
                    isDark() ? softPink() : Color.rgb(252, 232, 230),
                    Color.rgb(211, 47, 47)), 14);
            setBtnIcon(deleteAll, R.drawable.ic_trash, Color.rgb(211, 47, 47));
            deleteAll.setTag("rec_delete_all");
            deleteAll.setContentDescription("Apagar gravações de "
                    + chName(selectedChannel)
                    + (selectedDay.isEmpty() ? ", todos os dias"
                            : ", dia " + selectedDay));
            deleteAll.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    confirmDeleteRecordings(filtered, selectedChannel,
                            selectedDay);
                }
            });
            listHead.addView(deleteAll, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(46)));
        }
        content.addView(listHead, matchWrap(16));
        if (filtered.isEmpty()) {
            LinearLayout emptyDay = cardBox(card());
            content.addView(emptyDay, matchWrap(10));
            emptyDay.addView(text("Nenhuma gravação neste filtro.",
                    15, fg(), true));
        }
        int shown = 0;
        for (final File f : filtered) {
            if (++shown > 60) break;
            LinearLayout box = cardBox(card());
            content.addView(box, matchWrap(10));
            LinearLayout cardRow = new LinearLayout(this);
            cardRow.setOrientation(LinearLayout.HORIZONTAL);
            cardRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout cardText = new LinearLayout(this);
            cardText.setOrientation(LinearLayout.VERTICAL);
            TextView recTitle = text(chName(selectedChannel) + " · canal "
                    + (selectedChannel + 1), 16, fg(), true);
            android.graphics.drawable.Drawable playD = getDrawable(R.drawable.ic_play);
            if (playD != null) { playD = playD.mutate(); playD.setTint(fg()); playD.setBounds(0,0,dp(18),dp(18)); recTitle.setCompoundDrawables(playD,null,null,null); recTitle.setCompoundDrawablePadding(dp(8)); }
            cardText.addView(recTitle);
            boolean liveSeg = isInProgress(f);
            cardText.addView(text(fmt.format(new Date(recModified(f))) + " · "
                    + NvrService.formatBytes(recSize(f)) + " · "
                    + NvrService.volumeLabelForPath(this, f.getAbsolutePath()),
                    13, muted(), false));
            if (liveSeg) {
                TextView liveLabel = text("\u25cf gravando agora · toca até "
                        + "o último fragmento fechado", 13,
                        Color.rgb(211, 47, 47), true);
                cardText.addView(liveLabel);
            }
            TextView fileName = text(f.getName(), 12, muted(), false);
            fileName.setTypeface(Typeface.MONOSPACE);
            fileName.setSingleLine(true);
            fileName.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            cardText.addView(fileName);
            cardRow.addView(cardText, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            // Lixeira da referencia: circulo rosa pastel, icone
            // vermelho, a direita do card. Toque nela nao reproduz.
            Button trash = pillButton("", isDark() ? softPink()
                    : Color.rgb(252, 232, 230), Color.rgb(211, 47, 47));
            setBtnIconCenter(trash, R.drawable.ic_trash,
                    Color.rgb(211, 47, 47));
            trash.setPadding(0, 0, 0, 0);
            trash.setTag("rec_trash_" + f.getName());
            trash.setContentDescription("Apagar gravação de "
                    + chName(selectedChannel) + " de "
                    + fmt.format(new Date(recModified(f))));
            trash.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    buzz();
                    confirmDeleteRecording(f, selectedChannel);
                }
            });
            if (!liveSeg) {
                LinearLayout.LayoutParams trashParams =
                        new LinearLayout.LayoutParams(dp(50), dp(50));
                trashParams.leftMargin = dp(12);
                cardRow.addView(trash, trashParams);
            }
            box.addView(cardRow);
            box.setFocusable(true);
            box.setFocusableInTouchMode(false);
            box.setTag("rec_" + f.getName());
            box.setContentDescription("Gravação de "
                    + chName(selectedChannel) + " de "
                    + fmt.format(new Date(recModified(f))));
            tvCardFocus(box, card(), 26, 1.03f);
            box.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    playbackFullscreen = false;
                    playbackPath = f.getAbsolutePath();
                    playbackStartOffsetMs = 0;
                    // Player filtrado pela camera selecionada: anterior/
                    // proximo/auto-avanco so entre segmentos dela.
                    playbackList.clear();
                    playbackList.addAll(listRecordings(selectedChannel));
                    Collections.reverse(playbackList);
                    playbackIndex = -1;
                    for (int i = 0; i < playbackList.size(); i++)
                        if (playbackList.get(i).getAbsolutePath()
                                .equals(f.getAbsolutePath()))
                            playbackIndex = i;
                    showScreen(6);
                }
            });
        }
    }

    private long dayStartOf(long ms) {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.setTimeInMillis(ms);
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0);
        cal.set(java.util.Calendar.MINUTE, 0);
        cal.set(java.util.Calendar.SECOND, 0);
        cal.set(java.util.Calendar.MILLISECOND, 0);
        return cal.getTimeInMillis();
    }

    // Linha do tempo do dia (v0.28): monta faixas a partir dos
    // segmentos da camera selecionada naquele dia. Segmento dura
    // ~63s; buraco maior que 15s entre vizinhos continua buraco.
    private void buildTimeline(LinearLayout daysBox, List<File> recs,
                               String selectedDay, final int channel) {
        SimpleDateFormat dayFmt = new SimpleDateFormat("dd/MM", Locale.US);
        long dayStart = dayStartOf(System.currentTimeMillis());
        boolean foundDay = false;
        for (File f : recs) {
            if (!selectedDay.isEmpty()
                    && selectedDay.equals(dayFmt.format(new Date(recModified(f))))) {
                dayStart = dayStartOf(recModified(f));
                foundDay = true;
                break;
            }
        }
        if (!foundDay && selectedDay.isEmpty() && !recs.isEmpty())
            dayStart = dayStartOf(recModified(recs.get(0)));
        final long tlDay = dayStart;
        final List<File> dayRecs = new ArrayList<File>();
        for (File f : recs)
            if (dayStartOf(recModified(f)) == tlDay) dayRecs.add(f);
        Collections.sort(dayRecs, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return Long.compare(recModified(a), recModified(b));
            }
        });
        int n = dayRecs.size();
        final long[] starts = new long[n];
        final long[] ends = new long[n];
        boolean[] live = new boolean[n];
        long now = System.currentTimeMillis();
        for (int i = 0; i < n; i++) {
            starts[i] = recModified(dayRecs.get(i));
            live[i] = isInProgress(dayRecs.get(i));
            ends[i] = live[i] ? Math.max(now, starts[i] + 2000)
                    : starts[i] + 63000;
        }
        List<TimelineMath.Band> bands =
                TimelineMath.merge(starts, ends, live, 15000);
        if (tlDayStart != tlDay) {
            tlDayStart = tlDay;
            tlWindowDur = TimelineMath.ZOOM_LEVELS[0];
            tlWindowStart = tlDay;
            tlPlayhead = n > 0 ? starts[n - 1] : tlDay;
        }
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        String dayLabel = new SimpleDateFormat("dd/MM", Locale.US)
                .format(new Date(tlDay));
        TextView title = text("Linha do tempo · " + dayLabel, 14, muted(), true);
        head.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tlPlayheadLabel = text(clockLabel(tlPlayhead), 15, fg(), true);
        head.addView(tlPlayheadLabel);
        daysBox.addView(head, matchWrap(14));
        timelineWidget = new TimelineView(this);
        timelineWidget.setTag("timeline_rec");
        timelineWidget.setTvSelector(isTv());
        timelineWidget.setColors(
                isDark() ? Color.rgb(36, 50, 76) : Color.rgb(226, 238, 250),
                isDark() ? Color.rgb(96, 165, 250) : Color.rgb(37, 99, 235),
                Color.rgb(211, 47, 47), muted(), fg());
        timelineWidget.setData(tlDay, bands, tlWindowStart, tlWindowDur,
                tlPlayhead);
        timelineWidget.setContentDescription("Linha do tempo de "
                + chName(channel) + " em " + dayLabel
                + ". Arraste para navegar pelo relógio e solte para reproduzir.");
        final TimelineView widget = timelineWidget;
        widget.setListener(new TimelineView.Listener() {
            @Override public void onScrub(long timeMs) {
                tlPlayhead = timeMs;
                if (tlPlayheadLabel != null)
                    tlPlayheadLabel.setText(clockLabel(timeMs));
            }
            @Override public void onOpen(long timeMs) {
                playbackFullscreen = false;
                openPlaybackAt(timeMs, dayRecs, starts, ends, channel);
            }
            @Override public void onWindowChanged(long ws, long wd) {
                tlWindowStart = ws;
                tlWindowDur = wd;
                if (tlZoomLabel != null)
                    tlZoomLabel.setText(TimelineMath.zoomLabel(wd));
            }
        });
        daysBox.addView(widget, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(86)));
        LinearLayout zoomRow = new LinearLayout(this);
        zoomRow.setOrientation(LinearLayout.HORIZONTAL);
        zoomRow.setGravity(Gravity.CENTER_VERTICAL);
        Button zoomOut = oneLine(pillButton("−", softBlue(), fg()), 16);
        zoomOut.setTag("rec_zoom_out");
        zoomOut.setContentDescription("Afastar a linha do tempo");
        zoomOut.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { widget.zoomStep(-1); }
        });
        tlZoomLabel = text(TimelineMath.zoomLabel(tlWindowDur), 14, fg(), true);
        tlZoomLabel.setGravity(Gravity.CENTER);
        Button zoomIn = oneLine(pillButton("+", softBlue(), fg()), 16);
        zoomIn.setTag("rec_zoom_in");
        zoomIn.setContentDescription("Aproximar a linha do tempo");
        zoomIn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { widget.zoomStep(1); }
        });
        zoomRow.addView(zoomOut, new LinearLayout.LayoutParams(dp(56), dp(44)));
        zoomRow.addView(tlZoomLabel, new LinearLayout.LayoutParams(
                dp(64), ViewGroup.LayoutParams.WRAP_CONTENT));
        zoomRow.addView(zoomIn, new LinearLayout.LayoutParams(dp(56), dp(44)));
        if (tlDay == dayStartOf(now) && recordingDesiredFor(channel)) {
            Button nowBtn = oneLine(pillButton("● Agora", softPink(),
                    Color.rgb(211, 47, 47)), 14);
            nowBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { widget.goToNow(); }
            });
            LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
            np.leftMargin = dp(10);
            zoomRow.addView(nowBtn, np);
        }
        daysBox.addView(zoomRow, matchWrap(4));
        // Dica em linha propria: na mesma linha do zoom/Agora ela
        // espremia na vertical na borda direita (foto 13/12).
        TextView hint = text(isTv()
                ? "Setas deslizam pelo relógio · segure acelera · OK assiste · VOL +/- zoom da linha do tempo"
                : "Arraste pelo relógio · solte para assistir · pinça dá zoom",
                12, muted(), false);
        daysBox.addView(hint, matchWrap(2));
    }

    private String clockLabel(long ms) {
        return new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date(ms));
    }

    // Toque na linha do tempo: abre o segmento daquele horario ja
    // no segundo certo; buraco pula para a proxima gravacao.
    private void openPlaybackAt(long timeMs, List<File> dayRecs,
                                long[] starts, long[] ends, int channel) {
        if (dayRecs.isEmpty()) {
            toast("Nenhuma gravação neste dia ainda.");
            return;
        }
        int idx = TimelineMath.snapToSegment(timeMs, starts, ends);
        if (idx < 0) return;
        File target = dayRecs.get(idx);
        long offset = Math.max(0, Math.min(62000, timeMs - starts[idx]));
        if (TimelineMath.inGap(timeMs, starts, ends)) {
            offset = 0;
            toast("Sem gravação às " + clockLabel(timeMs)
                    + "; pulando para " + clockLabel(starts[idx]) + ".");
            DiagLog.log("Timeline: buraco as " + clockLabel(timeMs)
                    + ", pulando para " + target.getName());
        } else {
            DiagLog.log("Timeline: abrir " + target.getName() + " em +"
                    + (offset / 1000) + "s (" + clockLabel(timeMs) + ")");
        }
        playbackPath = target.getAbsolutePath();
        playbackStartOffsetMs = offset;
        playbackList.clear();
        playbackList.addAll(listRecordings(channel));
        Collections.reverse(playbackList);
        playbackIndex = -1;
        for (int i = 0; i < playbackList.size(); i++)
            if (playbackList.get(i).getAbsolutePath()
                    .equals(target.getAbsolutePath()))
                playbackIndex = i;
        showScreen(6);
    }


    // Segmentos de um canal num dia, em ordem cronologica.
    private List<File> dayRecordings(int channel, long dayStart) {
        List<File> out = new ArrayList<File>();
        if (channel < 0) return out;
        for (File f : listRecordings(channel))
            if (dayStartOf(recModified(f)) == dayStart) out.add(f);
        Collections.sort(out, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return Long.compare(recModified(a), recModified(b));
            }
        });
        return out;
    }
    private long[] recStarts(List<File> recs) {
        long[] starts = new long[recs.size()];
        for (int i = 0; i < recs.size(); i++) starts[i] = recModified(recs.get(i));
        return starts;
    }
    private long[] recEnds(List<File> recs, long[] starts) {
        long[] ends = new long[recs.size()];
        long now = System.currentTimeMillis();
        for (int i = 0; i < recs.size(); i++)
            ends[i] = isInProgress(recs.get(i))
                    ? Math.max(now, starts[i] + 2000)
                    : starts[i] + 63000;
        return ends;
    }
    private List<TimelineMath.Band> bandsFor(List<File> recs) {
        long[] starts = recStarts(recs);
        long[] ends = recEnds(recs, starts);
        boolean[] live = new boolean[recs.size()];
        for (int i = 0; i < recs.size(); i++) live[i] = isInProgress(recs.get(i));
        return TimelineMath.merge(starts, ends, live, 15000);
    }

    // Soltar na linha do tempo da reproducao: mesmo segmento busca
    // dentro dele; outro horario troca de segmento (buraco pula
    // para a proxima gravacao, com aviso do openPlaybackAt).
    private void seekPlaybackToClock(long timeMs, File current,
                                     int channel, long dayStart) {
        List<File> dayRecs = dayRecordings(channel, dayStart);
        if (dayRecs.isEmpty()) {
            toast("Nenhuma gravação neste dia ainda.");
            return;
        }
        long[] starts = recStarts(dayRecs);
        long[] ends = recEnds(dayRecs, starts);
        int idx = TimelineMath.snapToSegment(timeMs, starts, ends);
        if (idx < 0) return;
        File target = dayRecs.get(idx);
        boolean gap = TimelineMath.inGap(timeMs, starts, ends);
        if (!gap && target.getAbsolutePath()
                .equals(current.getAbsolutePath())) {
            long offset = Math.max(0, Math.min(62000, timeMs - starts[idx]));
            if (segmentPlayer != null) segmentPlayer.seekToMs(offset);
            else playbackStartOffsetMs = offset;
            DiagLog.log("Playback timeline: busca " + clockLabel(timeMs)
                    + " (+" + (offset / 1000) + "s no segmento).");
            return;
        }
        openPlaybackAt(timeMs, dayRecs, starts, ends, channel);
    }

    // Icone breve sobre o video ao pausar/reproduzir (sem botao
    // permanente de play).
    private void flashPlaybackIcon(int res) {
        if (pbOverlayIcon == null) return;
        pbOverlayIcon.setImageResource(res);
        pbOverlayIcon.setColorFilter(Color.WHITE);
        pbOverlayIcon.setVisibility(View.VISIBLE);
        pbOverlayIcon.setAlpha(1f);
        if (pbOverlayHide != null) handler.removeCallbacks(pbOverlayHide);
        final ImageView icon = pbOverlayIcon;
        pbOverlayHide = new Runnable() {
            @Override public void run() {
                icon.animate().alpha(0f).setDuration(250).withEndAction(
                        new Runnable() {
                            @Override public void run() {
                                icon.setVisibility(View.GONE);
                            }
                        }).start();
            }
        };
        handler.postDelayed(pbOverlayHide, 700);
    }

    // Tela cheia da reproducao: paisagem imersiva com timeline e
    // velocidade sobre o video; sair (botao ou Back) volta para a
    // reproducao vertical na mesma posicao e velocidade.
    private void togglePlaybackFullscreen() {
        if (screen != 6) return;
        if (segmentPlayer != null) {
            playbackStartOffsetMs = Math.max(0, segmentPlayer.positionMs());
            playbackResumePaused = segmentPlayer.isPaused();
        }
        playbackFullscreen = !playbackFullscreen;
        if (playbackFullscreen) pbPanelVisible = true;
        DiagLog.log("Playback tela cheia " + (playbackFullscreen
                ? "ligada" : "desligada") + " em +"
                + (playbackStartOffsetMs / 1000) + "s, velocidade "
                + playbackSpeed + "x.");
        if (isTv()) { showScreen(6); return; }
        setRequestedOrientation(playbackFullscreen
                ? ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        playbackPendingRebuild = true;
        // Se a rotacao nao gerar onConfigurationChanged (ja estava
        // na orientacao), reconstrói mesmo assim.
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                if (screen == 6 && playbackPendingRebuild) {
                    playbackPendingRebuild = false;
                    showScreen(6);
                }
            }
        }, 1000);
    }


    private byte[] readSegmentBytesForClip(File f) throws Exception {
        if (f != null && f.canRead()) return Fmp4.readAll(f);
        PublicStorage.Entry e = PublicStorage.findByPath(this,
                f == null ? "" : f.getAbsolutePath());
        if (e != null) {
            InputStream in = getContentResolver().openInputStream(e.uri);
            if (in == null) return null;
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                return out.toByteArray();
            } finally { in.close(); }
        }
        return null;
    }

    // Exporta o trecho [inicio, fim] do relogio como MP4
    // independente em canal/dia/exportacoes. Extrai as amostras
    // dos segmentos (fragmentado ou antigo) alinhando o comeco no
    // quadro-chave anterior ao marcador; nao interfere na
    // gravacao geral nem na posicao da reproducao.
    private void exportClipAsync(final long startClock, final long endClock,
                                 final int channel, final long dayStart) {
        clipExporting = true;
        new Thread(new Runnable() {
            @Override public void run() {
                String resultPath = null;
                String resultUri = "";
                String error = null;
                File staging = null;
                try {
                    List<File> segs = new ArrayList<File>();
                    java.util.Set<String> seen = new java.util.HashSet<String>();
                    List<File> pool = new ArrayList<File>();
                    pool.addAll(dayRecordings(channel, dayStart));
                    pool.addAll(dayRecordings(channel, dayStart + 86400000L));
                    for (File f : pool) {
                        long ss = recModified(f);
                        if (ss > endClock || ss + 70000 < startClock) continue;
                        if (seen.add(f.getAbsolutePath())) segs.add(f);
                    }
                    Collections.sort(segs, new Comparator<File>() {
                        @Override public int compare(File a, File b) {
                            return Long.compare(recModified(a), recModified(b));
                        }
                    });
                    if (segs.isEmpty())
                        throw new Exception("sem segmentos no trecho");
                    String stamp = new SimpleDateFormat(
                            "yyyy-MM-dd_HH-mm-ss", Locale.US)
                            .format(new Date(startClock));
                    String endStamp = new SimpleDateFormat("HH-mm-ss",
                            Locale.US).format(new Date(endClock));
                    File dir = StorageProtocol.exportsDir(
                            NvrService.storageBase(MainActivity.this),
                            channel, chName(channel), chMac(channel),
                            startClock);
                    if (!dir.exists()) dir.mkdirs();
                    staging = new File(dir, "trecho_" + stamp + "_a_"
                            + endStamp + ".mp4");
                    Fmp4.Writer writer = null;
                    long outPtsUs = 0;
                    long written = 0;
                    boolean started = false;
                    for (File seg : segs) {
                        long segClock = recModified(seg);
                        byte[] data = readSegmentBytesForClip(seg);
                        Fmp4.Info info = data == null ? null : Fmp4.parse(data);
                        if (info != null) Fmp4.fixBrokenTiming(info);
                        if (info != null && info.fragmented && info.playable()) {
                            if (writer == null) {
                                HevcConfig cfg = HevcConfig.configFromAnnexB(
                                        info.csd, info.hevc);
                                if (!cfg.complete(info.hevc))
                                    throw new Exception("config do video incompleta");
                                writer = new Fmp4.Writer(staging, info.hevc,
                                        cfg.vps, cfg.sps, cfg.pps,
                                        info.width, info.height);
                            }
                            int first = 0;
                            if (!started) {
                                first = -1;
                                for (int i = 0; i < info.samples.size(); i++) {
                                    Fmp4.Sample sm = info.samples.get(i);
                                    long clock = segClock + sm.ptsUs / 1000;
                                    if (sm.key && clock <= startClock) first = i;
                                    if (clock > startClock) break;
                                }
                                if (first < 0) {
                                    for (int i = 0; i < info.samples.size(); i++) {
                                        Fmp4.Sample sm = info.samples.get(i);
                                        if (sm.key && segClock + sm.ptsUs / 1000
                                                >= startClock) { first = i; break; }
                                    }
                                }
                                if (first < 0) continue;
                            }
                            for (int i = first; i < info.samples.size(); i++) {
                                Fmp4.Sample sm = info.samples.get(i);
                                long clock = segClock + sm.ptsUs / 1000;
                                if (clock > endClock) break;
                                byte[] frame = Fmp4.sampleToAnnexB(data, sm,
                                        info.hevc);
                                if (frame.length == 0) continue;
                                writer.writeSample(frame, outPtsUs, sm.key);
                                written++;
                                started = true;
                                long durUs = 66666;
                                if (i + 1 < info.samples.size()) {
                                    durUs = info.samples.get(i + 1).ptsUs
                                            - sm.ptsUs;
                                    if (durUs < 20000 || durUs > 200000)
                                        durUs = 66666;
                                }
                                outPtsUs += durUs;
                            }
                        } else {
                            // Segmento antigo (MP4 comum): amostras via
                            // MediaExtractor, mesmo alinhamento.
                            MediaExtractor ex = new MediaExtractor();
                            try {
                                PublicStorage.Entry e = PublicStorage
                                        .findByPath(MainActivity.this,
                                                seg.getAbsolutePath());
                                if (e != null && !seg.canRead())
                                    ex.setDataSource(MainActivity.this, e.uri, null);
                                else ex.setDataSource(seg.getAbsolutePath());
                                int track = -1;
                                for (int i = 0; i < ex.getTrackCount(); i++) {
                                    String mime = ex.getTrackFormat(i)
                                            .getString(MediaFormat.KEY_MIME);
                                    if (mime != null && mime.startsWith("video/")) {
                                        track = i; break;
                                    }
                                }
                                if (track < 0) continue;
                                ex.selectTrack(track);
                                MediaFormat fmt = ex.getTrackFormat(track);
                                boolean hevc = "video/hevc".equals(
                                        fmt.getString(MediaFormat.KEY_MIME));
                                if (writer == null) {
                                    HevcConfig cfg = new HevcConfig();
                                    for (String key : new String[]{"csd-0", "csd-1"}) {
                                        if (!fmt.containsKey(key)) continue;
                                        ByteBuffer bb = fmt.getByteBuffer(key);
                                        if (bb == null) continue;
                                        byte[] csd = new byte[bb.remaining()];
                                        bb.get(csd);
                                        cfg.extractFromAnnexB(csd, hevc);
                                    }
                                    if (!cfg.complete(hevc))
                                        throw new Exception("config do video incompleta");
                                    int w = fmt.containsKey(MediaFormat.KEY_WIDTH)
                                            ? fmt.getInteger(MediaFormat.KEY_WIDTH) : 1920;
                                    int h = fmt.containsKey(MediaFormat.KEY_HEIGHT)
                                            ? fmt.getInteger(MediaFormat.KEY_HEIGHT) : 1080;
                                    writer = new Fmp4.Writer(staging, hevc,
                                            cfg.vps, cfg.sps, cfg.pps, w, h);
                                }
                                if (!started)
                                    ex.seekTo(Math.max(0,
                                            (startClock - segClock) * 1000),
                                            MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                                ByteBuffer buf = ByteBuffer.allocate(1024 * 1024);
                                long prevPts = -1;
                                while (true) {
                                    buf.clear();
                                    int n = ex.readSampleData(buf, 0);
                                    if (n < 0) break;
                                    long pts = ex.getSampleTime();
                                    long clock = segClock + pts / 1000;
                                    if (clock > endClock) break;
                                    boolean key = (ex.getSampleFlags()
                                            & MediaExtractor.SAMPLE_FLAG_SYNC) != 0;
                                    if (started || key) {
                                        byte[] raw = new byte[n];
                                        buf.get(raw);
                                        byte[] frame = HevcConfig
                                                .normalizeSampleToAnnexB(raw, hevc);
                                        if (frame.length > 0) {
                                            writer.writeSample(frame, outPtsUs, key);
                                            written++;
                                            started = true;
                                            long durUs = prevPts >= 0
                                                    ? pts - prevPts : 66666;
                                            if (durUs < 20000 || durUs > 200000)
                                                durUs = 66666;
                                            outPtsUs += durUs;
                                        }
                                    }
                                    prevPts = pts;
                                    ex.advance();
                                }
                            } finally { ex.release(); }
                        }
                    }
                    if (writer == null || written == 0) {
                        if (writer != null) writer.close();
                        throw new Exception("nenhuma amostra no trecho");
                    }
                    writer.close();
                    Fmp4.Info check = Fmp4.parse(staging);
                    if (!check.playable())
                        throw new Exception("trecho nao validou: " + check.detail());
                    resultPath = staging.getAbsolutePath();
                    // Publica em Download/Gravações NV-CAT/canal/dia/
                    // exportacoes: visivel no Arquivos e compartilhavel.
                    String relDir = PublicStorage.ROOT_REL + "/"
                            + StorageProtocol.channelDirName(channel,
                                    chName(channel), chMac(channel))
                            + "/" + StorageProtocol.dayName(startClock)
                            + "/exportacoes";
                    PublicStorage.Entry pub = PublicStorage.publish(
                            MainActivity.this, staging, relDir, "video/mp4");
                    if (pub != null) {
                        resultUri = pub.uri.toString();
                        resultPath = pub.displayPath();
                        if (NvrService.publicMode(MainActivity.this))
                            staging.delete();
                    }
                    DiagLog.log("Trecho exportado: " + resultPath + " ("
                            + check.detail() + ", " + written + " amostras, "
                            + clockLabel(startClock) + " a "
                            + clockLabel(endClock) + ")");
                } catch (Exception e) {
                    error = String.valueOf(e.getMessage());
                    DiagLog.log("Trecho falhou: " + e);
                    if (staging != null && staging.exists()) staging.delete();
                }
                final String fPath = resultPath;
                final String fUri = resultUri;
                final String fError = error;
                handler.post(new Runnable() {
                    @Override public void run() {
                        clipExporting = false;
                        if (fError == null && fPath != null) {
                            lastClipPath = fPath;
                            lastClipUri = fUri;
                            toast("Trecho salvo: " + fPath);
                        } else {
                            toast("Não consegui exportar o trecho: " + fError);
                        }
                        if (screen == 6) paintClipButtons();
                    }
                });
            }
        }, "nvcat-clip-export").start();
    }

    private void paintClipButtons() {
        if (pbClipButton == null) return;
        if (clipExporting) {
            pbClipButton.setCompoundDrawables(null, null, null, null);
            pbClipButton.setEnabled(false);
            pbClipButton.setText("Exportando trecho…");
            pbClipButton.setBackground(pillBg(softBlue()));
            pbClipButton.setTextColor(fg());
        } else if (clipCapturing) {
            pbClipButton.setCompoundDrawables(null, null, null, null);
            pbClipButton.setEnabled(true);
            pbClipButton.setBackground(pillBg(accent()));
            pbClipButton.setTextColor(Color.WHITE);
            // texto com duracao e atualizado pelo ticker
        } else {
            pbClipButton.setEnabled(true);
            pbClipButton.setText("Gravar trecho");
            pbClipButton.setBackground(pillBg(softPink()));
            pbClipButton.setTextColor(Color.rgb(211, 47, 47));
            setBtnIcon(pbClipButton, R.drawable.ic_record,
                    Color.rgb(211, 47, 47));
        }
        if (pbShareButton != null) {
            boolean can = !lastClipUri.isEmpty();
            pbShareButton.setEnabled(can);
            pbShareButton.setAlpha(can ? 1f : 0.45f);
        }
    }

    // Reproducao v0.30: sem botoes de play -- a linha do tempo do
    // dia (estilo Yoosee) ocupa o lugar do player antigo; tocar no
    // video pausa/reproduz com icone breve; so velocidade e voltar
    // permanecem. Tela cheia: paisagem imersiva, timeline e
    // velocidade sobre o video, sair volta na mesma posicao.
    private void buildPlayback(LinearLayout content) {
        final File current = new File(playbackPath);
        final int playbackChannel = recordingChannelOf(current);
        final boolean fs = playbackFullscreen;
        final long segStart = recModified(current);
        final long dayStart = dayStartOf(segStart);
        String when = "";
        try {
            Date d = new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US)
                    .parse(current.getName().substring(0, 19));
            when = new SimpleDateFormat("dd/MM/yyyy 'às' HH:mm:ss", Locale.US).format(d);
        } catch (Exception e) {
            when = new SimpleDateFormat("dd/MM/yyyy 'às' HH:mm:ss", Locale.US)
                    .format(new Date(segStart));
        }
        final boolean liveSeg = isInProgress(current);
        final boolean[] ended = {false};
        final int token = ++pbTickerToken;
        pbScrubbing = false;
        if (!fs) header(content, "Reprodução", (playbackChannel >= 0
                ? chName(playbackChannel) + " · canal " + (playbackChannel + 1)
                : "Câmera") + " · " + when
                + (liveSeg ? " · \u25cf gravando agora" : ""));

        // ----- video + toque pausa/reproduz + botao tela cheia -----
        int availW = fs ? screenWidthDp()
                : Math.min(screenWidthDp() - 40, isTv() ? 760 : 560);
        int availH = fs ? screenHeightDp() : Math.round(availW * 9f / 16f);
        int videoW = Math.min(availW, Math.round(availH * 16f / 9f));
        int videoH = Math.round(videoW * 9f / 16f);
        final FrameLayout videoFrame = new FrameLayout(this);
        videoFrame.setBackgroundColor(Color.BLACK);
        if (fs) {
            content.addView(videoFrame, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(availH)));
        } else {
            LinearLayout box = cardBox(Color.BLACK);
            box.setPadding(dp(6), dp(6), dp(6), dp(6));
            box.addView(videoFrame, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(videoH)));
            content.addView(box, matchWrap(16));
        }
        final SurfaceView surface = new SurfaceView(this);
        FrameLayout.LayoutParams surfParams = new FrameLayout.LayoutParams(
                dp(videoW), dp(videoH));
        surfParams.gravity = Gravity.CENTER;
        videoFrame.addView(surface, surfParams);
        View clickLayer = new View(this);
        clickLayer.setContentDescription("Toque para pausar ou reproduzir");
        videoFrame.addView(clickLayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        pbOverlayIcon = new ImageView(this);
        pbOverlayIcon.setBackground(rounded(Color.argb(150, 0, 0, 0), 999));
        pbOverlayIcon.setPadding(dp(18), dp(18), dp(18), dp(18));
        pbOverlayIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        pbOverlayIcon.setVisibility(View.GONE);
        FrameLayout.LayoutParams iconParams = new FrameLayout.LayoutParams(dp(76), dp(76));
        iconParams.gravity = Gravity.CENTER;
        videoFrame.addView(pbOverlayIcon, iconParams);
        // v0.39: cobre o video durante o pre-roll H.264 -- o
        // verde do intra-refresh nunca aparece; so sai quando o
        // player avisa imagem pronta.
        final TextView pbCover = text("Preparando imagem\u2026", 16,
                Color.WHITE, true);
        pbCover.setGravity(Gravity.CENTER);
        pbCover.setBackgroundColor(Color.BLACK);
        videoFrame.addView(pbCover, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        final TextView status = text("Abrindo segmento…", 14,
                fs ? Color.WHITE : muted(), false);
        if (fs) {
            status.setBackground(rounded(Color.argb(140, 0, 0, 0), 999));
            status.setPadding(dp(12), dp(6), dp(12), dp(6));
            FrameLayout.LayoutParams stParams = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            stParams.gravity = Gravity.TOP | Gravity.LEFT;
            stParams.leftMargin = dp(12); stParams.topMargin = dp(12);
            videoFrame.addView(status, stParams);
        }
        Button fsBtn = pillButton("", Color.argb(140, 0, 0, 0), Color.WHITE);
        setBtnIconCenter(fsBtn, fs ? R.drawable.ic_fullscreen_exit
                : R.drawable.ic_fullscreen, Color.WHITE);
        fsBtn.setContentDescription(fs ? "Sair da tela cheia" : "Tela cheia");
        fsBtn.setTag("pb_fs");
        FrameLayout.LayoutParams fsParams = new FrameLayout.LayoutParams(dp(48), dp(48));
        fsParams.gravity = Gravity.TOP | Gravity.RIGHT;
        fsParams.rightMargin = dp(12); fsParams.topMargin = dp(12);
        videoFrame.addView(fsBtn, fsParams);
        fsBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { togglePlaybackFullscreen(); }
        });

        pbTogglePause = new Runnable() {
            @Override public void run() {
                if (ended[0]) {
                    playbackStartOffsetMs = 0;
                    playbackResumePaused = false;
                    showScreen(6);
                    return;
                }
                if (segmentPlayer == null) return;
                if (segmentPlayer.isPaused()) {
                    segmentPlayer.resume();
                    flashPlaybackIcon(R.drawable.ic_play);
                } else {
                    segmentPlayer.pause();
                    flashPlaybackIcon(R.drawable.ic_pause);
                }
            }
        };
        clickLayer.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (pbTogglePause != null) pbTogglePause.run();
            }
        });

        // ----- linha do tempo + velocidade (overlay se tela cheia) -----
        LinearLayout controlsBox = new LinearLayout(this);
        controlsBox.setOrientation(LinearLayout.VERTICAL);
        if (fs) {
            controlsBox.setBackground(rounded(Color.argb(170, 10, 16, 28), 18));
            controlsBox.setPadding(dp(16), dp(8), dp(16), dp(10));
            FrameLayout.LayoutParams cbParams = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            cbParams.gravity = Gravity.BOTTOM;
            int safeX = isTv() ? Math.max(dp(32),
                    dp(screenWidthDp() * 5 / 100)) : dp(12);
            cbParams.leftMargin = safeX; cbParams.rightMargin = safeX;
            cbParams.bottomMargin = isTv() ? Math.max(dp(24),
                    dp(screenHeightDp() * 5 / 100)) : dp(10);
            videoFrame.addView(controlsBox, cbParams);
        } else {
            content.addView(status, matchWrap(10));
            content.addView(controlsBox, matchWrap(4));
        }
        int labelColor = fs ? Color.rgb(190, 205, 225) : muted();
        int strongColor = fs ? Color.WHITE : fg();
        long playhead0 = segStart + playbackStartOffsetMs;
        if (pbDayStart != dayStart) {
            pbDayStart = dayStart;
            if (tlDayStart == dayStart) {
                pbWindowDur = tlWindowDur;
                pbWindowStart = tlWindowStart;
            } else {
                pbWindowDur = 3600000L;
                pbWindowStart = playhead0 - pbWindowDur / 2;
            }
        }
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        String dayLabel = new SimpleDateFormat("dd/MM", Locale.US)
                .format(new Date(dayStart));
        TextView title = text("Linha do tempo · " + dayLabel
                + (liveSeg ? " · \u25cf gravando agora" : ""), 14, labelColor, true);
        head.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final TextView clock = text(clockLabel(playhead0), 18, strongColor, true);
        clock.setContentDescription("Horário da reprodução");
        head.addView(clock);
        controlsBox.addView(head);
        final TimelineView widget = new TimelineView(this);
        pbTimeline = widget;
        widget.setTag("timeline_pb");
        widget.setTvSelector(isTv());
        widget.setColors(
                fs ? Color.argb(90, 120, 150, 190)
                        : (isDark() ? Color.rgb(36, 50, 76)
                                : Color.rgb(226, 238, 250)),
                Color.rgb(96, 165, 250),
                Color.rgb(211, 47, 47),
                labelColor,
                fs ? Color.WHITE : fg());
        widget.setData(dayStart, bandsFor(dayRecordings(playbackChannel, dayStart)),
                pbWindowStart, pbWindowDur, playhead0);
        widget.setContentDescription("Linha do tempo de "
                + (playbackChannel >= 0 ? chName(playbackChannel) : "câmera")
                + " em " + dayLabel
                + ". Arraste para navegar pelo relógio e solte para assistir.");
        final TextView zoomLabel = text(TimelineMath.zoomLabel(pbWindowDur),
                14, strongColor, true);
        zoomLabel.setGravity(Gravity.CENTER);
        widget.setListener(new TimelineView.Listener() {
            @Override public void onScrub(long timeMs) {
                pbScrubbing = true;
                clock.setText(clockLabel(timeMs));
                tlPlayhead = timeMs;
            }
            @Override public void onOpen(long timeMs) {
                pbScrubbing = false;
                clock.setText(clockLabel(timeMs));
                seekPlaybackToClock(timeMs, current, playbackChannel, dayStart);
            }
            @Override public void onWindowChanged(long ws, long wd) {
                pbWindowStart = ws;
                pbWindowDur = wd;
                tlWindowStart = ws;
                tlWindowDur = wd;
                zoomLabel.setText(TimelineMath.zoomLabel(wd));
            }
        });
        pbScrubCommit = new Runnable() {
            @Override public void run() {
                if (screen == 6 && pbTimeline == widget) widget.commitScrub();
            }
        };
        controlsBox.addView(widget, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(isTv() ? 96 : 72)));
        LinearLayout zoomRow = new LinearLayout(this);
        zoomRow.setOrientation(LinearLayout.HORIZONTAL);
        zoomRow.setGravity(Gravity.CENTER_VERTICAL);
        Button zoomOut = oneLine(pillButton("−",
                fs ? Color.rgb(52, 84, 128) : softBlue(), strongColor), 16);
        zoomOut.setContentDescription("Afastar a linha do tempo");
        zoomOut.setTag("pb_zoom_out");
        zoomOut.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { widget.zoomStep(-1); }
        });
        Button zoomIn = oneLine(pillButton("+",
                fs ? Color.rgb(52, 84, 128) : softBlue(), strongColor), 16);
        zoomIn.setTag("pb_zoom_in");
        zoomIn.setContentDescription("Aproximar a linha do tempo");
        zoomIn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { widget.zoomStep(1); }
        });
        zoomRow.addView(zoomOut, new LinearLayout.LayoutParams(dp(56), dp(40)));
        zoomRow.addView(zoomLabel, new LinearLayout.LayoutParams(
                dp(64), ViewGroup.LayoutParams.WRAP_CONTENT));
        zoomRow.addView(zoomIn, new LinearLayout.LayoutParams(dp(56), dp(40)));
        if (dayStart == dayStartOf(System.currentTimeMillis())
                && playbackChannel >= 0 && recordingDesiredFor(playbackChannel)) {
            Button nowBtn = oneLine(pillButton("● Agora", softPink(),
                    Color.rgb(211, 47, 47)), 14);
            nowBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    widget.goToNow();
                    widget.commitScrub();
                }
            });
            LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
            np.leftMargin = dp(10);
            zoomRow.addView(nowBtn, np);
        }
        controlsBox.addView(zoomRow);
        TextView hint = text(isTv()
                ? "OK pausa · setas deslizam · segure acelera · VOL +/- zoom da linha do tempo"
                : "Toque no vídeo pausa · arraste pelo relógio · pinça dá zoom",
                12, labelColor, false);
        controlsBox.addView(hint, matchWrap(2));

        // Velocidade: o unico controle de player que permanece.
        LinearLayout speeds = new LinearLayout(this);
        speeds.setOrientation(LinearLayout.HORIZONTAL);
        speeds.setPadding(0, dp(6), 0, 0);
        controlsBox.addView(speeds);
        final float[] speedValues = {0.5f, 1f, 2f, 4f};
        final Button[] speedBtns = new Button[speedValues.length];
        final int speedOffBg = fs ? Color.rgb(52, 84, 128) : softBlue();
        final int speedOffFg = strongColor;
        for (int i = 0; i < speedValues.length; i++) {
            final float sp = speedValues[i];
            final Button sb = oneLine(pillButton(sp == 1f ? "1x" : (sp + "x"),
                    playbackSpeed == sp ? Color.BLACK : speedOffBg,
                    playbackSpeed == sp ? Color.WHITE : speedOffFg), 13);
            sb.setPadding(dp(2), dp(8), dp(2), dp(8));
            sb.setTag("pb_speed_" + i);
            speedBtns[i] = sb;
            sb.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    playbackSpeed = sp;
                    if (segmentPlayer != null) segmentPlayer.setSpeed(sp);
                    for (int j = 0; j < speedBtns.length; j++) {
                        boolean sel = speedValues[j] == sp;
                        speedBtns[j].setBackground(pillBg(
                                sel ? Color.BLACK : speedOffBg));
                        speedBtns[j].setTextColor(sel ? Color.WHITE : speedOffFg);
                    }
                }
            });
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0, dp(42), 1f);
            if (i > 0) bp.leftMargin = dp(6);
            speeds.addView(sb, bp);
        }
        LinearLayout clipRow = new LinearLayout(this);
        clipRow.setOrientation(LinearLayout.HORIZONTAL);
        clipRow.setPadding(0, dp(6), 0, 0);
        controlsBox.addView(clipRow);
        final Button clipBtn = oneLine(pillButton("Gravar trecho",
                softPink(), Color.rgb(211, 47, 47)), 14);
        clipBtn.setContentDescription("Gravar trecho a partir deste momento");
        clipBtn.setTag("pb_clip");
        pbClipButton = clipBtn;
        final Button shareBtn = oneLine(pillButton("Compartilhar trecho",
                fs ? Color.rgb(52, 84, 128) : softBlue(), strongColor), 14);
        shareBtn.setContentDescription("Compartilhar o último trecho exportado");
        shareBtn.setTag("pb_share");
        pbShareButton = shareBtn;
        clipBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                long nowClock = widget.getPlayhead();
                if (!clipCapturing) {
                    clipCapturing = true;
                    clipStartClockMs = nowClock;
                    clipChannel = playbackChannel;
                    clipDayStart = dayStart;
                    DiagLog.log("Trecho iniciado as " + clockLabel(nowClock)
                            + " (" + (playbackChannel >= 0
                                    ? chName(playbackChannel) : "?") + ").");
                    toast("Gravando trecho a partir de " + clockLabel(nowClock)
                            + ". Toque de novo para parar e exportar.");
                    paintClipButtons();
                } else {
                    clipCapturing = false;
                    long start = clipStartClockMs;
                    if (nowClock <= start + 1000) {
                        toast("Trecho cancelado: fim antes do início "
                                + "(volte no relógio só depois de parar).");
                        DiagLog.log("Trecho cancelado: " + clockLabel(start)
                                + " a " + clockLabel(nowClock));
                        paintClipButtons();
                        return;
                    }
                    toast("Exportando trecho de " + clockLabel(start)
                            + " a " + clockLabel(nowClock) + "…");
                    paintClipButtons();
                    exportClipAsync(start, nowClock, clipChannel, clipDayStart);
                }
            }
        });
        shareBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (lastClipUri.isEmpty()) return;
                Intent i = new Intent(Intent.ACTION_SEND);
                i.setType("video/mp4");
                i.putExtra(Intent.EXTRA_STREAM, Uri.parse(lastClipUri));
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivity(Intent.createChooser(i, "Compartilhar trecho"));
            }
        });
        clipRow.addView(clipBtn, new LinearLayout.LayoutParams(0, dp(44), 1.2f));
        LinearLayout.LayoutParams shareParams =
                new LinearLayout.LayoutParams(0, dp(44), 1f);
        shareParams.leftMargin = dp(6);
        clipRow.addView(shareBtn, shareParams);
        paintClipButtons();
        if (fs) {
            // v0.31: Ocultar some com TODO o overlay (status, sair
            // da tela cheia, timeline/velocidade/trecho); sobra so
            // o botao pequeno Controles. Tocar no video continua
            // pausando/reproduzindo (clickLayer embaixo).
            final Button hideBtn = oneLine(pillButton("Ocultar",
                    Color.argb(140, 0, 0, 0), Color.WHITE), 13);
            hideBtn.setContentDescription("Ocultar painel");
            hideBtn.setTag("pb_hide");
            FrameLayout.LayoutParams hbParams = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
            hbParams.gravity = Gravity.TOP | Gravity.RIGHT;
            hbParams.rightMargin = dp(68); hbParams.topMargin = dp(16);
            videoFrame.addView(hideBtn, hbParams);
            final Button showBtn = oneLine(pillButton("Controles",
                    Color.argb(140, 0, 0, 0), Color.WHITE), 13);
            showBtn.setContentDescription("Mostrar controles");
            showBtn.setTag("pb_show");
            FrameLayout.LayoutParams sbParams = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
            sbParams.gravity = Gravity.TOP | Gravity.RIGHT;
            sbParams.rightMargin = dp(12); sbParams.topMargin = dp(12);
            videoFrame.addView(showBtn, sbParams);
            final Runnable applyPanelVis = new Runnable() {
                @Override public void run() {
                    int vis = pbPanelVisible ? View.VISIBLE : View.GONE;
                    controlsBox.setVisibility(vis);
                    status.setVisibility(vis);
                    fsBtn.setVisibility(vis);
                    hideBtn.setVisibility(vis);
                    showBtn.setVisibility(pbPanelVisible
                            ? View.GONE : View.VISIBLE);
                }
            };
            hideBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    pbPanelVisible = false;
                    applyPanelVis.run();
                    DiagLog.log("Playback tela cheia: painel ocultado.");
                    if (isTv()) showBtn.post(new Runnable() {
                        @Override public void run() {
                            showBtn.requestFocus();
                        }
                    });
                }
            });
            showBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    pbPanelVisible = true;
                    applyPanelVis.run();
                    DiagLog.log("Playback tela cheia: painel exibido.");
                    if (isTv()) widget.post(new Runnable() {
                        @Override public void run() {
                            widget.requestFocus();
                        }
                    });
                }
            });
            applyPanelVis.run();
        }
        if (!fs) {
            Button back = oneLine(pillButton("Voltar às gravações", softBlue(), fg()), 14);
            back.setTag("pb_back");
            setBtnIcon(back, R.drawable.ic_back, fg());
            back.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { showScreen(2); }
            });
            content.addView(back, matchWrap(14));
        }

        // Playhead/relogio acompanham a reproducao; faixas crescem
        // com o "gravando agora" sem perder zoom nem posicao.
        final Runnable[] ticker = new Runnable[1];
        ticker[0] = new Runnable() {
            int ticks = 0;
            @Override public void run() {
                if (screen != 6 || token != pbTickerToken) return;
                if (segmentPlayer != null && !pbScrubbing) {
                    long headMs = segStart + segmentPlayer.positionMs();
                    widget.setPlayhead(headMs);
                    clock.setText(clockLabel(headMs));
                }
                if (clipCapturing && pbClipButton == clipBtn) {
                    long durSec = Math.max(0,
                            (widget.getPlayhead() - clipStartClockMs) / 1000);
                    clipBtn.setText("\u25cf Parar trecho "
                            + (durSec / 60) + ":"
                            + String.format(Locale.US, "%02d", durSec % 60));
                }
                if (++ticks % 5 == 0)
                    widget.updateBands(bandsFor(
                            dayRecordings(playbackChannel, dayStart)));
                handler.postDelayed(ticker[0], 500);
            }
        };
        handler.post(ticker[0]);

        final SegmentPlayer.Listener listener = new SegmentPlayer.Listener() {
            @Override public void onPrepared(long durationMs, int w, int h) {
                ended[0] = false;
                status.setText((liveSeg ? "\u25cf Gravando agora · " : "Reproduzindo · ")
                        + w + "x" + h + " · "
                        + NvrService.formatBytes(recSize(current)));
            }
            @Override public void onPreparing(boolean preparing) {
                pbCover.setVisibility(preparing
                        ? View.VISIBLE : View.GONE);
                status.setText(preparing
                        ? "Preparando imagem\u2026"
                        : (liveSeg ? "\u25cf Gravando agora"
                                : "Reproduzindo"));
            }
            @Override public void onError(String friendly) {
                pbCover.setVisibility(View.GONE);
                ended[0] = true;
                status.setText(friendly);
                flashPlaybackIcon(R.drawable.ic_play);
            }
            @Override public void onCompletion() {
                // Relista antes de avancar: segmentos novos podem
                // ter sido liberados enquanto assistia.
                if (playbackChannel >= 0) {
                    List<File> fresh = listRecordings(playbackChannel);
                    Collections.reverse(fresh); // cronologico
                    playbackList.clear();
                    playbackList.addAll(fresh);
                    playbackIndex = -1;
                    for (int i = 0; i < playbackList.size(); i++)
                        if (playbackList.get(i).getAbsolutePath()
                                .equals(current.getAbsolutePath()))
                            playbackIndex = i;
                    if (playbackIndex < 0) {
                        for (int i = 0; i < playbackList.size(); i++)
                            if (playbackList.get(i).getName()
                                    .compareTo(current.getName()) > 0) {
                                playbackIndex = i - 1;
                                break;
                            }
                    }
                }
                DiagLog.log("Playback fim: segmento " + (playbackIndex + 1)
                        + "/" + playbackList.size() + " de "
                        + (playbackChannel >= 0 ? chName(playbackChannel) : "?"));
                if (playbackIndex >= 0 && playbackIndex + 1 < playbackList.size()) {
                    playbackIndex++;
                    playbackPath = playbackList.get(playbackIndex).getAbsolutePath();
                    playbackStartOffsetMs = 0;
                    toast("Próximo segmento…");
                    showScreen(6);
                } else if (playbackChannel >= 0
                        && recordingDesiredFor(playbackChannel)) {
                    status.setText("\u25cf Gravando agora · aguardando "
                            + "o próximo segmento…");
                    final String fromPath = current.getAbsolutePath();
                    handler.postDelayed(new Runnable() {
                        int tries = 0;
                        @Override public void run() {
                            if (screen != 6 || token != pbTickerToken
                                    || !fromPath.equals(playbackPath)) return;
                            refreshRecordingsAsync();
                            List<File> fresh = listRecordings(playbackChannel);
                            Collections.reverse(fresh);
                            for (int i = 0; i < fresh.size(); i++) {
                                if (fresh.get(i).getName().compareTo(
                                        current.getName()) > 0) {
                                    playbackList.clear();
                                    playbackList.addAll(fresh);
                                    playbackIndex = i;
                                    playbackPath = fresh.get(i)
                                            .getAbsolutePath();
                                    playbackStartOffsetMs = 0;
                                    toast("Próximo segmento…");
                                    showScreen(6);
                                    return;
                                }
                            }
                            if (++tries < 12) handler.postDelayed(this, 2500);
                            else {
                                ended[0] = true;
                                status.setText("Fim das gravações de "
                                        + chName(playbackChannel) + ".");
                                flashPlaybackIcon(R.drawable.ic_play);
                            }
                        }
                    }, 2500);
                } else {
                    ended[0] = true;
                    status.setText("Fim das gravações de "
                            + (playbackChannel >= 0 ? chName(playbackChannel)
                                    : "deste canal") + ".");
                    flashPlaybackIcon(R.drawable.ic_play);
                }
            }
        };
        surface.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder holder) {
                if (screen != 6 || token != pbTickerToken) return;
                PublicStorage.Entry pubEntry =
                        PublicStorage.findByPath(MainActivity.this,
                                current.getAbsolutePath());
                boolean present = pubEntry != null
                        ? pubEntry.size >= 1024
                        : (current.exists() && current.length() >= 1024);
                if (!present) {
                    ended[0] = true;
                    status.setText("Este segmento não foi encontrado ou está incompleto. "
                            + "Volte e escolha outro.");
                    DiagLog.log("Playback arquivo ausente/incompleto: "
                            + current.getAbsolutePath());
                    return;
                }
                stopSegmentPlayer();
                segmentPlayer = new SegmentPlayer(MainActivity.this, current,
                        pubEntry == null ? null : pubEntry.uri,
                        holder.getSurface(), listener);
                segmentPlayer.setSpeed(playbackSpeed);
                segmentPlayer.setFollowGrow(liveSeg);
                segmentPlayer.setLegacyCamera(playbackChannel >= 0
                        && chLegacy(playbackChannel));
                if (playbackStartOffsetMs > 0) {
                    segmentPlayer.seekToMs(playbackStartOffsetMs);
                    DiagLog.log("Playback comeca em +"
                            + (playbackStartOffsetMs / 1000)
                            + "s (linha do tempo/tela cheia).");
                    playbackStartOffsetMs = 0;
                }
                segmentPlayer.start();
                if (playbackResumePaused) {
                    // Voltou da tela cheia pausado: deixa o primeiro
                    // quadro aparecer e pausa de novo no mesmo ponto.
                    playbackResumePaused = false;
                    final SegmentPlayer p = segmentPlayer;
                    handler.postDelayed(new Runnable() {
                        @Override public void run() {
                            if (segmentPlayer == p && screen == 6) {
                                p.pause();
                                flashPlaybackIcon(R.drawable.ic_pause);
                            }
                        }
                    }, 450);
                }
            }
            @Override public void surfaceChanged(SurfaceHolder holder, int format,
                                                 int width, int height) {}
            @Override public void surfaceDestroyed(SurfaceHolder holder) {
                stopSegmentPlayer();
            }
        });
    }
    private String fmtTime(int ms) {
        int sec = Math.max(0, ms / 1000);
        return (sec / 60) + ":" + String.format(Locale.US, "%02d", sec % 60);
    }

    // Cartao do protocolo de pastas (Ajustes e Diagnostico).
    private void addProtocolCard(LinearLayout content) {
        LinearLayout box = cardBox(card());
        content.addView(box, matchWrap(14));
        box.addView(iconTitle(R.drawable.ic_floppy, "Organização das pastas"));
        StringBuilder sb = new StringBuilder();
        sb.append(NvrService.publicMode(this)
                ? PublicStorage.ROOT_PATH + "/\n"
                : "NV-CAT/ (pasta do app no volume escolhido)\n");
        sb.append("  LEIA-ME.txt\n");
        for (int ch : configuredChannels()) {
            sb.append("  ")
              .append(StorageProtocol.channelDirName(ch, chName(ch), chMac(ch)))
              .append("/\n");
            sb.append("    AAAA-MM-DD/segmentos/  videos .mp4\n");
            sb.append("    AAAA-MM-DD/fotos/      fotos .jpg\n");
            sb.append("    AAAA-MM-DD/exportacoes/\n");
            sb.append("    logs/\n");
        }
        sb.append("O sufixo final amarra a pasta à câmera (MAC): nome "
                + "repetido não mistura. Pastas antigas (canal1_<nome>, "
                + "MeuAndroidCam) continuam sendo lidas, sem apagar nada.");
        TextView tree = text(sb.toString(), 13, muted(), false);
        tree.setTypeface(Typeface.MONOSPACE);
        box.addView(tree, matchWrap(8));
        Button write = oneLine(pillButton("Gravar LEIA-ME no armazenamento",
                softBlue(), fg()), 13);
        write.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                for (NvrService.Volume vol : NvrService.recordingVolumes(MainActivity.this))
                    StorageProtocol.ensureReadme(vol.base);
                boolean pub = PublicStorage.ensureReadme(MainActivity.this);
                toast(pub ? "LEIA-ME.txt gravado em " + PublicStorage.ROOT_PATH
                        : "LEIA-ME.txt gravado na raiz NV-CAT.");
            }
        });
        box.addView(write, matchWrap(10));
    }

    // ---------- Ajustes ----------
    private void buildSettings(LinearLayout content) {
        header(content, "Ajustes", "Tema, armazenamento e sobre");
        LinearLayout themeBox = cardBox(card());
        content.addView(themeBox, matchWrap(16));
        themeBox.addView(text("Tema", 17, fg(), true));
        int mode = prefs().getInt("theme", 1);
        String[] names = {"Sistema", "Claro", "Escuro"};
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(10), 0, 0);
        for (int i = 0; i < names.length; i++) {
            final int m = i;
            Button b = oneLine(pillButton(names[i], mode == i ? Color.BLACK : softBlue(),
                    mode == i ? Color.WHITE : fg()), 14);
            b.setPadding(dp(4), dp(8), dp(4), dp(8));
            b.setTag("theme_" + i);
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    prefs().edit().putInt("theme", m).apply();
                    showScreen(3);
                }
            });
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) p.leftMargin = dp(8);
            row.addView(b, p);
        }
        themeBox.addView(row);

        LinearLayout storageBox = cardBox(card());
        content.addView(storageBox, matchWrap(14));
        buildStoragePicker(storageBox);
        Button diagBtn2 = oneLine(pillButton("Diagnóstico", Color.rgb(220,235,248), Color.rgb(36,54,77)), 16);
        diagBtn2.setTag("settings_diag");
        setBtnIconColor(diagBtn2, R.drawable.ic_diag);
        diagBtn2.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showScreen(7); }
        });
        content.addView(diagBtn2, matchWrap(14));
        Button tutorialBtn = oneLine(pillButton("Rever tutorial",
                softPink(), fg()), 16);
        tutorialBtn.setTag("settings_tutorial");
        tutorialBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showOnboarding(0, 3); }
        });
        content.addView(tutorialBtn, matchWrap(14));
        addProtocolCard(content);
        LinearLayout about = cardBox(softPeach());
        content.addView(about, matchWrap(14));
        about.addView(text("NV-CAT v" + appVersion(), 17, fg(), true));
        about.addView(text("Player embutido H.264/H.265 (MediaCodec), PTZ ONVIF, "
                + "gravação NVR com identidade por MAC + prova de senha DESCRIBE.\n"
                + "Áudio ao vivo ainda não entra nesta versão.\nBy @thianmatos",
                14, muted(), false));
    }

    // ---------- Escolha de armazenamento (sistema do Meu Android NAS) ----------
    private void buildStoragePicker(LinearLayout storageBox) {
        storageBox.addView(iconTitle(R.drawable.ic_floppy, "Armazenamento das gravações"));
        storageBox.addView(text("Recomendado: pasta pública Download/Gravações NV-CAT, "
                + "fácil de achar em " + PublicStorage.HUMAN_PATH + ". "
                + "MicroSD/pendrive/HD gravam na pasta do app do volume "
                + "(limite do Android).",
                14, muted(), false));
        storageBox.addView(text("Atual: " + NvrService.storageLabel(this),
                14, fg(), true), matchWrap(10));
        if (NvrService.publicMode(this))
            storageBox.addView(exactPathLine(PublicStorage.ROOT_PATH, fg()));
        else
            storageBox.addView(pathLine(recordingsRoot().getAbsolutePath(), fg()));
        storageBox.addView(text("Livre: " + storageFreeLabel(), 14, fg(), true));

        final String mode = NvrService.storageMode(this);
        final List<NvrService.Volume> volumes = NvrService.storageVolumes(this);
        if (PublicStorage.supported()) {
            boolean pubSelected = NvrService.MODE_PUBLIC.equals(mode);
            Button pub = pillButton((pubSelected ? "Selecionado: " : "")
                    + "Pasta pública Download/Gravações NV-CAT (recomendado)"
                    + "\nFácil de achar: " + PublicStorage.HUMAN_PATH
                    + "\n" + PublicStorage.ROOT_PATH,
                    pubSelected ? Color.BLACK : softGreen(),
                    pubSelected ? Color.WHITE : fg());
            pub.setTag("storage_public");
            pub.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
            pub.setTextSize(14 * tvTextScale());
            pub.setMaxLines(3);
            pub.setEllipsize(TextUtils.TruncateAt.END);
            pub.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View view) {
                    chooseStorage(NvrService.MODE_PUBLIC,
                            volumes.isEmpty() ? null : volumes.get(0));
                }
            });
            LinearLayout.LayoutParams pp = matchWrap(10);
            pp.height = dp(76);
            storageBox.addView(pub, pp);
        }
        boolean hasRemovable = false;
        for (NvrService.Volume v : volumes) if (v.removable) hasRemovable = true;

        for (final NvrService.Volume v : volumes) {
            boolean selected = v.removable
                    ? (NvrService.MODE_VOLUME.equals(mode)
                            && v.base.getAbsolutePath().equals(
                                    prefs().getString("storage_path", "")))
                    : NvrService.MODE_INTERNAL.equals(mode);
            String label = (selected ? "Selecionado: " : "") + v.label
                    + "\n" + NvrService.formatBytes(v.freeBytes) + " livres de "
                    + NvrService.formatBytes(v.totalBytes)
                    + (v.mounted ? "" : " · não montado")
                    + "\n" + shortPath(v.recordingsDir().getAbsolutePath());
            Button option = pillButton(label, selected ? Color.BLACK : softBlue(),
                    selected ? Color.WHITE : fg());
            option.setTag("storage_" + v.base.getAbsolutePath());
            option.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
            option.setTextSize(14 * tvTextScale());
            option.setMaxLines(3);
            option.setEllipsize(TextUtils.TruncateAt.END);
            option.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View view) {
                    chooseStorage(v.removable ? NvrService.MODE_VOLUME
                            : NvrService.MODE_INTERNAL, v);
                }
            });
            LinearLayout.LayoutParams op = matchWrap(10);
            op.height = dp(76);
            storageBox.addView(option, op);
        }

        if (!hasRemovable) {
            Button none = pillButton("Removível (microSD/pendrive/HD)\n"
                    + "Nenhum conectado agora — conecte e toque em Atualizar lista.",
                    softPink(), fg());
            none.setTag("storage_none");
            none.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
            none.setTextSize(14 * tvTextScale());
            none.setMaxLines(2);
            none.setEllipsize(TextUtils.TruncateAt.END);
            none.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    toast("Nenhum armazenamento removível conectado agora.");
                }
            });
            LinearLayout.LayoutParams np = matchWrap(10);
            np.height = dp(64);
            storageBox.addView(none, np);
        }

        boolean allSelected = NvrService.MODE_ALL.equals(mode);
        long freeAll = 0, totalAll = 0;
        for (NvrService.Volume v : volumes) { freeAll += v.freeBytes; totalAll += v.totalBytes; }
        Button all = pillButton((allSelected ? "Selecionado: " : "") + "Todos os armazenamentos"
                + "\nGrava no volume com mais espaço livre; reproduz de todos."
                + "\n" + NvrService.formatBytes(freeAll) + " livres de "
                + NvrService.formatBytes(totalAll) + " somando tudo",
                allSelected ? Color.BLACK : softGreen(),
                allSelected ? Color.WHITE : fg());
        all.setTag("storage_all");
        all.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
        all.setTextSize(14 * tvTextScale());
        all.setMaxLines(3);
        all.setEllipsize(TextUtils.TruncateAt.END);
        all.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                chooseStorage(NvrService.MODE_ALL, NvrService.selectedVolume(MainActivity.this));
            }
        });
        LinearLayout.LayoutParams alp = matchWrap(10);
        alp.height = dp(76);
        storageBox.addView(all, alp);

        if (PublicStorage.supported()) {
            storageBox.addView(text("Pasta pública Download/Gravações NV-CAT",
                    15, fg(), true), matchWrap(16));
            storageBox.addView(text("Abrir, copiar o caminho ou trazer as "
                    + "gravações antigas da pasta escondida do app para cá "
                    + "(originais mantidos).", 13, muted(), false));
            addPublicFolderButtons(storageBox);
        }
        Button refresh = oneLine(pillButton("Atualizar lista", softPeach(), fg()), 14);
        setBtnIcon(refresh, R.drawable.ic_rotate, fg());
        refresh.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showScreen(3); }
        });
        storageBox.addView(refresh, matchWrap(12));
        storageBox.addView(text("Trocar não move nem apaga nada e vale na "
                + "próxima vez que ligar a gravação. Gravações antigas "
                + "continuam aparecendo em Gravações.",
                13, muted(), false), matchWrap(12));
    }


    // ---------- Diagnostico / autoteste v0.5 ----------
    private void buildDiagnostics(LinearLayout content) {
        header(content, "Diagnóstico", "Autoteste, sondas e registro copiável");
        addProtocolCard(content);
        LinearLayout box = cardBox(card());
        content.addView(box, matchWrap(16));
        final TextView out = text("Toque em Autoteste. O registro abaixo pode ser copiado "
                + "e colado na conversa.", 14, fg(), false);
        out.setTextIsSelectable(true);
        final EditText probeIp = field(box, "IP para sondar (manual)",
                configuredChannels().isEmpty() ? "" : chIp(configuredChannels().get(0)), false);
        Button self = oneLine(pillButton("Autoteste completo", Color.BLACK, Color.WHITE), 14);
        self.setTag("diag_self");
        setBtnIcon(self, R.drawable.ic_play, Color.WHITE);
        self.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                out.setText("Rodando autoteste…");
                new Thread(new Runnable() {
                    @Override public void run() {
                        StringBuilder sb = new StringBuilder();
                        sb.append("NV-CAT v").append(appVersion()).append(" autoteste\n");
                        sb.append("Android ").append(android.os.Build.VERSION.RELEASE)
                          .append(" sdk=").append(android.os.Build.VERSION.SDK_INT)
                          .append(" ").append(android.os.Build.MODEL).append("\n");
                        String[] perms = {"android.permission.INTERNET",
                            "android.permission.ACCESS_WIFI_STATE",
                            "android.permission.CHANGE_WIFI_MULTICAST_STATE",
                            "android.permission.ACCESS_FINE_LOCATION",
                            "android.permission.POST_NOTIFICATIONS"};
                        for (String p : perms) sb.append(p).append("=")
                            .append(checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
                                    ? "ok" : "FALTA").append("\n");
                        String local = Onvif.localIp(MainActivity.this);
                        sb.append("IP local: ").append(local.isEmpty() ? "NAO LIDO" : local).append("\n");
                        if (!local.isEmpty()) {
                            String gw = local.substring(0, local.lastIndexOf('.') + 1) + "1";
                            sb.append("Gateway provavel ").append(gw).append(" ping TCP 80: ")
                              .append(Onvif.tcpOpen(gw, 80, 800) ? "responde" : "sem resposta")
                              .append("\n");
                        }
                        sb.append("Canais configurados: ").append(configuredChannels()).append("\n");
                        for (int ch : configuredChannels()) {
                            CamRecorder.Session s = CamRecorder.session(ch);
                            sb.append("Canal ").append(ch + 1).append(" ").append(chName(ch))
                              .append(" ip=").append(chIp(ch))
                              .append(" gravar=").append(chRecord(ch))
                              .append(" rodando=").append(s.running)
                              .append(" status=").append(s.status).append("\n");
                        }
                        sb.append("Armazenamento: ").append(NvrService.storageLabel(MainActivity.this))
                          .append(" livre=").append(storageFreeLabel()).append("\n");
                        sb.append("Gravacoes encontradas: ").append(listRecordings().size()).append("\n");
                        final String result = sb.toString();
                        DiagLog.log(result);
                        handler.post(new Runnable() {
                            @Override public void run() { out.setText(result); }
                        });
                    }
                }).start();
            }
        });
        box.addView(self, matchWrap(6));
        Button probe = oneLine(pillButton("Sondar IP (ONVIF 5000 + RTSP 554)", softBlue(), fg()), 13);
        probe.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                final String ipV = probeIp.getText().toString().trim();
                if (ipV.isEmpty()) { toast("Digite o IP da câmera."); return; }
                out.setText("Sondando " + ipV + "…");
                new Thread(new Runnable() {
                    @Override public void run() {
                        int ch = configuredChannels().isEmpty() ? 0 : configuredChannels().get(0);
                        final String r = Onvif.diagnose(ipV, chUser(ch), chPass(ch), chMac(ch));
                        DiagLog.log("Sonda " + ipV + ":\n" + r);
                        handler.post(new Runnable() {
                            @Override public void run() { out.setText(r); }
                        });
                    }
                }).start();
            }
        });
        box.addView(probe, matchWrap(10));
        Button discover2 = oneLine(pillButton("Descobrir câmeras agora", softGreen(), fg()), 14);
        setBtnIcon(discover2, R.drawable.ic_search, fg());
        discover2.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                out.setText("Descobrindo…");
                Onvif.discover(MainActivity.this, probeIp.getText().toString().trim(),
                        new Onvif.DiscoverCallback() {
                            @Override public void onLog(final String line) {
                                DiagLog.log(line);
                                handler.post(new Runnable() {
                                    @Override public void run() {
                                        out.setText(out.getText() + "\n" + line);
                                    }
                                });
                            }
                            @Override public void onFound(final List<String> ips) {
                                handler.post(new Runnable() {
                                    @Override public void run() {
                                        out.setText(out.getText() + "\nEncontradas: " + ips);
                                        if (!ips.isEmpty()) probeIp.setText(ips.get(0));
                                    }
                                });
                            }
                        });
            }
        });
        box.addView(discover2, matchWrap(10));
        box.addView(out, matchWrap(12));
        LinearLayout logBox = cardBox(card());
        content.addView(logBox, matchWrap(14));
        logBox.addView(text("Registro (log)", 17, fg(), true));
        String logTail = DiagLog.all();
        if (logTail.length() > 40000)
            logTail = "…(inicio cortado na tela; Copiar leva tudo)\n"
                    + logTail.substring(logTail.length() - 40000);
        final TextView logView = text(logTail.isEmpty() ? "(vazio)" : logTail,
                12, muted(), false);
        logView.setTextIsSelectable(true);
        logView.setTypeface(Typeface.MONOSPACE);
        logBox.addView(logView, matchWrap(8));
        Button copy = oneLine(pillButton("Copiar registro", Color.BLACK, Color.WHITE), 14);
        copy.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String all = DiagLog.all();
                for (int ch : configuredChannels())
                    all += "\n--- canal " + (ch + 1) + " ---\n" + CamRecorder.log(ch);
                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                cm.setPrimaryClip(ClipData.newPlainText("NV-CAT log", all));
                toast("Registro copiado (" + all.length() + " caracteres). Cole na conversa.");
            }
        });
        logBox.addView(copy, matchWrap(10));
        Button share = oneLine(pillButton("Compartilhar registro", softBlue(), fg()), 14);
        share.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Intent i = new Intent(Intent.ACTION_SEND);
                i.setType("text/plain");
                i.putExtra(Intent.EXTRA_TEXT, DiagLog.all());
                startActivity(Intent.createChooser(i, "Compartilhar registro NV-CAT"));
            }
        });
        logBox.addView(share, matchWrap(10));
        Button refresh = oneLine(pillButton("Atualizar registro", softPeach(), fg()), 14);
        setBtnIcon(refresh, R.drawable.ic_rotate, fg());
        refresh.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showScreen(7); }
        });
        logBox.addView(refresh, matchWrap(10));
    }


    // Botoes da pasta publica: abrir no gerenciador, copiar o
    // caminho exato e copiar as gravacoes antigas (migracao).
    private void addPublicFolderButtons(LinearLayout box) {
        Button open = oneLine(pillButton("Abrir pasta Download/Gravações NV-CAT",
                softGreen(), fg()), 14);
        open.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openPublicFolder(); }
        });
        box.addView(open, matchWrap(10));
        Button copy = oneLine(pillButton("Copiar caminho da pasta",
                softBlue(), fg()), 14);
        copy.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                cm.setPrimaryClip(ClipData.newPlainText("NV-CAT pasta",
                        PublicStorage.ROOT_PATH));
                toast("Caminho copiado: " + PublicStorage.ROOT_PATH);
            }
        });
        box.addView(copy, matchWrap(10));
        Button migrate = oneLine(pillButton(
                "Copiar gravações antigas para Download/Gravações NV-CAT",
                softPeach(), fg()), 13);
        migrate.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { migrateOldRecordings(); }
        });
        box.addView(migrate, matchWrap(10));
    }

    private void openPublicFolder() {
        PublicStorage.ensureReadme(this);
        // Pasta no app Arquivos (DocumentsUI). Se o aparelho recusar,
        // cai para a tela de Downloads e mostra o caminho exato.
        try {
            Uri doc = Uri.parse("content://com.android.externalstorage.documents"
                    + "/document/primary%3ADownload%2FGrava%C3%A7%C3%B5es%20NV-CAT");
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(doc, "vnd.android.document/directory");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(i);
            return;
        } catch (Exception ignored) {}
        try {
            startActivity(new Intent("android.intent.action.VIEW_DOWNLOADS"));
            toast("Abra a pasta NV-CAT dentro de Download.");
            return;
        } catch (Exception ignored) {}
        toast("Procure em " + PublicStorage.HUMAN_PATH
                + " (" + PublicStorage.ROOT_PATH + ")");
    }

    // Migracao/exportacao: copia segmentos (e fotos) das pastas do
    // app/legado para Download/Gravações NV-CAT preservando o protocolo.
    // Cada copia e conferida por tamanho; os originais NAO sao
    // apagados.
    private void migrateOldRecordings() {
        if (!PublicStorage.supported()) {
            toast("Pasta pública precisa de Android 10 ou mais novo.");
            return;
        }
        toast("Copiando gravações antigas para Download/Gravações NV-CAT…");
        new Thread(new Runnable() {
            @Override public void run() {
                PublicStorage.ensureReadme(MainActivity.this);
                List<File> roots = new ArrayList<File>();
                for (NvrService.Volume volume :
                        NvrService.recordingVolumes(MainActivity.this)) {
                    roots.add(volume.recordingsDir());
                    roots.add(new File(volume.base, "MeuAndroidCam"));
                }
                int copied = 0, skipped = 0, failed = 0;
                java.util.Set<String> seen = new java.util.HashSet<String>();
                for (File root : roots) {
                    List<File> files = new ArrayList<File>();
                    StorageProtocol.scanSegments(root, files, 0);
                    scanPhotos(root, files, 0);
                    for (File f : files) {
                        String key;
                        try { key = f.getCanonicalPath(); }
                        catch (Exception e) { key = f.getAbsolutePath(); }
                        if (!seen.add(key)) continue;
                        String rel = PublicStorage.relativeDirFor(f);
                        PublicStorage.Entry existing =
                                PublicStorage.find(MainActivity.this, rel, f.getName());
                        if (existing != null && existing.size == f.length()) {
                            skipped++;
                            continue;
                        }
                        String mime = f.getName().toLowerCase(Locale.US)
                                .endsWith(".jpg") ? "image/jpeg" : "video/mp4";
                        PublicStorage.Entry pub = PublicStorage.publish(
                                MainActivity.this, f, rel, mime);
                        if (pub != null && pub.size == f.length()) copied++;
                        else failed++;
                    }
                }
                // Pasta publica antiga Download/NV-CAT -> nova,
                // via Uri (caminho cru pode ser bloqueado).
                for (PublicStorage.Entry e :
                        PublicStorage.queryAll(MainActivity.this)) {
                    String rel = e.relPath.endsWith("/") ? e.relPath
                            : e.relPath + "/";
                    if (!rel.startsWith(PublicStorage.OLD_ROOT_REL + "/"))
                        continue;
                    String lower = e.name.toLowerCase(Locale.US);
                    if (!lower.endsWith(".mp4") && !lower.endsWith(".jpg"))
                        continue;
                    if (PublicStorage.copyOldEntryToNew(
                            MainActivity.this, e)) copied++;
                    else failed++;
                }
                final String msg = "Cópia para Download/Gravações NV-CAT: " + copied
                        + " copiado(s), " + skipped + " já estava(m) lá, "
                        + failed + " falha(s). Originais mantidos. Pasta: "
                        + PublicStorage.ROOT_PATH;
                DiagLog.log(msg);
                handler.post(new Runnable() {
                    @Override public void run() {
                        toast(msg);
                        if (screen == 2 || screen == 3) showScreen(screen);
                    }
                });
            }
        }).start();
    }

    private void scanPhotos(File root, List<File> out, int depth) {
        if (root == null || depth > 6) return;
        File[] files = root.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isDirectory()) scanPhotos(f, out, depth + 1);
            else if (f.getName().toLowerCase(Locale.US).endsWith(".jpg")
                    && f.length() >= 1024) out.add(f);
        }
    }

    private void chooseStorage(final String mode, final NvrService.Volume volume) {
        // Teste de escrita fora da thread da tela (volume USB pode demorar).
        toast("Testando o armazenamento…");
        new Thread(new Runnable() {
            @Override public void run() {
                final boolean ok = NvrService.MODE_PUBLIC.equals(mode)
                        ? PublicStorage.ensureReadme(MainActivity.this)
                        : (volume != null && NvrService.probeWritable(volume));
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (!ok) {
                            toast("Não consegui gravar nesse armazenamento. "
                                    + "Confira se ele está conectado/montado e tente de novo.");
                            return;
                        }
                        NvrService.setStorageChoice(MainActivity.this, mode, volume);
                        toast("Armazenamento alterado: " + NvrService.storageLabel(MainActivity.this)
                                + (NvrService.MODE_PUBLIC.equals(mode)
                                        ? ". Pasta: " + PublicStorage.ROOT_PATH
                                                + " (" + PublicStorage.HUMAN_PATH + ")."
                                        : ". Vale na próxima vez que ligar a gravação; "
                                                + "as gravações antigas ficam onde estão."));
                        if (screen == 3) showScreen(3);
                    }
                });
            }
        }).start();
    }
}
