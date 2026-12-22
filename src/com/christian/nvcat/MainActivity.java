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
import android.widget.SeekBar;
import android.view.TextureView;
import android.graphics.SurfaceTexture;
import android.view.Surface;
import android.media.MediaActionSound;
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
    private int screen = 0; // 0 inicio, 1 ao vivo, 2 gravacoes, 3 ajustes, 4 canal, 5 fullscreen, 6 playback, 7 diagnostico, 8 galeria, 9 trecho da galeria, 10 foto da galeria em tela cheia
    private int editChannel = -1;
    private int liveChannel = -1;
    private String playbackPath = "";
    private long playbackSegStartMs = 0;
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
    // Galeria NV-CAT (v0.58-teste): fotos ao vivo e trechos
    // exportados em pastas proprias visiveis na galeria do
    // aparelho; icone animado da foto voa do botao ao centro e
    // abre a foto na galeria do app ao tocar.
    private int galleryFilter = 0; // 0 tudo, 1 fotos, 2 trechos
    private List<PublicStorage.GalleryItem> galleryItems = null;
    // v0.69-teste: selecao multipla da galeria (pressionar e
    // segurar vibra e entra no modo com o item ja selecionado).
    private boolean gallerySelecting = false;
    private final java.util.Set<String> gallerySelected =
            new java.util.HashSet<String>();
    private final java.util.Map<String, View> galleryCellViews =
            new java.util.HashMap<String, View>();
    private final java.util.Map<String, TextView> galleryCheckViews =
            new java.util.HashMap<String, TextView>();
    private TextView gallerySelCount = null;
    private Button gallerySelDelete = null;
    private PublicStorage.GalleryItem galleryViewerItem = null;
    // v0.79-teste: trecho em tela cheia igual a foto; posicao e
    // pausa preservadas ao entrar/sair da tela cheia.
    private long galleryClipResumeMs = 0;
    private boolean galleryClipResumePaused = false;
    private boolean galleryClipEnded = false;
    private String galleryClipResumeUri = "";
    private final java.util.Map<String, Bitmap> galleryThumbs =
            new java.util.HashMap<String, Bitmap>();
    private ImageView photoFlyIcon = null;
    // v0.65-teste: enquanto a foto salva, polaroide imprimindo
    // (foto saindo da camera em loop) no lugar do icone clicavel.
    private View photoFlyBox = null;
    private PublicStorage.GalleryItem photoFlyItem = null;
    // v0.67: salvamento rapido trocava a polaroide pelo icone
    // antes dela ser vista (print 07:38: icone da galeria com o
    // toast 'Salvando foto...' ainda na tela). Tempo minimo
    // visivel da polaroide + item pendente ate a troca.
    private long photoFlyStartedAt = 0;
    private PublicStorage.GalleryItem photoFlyPending = null;
    private boolean photoFlyOpenWhenReady = false;
    private Runnable photoFlyDismiss = null;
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
    // v1.08-teste: DATE_MODIFIED do MediaStore por caminho. E o
    // horario em que o segmento fechou -- o fim REAL dele na
    // linha do tempo (segmento parcial de 33s nao vira 63s).
    private final java.util.Map<String, Long> publicModified =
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
    private final java.util.Map<Integer, TextView> channelTeimosaViews =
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
    // Aviso de atualizacao dentro do app (pedido do Christian,
    // 15/12): faixa discreta abaixo do cabecalho ao abrir, sem
    // precisar tocar no logo e sem perturbar a gravacao (so
    // interface; rede continua no maximo 1x/dia e o aviso usa
    // o resultado guardado).
    private LinearLayout updateBanner;
    private TextView updateBannerText;
    private boolean updateBannerDismissed = false;
    private long lastProbeAt = 0;

    // ---------- tema / paleta pastel ----------
    private SharedPreferences prefs() { return getSharedPreferences(PREFS, MODE_PRIVATE); }
    private String appVersion() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (Exception e) { return "0.23"; }
    }
    // Atualizacao como testemunha (18/12/2026, ordem do Christian):
    // ao procurar atualizacao, a copia se apresenta so com versao +
    // canal de distribuicao. Sem login, sem dado pessoal, sem
    // localizacao, sem camera/gravacao. Copias de outro canal
    // (kit, entrega direta) mudam so esta constante no build.
    static final String CANAL_DISTRIBUICAO = "github-publico";
    private String testemunhaUserAgent() {
        return "NV-CAT/" + appVersion() + " (Android)";
    }
    // Coleta da testemunha (18/12/2026, autorizacao do Christian):
    // na checagem de atualizacao, apresenta so app + versao + canal
    // ao painel privado dele. Sem login/dado pessoal/localizacao/
    // camera/gravacao. Falha e silenciosa: nunca quebra a
    // atualizacao nem o app.

    // Controle de distribuicao (18/12/2026, ordem do Christian):
    // dispositivo unico sem guardar informacao. A chave local
    // (MAC se legivel, senao identificador estavel permitido,
    // senao chave gerada e guardada so neste aparelho) nunca
    // sai do aparelho. So vai codigo embaralhado sem volta
    // (HMAC) + app + versao + canal, na checagem de atualizacao.
    private static final String AVISO_DISTRIBUICAO =
            "Controle de distribuição\n\nPra saber a procedência das cópias do NV-CAT e evitar distribuição irregular, ao procurar atualização o aplicativo envia só o nome do aplicativo, a versão, o canal de onde a cópia veio e um código embaralhado do aparelho.\n\nEsse código não é o MAC, não é nome, não é e-mail e não é localização. Ele serve só pra reconhecer que é o mesmo aparelho procurando de novo, ou um aparelho novo usando uma cópia compartilhada.\n\nNenhuma imagem, gravação, câmera ou senha sai do seu aparelho por esse controle. A procura de atualização é automática uma vez por dia, e é nela que essa apresentação acontece.";
    // Aviso aprovado pelo Christian (19/12/2026) pra proxima
    // atualizacao: um card so, claro/escuro na paleta do app,
    // simbolo exato dele, riscos em negrito, botao Entendi.
    private static final String AVISO_OFICIAL_TITULO =
            "Baixe só o oficial";
    private static final String AVISO_OFICIAL =
            "Baixe o NV-CAT sempre da página oficial no GitHub.\n\n"
            + "Baixar de fora pode significar instalar uma "
            + "**cópia alterada**. Ela pode **coletar seus dados**, "
            + "**copiar suas gravações**, **assistir suas câmeras "
            + "ao vivo**, **pegar as senhas das câmeras**, "
            + "**apagar gravações** e **usar seu aparelho para "
            + "outras coisas** sem você perceber.\n\n"
            + "**Se alguém te mandou o APK por fora, apague e "
            + "baixe do oficial.**";
    private android.text.SpannableString avisoOficialTexto() {
        String raw = AVISO_OFICIAL;
        StringBuilder limpo = new StringBuilder();
        java.util.List<int[]> negritos = new java.util.ArrayList<int[]>();
        int i = 0;
        while (i < raw.length()) {
            if (raw.startsWith("**", i)) {
                int fim = raw.indexOf("**", i + 2);
                if (fim > i) {
                    int ini = limpo.length();
                    limpo.append(raw.substring(i + 2, fim));
                    negritos.add(new int[]{ini, limpo.length()});
                    i = fim + 2;
                    continue;
                }
            }
            limpo.append(raw.charAt(i++));
        }
        android.text.SpannableString sp =
                new android.text.SpannableString(limpo.toString());
        for (int[] n : negritos)
            sp.setSpan(new android.text.style.StyleSpan(
                    android.graphics.Typeface.BOLD), n[0], n[1],
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return sp;
    }
    private void mostrarAvisoOficial() {
        final android.app.Dialog dlg = new android.app.Dialog(this);
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout cardV = new LinearLayout(this);
        cardV.setOrientation(LinearLayout.VERTICAL);
        cardV.setBackground(rounded(card(), 28));
        cardV.setPadding(dp(22), dp(20), dp(22), dp(20));
        ImageView img = new ImageView(this);
        img.setImageResource(R.drawable.aviso_baixe_oficial);
        img.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(110), dp(110));
        ilp.gravity = android.view.Gravity.CENTER_HORIZONTAL;
        cardV.addView(img, ilp);
        TextView titulo = text(AVISO_OFICIAL_TITULO, 21, fg(), true);
        titulo.setGravity(android.view.Gravity.CENTER);
        titulo.setPadding(0, dp(10), 0, dp(8));
        cardV.addView(titulo);
        TextView corpo = text("", 15, muted(), false);
        corpo.setText(avisoOficialTexto());
        corpo.setLineSpacing(0, 1.3f);
        cardV.addView(corpo);
        Button entendi = pillButton("Entendi", fg(), card());
        LinearLayout.LayoutParams blp = matchWrap(16);
        cardV.addView(entendi, blp);
        entendi.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { dlg.dismiss(); }
        });
        ScrollView scroll = new ScrollView(this);
        scroll.addView(cardV);
        dlg.setContentView(scroll);
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(
                    new android.graphics.drawable.ColorDrawable(
                            android.graphics.Color.TRANSPARENT));
            int w = Math.min(dp(520),
                    (int) (getResources().getDisplayMetrics().widthPixels * 0.92f));
            dlg.getWindow().setLayout(w,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dlg.show();
    }
    private String chaveLocalDispositivo() {
        try {
            String[] ifs = {"wlan0", "eth0"};
            for (String nome : ifs) {
                java.net.NetworkInterface ni =
                        java.net.NetworkInterface.getByName(nome);
                if (ni == null) continue;
                byte[] mac = ni.getHardwareAddress();
                if (mac == null || mac.length < 6) continue;
                StringBuilder sb = new StringBuilder();
                boolean zerado = true;
                for (byte b : mac) {
                    sb.append(String.format("%02x", b & 0xff));
                    if (b != 0) zerado = false;
                }
                String hex = sb.toString();
                if (!zerado && !"020000000000".equals(hex))
                    return "mac:" + hex;
            }
        } catch (Exception ignored) {}
        try {
            String aid = Settings.Secure.getString(getContentResolver(),
                    Settings.Secure.ANDROID_ID);
            if (aid != null && aid.length() >= 8
                    && !"9774d56d682e549c".equals(aid))
                return "aid:" + aid;
        } catch (Exception ignored) {}
        String guardada = prefs().getString("dispositivo_chave_local", null);
        if (guardada == null) {
            guardada = "uuid:" + java.util.UUID.randomUUID().toString();
            prefs().edit().putString("dispositivo_chave_local", guardada).apply();
        }
        return guardada;
    }
    private String hmacHex(String chave, String msg) {
        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(
                    chave.getBytes("UTF-8"), "HmacSHA256"));
            byte[] out = mac.doFinal(msg.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : out) sb.append(String.format("%02x", b & 0xff));
            return sb.toString();
        } catch (Exception e) { return null; }
    }
    private String codigoDispositivo() {
        return hmacHex("nvcat-controle-distribuicao-v1-by-thianmatos",
                chaveLocalDispositivo());
    }
    private void pingTestemunha() {
        // Copia sem assinatura oficial nao se apresenta como
        // oficial (18/12/2026). App continua funcionando igual.
        if (!AssinaturaOficial.oficial(this)) {
            DiagLog.log("Assinatura: copia sem assinatura oficial, "
                    + "apresentacao nao enviada.");
            return;
        }
        try {
            String dispositivo = codigoDispositivo();
            HttpURLConnection c = (HttpURLConnection) new URL(
                    "https://nvcat-monitor.matoschristian682.workers.dev/ping")
                    .openConnection();
            c.setConnectTimeout(5000);
            c.setReadTimeout(5000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("User-Agent", testemunhaUserAgent());
            String corpo = "{\"app\":\"gravador\",\"versao\":\""
                    + appVersion() + "\",\"canal\":\""
                    + CANAL_DISTRIBUICAO + "\""
                    + (dispositivo != null
                        ? ",\"dispositivo\":\"" + dispositivo + "\"" : "")
                    + "}";
            java.io.OutputStream out = c.getOutputStream();
            out.write(corpo.getBytes("UTF-8"));
            out.close();
            int code = c.getResponseCode();
            String resposta = "";
            try {
                java.io.InputStream in = code >= 200 && code < 300
                        ? c.getInputStream() : c.getErrorStream();
                if (in != null) {
                    byte[] buf = new byte[4096];
                    int n = in.read(buf);
                    if (n > 0) resposta = new String(buf, 0, n, "UTF-8");
                    in.close();
                }
            } catch (Exception ignored) {}
            DiagLog.log("Testemunha: ping canal=" + CANAL_DISTRIBUICAO
                    + " http=" + code + " dispositivo="
                    + (dispositivo != null ? "codigo" : "sem-codigo"));
            c.disconnect();
            // Desafio de prova: o painel solta um desafio e so
            // quem tem a chave local destrava a resposta. A chave
            // e o MAC nunca saem do aparelho; vai so a resposta
            // embaralhada. Falha silenciosa, nunca quebra nada.
            if (dispositivo != null && resposta.contains("\"desafio\"")) {
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("\"desafio\"\\s*:\\s*\"([a-f0-9]{16,64})\"")
                        .matcher(resposta);
                if (m.find()) {
                    String prova = hmacHex(dispositivo, m.group(1));
                    if (prova != null) {
                        HttpURLConnection c2 = (HttpURLConnection) new URL(
                                "https://nvcat-monitor.matoschristian682.workers.dev/prova")
                                .openConnection();
                        c2.setConnectTimeout(5000);
                        c2.setReadTimeout(5000);
                        c2.setRequestMethod("POST");
                        c2.setDoOutput(true);
                        c2.setRequestProperty("Content-Type", "application/json");
                        c2.setRequestProperty("Accept", "application/json");
                        c2.setRequestProperty("User-Agent", testemunhaUserAgent());
                        String corpo2 = "{\"app\":\"gravador\",\"versao\":\""
                                + appVersion() + "\",\"canal\":\""
                                + CANAL_DISTRIBUICAO
                                + "\",\"dispositivo\":\"" + dispositivo
                                + "\",\"resposta\":\"" + prova + "\"}";
                        java.io.OutputStream out2 = c2.getOutputStream();
                        out2.write(corpo2.getBytes("UTF-8"));
                        out2.close();
                        DiagLog.log("Testemunha: prova http="
                                + c2.getResponseCode());
                        c2.disconnect();
                    }
                }
            }
        } catch (Exception e) {
            DiagLog.log("Testemunha: ping falhou (silencioso): "
                    + e.getMessage());
        }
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
        Onvif.ptzRapidStop();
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
    private boolean chConvert(int ch) { return prefs().getBoolean("ch" + ch + "_convert", false); }

    // Autocura teimosa (CamRecorder.maybeAutoHealTeimosa): estado
    // visivel do canal. 0=nada detectado, 1=detectada sem
    // conversao por opt-out manual, 2=detectada sem conversao
    // ainda (autocura liga no proximo segmento fechado),
    // 3=conversao ligada automaticamente, 4=ligada manualmente.
    private int teimosaState(int ch) {
        if (!prefs().getBoolean("ch" + ch + "_teimosa_detected", false))
            return 0;
        if (!chConvert(ch))
            return prefs().getBoolean("ch" + ch + "_teimosa_optout", false)
                    ? 1 : 2;
        return prefs().getBoolean("ch" + ch + "_teimosa_auto", false)
                ? 3 : 4;
    }
    // Home alerta so nos estados 1-3 (sem conversao/automatica);
    // Editar tambem mostra o manual (4), p/ explicar os toggles.
    private String teimosaAlertText(int ch, boolean forEdit) {
        switch (teimosaState(ch)) {
            case 1: return forEdit
                    ? "Atenção: câmera sem quadro-chave detectada, mas a "
                        + "conversão está desligada por você — a gravação "
                        + "pode ficar preta. Ligue \u201cConverter "
                        + "gravação\u201d abaixo para corrigir; enquanto "
                        + "você não ligar, o app não religa sozinho."
                    : "Atenção: câmera sem quadro-chave detectada e "
                        + "conversão desligada por você — a gravação pode "
                        + "ficar preta. Ligue em Editar.";
            case 2: return forEdit
                    ? "Atenção: câmera sem quadro-chave detectada e "
                        + "conversão ainda desligada — a gravação pode "
                        + "ficar preta. O app liga sozinho no próximo "
                        + "segmento fechado, ou ligue \u201cConverter "
                        + "gravação\u201d abaixo."
                    : "Atenção: câmera sem quadro-chave detectada e "
                        + "conversão ainda desligada — a gravação pode "
                        + "ficar preta. Será ligada automaticamente no "
                        + "próximo segmento fechado, ou ligue em Editar.";
            case 3: return forEdit
                    ? "Câmera sem quadro-chave detectada — conversão "
                        + "ligada automaticamente pelo NV-CAT. Para "
                        + "desligar, use os interruptores abaixo: "
                        + "desligar na mão impede o app de religar "
                        + "sozinho."
                    : "Câmera sem quadro-chave detectada — conversão "
                        + "ligada automaticamente pelo NV-CAT.";
            case 4: return forEdit
                    ? "Câmera sem quadro-chave detectada — conversão "
                        + "ligada manualmente."
                    : "";
            default: return "";
        }
    }
    private int teimosaAlertColor(int ch) {
        int st = teimosaState(ch);
        if (st == 1 || st == 2) return softPink();
        if (st == 3) return softPeach();
        return softBlue();
    }
    // Faixa/alerta que quebra linha e cresce com a fonte: nada
    // de altura fixa nem texto cortado em tela estreita.
    private TextView teimosaAlertView(int ch, boolean forEdit) {
        String msg = teimosaAlertText(ch, forEdit);
        TextView v = text(msg, 13, fg(), true);
        v.setPadding(dp(12), dp(10), dp(12), dp(10));
        v.setBackground(rounded(teimosaAlertColor(ch), 16));
        if (msg.isEmpty()) v.setVisibility(View.GONE);
        return v;
    }
    private List<Integer> configuredChannels() {
        List<Integer> out = new ArrayList<Integer>();
        for (int i = 0; i < CamRecorder.MAX_CHANNELS; i++) if (chConfigured(i)) out.add(i);
        return out;
    }

    // v1.22: por que o processo anterior morreu (Android 11+).
    // Responde "o app fechou sozinho" sem depender do registro:
    // LOW_MEMORY, CRASH, ANR, USER_REQUESTED, SIGNALED etc.
    private void logMotivoFechamentoAnterior() {
        if (android.os.Build.VERSION.SDK_INT < 30) return;
        try {
            android.app.ActivityManager am = (android.app.ActivityManager)
                    getSystemService(ACTIVITY_SERVICE);
            java.util.List<android.app.ApplicationExitInfo> lista =
                    am.getHistoricalProcessExitReasons(getPackageName(), 0, 3);
            for (android.app.ApplicationExitInfo info : lista) {
                DiagLog.log("Fechamento anterior: motivo=" + info.getReason()
                        + " (" + nomeMotivoSaida(info.getReason()) + ")"
                        + " status=" + info.getStatus()
                        + " importancia=" + info.getImportance()
                        + " rss=" + (info.getRss() / 1024) + "KB"
                        + " pss=" + (info.getPss() / 1024) + "KB"
                        + " quando=" + new java.text.SimpleDateFormat(
                                "dd/MM HH:mm:ss", java.util.Locale.US)
                                .format(new java.util.Date(info.getTimestamp()))
                        + " desc=" + info.getDescription());
            }
        } catch (Exception e) {
            DiagLog.log("Fechamento anterior: nao consegui ler (" + e + ")");
        }
    }

    private static String nomeMotivoSaida(int r) {
        switch (r) {
            case android.app.ApplicationExitInfo.REASON_EXIT_SELF: return "saiu sozinho";
            case android.app.ApplicationExitInfo.REASON_SIGNALED: return "morto por sinal";
            case android.app.ApplicationExitInfo.REASON_LOW_MEMORY: return "FALTA DE MEMORIA";
            case android.app.ApplicationExitInfo.REASON_CRASH: return "CRASH";
            case android.app.ApplicationExitInfo.REASON_CRASH_NATIVE: return "CRASH nativo";
            case android.app.ApplicationExitInfo.REASON_ANR: return "ANR (travou)";
            case android.app.ApplicationExitInfo.REASON_INITIALIZATION_FAILURE: return "falha ao iniciar";
            case android.app.ApplicationExitInfo.REASON_PERMISSION_CHANGE: return "permissao mudou";
            case android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE: return "uso excessivo de recurso";
            case android.app.ApplicationExitInfo.REASON_USER_REQUESTED: return "usuario fechou";
            case android.app.ApplicationExitInfo.REASON_USER_STOPPED: return "usuario forcou parada";
            case android.app.ApplicationExitInfo.REASON_DEPENDENCY_DIED: return "dependencia morreu";
            case android.app.ApplicationExitInfo.REASON_OTHER: return "outro";
            default: return "codigo " + r;
        }
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        DiagLog.init(this);
        // Primeira abertura apos atualizar: avisa "Atualizacao
        // concluida" se os outros caminhos nao avisaram.
        UpdateNotify.checkOnLaunch(this);
        cleanupUpdateCache(); // anti-loop: nada de atualizacao acumula
        MemProfile.init(this);
        logMotivoFechamentoAnterior();
        // Som de fotografia pre-carregado (load assincrono).
        try {
            shutterSound = new MediaActionSound();
            shutterSound.load(MediaActionSound.SHUTTER_CLICK);
        } catch (Exception ignored) {}
        DiagLog.log("NV-CAT v" + appVersion() + " abriu canal=" + CANAL_DISTRIBUICAO + ". Android " + android.os.Build.VERSION.RELEASE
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
        handleDriveRedirect(getIntent());
        DriveStorage.kick(this);
        // v1.12-teste: site local (desligado por padrao; so ouve
        // se ligado + senha nos Ajustes) + heartbeat de presenca.
        LocalSiteServer.sync(this);
        // Prototipo ao vivo fase 1: ouvinte de pedidos (a
        // transmissao so liga sob demanda, ver LiveServer).
        LiveServer.ensureListening(this);
        // Fase 2 / v1.71: motor isolado em :vpn e guarda de
        // atualizacao (nada religa sozinho na 1a abertura).
        // Abrir o app nunca depende do motor: sync protegido.
        try {
            LiveVpn.crumb(this, "app abriu v" + appVersion());
            LiveVpn.sync(this);
        } catch (Throwable t) {
            DiagLog.log("Ao vivo de fora: sync na abertura "
                    + "falhou sem derrubar o app: " + t);
        }
        DriveStorage.startPresenceHeartbeat(this);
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
        handler.postDelayed(alarmPopupTick, 2500);
        // Monitor do alarme sempre vivo com o app aberto (oficial:
        // so canais gravando; teste: configurados, gravando ou
        // nao). Campo 17/12: camera cadastrada depois da abertura
        // nunca entrava no monitoramento porque o servico nao
        // tinha sido iniciado.
        CameraAlarm.start(this);
        if (CameraAlarm.testBuild(this) && CameraAlarm.enabled(this)
                && CameraAlarm.hasConfigured(this)) {
            try { NvrService.startAll(this); } catch (Exception ignored) {}
        }
        // Verificacao silenciosa no maximo 1x/dia, depois do splash,
        // + agendamento periodico diario (18/12, ordem do Christian):
        // mesmo com o app fechado/gravando 24h, 1x/dia ele procura
        // atualizacao e se apresenta. Manual pelo logo continua.
        UpdateCheckReceiver.agendar(this);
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
        for (int i = 0; i < perms.length; i++)
            if ("android.permission.POST_NOTIFICATIONS".equals(perms[i]))
                UpdateNotify.onNotificationPermissionResult(this,
                        res[i] == PackageManager.PERMISSION_GRANTED);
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

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleDriveRedirect(intent);
    }

    // v1.06-teste: retorno do login Google (esquema reverso do client ID).
    private void handleDriveRedirect(Intent intent) {
        if (intent == null || !DriveStorage.isRedirect(intent.getData()))
            return;
        final Uri uri = intent.getData();
        toast("Concluindo login Google…");
        new Thread(new Runnable() {
            @Override public void run() {
                final String error =
                        DriveStorage.handleRedirect(MainActivity.this, uri);
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (error != null) toast(error);
                        else toast("Google Drive conectado"
                                + (DriveStorage.accountEmail(MainActivity.this)
                                        .isEmpty() ? "."
                                        : ": " + DriveStorage.accountEmail(
                                                MainActivity.this)));
                        if (screen == 3) showScreen(3);
                    }
                });
            }
        }, "nvcat-drive-login").start();
    }

    @Override protected void onResume() {
        super.onResume();
        CameraAlarm.appForeground = true;
        refreshUpdateBanner();
        // Site local: garante o estado pedido nos Ajustes.
        LocalSiteServer.sync(this);
        // Voltou da tela de permissao de instalacao com download
        // pronto: abre o instalador UMA vez. Voltar do
        // instalador em si NAO relanca (loop infinito campo
        // 17/12/2026); o pendente fica no logo/faixa.
        if (aguardandoPermissaoInstalar
                && pendingUpdateFile != null && canInstallPackages()) {
            aguardandoPermissaoInstalar = false;
            launchUpdateInstaller();
        }
        // Voltou das configuracoes do Nao perturbe: se a permissao
        // mudou, remonta os Ajustes pra o estado Permitido/Nao
        // permitido acompanhar (campo 17/12/2026: nao mudava).
        if (screen == 3 && lastDndOk != null
                && lastDndOk != CameraAlarm.dndAccessGranted(this)) {
            showScreen(3);
        }
    }

    @Override protected void onPause() {
        CameraAlarm.appForeground = false;
        super.onPause();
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
        if (getPackageName().endsWith(".teste")) {
            TextView teste = text("Versão teste", 17,
                    Color.rgb(198, 40, 40), true);
            teste.setPadding(dp(18), dp(7), dp(18), dp(7));
            GradientDrawable pill = new GradientDrawable();
            pill.setColor(dark ? Color.rgb(60, 24, 24) : Color.rgb(255, 235, 238));
            pill.setCornerRadius(dp(999));
            pill.setStroke(dp(1), Color.rgb(198, 40, 40));
            teste.setBackground(pill);
            FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            tp.gravity = Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM;
            tp.bottomMargin = dp(96);
            root.addView(teste, tp);
            if (!MemProfile.low()) {
                teste.setAlpha(0f);
                teste.animate().alpha(1f).setStartDelay(450)
                        .setDuration(700).start();
            }
        }
        ImageView credits = new ImageView(this);
        credits.setImageResource(dark ? R.drawable.logo_thianmatos_escuro : R.drawable.logo_thianmatos_claro);
        credits.setAdjustViewBounds(true);
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(dp(92), ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        cp.bottomMargin = dp(28);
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
                // Copia reassinada por terceiros: aviso honesto,
                // app continua funcionando igual (18/12/2026).
                if (!AssinaturaOficial.oficial(MainActivity.this)) {
                    DiagLog.log("Assinatura oficial: nao");
                    new android.app.AlertDialog.Builder(MainActivity.this)
                            .setTitle(AssinaturaOficial.TITULO_AVISO)
                            .setMessage(AssinaturaOficial.AVISO)
                            .setPositiveButton("Entendi", null)
                            .show();
                }
                // Primeira abertura: boas-vindas + tutorial, uma vez so.
                if (!prefs().getBoolean("tutorial_visto", false))
                    showOnboarding(0, 0);
                else {
                    showScreen(0);
                    if (!prefs().getBoolean("aviso_oficial_visto", false)) {
                        prefs().edit().putBoolean(
                                "aviso_oficial_visto", true).apply();
                        mostrarAvisoOficial();
                    } else if (!prefs().getBoolean("aviso_distribuicao_visto", false)) {
                        prefs().edit().putBoolean(
                                "aviso_distribuicao_visto", true).apply();
                        new android.app.AlertDialog.Builder(MainActivity.this)
                                .setTitle("Controle de distribuição")
                                .setMessage(AVISO_DISTRIBUICAO)
                                .setPositiveButton("Entendi", null)
                                .show();
                    }
                }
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
        {"Controle de distribuição", "Controle de distribuição",
         "Procedência das cópias, sem dado pessoal",
         "Pra saber a procedência das cópias do NV-CAT e evitar "
         + "distribuição irregular, ao procurar atualização o aplicativo "
         + "envia só o nome do aplicativo, a versão, o canal de onde a "
         + "cópia veio e um código embaralhado do aparelho.\n\n"
         + "Esse código não é o MAC, não é nome, não é e-mail e não é "
         + "localização. Ele serve só pra reconhecer que é o mesmo "
         + "aparelho procurando de novo, ou um aparelho novo usando uma "
         + "cópia compartilhada.\n\n"
         + "Nenhuma imagem, gravação, câmera ou senha sai do seu "
         + "aparelho por esse controle. A procura de atualização é "
         + "automática uma vez por dia, e é nela que essa "
         + "apresentação acontece."},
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
    // v0.70-teste: vibracao forte e consistente ao ENTRAR no modo
    // de selecao da galeria (pressionar e segurar). O buzz() de
    // 28ms dos toques comuns era fraco demais nesse gesto; os
    // demais toques continuam como estavam.
    private void buzzStrong() {
        try {
            Vibrator v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            if (v == null || !v.hasVibrator()) return;
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                v.vibrate(android.os.VibrationEffect.createOneShot(
                        110, android.os.VibrationEffect.DEFAULT_AMPLITUDE));
            } else {
                v.vibrate(110);
            }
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
                        || screen == 4 || screen == 8 || screen == 9) {
                    tvBackStack.add(screen);
                }
            }
            tvBackNavigating = false;
        }
        // v0.79-teste: painel <-> tela cheia do trecho preserva
        // posicao/pausa (o player e recriado na outra tela).
        if ((screen == 9 && which == 10)
                || (screen == 10 && which == 9))
            captureGalleryClipState();
        stopSegmentPlayer();
        stopLivePlayers();
        screen = which;
        boolean pbFs = which == 6 && playbackFullscreen;
        // v0.61-teste: foto da galeria em tela cheia horizontal.
        boolean galleryFs = which == 10;
        if (!isTv()) {
            if (galleryFs || (which == 6 && playbackFullscreen))
                setRequestedOrientation(
                        ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
            else if (which == 6) setRequestedOrientation(
                    ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
            else setRequestedOrientation(
                    ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        }
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(pbFs || galleryFs ? Color.BLACK : bg());
        if (pbFs || galleryFs) {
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
        if (galleryFs) {
            // Sem ScrollView/nav: foto ocupa a tela inteira e o
            // gesto de pinca/pan e so dela.
            if (galleryViewerItem != null && galleryViewerItem.video)
                buildGalleryClipFullscreen(root);
            else
                buildGalleryPhotoFullscreen(root);
            setContentView(root);
            if (isTv()) {
                killLayoutTransitions(root);
                wireTvFocusOrder(root);
                restoreTvFocus(root, which);
            }
            return;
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
        else if (which == 8) buildGallery(content);
        else if (which == 9) buildGalleryViewer(content);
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
        if (screen == 6 || screen == 8 || screen == 9 || screen == 10) return 2;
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

    // Guarda a atualizacao conhecida para o aviso aparecer
    // ja ao abrir, sem rede (rede so 1x/dia).
    private void cacheUpdateAvailable(String version, long size,
                                      String body, String url,
                                      String name) {
        if (version == null || version.isEmpty()
                || compareVersions(version, appVersion()) <= 0) {
            clearCachedUpdate(); return;
        }
        prefs().edit()
                .putString("update_avail_version", version)
                .putLong("update_avail_size", size)
                .putString("update_avail_body", body == null ? "" : body)
                .putString("update_avail_url", url)
                .putString("update_avail_name", name)
                .apply();
        refreshUpdateBanner();
    }
    private void clearCachedUpdate() {
        prefs().edit().remove("update_avail_version")
                .remove("update_avail_size")
                .remove("update_avail_body")
                .remove("update_avail_url")
                .remove("update_avail_name").apply();
        refreshUpdateBanner();
    }
    private void refreshUpdateBanner() {
        if (updateBanner == null || updateBannerText == null) return;
        // Pendente primeiro: corrige versao guardada (tag velha)
        // pela do arquivo e apaga/limpa se arquivo <= instalada.
        java.io.File pendFile = pendingDownloadedApk();
        String pendVer = pendFile == null ? ""
                : versionFromApkName(pendFile.getName());
        // Cache velho pode guardar a TAG da release (que anda mais
        // rapido que o app) em vez da versao do arquivo oferecido:
        // a faixa ficava para sempre apos atualizar. A versao real
        // e a do nome do asset; corrige/limpa antes de mostrar.
        String availVer = prefs().getString("update_avail_version", "");
        String availName = prefs().getString("update_avail_name", "");
        java.util.regex.Matcher am = java.util.regex.Pattern
                .compile("(?i)\\.v(\\d+\\.\\d+(?:\\.\\d+)?)\\.apk$")
                .matcher(availName);
        if (am.find() && !am.group(1).equals(availVer)) {
            availVer = am.group(1);
            prefs().edit().putString("update_avail_version", availVer).apply();
        }
        if (!availVer.isEmpty()
                && compareVersions(availVer, appVersion()) <= 0) {
            prefs().edit().remove("update_avail_version")
                    .remove("update_avail_size").remove("update_avail_body")
                    .remove("update_avail_url").remove("update_avail_name")
                    .apply();
        }
        boolean baixada = pendFile != null && !pendVer.isEmpty()
                && compareVersions(pendVer, appVersion()) > 0;
        String ver = baixada ? pendVer
                : prefs().getString("update_avail_version", "");
        boolean mostrar = !updateBannerDismissed && !ver.isEmpty()
                && compareVersions(ver, appVersion()) > 0;
        updateBanner.setVisibility(mostrar ? View.VISIBLE : View.GONE);
        if (mostrar) updateBannerText.setText(baixada
                ? "Instalar atualização v" + ver + " (já baixada)"
                : "Atualização disponível: v" + ver
                        + " — toque para atualizar");
    }
    private void onUpdateBannerTap() {
        if (pendingDownloadedApk() != null) { onLogoUpdateTap(); return; }
        String ver = prefs().getString("update_avail_version", "");
        String url = prefs().getString("update_avail_url", "");
        if (ver.isEmpty() || url.isEmpty()
                || compareVersions(ver, appVersion()) <= 0) {
            clearCachedUpdate(); checkForUpdate(true); return;
        }
        showUpdateDialog(ver, prefs().getLong("update_avail_size", 0),
                prefs().getString("update_avail_body", ""), url,
                prefs().getString("update_avail_name", ""));
    }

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
    // Versao real do pendente = a do NOME do arquivo baixado,
    // nunca a guardada (cache velho guardava a TAG da release,
    // maior que o app: faixa presa apos atualizar).
    private String versionFromApkName(String name) {
        if (name == null) return "";
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?i)\\.v(\\d+\\.\\d+(?:\\.\\d+)?)\\.apk$")
                .matcher(name);
        if (m.find()) return m.group(1);
        m = java.util.regex.Pattern
                .compile("(?i)v(\\d+\\.\\d+(?:\\.\\d+)?)")
                .matcher(name);
        return m.find() ? m.group(1) : "";
    }
    // APK com libs nativas so de ABI que este aparelho nao
    // roda e incompativel (instalador recusa). Sem libs
    // nativas = compativel com qualquer ABI.
    private boolean apkCompativel(java.io.File f) {
        java.util.zip.ZipFile zip = null;
        try {
            zip = new java.util.zip.ZipFile(f);
            java.util.Enumeration<? extends java.util.zip.ZipEntry>
                    en = zip.entries();
            boolean temLib = false;
            while (en.hasMoreElements()) {
                String n = en.nextElement().getName();
                if (!n.startsWith("lib/") || !n.endsWith(".so"))
                    continue;
                temLib = true;
                String abi = n.substring(4, n.indexOf('/', 4));
                for (String sup : android.os.Build.SUPPORTED_ABIS)
                    if (sup.equals(abi)) return true;
            }
            return !temLib;
        } catch (Exception e) {
            return false; // corrompido/ilegivel: nao oferece
        } finally {
            try { if (zip != null) zip.close(); }
            catch (Exception ignored) {}
        }
    }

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
        }
        // Sempre a versao do arquivo; a guardada pode ser a tag.
        String fileVer = versionFromApkName(name);
        if (!fileVer.isEmpty()) {
            if (!fileVer.equals(ver))
                prefs().edit().putString("update_pending_version", fileVer)
                        .putString("update_pending_name", name).apply();
            ver = fileVer;
        }
        if (!apkCompativel(f)) {
            // Baixado incompativel com este aparelho (ex.: so
            // arm64 num Android 32-bit): apaga e limpa, senao a
            // faixa/logo oferecem instalar o impossivel para
            // sempre. A proxima verificacao busca versao nova.
            DiagLog.log("Atualizacao: pendente incompativel "
                    + "apagado arquivo=" + name);
            try { f.delete(); } catch (Exception ignored) {}
            prefs().edit().remove("update_pending_version")
                    .remove("update_pending_name")
                    .remove("update_pending_url").apply();
            if (ver.equals(prefs().getString(
                    "update_avail_version", "")))
                clearCachedUpdate();
            return null;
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
        String fileVer = versionFromApkName(f.getName());
        final String ver = fileVer.isEmpty()
                ? prefs().getString("update_pending_version", "") : fileVer;
        final String url = pendingUpdateUrl;
        final String name = pendingUpdateName;
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(rounded(Color.WHITE, 28));
        boolean compact = !isTv() && (screenHeightDp() < 640 || screenWidthDp() < 360);
        card.setPadding(dp(compact ? 20 : 28), dp(compact ? 16 : 24), dp(compact ? 20 : 28), dp(compact ? 16 : 24));
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.splash_black);
        logo.setAdjustViewBounds(true);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int lw = dp(isTv() ? 56 : compact ? 40 : 64);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                lw, Math.round(lw * 833f / 547f));
        llp.gravity = Gravity.CENTER_HORIZONTAL;
        card.addView(logo, llp);
        TextView title = new TextView(this);
        title.setText("Atualização baixada");
        title.setTextSize(isTv() ? 26 : compact ? 19 : 23);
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
        final Button install = pillButton("Instalar atualização",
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
                String tag = null, body = "", assetUrl = null, assetName = "", assetVersion = "";
                long assetSize = 0;
                String error = null;
                pingTestemunha();
                try {
                    HttpURLConnection c = (HttpURLConnection)
                            new URL(UPDATE_API).openConnection();
                    c.setConnectTimeout(8000);
                    c.setReadTimeout(8000);
                    c.setRequestProperty("Accept", "application/vnd.github+json");
                    c.setRequestProperty("User-Agent", testemunhaUserAgent());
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
                    String bestUrl = null, bestName = "", bestVer = "";
                    long bestSize = 0;
                    if (assets != null) {
                        for (int i = 0; i < assets.length(); i++) {
                            org.json.JSONObject a = assets.optJSONObject(i);
                            if (a == null) continue;
                            String name = a.optString("name", "");
                            String lower = name.toLowerCase(Locale.US);
                            if (!lower.endsWith(".apk")) continue;
                            // Canal pelo pacote; Viewer nunca e o
                            // gravador. A versao comparada e a do
                            // ARQUIVO (NV-CAT.vX.Y.apk), nao a tag da
                            // release: a tag anda mais rapido que o
                            // gravador e a faixa nunca sumia.
                            String pkg = getPackageName();
                            if (lower.contains("viewer")) continue;
                            boolean isTvAsset = lower.contains("tv");
                            boolean isTesteAsset = lower.contains("teste");
                            if (pkg.endsWith(".tv")) { if (!isTvAsset) continue; }
                            else if (pkg.endsWith(".teste")) { if (!isTesteAsset) continue; }
                            else if (isTvAsset || isTesteAsset) continue;
                            java.util.regex.Matcher m = java.util.regex.Pattern
                                    .compile("(?i)\\.v(\\d+\\.\\d+(?:\\.\\d+)?)\\.apk$")
                                    .matcher(name);
                            if (!m.find()) continue;
                            String ver = m.group(1);
                            if (bestVer.isEmpty()
                                    || compareVersions(ver, bestVer) > 0) {
                                bestVer = ver;
                                bestUrl = a.optString("browser_download_url", null);
                                bestName = name;
                                bestSize = a.optLong("size", 0);
                            }
                        }
                    }
                    assetUrl = bestUrl; assetName = bestName; assetSize = bestSize;
                    assetVersion = bestVer;
                } catch (Exception e) {
                    error = String.valueOf(e.getMessage());
                }
                prefs().edit().putLong("update_last_check",
                        System.currentTimeMillis()).apply();
                final String fTag = tag, fBody = body, fUrl = assetUrl,
                        fName = assetName, fError = error,
                        fAssetVersion = assetVersion;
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
                        String latest = fAssetVersion;
                        DiagLog.log("Atualizacao: instalada=" + appVersion()
                                + " ultima=" + latest);
                        if (compareVersions(latest, appVersion()) > 0
                                && fUrl != null && !fUrl.isEmpty()) {
                            cacheUpdateAvailable(latest, fSize, fBody,
                                    fUrl, fName);
                            // Automatico: so a faixa dentro do app
                            // (discreta, nao perturba a gravacao).
                            // Manual (logo): janela completa.
                            if (manual) showUpdateDialog(latest, fSize,
                                    fBody, fUrl, fName);
                        } else if (!latest.isEmpty()
                                && compareVersions(latest, appVersion()) <= 0) {
                            clearCachedUpdate();
                            if (manual)
                                toast("Você já está na versão mais recente");
                        } else if (manual) {
                            DiagLog.log("Atualizacao: sem asset para o canal "
                                    + getPackageName());
                            toast("Ainda não há atualização publicada para esta versão.");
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
        // Tela pequena/baixa: janela compacta, caixa de novidades
        // com altura maxima e rolagem interna, botoes sempre
        // visiveis embaixo (lista longa nao empurra o instalar
        // para fora da tela).
        final boolean compact = !isTv() && (screenHeightDp() < 640
                || screenWidthDp() < 360);
        FrameLayout outer = new FrameLayout(this);
        int outerPad = dp(compact ? 12 : 18);
        outer.setPadding(outerPad, outerPad, outerPad, outerPad);
        final int cardMaxH = dp(Math.max(240,
                screenHeightDp() - (compact ? 24 : 36)));
        LinearLayout card = new LinearLayout(this) {
            @Override protected void onMeasure(int wSpec, int hSpec) {
                super.onMeasure(wSpec, MeasureSpec.makeMeasureSpec(
                        cardMaxH, MeasureSpec.AT_MOST));
            }
        };
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable cardBg = rounded(Color.WHITE, 28);
        cardBg.setStroke(dp(1), Color.rgb(226, 232, 240));
        card.setBackground(cardBg);
        card.setPadding(dp(isTv() ? 40 : compact ? 20 : 26),
                dp(isTv() ? 22 : compact ? 18 : 28),
                dp(isTv() ? 40 : compact ? 20 : 26),
                dp(isTv() ? 20 : compact ? 16 : 24));
        if (isTv()) card.setElevation(dp(12));

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.splash_black);
        logo.setAdjustViewBounds(true);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int logoW = dp(isTv() ? 56 : compact ? 44 : 64);
        int logoH = Math.round(logoW * 833f / 547f);
        LinearLayout.LayoutParams logoLp =
                new LinearLayout.LayoutParams(logoW, logoH);
        logoLp.gravity = Gravity.CENTER_HORIZONTAL;
        card.addView(logo, logoLp);

        TextView title = new TextView(this);
        title.setText("Nova atualização disponível");
        title.setTextSize(isTv() ? 26 : compact ? 20 : 23);
        title.setTextColor(Color.rgb(17, 24, 39));
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams titleLp = matchWrap(isTv() ? 10 : compact ? 10 : 16);
        card.addView(title, titleLp);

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
        pillLp.topMargin = dp(isTv() ? 8 : compact ? 8 : 12);
        card.addView(pill, pillLp);

        LinearLayout notes = new LinearLayout(this);
        notes.setOrientation(LinearLayout.VERTICAL);
        notes.setBackground(rounded(Color.rgb(241, 245, 249), 18));
        notes.setPadding(dp(compact ? 14 : 18), dp(compact ? 10 : 14),
                dp(compact ? 14 : 18), dp(compact ? 10 : 14));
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
        // Altura maxima da caixa: o que sobra da tela depois do
        // cabecalho e dos botoes. Passou disso, rola por dentro.
        final int notesMaxDp = Math.max(72, Math.min(
                isTv() ? 320 : 260,
                screenHeightDp() - (compact ? 292 : 356)));
        ScrollView notesScroll = new ScrollView(this) {
            @Override protected void onMeasure(int wSpec, int hSpec) {
                super.onMeasure(wSpec, MeasureSpec.makeMeasureSpec(
                        dp(notesMaxDp), MeasureSpec.AT_MOST));
            }
        };
        notesScroll.setScrollbarFadingEnabled(false);
        notesScroll.addView(notes);
        LinearLayout.LayoutParams notesLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        notesLp.topMargin = dp(isTv() ? 14 : compact ? 12 : 20);
        card.addView(notesScroll, notesLp);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        final Button later = pillButton("Atualizar depois",
                Color.rgb(237, 242, 247), Color.rgb(17, 24, 39));
        later.setTextSize(isTv() ? 17 : compact ? 13.5f : 15);
        final Button now = pillButton("Atualizar agora",
                Color.rgb(17, 17, 17), Color.WHITE);
        now.setTextSize(isTv() ? 17 : compact ? 13.5f : 15);
        LinearLayout.LayoutParams laterLp = new LinearLayout.LayoutParams(
                0, dp(isTv() ? 56 : compact ? 48 : 52), 1f);
        laterLp.rightMargin = dp(10);
        buttons.addView(later, laterLp);
        buttons.addView(now, new LinearLayout.LayoutParams(
                0, dp(isTv() ? 56 : compact ? 48 : 52), 1f));
        card.addView(buttons, matchWrap(isTv() ? 14 : compact ? 12 : 20));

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
    // So relanca o instalador no onResume se acabou de voltar
    // da tela de permissao. Sem esta guarda, voltar do
    // instalador (cancelado ou incompativel, campo A01
    // 17/12/2026) relancava o instalador em loop infinito.
    private boolean aguardandoPermissaoInstalar = false;

    // Travas anti-loop do download (22/12/2026): um por vez,
    // teto rigido de tamanho, .part so vira APK apos conferir,
    // falha apaga parcial e NAO abre navegador (redisparava
    // download fora do app).
    private static final java.util.concurrent.atomic.AtomicBoolean
            updateDownloading = new java.util.concurrent.atomic.AtomicBoolean(false);
    private static final long UPDATE_MAX_BYTES = 64L * 1024 * 1024;

    /** Limpeza na abertura: apaga .part e arquivos velhos em
     *  cache/updates (menos o pendente valido) e abandona
     *  sessoes velhas do instalador. Nada acumula. */
    private void cleanupUpdateCache() {
        try {
            UpdateInstaller.abandonOwnSessions(this);
            if (updateDownloading.get()) return;
            java.io.File valid = pendingDownloadedApk();
            java.io.File dir = new java.io.File(getCacheDir(), "updates");
            java.io.File[] files = dir.listFiles();
            if (files == null) return;
            for (java.io.File x : files) {
                if (valid != null && x.getAbsolutePath()
                        .equals(valid.getAbsolutePath())) continue;
                try { if (x.delete()) DiagLog.log(
                        "Atualizacao: limpeza apagou " + x.getName()); }
                catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
    }

    private void startUpdateDownload(final String url, String assetName,
                                     final String version) {
        final String name = (assetName == null || assetName.isEmpty())
                ? "NV-CAT.v" + version + ".apk" : assetName;
        if (!updateDownloading.compareAndSet(false, true)) {
            toast("O download da atualização já está em andamento.");
            return;
        }
        pendingUpdateName = name;
        pendingUpdateUrl = url;
        UpdateNotify.markDownloadStarting(this, version);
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
                java.io.File part = null;
                try {
                    java.io.File dir = new java.io.File(getCacheDir(), "updates");
                    if (!dir.exists()) dir.mkdirs();
                    out = new java.io.File(dir, name);
                    part = new java.io.File(dir, name + ".part");
                    try { if (part.exists()) part.delete(); }
                    catch (Exception ignored) {}
                    HttpURLConnection c = (HttpURLConnection)
                            new URL(url).openConnection();
                    c.setConnectTimeout(15000);
                    c.setReadTimeout(30000);
                    c.setInstanceFollowRedirects(true);
                    c.setRequestProperty("User-Agent", testemunhaUserAgent());
                    int codeHttp = c.getResponseCode();
                    DiagLog.log("Atualizacao: HTTP " + codeHttp);
                    if (codeHttp != 200) throw new Exception("HTTP " + codeHttp);
                    long total = c.getContentLength();
                    if (total > UPDATE_MAX_BYTES)
                        throw new Exception("tamanho oficial grande demais: " + total);
                    final long cap = total > 0 ? total : UPDATE_MAX_BYTES;
                    java.io.InputStream in = c.getInputStream();
                    java.io.FileOutputStream fos =
                            new java.io.FileOutputStream(part);
                    byte[] buf = new byte[65536];
                    long done = 0;
                    int n, lastPct = -1;
                    while ((n = in.read(buf)) > 0) {
                        done += n;
                        if (done > cap)
                            throw new Exception("download passou do tamanho esperado");
                        fos.write(buf, 0, n);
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
                    try { if (out.exists()) out.delete(); }
                    catch (Exception ignored) {}
                    if (!part.renameTo(out))
                        throw new Exception("não foi possível guardar o arquivo baixado");
                    DiagLog.log("Atualizacao: download concluido bytes=" + done);
                    updateDownloading.set(false);
                    pendingUpdateFile = out;
                    // Persiste o pendente: se nao instalar agora, o
                    // toque no logo oferece instalar o ja baixado.
                    prefs().edit()
                            .putString("update_pending_version",
                                    versionFromApkName(name).isEmpty()
                                            ? version
                                            : versionFromApkName(name))
                            .putString("update_pending_name", name)
                            .putString("update_pending_url", url)
                            .apply();
                    handler.post(new Runnable() {
                        @Override public void run() {
                            dialog.dismiss();
                            refreshUpdateBanner();
                            if (canInstallPackages()) launchUpdateInstaller();
                            else requestInstallPermission();
                        }
                    });
                } catch (final Exception e) {
                    DiagLog.log("Atualizacao: download falhou: " + e);
                    UpdateNotify.notifyFailure(MainActivity.this, false);
                    updateDownloading.set(false);
                    try { if (part != null && part.exists()) part.delete(); }
                    catch (Exception ignored) {}
                    handler.post(new Runnable() {
                        @Override public void run() {
                            dialog.dismiss();
                            toast("Não foi possível baixar a atualização ("
                                    + e.getMessage() + "). Tente de novo depois.");
                        }
                    });
                }
            }
        }, "nvcat-update-download").start();
    }

    private void requestInstallPermission() {
        aguardandoPermissaoInstalar = true;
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
        java.io.File f = pendingDownloadedApk();
        if (f == null) { refreshUpdateBanner(); return; }
        refreshUpdateBanner();
        UpdateInstaller.install(this, f);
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
        updateBanner = new LinearLayout(this);
        updateBanner.setOrientation(LinearLayout.HORIZONTAL);
        updateBanner.setGravity(Gravity.CENTER_VERTICAL);
        updateBanner.setBackground(rounded(Color.rgb(250, 238, 222), 18));
        updateBanner.setPadding(dp(16), dp(10), dp(8), dp(10));
        updateBannerText = text("", isTv() ? 17 : 15,
                Color.rgb(55, 48, 38), true);
        updateBanner.addView(updateBannerText,
                new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView fecharAviso = text("✕", 16, Color.rgb(55, 48, 38), true);
        fecharAviso.setPadding(dp(10), dp(4), dp(10), dp(4));
        fecharAviso.setContentDescription("Esconder aviso de atualização");
        fecharAviso.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                updateBannerDismissed = true;
                refreshUpdateBanner();
            }
        });
        updateBanner.addView(fecharAviso);
        updateBanner.setClickable(true);
        updateBanner.setFocusable(true);
        updateBanner.setFocusableInTouchMode(false);
        updateBanner.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onUpdateBannerTap(); }
        });
        content.addView(updateBanner, matchWrap(10));
        refreshUpdateBanner();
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
        content.addView(grid, matchWrap(16));
        addStat(grid, softBlue(), channels.size() + "", "câmeras configuradas", 0);
        statOnline = addStat(grid, softGreen(), online + "", "online agora", 1);
        statRecording = addStat(grid, softPink(), recording + "", "gravando", 2);
        addStat(grid, softPeach(), storageFreeLabel(), "livres no armazenamento", 3);

        LinearLayout actions = cardBox(card());
        content.addView(actions, matchWrap(12));
        actions.addView(text("Servidor NVR", 18, fg(), true));
        actions.addView(text("Gravação em segmentos de 1 minuto, identidade por MAC "
                + "+ prova de senha. Nunca grava a câmera errada.", 14, muted(), false),
                matchWrap(4));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(14), 0, 0);
        recordToggle = oneLine(pillButton("\u25cf Ligar gravação", softPink(), fg()), 15);
        recordToggle.setTag("home_record");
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
                    // Alarme continua monitorando mesmo sem gravar.
                    if (CameraAlarm.testBuild(MainActivity.this)
                            && CameraAlarm.enabled(MainActivity.this)
                            && CameraAlarm.hasConfigured(MainActivity.this)) {
                        NvrService.startAll(MainActivity.this);
                    } else {
                        stopService(new Intent(MainActivity.this, NvrService.class));
                    }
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
                ViewGroup.LayoutParams.MATCH_PARENT, dp(54));
        row.addView(recordToggle, rp);
        actions.addView(row);
        actions.addView(text("Um toque liga. Gravando, o mesmo botão fica vermelho; "
                + "toque de novo para parar.", 13, muted(), false), matchWrap(10));
        updateRecordToggle();

        content.addView(text("Canais", 20, fg(), true), matchWrap(18));
        if (channels.isEmpty()) {
            LinearLayout empty = cardBox(card());
            content.addView(empty, matchWrap(10));
            empty.addView(text("Nenhuma câmera ainda", 17, fg(), true));
            empty.addView(text("Toque em adicionar e use a descoberta na rede ou "
                    + "digite o IP da câmera.", 14, muted(), false));
        }
        for (final int ch : channels) content.addView(channelCard(ch), matchWrap(12));
        Button add = oneLine(pillButton("+ Adicionar câmera",
                isDark() ? Color.WHITE : Color.BLACK,
                isDark() ? Color.BLACK : Color.WHITE), 15);
        add.setTag("home_add");
        add.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                for (int i = 0; i < CamRecorder.MAX_CHANNELS; i++) {
                    if (!chConfigured(i)) { editChannel = i; showScreen(4); return; }
                }
                toast("Limite de canais atingido.");
            }
        });
        LinearLayout.LayoutParams ap = matchWrap(14);
        ap.height = dp(54);
        content.addView(add, ap);
        Button diagBtn = oneLine(pillButton("Diagnóstico", softBlue(), fg()), 15);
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

    private TextView addStat(GridLayout grid, int color, String value, String label,
                             int index) {
        // v0.83-teste: os 4 cards com a mesma altura/fonte e alinhados
        // as bordas do conteudo (antes margens de 5dp em tudo e fonte
        // menor no armazenamento deixavam alturas diferentes).
        LinearLayout box = cardBox(color);
        box.setPadding(dp(16), dp(14), dp(16), dp(14));
        box.setMinimumHeight(dp(92));
        TextView valueView = text(value, value.length() > 7 ? 20 : 24, fg(), true);
        valueView.setSingleLine(true);
        valueView.setEllipsize(TextUtils.TruncateAt.END);
        box.addView(valueView);
        TextView labelView = text(label, 13, muted(), false);
        labelView.setMinLines(2);
        box.addView(labelView, matchWrap(2));
        int cols = grid.getColumnCount();
        int col = index % cols, rowIdx = index / cols;
        int rows = (4 + cols - 1) / cols;
        GridLayout.LayoutParams p = new GridLayout.LayoutParams();
        p.width = 0;
        p.height = GridLayout.LayoutParams.WRAP_CONTENT;
        p.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
        p.setMargins(col == 0 ? 0 : dp(5), rowIdx == 0 ? 0 : dp(5),
                col == cols - 1 ? 0 : dp(5), rowIdx == rows - 1 ? 0 : dp(5));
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
        // v0.83-teste: ponto no proprio rotulo -- o compound drawable
        // ficava encostado na esquerda, longe do texto centrado.
        recordToggle.setText(rec ? "\u25cf Gravando" : "\u25cf Ligar gravação");
        recordToggle.setBackground(pillBg(rec ? accent() : softPink()));
        recordToggle.setTextColor(rec ? Color.WHITE : fg());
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
            TextView tv = channelTeimosaViews.get(ch);
            if (tv != null) {
                String alert = teimosaAlertText(ch, false);
                tv.setText(alert);
                tv.setBackground(rounded(teimosaAlertColor(ch), 16));
                tv.setVisibility(alert.isEmpty()
                        ? View.GONE : View.VISIBLE);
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
        box.addView(stateView, matchWrap(3));
        TextView statusView = text(channelStatusLine(ch), 13, muted(), false);
        if (channelStatusLine(ch).isEmpty())
            statusView.setVisibility(View.GONE);
        channelStatusViews.put(ch, statusView);
        box.addView(statusView, matchWrap(2));
        TextView teimosaView = teimosaAlertView(ch, false);
        channelTeimosaViews.put(ch, teimosaView);
        box.addView(teimosaView, matchWrap(10));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(12), 0, 0);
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
        // v0.83-teste: Ao vivo/Editar dividem a largura do card
        // (pilulas proporcionais, nao ovais estreitos).
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(48), 1f);
        row.addView(live, lp);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(48), 1f);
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
        // Christian 17/12/2026: celular 2 seletores lado a
        // lado, tablet 3, cartao sempre 16:9 sem esticar.
        int cols = isTv() ? 2
                : (screenWidthDp() >= 600 ? 3 : 2);
        grid.setColumnCount(cols);
        content.addView(grid, matchWrap(16));
        int contentPadDp = isTv()
                ? Math.max(48, screenWidthDp() * 5 / 100) : 20;
        int cellWdp = (screenWidthDp() - contentPadDp * 2
                - cols * 10) / cols;
        int frameHdp = Math.max(1, (cellWdp - 16) * 9 / 16);
        int gridIndex = 0;
        for (final int ch : channels) {
            gridIndex++;
            LinearLayout cell = cardBox(card());
            cell.setPadding(dp(8), dp(8), dp(8), dp(8));
            FrameLayout frame = new FrameLayout(this);
            frame.setBackground(rounded(Color.BLACK, 18));
            // Correcao final 17/12/2026 (defeito so do
            // gravador): o preview vazava quadrado por cima
            // dos cantos arredondados do cartao. Video recortado
            // pelo contorno do frame, moldura desenhada por
            // cima (overlay no fim da celula).
            frame.setClipToOutline(true);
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
            // Frame 16:9 exato (antes altura fixa 150dp:
            // janela de selecao fora de proporcao).
            if (player != null) frame.addView(player, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(frameHdp)));
            else frame.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(frameHdp)));
            TextView label = text(" " + chName(ch) + " ", 13, Color.WHITE, true);
            label.setSingleLine(true);
            label.setEllipsize(TextUtils.TruncateAt.END);
            label.setMaxWidth(dp(Math.max(90, cellWdp - 32)));
            label.setBackground(rounded(Color.argb(160, 0, 0, 0), 999));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.BOTTOM | Gravity.START;
            lp.leftMargin = dp(8); lp.bottomMargin = dp(8);
            frame.addView(label, lp);
            // Moldura por cima do video: contorno arredondado
            // transparente, nao recebe toque (quem clica e a
            // celula).
            View moldura = new View(this);
            GradientDrawable molduraBg = new GradientDrawable();
            molduraBg.setColor(Color.TRANSPARENT);
            molduraBg.setCornerRadius(dp(18));
            molduraBg.setStroke(dp(1),
                    Color.argb(90, 255, 255, 255));
            moldura.setBackground(molduraBg);
            moldura.setClickable(false);
            moldura.setFocusable(false);
            frame.addView(moldura, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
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
            // Largura explicita: weight esticava celula unica
            // p/ a linha inteira (mesmo bug do Viewer).
            p.width = dp(cellWdp);
            p.columnSpec = GridLayout.spec(GridLayout.UNDEFINED);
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
        // v1.90 (ordem do Christian 18/12/2026): abrir a camera
        // respeita a orientacao atual -- vertical abre vertical
        // com painel de controle, horizontal abre horizontal.
        // Nada de girar sozinho: so gira se a pessoa girar o
        // aparelho (sensor livre) ou tocar em Girar.
        fullscreenLandscape = fsLandscape();
        controlPanelVisible = true;
        if (!isTv()) setRequestedOrientation(
                ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        DiagLog.log("Ao vivo: abrir canal " + (ch + 1) + " em "
                + (fullscreenLandscape ? "horizontal" : "vertical")
                + " (orientacao atual, sem girar sozinho)");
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

    // v0.85: a linha do Zoom (que nao funcionava nas cameras)
    // virou botoes REDONDOS. v1.15: o botao de Luz foi removido
    // (nenhum comando local acende o LED dessas cameras; ordem
    // do Christian 14/12/2026) e o Audio fica sozinho no centro
    // da linha. Cinza = mutado, azul = ligado.
    private LinearLayout zoomRowFs(final int ch, int textColor, int btnColor) {
        final boolean land = fsLandscape() && !isTv();
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        int size = land ? 48 : 54;
        final int offColor = land ? Color.argb(190, 255, 255, 255)
                : (isDark() ? Color.rgb(52, 64, 88) : Color.rgb(232, 236, 242));
        final int offText = land ? Color.rgb(23, 32, 48) : fg();
        final int onColor = isDark() || land
                ? Color.rgb(64, 110, 168) : Color.rgb(106, 154, 205);

        // --- Audio ---
        LinearLayout audioCol = new LinearLayout(this);
        audioCol.setOrientation(LinearLayout.VERTICAL);
        audioCol.setGravity(Gravity.CENTER_HORIZONTAL);
        final Button audioBtn = circleButton("", offColor, offText, size);
        audioBtn.setPadding(0, 0, 0, 0);
        audioBtn.setMinWidth(0); audioBtn.setMinimumWidth(0);
        audioBtn.setMinHeight(0); audioBtn.setMinimumHeight(0);
        final Runnable paintAudio = new Runnable() {
            @Override public void run() {
                boolean on = !CamRecorder.isAudioMuted(ch);
                audioBtn.setBackground(pillBg(on ? onColor : offColor));
                setBtnIconCenter(audioBtn,
                        on ? R.drawable.ic_volume_on
                                : R.drawable.ic_volume_off,
                        on ? Color.WHITE : offText);
                ((IconButton) audioBtn).iconSizeDp = 24;
                audioBtn.setContentDescription(on
                        ? "Audio ligado. Toque para mutar"
                        : "Audio mutado. Toque para ouvir a camera");
            }
        };
        paintAudio.run();
        actionButton(audioBtn, offColor, offText, new Runnable() {
            @Override public void run() {
                if (!CamRecorder.audioAvailable(ch)
                        && CamRecorder.isAudioMuted(ch)) {
                    toast("Esta camera nao enviou audio (ou ainda "
                            + "esta conectando). Veja o Diagnostico.");
                    DiagLog.log("[canal " + (ch + 1) + "] Botao de audio: "
                            + "sem trilha de audio nesta sessao.");
                    return;
                }
                boolean nowMuted = !CamRecorder.isAudioMuted(ch);
                CamRecorder.setAudioMuted(ch, nowMuted);
                paintAudio.run();
                toast(nowMuted ? "Audio mutado" : "Audio ligado");
            }
        });
        audioCol.addView(audioBtn);
        TextView audioLabel = text("Audio", 12, land
                ? Color.rgb(23, 32, 48) : fg(), false);
        audioLabel.setGravity(Gravity.CENTER);
        audioCol.addView(audioLabel);
        LinearLayout.LayoutParams acp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        audioCol.setLayoutParams(acp);

        row.addView(audioCol);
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
        // v0.67: icone de camera do Christian adaptado para
        // CODIGO (vetor XML ic_camera_foto, sem PNG); tint segue
        // fotoText e o pressedStyle troca para branco, visivel
        // no claro/escuro/pressionado.
        setBtnIcon(snap, R.drawable.ic_camera_foto, fotoText);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                0, land ? dp(40) : dp(46), 1f);
        sp.rightMargin = dp(6);
        snap.setLayoutParams(sp);
        // v0.59: actionButton (ACTION_UP executa), igual ao Girar.
        // Antes era feedbackButton + OnClickListener: o listener de
        // toque chamava pressedStyle(false) no ACTION_UP ANTES do
        // onTouchEvent da View, que via isPressed()=false e nunca
        // disparava o click -- o botao so mudava de cor (vermelho)
        // e a foto/som/animacao nunca aconteciam.
        final View snapRef = snap;
        actionButton(snap, fotoColor, fotoText, new Runnable() {
            @Override public void run() { saveSnapshot(player, ch, snapRef); }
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
                ? "PTZ ligado · segure a seta p/ carregar · solte p/ girar · OK desliga · Back volta"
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
        int videoWdp = Math.min(screenWidthDp() - sidePad * 2, 460);
        int maxHdp = Math.round(screenHeightDp() * 0.34f);
        if (videoWdp * 9 / 16 > maxHdp)
            videoWdp = maxHdp * 16 / 9;
        LinearLayout.LayoutParams vcp = new LinearLayout.LayoutParams(
                dp(videoWdp), dp(videoWdp * 9 / 16));
        vcp.gravity = Gravity.CENTER_HORIZONTAL;
        vcp.topMargin = dp(12);
        content.addView(videoCard, vcp);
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
        // Painel inteiro cabe na altura deitada: pad encolhe
        // em tela baixa (zoom+Foto/Girar+Ocultar+respiros
        // somam ~188dp); nada cortado nem flutuando fora.
        int landscapePad = isTv() ? 150
                : clampDp(screenHeightDp() - 204, 72, 138);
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

    private static String ptzSecs(long ms) {
        return String.format(java.util.Locale.US, "%.1f", ms / 1000f)
                .replace('.', ',') + "s";
    }

    // v0.96 (modelo do Christian): apertou = app manda varios
    // comandos muito rapidamente e a camera gira seguindo o
    // dedo em tempo real; soltou = Stop imediato. Sem carga.
    private Button ptzHoldButton(final int ch, String label,
                                 final float pan, final float tilt, final float zoom,
                                 final int normal) {
        final Button b = pillButton(label, normal, Color.WHITE);
        b.setLayoutParams(new LinearLayout.LayoutParams(dp(56), dp(42)));
        b.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent e) {
                int action = e.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    pressedStyle(b, true, normal, Color.WHITE);
                    buzz();
                    if (scheduleAutoHidePanel != null) scheduleAutoHidePanel.run();
                    if (statusLine != null)
                        statusLine.setText("  Girando na velocidade maxima\u2026");
                    Onvif.ptzRapidStart(chIp(ch), chOnvifPort(ch),
                            chUser(ch), chPass(ch), pan, tilt, zoom,
                            ptzCallback());
                    return true;
                }
                if (action == MotionEvent.ACTION_UP
                        || action == MotionEvent.ACTION_CANCEL) {
                    pressedStyle(b, false, normal, Color.WHITE);
                    Onvif.ptzRapidStop();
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

    // Foto (corrigida 14/12/2026): getBitmap() da TextureView pode
    // vir nulo/preto (superficie trocada, decoder aquecendo) e a
    // foto "nao funcionava". Agora valida o bitmap, cai para a
    // foto ONVIF da propria camera como reserva, aplica a marca
    // d'agua branca no canto e registra tudo no diagnostico.
    private void saveSnapshot(final LiveView player, final int ch,
                              final View fromButton) {
        DiagLog.log("Foto: toque no botao canal " + (ch + 1)
                + " (tela cheia).");
        // Som de fotografia + icone da galeria voando do botao
        // para o meio da tela (clicavel: abre a foto na Galeria
        // NV-CAT assim que terminar de salvar). Antes de capturar
        // o bitmap: feedback imediato mesmo se getBitmap demorar.
        playShutterSound();
        startPhotoFlyIcon(fromButton);
        toast("Salvando foto\u2026");
        final Bitmap fromView = player == null ? null : player.snapshot();
        new Thread(new Runnable() {
            @Override public void run() {
                String msg;
                try {
                    Bitmap bmp = usablePhoto(fromView) ? fromView : null;
                    String fonte = "tela ao vivo";
                    if (bmp == null) {
                        byte[] jpg = CamRecorder.snapshot(chIp(ch),
                                chUser(ch), chPass(ch));
                        bmp = android.graphics.BitmapFactory
                                .decodeByteArray(jpg, 0, jpg.length);
                        fonte = "foto ONVIF da camera";
                    }
                    if (!usablePhoto(bmp))
                        throw new Exception("camera nao entregou imagem");
                    // v0.64: foto da tela ao vivo nasce esticada
                    // (getBitmap devolve o tamanho da superficie,
                    // ex. 1557x636 em tela cheia, ignorando a
                    // transformacao fit-center). Normaliza para a
                    // proporcao/resolucao do stream ANTES da marca
                    // d'agua. Foto ONVIF ja vem certa: intocada.
                    if ("tela ao vivo".equals(fonte))
                        bmp = normalizePhotoAspect(bmp, player);
                    bmp = Watermark.applyToPhoto(bmp, MainActivity.this);
                    File base = NvrService.storageBase(MainActivity.this);
                    StorageProtocol.ensureReadme(base);
                    File dir = StorageProtocol.photosDir(base, ch,
                            chName(ch), chMac(ch),
                            System.currentTimeMillis());
                    dir.mkdirs();
                    String name = new SimpleDateFormat(
                            "yyyy-MM-dd_HH-mm-ss", Locale.US)
                            .format(new Date())
                            + "_canal" + (ch + 1) + ".jpg";
                    File out = new File(dir, name);
                    FileOutputStream fos = new FileOutputStream(out);
                    boolean ok = bmp.compress(
                            Bitmap.CompressFormat.JPEG, 90, fos);
                    fos.close();
                    if (!ok || out.length() == 0)
                        throw new Exception("falha ao gravar o JPG");
                    DiagLog.log("Foto canal " + (ch + 1) + " salva via "
                            + fonte + " (" + bmp.getWidth() + "x"
                            + bmp.getHeight() + ", " + out.length()
                            + " bytes, com marca d'agua).");
                    msg = "Foto salva: " + out.getAbsolutePath();
                    // Pasta propria de fotos (todas as cameras),
                    // visivel na galeria do aparelho e na Galeria
                    // NV-CAT. Os segmentos continuam escondidos.
                    final PublicStorage.GalleryItem pub =
                            PublicStorage.publishToGallery(
                                    MainActivity.this, out, false);
                    if (pub != null) {
                        out.delete();
                        msg = "Foto salva na Galeria NV-CAT ("
                                + PublicStorage.GALLERY_PHOTOS_HUMAN
                                + "). Toque no ícone para abrir.";
                    } else {
                        DiagLog.log("Foto: publicacao na galeria "
                                + "falhou; ficou em " + out);
                    }
                    handler.post(new Runnable() {
                        @Override public void run() {
                            photoFlySaved(pub);
                        }
                    });
                } catch (Exception e) {
                    DiagLog.log("Foto canal " + (ch + 1) + " falhou: " + e);
                    msg = "Erro ao salvar foto: " + e.getMessage();
                    handler.post(new Runnable() {
                        @Override public void run() {
                            photoFlySaved(null);
                        }
                    });
                }
                final String fMsg = msg;
                handler.post(new Runnable() {
                    @Override public void run() { toast(fMsg); }
                });
            }
        }, "nvcat-foto").start();
    }

    private boolean usablePhoto(Bitmap b) {
        if (b == null || b.getWidth() < 16 || b.getHeight() < 16)
            return false;
        // Amostra grade 8x8: bitmap todo preto/transparente nao serve.
        for (int i = 1; i < 8; i++)
            for (int j = 1; j < 8; j++) {
                int px = b.getPixel(b.getWidth() * i / 8,
                        b.getHeight() * j / 8);
                if (Color.alpha(px) > 16 && (Color.red(px) > 12
                        || Color.green(px) > 12 || Color.blue(px) > 12))
                    return true;
            }
        return false;
    }

    // v0.64 (14/12/2026): causa raiz da foto esticada. O
    // TextureView.getBitmap() devolve um bitmap do tamanho da
    // VIEW/superficie (tela cheia no A06: 1557x636, ~2,45:1),
    // com o quadro inteiro esticado para preencher -- ele ignora
    // a transformacao fit-center do applyTransform(). Na
    // vertical/grade a view ja e ~16:9 (642x360), por isso la a
    // foto saia certa. Nao foi o aumento de resolucao da marca
    // d'agua (v0.60): a foto ja nascia deformada antes dela.
    // Correcao: reescala o quadro INTEIRO (sem recortar -- nao
    // ha barras pretas no bitmap, recortar cortaria a cena)
    // para a resolucao real do stream, restaurando a geometria.
    private Bitmap normalizePhotoAspect(Bitmap bmp, LiveView player) {
        int rawW = bmp.getWidth(), rawH = bmp.getHeight();
        int sw = player == null ? 0 : player.streamWidth();
        int sh = player == null ? 0 : player.streamHeight();
        int rot = player == null ? 0 : player.getRotationDeg();
        if (rot == 90 || rot == 270) { int t = sw; sw = sh; sh = t; }
        if (sw < 16 || sh < 16) { sw = 1280; sh = 720; }
        float rawAspect = (float) rawW / rawH;
        float streamAspect = (float) sw / sh;
        if (Math.abs(rawAspect - streamAspect) / streamAspect < 0.01f) {
            DiagLog.log("Foto: captura " + rawW + "x" + rawH
                    + " ja na proporcao do stream " + sw + "x" + sh
                    + "; sem normalizacao.");
            return bmp;
        }
        Bitmap out = Bitmap.createScaledBitmap(bmp, sw, sh, true);
        DiagLog.log("Foto: captura " + rawW + "x" + rawH
                + " (superficie, esticada) -> normalizada "
                + out.getWidth() + "x" + out.getHeight()
                + " (proporcao do stream).");
        return out;
    }

    // v0.96 TV: segurar a seta gira em tempo real (comandos
    // rapidos), soltar para -- mesmo modelo dos botoes de toque.
    private void startPtzArrow(int ch, int keyCode) {
        float pan = 0, tilt = 0;
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) pan = -1f;
        else if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) pan = 1f;
        else if (keyCode == KeyEvent.KEYCODE_DPAD_UP) tilt = 1f;
        else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) tilt = -1f;
        else return;
        if (ptzActiveKey == keyCode) return;
        ptzActiveKey = keyCode;
        if (statusLine != null)
            statusLine.setText("  Girando na velocidade maxima\u2026");
        Onvif.ptzRapidStart(chIp(ch), chOnvifPort(ch), chUser(ch),
                chPass(ch), pan, tilt, 0f, ptzCallback());
    }
    private void releasePtzArrow() {
        ptzActiveKey = 0;
        Onvif.ptzRapidStop();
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
                    releasePtzArrow();
                return true;
            }
            if (down && event.getRepeatCount() == 0
                    && (kc == KeyEvent.KEYCODE_DPAD_CENTER
                            || kc == KeyEvent.KEYCODE_ENTER)) {
                ptzModeTv = !ptzModeTv;
                if (!ptzModeTv) stopPtz(true);
                if (tvLiveHint != null) tvLiveHint.setText(ptzModeTv
                        ? "PTZ ligado · segure a seta p/ carregar · solte p/ girar · OK desliga · Back volta"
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
        if (keyCode == KeyEvent.KEYCODE_BACK && screen == 8
                && gallerySelecting) {
            exitGallerySelection();
            return true;
        }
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
                togglePlaybackFullscreen(false);
                return true;
            }
            if (screen == 5) stopPtz(true);
            if (tvBackOneLevel()) return true;
            if (screen == 6) { showScreen(2); return true; }
            if (screen == 10) { showScreen(9); return true; }
            if (screen == 9) { showScreen(8); return true; }
            if (screen == 8) { showScreen(2); return true; }
            if (screen == 5) { showScreen(1); return true; }
            if (screen >= 1 && screen <= 3) { showScreen(0); return true; }
            if (screen == 4 || screen == 7) { showScreen(0); return true; }
            return super.onKeyDown(keyCode, event);
        }
        if (screen == 6 && keyCode == KeyEvent.KEYCODE_BACK) {
            if (playbackFullscreen) {
                togglePlaybackFullscreen(false);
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
        if (keyCode == KeyEvent.KEYCODE_BACK && screen == 10) {
            showScreen(9);
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_BACK && screen == 9) {
            showScreen(8);
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_BACK && screen == 8) {
            showScreen(2);
            return true;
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
            releasePtzArrow();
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
        if (teimosaState(ch) != 0)
            content.addView(teimosaAlertView(ch, true), matchWrap(12));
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
                else if (CameraAlarm.testBuild(MainActivity.this)
                        && CameraAlarm.enabled(MainActivity.this)) {
                    // Teste: servico monitor do alarme mesmo sem gravar.
                    CameraAlarm.start(MainActivity.this);
                    try { NvrService.startAll(MainActivity.this); }
                    catch (Exception ignored) {}
                    CamRecorder.stopRecording(ch);
                    probeReachability(true);
                } else {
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
                // Camera antiga e conversao andam juntas: quem
                // nao manda quadro-chave fica preto na gravacao.
                // Desligar na mao grava opt-out da autocura (nao
                // religa sozinha); ligar na mao limpa o opt-out.
                prefs().edit().putBoolean("ch" + ch + "_legacy", turnOn)
                        .putBoolean("ch" + ch + "_convert", turnOn)
                        .putBoolean("ch" + ch + "_teimosa_optout", !turnOn)
                        .putBoolean("ch" + ch + "_teimosa_auto", false)
                        .commit();
                DiagLog.log("Camera antiga (sem quadro-chave) canal "
                        + (ch + 1) + " " + (turnOn ? "LIGADA" : "DESLIGADA")
                        + " em Editar; opt-out autocura="
                        + (!turnOn) + ".");
                toast(turnOn
                        ? "Câmera antiga ligada neste canal."
                        : "Câmera antiga desligada neste canal. "
                            + "O app não religará sozinho.");
                showScreen(4);
            }
        });
        box.addView(legacyToggle, matchWrap(10));
        box.addView(text("Ligue só para câmera antiga que não manda "
                + "quadro-chave (tela verde/preta na gravação). Liga "
                + "junto a conversão da gravação. O app "
                + "também detecta sozinho (segmento fechado de ~1 "
                + "minuto sem quadro-chave) e liga os dois; "
                + "desligar aqui impede o app de religar sozinho. "
                + "As outras câmeras não são afetadas.", 12, muted(),
                false), matchWrap(10));

        // v1.22: converter gravacao da camera antiga (tela preta
        // no site/gravacao, ao vivo normal).
        Button convertToggle = pillButton(
                prefs().getBoolean("ch" + ch + "_convert", false)
                ? "Converter gravação (tela preta): LIGADA (toque para desligar)"
                : "Converter gravação (tela preta): desligada (toque para ligar)",
                softPeach(), fg());
        convertToggle.setTextSize(13 * tvTextScale());
        convertToggle.setGravity(Gravity.CENTER);
        convertToggle.setMaxLines(2);
        convertToggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean turnOn = !chConvert(ch);
                // Desligar na mao grava opt-out da autocura (nao
                // religa sozinha); ligar na mao limpa o opt-out.
                prefs().edit().putBoolean("ch" + ch + "_convert", turnOn)
                        .putBoolean("ch" + ch + "_teimosa_optout", !turnOn)
                        .putBoolean("ch" + ch + "_teimosa_auto", false)
                        .commit();
                DiagLog.log("Converter gravacao canal " + (ch + 1) + " "
                        + (turnOn ? "LIGADA" : "DESLIGADA")
                        + " em Editar; opt-out autocura="
                        + (!turnOn) + ".");
                toast(turnOn
                        ? "Conversão ligada: gravação desta câmera será convertida ao fechar cada segmento."
                        : "Conversão desligada neste canal. "
                            + "O app não religará sozinho.");
                showScreen(4);
            }
        });
        box.addView(convertToggle, matchWrap(10));
        box.addView(text("Ligue se esta câmera aparece normal no ao "
                + "vivo, mas a gravação fica preta no site/app "
                + "(câmera antiga sem quadro-chave). Cada segmento é "
                + "convertido com quadro-chave antes de subir. Usa "
                + "mais processamento só neste canal. Se o app "
                + "detectar a câmera sem quadro-chave, liga sozinho "
                + "— salvo se você desligar aqui.", 12, muted(),
                false), matchWrap(10));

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
                            .putBoolean("ch" + ch + "_record", false)
                            .remove("ch" + ch + "_teimosa_detected")
                            .remove("ch" + ch + "_teimosa_detected_at")
                            .remove("ch" + ch + "_teimosa_auto")
                            .remove("ch" + ch + "_teimosa_optout")
                            .apply();
                    DiagLog.log("Camera removida canal " + (ch + 1)
                            + "; memoria teimosa do slot limpa.");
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
        publicModified.clear();
        for (PublicStorage.Entry e : PublicStorage.querySegments(this)) {
            File f = e.file();
            publicSizes.put(f.getAbsolutePath(), e.size);
            if (e.modifiedMs > 0)
                publicModified.put(f.getAbsolutePath(), e.modifiedMs);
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
    // v1.08-teste: fim REAL do segmento para a linha do tempo.
    // Antes era sempre inicio+63s: o ultimo segmento parcial
    // (gravacao desligada no meio, ex. 33s) desenhava faixa azul
    // ~30s alem do video e a reproducao "parava no meio do azul"
    // (campo 14/12 13:06, Camera 2, fim 13:03:58 com azul ate
    // ~13:04:28). O mtime do arquivo e o fechamento do segmento;
    // so vale dentro da janela plausivel (copia/migracao antiga
    // cai no padrao 63s). Proximo segmento limita o fim.
    private long recEnd(File f, long start, long nextStart) {
        if (isInProgress(f))
            return Math.max(System.currentTimeMillis(), start + 2000);
        long end = start + 63000;
        long mtime = f.lastModified();
        if (mtime <= 0) {
            Long pub = publicModified.get(f.getAbsolutePath());
            if (pub != null) mtime = pub;
        }
        if (mtime > start + 1000 && mtime < start + 75000) end = mtime;
        if (nextStart > start + 1000 && end > nextStart) end = nextStart;
        return Math.max(end, start + 1000);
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

    // ---------- formatar segmentos (v0.80-teste) ----------
    // Botao "Apagar todas as gravacoes": limpa a pasta de
    // segmentos de TODAS as cameras/dias/armazenamentos. Fotos e
    // trechos da Galeria NV-CAT (Pictures/Movies NV-CAT e as
    // pastas fotos/exportacoes antigas) nunca entram: so caminho
    // de segmento (pasta segmentos ou legado raso de canal).
    private volatile boolean formattingRecordings = false;
    private boolean isSegmentPath(String path) {
        if (path == null) return false;
        String p = path.replace('\\', '/');
        if (p.contains("/fotos/") || p.contains("/exportacoes/")
                || p.contains("/logs/")) return false;
        return p.contains("/segmentos/")
                || p.endsWith("/segmentos");
    }
    private void confirmFormatAllRecordings() {
        if (formattingRecordings) {
            toast("Já estou apagando as gravações…");
            return;
        }
        List<File> all = listRecordings();
        int count = 0;
        long bytes = 0;
        for (File f : all) {
            if (isInProgress(f)) continue;
            String fp = f.getAbsolutePath();
            if (fp.contains("/exportacoes/") || fp.contains("/fotos/"))
                continue;
            count++;
            bytes += recSize(f);
        }
        if (count == 0 && !recordingDesired()) {
            toast("Nenhuma gravação para apagar.");
            return;
        }
        showDeleteDialog("Apagar TODAS as gravações?",
                count + " segmento(s) de todas as câmeras e de todos "
                        + "os dias, total "
                        + NvrService.formatBytes(bytes) + ".\n\n"
                        + "Isto formata a pasta de segmentos em todos "
                        + "os armazenamentos (pasta pública "
                        + "Download/Gravações NV-CAT, pasta do app e "
                        + "legado), PARA a gravação de todos os canais "
                        + "e NÃO tem desfazer.\n\n"
                        + "As fotos e os trechos da Galeria NV-CAT "
                        + "NÃO são apagados.",
                "Apagar tudo",
                new Runnable() {
                    @Override public void run() {
                        formatAllRecordings();
                    }
                });
    }
    private void formatAllRecordings() {
        if (formattingRecordings) return;
        formattingRecordings = true;
        // Exclusao pendente (desfazer) nao fica no limbo.
        if (pendingDeleteRun != null) executePendingDelete(false);
        toast("Parando a gravação e apagando todas as gravações…");
        DiagLog.log("Formatar segmentos: inicio (todas as cameras).");
        new Thread(new Runnable() {
            @Override public void run() {
                int deleted = 0, failed = 0;
                try {
                    // Para a gravacao de verdade primeiro: preferencia
                    // commitada, sessoes e servico parados, espera o
                    // segmento aberto fechar/publicar.
                    SharedPreferences.Editor ed = prefs().edit();
                    for (int c = 0; c < CamRecorder.MAX_CHANNELS; c++)
                        ed.putBoolean("ch" + c + "_record", false);
                    ed.commit();
                    CamRecorder.stopAllSessions();
                    stopService(new Intent(MainActivity.this,
                            NvrService.class));
                    long deadline = System.currentTimeMillis() + 8000;
                    while (System.currentTimeMillis() < deadline) {
                        boolean busy = false;
                        for (int c = 0; c < CamRecorder.MAX_CHANNELS; c++) {
                            CamRecorder.Session sess =
                                    CamRecorder.session(c);
                            if (sess.threadAlive
                                    || (sess.currentPath != null
                                            && !sess.currentPath.isEmpty()))
                                busy = true;
                        }
                        if (!busy) break;
                        try { Thread.sleep(200); }
                        catch (InterruptedException ignored) {}
                    }
                    // Varredura fresca apos parar (o segmento que
                    // estava aberto ja fechou e entra na limpeza).
                    List<File> segments = new ArrayList<File>();
                    for (File f : scanAllRecordings()) {
                        String fp = f.getAbsolutePath();
                        if (fp.contains("/exportacoes/")
                                || fp.contains("/fotos/")) continue;
                        segments.add(f);
                    }
                    DeleteTargets t = collectDeleteTargets(segments);
                    for (PublicStorage.Entry e : t.entries) {
                        if (!isSegmentPath(e.displayPath())
                                && e.displayPath().contains("/exportacoes/"))
                            continue;
                        if (e.displayPath().contains("/fotos/")
                                || e.displayPath().contains("/exportacoes/")
                                || e.displayPath().contains("/logs/"))
                            continue;
                        if (PublicStorage.delete(MainActivity.this, e))
                            deleted++;
                        else {
                            failed++;
                            DiagLog.log("Formatar: FALHOU apagar (publico) "
                                    + e.displayPath());
                        }
                    }
                    for (File f : t.files) {
                        String path = f.getAbsolutePath();
                        if (path.contains("/fotos/")
                                || path.contains("/exportacoes/")
                                || path.contains("/logs/"))
                            continue;
                        boolean ok = false;
                        try { ok = f.delete(); } catch (Exception ignored) {}
                        if (!ok && (path.startsWith(PublicStorage.ROOT_PATH)
                                || path.startsWith(
                                        PublicStorage.OLD_ROOT_PATH)))
                            ok = PublicStorage.deleteByPath(
                                    MainActivity.this, path);
                        if (ok || !f.exists()) deleted++;
                        else {
                            failed++;
                            DiagLog.log("Formatar: FALHOU apagar " + path);
                        }
                    }
                    // Sobras .mp4.part (segmento interrompido) nas
                    // pastas de segmentos/canal: fora tambem.
                    for (File root : recordingRoots()) {
                        int[] r = deletePartFiles(root, 0);
                        deleted += r[0];
                        failed += r[1];
                        pruneEmptyDirs(root, 0);
                    }
                    // .part publicado (raro): so em pasta segmentos.
                    for (PublicStorage.Entry e :
                            PublicStorage.queryAll(MainActivity.this)) {
                        if (!e.name.toLowerCase(Locale.US)
                                .endsWith(".mp4.part")) continue;
                        if (!isSegmentPath(e.displayPath())) continue;
                        if (PublicStorage.delete(MainActivity.this, e))
                            deleted++;
                        else failed++;
                    }
                } catch (Exception e) {
                    failed++;
                    DiagLog.log("Formatar segmentos falhou: " + e);
                }
                final int d = deleted, fl = failed;
                recCacheAll = null;
                tlDayStart = 0;
                formattingRecordings = false;
                DiagLog.log("Formatar segmentos: concluido, " + d
                        + " arquivo(s) apagado(s), " + fl + " falha(s). "
                        + "Fotos/trechos da Galeria intactos.");
                handler.post(new Runnable() {
                    @Override public void run() {
                        refreshRecordingsAsync(true);
                        toast(fl == 0
                                ? "Todas as gravações apagadas ("
                                        + d + " arquivo(s)). "
                                        + "Gravação parada."
                                : "Apaguei " + d + " arquivo(s); " + fl
                                        + " falharam (veja o "
                                        + "Diagnóstico).");
                        if (screen == 2) showScreen(2);
                    }
                });
            }
        }, "nvcat-format").start();
    }
    private int[] deletePartFiles(File dir, int depth) {
        int[] out = new int[]{0, 0};
        if (dir == null || depth > 6) return out;
        File[] kids = dir.listFiles();
        if (kids == null) return out;
        for (File f : kids) {
            if (f.isDirectory()) {
                int[] r = deletePartFiles(f, depth + 1);
                out[0] += r[0];
                out[1] += r[1];
            } else if (f.getName().toLowerCase(Locale.US)
                    .endsWith(".mp4.part")
                    && !f.getAbsolutePath().contains("/fotos/")
                    && !f.getAbsolutePath().contains("/exportacoes/")) {
                boolean ok = false;
                try { ok = f.delete(); } catch (Exception ignored) {}
                if (ok || !f.exists()) out[0]++;
                else out[1]++;
            }
        }
        return out;
    }
    // Remove pastas que ficaram vazias (dia/canal/segmentos),
    // sem tocar em pasta com foto/trecho/log dentro.
    private void pruneEmptyDirs(File dir, int depth) {
        if (dir == null || depth > 6 || !dir.isDirectory()) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File f : kids)
            if (f.isDirectory()) pruneEmptyDirs(f, depth + 1);
        if (depth == 0) return; // raiz fica
        String[] left = dir.list();
        if (left != null && left.length == 0) {
            try { dir.delete(); } catch (Exception ignored) {}
        }
    }

    private void buildRecordings(LinearLayout content) {
        header(content, "Gravações", "Escolha a câmera · segmentos de 1 min · aparecem na hora");
        // Galeria NV-CAT (v0.58-teste): fotos ao vivo + trechos
        // exportados de todas as cameras, pastas proprias visiveis
        // tambem na galeria do aparelho.
        Button galleryBtn = oneLine(pillButton("Galeria NV-CAT",
                softBlue(), fg()), 16);
        setBtnIconColor(galleryBtn, R.drawable.ic_galeria);
        galleryBtn.setContentDescription("Abrir a Galeria NV-CAT: fotos "
                + "e trechos exportados de todas as câmeras");
        galleryBtn.setTag("rec_galeria");
        galleryBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showScreen(8); }
        });
        LinearLayout.LayoutParams galleryParams = matchWrap(16);
        galleryParams.height = dp(56);
        content.addView(galleryBtn, galleryParams);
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
        selectorCard.addView(iconTitle(R.drawable.ic_camera_color, "Câmera das gravações"));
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
        final Button[] selectedOption = new Button[1];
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
            if (selected) selectedOption[0] = option;
            selectorRow.addView(option, op);
        }
        android.widget.HorizontalScrollView selectorScroll =
                new android.widget.HorizontalScrollView(this);
        selectorScroll.setHorizontalScrollBarEnabled(false);
        selectorScroll.addView(selectorRow);
        selectorCard.addView(selectorScroll);
        // v0.81: ao selecionar, a aba reconstrói e o seletor
        // voltava pra esquerda; trava a rolagem centrada na
        // câmera selecionada.
        selectorScroll.post(new Runnable() {
            @Override public void run() {
                Button sel = selectedOption[0];
                if (sel == null) return;
                int target = sel.getLeft()
                        - (selectorScroll.getWidth() - sel.getWidth()) / 2;
                int max = Math.max(0, selectorRow.getWidth()
                        - selectorScroll.getWidth());
                selectorScroll.scrollTo(
                        Math.max(0, Math.min(max, target)), 0);
            }
        });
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

        // v0.80-teste: a lista de segmentos soltos saiu da aba
        // (pedido do Christian). Os segmentos continuam existindo
        // por dentro (linha do tempo, trecho, sobrescrita); aqui
        // fica so o resumo de todas as cameras + o botao de
        // formatar a pasta de segmentos.
        List<File> allRecs = listRecordings();
        int segCount = 0;
        long segBytes = 0;
        for (File f : allRecs) {
            if (isInProgress(f)) continue;
            String fp = f.getAbsolutePath();
            if (fp.contains("/exportacoes/") || fp.contains("/fotos/"))
                continue;
            segCount++;
            segBytes += recSize(f);
        }
        LinearLayout formatCard = cardBox(card());
        content.addView(formatCard, matchWrap(16));
        formatCard.addView(iconTitle(R.drawable.ic_trash,
                "Limpar armazenamento"));
        formatCard.addView(text(segCount == 0
                ? "Nenhum segmento gravado de nenhuma câmera."
                : segCount + " segmento(s) de todas as câmeras e dias"
                        + " · " + NvrService.formatBytes(segBytes)
                        + " no total.",
                14, muted(), false), matchWrap(8));
        formatCard.addView(text("Apaga todos os segmentos de gravação "
                + "de todos os armazenamentos e para a gravação. "
                + "As fotos e os trechos da Galeria NV-CAT NÃO são "
                + "apagados.", 13, muted(), false), matchWrap(6));
        Button formatBtn = oneLine(pillButton(
                "Apagar todas as gravações",
                isDark() ? softPink() : Color.rgb(252, 232, 230),
                Color.rgb(211, 47, 47)), 15);
        setBtnIcon(formatBtn, R.drawable.ic_trash,
                Color.rgb(211, 47, 47));
        formatBtn.setTag("rec_delete_all_recordings");
        formatBtn.setContentDescription("Apagar todas as gravações: "
                + "formata a pasta de segmentos de todas as câmeras. "
                + "Fotos e trechos da Galeria NV-CAT ficam.");
        formatBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                buzz();
                confirmFormatAllRecordings();
            }
        });
        LinearLayout.LayoutParams formatParams = matchWrap(14);
        formatParams.height = dp(54);
        formatCard.addView(formatBtn, formatParams);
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
            long nextStart = i + 1 < n
                    ? recModified(dayRecs.get(i + 1)) : 0;
            ends[i] = recEnd(dayRecs.get(i), starts[i], nextStart);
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
        // v1.09-teste: nesta tela a timeline e SO exibicao
        // (pedido do Christian): toque/arrasto na trilha nao
        // abre reproducao; zoom + barra de rolagem deslizam a
        // janela e o botao "Reproduzir Gravação" entra na reproducao.
        timelineWidget.setDisplayOnly(true);
        timelineWidget.setContentDescription("Linha do tempo de "
                + chName(channel) + " em " + dayLabel
                + ". Somente exibição: use o zoom e a barra de "
                + "rolagem, e toque em Reproduzir Gravação para assistir.");
        final TimelineView widget = timelineWidget;
        widget.setListener(new TimelineView.Listener() {
            @Override public void onScrub(long timeMs) {
                tlPlayhead = timeMs;
                if (tlPlayheadLabel != null)
                    tlPlayheadLabel.setText(clockLabel(timeMs));
            }
            @Override public void onOpen(long timeMs) {
                playbackFullscreen = playbackLandscapePref();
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
        zoomRow.addView(zoomOut, new LinearLayout.LayoutParams(dp(48), dp(44)));
        zoomRow.addView(tlZoomLabel, new LinearLayout.LayoutParams(
                dp(52), ViewGroup.LayoutParams.WRAP_CONTENT));
        zoomRow.addView(zoomIn, new LinearLayout.LayoutParams(dp(48), dp(44)));
        // v1.09-teste: barra de rolagem ao lado do zoom.
        zoomRow.addView(timelineScrollBar(widget,
                isDark() ? Color.rgb(36, 50, 76)
                        : Color.rgb(190, 216, 242),
                isDark() ? Color.rgb(96, 165, 250)
                        : Color.rgb(37, 99, 235),
                "rec_timeline_scroll"), scrollBarParams());
        if (tlDay == dayStartOf(now) && recordingDesiredFor(channel)) {
            Button nowBtn = oneLine(pillButton("● Agora", softPink(),
                    Color.rgb(211, 47, 47)), 13);
            nowBtn.setPadding(dp(10), dp(8), dp(10), dp(8));
            nowBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { widget.goToNow(); }
            });
            if (screenWidthDp() >= 430) {
                LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
                np.leftMargin = dp(8);
                zoomRow.addView(nowBtn, np);
            } else {
                // Tela estreita: Agora sobe pro cabecalho (ao
                // lado do relogio) pra barra de rolagem nao
                // ficar espremida nem nada cortar.
                LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
                np.rightMargin = dp(8);
                head.addView(nowBtn, 1, np);
            }
        }
        daysBox.addView(zoomRow, matchWrap(4));
        // Dica em linha propria: na mesma linha do zoom/Agora ela
        // espremia na vertical na borda direita (foto 13/12).
        TextView hint = text(isTv()
                ? "Setas deslizam a janela · VOL +/- zoom · Reproduzir Gravação para assistir"
                : "Puxe a barra ao lado do zoom, puxada a puxada · Reproduzir Gravação para assistir",
                12, muted(), false);
        daysBox.addView(hint, matchWrap(2));
        // v1.09-teste: unico caminho desta tela pra reproducao.
        // Abre no horario selecionado; se a janela deslizou pra
        // longe dele, abre no centro da janela visivel (buraco
        // pula pra proxima gravacao, como antes).
        Button openTimeline = oneLine(pillButton("Reproduzir Gravação",
                Color.rgb(37, 99, 235), Color.WHITE), 15);
        openTimeline.setTag("rec_open_timeline");
        setBtnIcon(openTimeline, R.drawable.ic_play, Color.WHITE);
        openTimeline.setContentDescription("Reproduzir gravação de "
                + chName(channel));
        openTimeline.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                long openAt = tlPlayhead;
                if (openAt < tlWindowStart
                        || openAt > tlWindowStart + tlWindowDur)
                    openAt = tlWindowStart + tlWindowDur / 2;
                playbackFullscreen = playbackLandscapePref();
                DiagLog.log("Reproduzir Gravação: " + clockLabel(openAt)
                        + " (" + (playbackFullscreen
                                ? "horizontal" : "vertical") + ").");
                openPlaybackAt(openAt, dayRecs, starts, ends, channel);
            }
        });
        LinearLayout.LayoutParams openParams = matchWrap(10);
        openParams.height = dp(48);
        daysBox.addView(openTimeline, openParams);
    }

    // v1.09-teste: barra de rolagem da timeline ao lado dos
    // botoes de zoom (pedido do Christian 14/12). Polegar
    // proporcional a janela visivel dentro do dia; arrastar
    // desliza a janela sem buscar reproducao.
    private TimelineScrollBar timelineScrollBar(TimelineView widget,
            int trackColor, int thumbColor, String tag) {
        TimelineScrollBar bar = new TimelineScrollBar(this);
        bar.setTag(tag);
        bar.bind(widget, trackColor, thumbColor);
        return bar;
    }
    private LinearLayout.LayoutParams scrollBarParams() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                0, dp(36), 1f);
        p.leftMargin = dp(8);
        return p;
    }
    // v1.09-teste: orientacao da reproducao lembrada (Girar
    // igual ao ao vivo); abrir pela timeline respeita a ultima
    // escolha, padrao vertical com o painel embaixo.
    private boolean playbackLandscapePref() {
        return prefs().getBoolean("pb_landscape", false);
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
        for (int i = 0; i < recs.size(); i++) {
            long nextStart = i + 1 < recs.size() ? starts[i + 1] : 0;
            ends[i] = recEnd(recs.get(i), starts[i], nextStart);
        }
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
        togglePlaybackFullscreen(true);
    }
    private void togglePlaybackFullscreen(boolean remember) {
        if (screen != 6) return;
        if (segmentPlayer != null) {
            playbackStartOffsetMs = Math.max(0, segmentPlayer.positionMs());
            playbackResumePaused = segmentPlayer.isPaused();
        }
        playbackFullscreen = !playbackFullscreen;
        pbPanelVisible = true;
        if (remember && !isTv())
            prefs().edit().putBoolean("pb_landscape",
                    playbackFullscreen).apply();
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
                    staging = new File(dir, "trecho_canal"
                            + (channel + 1) + "_" + stamp + "_a_"
                            + endStamp + ".mp4");
                    Fmp4.Writer writer = null;
                    long outPtsUs = 0;
                    long written = 0;
                    long writtenAudio = 0;
                    long clipFirstClockMs = -1;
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
                                writer = info.audioRate > 0
                                        ? new Fmp4.Writer(staging, info.hevc,
                                                cfg.vps, cfg.sps, cfg.pps,
                                                info.width, info.height,
                                                info.audioRate,
                                                info.audioChannels,
                                                info.audioAsc)
                                        : new Fmp4.Writer(staging, info.hevc,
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
                            // v0.85: video e audio intercalados pelo
                            // relogio, para os fragmentos sairem em
                            // ordem nas duas trilhas.
                            int ai = 0;
                            for (int i = first; i < info.samples.size(); i++) {
                                Fmp4.Sample sm = info.samples.get(i);
                                long clock = segClock + sm.ptsUs / 1000;
                                if (clock > endClock) break;
                                byte[] frame = Fmp4.sampleToAnnexB(data, sm,
                                        info.hevc);
                                if (frame.length == 0) continue;
                                if (clipFirstClockMs < 0)
                                    clipFirstClockMs = clock;
                                writer.writeSample(frame, outPtsUs, sm.key);
                                written++;
                                started = true;
                                if (writer.hasAudio()) {
                                    while (ai < info.audioSamples.size()) {
                                        Fmp4.Sample as =
                                                info.audioSamples.get(ai);
                                        long aClock = segClock
                                                + as.ptsUs / 1000;
                                        if (aClock > clock) break;
                                        ai++;
                                        if (aClock < clipFirstClockMs
                                                || aClock > endClock)
                                            continue;
                                        byte[] aac = new byte[as.size];
                                        System.arraycopy(data, as.offset,
                                                aac, 0, as.size);
                                        long aPts = (aClock
                                                - clipFirstClockMs) * 1000
                                                + (as.ptsUs % 1000);
                                        writer.writeAudioSample(aac, aPts);
                                        writtenAudio++;
                                    }
                                }
                                long durUs = 66666;
                                if (i + 1 < info.samples.size()) {
                                    durUs = info.samples.get(i + 1).ptsUs
                                            - sm.ptsUs;
                                    if (durUs < 20000 || durUs > 200000)
                                        durUs = 66666;
                                }
                                outPtsUs += durUs;
                            }
                            // Audio restante do segmento ate o fim.
                            if (writer.hasAudio() && clipFirstClockMs >= 0) {
                                while (ai < info.audioSamples.size()) {
                                    Fmp4.Sample as = info.audioSamples.get(ai++);
                                    long aClock = segClock + as.ptsUs / 1000;
                                    if (aClock < clipFirstClockMs
                                            || aClock > endClock) continue;
                                    byte[] aac = new byte[as.size];
                                    System.arraycopy(data, as.offset, aac,
                                            0, as.size);
                                    writer.writeAudioSample(aac,
                                            (aClock - clipFirstClockMs) * 1000
                                                    + (as.ptsUs % 1000));
                                    writtenAudio++;
                                }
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
                    // Marca d'agua branca no canto (estilo Yoosee):
                    // transcodifica SO a copia exportada; se falhar,
                    // entrega o trecho original sem marca.
                    File marked = new File(dir, "trecho_marcado.mp4");
                    if (Watermark.transcodeClip(staging, marked,
                            MainActivity.this)) {
                        Fmp4.Info mc = Fmp4.parse(marked);
                        if (mc.playable() || marked.length() > 0) {
                            staging.delete();
                            marked.renameTo(staging);
                        } else marked.delete();
                    } else if (marked.exists()) marked.delete();
                    resultPath = staging.getAbsolutePath();
                    // Pasta propria de trechos (todas as cameras),
                    // visivel na galeria do aparelho e na Galeria
                    // NV-CAT. Os segmentos continuam escondidos.
                    PublicStorage.GalleryItem pub =
                            PublicStorage.publishToGallery(
                                    MainActivity.this, staging, true);
                    if (pub != null) {
                        resultUri = pub.uri.toString();
                        resultPath = PublicStorage.GALLERY_CLIPS_HUMAN
                                + "/" + pub.name;
                        staging.delete();
                    } else {
                        DiagLog.log("Trecho: publicacao na galeria "
                                + "falhou; ficou em " + staging);
                    }
                    DiagLog.log("Trecho exportado: " + resultPath + " ("
                            + check.detail() + ", " + written + " amostras, "
                            + writtenAudio + " de audio, "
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
        final long[] pbDurationMs = {0};
        final int token = ++pbTickerToken;
        pbScrubbing = false;
        if (!fs) header(content, "Reprodução", (playbackChannel >= 0
                ? chName(playbackChannel) + " · canal " + (playbackChannel + 1)
                : "Câmera") + " · " + when
                + (liveSeg ? " · \u25cf gravando agora" : ""));

        // ----- video + toque pausa/reproduz + botao tela cheia -----
        // v0.78-teste: largura util real = tela - padding do
        // conteudo (20+20) - padding da moldura preta (6+6);
        // antes a superficie nascia 12dp mais larga que a
        // moldura e o video vazava pra fora dela.
        int availW = fs ? screenWidthDp()
                : Math.min(screenWidthDp() - 52, isTv() ? 760 : 560);
        int availH = fs ? screenHeightDp() : Math.round(availW * 9f / 16f);
        int videoW = Math.min(availW, Math.round(availH * 16f / 9f));
        int videoH = Math.round(videoW * 9f / 16f);
        final FrameLayout videoFrame = new FrameLayout(this);
        videoFrame.setBackground(rounded(Color.BLACK, 18));
        videoFrame.setClipToOutline(true);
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
        // v1.11-teste: este e o UNICO botao de minimizar da
        // horizontal (canto superior direito, cantos pra
        // dentro). Campo 14/12 13:29: havia um segundo botao
        // redondo sem simbolo ao lado dele (o Girar da v1.09)
        // fazendo a mesma coisa -- removido, fica so este.
        Button fsBtn = pillButton("", Color.argb(140, 0, 0, 0), Color.WHITE);
        setBtnIconCenter(fsBtn, fs ? R.drawable.ic_fullscreen_exit
                : R.drawable.ic_fullscreen, Color.WHITE);
        fsBtn.setContentDescription(fs
                ? "Minimizar, voltar para a vertical com painel embaixo"
                : "Tela cheia");
        fsBtn.setTag("pb_fs");
        FrameLayout.LayoutParams fsParams = new FrameLayout.LayoutParams(dp(48), dp(48));
        fsParams.gravity = Gravity.TOP | Gravity.RIGHT;
        fsParams.rightMargin = dp(12); fsParams.topMargin = dp(12);
        videoFrame.addView(fsBtn, fsParams);
        fsBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                toast(playbackFullscreen
                        ? "Interface na vertical"
                        : "Interface na horizontal");
                togglePlaybackFullscreen();
            }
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
        zoomRow.addView(zoomOut, new LinearLayout.LayoutParams(dp(48), dp(40)));
        zoomRow.addView(zoomLabel, new LinearLayout.LayoutParams(
                dp(52), ViewGroup.LayoutParams.WRAP_CONTENT));
        zoomRow.addView(zoomIn, new LinearLayout.LayoutParams(dp(48), dp(40)));
        // v1.09-teste: barra de rolagem ao lado do zoom tambem
        // na reproducao (vertical e horizontal); deslizar so
        // move a janela, nao busca -- a busca continua no
        // arrasto da propria timeline.
        zoomRow.addView(timelineScrollBar(widget,
                fs ? Color.argb(90, 120, 150, 190)
                        : (isDark() ? Color.rgb(36, 50, 76)
                                : Color.rgb(190, 216, 242)),
                Color.rgb(96, 165, 250),
                "pb_timeline_scroll"), scrollBarParams());
        if (dayStart == dayStartOf(System.currentTimeMillis())
                && playbackChannel >= 0 && recordingDesiredFor(playbackChannel)) {
            Button nowBtn = oneLine(pillButton("● Agora", softPink(),
                    Color.rgb(211, 47, 47)), 13);
            nowBtn.setPadding(dp(10), dp(8), dp(10), dp(8));
            nowBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    widget.goToNow();
                    widget.commitScrub();
                }
            });
            if (screenWidthDp() >= 430) {
                LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
                np.leftMargin = dp(8);
                zoomRow.addView(nowBtn, np);
            } else {
                LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
                np.rightMargin = dp(8);
                head.addView(nowBtn, 1, np);
            }
        }
        controlsBox.addView(zoomRow);
        TextView hint = text(isTv()
                ? "OK pausa · setas deslizam · segure acelera · VOL +/- zoom da linha do tempo"
                : "Toque no vídeo pausa · arraste pelo relógio · puxe a barra puxada a puxada",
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
        // v1.09-teste: Girar igual ao ao vivo + Ocultar nos
        // DOIS modos (pedido do Christian 14/12: reproducao
        // vertical com o painel embaixo igual ao do ao vivo).
        // Horizontal: Girar/Ocultar sobre o video; vertical:
        // video 16:9 em cima, painel embaixo com Girar/Ocultar
        // na ultima linha. A escolha fica lembrada (pb_landscape).
        // v1.11-teste: Girar so existe na VERTICAL. Na
        // horizontal quem volta pra vertical e o minimizar
        // do canto (fsBtn); o Girar redondo que ficava ao
        // lado dele sem simbolo era duplicado (campo 14/12
        // 13:29) e foi removido da horizontal.
        final Button girarBtn = oneLine(pillButton("Girar",
                softBlue(), fg()), 14);
        girarBtn.setTag("pb_girar");
        girarBtn.setContentDescription(
                "Girar para a horizontal, tela cheia");
        setBtnIcon(girarBtn, R.drawable.ic_rotate, fg());
        girarBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                toast(playbackFullscreen
                        ? "Interface na vertical"
                        : "Interface na horizontal");
                DiagLog.log("Playback Girar -> "
                        + (playbackFullscreen
                                ? "vertical" : "horizontal"));
                togglePlaybackFullscreen();
            }
        });
        final Button hideBtn = oneLine(pillButton(
                fs ? "Ocultar" : "Ocultar painel",
                fs ? Color.argb(140, 0, 0, 0) : softBlue(),
                fs ? Color.WHITE : fg()), 13);
        hideBtn.setContentDescription("Ocultar painel");
        hideBtn.setTag("pb_hide");
        final Button showBtn = oneLine(pillButton("Controles",
                fs ? Color.argb(140, 0, 0, 0) : Color.BLACK,
                Color.WHITE), 13);
        showBtn.setContentDescription("Mostrar controles");
        showBtn.setTag("pb_show");
        if (fs) {
            // v0.31: Ocultar some com TODO o overlay (status,
            // Girar, sair da tela cheia, timeline/velocidade/
            // trecho); sobra so o botao pequeno Controles.
            // Tocar no video continua pausando/reproduzindo.
            // Sem Girar aqui (duplicado do minimizar, v1.11):
            // Ocultar encosta no minimizar do canto
            // (12 margem + 48 botao + 8 respiro = 68).
            FrameLayout.LayoutParams hbParams = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
            hbParams.gravity = Gravity.TOP | Gravity.RIGHT;
            hbParams.rightMargin = dp(68); hbParams.topMargin = dp(16);
            videoFrame.addView(hideBtn, hbParams);
            FrameLayout.LayoutParams sbParams = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
            sbParams.gravity = Gravity.TOP | Gravity.RIGHT;
            sbParams.rightMargin = dp(12); sbParams.topMargin = dp(12);
            videoFrame.addView(showBtn, sbParams);
        } else {
            LinearLayout girarRow = new LinearLayout(this);
            girarRow.setOrientation(LinearLayout.HORIZONTAL);
            girarRow.setPadding(0, dp(6), 0, 0);
            girarRow.addView(girarBtn,
                    new LinearLayout.LayoutParams(0, dp(44), 1f));
            LinearLayout.LayoutParams hbLp = new LinearLayout.LayoutParams(
                    0, dp(44), 1f);
            hbLp.leftMargin = dp(6);
            girarRow.addView(hideBtn, hbLp);
            controlsBox.addView(girarRow);
            LinearLayout.LayoutParams sbLp = matchWrap(10);
            sbLp.height = dp(46);
            content.addView(showBtn, sbLp);
        }
        final Runnable applyPanelVis = new Runnable() {
            @Override public void run() {
                int vis = pbPanelVisible ? View.VISIBLE : View.GONE;
                controlsBox.setVisibility(vis);
                status.setVisibility(vis);
                fsBtn.setVisibility(vis);
                girarBtn.setVisibility((fs || isTv()) ? View.GONE : vis);
                hideBtn.setVisibility(vis);
                showBtn.setVisibility(pbPanelVisible
                        ? View.GONE : View.VISIBLE);
            }
        };
        hideBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                pbPanelVisible = false;
                applyPanelVis.run();
                DiagLog.log("Playback " + (fs
                        ? "horizontal" : "vertical")
                        + ": painel ocultado.");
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
                DiagLog.log("Playback " + (fs
                        ? "horizontal" : "vertical")
                        + ": painel exibido.");
                if (isTv()) widget.post(new Runnable() {
                    @Override public void run() {
                        widget.requestFocus();
                    }
                });
            }
        });
        applyPanelVis.run();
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
                    long headMs = (playbackSegStartMs > 0 ? playbackSegStartMs : segStart) + segmentPlayer.positionMs();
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
                if (durationMs > 0) pbDurationMs[0] = durationMs;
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
                                        + chName(playbackChannel)
                                        + (pbDurationMs[0] > 0
                                                ? " às " + clockLabel(
                                                        segStart
                                                        + pbDurationMs[0])
                                                : "") + ".");
                                flashPlaybackIcon(R.drawable.ic_play);
                            }
                        }
                    }, 2500);
                } else {
                    ended[0] = true;
                    status.setText("Fim das gravações de "
                            + (playbackChannel >= 0 ? chName(playbackChannel)
                                    : "deste canal")
                            + (pbDurationMs[0] > 0
                                    ? " às " + clockLabel(
                                            segStart + pbDurationMs[0])
                                    : "") + ".");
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
                playbackSegStartMs = segStart;
                // Emenda gapless no mesmo decoder; fallback EOS.
                segmentPlayer.setNextProvider(
                        new SegmentPlayer.NextProvider() {
                    @Override public SegmentPlayer.Next nextAfter(
                            File cur) {
                        int idx = -1;
                        for (int i = 0; i < playbackList.size(); i++)
                            if (playbackList.get(i).getAbsolutePath()
                                    .equals(playbackPath)) idx = i;
                        if (idx < 0 || idx + 1 >= playbackList.size())
                            return null;
                        File nf = playbackList.get(idx + 1);
                        PublicStorage.Entry pe = PublicStorage
                                .findByPath(MainActivity.this,
                                        nf.getAbsolutePath());
                        if (pe == null && !nf.canRead()) return null;
                        return new SegmentPlayer.Next(nf,
                                pe == null ? null : pe.uri,
                                recModified(nf), nf);
                    }
                    @Override public void onSpliced(
                            SegmentPlayer.Next nx) {
                        playbackPath = nx.file.getAbsolutePath();
                        playbackSegStartMs = nx.startWallMs;
                        for (int i = 0; i < playbackList.size(); i++)
                            if (playbackList.get(i).getAbsolutePath()
                                    .equals(playbackPath))
                                playbackIndex = i;
                    }
                }, segStart);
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
    // ---------- Galeria NV-CAT (v0.58-teste) ----------
    // Fotos tiradas ao vivo (Pictures/NV-CAT) e trechos exportados
    // (Movies/NV-CAT) de TODAS as cameras, visiveis na galeria do
    // aparelho e aqui dentro. Segmentos de gravacao nao entram:
    // continuam escondidos em Download/Gravações NV-CAT.
    private MediaActionSound shutterSound = null;

    private void playShutterSound() {
        try {
            // Pre-carregado e reaproveitado: load() e assincrono,
            // criar na hora do clique sairia mudo na primeira foto.
            if (shutterSound == null) {
                shutterSound = new MediaActionSound();
                shutterSound.load(MediaActionSound.SHUTTER_CLICK);
            }
            shutterSound.play(MediaActionSound.SHUTTER_CLICK);
        } catch (Exception e) {
            DiagLog.log("Foto: som de fotografia falhou: " + e);
        }
    }

    // v0.65-teste (14/12/2026): ao tirar a foto, aparece a
    // polaroide imprimindo no meio da tela -- a foto sai de
    // dentro da camera em loop enquanto o arquivo nao esta
    // 100% salvo. Antes o icone da galeria ja aparecia clicavel
    // e tocar abria uma foto ainda nao pronta (icone no lugar).
    // Quando salva, a polaroide vira o icone da galeria MENOR
    // (v0.58-0.64 ele crescia 2,1x = ~97dp, grande demais),
    // clicavel para abrir o painel da foto. Tocar na polaroide
    // durante o salvamento so agenda a abertura, nao quebra.
    private void startPhotoFlyIcon(View fromButton) {
        try {
            dismissPhotoFly(false);
            photoFlyItem = null;
            photoFlyPending = null;
            photoFlyOpenWhenReady = false;
            photoFlyStartedAt = System.currentTimeMillis();
            final FrameLayout decor =
                    (FrameLayout) getWindow().getDecorView();
            // Caixa da polaroide: foto impressa ATRAS do corpo,
            // deslizando para baixo e saindo pela faixa da camera.
            final FrameLayout box = new FrameLayout(this);
            box.setTag("foto_polaroide_imprimindo");
            box.setContentDescription("Carregando foto");
            box.setClickable(true);
            // v0.68: polaroide redesenhada em codigo (canvas) --
            // os PNGs recortados saiam quebrados e o rotulo
            // cortava embaixo. Caixa mais larga/alta: polaroide
            // centrada + rotulo com altura e respiro proprios.
            int boxW = dp(160), boxH = dp(192);
            final PolaroidView polaroid = new PolaroidView(this);
            FrameLayout.LayoutParams polp = new FrameLayout.LayoutParams(
                    dp(136), dp(152), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            box.addView(polaroid, polp);
            TextView label = text("Carregando foto\u2026", 13, fg(), true);
            label.setGravity(Gravity.CENTER);
            label.setSingleLine(true);
            label.setIncludeFontPadding(true);
            label.setPadding(dp(14), dp(6), dp(14), dp(6));
            label.setBackground(rounded(card(), 999));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, dp(34),
                    Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            lp.bottomMargin = dp(2);
            box.addView(label, lp);
            int[] decorLoc = new int[2];
            decor.getLocationOnScreen(decorLoc);
            int startX = decor.getWidth() / 2 - boxW / 2;
            int startY = decor.getHeight() / 2 - boxH / 2;
            if (fromButton != null && fromButton.isShown()) {
                int[] loc = new int[2];
                fromButton.getLocationOnScreen(loc);
                startX = loc[0] - decorLoc[0] + fromButton.getWidth() / 2
                        - boxW / 2;
                startY = loc[1] - decorLoc[1] + fromButton.getHeight() / 2
                        - boxH / 2;
            }
            FrameLayout.LayoutParams p =
                    new FrameLayout.LayoutParams(boxW, boxH);
            p.leftMargin = startX;
            p.topMargin = startY;
            decor.addView(box, p);
            box.bringToFront();
            box.setElevation(dp(32));
            box.post(new Runnable() {
                @Override public void run() { box.bringToFront(); }
            });
            photoFlyBox = box;
            box.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (photoFlyItem != null) {
                        openGalleryItem(photoFlyItem);
                    } else if (photoFlyPending != null
                            || photoFlyBox != null) {
                        photoFlyOpenWhenReady = true;
                        toast("Imprimindo a foto\u2026 j\u00e1 abre na "
                                + "Galeria NV-CAT.");
                    }
                }
            });
            float dx = decor.getWidth() / 2f - (startX + boxW / 2f);
            float dy = decor.getHeight() / 2f - (startY + boxH / 2f);
            box.setAlpha(0.85f);
            box.setScaleX(0.7f);
            box.setScaleY(0.7f);
            box.animate().translationX(dx).translationY(dy)
                    .scaleX(1f).scaleY(1f).alpha(1f)
                    .setDuration(450)
                    .setInterpolator(
                            new android.view.animation.DecelerateInterpolator())
                    .start();
            // Loop da impressao dentro da PolaroidView: foto
            // desliza para fora da fenda com easing, pausa e
            // reinicia com fade (sem salto nem corte).
            polaroid.startPrinting();
            // Seguranca: se o salvamento travar, nao fica para sempre.
            schedulePhotoFlyDismiss(30000);
        } catch (Exception e) {
            DiagLog.log("Foto: animacao da polaroide falhou: " + e);
        }
    }

    // v0.68-teste: polaroide desenhada em codigo (canvas),
    // substituindo os PNGs recortados da referencia (saiam
    // quebrados/pontilhados). Coordenadas de desenho em
    // 136x152 (dp de referencia), escaladas para a view.
    // A foto impressa nasce atras do corpo e desliza para
    // fora pela fenda; o corpo cobre a parte ainda dentro.
    private class PolaroidView extends View {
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
                handler.postDelayed(this, 16);
            }
        };

        PolaroidView(Context c) { super(c); }

        void startPrinting() {
            if (printing) return;
            printing = true;
            cycleStart = System.currentTimeMillis();
            handler.post(tick);
        }

        void stopPrinting() {
            printing = false;
            handler.removeCallbacks(tick);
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

    // Foto 100% salva: polaroide sai e entra o icone da galeria
    // menor (~62dp), clicavel, abrindo o painel da foto.
    private void showPhotoFlyGalleryIcon() {
        try {
            final FrameLayout decor =
                    (FrameLayout) getWindow().getDecorView();
            final ImageView icon = new ImageView(this);
            icon.setImageResource(R.drawable.ic_galeria);
            icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            icon.setClickable(true);
            icon.setFocusable(true);
            icon.setFocusableInTouchMode(false);
            icon.setContentDescription("Abrir a foto na Galeria NV-CAT");
            icon.setTag("foto_galeria_voando");
            int size = dp(46);
            FrameLayout.LayoutParams p =
                    new FrameLayout.LayoutParams(size, size);
            p.leftMargin = decor.getWidth() / 2 - size / 2;
            p.topMargin = decor.getHeight() / 2 - size / 2;
            decor.addView(icon, p);
            icon.bringToFront();
            icon.setElevation(dp(24));
            photoFlyIcon = icon;
            icon.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (photoFlyItem != null) openGalleryItem(photoFlyItem);
                }
            });
            icon.setAlpha(0f);
            icon.setScaleX(0.6f);
            icon.setScaleY(0.6f);
            icon.animate().alpha(1f).scaleX(1.35f).scaleY(1.35f)
                    .setDuration(350)
                    .setInterpolator(new android.view.animation
                            .OvershootInterpolator())
                    .start();
        } catch (Exception e) {
            DiagLog.log("Foto: icone da galeria falhou: " + e);
        }
    }

    private void schedulePhotoFlyDismiss(long delayMs) {
        if (photoFlyDismiss != null)
            handler.removeCallbacks(photoFlyDismiss);
        photoFlyDismiss = new Runnable() {
            @Override public void run() { dismissPhotoFly(true); }
        };
        handler.postDelayed(photoFlyDismiss, delayMs);
    }

    private void photoFlySaved(final PublicStorage.GalleryItem item) {
        if (item == null) {
            photoFlyItem = null;
            photoFlyPending = null;
            // Falhou: polaroide some; o erro honesto ja vai no toast.
            dismissPhotoFly(true);
            return;
        }
        // v0.67: a polaroide fica visivel no minimo 1,8s (um ciclo
        // de impressao inteiro), mesmo se o salvamento for rapido.
        // O item fica PENDENTE ate a troca, senao o loop de
        // impressao parava na hora (ele checa photoFlyItem).
        long elapsed = System.currentTimeMillis() - photoFlyStartedAt;
        if (photoFlyBox != null && elapsed < 1800) {
            photoFlyPending = item;
            handler.postDelayed(new Runnable() {
                @Override public void run() {
                    if (photoFlyPending == item) photoFlySaved(item);
                }
            }, 1800 - elapsed);
            return;
        }
        photoFlyPending = null;
        photoFlyItem = item;
        if (photoFlyOpenWhenReady) {
            openGalleryItem(item);
            return;
        }
        // Pronta: troca a polaroide pelo icone menor clicavel.
        removePhotoFlyBox();
        showPhotoFlyGalleryIcon();
        schedulePhotoFlyDismiss(5000);
    }

    private void removePhotoFlyBox() {
        final View box = photoFlyBox;
        photoFlyBox = null;
        if (box == null) return;
        box.animate().cancel();
        if (box instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) box;
            for (int i = 0; i < g.getChildCount(); i++)
                g.getChildAt(i).animate().cancel();
        }
        if (box.getParent() instanceof ViewGroup)
            ((ViewGroup) box.getParent()).removeView(box);
    }

    private void dismissPhotoFly(boolean animate) {
        if (photoFlyDismiss != null) {
            handler.removeCallbacks(photoFlyDismiss);
            photoFlyDismiss = null;
        }
        removePhotoFlyBox();
        photoFlyPending = null;
        final ImageView icon = photoFlyIcon;
        photoFlyIcon = null;
        photoFlyOpenWhenReady = false;
        if (icon == null) return;
        if (animate && icon.getParent() != null) {
            icon.animate().alpha(0f).setDuration(300)
                    .withEndAction(new Runnable() {
                        @Override public void run() {
                            if (icon.getParent() instanceof ViewGroup)
                                ((ViewGroup) icon.getParent())
                                        .removeView(icon);
                        }
                    }).start();
        } else if (icon.getParent() instanceof ViewGroup) {
            ((ViewGroup) icon.getParent()).removeView(icon);
        }
    }

    private void captureGalleryClipState() {
        if (galleryViewerItem == null || !galleryViewerItem.video)
            return;
        galleryClipResumeUri = galleryViewerItem.uri.toString();
        if (galleryClipEnded) {
            galleryClipResumeMs = 0;
            galleryClipResumePaused = true;
        } else if (segmentPlayer != null) {
            galleryClipResumeMs = segmentPlayer.positionMs();
            galleryClipResumePaused = segmentPlayer.isPaused();
        }
    }

    private void openGalleryItem(PublicStorage.GalleryItem item) {
        if (item == null) return;
        dismissPhotoFly(false);
        galleryViewerItem = item;
        galleryClipResumeMs = 0;
        galleryClipResumePaused = false;
        galleryClipEnded = false;
        galleryClipResumeUri = item.uri.toString();
        // v0.62-teste: primeiro toque (grade ou icone voando)
        // abre o painel de detalhes (foto + nome/data/tamanho +
        // Anterior/Proxima/Compartilhar/Apagar). A tela cheia
        // horizontal so abre ao tocar na foto dentro do painel.
        showScreen(9);
    }

    // ---------- Selecao multipla da galeria (v0.69-teste) ----------
    // Pressionar e segurar um cartaozinho vibra e entra no modo
    // de selecao com ele ja selecionado; tocar alterna. Barra
    // com contagem + Voltar / Selecionar todas / Apagar. Back
    // sai do modo antes de sair da galeria.
    private void buildGallerySelectionBar(LinearLayout content) {
        LinearLayout bar = cardBox(softBlue());
        content.addView(bar, matchWrap(14));
        gallerySelCount = text("", 16, fg(), true);
        bar.addView(gallerySelCount);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button back = oneLine(pillButton("Voltar", card(), fg()), 12);
        back.setContentDescription("Sair do modo de seleção");
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                exitGallerySelection();
            }
        });
        Button all = oneLine(pillButton("Selecionar todas",
                card(), fg()), 12);
        all.setContentDescription("Selecionar todas da aba atual");
        all.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (galleryItems != null) {
                    for (PublicStorage.GalleryItem it : galleryItems)
                        gallerySelected.add(it.uri.toString());
                }
                refreshGallerySelection();
            }
        });
        gallerySelDelete = oneLine(pillButton("Apagar",
                softPink(), Color.rgb(211, 47, 47)), 12);
        setBtnIcon(gallerySelDelete, R.drawable.ic_trash,
                Color.rgb(211, 47, 47));
        gallerySelDelete.setContentDescription(
                "Apagar fotos e trechos selecionados");
        gallerySelDelete.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                confirmDeleteGallerySelection();
            }
        });
        // v0.70-teste: barra responsiva de verdade. Antes os tres
        // botoes dividiam a largura por peso fixo e o Apagar (icone
        // + padding + texto) nao cabia: virava "Ap...". Agora a
        // largura necessaria e MEDIDA com a fonte real (inclui
        // escala de fonte do aparelho): se os tres nao couberem
        // numa linha, empilha -- Voltar + Selecionar todas em cima,
        // Apagar inteiro embaixo. Padding horizontal menor e texto
        // podendo quebrar em 2 linhas como rede de seguranca:
        // nunca corta com reticencias.
        Button[] selBtns = {back, all, gallerySelDelete};
        for (Button b : selBtns) {
            b.setPadding(dp(6), dp(6), dp(6), dp(6));
            b.setSingleLine(true);
            b.setMaxLines(1);
            b.setEllipsize(null);
            b.setMinHeight(dp(46));
        }
        float density = getResources().getDisplayMetrics().density;
        float fontScale = getResources().getConfiguration().fontScale;
        android.graphics.Paint measure = new android.graphics.Paint();
        measure.setTextSize(12 * tvTextScale() * fontScale * density);
        measure.setTypeface(back.getTypeface());
        // v0.72-teste: o Apagar recebe PRIMEIRO a largura exata
        // que precisa (lixeira + "Apagar" + bola que cresce pros
        // lados com os digitos); Voltar/Selecionar todas dividem
        // o resto (Selecionar todas pode quebrar em 2 linhas).
        // Antes pesos fixos davam ao Apagar menos que o medido e
        // cortava "Apag:" mesmo com a soma cabendo.
        String[] labels = {"Voltar", "Selecionar todas",
                "Apagar"};
        int[] need = new int[3];
        for (int i = 0; i < labels.length; i++) {
            int textDp = Math.round(
                    measure.measureText(labels[i]) / density);
            need[i] = textDp + 12; // padding 6+6
        }
        // v0.74-teste: equilibrio dos tres (Christian: Voltar
        // oval deitado e Selecionar todas quebrando). Fonte 12,
        // padding enxuto, mesma altura 46dp, todos numa linha:
        // Voltar compacto proporcional (~66dp, nem oval em pe
        // nem deitado), Selecionar todas inteiro, Apagar+bola
        // intacto (bola reservada p/ 2 digitos, cresce depois).
        // v0.77-teste: Voltar mais estreito (a escrita tinha
        // espaco de sobra) e Apagar mais largo com respiro
        // confortavel em volta de lixeira+rotulo (estava justo).
        need[0] = Math.max(need[0] + 12, 60);
        back.setPadding(dp(10), dp(6), dp(10), dp(6));
        gallerySelDelete.setCompoundDrawablePadding(dp(6));
        gallerySelDelete.setPadding(dp(14), dp(6), dp(14), dp(6));
        // v0.76-teste: sem bola de contagem no Apagar (o topo
        // "N selecionados" ja mostra); so lixeira + rotulo.
        // v0.77: +28dp de folga pro Apagar respirar.
        need[2] += 20 + 6 + 6 + 28;
        gallerySelDelete.setSingleLine(true);
        gallerySelDelete.setMaxLines(1);
        gallerySelDelete.setEllipsize(null);
        gallerySelDelete.setMinWidth(dp(need[2]));
        int pagePadDp = isTv()
                ? Math.max(48, screenWidthDp() * 5 / 100) : 20;
        int availDp = screenWidthDp() - pagePadDp * 2 - 36;
        // Minimo pros outros dois sem cortar palavra: Voltar
        // inteiro + "Selecionar" (quebra antes de "todas").
        // v0.75-teste: sem corte embaixo dos botoes -- a linha e
        // a barra nao clipam filhos/padding e os botoes nao tem
        // sombra de elevacao pra ser cortada na borda inferior.
        row.setClipChildren(false);
        row.setClipToPadding(false);
        bar.setClipChildren(false);
        bar.setClipToPadding(false);
        for (Button b : selBtns) {
            b.setElevation(0);
            b.setStateListAnimator(null);
        }
        if (need[0] + need[1] + need[2] + 16 <= availDp) {
            // v0.75-teste: o espaco que sobrava a direita do
            // Apagar (larguras exatas somavam menos que a barra)
            // e distribuido entre Voltar e Selecionar todas --
            // metade pra cada -- preenchendo a barra inteira.
            // Apagar mantem a largura exata com a bola intacta.
            // v0.77-teste: do excedente, Voltar leva no maximo
            // 10dp (nao incha de novo); o resto vai pro
            // Selecionar todas, equilibrando a barra cheia.
            int extra = availDp - (need[0] + need[1] + need[2] + 16);
            int backExtra = Math.min(extra / 4, 10);
            int wBack = need[0] + backExtra;
            int wAll = need[1] + (extra - backExtra);
            row.addView(back, new LinearLayout.LayoutParams(
                    dp(wBack), dp(46)));
            LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(
                    dp(wAll), dp(46));
            ap.leftMargin = dp(8);
            row.addView(all, ap);
            LinearLayout.LayoutParams dp2 = new LinearLayout.LayoutParams(
                    dp(need[2]), dp(46));
            dp2.leftMargin = dp(8);
            row.addView(gallerySelDelete, dp2);
            LinearLayout.LayoutParams rowLp = matchWrap(10);
            rowLp.bottomMargin = dp(2);
            bar.addView(row, rowLp);
        } else {
            all.setSingleLine(false);
            all.setMaxLines(2);
            row.addView(back, new LinearLayout.LayoutParams(
                    0, dp(46), 1f));
            LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(
                    0, dp(46), 1.6f);
            ap.leftMargin = dp(8);
            row.addView(all, ap);
            bar.addView(row, matchWrap(10));
            LinearLayout.LayoutParams delLp = matchWrap(8);
            delLp.bottomMargin = dp(2);
            bar.addView(gallerySelDelete, delLp);
        }
        updateGallerySelCount();
    }

    private void updateGallerySelCount() {
        int n = gallerySelected.size();
        if (gallerySelCount != null)
            gallerySelCount.setText(n == 1
                    ? "1 selecionado" : n + " selecionados");
        if (gallerySelDelete != null) {
            // v0.76-teste: Apagar so lixeira + rotulo, sem bola;
            // a contagem fica so no indicador do topo.
            gallerySelDelete.setText("Apagar");
            android.graphics.drawable.Drawable[] cd =
                    gallerySelDelete.getCompoundDrawables();
            gallerySelDelete.setCompoundDrawables(cd[0], null,
                    null, null);
            gallerySelDelete.setCompoundDrawablePadding(dp(6));
            gallerySelDelete.setContentDescription(n == 1
                    ? "Apagar 1 item selecionado"
                    : "Apagar " + n + " itens selecionados");
        }
    }

    private void styleGalleryCell(View cell, TextView check,
                                  PublicStorage.GalleryItem item) {
        boolean sel = gallerySelecting
                && gallerySelected.contains(item.uri.toString());
        GradientDrawable bg = rounded(sel ? softBlue() : card(), 16);
        bg.setStroke(sel ? Math.max(2, dp(3)) : Math.max(1, dp(1)),
                sel ? Color.rgb(37, 99, 235)
                        : isDark() ? Color.rgb(51, 65, 85)
                                : Color.rgb(203, 213, 225));
        cell.setBackground(bg);
        if (check != null) {
            check.setVisibility(gallerySelecting
                    ? View.VISIBLE : View.GONE);
            check.setText(sel ? "\u2713" : "");
            GradientDrawable circle = rounded(sel
                    ? Color.rgb(37, 99, 235)
                    : Color.argb(200, 255, 255, 255), 999);
            circle.setStroke(Math.max(1, dp(2)),
                    Color.rgb(37, 99, 235));
            check.setBackground(circle);
            check.setTextColor(Color.WHITE);
        }
    }

    private void refreshGallerySelection() {
        if (galleryItems != null) {
            for (PublicStorage.GalleryItem it : galleryItems) {
                View cell = galleryCellViews.get(it.uri.toString());
                if (cell != null)
                    styleGalleryCell(cell,
                            galleryCheckViews.get(it.uri.toString()),
                            it);
            }
        }
        updateGallerySelCount();
    }

    private void exitGallerySelection() {
        gallerySelecting = false;
        gallerySelected.clear();
        gallerySelCount = null;
        gallerySelDelete = null;
        if (screen == 8) showScreen(8);
    }

    private void confirmDeleteGallerySelection() {
        final List<PublicStorage.GalleryItem> doomed =
                new ArrayList<PublicStorage.GalleryItem>();
        if (galleryItems != null) {
            for (PublicStorage.GalleryItem it : galleryItems)
                if (gallerySelected.contains(it.uri.toString()))
                    doomed.add(it);
        }
        if (doomed.isEmpty()) {
            toast("Nenhum item selecionado.");
            return;
        }
        int n = doomed.size();
        new android.app.AlertDialog.Builder(MainActivity.this)
                .setTitle(n == 1 ? "Apagar 1 item?"
                        : "Apagar " + n + " itens?")
                .setMessage("Apaga da Galeria NV-CAT e da galeria "
                        + "do aparelho. As gravações contínuas não "
                        + "são afetadas.")
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Apagar",
                        new android.content.DialogInterface
                                .OnClickListener() {
                            @Override public void onClick(
                                    android.content.DialogInterface d,
                                    int which) {
                                new Thread(new Runnable() {
                                    @Override public void run() {
                                        int ok = 0;
                                        for (PublicStorage.GalleryItem it
                                                : doomed)
                                            if (PublicStorage
                                                    .deleteGalleryItem(
                                                            MainActivity.this,
                                                            it))
                                                ok++;
                                        final int done = ok;
                                        handler.post(new Runnable() {
                                            @Override public void run() {
                                                toast(done == doomed.size()
                                                        ? done + (done == 1
                                                                ? " item apagado."
                                                                : " itens apagados.")
                                                        : "Apaguei " + done
                                                                + " de "
                                                                + doomed.size()
                                                                + ".");
                                                exitGallerySelection();
                                            }
                                        });
                                    }
                                }, "nvcat-galeria-apagar-lote").start();
                            }
                        })
                .show();
    }

    private void buildGallery(LinearLayout content) {
        header(content, "Galeria NV-CAT",
                "Fotos e trechos de todas as câmeras");
        LinearLayout info = cardBox(softBlue());
        content.addView(info, matchWrap(16));
        info.addView(iconTitle(R.drawable.ic_galeria,
                "Onde ficam as fotos e os trechos"));
        info.addView(text("Fotos: " + PublicStorage.GALLERY_PHOTOS_REL
                + "  ·  Trechos: " + PublicStorage.GALLERY_CLIPS_REL
                + "\nAparecem também na galeria do aparelho. As "
                + "gravações contínuas não entram aqui nem na "
                + "galeria do aparelho.", 13, muted(), false),
                matchWrap(6));
        // Filtro: tudo / fotos / trechos.
        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setGravity(Gravity.CENTER_VERTICAL);
        String[] labels = {"Tudo", "Fotos", "Trechos"};
        for (int i = 0; i < labels.length; i++) {
            final int filter = i;
            boolean selected = galleryFilter == i;
            Button chip = oneLine(pillButton(labels[i],
                    selected ? Color.BLACK : card(),
                    selected ? Color.WHITE : fg()), 14);
            chip.setContentDescription("Mostrar " + labels[i]
                    .toLowerCase(Locale.US) + " na Galeria NV-CAT"
                    + (selected ? ", selecionado" : ""));
            chip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (galleryFilter == filter) return;
                    galleryFilter = filter;
                    gallerySelecting = false;
                    gallerySelected.clear();
                    showScreen(8);
                }
            });
            LinearLayout.LayoutParams cp =
                    new LinearLayout.LayoutParams(0, dp(46), 1f);
            if (i > 0) cp.leftMargin = dp(8);
            chips.addView(chip, cp);
        }
        content.addView(chips, matchWrap(14));
        if (gallerySelecting) buildGallerySelectionBar(content);
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        content.addView(box, matchWrap(14));
        box.addView(text("Carregando galeria\u2026", 15, fg(), true));
        new Thread(new Runnable() {
            @Override public void run() {
                final List<PublicStorage.GalleryItem> all =
                        PublicStorage.queryGallery(MainActivity.this);
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (screen == 8) fillGallery(box, all);
                    }
                });
            }
        }, "nvcat-galeria-lista").start();
    }

    private void fillGallery(LinearLayout box,
                             List<PublicStorage.GalleryItem> all) {
        box.removeAllViews();
        List<PublicStorage.GalleryItem> items =
                new ArrayList<PublicStorage.GalleryItem>();
        for (PublicStorage.GalleryItem item : all) {
            if (galleryFilter == 1 && item.video) continue;
            if (galleryFilter == 2 && !item.video) continue;
            items.add(item);
        }
        galleryItems = items;
        galleryCellViews.clear();
        galleryCheckViews.clear();
        if (items.isEmpty()) {
            LinearLayout empty = cardBox(card());
            box.addView(empty, matchWrap(0));
            empty.addView(text(galleryFilter == 1
                    ? "Nenhuma foto ainda."
                    : galleryFilter == 2
                            ? "Nenhum trecho exportado ainda."
                            : "Nada por aqui ainda.", 16, fg(), true));
            empty.addView(text("Tire uma foto na tela ao vivo de uma "
                    + "câmera ou exporte um trecho com \"Gravar "
                    + "trecho\" na reprodução: eles aparecem aqui e "
                    + "na galeria do aparelho.", 14, muted(), false),
                    matchWrap(6));
            return;
        }
        int cols = clampDp(screenWidthDp() / 115, 3, 6);
        int padDp = isTv()
                ? Math.max(48, screenWidthDp() * 5 / 100) : 20;
        int cellDp = Math.max(72,
                (screenWidthDp() - padDp * 2 - (cols - 1) * 8) / cols);
        int imgH = cellDp * 3 / 4;
        SimpleDateFormat fmt = new SimpleDateFormat(
                "dd/MM HH:mm", Locale.US);
        LinearLayout row = null;
        for (int i = 0; i < items.size(); i++) {
            if (i % cols == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rp = matchWrap(i == 0 ? 0 : 10);
                box.addView(row, rp);
            }
            final PublicStorage.GalleryItem item = items.get(i);
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            // v0.61-teste: cartaozinho em volta da foto, com
            // rodape de informacoes (data/canal/tamanho). Branco
            // no claro; no escuro a superficie acompanha o tema
            // (card()) pra nao virar um bloco branco no meio da
            // tela escura, e o texto do rodape segue fg()/muted().
            // Fundo/contorno pelo helper (selecao v0.69 muda).
            cell.setPadding(dp(6), dp(6), dp(6), dp(7));
            cell.setClipToOutline(true);
            cell.setElevation(dp(2));
            cell.setFocusable(true);
            cell.setFocusableInTouchMode(false);
            cell.setContentDescription((item.video ? "Trecho " : "Foto ")
                    + item.name + ", "
                    + fmt.format(new Date(item.modifiedMs)));
            if (isTv()) {
                cell.setOnFocusChangeListener(
                        new View.OnFocusChangeListener() {
                            @Override public void onFocusChange(
                                    View v, boolean has) {
                                animateTvFocus(v, has, 1.06f);
                            }
                        });
            }
            FrameLayout wrap = new FrameLayout(this);
            wrap.setBackground(rounded(isDark()
                    ? Color.rgb(15, 23, 42)
                    : Color.rgb(226, 232, 240), 11));
            wrap.setClipToOutline(true);
            final ImageView img = new ImageView(this);
            img.setScaleType(ImageView.ScaleType.CENTER_CROP);
            img.setImageResource(R.drawable.ic_galeria);
            img.setTag(item.uri.toString());
            wrap.addView(img, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            if (item.video) {
                ImageView badge = new ImageView(this);
                badge.setImageResource(R.drawable.ic_play);
                badge.setBackground(rounded(
                        Color.argb(170, 0, 0, 0), 999));
                badge.setPadding(dp(5), dp(5), dp(5), dp(5));
                FrameLayout.LayoutParams bp =
                        new FrameLayout.LayoutParams(dp(30), dp(30));
                bp.gravity = Gravity.BOTTOM | Gravity.LEFT;
                bp.leftMargin = dp(6);
                bp.bottomMargin = dp(6);
                wrap.addView(badge, bp);
            }
            // Selo de selecao (v0.69): circulo no canto superior
            // direito; azul com check quando selecionado.
            TextView check = text("", 15, Color.WHITE, true);
            check.setGravity(Gravity.CENTER);
            FrameLayout.LayoutParams ckp =
                    new FrameLayout.LayoutParams(dp(28), dp(28));
            ckp.gravity = Gravity.TOP | Gravity.RIGHT;
            ckp.topMargin = dp(6);
            ckp.rightMargin = dp(6);
            wrap.addView(check, ckp);
            galleryCellViews.put(item.uri.toString(), cell);
            galleryCheckViews.put(item.uri.toString(), check);
            styleGalleryCell(cell, check, item);
            cell.addView(wrap, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(imgH)));
            // Rodape do cartaozinho: data em cima, canal/tamanho
            // embaixo, cores do tema (legivel claro e escuro).
            TextView date = text(fmt.format(new Date(item.modifiedMs)),
                    11, fg(), true);
            date.setGravity(Gravity.CENTER);
            date.setSingleLine(true);
            date.setEllipsize(TextUtils.TruncateAt.END);
            cell.addView(date, matchWrap(6));
            String canal = "";
            java.util.regex.Matcher canalMatch =
                    java.util.regex.Pattern.compile("canal(\\d+)")
                            .matcher(item.name == null ? "" : item.name);
            if (canalMatch.find())
                canal = "Canal " + canalMatch.group(1) + " \u00b7 ";
            TextView info = text(canal
                    + (item.video ? "Trecho \u00b7 " : "")
                    + formatSize(item.size)
                    + (item.legacy ? " \u00b7 antiga" : ""),
                    10, muted(), false);
            info.setGravity(Gravity.CENTER);
            info.setSingleLine(true);
            info.setEllipsize(TextUtils.TruncateAt.END);
            cell.addView(info, matchWrap(1));
            final TextView checkRef = check;
            cell.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (gallerySelecting) {
                        String key = item.uri.toString();
                        if (gallerySelected.contains(key))
                            gallerySelected.remove(key);
                        else
                            gallerySelected.add(key);
                        styleGalleryCell(v, checkRef, item);
                        updateGallerySelCount();
                    } else {
                        openGalleryItem(item);
                    }
                }
            });
            cell.setOnLongClickListener(
                    new View.OnLongClickListener() {
                        @Override public boolean onLongClick(View v) {
                            buzzStrong();
                            if (!gallerySelecting) {
                                gallerySelecting = true;
                                gallerySelected.clear();
                                gallerySelected.add(item.uri.toString());
                                showScreen(8);
                            } else {
                                String key = item.uri.toString();
                                if (gallerySelected.contains(key))
                                    gallerySelected.remove(key);
                                else
                                    gallerySelected.add(key);
                                styleGalleryCell(v, checkRef, item);
                                updateGallerySelCount();
                            }
                            return true;
                        }
                    });
            LinearLayout.LayoutParams cellParams =
                    new LinearLayout.LayoutParams(0,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i % cols > 0) cellParams.leftMargin = dp(8);
            row.addView(cell, cellParams);
            loadGalleryThumb(img, item, dp(cellDp));
        }
        // Completa a ultima linha para as celulas nao esticarem.
        int rest = items.size() % cols;
        if (rest > 0 && row != null) {
            for (int i = rest; i < cols; i++) {
                View spacer = new View(this);
                LinearLayout.LayoutParams sp =
                        new LinearLayout.LayoutParams(0, 1, 1f);
                sp.leftMargin = dp(8);
                row.addView(spacer, sp);
            }
        }
    }

    private void loadGalleryThumb(final ImageView img,
                                  final PublicStorage.GalleryItem item,
                                  final int targetPx) {
        // Miniatura da grade e foto grande do visualizador tem
        // caches separados (senao o visualizador mostraria a
        // miniatura esticada).
        // Chave por resolucao: a tela cheia (2048) nao reaproveita
        // a foto menor do visualizador antigo e borra no zoom.
        final String key = item.uri.toString() + "#" + targetPx;
        // v0.62-teste: tag = chave completa, senao o retorno
        // assincrono nunca casava com a tag (so a uri) e a foto
        // em alta resolucao nao entrava na primeira abertura.
        img.setTag(key);
        Bitmap cached = galleryThumbs.get(key);
        if (cached != null) {
            img.setImageBitmap(cached);
            return;
        }
        new Thread(new Runnable() {
            @Override public void run() {
                final Bitmap bmp = decodeGalleryBitmap(item, targetPx);
                if (bmp == null) return;
                synchronized (galleryThumbs) {
                    if (galleryThumbs.size() > 120) galleryThumbs.clear();
                    galleryThumbs.put(key, bmp);
                }
                handler.post(new Runnable() {
                    @Override public void run() {
                        if (key.equals(img.getTag()))
                            img.setImageBitmap(bmp);
                    }
                });
            }
        }, "nvcat-galeria-thumb").start();
    }

    private Bitmap decodeGalleryBitmap(PublicStorage.GalleryItem item,
                                       int targetPx) {
        try {
            if (item.video) {
                android.media.MediaMetadataRetriever retriever =
                        new android.media.MediaMetadataRetriever();
                try {
                    retriever.setDataSource(this, item.uri);
                    Bitmap frame = retriever.getFrameAtTime(0,
                            android.media.MediaMetadataRetriever
                                    .OPTION_CLOSEST_SYNC);
                    if (frame == null) return null;
                    return scaleBitmapTo(frame, targetPx);
                } finally {
                    try { retriever.release(); }
                    catch (Exception ignored) {}
                }
            }
            android.graphics.BitmapFactory.Options bounds =
                    new android.graphics.BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            InputStream in = getContentResolver()
                    .openInputStream(item.uri);
            if (in == null) return null;
            android.graphics.BitmapFactory.decodeStream(in, null, bounds);
            in.close();
            int sample = 1;
            while (bounds.outWidth / (sample * 2) >= targetPx
                    && bounds.outHeight / (sample * 2) >= targetPx)
                sample *= 2;
            android.graphics.BitmapFactory.Options opts =
                    new android.graphics.BitmapFactory.Options();
            opts.inSampleSize = sample;
            in = getContentResolver().openInputStream(item.uri);
            if (in == null) return null;
            Bitmap bmp = android.graphics.BitmapFactory
                    .decodeStream(in, null, opts);
            in.close();
            return bmp;
        } catch (Exception e) {
            return null;
        }
    }

    private Bitmap scaleBitmapTo(Bitmap bmp, int targetPx) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        if (w <= targetPx && h <= targetPx) return bmp;
        float scale = (float) targetPx / Math.max(w, h);
        return Bitmap.createScaledBitmap(bmp,
                Math.max(1, Math.round(w * scale)),
                Math.max(1, Math.round(h * scale)), true);
    }

    // ---------- Foto da galeria em tela cheia (v0.61-teste) ----------
    // Horizontal, fundo preto, so o botao voltar no topo esquerdo
    // (some/aparece ao tocar na tela, some sozinho apos alguns
    // segundos). Pinca da zoom, arrastar move com zoom, toque
    // duplo alterna zoom.
    // v0.63-teste: desenho DIRETO no canvas, sem drawable.
    // A v0.62 calculava fit-center certo no papel, mas o
    // ImageView (bounds do drawable escalados por densidade +
    // matriz) ainda esticava a foto na tela 2.16:1 do A06.
    // Agora nao ha drawable nem scaleType no caminho: o
    // retangulo de destino sai dos pixels reais do bitmap e
    // da tela, mesma escala nos dois eixos (16:9 exato,
    // letterbox). Zoom/pan sao transformacao sobre esse
    // retangulo encaixado.
    private class ZoomImageView extends ImageView {
        private Bitmap bmp = null;
        private float zoom = 1f;
        private float panX = 0f, panY = 0f;
        private float lastX = 0f, lastY = 0f;
        private boolean dragging = false;
        private String lastFitLog = "";
        Runnable onTapToggle = null;
        private final android.view.ScaleGestureDetector pinch;
        private final android.view.GestureDetector taps;
        private final android.graphics.Paint paint =
                new android.graphics.Paint(
                        android.graphics.Paint.FILTER_BITMAP_FLAG);

        ZoomImageView(Context c) {
            super(c);
            setBackgroundColor(Color.BLACK);
            pinch = new android.view.ScaleGestureDetector(c,
                    new android.view.ScaleGestureDetector
                            .SimpleOnScaleGestureListener() {
                        @Override public boolean onScale(
                                android.view.ScaleGestureDetector d) {
                            applyZoom(d.getScaleFactor(),
                                    d.getFocusX(), d.getFocusY());
                            return true;
                        }
                        @Override public void onScaleEnd(
                                android.view.ScaleGestureDetector d) {
                            if (zoom < 1.02f) resetZoom();
                            else clampPan();
                        }
                    });
            taps = new android.view.GestureDetector(c,
                    new android.view.GestureDetector
                            .SimpleOnGestureListener() {
                        @Override public boolean onDown(MotionEvent e) {
                            return true;
                        }
                        @Override public boolean onSingleTapConfirmed(
                                MotionEvent e) {
                            if (onTapToggle != null) onTapToggle.run();
                            return true;
                        }
                        @Override public boolean onDoubleTap(
                                MotionEvent e) {
                            if (zoom > 1.05f) resetZoom();
                            else applyZoom(2.5f / zoom,
                                    e.getX(), e.getY());
                            return true;
                        }
                    });
        }

        @Override public void setImageBitmap(Bitmap b) {
            bmp = b;
            resetZoom();
        }

        @Override public void setImageResource(int resId) {
            try {
                bmp = android.graphics.BitmapFactory.decodeResource(
                        getResources(), resId);
            } catch (Exception e) {
                bmp = null;
            }
            resetZoom();
        }

        // Retangulo encaixado (fit-center, letterbox): escala
        // unica = min(telaW/bmpW, telaH/bmpH). Ex.: bitmap
        // 1280x720 em tela 1560x720 -> escala 1.0, destino
        // 1280x720 centrado, barras de 140px dos lados.
        private android.graphics.RectF fitRect() {
            if (bmp == null || getWidth() == 0 || getHeight() == 0)
                return null;
            float scale = Math.min(
                    (float) getWidth() / bmp.getWidth(),
                    (float) getHeight() / bmp.getHeight());
            float w = bmp.getWidth() * scale;
            float h = bmp.getHeight() * scale;
            float left = (getWidth() - w) / 2f;
            float top = (getHeight() - h) / 2f;
            return new android.graphics.RectF(
                    left, top, left + w, top + h);
        }

        @Override protected void onDraw(android.graphics.Canvas cv) {
            cv.drawColor(Color.BLACK);
            android.graphics.RectF fit = fitRect();
            if (fit == null) return;
            String log = "Galeria tela cheia: bitmap "
                    + bmp.getWidth() + "x" + bmp.getHeight()
                    + " tela " + getWidth() + "x" + getHeight()
                    + " exibido " + Math.round(fit.width()) + "x"
                    + Math.round(fit.height()) + " em ("
                    + Math.round(fit.left) + ","
                    + Math.round(fit.top) + ") zoom=" + zoom;
            if (!log.equals(lastFitLog)) {
                lastFitLog = log;
                DiagLog.log(log);
            }
            cv.save();
            // Zoom em volta do centro da tela + pan.
            cv.translate(getWidth() / 2f + panX,
                    getHeight() / 2f + panY);
            cv.scale(zoom, zoom);
            cv.translate(-getWidth() / 2f, -getHeight() / 2f);
            cv.drawBitmap(bmp, null, fit, paint);
            cv.restore();
        }

        @Override protected void onSizeChanged(int w, int h,
                int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            resetZoom();
        }

        private void resetZoom() {
            zoom = 1f;
            panX = 0f;
            panY = 0f;
            invalidate();
        }

        private void applyZoom(float factor, float focusX,
                               float focusY) {
            float target = Math.max(1f, Math.min(5f, zoom * factor));
            if (target == zoom) return;
            // Mantem o ponto sob os dedos parado na tela.
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            panX = focusX - cx
                    - (focusX - cx - panX) * target / zoom;
            panY = focusY - cy
                    - (focusY - cy - panY) * target / zoom;
            zoom = target;
            clampPan();
            invalidate();
        }

        private void clampPan() {
            android.graphics.RectF fit = fitRect();
            if (fit == null) return;
            float dispW = fit.width() * zoom;
            float dispH = fit.height() * zoom;
            float maxX = Math.max(0f, (dispW - getWidth()) / 2f);
            float maxY = Math.max(0f, (dispH - getHeight()) / 2f);
            // Com zoom a foto pode passar da tela; sem zoom o
            // pan e zero e o letterbox fica centrado.
            panX = Math.max(-maxX, Math.min(maxX, panX));
            panY = Math.max(-maxY, Math.min(maxY, panY));
            invalidate();
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (getParent() != null)
                getParent().requestDisallowInterceptTouchEvent(true);
            pinch.onTouchEvent(e);
            taps.onTouchEvent(e);
            int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                lastX = e.getX(); lastY = e.getY();
                dragging = zoom > 1.01f;
            } else if (action == MotionEvent.ACTION_POINTER_DOWN) {
                dragging = false;
            } else if (action == MotionEvent.ACTION_MOVE) {
                if (dragging && e.getPointerCount() == 1
                        && !pinch.isInProgress()) {
                    panX += e.getX() - lastX;
                    panY += e.getY() - lastY;
                    clampPan();
                }
                lastX = e.getX(); lastY = e.getY();
            } else if (action == MotionEvent.ACTION_UP
                    || action == MotionEvent.ACTION_CANCEL) {
                dragging = false;
                if (zoom < 1.02f) resetZoom();
            }
            return true;
        }
    }

    // v0.63-teste: foto do painel de detalhes com a MESMA
    // regra da tela cheia: proporcao da fonte (16:9), nunca
    // estica. Altura medida = largura x bmpH/bmpW (padrao
    // 16:9 antes de carregar) e desenho direto no canvas.
    private class AspectFitImageView extends ImageView {
        private Bitmap bmp = null;
        private final android.graphics.Paint paint =
                new android.graphics.Paint(
                        android.graphics.Paint.FILTER_BITMAP_FLAG);
        AspectFitImageView(Context c) { super(c); }
        @Override public void setImageBitmap(Bitmap b) {
            bmp = b;
            requestLayout();
            invalidate();
        }
        @Override public void setImageResource(int resId) {
            try {
                bmp = android.graphics.BitmapFactory.decodeResource(
                        getResources(), resId);
            } catch (Exception e) { bmp = null; }
            invalidate();
        }
        @Override protected void onMeasure(int wSpec, int hSpec) {
            int w = MeasureSpec.getSize(wSpec);
            float ratio = (bmp != null && bmp.getWidth() > 0
                    && bmp.getHeight() > 0
                    && bmp.getWidth() > bmp.getHeight())
                    ? (float) bmp.getHeight() / bmp.getWidth()
                    : 9f / 16f;
            setMeasuredDimension(w, Math.round(w * ratio));
        }
        @Override protected void onDraw(android.graphics.Canvas cv) {
            if (bmp == null) return;
            float scale = Math.min(
                    (float) getWidth() / bmp.getWidth(),
                    (float) getHeight() / bmp.getHeight());
            float w = bmp.getWidth() * scale;
            float h = bmp.getHeight() * scale;
            float left = (getWidth() - w) / 2f;
            float top = (getHeight() - h) / 2f;
            cv.drawBitmap(bmp, null,
                    new android.graphics.RectF(
                            left, top, left + w, top + h), paint);
        }
    }

    private void buildGalleryPhotoFullscreen(FrameLayout root) {
        final PublicStorage.GalleryItem item = galleryViewerItem;
        root.setBackgroundColor(Color.BLACK);
        final ZoomImageView img = new ZoomImageView(this);
        img.setImageResource(R.drawable.ic_galeria);
        img.setContentDescription(item == null ? "Foto"
                : "Foto " + item.name
                        + ". Toque para mostrar ou esconder o botão "
                        + "voltar. Pinça para dar zoom.");
        if (item != null) img.setTag(item.uri.toString());
        root.addView(img, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        // So o voltar, topo esquerdo, sobre a foto.
        // Fundo preto + voltar branco sobre preto translucido:
        // visivel nos dois temas e sobre foto clara ou escura.
        final Button back = circleButton("",
                Color.argb(205, 0, 0, 0), Color.WHITE, 48);
        back.setContentDescription("Voltar ao painel da foto");
        back.setTag("galeria_foto_voltar");
        setBtnIconCenter(back, R.drawable.ic_back, Color.WHITE);
        back.setElevation(dp(8));
        actionButton(back, Color.argb(205, 0, 0, 0), Color.WHITE,
                new Runnable() {
                    // v0.62-teste: volta pro painel de detalhes,
                    // nao pra grade.
                    @Override public void run() { showScreen(9); }
                });
        FrameLayout.LayoutParams bp =
                new FrameLayout.LayoutParams(dp(48), dp(48));
        bp.gravity = Gravity.TOP | Gravity.LEFT;
        bp.leftMargin = dp(16);
        bp.topMargin = dp(16);
        root.addView(back, bp);
        // Some sozinho; tocar na tela alterna mostrar/esconder.
        final Runnable[] hideBack = new Runnable[1];
        hideBack[0] = new Runnable() {
            @Override public void run() {
                if (screen != 10) return;
                back.animate().alpha(0f).setDuration(250)
                        .withEndAction(new Runnable() {
                            @Override public void run() {
                                if (back.getAlpha() == 0f)
                                    back.setVisibility(View.GONE);
                            }
                        }).start();
            }
        };
        handler.postDelayed(hideBack[0], 3500);
        img.onTapToggle = new Runnable() {
            @Override public void run() {
                handler.removeCallbacks(hideBack[0]);
                if (back.getVisibility() == View.VISIBLE
                        && back.getAlpha() > 0.5f) {
                    hideBack[0].run();
                } else {
                    back.setVisibility(View.VISIBLE);
                    back.animate().alpha(1f).setDuration(200).start();
                    handler.postDelayed(hideBack[0], 3500);
                }
            }
        };
        if (item != null) {
            // Resolucao alta pro zoom nao borrar.
            loadGalleryThumb(img, item, 2048);
        }
    }

    // v0.79-teste: retoma posicao/pausa do trecho ao trocar
    // entre painel e tela cheia. Pausado: deixa o primeiro
    // quadro aparecer antes de pausar (senao fica preto).
    private void applyGalleryClipResume(final Button playPause) {
        if (galleryViewerItem == null || !galleryViewerItem.video
                || segmentPlayer == null
                || !galleryViewerItem.uri.toString()
                        .equals(galleryClipResumeUri))
            return;
        final SegmentPlayer p = segmentPlayer;
        if (galleryClipResumeMs > 0)
            p.seekToMs(galleryClipResumeMs);
        if (galleryClipResumePaused) {
            playPause.setText("Tocar");
            setBtnIcon(playPause, R.drawable.ic_play, Color.WHITE);
            handler.postDelayed(new Runnable() {
                @Override public void run() {
                    if (segmentPlayer == p
                            && galleryClipResumePaused
                            && (screen == 9 || screen == 10))
                        p.pause();
                }
            }, 700);
        }
    }

    // v0.79-teste: trecho em tela cheia horizontal igual a
    // foto. Tocar no video do painel abre; painel de controles
    // proprio (-10s/Pausar/+10s/barra/tempos) sobreposto embaixo
    // + voltar no topo esquerdo. Tocar fora do painel mostra/
    // esconde os dois; somem sozinhos tocando, ficam se pausado.
    // Video 16:9 sem esticar (fit-center, barras pretas).
    private void buildGalleryClipFullscreen(FrameLayout root) {
        final PublicStorage.GalleryItem item = galleryViewerItem;
        root.setBackgroundColor(Color.BLACK);
        final TextureView texture = new TextureView(this);
        texture.setContentDescription(item == null ? "Trecho"
                : "Trecho " + item.name
                        + ". Toque para mostrar ou esconder "
                        + "os controles.");
        root.addView(texture, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        final TextView vStatus = text("Abrindo trecho\u2026",
                14, Color.WHITE, true);
        vStatus.setGravity(Gravity.CENTER);
        root.addView(vStatus, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        // Voltar: mesmo circulo da tela cheia da foto.
        final Button back = circleButton("",
                Color.argb(205, 0, 0, 0), Color.WHITE, 48);
        back.setContentDescription("Voltar ao painel do trecho");
        back.setTag("galeria_trecho_voltar");
        setBtnIconCenter(back, R.drawable.ic_back, Color.WHITE);
        back.setElevation(dp(8));
        actionButton(back, Color.argb(205, 0, 0, 0), Color.WHITE,
                new Runnable() {
                    @Override public void run() { showScreen(9); }
                });
        FrameLayout.LayoutParams bp =
                new FrameLayout.LayoutParams(dp(48), dp(48));
        bp.gravity = Gravity.TOP | Gravity.LEFT;
        bp.leftMargin = dp(16);
        bp.topMargin = dp(16);
        root.addView(back, bp);
        // Painel de controles no nosso estilo, embaixo.
        final LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setBackground(rounded(softBlue(), 18));
        controls.setPadding(dp(12), dp(10), dp(12), dp(10));
        controls.setElevation(dp(8));
        controls.setClickable(true);
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.CENTER_VERTICAL);
        final Button back10 = oneLine(pillButton("-10s",
                card(), fg()), 14);
        back10.setContentDescription("Voltar 10 segundos");
        final Button playPause = oneLine(pillButton("",
                Color.BLACK, Color.WHITE), 14);
        setBtnIcon(playPause, R.drawable.ic_pause, Color.WHITE);
        playPause.setText("Pausar");
        playPause.setContentDescription("Pausar o trecho");
        final Button fwd10 = oneLine(pillButton("+10s",
                card(), fg()), 14);
        fwd10.setContentDescription("Avancar 10 segundos");
        btnRow.addView(back10, new LinearLayout.LayoutParams(
                0, dp(46), 1f));
        LinearLayout.LayoutParams ppParams =
                new LinearLayout.LayoutParams(0, dp(46), 1.3f);
        ppParams.leftMargin = dp(8); ppParams.rightMargin = dp(8);
        btnRow.addView(playPause, ppParams);
        btnRow.addView(fwd10, new LinearLayout.LayoutParams(
                0, dp(46), 1f));
        controls.addView(btnRow);
        LinearLayout seekRow = new LinearLayout(this);
        seekRow.setOrientation(LinearLayout.HORIZONTAL);
        seekRow.setGravity(Gravity.CENTER_VERTICAL);
        final TextView posLabel = text("0:00", 13, fg(), true);
        final TextView durLabel = text("0:00", 13, muted(), false);
        final SeekBar seek = new SeekBar(this);
        seek.setMax(1000);
        seek.setContentDescription("Posicao do trecho");
        seekRow.addView(posLabel);
        LinearLayout.LayoutParams seekParams =
                new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        seekParams.leftMargin = dp(8); seekParams.rightMargin = dp(8);
        seekRow.addView(seek, seekParams);
        seekRow.addView(durLabel);
        controls.addView(seekRow, matchWrap(6));
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(
                screenWidthDp() > 700 ? dp(640)
                        : ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        cp.leftMargin = dp(16); cp.rightMargin = dp(16);
        cp.bottomMargin = dp(16);
        root.addView(controls, cp);

        final boolean[] ended = {false};
        final boolean[] scrubbing = {false};
        final int[] videoSize = {16, 9};
        // Fit-center sem esticar: escala unica nos dois eixos.
        final Runnable applyFit = new Runnable() {
            @Override public void run() {
                int w = texture.getWidth();
                int h = texture.getHeight();
                if (w <= 0 || h <= 0) return;
                float aspect = (float) videoSize[0] / videoSize[1];
                float targetW = Math.min(w, h * aspect);
                float targetH = targetW / aspect;
                android.graphics.Matrix m =
                        new android.graphics.Matrix();
                m.setScale(targetW / w, targetH / h, w / 2f, h / 2f);
                texture.setTransform(m);
            }
        };
        texture.post(applyFit);
        // Mostrar/esconder: toque fora do painel alterna;
        // tocando some sozinho em 3,5s; pausado fica visivel.
        final Runnable[] hideControls = new Runnable[1];
        final Runnable[] showControls = new Runnable[1];
        hideControls[0] = new Runnable() {
            @Override public void run() {
                if (screen != 10) return;
                if (segmentPlayer != null
                        && segmentPlayer.isPaused()) {
                    handler.postDelayed(hideControls[0], 3500);
                    return;
                }
                controls.animate().alpha(0f).setDuration(250)
                        .withEndAction(new Runnable() {
                            @Override public void run() {
                                if (controls.getAlpha() == 0f)
                                    controls.setVisibility(View.GONE);
                            }
                        }).start();
                back.animate().alpha(0f).setDuration(250)
                        .withEndAction(new Runnable() {
                            @Override public void run() {
                                if (back.getAlpha() == 0f)
                                    back.setVisibility(View.GONE);
                            }
                        }).start();
            }
        };
        showControls[0] = new Runnable() {
            @Override public void run() {
                handler.removeCallbacks(hideControls[0]);
                controls.setVisibility(View.VISIBLE);
                back.setVisibility(View.VISIBLE);
                controls.animate().alpha(1f).setDuration(200).start();
                back.animate().alpha(1f).setDuration(200).start();
                handler.postDelayed(hideControls[0], 3500);
            }
        };
        texture.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (controls.getVisibility() == View.VISIBLE
                        && controls.getAlpha() > 0.5f) {
                    handler.removeCallbacks(hideControls[0]);
                    hideControls[0].run();
                } else {
                    showControls[0].run();
                }
            }
        });
        handler.postDelayed(hideControls[0], 3500);
        final Runnable[] ticker = new Runnable[1];
        ticker[0] = new Runnable() {
            @Override public void run() {
                if (screen != 10) return;
                if (segmentPlayer != null && !scrubbing[0]) {
                    long dur = Math.max(1,
                            segmentPlayer.durationMs());
                    long pos = Math.min(dur,
                            segmentPlayer.positionMs());
                    seek.setProgress((int) (pos * 1000 / dur));
                    posLabel.setText(fmtTime((int) pos));
                    durLabel.setText(fmtTime((int) dur));
                }
                handler.postDelayed(ticker[0], 250);
            }
        };
        handler.post(ticker[0]);
        playPause.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (ended[0]) {
                    galleryClipEnded = false;
                    galleryClipResumeMs = 0;
                    galleryClipResumePaused = false;
                    showScreen(10);
                    return;
                }
                if (segmentPlayer == null) return;
                if (segmentPlayer.isPaused()) {
                    galleryClipResumePaused = false;
                    segmentPlayer.resume();
                    playPause.setText("Pausar");
                    setBtnIcon(playPause, R.drawable.ic_pause,
                            Color.WHITE);
                    showControls[0].run();
                } else {
                    galleryClipResumePaused = true;
                    segmentPlayer.pause();
                    playPause.setText("Tocar");
                    setBtnIcon(playPause, R.drawable.ic_play,
                            Color.WHITE);
                    handler.removeCallbacks(hideControls[0]);
                }
            }
        });
        back10.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                showControls[0].run();
                if (segmentPlayer != null && !ended[0])
                    segmentPlayer.seekToMs(Math.max(0,
                            segmentPlayer.positionMs() - 10000));
            }
        });
        fwd10.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                showControls[0].run();
                if (segmentPlayer != null && !ended[0])
                    segmentPlayer.seekToMs(
                            segmentPlayer.positionMs() + 10000);
            }
        });
        seek.setOnSeekBarChangeListener(
                new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb,
                    int progress, boolean fromUser) {
                if (fromUser && segmentPlayer != null) {
                    long dur = Math.max(1,
                            segmentPlayer.durationMs());
                    posLabel.setText(fmtTime(
                            (int) (progress * dur / 1000)));
                }
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {
                scrubbing[0] = true;
                handler.removeCallbacks(hideControls[0]);
            }
            @Override public void onStopTrackingTouch(SeekBar sb) {
                scrubbing[0] = false;
                if (segmentPlayer != null && !ended[0]) {
                    long dur = Math.max(1,
                            segmentPlayer.durationMs());
                    segmentPlayer.seekToMs(
                            sb.getProgress() * dur / 1000);
                }
                showControls[0].run();
            }
        });
        texture.setSurfaceTextureListener(
                new TextureView.SurfaceTextureListener() {
            @Override public void onSurfaceTextureAvailable(
                    SurfaceTexture st, int w, int h) {
                if (screen != 10 || item == null) return;
                stopSegmentPlayer();
                File f = item.filePath != null
                        && !item.filePath.isEmpty()
                        ? new File(item.filePath)
                        : new File(item.name);
                segmentPlayer = new SegmentPlayer(
                        MainActivity.this, f, item.uri,
                        new Surface(st),
                        new SegmentPlayer.Listener() {
                    @Override public void onPrepared(long durMs,
                            int vw, int vh) {
                        if (vw > 0 && vh > 0) {
                            videoSize[0] = vw;
                            videoSize[1] = vh;
                            texture.post(applyFit);
                        }
                        durLabel.setText(fmtTime((int) durMs));
                        DiagLog.log("Galeria trecho tela cheia: "
                                + vw + "x" + vh + " dur="
                                + (durMs / 1000) + "s");
                        applyGalleryClipResume(playPause);
                    }
                    @Override public void onPreparing(
                            boolean preparing) {
                        vStatus.setVisibility(preparing
                                ? View.VISIBLE : View.GONE);
                        if (preparing)
                            vStatus.setText(
                                    "Preparando imagem\u2026");
                    }
                    @Override public void onError(String friendly) {
                        vStatus.setVisibility(View.VISIBLE);
                        vStatus.setText(friendly);
                        ended[0] = true;
                        galleryClipEnded = true;
                        playPause.setText("Tocar");
                        setBtnIcon(playPause, R.drawable.ic_play,
                                Color.WHITE);
                        showControls[0].run();
                    }
                    @Override public void onCompletion() {
                        ended[0] = true;
                        galleryClipEnded = true;
                        playPause.setText("Tocar de novo");
                        setBtnIcon(playPause, R.drawable.ic_play,
                                Color.WHITE);
                        showControls[0].run();
                    }
                });
                segmentPlayer.start();
            }
            @Override public void onSurfaceTextureSizeChanged(
                    SurfaceTexture st, int w, int h) {
                texture.post(applyFit);
            }
            @Override public boolean onSurfaceTextureDestroyed(
                    SurfaceTexture st) {
                stopSegmentPlayer();
                return true;
            }
            @Override public void onSurfaceTextureUpdated(
                    SurfaceTexture st) {}
        });
    }

    private void buildGalleryViewer(LinearLayout content) {
        final PublicStorage.GalleryItem item = galleryViewerItem;
        header(content, "Galeria NV-CAT",
                item == null ? "" : item.video ? "Trecho exportado"
                        : "Foto da câmera");
        Button back = oneLine(pillButton("Voltar à galeria",
                card(), fg()), 14);
        setBtnIcon(back, R.drawable.ic_back, fg());
        back.setContentDescription("Voltar à Galeria NV-CAT");
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showScreen(8); }
        });
        LinearLayout.LayoutParams backParams = matchWrap(16);
        backParams.height = dp(48);
        content.addView(back, backParams);
        if (item == null) {
            content.addView(text("Nenhuma foto ou trecho selecionado.",
                    15, muted(), false), matchWrap(16));
            return;
        }
        LinearLayout card = cardBox(card());
        content.addView(card, matchWrap(14));
        if (item.video) {
            // v0.78-teste: trecho toca no decodificador proprio
            // (SegmentPlayer), nao no MediaPlayer/VideoView: o
            // trecho exportado e HEVC fragmentado e o player
            // padrao do Android mostra preto (mesma causa dos
            // segmentos). Controles no nosso estilo, abaixo do
            // video, sem overlay do sistema sobre os botoes.
            final FrameLayout vFrame = new FrameLayout(this);
            vFrame.setBackground(rounded(Color.BLACK, 18));
            vFrame.setClipToOutline(true);
            int videoH = clampDp((screenWidthDp() - 76) * 9 / 16,
                    160, 520);
            card.addView(vFrame, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(videoH)));
            final TextureView texture = new TextureView(this);
            vFrame.addView(texture, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            final TextView vStatus = text("Abrindo trecho\u2026",
                    14, Color.WHITE, true);
            vStatus.setGravity(Gravity.CENTER);
            vFrame.addView(vStatus, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            // Controles proprios: -10s, play/pausa, +10s, barra, tempos.
            LinearLayout controls = new LinearLayout(this);
            controls.setOrientation(LinearLayout.VERTICAL);
            controls.setBackground(rounded(softBlue(), 18));
            controls.setPadding(dp(12), dp(10), dp(12), dp(10));
            LinearLayout.LayoutParams ctrlParams = matchWrap(12);
            card.addView(controls, ctrlParams);
            LinearLayout btnRow = new LinearLayout(this);
            btnRow.setOrientation(LinearLayout.HORIZONTAL);
            btnRow.setGravity(Gravity.CENTER_VERTICAL);
            final Button back10 = oneLine(pillButton("-10s",
                    card(), fg()), 14);
            back10.setContentDescription("Voltar 10 segundos");
            final Button playPause = oneLine(pillButton("",
                    Color.BLACK, Color.WHITE), 14);
            setBtnIcon(playPause, R.drawable.ic_pause, Color.WHITE);
            playPause.setText("Pausar");
            playPause.setContentDescription("Pausar o trecho");
            final Button fwd10 = oneLine(pillButton("+10s",
                    card(), fg()), 14);
            fwd10.setContentDescription("Avancar 10 segundos");
            btnRow.addView(back10, new LinearLayout.LayoutParams(
                    0, dp(46), 1f));
            LinearLayout.LayoutParams ppParams =
                    new LinearLayout.LayoutParams(0, dp(46), 1.3f);
            ppParams.leftMargin = dp(8); ppParams.rightMargin = dp(8);
            btnRow.addView(playPause, ppParams);
            btnRow.addView(fwd10, new LinearLayout.LayoutParams(
                    0, dp(46), 1f));
            controls.addView(btnRow);
            LinearLayout seekRow = new LinearLayout(this);
            seekRow.setOrientation(LinearLayout.HORIZONTAL);
            seekRow.setGravity(Gravity.CENTER_VERTICAL);
            final TextView posLabel = text("0:00", 13, fg(), true);
            final TextView durLabel = text("0:00", 13, muted(), false);
            final SeekBar seek = new SeekBar(this);
            seek.setMax(1000);
            seek.setContentDescription("Posicao do trecho");
            seekRow.addView(posLabel);
            LinearLayout.LayoutParams seekParams =
                    new LinearLayout.LayoutParams(0,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            seekParams.leftMargin = dp(8); seekParams.rightMargin = dp(8);
            seekRow.addView(seek, seekParams);
            seekRow.addView(durLabel);
            controls.addView(seekRow, matchWrap(6));
            final boolean[] ended = {false};
            final boolean[] scrubbing = {false};
            final Runnable[] ticker = new Runnable[1];
            ticker[0] = new Runnable() {
                @Override public void run() {
                    if (screen != 9) return;
                    if (segmentPlayer != null && !scrubbing[0]) {
                        long dur = Math.max(1,
                                segmentPlayer.durationMs());
                        long pos = Math.min(dur,
                                segmentPlayer.positionMs());
                        seek.setProgress((int) (pos * 1000 / dur));
                        posLabel.setText(fmtTime((int) pos));
                        durLabel.setText(fmtTime((int) dur));
                    }
                    handler.postDelayed(ticker[0], 250);
                }
            };
            handler.post(ticker[0]);
            final Runnable toggle = new Runnable() {
                @Override public void run() {
                    if (ended[0]) {
                        galleryClipEnded = false;
                        galleryClipResumeMs = 0;
                        galleryClipResumePaused = false;
                        showScreen(9);
                        return;
                    }
                    if (segmentPlayer == null) return;
                    if (segmentPlayer.isPaused()) {
                        galleryClipResumePaused = false;
                        segmentPlayer.resume();
                        playPause.setText("Pausar");
                        setBtnIcon(playPause, R.drawable.ic_pause,
                                Color.WHITE);
                    } else {
                        galleryClipResumePaused = true;
                        segmentPlayer.pause();
                        playPause.setText("Tocar");
                        setBtnIcon(playPause, R.drawable.ic_play,
                                Color.WHITE);
                    }
                }
            };
            playPause.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { toggle.run(); }
            });
            // v0.79-teste: tocar no video abre a tela cheia
            // horizontal, igual a foto do painel.
            texture.setContentDescription("Trecho " + item.name
                    + ". Toque para ver em tela cheia.");
            texture.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    showScreen(10);
                }
            });
            back10.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (segmentPlayer != null && !ended[0])
                        segmentPlayer.seekToMs(Math.max(0,
                                segmentPlayer.positionMs() - 10000));
                }
            });
            fwd10.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (segmentPlayer != null && !ended[0])
                        segmentPlayer.seekToMs(
                                segmentPlayer.positionMs() + 10000);
                }
            });
            seek.setOnSeekBarChangeListener(
                    new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar sb,
                        int progress, boolean fromUser) {
                    if (fromUser && segmentPlayer != null) {
                        long dur = Math.max(1,
                                segmentPlayer.durationMs());
                        posLabel.setText(fmtTime(
                                (int) (progress * dur / 1000)));
                    }
                }
                @Override public void onStartTrackingTouch(SeekBar sb) {
                    scrubbing[0] = true;
                }
                @Override public void onStopTrackingTouch(SeekBar sb) {
                    scrubbing[0] = false;
                    if (segmentPlayer != null && !ended[0]) {
                        long dur = Math.max(1,
                                segmentPlayer.durationMs());
                        segmentPlayer.seekToMs(
                                sb.getProgress() * dur / 1000);
                    }
                }
            });
            texture.setSurfaceTextureListener(
                    new TextureView.SurfaceTextureListener() {
                @Override public void onSurfaceTextureAvailable(
                        SurfaceTexture st, int w, int h) {
                    if (screen != 9) return;
                    stopSegmentPlayer();
                    File f = item.filePath != null
                            && !item.filePath.isEmpty()
                            ? new File(item.filePath)
                            : new File(item.name);
                    segmentPlayer = new SegmentPlayer(
                            MainActivity.this, f, item.uri,
                            new Surface(st),
                            new SegmentPlayer.Listener() {
                        @Override public void onPrepared(long durMs,
                                int vw, int vh) {
                            durLabel.setText(fmtTime((int) durMs));
                            DiagLog.log("Galeria trecho: " + vw + "x"
                                    + vh + " dur=" + (durMs / 1000)
                                    + "s (decodificador proprio)");
                            applyGalleryClipResume(playPause);
                        }
                        @Override public void onPreparing(
                                boolean preparing) {
                            vStatus.setVisibility(preparing
                                    ? View.VISIBLE : View.GONE);
                            if (preparing)
                                vStatus.setText("Preparando imagem\u2026");
                        }
                        @Override public void onError(String friendly) {
                            vStatus.setVisibility(View.VISIBLE);
                            vStatus.setText(friendly);
                            ended[0] = true;
                            galleryClipEnded = true;
                            playPause.setText("Tocar");
                            setBtnIcon(playPause, R.drawable.ic_play,
                                    Color.WHITE);
                        }
                        @Override public void onCompletion() {
                            ended[0] = true;
                            galleryClipEnded = true;
                            playPause.setText("Tocar de novo");
                            setBtnIcon(playPause, R.drawable.ic_play,
                                    Color.WHITE);
                        }
                    });
                    segmentPlayer.start();
                }
                @Override public void onSurfaceTextureSizeChanged(
                        SurfaceTexture st, int w, int h) {}
                @Override public boolean onSurfaceTextureDestroyed(
                        SurfaceTexture st) {
                    stopSegmentPlayer();
                    return true;
                }
                @Override public void onSurfaceTextureUpdated(
                        SurfaceTexture st) {}
            });
        } else {
            final AspectFitImageView img =
                    new AspectFitImageView(this);
            img.setImageResource(R.drawable.ic_galeria);
            img.setTag(item.uri.toString());
            // v0.62-teste: tocar na foto do painel abre a tela
            // cheia horizontal (voltar + pinca).
            img.setClickable(true);
            img.setFocusable(true);
            img.setFocusableInTouchMode(false);
            img.setContentDescription("Foto " + item.name
                    + ". Toque para ver em tela cheia.");
            img.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    showScreen(10);
                }
            });
            if (isTv()) {
                img.setOnFocusChangeListener(
                        new View.OnFocusChangeListener() {
                            @Override public void onFocusChange(
                                    View v, boolean has) {
                                animateTvFocus(v, has, 1.03f);
                            }
                        });
            }
            card.addView(img, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            loadGalleryThumb(img, item,
                    getResources().getDisplayMetrics().widthPixels);
        }
        SimpleDateFormat fmt = new SimpleDateFormat(
                "dd/MM/yyyy HH:mm:ss", Locale.US);
        card.addView(text(item.name, 15, fg(), true), matchWrap(12));
        card.addView(text(fmt.format(new Date(item.modifiedMs))
                + " · " + formatSize(item.size)
                + (item.legacy
                        ? " · pasta antiga da câmera (fora da galeria "
                                + "do aparelho)"
                        : " · " + (item.video
                                ? PublicStorage.GALLERY_CLIPS_REL
                                : PublicStorage.GALLERY_PHOTOS_REL)),
                13, muted(), false), matchWrap(4));
        // Anterior / proxima dentro da lista atual da galeria.
        final int index = galleryItems == null ? -1
                : galleryItems.indexOf(item);
        LinearLayout navRow = new LinearLayout(this);
        navRow.setOrientation(LinearLayout.HORIZONTAL);
        Button prev = oneLine(pillButton("Anterior", softBlue(), fg()), 14);
        setBtnIcon(prev, R.drawable.ic_prev, fg());
        prev.setEnabled(index > 0);
        prev.setAlpha(index > 0 ? 1f : 0.4f);
        prev.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (index > 0)
                    openGalleryItem(galleryItems.get(index - 1));
            }
        });
        Button next = oneLine(pillButton("Próxima", softBlue(), fg()), 14);
        setBtnIcon(next, R.drawable.ic_next, fg());
        boolean hasNext = galleryItems != null
                && index >= 0 && index < galleryItems.size() - 1;
        next.setEnabled(hasNext);
        next.setAlpha(hasNext ? 1f : 0.4f);
        next.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (galleryItems != null && index >= 0
                        && index < galleryItems.size() - 1)
                    openGalleryItem(galleryItems.get(index + 1));
            }
        });
        navRow.addView(prev, new LinearLayout.LayoutParams(0, dp(48), 1f));
        LinearLayout.LayoutParams nextParams =
                new LinearLayout.LayoutParams(0, dp(48), 1f);
        nextParams.leftMargin = dp(8);
        navRow.addView(next, nextParams);
        card.addView(navRow, matchWrap(14));
        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        Button share = oneLine(pillButton("Compartilhar",
                Color.BLACK, Color.WHITE), 14);
        share.setContentDescription("Compartilhar "
                + (item.video ? "o trecho" : "a foto"));
        share.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Intent i = new Intent(Intent.ACTION_SEND);
                i.setType(item.video ? "video/mp4" : "image/jpeg");
                i.putExtra(Intent.EXTRA_STREAM, item.uri);
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivity(Intent.createChooser(i,
                        item.video ? "Compartilhar trecho"
                                : "Compartilhar foto"));
            }
        });
        Button delete = oneLine(pillButton("Apagar",
                softPink(), Color.rgb(211, 47, 47)), 14);
        setBtnIcon(delete, R.drawable.ic_trash, Color.rgb(211, 47, 47));
        delete.setContentDescription("Apagar "
                + (item.video ? "o trecho" : "a foto") + " da galeria");
        delete.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                new android.app.AlertDialog.Builder(MainActivity.this)
                        .setTitle(item.video ? "Apagar trecho?"
                                : "Apagar foto?")
                        .setMessage(item.name + "\n\nApaga da Galeria "
                                + "NV-CAT e da galeria do aparelho. "
                                + "As gravações contínuas não são "
                                + "afetadas.")
                        .setNegativeButton("Cancelar", null)
                        .setPositiveButton("Apagar",
                                new android.content.DialogInterface
                                        .OnClickListener() {
                                    @Override public void onClick(
                                            android.content.DialogInterface d,
                                            int which) {
                                        new Thread(new Runnable() {
                                            @Override public void run() {
                                                final boolean ok =
                                                        PublicStorage
                                                        .deleteGalleryItem(
                                                                MainActivity.this,
                                                                item);
                                                handler.post(new Runnable() {
                                                    @Override public void run() {
                                                        toast(ok
                                                                ? "Apagado da galeria."
                                                                : "Não consegui apagar.");
                                                        if (ok) showScreen(8);
                                                    }
                                                });
                                            }
                                        }, "nvcat-galeria-apagar").start();
                                    }
                                })
                        .show();
            }
        });
        actionRow.addView(share,
                new LinearLayout.LayoutParams(0, dp(48), 1f));
        LinearLayout.LayoutParams deleteParams =
                new LinearLayout.LayoutParams(0, dp(48), 1f);
        deleteParams.leftMargin = dp(8);
        actionRow.addView(delete, deleteParams);
        card.addView(actionRow, matchWrap(10));
        // Veio direto do icone voando (sem passar pela grade):
        // carrega a lista em fundo para Anterior/Proxima valerem.
        if (index < 0) {
            new Thread(new Runnable() {
                @Override public void run() {
                    final List<PublicStorage.GalleryItem> all =
                            PublicStorage.queryGallery(MainActivity.this);
                    handler.post(new Runnable() {
                        @Override public void run() {
                            if (screen != 9
                                    || galleryViewerItem != item) return;
                            galleryItems = all;
                            for (PublicStorage.GalleryItem candidate : all) {
                                if (candidate.uri.equals(item.uri)) {
                                    galleryViewerItem = candidate;
                                    break;
                                }
                            }
                            showScreen(9);
                        }
                    });
                }
            }, "nvcat-galeria-lista").start();
        }
    }

    // v0.82-teste (14/12/2026): Ajustes limpos a pedido do
    // Christian -- muitas opcoes que nao se usam mais e seletor
    // de armazenamento colorido demais/pouco intuitivo. Fica o
    // essencial: tema, onde gravar (radio neutro), abrir a
    // pasta, diagnostico, tutorial e sobre. Saem daqui:
    // copiar gravacoes antigas, copiar caminho, organizacao
    // das pastas/LEIA-ME (continua no Diagnostico) e caminhos
    // redundantes. Comportamento de gravacao intacto.
    private int neutralSurface() {
        return isDark() ? Color.rgb(38, 52, 78) : Color.rgb(238, 243, 249);
    }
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
            Button b = oneLine(pillButton(names[i],
                    mode == i ? Color.BLACK : neutralSurface(),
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
        // v1.12-teste: site local (gravacoes locais na rede de casa).
        LinearLayout localSiteBox = cardBox(card());
        content.addView(localSiteBox, matchWrap(14));
        buildLocalSitePanel(localSiteBox);
        LinearLayout alarmBox = cardBox(card());
        content.addView(alarmBox, matchWrap(14));
        buildAlarmPanel(alarmBox);
        // Ao vivo de fora (rede local + rede privada fase 2).
        LinearLayout liveBox = cardBox(card());
        content.addView(liveBox, matchWrap(14));
        buildLivePanel(liveBox);
        Button diagBtn2 = oneLine(pillButton("Diagnóstico", Color.rgb(220,235,248), Color.rgb(36,54,77)), 16);
        diagBtn2.setTag("settings_diag");
        setBtnIconColor(diagBtn2, R.drawable.ic_diag);
        diagBtn2.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showScreen(7); }
        });
        content.addView(diagBtn2, matchWrap(14));
        Button tutorialBtn = oneLine(pillButton("Rever tutorial",
                neutralSurface(), fg()), 16);
        tutorialBtn.setTag("settings_tutorial");
        tutorialBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showOnboarding(0, 3); }
        });
        content.addView(tutorialBtn, matchWrap(14));
        LinearLayout about = cardBox(card());
        content.addView(about, matchWrap(14));
        about.addView(text("NV-CAT v" + appVersion(), 17, fg(), true));
        about.addView(text("Gravador local de câmeras IP (ONVIF/RTSP), "
                + "com identidade por MAC + prova de senha.\n"
                + "By @thianmatos",
                14, muted(), false));
        LinearLayout distribuicao = cardBox(card());
        content.addView(distribuicao, matchWrap(14));
        distribuicao.addView(text("Controle de distribuição", 17, fg(), true));
        distribuicao.addView(text(AVISO_DISTRIBUICAO, 14, muted(), false));
        LinearLayout oficial = cardBox(card());
        content.addView(oficial, matchWrap(14));
        ImageView oficialImg = new ImageView(this);
        oficialImg.setImageResource(R.drawable.aviso_baixe_oficial);
        oficialImg.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams oilp = new LinearLayout.LayoutParams(dp(90), dp(90));
        oilp.gravity = android.view.Gravity.CENTER_HORIZONTAL;
        oficial.addView(oficialImg, oilp);
        TextView oficialTitulo = text(AVISO_OFICIAL_TITULO, 17, fg(), true);
        oficialTitulo.setGravity(android.view.Gravity.CENTER);
        oficial.addView(oficialTitulo);
        TextView oficialCorpo = text("", 14, muted(), false);
        oficialCorpo.setText(avisoOficialTexto());
        oficialCorpo.setLineSpacing(0, 1.3f);
        oficial.addView(oficialCorpo);
    }



    // Janela popup do alarme (referencia do Christian,
    // 17/12/2026): cartao arredondado sobre fundo escurecido,
    // X no canto, titulo com numero + MAC da camera, subtitulo
    // vermelho, sino branco em circulo vermelho e pilula
    // "Deslize para direita para desligar". Responsiva: largura
    // ate 92% da tela (teto 520dp no tablet), altura com rolagem
    // em tela baixa/pequena, texto quebra sem cortar. Claro e
    // escuro. X fecha so a janela (alarme continua e a janela
    // volta no proximo ciclo); deslizar desliga o alarme.
    private Dialog alarmPopup;
    private Boolean lastDndOk;
    private int alarmDismissedCycle = -1;
    private final Runnable alarmPopupTick = new Runnable() {
        @Override public void run() {
            try {
                if (CameraAlarm.isAlarmActive()) {
                    if ((alarmPopup == null || !alarmPopup.isShowing())
                            && CameraAlarm.cycleCount() != alarmDismissedCycle
                            && !isFinishing()) {
                        showAlarmPopup();
                    }
                } else if (alarmPopup != null && alarmPopup.isShowing()) {
                    alarmPopup.dismiss();
                }
            } catch (Exception ignored) {}
            handler.postDelayed(this, 1500);
        }
    };

    private void showAlarmPopup() {
        final boolean dark = isDark();
        final Dialog dialog = new Dialog(this);
        alarmPopup = dialog;
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCancelable(true);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(
                    new ColorDrawable(Color.TRANSPARENT));
            dialog.getWindow().setDimAmount(0.55f);
        }
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int screenH = getResources().getDisplayMetrics().heightPixels;
        int cardW = Math.min((int) (screenW * 0.92f), dp(520));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(24), dp(18), dp(24), dp(24));
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(dark ? Color.rgb(24, 34, 54) : Color.rgb(234, 242, 251));
        cardBg.setCornerRadius(dp(28));
        card.setBackground(cardBg);

        TextView close = text("\u2715", 22,
                dark ? Color.rgb(200, 212, 230) : Color.rgb(40, 50, 65), false);
        close.setGravity(Gravity.END);
        close.setPadding(dp(10), dp(4), dp(2), dp(4));
        close.setContentDescription("Fechar janela do alarme");
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                alarmDismissedCycle = CameraAlarm.cycleCount();
                dialog.dismiss();
            }
        });
        card.addView(close, matchWrap(0));

        StringBuilder title = new StringBuilder();
        for (Integer ch : CameraAlarm.alarmingChannels()) {
            if (title.length() > 0) title.append("\n");
            title.append("Câmera ").append(ch + 1);
            String mac = CameraAlarm.macFor(this, ch);
            if (!mac.isEmpty()) title.append(" (MAC ").append(mac).append(")");
            title.append(" desconectada");
        }
        TextView titleView = text(title.toString(), 25,
                dark ? Color.WHITE : Color.rgb(16, 28, 45), true);
        titleView.setGravity(Gravity.CENTER);
        card.addView(titleView, matchWrap(6));

        TextView sub = text("Verifique a causa e corrija", 16,
                dark ? Color.rgb(255, 138, 128) : Color.rgb(183, 60, 60), false);
        sub.setGravity(Gravity.CENTER);
        card.addView(sub, matchWrap(8));

        int bellSize = screenH < dp(620) ? dp(88) : dp(124);
        FrameLayout bell = new FrameLayout(this);
        GradientDrawable bellBg = new GradientDrawable();
        bellBg.setShape(GradientDrawable.OVAL);
        bellBg.setColor(Color.rgb(229, 32, 32));
        bell.setBackground(bellBg);
        ImageView bellIcon = new ImageView(this);
        bellIcon.setImageResource(R.drawable.ic_bell);
        int iconSize = (int) (bellSize * 0.52f);
        FrameLayout.LayoutParams iconLp = new FrameLayout.LayoutParams(iconSize, iconSize);
        iconLp.gravity = Gravity.CENTER;
        bell.addView(bellIcon, iconLp);
        LinearLayout.LayoutParams bellLp = new LinearLayout.LayoutParams(bellSize, bellSize);
        bellLp.gravity = Gravity.CENTER_HORIZONTAL;
        bellLp.topMargin = dp(24);
        card.addView(bell, bellLp);

        // Pilula deslize-para-desligar.
        final FrameLayout slide = new FrameLayout(this);
        GradientDrawable slideBg = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{Color.rgb(229, 32, 32), Color.rgb(140, 74, 74)});
        slideBg.setCornerRadius(dp(999));
        slide.setBackground(slideBg);
        TextView slideText = text("Deslize para direita\npara desligar", 16,
                Color.WHITE, false);
        slideText.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams stLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        stLp.gravity = Gravity.CENTER;
        stLp.leftMargin = dp(76);
        stLp.rightMargin = dp(52);
        slide.addView(slideText, stLp);
        TextView chevrons = text("\u203a\u203a\u203a", 24,
                Color.argb(170, 255, 255, 255), true);
        FrameLayout.LayoutParams chLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        chLp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
        chLp.rightMargin = dp(16);
        slide.addView(chevrons, chLp);
        final FrameLayout thumb = new FrameLayout(this);
        GradientDrawable thumbBg = new GradientDrawable();
        thumbBg.setShape(GradientDrawable.OVAL);
        thumbBg.setColor(Color.WHITE);
        thumb.setBackground(thumbBg);
        TextView arrow = text("\u2192", 26, Color.rgb(198, 40, 40), true);
        arrow.setGravity(Gravity.CENTER);
        thumb.addView(arrow, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        FrameLayout.LayoutParams thumbLp = new FrameLayout.LayoutParams(dp(60), dp(60));
        thumbLp.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        thumbLp.leftMargin = dp(6);
        slide.addView(thumb, thumbLp);
        LinearLayout.LayoutParams slideLp = matchWrap(28);
        slideLp.height = dp(72);
        card.addView(slide, slideLp);

        final float[] downX = new float[1];
        View.OnTouchListener drag = new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent e) {
                int maxX = Math.max(1, slide.getWidth() - dp(72));
                if (e.getAction() == MotionEvent.ACTION_DOWN) {
                    downX[0] = e.getRawX() - thumb.getTranslationX();
                    return true;
                } else if (e.getAction() == MotionEvent.ACTION_MOVE) {
                    float x = e.getRawX() - downX[0];
                    thumb.setTranslationX(Math.max(0, Math.min(maxX, x)));
                    return true;
                } else if (e.getAction() == MotionEvent.ACTION_UP
                        || e.getAction() == MotionEvent.ACTION_CANCEL) {
                    if (thumb.getTranslationX() > maxX * 0.7f) {
                        CameraAlarm.manualOff();
                        dialog.dismiss();
                    } else {
                        thumb.animate().translationX(0).setDuration(220).start();
                    }
                    return true;
                }
                return false;
            }
        };
        thumb.setOnTouchListener(drag);
        slide.setOnTouchListener(drag);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(card);
        dialog.setContentView(scroll, new ViewGroup.LayoutParams(
                cardW, ViewGroup.LayoutParams.WRAP_CONTENT));
        dialog.show();
        if (dialog.getWindow() != null) {
            android.view.WindowManager.LayoutParams attrs =
                    dialog.getWindow().getAttributes();
            attrs.y = dp(36);
            dialog.getWindow().setAttributes(attrs);
            dialog.getWindow().setLayout(cardW,
                    Math.min(ViewGroup.LayoutParams.WRAP_CONTENT,
                            (int) (screenH * 0.92f)));
        }
    }

    // Alarme de camera desconectada (17/12/2026): 1 hora sem
    // reconectar -> som de alarme, pausa, voz com o numero da
    // camera, repetindo de 5 em 5 minutos ate desligar na mao.
    // Reconectou: para sozinho e fala "Camera N reconectada".
    private void buildAlarmPanel(LinearLayout box) {
        box.addView(text("Alarme de câmera desconectada", 17, fg(), true));
        box.addView(text("Se uma câmera configurada ficar 1 hora sem "
                + "reconectar, o gravador toca um alarme, pausa e fala "
                + "\"Câmera tal desconectada\", repetindo de 5 em 5 "
                + "minutos até desligar manualmente. Se ela reconectar, "
                + "o alarme para sozinho e fala \"Câmera tal reconectada\". "
                + "O som usa o canal de alarme, igual ao despertador: "
                + "fura o silencioso e o Não perturbe comum.",
                13, muted(), false), matchWrap(6));
        box.addView(text(CameraAlarm.statusText(this), 14,
                CameraAlarm.isAlarmActive() ? Color.rgb(183, 28, 28) : fg(),
                CameraAlarm.isAlarmActive()), matchWrap(10));

        final boolean on = prefs().getBoolean("alarm_enabled", true);
        Button toggle = oneLine(pillButton(on ? "Alarme ligado" : "Alarme desligado",
                on ? Color.rgb(46, 125, 50) : neutralSurface(),
                on ? Color.WHITE : fg()), 15);
        toggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                prefs().edit().putBoolean("alarm_enabled", !on).apply();
                if (on) CameraAlarm.manualOff();
                showScreen(3);
            }
        });
        box.addView(toggle, matchWrap(12));

        box.addView(text("Tempo desconectada até alarmar", 14, fg(), true),
                matchWrap(14));
        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setPadding(0, dp(8), 0, 0);
        final long[] thVals = {60_000L, 600_000L, 3600_000L};
        String[] thNames = {"1 min (teste)", "10 min", "1 hora"};
        long thCur = prefs().getLong("alarm_threshold_ms", 3600_000L);
        for (int i = 0; i < thVals.length; i++) {
            final long val = thVals[i];
            Button b = oneLine(pillButton(thNames[i],
                    thCur == val ? Color.BLACK : neutralSurface(),
                    thCur == val ? Color.WHITE : fg()), 13);
            b.setPadding(dp(4), dp(8), dp(4), dp(8));
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    prefs().edit().putLong("alarm_threshold_ms", val).apply();
                    showScreen(3);
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.leftMargin = dp(8);
            row1.addView(b, lp);
        }
        box.addView(row1);

        box.addView(text("Repetição do alarme", 14, fg(), true), matchWrap(14));
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setPadding(0, dp(8), 0, 0);
        final long[] rpVals = {30_000L, 300_000L};
        String[] rpNames = {"30s (teste)", "5 minutos"};
        long rpCur = prefs().getLong("alarm_repeat_ms", 300_000L);
        for (int i = 0; i < rpVals.length; i++) {
            final long val = rpVals[i];
            Button b = oneLine(pillButton(rpNames[i],
                    rpCur == val ? Color.BLACK : neutralSurface(),
                    rpCur == val ? Color.WHITE : fg()), 13);
            b.setPadding(dp(4), dp(8), dp(4), dp(8));
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    prefs().edit().putLong("alarm_repeat_ms", val).apply();
                    showScreen(3);
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.leftMargin = dp(8);
            row2.addView(b, lp);
        }
        box.addView(row2);

        Button test = oneLine(pillButton("Testar som e voz agora",
                Color.rgb(198, 40, 40), Color.WHITE), 15);
        test.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                CameraAlarm.testNow(MainActivity.this);
            }
        });
        box.addView(test, matchWrap(14));

        // Botao + estado ao lado (Christian, 17/12/2026): sem a
        // permissao, "Não permitido"; com ela, botao verde e
        // "Permitido" ao lado. Tela estreita: empilha.
        final boolean dndOk = CameraAlarm.dndAccessGranted(this);
        lastDndOk = dndOk;
        Button dnd = pillButton(dndOk
                        ? "Não perturbe: alarme autorizado a furar"
                        : "Permitir furar o Não perturbe (silêncio total)",
                dndOk ? Color.rgb(46, 125, 50) : neutralSurface(),
                dndOk ? Color.WHITE : fg());
        dnd.setTextSize(14);
        dnd.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!CameraAlarm.dndAccessGranted(MainActivity.this)) {
                    try {
                        startActivity(new Intent(
                                android.provider.Settings
                                        .ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS));
                    } catch (Exception ignored) {}
                }
            }
        });
        TextView dndState = text(dndOk ? "Permitido" : "Não permitido", 14,
                dndOk ? Color.rgb(46, 125, 50) : Color.rgb(198, 40, 40), true);
        dndState.setGravity(Gravity.CENTER);
        dndState.setPadding(dp(14), dp(10), dp(14), dp(10));
        GradientDrawable stateBg = new GradientDrawable();
        stateBg.setCornerRadius(dp(999));
        stateBg.setColor(dndOk ? Color.rgb(232, 245, 233)
                : Color.rgb(255, 235, 238));
        stateBg.setStroke(dp(1), dndOk ? Color.rgb(46, 125, 50)
                : Color.rgb(198, 40, 40));
        dndState.setBackground(stateBg);
        int widthDp = (int) (getResources().getDisplayMetrics().widthPixels
                / getResources().getDisplayMetrics().density);
        LinearLayout dndRow = new LinearLayout(this);
        dndRow.setOrientation(widthDp < 430
                ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        dndRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams dndLp = widthDp < 430
                ? matchWrap(0)
                : new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        dndRow.addView(dnd, dndLp);
        LinearLayout.LayoutParams stateLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        if (widthDp < 430) {
            stateLp.gravity = Gravity.CENTER_HORIZONTAL;
            stateLp.topMargin = dp(8);
        } else {
            stateLp.leftMargin = dp(10);
        }
        dndRow.addView(dndState, stateLp);
        box.addView(dndRow, matchWrap(10));

        if (CameraAlarm.isAlarmActive()) {
            Button off = oneLine(pillButton("Desligar alarme manualmente",
                    Color.rgb(33, 33, 33), Color.WHITE), 15);
            off.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    CameraAlarm.manualOff();
                    showScreen(3);
                }
            });
            box.addView(off, matchWrap(10));
        }
    }

    // ---------- Escolha de armazenamento (sistema do Meu Android NAS) ----------
    // Cartao de radio neutro: circulo vazio ou preenchido com
    // check, nome em negrito e detalhe (espaco livre) embaixo.
    // Sem cor forte, sem caminho tecnico, sem reticencias:
    // a altura acompanha o texto (fonte grande quebra linha).
    private View storageRadio(String tag, String name, String detail,
                              boolean selected, boolean enabled,
                              final Runnable action) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(14), dp(16), dp(14));
        int bg = selected
                ? (isDark() ? Color.rgb(44, 66, 102)
                            : Color.rgb(222, 236, 250))
                : neutralSurface();
        GradientDrawable bgd = rounded(bg, 20);
        bgd.setStroke(dp(selected ? 2 : 1),
                selected ? Color.rgb(56, 110, 180)
                         : (isDark() ? Color.rgb(74, 94, 128)
                                     : Color.rgb(203, 216, 230)));
        row.setBackground(bgd);
        row.setTag(tag);
        row.setContentDescription(name + (selected ? ", selecionado" : ""));
        // Circulo do radio desenhado em codigo.
        TextView radio = new TextView(this);
        radio.setText(selected ? "\u2713" : "");
        radio.setTextColor(Color.WHITE);
        radio.setTextSize(14 * tvTextScale());
        radio.setTypeface(Typeface.DEFAULT_BOLD);
        radio.setGravity(Gravity.CENTER);
        radio.setIncludeFontPadding(false);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        if (selected) {
            circle.setColor(Color.rgb(56, 110, 180));
        } else {
            circle.setColor(Color.TRANSPARENT);
            circle.setStroke(dp(2), isDark() ? Color.rgb(120, 142, 172)
                                             : Color.rgb(150, 168, 190));
        }
        radio.setBackground(circle);
        row.addView(radio, new LinearLayout.LayoutParams(dp(26), dp(26)));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView nameView = text(name, 15,
                enabled ? fg() : muted(), true);
        texts.addView(nameView);
        if (detail != null && !detail.isEmpty())
            texts.addView(text(detail, 13, muted(), false));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tp.leftMargin = dp(12);
        row.addView(texts, tp);
        if (enabled && action != null) {
            row.setClickable(true);
            row.setFocusable(true);
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { action.run(); }
            });
            if (isTv()) tvCardFocus(row, bg, 20, 1.03f);
        } else {
            row.setAlpha(0.65f);
        }
        return row;
    }

    private void buildStoragePicker(LinearLayout storageBox) {
        storageBox.addView(iconTitle(R.drawable.ic_floppy,
                "Onde gravar"));
        storageBox.addView(text("Escolha onde as gravações ficam. "
                + "Trocar vale na próxima gravação e não move "
                + "nem apaga nada.",
                13, muted(), false), matchWrap(6));

        final String mode = NvrService.storageMode(this);
        final List<NvrService.Volume> volumes =
                NvrService.storageVolumes(this);
        if (PublicStorage.supported()) {
            boolean pubSelected = NvrService.MODE_PUBLIC.equals(mode);
            long free = volumes.isEmpty() ? 0 : volumes.get(0).freeBytes;
            storageBox.addView(storageRadio("storage_public",
                    "Pasta pública (recomendado)",
                    "Download/Gravações NV-CAT · "
                            + NvrService.formatBytes(free) + " livres",
                    pubSelected, true, new Runnable() {
                        @Override public void run() {
                            chooseStorage(NvrService.MODE_PUBLIC,
                                    volumes.isEmpty() ? null
                                            : volumes.get(0));
                        }
                    }), matchWrap(12));
        }
        boolean hasRemovable = false;
        for (NvrService.Volume v : volumes)
            if (v.removable) hasRemovable = true;

        for (final NvrService.Volume v : volumes) {
            final boolean selected = v.removable
                    ? (NvrService.MODE_VOLUME.equals(mode)
                            && v.base.getAbsolutePath().equals(
                                    prefs().getString("storage_path", "")))
                    : NvrService.MODE_INTERNAL.equals(mode);
            String name = v.removable ? v.label
                    : "Interno do aparelho";
            String detail = NvrService.formatBytes(v.freeBytes)
                    + " livres de "
                    + NvrService.formatBytes(v.totalBytes)
                    + (v.mounted ? "" : " · não montado")
                    + (v.removable ? " · pasta do app no volume" : "");
            storageBox.addView(storageRadio(
                    "storage_" + v.base.getAbsolutePath(),
                    name, detail, selected, v.mounted,
                    new Runnable() {
                        @Override public void run() {
                            chooseStorage(v.removable
                                    ? NvrService.MODE_VOLUME
                                    : NvrService.MODE_INTERNAL, v);
                        }
                    }), matchWrap(10));
        }

        if (!hasRemovable) {
            storageBox.addView(storageRadio("storage_none",
                    "Cartão / pendrive / HD",
                    "Nenhum conectado agora",
                    false, false, null), matchWrap(10));
        }

        boolean allSelected = NvrService.MODE_ALL.equals(mode);
        long freeAll = 0;
        for (NvrService.Volume v : volumes) freeAll += v.freeBytes;
        storageBox.addView(storageRadio("storage_all",
                "Todos os armazenamentos",
                "Grava onde tiver mais espaço · "
                        + NvrService.formatBytes(freeAll) + " livres",
                allSelected, true, new Runnable() {
                    @Override public void run() {
                        chooseStorage(NvrService.MODE_ALL,
                                NvrService.selectedVolume(
                                        MainActivity.this));
                    }
                }), matchWrap(10));

        // v1.04-teste: Google Drive (nuvem) -- radio neutro igual
        // aos outros; selecionar abre o painel do Drive abaixo.
        boolean driveSelected = NvrService.MODE_DRIVE.equals(mode);
        String driveDetail = DriveStorage.loggedIn(this)
                ? (DriveStorage.accountEmail(this).isEmpty()
                        ? "Conta Google conectada"
                        : DriveStorage.accountEmail(this))
                        + " · teto " + DriveStorage.capGb(this)
                        + " GB (usa até "
                        + DriveStorage.effectiveCapGb(this) + " GB)"
                : "Segmentos sobem pra nuvem com fila offline";
        storageBox.addView(storageRadio("storage_drive",
                "Google Drive (nuvem)", driveDetail,
                driveSelected, true, new Runnable() {
                    @Override public void run() {
                        NvrService.setStorageChoice(MainActivity.this,
                                NvrService.MODE_DRIVE, null);
                        DiagLog.log("Armazenamento: escolha drive.");
                        toast("Armazenamento alterado: Google Drive (nuvem). "
                                + "Vale na próxima gravação; a cópia local "
                                + "fica mantida nesta versão de teste.");
                        DriveStorage.kick(MainActivity.this);
                        if (screen == 3) showScreen(3);
                    }
                }), matchWrap(10));
        if (driveSelected) buildDrivePanel(storageBox);

        if (PublicStorage.supported()) {
            Button open = oneLine(pillButton(
                    "Abrir pasta das gravações",
                    neutralSurface(), fg()), 14);
            open.setTag("storage_open_folder");
            open.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    openPublicFolder();
                }
            });
            storageBox.addView(open, matchWrap(14));
        }
        Button refresh = oneLine(pillButton("Atualizar lista",
                neutralSurface(), fg()), 14);
        setBtnIcon(refresh, R.drawable.ic_rotate, fg());
        refresh.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showScreen(3); }
        });
        storageBox.addView(refresh, matchWrap(10));
    }


    // v1.04-teste: painel do Google Drive dentro de Onde gravar.
    // Login, teto de GB, so-Wi-Fi, backup e estado da fila.
    // Responsivo: chips dividem a largura e quebram sem cortar.
    private void buildDrivePanel(LinearLayout storageBox) {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(16), dp(14), dp(16), dp(14));
        GradientDrawable bgd = rounded(neutralSurface(), 20);
        bgd.setStroke(dp(1), isDark() ? Color.rgb(74, 94, 128)
                                      : Color.rgb(203, 216, 230));
        panel.setBackground(bgd);
        panel.setTag("drive_panel");
        storageBox.addView(panel, matchWrap(10));

        boolean logged = DriveStorage.loggedIn(this);
        panel.addView(text(logged
                ? "Conta: " + (DriveStorage.accountEmail(this).isEmpty()
                        ? "Google conectada"
                        : DriveStorage.accountEmail(this))
                : "Nenhuma conta Google conectada ainda.",
                14, fg(), true));
        panel.addView(text("Cada segmento de 1 minuto entra numa fila "
                + "e sobe pra pasta NV-CAT do seu Drive. Sem internet, "
                + "a fila espera e retoma sozinha quando voltar.",
                13, muted(), false), matchWrap(6));

        if (!logged) {
            Button login = oneLine(pillButton("Entrar com Google",
                    Color.BLACK, Color.WHITE), 15);
            login.setTag("drive_login");
            login.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    Intent i = DriveStorage.loginIntent(MainActivity.this);
                    if (i == null) {
                        toast("Não consegui preparar o login Google. "
                                + "Veja o Diagnóstico.");
                        DiagLog.log("Drive: login nao preparado "
                                + "(PKCE falhou).");
                        return;
                    }
                    try { startActivity(i); }
                    catch (Exception e) {
                        toast("Não consegui abrir o navegador do login.");
                    }
                }
            });
            panel.addView(login, matchWrap(12));
        } else {
            // Estado conectado bem visivel (pedido do Christian,
            // 15/12): verde com check + e-mail; toque oferece
            // trocar de conta ou sair (com confirmacao).
            String emailConta = DriveStorage.accountEmail(this);
            Button out = oneLine(pillButton(
                    "\u2713 Google conectado"
                            + (emailConta.isEmpty() ? ""
                                    : " \u00b7 " + emailConta),
                    Color.rgb(46, 125, 50), Color.WHITE), 14);
            out.setTag("drive_logout");
            out.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    String email = DriveStorage.accountEmail(
                            MainActivity.this);
                    new android.app.AlertDialog.Builder(
                            MainActivity.this)
                            .setTitle("Google conectado")
                            .setMessage(email.isEmpty()
                                    ? "Você está conectado ao Google."
                                    : "Conta conectada: " + email)
                            .setPositiveButton("Trocar de conta",
                                    new android.content
                                            .DialogInterface
                                            .OnClickListener() {
                                @Override public void onClick(
                                        android.content
                                                .DialogInterface d,
                                        int w) {
                                    DriveStorage.logout(
                                            MainActivity.this);
                                    Intent i = DriveStorage
                                            .loginIntent(
                                                    MainActivity.this);
                                    if (i == null) {
                                        toast("Não consegui preparar "
                                                + "o login Google.");
                                    } else {
                                        try { startActivity(i); }
                                        catch (Exception e) {
                                            toast("Não consegui abrir "
                                                    + "o navegador do "
                                                    + "login.");
                                        }
                                    }
                                    if (screen == 3) showScreen(3);
                                }
                            })
                            .setNegativeButton("Sair",
                                    new android.content
                                            .DialogInterface
                                            .OnClickListener() {
                                @Override public void onClick(
                                        android.content
                                                .DialogInterface d,
                                        int w) {
                                    DriveStorage.logout(
                                            MainActivity.this);
                                    toast("Conta Google desconectada. "
                                            + "A fila continua guardada "
                                            + "e retoma no próximo "
                                            + "login.");
                                    if (screen == 3) showScreen(3);
                                }
                            })
                            .setNeutralButton("Cancelar", null)
                            .show();
                }
            });
            panel.addView(out, matchWrap(12));
        }

        panel.addView(text("Quanto da nuvem usar (teto)", 14, fg(), true),
                matchWrap(14));
        panel.addView(text("Margem de segurança de "
                + DriveStorage.SAFETY_MARGIN_GB + " GB: com teto de "
                + DriveStorage.capGb(this) + " GB, as gravações usam "
                + "no máximo " + DriveStorage.effectiveCapGb(this)
                + " GB. Passou disso, os segmentos mais antigos são "
                + "apagados do Drive um a um.", 13, muted(), false),
                matchWrap(4));
        int cap = DriveStorage.capGb(this);
        android.widget.HorizontalScrollView capScroll =
                new android.widget.HorizontalScrollView(this);
        capScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setPadding(0, dp(10), 0, dp(2));
        capScroll.addView(chips);
        panel.addView(capScroll, matchWrap(2));
        for (int i = 0; i < DriveStorage.CAP_CHOICES_GB.length; i++) {
            final int gb = DriveStorage.CAP_CHOICES_GB[i];
            Button chip = oneLine(pillButton(
                    gb >= 1000 ? (gb / 1000) + " TB" : gb + " GB",
                    cap == gb ? Color.BLACK : neutralSurface(),
                    cap == gb ? Color.WHITE : fg()), 13);
            chip.setPadding(dp(16), dp(8), dp(16), dp(8));
            chip.setTag("drive_cap_" + gb);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    DriveStorage.setCapGb(MainActivity.this, gb);
                    toast("Teto do Drive: " + gb + " GB (usa até "
                            + DriveStorage.effectiveCapGb(
                                    MainActivity.this) + " GB).");
                    if (screen == 3) showScreen(3);
                }
            });
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) cp.leftMargin = dp(6);
            chips.addView(chip, cp);
        }
        final EditText capField = field(panel,
                "Ou outro valor em GB (1 a 1000)",
                String.valueOf(cap), false);
        capField.setInputType(InputType.TYPE_CLASS_NUMBER);
        capField.setTag("drive_cap_custom");
        Button capApply = oneLine(pillButton("Usar este teto",
                neutralSurface(), fg()), 14);
        capApply.setTag("drive_cap_apply");
        capApply.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    int gb = Integer.parseInt(
                            capField.getText().toString().trim());
                    if (gb < 1 || gb > DriveStorage.CAP_MAX_GB) {
                        toast("Digite um valor de 1 a 1000 GB.");
                        return;
                    }
                    DriveStorage.setCapGb(MainActivity.this, gb);
                    toast("Teto do Drive: " + gb + " GB (usa até "
                            + DriveStorage.effectiveCapGb(
                                    MainActivity.this) + " GB).");
                    if (screen == 3) showScreen(3);
                } catch (NumberFormatException e) {
                    toast("Digite um valor de 1 a 1000 GB.");
                }
            }
        });
        panel.addView(capApply, matchWrap(2));

        Button wifi = oneLine(pillButton(
                "Só no Wi-Fi: " + (DriveStorage.wifiOnly(this)
                        ? "ligado" : "desligado"),
                neutralSurface(), fg()), 14);
        wifi.setTag("drive_wifi_only");
        wifi.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                DriveStorage.setWifiOnly(MainActivity.this,
                        !DriveStorage.wifiOnly(MainActivity.this));
                if (screen == 3) showScreen(3);
            }
        });
        panel.addView(wifi, matchWrap(12));

        Button backup = oneLine(pillButton(
                "Backup pra nuvem em outro armazenamento: "
                        + (DriveStorage.backupEnabled(this)
                                ? "ligado" : "desligado"),
                neutralSurface(), fg()), 13);
        backup.setTag("drive_backup");
        backup.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                DriveStorage.setBackupEnabled(MainActivity.this,
                        !DriveStorage.backupEnabled(MainActivity.this));
                if (screen == 3) showScreen(3);
            }
        });
        panel.addView(backup, matchWrap(10));

        int pending = DriveStorage.pendingCount(this);
        String status = "Fila: " + pending + " pendente(s) · "
                + NvrService.formatBytes(
                        DriveStorage.pendingBytes(this))
                + "\nEnviados: " + DriveStorage.uploadedCount(this)
                + " (" + NvrService.formatBytes(
                        DriveStorage.uploadedBytes(this)) + ")";
        int sharePend = DriveStorage.sharePendingCount(this);
        status += "\nCompartilhamento família: "
                + (sharePend == 0 ? "em dia"
                        : sharePend + " permissão(ões) pendente(s) "
                                + "(segmentos novos têm prioridade)");
        String err = DriveStorage.lastError(this);
        if (!err.isEmpty()) status += "\nÚltimo erro: " + err;
        if (!DriveStorage.configured())
            status += "\nLogin Google indisponível nesta versão.";
        panel.addView(text(status, 13, muted(), false), matchWrap(12));

        Button sendNow = oneLine(pillButton("Enviar fila agora",
                neutralSurface(), fg()), 14);
        sendNow.setTag("drive_send_now");
        sendNow.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                DriveStorage.kick(MainActivity.this);
                toast("Fila do Drive acionada.");
            }
        });
        panel.addView(sendNow, matchWrap(10));

        if (logged) {
            Button rebuild = oneLine(pillButton(
                    "Reconstruir índice das gravações",
                    neutralSurface(), fg()), 14);
            rebuild.setTag("drive_rebuild_index");
            rebuild.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(final View v) {
                    v.setEnabled(false);
                    toast("Reconstruindo índice a partir do Drive…");
                    new Thread(new Runnable() {
                        @Override public void run() {
                            String msg;
                            try {
                                msg = DriveStorage
                                        .rebuildIndexFromDrive(
                                                MainActivity.this);
                            } catch (Exception e) {
                                msg = "Não consegui reconstruir: "
                                        + e.getMessage();
                            }
                            final String fim = msg;
                            runOnUiThread(new Runnable() {
                                @Override public void run() {
                                    toast(fim);
                                    if (screen == 3) showScreen(3);
                                }
                            });
                        }
                    }, "nvcat-rebuild-index").start();
                }
            });
            panel.addView(rebuild, matchWrap(10));
            panel.addView(text("Se as gravações antigas sumiram da "
                    + "timeline (ex.: reinstalou o app), isto varre "
                    + "a pasta NV-CAT do Drive e reconstrói o "
                    + "índice e compartilha os segmentos com os "
                    + "convidados da família. Os vídeos não são "
                    + "apagados.",
                    13, muted(), false), matchWrap(4));

            Button reenviar = oneLine(pillButton(
                    "Reenviar cópias locais que faltam no Drive",
                    neutralSurface(), fg()), 14);
            reenviar.setTag("drive_reenviar_locais");
            reenviar.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(final View v) {
                    v.setEnabled(false);
                    toast("Conferindo o que falta no Drive…");
                    new Thread(new Runnable() {
                        @Override public void run() {
                            String msg;
                            try {
                                msg = DriveStorage
                                        .reenviarCopiasLocais(
                                                MainActivity.this);
                            } catch (Exception e) {
                                msg = "Não consegui reenviar: "
                                        + e.getMessage();
                            }
                            final String fim = msg;
                            runOnUiThread(new Runnable() {
                                @Override public void run() {
                                    toast(fim);
                                    if (screen == 3) showScreen(3);
                                }
                            });
                        }
                    }, "nvcat-reenviar-locais").start();
                }
            });
            panel.addView(reenviar, matchWrap(10));
            panel.addView(text("Se gravações sumiram do Drive mas "
                    + "as cópias ainda estão neste aparelho, isto "
                    + "confere o que falta na nuvem e enfileira "
                    + "essas cópias pra subir de novo. O que já "
                    + "está no Drive não sobe duplicado.",
                    13, muted(), false), matchWrap(4));
        }

        // Convites de familia (15/12/2026): um aparelho grava,
        // todos da familia assistem no NV-CAT Viewer.
        panel.addView(text("Convidar família", 15, fg(), true),
                matchWrap(16));
        panel.addView(text("Este aparelho grava; quem você convidar "
                + "assiste pelo NV-CAT Viewer entrando com a conta "
                + "Google dele(a). Convidado só assiste: não grava, "
                + "não apaga, não mexe nas câmeras.",
                13, muted(), false), matchWrap(4));
        if (!logged) {
            panel.addView(text("Entre com Google acima para convidar.",
                    13, muted(), false), matchWrap(8));
        } else {
            final EditText emailFam = field(panel,
                    "E-mail Google do convidado", "", false);
            emailFam.setInputType(
                    android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
            // Contorno preto bem visivel (pedido dele 15/12): o campo
            // claro sumia no cartao.
            GradientDrawable emailBg = rounded(
                    isDark() ? Color.rgb(36, 50, 76)
                            : Color.rgb(240, 246, 252), 16);
            emailBg.setStroke(dp(2), Color.BLACK);
            emailFam.setBackground(emailBg);
            Button invite = oneLine(pillButton("Convidar",
                    Color.BLACK, Color.WHITE), 14);
            invite.setTag("familia_convidar");
            invite.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    final String email = emailFam.getText().toString();
                    toast("Enviando convite...");
                    new Thread(new Runnable() {
                        @Override public void run() {
                            try {
                                final String codigo =
                                        DriveStorage.convidarFamilia(
                                                MainActivity.this, email);
                                runOnUiThread(new Runnable() {
                                    @Override public void run() {
                                        toast("Convite enviado para "
                                                + email.trim());
                                        compartilharCodigoConvite(codigo);
                                        if (screen == 3) showScreen(3);
                                    }
                                });
                            } catch (final Exception e) {
                                runOnUiThread(new Runnable() {
                                    @Override public void run() {
                                        toast("Convite falhou: "
                                                + e.getMessage());
                                    }
                                });
                            }
                        }
                    }, "familia-convidar").start();
                }
            });
            panel.addView(invite, matchWrap(10));
            Button codeBtn = oneLine(pillButton(
                    "Compartilhar código de convite",
                    neutralSurface(), fg()), 14);
            codeBtn.setTag("familia_codigo");
            codeBtn.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    new Thread(new Runnable() {
                        @Override public void run() {
                            try {
                                final String codigo =
                                        DriveStorage.codigoConvite(
                                                MainActivity.this);
                                runOnUiThread(new Runnable() {
                                    @Override public void run() {
                                        compartilharCodigoConvite(codigo);
                                    }
                                });
                            } catch (final Exception e) {
                                runOnUiThread(new Runnable() {
                                    @Override public void run() {
                                        toast("Código falhou: "
                                                + e.getMessage());
                                    }
                                });
                            }
                        }
                    }, "familia-codigo").start();
                }
            });
            panel.addView(codeBtn, matchWrap(10));
            final LinearLayout guestsBox = new LinearLayout(this);
            guestsBox.setOrientation(LinearLayout.VERTICAL);
            panel.addView(guestsBox, matchWrap(10));
            guestsBox.addView(text("Carregando convidados...",
                    13, muted(), false));
            new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        final java.util.List<DriveStorage.Convidado> lista =
                                DriveStorage.listarConvidados(
                                        MainActivity.this);
                        runOnUiThread(new Runnable() {
                            @Override public void run() {
                                guestsBox.removeAllViews();
                                if (lista.isEmpty()) {
                                    guestsBox.addView(text(
                                            "Nenhum convidado ainda.",
                                            13, muted(), false));
                                    return;
                                }
                                guestsBox.addView(text("Convidados",
                                        14, fg(), true));
                                for (final DriveStorage.Convidado c
                                        : lista) {
                                    guestsBox.addView(text(
                                            (c.nome.isEmpty() ? ""
                                                    : c.nome + " · ")
                                            + c.email + " (" + c.papel
                                            + ")", 13, fg(), false),
                                            matchWrap(8));
                                    // Vermelho: acao destrutiva
                                    // (pedido dele 15/12).
                                    Button rev = oneLine(pillButton(
                                            "Revogar " + c.email,
                                            Color.rgb(198, 40, 40),
                                            Color.WHITE), 13);
                                    rev.setOnClickListener(
                                            new View.OnClickListener() {
                                        @Override public void onClick(
                                                View v) {
                                            toast("Revogando...");
                                            new Thread(new Runnable() {
                                                @Override public void run() {
                                                    try {
                                                        DriveStorage
                                                            .revogarConvidado(
                                                                MainActivity
                                                                    .this,
                                                                c.email);
                                                        runOnUiThread(
                                                            new Runnable() {
                                                            @Override
                                                            public void run() {
                                                                toast("Convite"
                                                                    + " revogado: "
                                                                    + c.email);
                                                                if (screen
                                                                    == 3)
                                                                    showScreen(3);
                                                            }
                                                        });
                                                    } catch (final Exception e) {
                                                        runOnUiThread(
                                                            new Runnable() {
                                                            @Override
                                                            public void run() {
                                                                toast("Revogar"
                                                                    + " falhou: "
                                                                    + e.getMessage());
                                                            }
                                                        });
                                                    }
                                                }
                                            }, "familia-revogar").start();
                                        }
                                    });
                                    guestsBox.addView(rev, matchWrap(6));
                                }
                            }
                        });
                    } catch (final Exception e) {
                        runOnUiThread(new Runnable() {
                            @Override public void run() {
                                guestsBox.removeAllViews();
                                guestsBox.addView(text(
                                        "Não consegui listar convidados: "
                                        + e.getMessage(),
                                        13, muted(), false));
                            }
                        });
                    }
                }
            }, "familia-lista").start();
        }
    }

    private void compartilharCodigoConvite(String codigo) {
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_SUBJECT, "Convite NV-CAT Viewer");
        i.putExtra(Intent.EXTRA_TEXT,
                "Você foi convidado para assistir as gravações das "
                + "câmeras da família. Instale o NV-CAT Viewer, "
                + "entre com a sua conta Google (a que recebeu o "
                + "convite por e-mail) e cole este código em "
                + "\"Aceitar convite\":\n\n" + codigo);
        try {
            startActivity(Intent.createChooser(i,
                    "Compartilhar convite NV-CAT"));
        } catch (Exception e) {
            toast("Não consegui abrir o compartilhamento.");
        }
    }

    // v1.12-teste: painel do site local nos Ajustes. Fluxo
    // principal SOB DEMANDA: o site (login Google) pede, o app
    // liga o servidor local por uma janela e desliga sozinho.
    // Interruptor manual fica como override/teste. Responsivo:
    // botoes de largura total, textos quebram sem cortar.

    // "Ao vivo de fora" fase 2 (17/12/2026, desenho do
    // Christian): motor da rede privada embutido neste
    // aparelho, em espera leve com o interruptor ligado. O
    // Viewer pede (de casa ou de fora), a transmissao acorda
    // na hora e desliga sozinha ~5 min sem espectadores.
    // Mesmo design dos outros paineis dos Ajustes; estado
    // honesto atualizado no lugar (sem reconstruir a tela e
    // perder a rolagem) enquanto os Ajustes estao abertos.
    private TextView liveVpnStatusView;
    private LinearLayout liveVpnAuthBox;
    private String liveVpnAuthShown = null;
    private final Runnable liveVpnTick = new Runnable() {
        @Override public void run() {
            if (screen != 3 || liveVpnStatusView == null
                    || !liveVpnStatusView.isAttachedToWindow())
                return;
            refreshLiveVpnPanel();
            handler.postDelayed(this, 2000);
        }
    };

    private void refreshLiveVpnPanel() {
        if (liveVpnStatusView != null)
            liveVpnStatusView.setText(
                    LiveVpn.statusText(MainActivity.this));
        String auth = LiveVpn.enabled(this)
                ? LiveVpn.authUrl() : "";
        if (liveVpnAuthBox == null
                || auth.equals(liveVpnAuthShown)) return;
        liveVpnAuthShown = auth;
        liveVpnAuthBox.removeAllViews();
        if (auth.isEmpty()) return;
        final String url = auth;
        Button authorize = oneLine(pillButton(
                "Autorizar rede privada", softBlue(), fg()), 14);
        authorize.setTag("live_vpn_authorize");
        setBtnIcon(authorize, R.drawable.ic_next, fg());
        authorize.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                openBrowser(url,
                        "Não consegui abrir o navegador para "
                                + "autorizar.");
            }
        });
        liveVpnAuthBox.addView(authorize, matchWrap(12));
        liveVpnAuthBox.addView(text("Abre o navegador para você "
                + "aprovar este aparelho (\"" + LiveVpn.HOSTNAME
                + "\") na sua conta da rede privada. Depois "
                + "volte para cá: o estado muda sozinho.",
                13, muted(), false), matchWrap(8));
    }

    private void openBrowser(String url, String failMsg) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW,
                    Uri.parse(url)));
        } catch (Exception e) {
            toast(failMsg);
        }
    }

    private void buildLivePanel(LinearLayout box) {
        box.addView(text("Ao vivo de fora", 17, fg(), true));
        box.addView(text("Quando você abre a aba Ao vivo no "
                + "NV-CAT Viewer, ele pede a este aparelho, que "
                + "acorda a transmissão na hora e desliga sozinho "
                + "depois de uns 5 minutos sem ninguém assistindo. "
                + "Funciona na mesma Wi-Fi e também de fora de "
                + "casa, por uma rede privada criptografada "
                + "embutida neste aparelho — sem abrir porta no "
                + "roteador. A senha das câmeras nunca sai daqui: "
                + "quem transmite é este aparelho.\n\n"
                + "Com o interruptor ligado, o motor da rede "
                + "privada fica em espera leve o tempo todo, "
                + "pronto para receber o pedido, e isso consome "
                + "um pouco de bateria. A transmissão em si só "
                + "liga quando alguém pede. Desligar o "
                + "interruptor desliga o motor por completo.",
                13, muted(), false), matchWrap(6));
        final boolean supported = LiveVpn.supported();
        final boolean on = supported && LiveVpn.enabled(this);
        Button toggle = oneLine(pillButton(
                "Ao vivo de fora: " + (on ? "ligado" : "desligado"),
                on ? Color.BLACK : neutralSurface(),
                on ? Color.WHITE : fg()), 14);
        toggle.setTag("live_vpn_toggle");
        setBtnIcon(toggle, R.drawable.ic_nav_live,
                on ? Color.WHITE : fg());
        toggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!LiveVpn.supported()) {
                    toast("Requer Android 8 ou mais novo neste "
                            + "aparelho para ver de fora de casa.");
                    return;
                }
                boolean turnOn = !LiveVpn.enabled(
                        MainActivity.this);
                LiveVpn.setEnabled(MainActivity.this, turnOn);
                toast(turnOn
                        ? "Ao vivo de fora ligado: ligando a "
                                + "rede privada..."
                        : "Ao vivo de fora desligado: motor da "
                                + "rede privada parado.");
                if (screen == 3) showScreen(3);
            }
        });
        box.addView(toggle, matchWrap(12));
        liveVpnStatusView = text(LiveVpn.statusText(this),
                14, fg(), false);
        box.addView(liveVpnStatusView, matchWrap(10));
        liveVpnAuthBox = new LinearLayout(this);
        liveVpnAuthBox.setOrientation(LinearLayout.VERTICAL);
        liveVpnAuthShown = null;
        box.addView(liveVpnAuthBox);
        refreshLiveVpnPanel();
        handler.removeCallbacks(liveVpnTick);
        handler.postDelayed(liveVpnTick, 2000);
        if (!supported) return;
        String ip = LocalSiteServer.ip(this);
        if (ip != null && !ip.isEmpty()) {
            TextView addr = text("Endereço na rede de casa: http://"
                    + ip + ":" + LiveServer.PORT, 13, muted(), false);
            addr.setTypeface(Typeface.MONOSPACE);
            addr.setTextIsSelectable(true);
            box.addView(addr, matchWrap(10));
        }
        box.addView(text("Compartilhar com a família", 15, fg(), true),
                matchWrap(16));
        box.addView(text("Para alguém da família assistir de fora "
                + "de casa, compartilhe só este aparelho com essa "
                + "pessoa (não a sua rede inteira):\n"
                + "1. Toque no botão abaixo e entre com a mesma "
                + "conta que autorizou este aparelho.\n"
                + "2. Ache o aparelho \"" + LiveVpn.HOSTNAME
                + "\" na lista.\n"
                + "3. Abra as opções dele e escolha compartilhar "
                + "(Share).\n"
                + "4. Digite o e-mail Google do convidado e "
                + "confirme. Ele aceita o convite e entra no "
                + "NV-CAT Viewer com a conta dele.\n"
                + "Para revogar, volte ao mesmo painel e remova "
                + "o compartilhamento desse aparelho.",
                13, muted(), false), matchWrap(6));
        Button share = oneLine(pillButton(
                "Compartilhar com a família",
                neutralSurface(), fg()), 14);
        share.setTag("live_vpn_share");
        setBtnIcon(share, R.drawable.ic_nav_live_selected, fg());
        share.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                openBrowser(
                        "https://login.tailscale.com/admin/machines",
                        "Não consegui abrir o painel da rede "
                                + "privada.");
            }
        });
        box.addView(share, matchWrap(12));
    }

    private void buildLocalSitePanel(LinearLayout box) {
        box.addView(text("Site local", 17, fg(), true));
        box.addView(text("Assista as gravações guardadas neste "
                + "aparelho pelo navegador, com a linha do tempo. "
                + "Só gravações locais: nada da nuvem entra aqui.\n\n"
                + "Ele fica desligado e liga sozinho quando você "
                + "pedir pelo site (entrado com sua conta Google): "
                + "o site avisa pelo seu Drive, este aparelho abre "
                + "o endereço da rede de casa por uma janela e "
                + "desliga sozinho depois de 30 minutos sem uso "
                + "(no máximo 2 horas por pedido).",
                13, muted(), false), matchWrap(6));

        final boolean remoteOn = LocalSiteServer.remoteEnabled(this);
        final boolean manualOn = LocalSiteServer.enabled(this);
        final boolean hasPass = LocalSiteServer.hasPassword(this);
        final boolean running = LocalSiteServer.running();
        final String mode = LocalSiteServer.mode();
        final String url = LocalSiteServer.localUrl(this);
        final boolean driveOn = DriveStorage.loggedIn(this);

        Button remoteToggle = oneLine(pillButton(
                "Permitir ativação pelo site: "
                        + (remoteOn ? "ligado" : "desligado"),
                remoteOn ? Color.BLACK : neutralSurface(),
                remoteOn ? Color.WHITE : fg()), 14);
        remoteToggle.setTag("local_site_remote_toggle");
        remoteToggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean turnOn = !LocalSiteServer.remoteEnabled(
                        MainActivity.this);
                LocalSiteServer.setRemoteEnabled(
                        MainActivity.this, turnOn);
                toast(turnOn
                        ? "Ativação pelo site permitida. Ela só "
                                + "funciona com o Google Drive "
                                + "conectado e a senha definida."
                        : "Ativação pelo site bloqueada. O site "
                                + "não consegue mais ligar o site "
                                + "local.");
                if (screen == 3) showScreen(3);
            }
        });
        box.addView(remoteToggle, matchWrap(12));

        Button manualToggle = oneLine(pillButton(
                "Ligar agora (manual/teste): "
                        + (manualOn ? "ligado" : "desligado"),
                manualOn ? Color.BLACK : neutralSurface(),
                manualOn ? Color.WHITE : fg()), 14);
        manualToggle.setTag("local_site_toggle");
        manualToggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean turnOn = !LocalSiteServer.enabled(
                        MainActivity.this);
                LocalSiteServer.setEnabled(MainActivity.this, turnOn);
                if (turnOn && !LocalSiteServer.hasPassword(
                        MainActivity.this))
                    toast("Falta definir a senha abaixo para ele "
                            + "começar a atender.");
                else if (turnOn)
                    toast("Site local ligado na mão: "
                            + LocalSiteServer.localUrl(
                                    MainActivity.this));
                else
                    toast("Site local desligado.");
                if (screen == 3) showScreen(3);
            }
        });
        box.addView(manualToggle, matchWrap(10));

        String status;
        if (running && "remote".equals(mode)) {
            long exp = LocalSiteServer.expiresAtMs();
            String until = exp > 0
                    ? new java.text.SimpleDateFormat("HH:mm",
                            java.util.Locale.US)
                            .format(new java.util.Date(exp))
                    : "";
            status = "Ligado pelo site"
                    + (until.isEmpty() ? "" : " (janela até "
                            + until + ")")
                    + ". Desliga sozinho após 30 minutos sem uso. "
                    + "Abra no navegador do outro aparelho (mesma "
                    + "rede Wi-Fi) e digite a senha:";
        } else if (running) {
            status = url.isEmpty()
                    ? "Ligado na mão e atendendo na porta "
                            + LocalSiteServer.PORT + ", mas não li "
                            + "o IP deste aparelho. Confira o Wi-Fi "
                            + "de casa."
                    : "Ligado na mão e atendendo. Abra este "
                            + "endereço no navegador do outro "
                            + "aparelho (mesma rede Wi-Fi) e digite "
                            + "a senha:";
        } else if (!hasPass) {
            status = "Desligado. Defina uma senha abaixo: sem "
                    + "senha, nem o site nem o botão manual "
                    + "conseguem ligar o site local.";
        } else if (remoteOn && !driveOn) {
            status = "Desligado. Para o site conseguir ligar, "
                    + "conecte o Google Drive em Onde gravar. "
                    + "Ou ligue na mão no botão acima.";
        } else if (remoteOn) {
            status = "Desligado, esperando pedido. Entre no site "
                    + "com sua conta Google e peça o site local: "
                    + "este aparelho liga sozinho em até cerca de "
                    + "1 minuto (ele confere o pedido no Drive "
                    + "periodicamente, para economizar bateria).";
        } else {
            status = "Desligado e ativação pelo site bloqueada. "
                    + "Permita acima ou ligue na mão para testar.";
        }
        if (!running && !LocalSiteServer.lastError().isEmpty()
                && (manualOn || remoteOn))
            status += " " + LocalSiteServer.lastError();
        box.addView(text(status, 13, muted(), false), matchWrap(10));
        if (running && hasPass && !url.isEmpty()) {
            TextView urlView = text(url, 16, fg(), true);
            urlView.setTypeface(Typeface.MONOSPACE);
            urlView.setTextIsSelectable(true);
            box.addView(urlView, matchWrap(6));
            Button copy = oneLine(pillButton("Copiar endereço",
                    neutralSurface(), fg()), 14);
            copy.setTag("local_site_copy_url");
            copy.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    try {
                        ClipboardManager cm = (ClipboardManager)
                                getSystemService(
                                        Context.CLIPBOARD_SERVICE);
                        cm.setPrimaryClip(ClipData.newPlainText(
                                "NV-CAT site local", url));
                        toast("Endereço copiado: " + url);
                    } catch (Exception e) {
                        toast("Não consegui copiar o endereço.");
                    }
                }
            });
            box.addView(copy, matchWrap(10));
        }

        final EditText passField = field(box,
                hasPass ? "Nova senha do site local"
                        : "Senha do site local",
                "", true);
        passField.setTag("local_site_password");
        Button save = oneLine(pillButton(
                hasPass ? "Trocar senha do site local"
                        : "Salvar senha do site local",
                Color.BLACK, Color.WHITE), 15);
        save.setTag("local_site_save_password");
        save.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String pw = passField.getText().toString();
                if (pw.length() < 4) {
                    toast("Senha muito curta: use pelo menos "
                            + "4 caracteres (o ideal é uma senha "
                            + "que só a casa conheça).");
                    return;
                }
                LocalSiteServer.setPassword(MainActivity.this, pw);
                passField.setText("");
                if (LocalSiteServer.running())
                    toast("Senha salva. Site local atendendo em "
                            + LocalSiteServer.localUrl(
                                    MainActivity.this));
                else if (LocalSiteServer.remoteEnabled(
                        MainActivity.this))
                    toast("Senha salva. Agora o site (login "
                            + "Google) já consegue ligar o site "
                            + "local quando você pedir.");
                else
                    toast("Senha salva. Permita a ativação pelo "
                            + "site ou ligue na mão para atender.");
                if (screen == 3) showScreen(3);
            }
        });
        box.addView(save, matchWrap(4));
        box.addView(text("A senha fica guardada só como código "
                + "embaralhado (hash) neste aparelho e continua "
                + "sendo pedida no navegador, mesmo quando quem "
                + "ligou foi o site. Trocar a senha encerra quem "
                + "estava assistindo. O pedido do site e o aviso "
                + "de onde o site local está passam pela pasta "
                + "NV-CAT do seu Google Drive; o vídeo em si só "
                + "anda na rede de casa.",
                12, muted(), false), matchWrap(10));
    }

    // ---------- Diagnostico / autoteste v0.5 ----------
    private void buildDiagnostics(LinearLayout content) {
        header(content, "Diagnóstico", "Autoteste, sondas e registro para enviar");
        addProtocolCard(content);
        LinearLayout box = cardBox(card());
        content.addView(box, matchWrap(16));
        final TextView out = text("Toque em Autoteste para ver o resultado aqui. "
                + "O registro completo fica nas opcoes abaixo.", 14, fg(), false);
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
        setBtnIcon(probe, R.drawable.ic_search, fg());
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
        // Igual ao Viewer (pedido 15/12): o registro em si nao
        // aparece na tela; so as opcoes do que fazer com ele.
        logBox.addView(text("O registro fica guardado no aparelho. "
                + "Copie ou compartilhe quando precisar enviar "
                + "para analise.", 12, muted(), false), matchWrap(8));
        Button copy = oneLine(pillButton("Copiar registro", Color.BLACK, Color.WHITE), 14);
        setBtnIcon(copy, R.drawable.ic_copy, Color.WHITE);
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
        Button share = oneLine(pillButton("Compartilhar registro (.txt)", softBlue(), fg()), 14);
        share.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                // Arquivo .txt: o registro inteiro como texto no
                // EXTRA_TEXT estoura o limite do Android e nada abre.
                try {
                    String all = DiagLog.all();
                    for (int ch : configuredChannels())
                        all += "\n--- canal " + (ch + 1) + " ---\n" + CamRecorder.log(ch);
                    java.io.File dir = new java.io.File(getCacheDir(), "logs");
                    if (!dir.exists()) dir.mkdirs();
                    String nome = "NV-CAT-registro-"
                            + new java.text.SimpleDateFormat("yyyyMMdd-HHmmss",
                                    java.util.Locale.US).format(new java.util.Date())
                            + ".txt";
                    java.io.File f = new java.io.File(dir, nome);
                    byte[] bytes = all.getBytes("UTF-8");
                    java.io.FileOutputStream fos = new java.io.FileOutputStream(f);
                    fos.write(bytes);
                    fos.close();
                    String copia = PublicStorage.salvarRegistro(
                            MainActivity.this, nome, bytes);
                    if (!copia.isEmpty())
                        toast("Registro salvo em " + copia);
                    Uri uri = Uri.parse("content://com.christian.nvcat.updatefiles/" + nome);
                    Intent i = new Intent(Intent.ACTION_SEND);
                    i.setType("text/plain");
                    i.putExtra(Intent.EXTRA_STREAM, uri);
                    i.putExtra(Intent.EXTRA_SUBJECT, "Registro NV-CAT");
                    // v1.18: SEM EXTRA_TEXT. Com texto junto, alguns
                    // alvos (campo 14/12 17:23) pegam so o texto e
                    // descartam o anexo .txt.
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    // v1.17: sem ClipData a permissao de leitura nao
                    // propaga p/ o app destino em varios Androids e
                    // o anexo chega inacessivel.
                    i.setClipData(ClipData.newRawUri("Registro NV-CAT", uri));
                    startActivity(Intent.createChooser(i, "Compartilhar registro NV-CAT"));
                } catch (Exception e) {
                    toast("Nao foi possivel compartilhar o registro: " + e.getMessage());
                }
            }
        });
        logBox.addView(share, matchWrap(10));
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

    private boolean storageProbeRunning = false;

    private void chooseStorage(final String mode, final NvrService.Volume volume) {
        // v0.84: um teste por vez; toques repetidos nao empilham
        // toasts nem repetem o teste em loop.
        if (storageProbeRunning) return;
        storageProbeRunning = true;
        // Teste de escrita fora da thread da tela (volume USB pode demorar).
        toast("Testando o armazenamento…");
        new Thread(new Runnable() {
            @Override public void run() {
                // v0.84: publico testa com temporario unico (LEIA-ME
                // existente de outro pacote nao reprova mais);
                // "Todos" aceita qualquer destino gravavel.
                final boolean ok;
                if (NvrService.MODE_PUBLIC.equals(mode)) {
                    ok = PublicStorage.probeWritablePublic(MainActivity.this);
                    if (ok) PublicStorage.ensureReadme(MainActivity.this);
                } else if (NvrService.MODE_ALL.equals(mode)) {
                    boolean any = volume != null
                            && NvrService.probeWritable(volume);
                    if (!any) {
                        for (NvrService.Volume v :
                                NvrService.storageVolumes(MainActivity.this)) {
                            if (NvrService.probeWritable(v)) { any = true; break; }
                        }
                    }
                    ok = any || PublicStorage.probeWritablePublic(
                            MainActivity.this);
                } else {
                    ok = volume != null && NvrService.probeWritable(volume);
                }
                DiagLog.log("Armazenamento: escolha " + mode
                        + " teste=" + (ok ? "OK" : "FALHOU"));
                handler.post(new Runnable() {
                    @Override public void run() {
                        storageProbeRunning = false;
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
