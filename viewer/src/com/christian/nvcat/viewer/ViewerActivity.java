package com.christian.nvcat.viewer;

import android.app.Activity;
import android.app.Dialog;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.ThumbnailUtils;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.Window;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// NV-CAT Viewer v0.1 (prototipo, 15/12/2026): so assistir
// gravacoes -- mesmo sistema do site companheiro (login Google,
// presence.json/index.json do Drive, timeline, reproducao com
// avanco automatico, ativar site local) + foto da gravacao,
// trecho e galeria reaproveitados do NV-CAT. SEM ao vivo e SEM
// gravar cameras. Modo "neste aparelho" le os segmentos que o
// NV-CAT ja publicou em Download/Gravacoes NV-CAT (util enquanto
// o cliente OAuth do pacote viewer nao existe).
public class ViewerActivity extends Activity {

    // Paleta claro/escuro (tema dos Ajustes, 15/12): campos
    // recalculados por aplicarPaleta() antes de montar a
    // tela, nos mesmos valores do NV-CAT gravador.
    private int BG = Color.rgb(217, 230, 242);
    private int CARD = Color.WHITE;
    private int INK = Color.rgb(23, 32, 48);
    private int MUTED = Color.rgb(96, 112, 134);
    private int SOFT_BLUE = Color.rgb(187, 213, 238);
    private int SOFT_PEACH = Color.rgb(252, 222, 190);
    private int SOFT_GREEN = Color.rgb(200, 230, 205);
    private int CHIP_BG = Color.rgb(219, 229, 240);
    private static final int BLUE = Color.rgb(37, 99, 235);

    // Tema: 0 sistema, 1 claro, 2 escuro (padrao sistema,
    // como no seletor da referencia dos Ajustes).
    private boolean isDark() {
        int mode = prefs().getInt("theme", 0);
        if (mode == 1) return false;
        if (mode == 2) return true;
        return (getResources().getConfiguration().uiMode
                & android.content.res.Configuration
                        .UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration
                        .UI_MODE_NIGHT_YES;
    }

    private void aplicarPaleta() {
        boolean dark = isDark();
        BG = dark ? Color.rgb(13, 20, 36)
                : Color.rgb(217, 230, 242);
        CARD = dark ? Color.rgb(27, 39, 64) : Color.WHITE;
        CARD_BG = dark ? Color.rgb(24, 35, 58)
                : Color.rgb(244, 247, 250);
        INK = dark ? Color.WHITE : Color.rgb(23, 32, 48);
        MUTED = dark ? Color.rgb(168, 186, 208)
                : Color.rgb(96, 112, 134);
        SOFT_BLUE = dark ? Color.rgb(52, 84, 128)
                : Color.rgb(187, 213, 238);
        SOFT_PEACH = dark ? Color.rgb(112, 84, 58)
                : Color.rgb(252, 222, 190);
        SOFT_GREEN = dark ? Color.rgb(46, 96, 74)
                : Color.rgb(200, 230, 205);
        CHIP_BG = dark ? Color.rgb(42, 58, 86)
                : Color.rgb(219, 229, 240);
    }
    // Paleta do painel PTZ do NV-CAT (referencia do Christian,
    // 15/12/2026): cartao cinza, azul principal, pilulas claras.
    // Azul e pilula clara sao os mesmos valores do MainActivity
    // original (ptzPad/fotoGirarRow); cinza amostrado da imagem.
    private static final int PTZ_GRAY = Color.rgb(112, 113, 117);
    private static final int PTZ_BLUE = Color.rgb(106, 154, 205);
    private static final int PTZ_LIGHT = Color.rgb(232, 236, 242);
    // Texto/icone sobre pilula clara: sempre escuro, mesmo
    // no tema escuro (INK vira branco e sumia no claro).
    private static final int PTZ_INK = Color.rgb(23, 32, 48);

    private final Handler ui = new Handler(Looper.getMainLooper());

    // Atualizacao via GitHub Releases (logo clicavel + 1x/dia),
    // igual ao NV-CAT original. O Viewer procura na release
    // mais recente do repo thianmatos/NV-CAT o asset
    // NV-CAT.Viewer.vX.Y.apk e compara com a propria versao
    // (a versao do Viewer e independente da tag da release).
    private boolean updateChecking = false;
    private String pendingUpdateName = "";
    private java.io.File pendingUpdateFile;
    private String pendingUpdateUrl = "";
    private boolean aguardandoPermissaoInstalar = false;
    // Aviso de atualizacao dentro do app (pedido do Christian,
    // 15/12): faixa visivel abaixo do cabecalho ao abrir, sem
    // precisar tocar no logo. A verificacao de rede continua
    // no maximo 1x/dia; o aviso usa o resultado guardado.
    private final java.util.List<Button> loginButtons =
            new java.util.ArrayList<Button>();
    private boolean buscandoEmail = false;
    private LinearLayout updateBanner;
    private TextView updateBannerText;
    private boolean updateBannerDismissed = false;
    private boolean updateDialogShownSession = false;
    private boolean updateDialogShowing = false;

    private SharedPreferences prefs() {
        return getSharedPreferences("nvcat_viewer", MODE_PRIVATE);
    }
    private String appVersion() {
        try { return getPackageManager()
                .getPackageInfo(getPackageName(), 0).versionName; }
        catch (Exception e) { return "0.9"; }
    }
    private LinearLayout.LayoutParams matchWrap(int topMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topMarginDp);
        return lp;
    }
    private TextView status, clockLabel, presenceLabel;
    // Home em cards (referencia do Christian, 15/12): campos
    // vivos atualizados por atualizarHome() a cada carga.
    private View homeStatusDot;
    private TextView homeStatusText, homeStatusSub;
    private TextView homeUltimasSub, homeArmazenamentoLabel;
    private Button homeVerUltBtn;
    private LinearLayout homeUltRow, homeUltSyncBox;
    private TextView homeUltSyncLabel;
    // Estado da sincronizacao p/ o botao "Ver gravacoes"
    // da Home (pedido do Christian, 15/12): 0 sincronizando
    // (vermelho, travado), 1 sincronizado (verde, transitorio),
    // 2 pronto (azul, clicavel), 3 falha (vermelho, travado).
    // Nasce sincronizando: a primeira carga ainda nao acabou.
    private int estadoSyncHome = 0;
    private int syncGeracao;
    // Atualizacao automatica das gravacoes a cada 1 minuto
    // (pedido do Christian, 15/12), silenciosa: nao mexe na
    // reproducao, no playhead, no zoom/janela da timeline
    // nem no botao da Home ja sincronizado. So em primeiro
    // plano; segundo plano para o relogio junto do player.
    private boolean appEmFoco;
    private boolean autoRefreshAgendado;
    private int cargasEmVoo;
    private final Runnable autoRefreshRunnable = new Runnable() {
        @Override public void run() {
            autoRefreshAgendado = false;
            if (isFinishing()) return;
            if (appEmFoco && !splashAtivo)
                atualizarGravacoesAutomatico();
            agendarAutoRefresh();
        }
    };

    private void agendarAutoRefresh() {
        if (autoRefreshAgendado || isFinishing()) return;
        autoRefreshAgendado = true;
        ui.postDelayed(autoRefreshRunnable, 60000);
    }

    private void atualizarGravacoesAutomatico() {
        // Ja tem carga (manual ou automatica) em voo ou a
        // primeira sincronizacao ainda nao acabou: espera
        // o proximo minuto, sem empilhar requisicao.
        if (cargasEmVoo > 0 || estadoSyncHome == 0) return;
        DiagLog.log("Viewer auto-refresh 1min");
        if (ViewerSaf.temPasta(this)) carregarFamilia(true);
        else if (ViewerDrive.loggedIn(this)) carregarNuvem(true);
        else carregarLocal(true);
    }
    private TextView homeSiteLocalText;
    private Button homeSiteLocalBtn;
    private LinearLayout homeResumoBox;
    private LinearLayout homeInviteBox;
    private ImageView homeInviteIcon;
    private TextView homeInviteTitle, homeInviteSub;
    private final java.util.List<Button> inviteButtons =
            new java.util.ArrayList<Button>();
    private LinearLayout homeFamiliaBox;
    private ImageView homeFamiliaIcon;
    private TextView homeFamiliaTitle, homeFamiliaSub;
    private final java.util.List<Button> familiaButtons =
            new java.util.ArrayList<Button>();
    private LinearLayout channelRow, root;
    private TimelineView timeline;
    private TextureView texture;
    private TextView videoPlaceholder;
    private boolean aguardandoPlay = true;
    // Reproduzir apertado, imagem ainda nao pronta:
    // tela preta com "..." ate o primeiro quadro
    // (botao ja em Pausar), ai revela (pedido 15/12).
    private boolean carregandoImagem;
    private Surface surface;
    private SegmentPlayer player;
    private Button playBtn, clipBtn;

    private final List<ViewerDrive.Segmento> segmentos =
            new ArrayList<ViewerDrive.Segmento>();
    private final List<ViewerDrive.Canal> canais =
            new ArrayList<ViewerDrive.Canal>();
    private int canalAtual = 1;
    private long diaAtualMs; // inicio do dia (fuso do aparelho)
    private ViewerDrive.Segmento atual;
    private long playheadMs;
    private float velocidade = 1f;
    private boolean tocando;
    private long trechoInicioMs = -1;
    private int carregandoSeq;
    private boolean modoNuvem;

    // Pre-carregamento do proximo segmento: faltando <=25s de
    // relogio p/ o segmento atual acabar (acompanharPlayhead),
    // baixa/copia o proximo do mesmo canal p/ o cache numa
    // thread so de arquivo -- SEM segundo decoder e sem tocar
    // no SegmentPlayer. Uma tentativa por (atual -> proximo):
    // preloadDe/preloadAlvo guardam o par ja tentado (em
    // andamento, pronto ou falhou) e o tick de 500ms nao
    // redispara. Troca de canal/dia, seek longe e recarregar
    // as gravacoes invalidam (geracao++); o arquivo que ja
    // estiver no cache fica (conteudo imutavel por
    // canal+inicio, baixar/copiar reusa com checagem de
    // bytes). reproduzir() reaproveita preloadArquivo ou
    // entra na mesma busca em voo (buscasEmVoo), nunca baixa
    // o mesmo segmento duas vezes ao mesmo tempo.
    private static final long PRELOAD_RESTANTE_MS = 25000L;
    private final Object arquivoLock = new Object();
    private final java.util.Map<String, BuscaArquivo>
            buscasEmVoo = new java.util.HashMap<String,
                    BuscaArquivo>();
    private ViewerDrive.Segmento preloadDe;
    private ViewerDrive.Segmento preloadAlvo;
    private File preloadArquivo;
    private boolean preloadFalhou;
    private int preloadGeracao;

    private static class BuscaArquivo {
        File arquivo;
        Exception erro;
        boolean concluida;
    }

    // v0.4: tela cheia da reproducao (pedido do Christian no
    // tablet, 15/12): paisagem imersiva, painel flutuante em
    // pilula preta estilo barra de abas (Foto, Gravar/Salvar
    // trecho, Play/Pause, Minimizar). Entrar/sair reconstroi a
    // tela como no NV-CAT original, salvando segmento, posicao
    // e pausa para retomar exatamente onde estava.
    private boolean telaCheia;
    private int orientacaoAntes =
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
    private boolean rebuildPendente;
    private ViewerDrive.Segmento retomarSeg;
    private long retomarOffsetMs;
    private boolean retomarPausado;
    private boolean pausarAoIniciar;
    private LinearLayout fsPanel;
    private TextView fsStatusBox;
    private TextView fsClockBox;
    // v0.7: painel NAO some sozinho (pedido do Christian).
    // So o toque no video, fora do painel, alterna
    // mostrar/esconder.
    private void esconderPainelFs() {
        if (fsPanel != null) fsPanel.setVisibility(View.GONE);
        if (fsStatusBox != null)
            fsStatusBox.setVisibility(View.GONE);
        if (fsClockBox != null)
            fsClockBox.setVisibility(View.GONE);
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private GradientDrawable round(int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        return t;
    }

    private Button pill(String label, int bg, int fg) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(14);
        b.setTextColor(fg);
        b.setAllCaps(false);
        b.setBackground(round(bg, 24));
        b.setPadding(dp(16), dp(8), dp(16), dp(8));
        b.setMinHeight(dp(44));
        return b;
    }

    // Botao de login com estado (pedido do Christian, 15/12):
    // desconectado = "Entrar com Google" preto; conectado =
    // verde "Google conectado" (+ e-mail), toque oferece
    // trocar de conta ou sair.
    private Button botaoLogin() {
        Button b = pill("Entrar com Google", Color.BLACK, Color.WHITE);
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { loginClick(); }
        });
        loginButtons.add(b);
        pintarLogin(b);
        return b;
    }

    private void pintarLogin(Button b) {
        if (ViewerDrive.loggedIn(this)) {
            String email = ViewerDrive.accountEmail(this);
            b.setText("\u2713 Google conectado"
                    + (email.isEmpty() ? "" : " \u00b7 " + email));
            b.setTextColor(Color.WHITE);
            b.setBackground(round(Color.rgb(46, 125, 50), 24));
        } else {
            b.setText("Entrar com Google");
            b.setTextColor(Color.WHITE);
            b.setBackground(round(Color.BLACK, 24));
        }
    }

    private void refreshLoginButtons() {
        for (Button b : loginButtons) pintarLogin(b);
        // Conta logada antes de guardarmos o e-mail: busca 1x.
        if (ViewerDrive.loggedIn(this)
                && ViewerDrive.accountEmail(this).isEmpty()
                && !buscandoEmail) {
            buscandoEmail = true;
            new Thread(new Runnable() {
                @Override public void run() {
                    ViewerDrive.buscarEmail(ViewerActivity.this);
                    ui.post(new Runnable() {
                        @Override public void run() {
                            buscandoEmail = false;
                            for (Button b : loginButtons)
                                pintarLogin(b);
                        }
                    });
                }
            }, "viewer-email").start();
        }
    }

    // Botao de ferramenta da aba Gravacoes nas cores do
    // painel de tela cheia (paleta PTZ): Foto azul/branco,
    // Trecho claro com icone de gravar vermelho, Salvar
    // trecho azul/branco (pedido do Christian, 15/12).
    private void pintarBotaoFerramenta(Button b, int iconRes,
                                       int tint, int bg, int fg) {
        b.setTextColor(fg);
        b.setBackground(round(bg, 24));
        Drawable icon = getResources().getDrawable(iconRes).mutate();
        icon.setTint(tint);
        icon.setBounds(0, 0, dp(22), dp(22));
        b.setCompoundDrawables(icon, null, null, null);
        b.setCompoundDrawablePadding(dp(8));
    }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private void addSpaced(LinearLayout parent, View v) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(4), dp(4), dp(4), dp(4));
        parent.addView(v, lp);
    }

    private HorizontalScrollView hscroll(View inner) {
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.addView(inner);
        return hs;
    }

    private boolean splashAtivo;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        DiagLog.init(this);
        MemProfile.init(this);
        // Som de fotografia pre-carregado, igual ao gravador:
        // load() e assincrono; criar na hora do clique sai mudo.
        try {
            shutter = new android.media.MediaActionSound();
            shutter.load(
                    android.media.MediaActionSound.SHUTTER_CLICK);
        } catch (Exception ignored) {}
        aplicarPaleta();
        diaAtualMs = inicioDoDia(System.currentTimeMillis());
        playheadMs = System.currentTimeMillis();
        showSplash();
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                if (isFinishing()) return;
                splashAtivo = false;
                iniciarApp();
            }
        }, 2000);
    }

    private void iniciarApp() {
        aplicarPaleta();
        buildUi();
        handleIntent(getIntent());
        refreshStatus();
        if (ViewerSaf.temPasta(this)) carregarFamilia(false);
        else if (ViewerDrive.loggedIn(this)) carregarNuvem(false);
        else carregarLocal(false);
        // Verificacao silenciosa no maximo 1x/dia (aviso
        // automatico de versao nova, como no original).
        ui.postDelayed(new Runnable() {
            @Override public void run() { maybeSilentUpdateCheck(); }
        }, 4500);
    }

    // Splash igual ao gravador / estilo Instagram (pedido do
    // Christian, 15/12): logo gato-camera no centro, nome
    // embaixo dele e "By @thianmatos" no rodape. Fundo e
    // texto acompanham o tema.
    private void showSplash() {
        splashAtivo = true;
        boolean dark = isDark();
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(dark
                ? Color.rgb(10, 15, 26) : Color.rgb(238, 244, 250));
        LinearLayout centro = new LinearLayout(this);
        centro.setOrientation(LinearLayout.VERTICAL);
        centro.setGravity(Gravity.CENTER_HORIZONTAL);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.logo_viewer);
        logo.setAdjustViewBounds(true);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int screenH = getResources().getDisplayMetrics().heightPixels;
        int logoW = Math.min((int) (screenW * 0.46f), dp(190));
        int logoH = Math.round(logoW * 2145f / 1576f);
        int maxH = (int) (screenH * 0.42f);
        if (logoH > maxH) {
            logoH = maxH;
            logoW = Math.round(logoH * 1576f / 2145f);
        }
        centro.addView(logo,
                new LinearLayout.LayoutParams(logoW, logoH));
        TextView nome = text("NV-CAT Viewer", 26, INK, true);
        nome.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams nomeLp =
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
        nomeLp.topMargin = dp(18);
        centro.addView(nome, nomeLp);
        FrameLayout.LayoutParams centroLp =
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
        centroLp.gravity = Gravity.CENTER;
        root.addView(centro, centroLp);
        TextView credits = text("By @thianmatos", 14, MUTED, false);
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        cp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        cp.bottomMargin = dp(48);
        root.addView(credits, cp);
        setContentView(root);
        if (MemProfile.low()) {
            logo.setAlpha(1f); nome.setAlpha(1f);
            credits.setAlpha(1f);
        } else {
            logo.setAlpha(0f);
            logo.setScaleX(0.92f); logo.setScaleY(0.92f);
            logo.animate().alpha(1f).scaleX(1f).scaleY(1f)
                    .setDuration(900).start();
            nome.setAlpha(0f);
            nome.animate().alpha(1f).setStartDelay(300)
                    .setDuration(700).start();
            credits.setAlpha(0f);
            credits.animate().alpha(1f).setStartDelay(450)
                    .setDuration(700).start();
        }
    }

    // Segundo plano (fechar/minimizar/tela desligada/outro
    // app na frente): a reproducao PARA -- gravacoes e
    // trecho da galeria. Voltar nao da play sozinho: nas
    // gravacoes fica o "Clique em Reproduzir" no mesmo
    // horario; na galeria, pausado na mesma posicao.
    @Override protected void onPause() {
        appEmFoco = false;
        ui.removeCallbacks(autoRefreshRunnable);
        autoRefreshAgendado = false;
        pararPlayer();
        pararGaleriaPlayer(true);
        galeriaResumePausado = true;
        super.onPause();
    }

    @Override protected void onResume() {
        super.onResume();
        appEmFoco = true;
        agendarAutoRefresh();
        pendingDownloadedApk();
        refreshUpdateBanner();
        refreshLoginButtons();
        // Voltou da tela de permissao de instalacao com download
        // pronto: abre o instalador.
        if (aguardandoPermissaoInstalar
                && pendingUpdateFile != null && canInstallPackages()
                && !reproduzindoAgora()) {
            aguardandoPermissaoInstalar = false;
            launchUpdateInstaller();
        }
    }

    @Override public void onConfigurationChanged(
            android.content.res.Configuration nova) {
        super.onConfigurationChanged(nova);
        rebuildPendente = false;
        reconstruir();
    }

    // Reconstrói a tela (girar, entrar/sair da tela cheia)
    // mantendo aba, segmentos, canal, dia e -- se estava
    // reproduzindo -- o mesmo segmento na mesma posicao,
    // tocando ou pausado como estava.
    private void reconstruir() {
        if (splashAtivo) return;
        aplicarPaleta();
        long zoom = timeline != null ? timeline.getWindowDur()
                : TimelineMath.ZOOM_LEVELS[2];
        salvarEstadoPlayer();
        pararPlayer();
        pararGaleriaPlayer(true);
        buildUi();
        if (galeriaTelaCheia) adicionarOverlayGaleria();
        if (!telaCheia) {
            renderCanais();
            atualizarBotaoDia();
            aplicarTimeline(zoom);
        }
        atualizarRelogio();
        refreshStatus();
        atualizarBotoesReproducao();
        tentarRetomar();
    }

    private void salvarEstadoPlayer() {
        if (atual == null) return;
        retomarSeg = atual;
        if (player != null) {
            retomarOffsetMs = Math.max(0, player.positionMs());
            retomarPausado = player.isPaused() || !tocando;
        } else {
            retomarOffsetMs = Math.max(0,
                    playheadMs - atual.inicioMs);
            retomarPausado = true;
        }
    }

    private void tentarRetomar() {
        if (retomarSeg == null || surface == null) return;
        ViewerDrive.Segmento seg = retomarSeg;
        long offset = retomarOffsetMs;
        pausarAoIniciar = retomarPausado;
        retomarSeg = null;
        reproduzir(seg, offset);
    }

    @Override public void onBackPressed() {
        if (galeriaTelaCheia) {
            sairGaleriaTelaCheia();
            return;
        }
        if (galeriaSelecionando && abaAtual == 2) {
            sairSelecaoGaleria();
            return;
        }
        if (galeriaItem != null && abaAtual == 2) {
            voltarGaleria();
            return;
        }
        if (telaCheia) {
            sairTelaCheia();
            return;
        }
        super.onBackPressed();
    }

    private boolean isTv() {
        android.app.UiModeManager uiMode = (android.app.UiModeManager)
                getSystemService(UI_MODE_SERVICE);
        return uiMode != null && uiMode.getCurrentModeType()
                == android.content.res.Configuration
                        .UI_MODE_TYPE_TELEVISION;
    }

    private void entrarTelaCheia() {
        if (telaCheia) return;
        telaCheia = true;
        orientacaoAntes = getRequestedOrientation();
        DiagLog.log("Viewer tela cheia ligada");
        if (!isTv())
            setRequestedOrientation(
                    ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
        boolean jaPaisagem = getResources().getConfiguration()
                .orientation == android.content.res.Configuration
                        .ORIENTATION_LANDSCAPE;
        if (jaPaisagem || isTv()) {
            reconstruir();
        } else {
            // Espera girar; se nao gerar onConfigurationChanged,
            // reconstroi mesmo assim.
            rebuildPendente = true;
            ui.postDelayed(new Runnable() {
                @Override public void run() {
                    if (telaCheia && rebuildPendente) {
                        rebuildPendente = false;
                        reconstruir();
                    }
                }
            }, 900);
        }
    }

    private void sairTelaCheia() {
        if (!telaCheia) return;
        telaCheia = false;
        DiagLog.log("Viewer tela cheia desligada");
        if (!isTv()) setRequestedOrientation(orientacaoAntes);
        rebuildPendente = orientacaoAntes
                == ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
        // Volta ja para a aba onde estava; se a rotacao de
        // volta gerar onConfigurationChanged, ele reconstroi
        // de novo mantendo posicao/pausa.
        reconstruir();
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                if (!telaCheia && rebuildPendente) {
                    rebuildPendente = false;
                    reconstruir();
                }
            }
        }, 900);
    }

    private void aplicarImersivo(boolean ligar) {
        View decor = getWindow().getDecorView();
        if (ligar) {
            getWindow().addFlags(android.view.WindowManager
                    .LayoutParams.FLAG_KEEP_SCREEN_ON);
            decor.setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        } else {
            getWindow().clearFlags(android.view.WindowManager
                    .LayoutParams.FLAG_KEEP_SCREEN_ON);
            decor.setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    private void handleIntent(Intent intent) {
        if (intent == null || intent.getData() == null) return;
        final Uri uri = intent.getData();
        if (!ViewerDrive.ehRetornoLogin(uri)) return;
        status.setText("Concluindo login Google...");
        new Thread(new Runnable() {
            @Override public void run() {
                final boolean ok = ViewerDrive.concluirLogin(
                        ViewerActivity.this, uri);
                ui.post(new Runnable() {
                    @Override public void run() {
                        toast(ok ? "Login Google feito."
                                : "Login nao concluido.");
                        // O login termina depois do onResume
                        // (thread): repinta Home/Ajustes agora,
                        // senao fica "Entrar com Google" mesmo
                        // conectado (v0.25, 15/12).
                        refreshLoginButtons();
                        refreshStatus();
                        if (ok) carregarNuvem(false);
                    }
                });
            }
        }, "viewer-login").start();
    }

    // ---------- v0.3: abas igual ao NV-CAT original ----------
    // Home / Gravacoes / Galeria / Ajustes, barra preta em
    // pilula embaixo (mesmo estilo do original). Paginas sao
    // construidas uma vez e alternadas por visibilidade: o
    // player/superficie nao morre ao trocar de aba.
    // Abre na Home (aba 0); Gravações é a aba 1.
    private int abaAtual = 0;
    private LinearLayout[] paginas = new LinearLayout[4];
    private LinearLayout navBar;
    private LinearLayout galeriaBox;
    // Galeria completa igual ao gravador (15/12): toque abre
    // o detalhe DENTRO do app (foto com zoom / trecho com
    // controles proprios), tocar na midia abre tela cheia
    // horizontal. Nada de "Abrir com" externo.
    private List<PublicStorage.GalleryItem> galeriaItens;
    private List<PublicStorage.GalleryItem> galeriaTodos;
    // Filtro da galeria igual ao gravador: 0 tudo, 1 fotos,
    // 2 videos (trechos).
    private int galeriaFiltro;
    private PublicStorage.GalleryItem galeriaItem;
    private boolean galeriaTelaCheia;
    private FrameLayout galeriaOverlay;
    private SegmentPlayer galeriaPlayer;
    private long galeriaResumeMs;
    private boolean galeriaResumePausado;
    private boolean galeriaEnded;
    private int galeriaGen;
    private int orientacaoAntesGaleria =
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
    private boolean galeriaSelecionando;
    private final java.util.Set<String> galeriaSelecionados =
            new java.util.HashSet<String>();
    private final java.util.Map<String, View> galeriaCelulas =
            new java.util.HashMap<String, View>();
    private final java.util.Map<String, TextView> galeriaChecks =
            new java.util.HashMap<String, TextView>();
    private TextView galeriaSelCount;
    private Button galeriaSelDelete;

    private boolean paisagemLarga() {
        android.util.DisplayMetrics dm =
                getResources().getDisplayMetrics();
        int wDp = (int) (dm.widthPixels / dm.density);
        int hDp = (int) (dm.heightPixels / dm.density);
        return wDp >= 720 && wDp > hDp;
    }
    private int larguraDp() {
        android.util.DisplayMetrics dm =
                getResources().getDisplayMetrics();
        return (int) (dm.widthPixels / dm.density);
    }
    private int alturaDp() {
        android.util.DisplayMetrics dm =
                getResources().getDisplayMetrics();
        return (int) (dm.heightPixels / dm.density);
    }

    private void mostrarAba(int aba) {
        abaAtual = aba;
        // Sair da aba Gravacoes para a reproducao (pedido
        // do Christian, 15/12): nao fica tocando escondido
        // atras das outras abas. O horario fica guardado
        // no playhead e o placeholder volta.
        if (aba != 1) pararPlayer();
        DiagLog.log("Viewer nav toque -> aba " + aba);
        for (int i = 0; i < paginas.length; i++)
            if (paginas[i] != null)
                paginas[i].setVisibility(
                        i == aba ? View.VISIBLE : View.GONE);
        pintarNav();
        // Na Home o estado mora na pilula do topo dos cards;
        // as linhas soltas so aparecem nas outras abas.
        if (status != null) status.setVisibility(
                aba == 0 ? View.GONE : View.VISIBLE);
        if (presenceLabel != null) presenceLabel.setVisibility(
                aba == 0 ? View.GONE : View.VISIBLE);
        if (aba != 2) {
            pararGaleriaPlayer(true);
            // Voltar pra Galeria nao retoma sozinho.
            galeriaResumePausado = true;
        }
        if (aba == 0) atualizarHome();
        if (aba == 2) abrirGaleria();
        if (aba == 3) atualizarAjustes();
    }

    private void pintarNav() {
        if (navBar == null) return;
        String[] labels = {"Home", "Gravações", "Galeria", "Ajustes"};
        // Galeria na barra: icone de linha no mesmo estilo
        // dos demais (o ic_galeria colorido fica so dentro
        // da galeria) -- pedido do Christian, 15/12.
        int[] icons = {R.drawable.ic_nav_home,
                R.drawable.ic_nav_recordings,
                R.drawable.ic_nav_gallery,
                R.drawable.ic_nav_settings};
        int[] iconsSel = {R.drawable.ic_nav_home_selected,
                R.drawable.ic_nav_recordings_selected,
                R.drawable.ic_nav_gallery_selected,
                R.drawable.ic_nav_settings_selected};
        navBar.removeAllViews();
        for (int i = 0; i < labels.length; i++) {
            final int alvo = i;
            boolean sel = i == abaAtual;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setFocusable(true);
            item.setClickable(true);
            item.setContentDescription(labels[i]
                    + (sel ? ", selecionado" : ""));
            item.setPadding(dp(2), dp(4), dp(2), dp(2));
            item.setBackground(round(sel
                    ? Color.rgb(28, 42, 62) : Color.TRANSPARENT, 22));
            ImageView icon = new ImageView(this);
            icon.setImageResource(sel ? iconsSel[i] : icons[i]);
            icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            item.addView(icon, new LinearLayout.LayoutParams(
                    dp(25), dp(25)));
            TextView label = text(labels[i], 11,
                    sel ? Color.WHITE : Color.rgb(154, 163, 173), sel);
            label.setSingleLine(true);
            label.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            llp.topMargin = dp(2);
            item.addView(label, llp);
            item.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    mostrarAba(alvo);
                }
            });
            navBar.addView(item, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        }
    }

    private LinearLayout pagina() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        return p;
    }

    private void buildUi() {
        loginButtons.clear();
        inviteButtons.clear();
        familiaButtons.clear();
        if (telaCheia) {
            buildTelaCheia();
            return;
        }
        aplicarImersivo(false);
        updateBanner = null;
        updateBannerText = null;
        fsPanel = null;
        fsStatusBox = null;
        fsClockBox = null;
        FrameLayout shell = new FrameLayout(this);
        shell.setBackgroundColor(BG);
        ScrollView scroll = new ScrollView(this);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = larguraDp() >= 720 ? 24 : 16;
        root.setPadding(dp(pad), dp(16), dp(pad), dp(110));
        scroll.addView(root);
        shell.addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        // Cabecalho (sempre visivel, igual ao original)
        LinearLayout head = row();
        ImageView logo = new ImageView(this);
        // Logo gato-camera enviado pelo Christian (15/12),
        // fundo transparente recortado do original.
        logo.setImageResource(R.drawable.logo_viewer);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        logo.setAdjustViewBounds(true);
        // Logo clicavel: verifica atualizacao no GitHub
        // (igual ao NV-CAT original).
        logo.setClickable(true);
        logo.setFocusable(true);
        logo.setFocusableInTouchMode(false);
        logo.setContentDescription("Verificar atualizações");
        logo.setTag("logo_update");
        logo.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onLogoUpdateTap(); }
        });
        head.addView(logo, new LinearLayout.LayoutParams(dp(56), dp(56)));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(12), 0, 0, 0);
        titles.addView(text("NV-CAT Viewer", 24, INK, true));
        titles.addView(text("Assistir gravações · By @thianmatos",
                14, MUTED, false));
        head.addView(titles);
        root.addView(head);
        status = text("", 14, MUTED, false);
        status.setPadding(0, dp(10), 0, dp(4));
        root.addView(status);
        presenceLabel = text("", 13, MUTED, false);
        root.addView(presenceLabel);
        updateBanner = new LinearLayout(this);
        updateBanner.setOrientation(LinearLayout.HORIZONTAL);
        updateBanner.setGravity(Gravity.CENTER_VERTICAL);
        updateBanner.setBackground(round(Color.rgb(250, 238, 222), 18));
        updateBanner.setPadding(dp(16), dp(10), dp(8), dp(10));
        updateBannerText = text("", 15, Color.rgb(55, 48, 38), true);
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
        updateBanner.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onUpdateBannerTap(); }
        });
        LinearLayout.LayoutParams ubLp = matchWrap(10);
        root.addView(updateBanner, ubLp);
        refreshUpdateBanner();

        for (int i = 0; i < paginas.length; i++) {
            paginas[i] = pagina();
            root.addView(paginas[i]);
        }

        buildHome(paginas[0]);
        buildGravacoes(paginas[1]);
        galeriaBox = paginas[2];
        buildAjustes(paginas[3]);

        // Barra de abas: pilula preta flutuante, igual ao original.
        navBar = new LinearLayout(this);
        navBar.setOrientation(LinearLayout.HORIZONTAL);
        navBar.setGravity(Gravity.CENTER);
        navBar.setPadding(dp(14), dp(8), dp(14), dp(8));
        navBar.setBackground(round(Color.BLACK, 999));
        FrameLayout.LayoutParams np = new FrameLayout.LayoutParams(
                larguraDp() >= 720 ? dp(560)
                        : ViewGroup.LayoutParams.MATCH_PARENT, dp(74));
        np.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        np.leftMargin = dp(18); np.rightMargin = dp(18);
        np.bottomMargin = dp(16);
        shell.addView(navBar, np);
        setContentView(shell);
        mostrarAba(abaAtual);
    }

    // ---------- Home em cards (referencia 15/12) ----------
    // Recriada nativa: pilula de status, card principal com
    // Google, botao grande, ultimas gravacoes, conexoes e
    // familia, armazenamento e resumo. Responsivo: colunas
    // viram pilha em tela estreita, texto quebra, nada corta.
    private int CARD_BG = Color.rgb(244, 247, 250);
    private static final int STEEL_BLUE = Color.rgb(53, 94, 140);
    private static final int GREEN_OK = Color.rgb(46, 160, 67);

    private LinearLayout homeCard(LinearLayout page) {
        LinearLayout card = pagina();
        card.setBackground(round(CARD_BG, 24));
        card.setPadding(dp(20), dp(18), dp(20), dp(18));
        LinearLayout.LayoutParams lp = matchWrap(14);
        page.addView(card, lp);
        return card;
    }

    private ImageView homeIcon(int res, int sizeDp) {
        ImageView iv = new ImageView(this);
        iv.setImageResource(res);
        // Icones de linha nascem escuros no vetor: tingir
        // com INK pra nao sumirem nos cards do tema escuro
        // (alerta e play ja tem cor propria).
        if (res != R.drawable.ic_warning
                && res != R.drawable.ic_play_circle)
            iv.setColorFilter(INK);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setLayoutParams(new LinearLayout.LayoutParams(
                dp(sizeDp), dp(sizeDp)));
        return iv;
    }

    private void buildHome(LinearLayout page) {
        int w = larguraDp();
        // Pilula de status sincronizado + sublinha
        LinearLayout pillStatus = row();
        pillStatus.setBackground(round(
                CARD, 999));
        pillStatus.setPadding(dp(14), dp(8), dp(14), dp(8));
        homeStatusDot = new View(this);
        homeStatusDot.setBackground(round(GREEN_OK, 999));
        LinearLayout.LayoutParams dotLp =
                new LinearLayout.LayoutParams(dp(10), dp(10));
        dotLp.rightMargin = dp(8);
        pillStatus.addView(homeStatusDot, dotLp);
        homeStatusText = text("Sincronizando...", 14, INK, true);
        pillStatus.addView(homeStatusText,
                new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        page.addView(pillStatus, matchWrap(12));
        homeStatusSub = text("", 13, MUTED, false);
        homeStatusSub.setPadding(dp(4), dp(6), dp(4), 0);
        page.addView(homeStatusSub);

        // Card principal
        LinearLayout main = homeCard(page);
        main.addView(text("Sua casa, de onde você estiver",
                22, INK, true));
        TextView body = text("Um aparelho grava, a família "
                + "assiste. Entre com Google ou aceite um "
                + "convite para ver as gravações da nuvem, ou "
                + "veja as gravações deste aparelho.",
                15, MUTED, false);
        body.setPadding(0, dp(8), 0, dp(16));
        main.addView(body);
        Button login = botaoLogin();
        login.setTextSize(15);
        login.setMinHeight(dp(56));
        main.addView(login, matchWrap(0));

        // Ultimas gravacoes. Durante a sincronizacao o card
        // mostra SO o indicador centralizado (pedido do
        // Christian, 15/12): sem miniatura, titulo ou botao.
        LinearLayout ult = homeCard(page);
        homeUltSyncBox = new LinearLayout(this);
        homeUltSyncBox.setOrientation(LinearLayout.VERTICAL);
        homeUltSyncBox.setGravity(Gravity.CENTER);
        homeUltSyncBox.setMinimumHeight(dp(118));
        homeUltSyncLabel = text("Sincronizando...", 16,
                Color.WHITE, true);
        homeUltSyncLabel.setGravity(Gravity.CENTER);
        homeUltSyncLabel.setSingleLine(true);
        homeUltSyncLabel.setPadding(dp(28), dp(14),
                dp(28), dp(14));
        homeUltSyncLabel.setBackground(round(
                Color.rgb(198, 40, 40), 999));
        homeUltSyncLabel.setContentDescription(
                "Sincronizando, aguarde");
        homeUltSyncBox.addView(homeUltSyncLabel,
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
        ult.addView(homeUltSyncBox, matchWrap(0));
        LinearLayout ultRow = new LinearLayout(this);
        homeUltRow = ultRow;
        ultRow.setOrientation(w >= 340
                ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        ultRow.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout thumb = new FrameLayout(this);
        thumb.setBackground(round(CHIP_BG, 18));
        ImageView play = homeIcon(R.drawable.ic_play_circle, 52);
        FrameLayout.LayoutParams playLp =
                new FrameLayout.LayoutParams(dp(52), dp(52),
                        Gravity.CENTER);
        thumb.addView(play, playLp);
        LinearLayout.LayoutParams thumbLp =
                new LinearLayout.LayoutParams(
                        w >= 340 ? dp(118)
                                : ViewGroup.LayoutParams.MATCH_PARENT,
                        dp(92));
        if (w >= 340) thumbLp.rightMargin = dp(16);
        else thumbLp.bottomMargin = dp(12);
        ultRow.addView(thumb, thumbLp);
        LinearLayout ultCol = pagina();
        ultCol.addView(text("Últimas Gravações", 18, INK, true));
        homeUltimasSub = text("Carregando...", 14, MUTED, false);
        homeUltimasSub.setPadding(0, dp(4), 0, dp(12));
        ultCol.addView(homeUltimasSub);
        Button verUlt = pill("\u25b6  Ver Gravações",
                STEEL_BLUE, Color.WHITE);
        homeVerUltBtn = verUlt;
        verUlt.setMinHeight(dp(52));
        verUlt.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (estadoSyncHome == 2) mostrarAba(1);
            }
        });
        ultCol.addView(verUlt, matchWrap(0));
        ultRow.addView(ultCol, w >= 340
                ? new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                : matchWrap(0));
        ult.addView(ultRow);

        // Conexoes e familia
        LinearLayout fam = homeCard(page);
        fam.addView(text("Conexões e Família", 17, INK, true));
        LinearLayout famRow = new LinearLayout(this);
        famRow.setOrientation(w >= 600
                ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        LinearLayout invite = homeAcaoFamilia(
                R.drawable.ic_person_add, "Aceitar convite",
                "Colar código do convite");
        homeInviteBox = invite;
        homeInviteIcon = (ImageView) invite.getChildAt(0);
        LinearLayout inviteCol =
                (LinearLayout) invite.getChildAt(1);
        homeInviteTitle = (TextView) inviteCol.getChildAt(0);
        homeInviteSub = (TextView) inviteCol.getChildAt(1);
        invite.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { aceitarConvite(); }
        });
        LinearLayout familia = homeAcaoFamilia(
                R.drawable.ic_folder, "Pasta da família",
                "Escolher pasta da família");
        homeFamiliaBox = familia;
        homeFamiliaIcon = (ImageView) familia.getChildAt(0);
        LinearLayout familiaCol =
                (LinearLayout) familia.getChildAt(1);
        homeFamiliaTitle = (TextView) familiaCol.getChildAt(0);
        homeFamiliaSub = (TextView) familiaCol.getChildAt(1);
        familia.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                escolherPastaFamilia();
            }
        });
        if (w >= 600) {
            LinearLayout.LayoutParams a = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            a.topMargin = dp(14); a.rightMargin = dp(6);
            famRow.addView(invite, a);
            LinearLayout.LayoutParams b = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            b.topMargin = dp(14); b.leftMargin = dp(6);
            famRow.addView(familia, b);
        } else {
            famRow.addView(invite, matchWrap(14));
            famRow.addView(familia, matchWrap(10));
        }
        fam.addView(famRow);

        // Armazenamento e dispositivos
        LinearLayout arm = homeCard(page);
        arm.addView(text("Armazenamento & Dispositivos",
                17, INK, true));
        LinearLayout fonte = row();
        fonte.setBackground(round(CHIP_BG, 18));
        fonte.setPadding(dp(16), dp(14), dp(16), dp(14));
        fonte.setClickable(true);
        fonte.setFocusable(true);
        fonte.addView(homeIcon(R.drawable.ic_phone, 24));
        homeArmazenamentoLabel = text("Neste aparelho",
                16, INK, false);
        homeArmazenamentoLabel.setPadding(dp(12), 0, 0, 0);
        fonte.addView(homeArmazenamentoLabel,
                new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        fonte.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { mostrarAba(1); }
        });
        arm.addView(fonte, matchWrap(14));
        // Linha do site local (presenca real do gravador)
        LinearLayout siteRow = new LinearLayout(this);
        siteRow.setOrientation(w >= 420
                ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        siteRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout siteTxt = row();
        siteTxt.addView(homeIcon(R.drawable.ic_warning, 22));
        homeSiteLocalText = text("", 13, MUTED, false);
        homeSiteLocalText.setPadding(dp(10), 0, dp(10), 0);
        siteTxt.addView(homeSiteLocalText,
                new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        // Vertical (celular): largura total sem peso; peso
        // em coluna estica a altura e empurra o Resumo
        // do Sistema para fora do alcance da rolagem.
        siteRow.addView(siteTxt, w >= 420
                ? new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                : matchWrap(0));
        homeSiteLocalBtn = pill("Ativar site local",
                Color.TRANSPARENT, INK);
        GradientDrawable outline = round(Color.TRANSPARENT, 999);
        outline.setStroke(dp(1), Color.rgb(150, 165, 185));
        homeSiteLocalBtn.setBackground(outline);
        homeSiteLocalBtn.setTextSize(13);
        homeSiteLocalBtn.setOnClickListener(
                new View.OnClickListener() {
            @Override public void onClick(View v) {
                ativarSiteLocal();
            }
        });
        LinearLayout.LayoutParams siteBtnLp =
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
        if (w < 420) siteBtnLp.topMargin = dp(10);
        siteRow.addView(homeSiteLocalBtn, siteBtnLp);
        arm.addView(siteRow, matchWrap(14));

        // Resumo do sistema
        LinearLayout resumo = homeCard(page);
        resumo.addView(text("Resumo do Sistema", 17, INK, true));
        homeResumoBox = row();
        resumo.addView(hscroll(homeResumoBox), matchWrap(12));
        atualizarHome();
    }

    private LinearLayout homeAcaoFamilia(int iconRes, String titulo,
                                         String subtitulo) {
        LinearLayout box = row();
        box.setBackground(round(SOFT_PEACH, 20));
        box.setPadding(dp(14), dp(14), dp(14), dp(14));
        box.setMinimumHeight(dp(76));
        box.setClickable(true);
        box.setFocusable(true);
        box.setContentDescription(titulo);
        box.addView(homeIcon(iconRes, 26));
        LinearLayout col = pagina();
        col.setPadding(dp(12), 0, 0, 0);
        TextView tit = text(titulo, 16, INK, true);
        tit.setMaxLines(2);
        tit.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(tit);
        if (subtitulo != null) {
            TextView sub = text(subtitulo, 13, MUTED, false);
            sub.setMaxLines(2);
            sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
            col.addView(sub);
        }
        box.addView(col, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return box;
    }

    private String fonteAtual() {
        if (ViewerSaf.temPasta(this)
                || ViewerDrive.conviteDetectado(this))
            return "Pasta da família";
        if (modoNuvem) return "Google Drive (nuvem)";
        return "Neste aparelho";
    }

    // Estado do convite: salvo = ja aceito/convidado (verde,
    // nome da casa), nunca como se faltasse aceitar.
    private void pintarConvite() {
        ViewerDrive.Convite cv = ViewerDrive.conviteSalvo(this);
        boolean aceito = cv != null
                || ViewerDrive.conviteDetectado(this);
        String casa = cv != null && !cv.casa.isEmpty() ? cv.casa
                : "Você é convidado";
        if (homeInviteBox != null) {
            homeInviteBox.setBackground(round(aceito
                    ? SOFT_GREEN : SOFT_PEACH, 20));
            homeInviteTitle.setText(aceito
                    ? "\u2713 Convite aceito" : "Aceitar convite");
            homeInviteSub.setText(aceito ? casa
                    : "Colar código do convite");
            homeInviteIcon.setColorFilter(aceito
                    ? (isDark() ? Color.rgb(129, 199, 132)
                            : Color.rgb(46, 125, 50)) : INK);
            homeInviteBox.setContentDescription(aceito
                    ? "Convite aceito: " + casa
                    : "Aceitar convite");
        }
        for (Button b : inviteButtons) {
            b.setText(aceito ? "\u2713 Convite aceito \u00b7 " + casa
                    : "Aceitar convite");
            b.setBackground(round(aceito
                    ? SOFT_GREEN : SOFT_PEACH, 24));
            b.setTextColor(INK);
        }
    }

    // Nome amigavel da pasta escolhida: DISPLAY_NAME real
    // do provedor; nunca ID cru/encodado na tela.
    private String nomePastaAmigavel() {
        try {
            android.net.Uri tree = ViewerSaf.pastaSalva(this);
            if (tree == null) return "NV-CAT";
            String docId = android.provider.DocumentsContract
                    .getTreeDocumentId(tree);
            android.net.Uri doc = android.provider.DocumentsContract
                    .buildDocumentUriUsingTree(tree, docId);
            android.database.Cursor c = getContentResolver().query(
                    doc, new String[]{android.provider
                    .DocumentsContract.Document.COLUMN_DISPLAY_NAME},
                    null, null, null);
            if (c != null) {
                try {
                    if (c.moveToFirst() && !c.isNull(0)) {
                        String n = c.getString(0);
                        if (n != null) {
                            n = n.trim();
                            boolean cru = n.isEmpty()
                                    || n.length() > 32
                                    || n.contains("=")
                                    || n.contains(";")
                                    || n.contains("%");
                            if (!cru) return n;
                        }
                    }
                } finally { c.close(); }
            }
        } catch (Exception ignored) {}
        return "NV-CAT";
    }

    // Estado da pasta da familia: escolhida = verde com
    // check e nome da pasta, nao como se faltasse escolher.
    private void pintarPasta() {
        boolean escolhida = ViewerSaf.temPasta(this);
        // Sem SAF neste aparelho mas com acesso comprovado a
        // pasta compartilhada via Drive: verde tambem, com
        // rotulo honesto (acessivel, nao "escolhida aqui").
        boolean acessivel = !escolhida
                && ViewerDrive.conviteDetectado(this);
        boolean ok = escolhida || acessivel;
        String nome = nomePastaAmigavel();
        if (homeFamiliaBox != null) {
            homeFamiliaBox.setBackground(round(ok
                    ? SOFT_GREEN : SOFT_PEACH, 20));
            homeFamiliaTitle.setText(escolhida
                    ? "\u2713 Pasta escolhida"
                    : acessivel ? "\u2713 Pasta da família"
                    : "Pasta da família");
            homeFamiliaSub.setText(escolhida ? nome
                    : acessivel
                    ? "NV-CAT \u00b7 acessível pelo Google Drive"
                    : "Escolher pasta da família");
            homeFamiliaIcon.setColorFilter(ok
                    ? (isDark() ? Color.rgb(129, 199, 132)
                            : Color.rgb(46, 125, 50)) : INK);
            homeFamiliaBox.setContentDescription(escolhida
                    ? "Pasta da família escolhida: " + nome
                    : acessivel
                    ? "Pasta da família acessível pelo Google Drive"
                    : "Escolher pasta da família");
        }
        for (Button b : familiaButtons) {
            b.setText(escolhida
                    ? "\u2713 Pasta da família escolhida"
                    : acessivel
                    ? "\u2713 Pasta da família acessível"
                    : "Escolher pasta da família");
            b.setBackground(round(ok
                    ? SOFT_GREEN : SOFT_PEACH, 24));
            b.setTextColor(INK);
        }
    }

    // --- sincronizacao da Home: vermelho -> verde -> azul ---
    private int iniciarSincronizacaoHome() {
        estadoSyncHome = 0;
        int gen = ++syncGeracao;
        pintarBotoesVerGravacoes();
        return gen;
    }

    private void concluirSincronizacaoHome(final int gen,
                                           boolean ok) {
        if (gen != syncGeracao) return;
        if (!ok) {
            // Falha nao e "sincronizando" eterno: estado
            // honesto em vermelho, sem liberar o botao.
            estadoSyncHome = 3;
            pintarBotoesVerGravacoes();
            atualizarHome();
            return;
        }
        estadoSyncHome = 1;
        pintarBotoesVerGravacoes();
        atualizarHome();
        // Verde "Sincronizado" por um instante, depois o
        // azul clicavel "Ver Gravações".
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                if (gen == syncGeracao && estadoSyncHome == 1) {
                    estadoSyncHome = 2;
                    pintarBotoesVerGravacoes();
                    atualizarHome();
                }
            }
        }, 1400);
    }

    private void pintarBotoesVerGravacoes() {
        // Sincronizando/falha/transicao verde: o card fica so
        // com o indicador centralizado. Pronto: volta o card
        // normal (miniatura, titulo e botao azul).
        boolean pronto = estadoSyncHome == 2;
        if (homeUltRow != null)
            homeUltRow.setVisibility(pronto
                    ? View.VISIBLE : View.GONE);
        if (homeUltSyncBox != null)
            homeUltSyncBox.setVisibility(pronto
                    ? View.GONE : View.VISIBLE);
        if (homeUltSyncLabel != null && !pronto) {
            if (estadoSyncHome == 1) {
                homeUltSyncLabel.setText("\u2713 Sincronizado");
                homeUltSyncLabel.setBackground(round(
                        Color.rgb(46, 125, 50), 999));
                homeUltSyncLabel.setContentDescription(
                        "Sincronizado");
            } else if (estadoSyncHome == 3) {
                homeUltSyncLabel.setText("Não sincronizado");
                homeUltSyncLabel.setBackground(round(
                        Color.rgb(198, 40, 40), 999));
                homeUltSyncLabel.setContentDescription(
                        "Não sincronizado");
            } else {
                homeUltSyncLabel.setText("Sincronizando...");
                homeUltSyncLabel.setBackground(round(
                        Color.rgb(198, 40, 40), 999));
                homeUltSyncLabel.setContentDescription(
                        "Sincronizando, aguarde");
            }
            homeUltSyncLabel.setTextColor(Color.WHITE);
        }
        pintarBotaoVerGravacoes(homeVerUltBtn);
    }

    private void pintarBotaoVerGravacoes(Button b) {
        if (b == null) return;
        // O botao so aparece no estado pronto; os demais
        // estados moram no indicador centralizado do card.
        b.setText("\u25b6  Ver Gravações");
        b.setTextColor(Color.WHITE);
        b.setBackground(round(STEEL_BLUE, 24));
        b.setEnabled(estadoSyncHome == 2);
        b.setContentDescription("Ver Gravações");
        b.setAlpha(1f);
    }

    // Repinta os campos vivos da Home com os dados reais:
    // contagem, mais recente, fonte, presenca e resumo.
    private void atualizarHome() {
        pintarConvite();
        pintarPasta();
        pintarBotoesVerGravacoes();
        if (homeStatusText == null) return;
        long maisRecente = 0;
        for (ViewerDrive.Segmento s : segmentos)
            if (s.inicioMs > maisRecente) maisRecente = s.inicioMs;
        String presenca = presenceLabel == null ? ""
                : presenceLabel.getText().toString();
        boolean siteAtivo = presenca.startsWith("Site local ativo");
        java.text.NumberFormat nf = java.text.NumberFormat
                .getInstance(new Locale("pt", "BR"));
        if (!segmentos.isEmpty()) {
            if (estadoSyncHome == 0 || estadoSyncHome == 3) {
                homeStatusDot.setBackground(round(
                        Color.rgb(198, 40, 40), 999));
                homeStatusText.setText(estadoSyncHome == 0
                        ? "Sincronizando..."
                        : "Não sincronizado");
            } else {
                homeStatusDot.setBackground(round(GREEN_OK, 999));
                homeStatusText.setText("Sincronizado \u00b7 "
                        + nf.format(segmentos.size())
                        + " segmentos ("
                        + new SimpleDateFormat("dd/MM HH:mm",
                                Locale.US)
                                .format(new Date(maisRecente))
                        + ")");
            }
            homeStatusSub.setText(fonteAtual() + " \u00b7 "
                    + (siteAtivo ? "site local ativo"
                            : presenca.contains("desligado")
                                    ? "site local desligado"
                                    : canais.size() + " canais"));
            boolean hoje = inicioDoDia(maisRecente)
                    == inicioDoDia(System.currentTimeMillis());
            homeUltimasSub.setText((hoje ? "Hoje, "
                    : new SimpleDateFormat("dd/MM, ", Locale.US)
                            .format(new Date(maisRecente)))
                    + new SimpleDateFormat("HH:mm", Locale.US)
                            .format(new Date(maisRecente)));
        } else {
            String st = status == null ? ""
                    : status.getText().toString();
            if (estadoSyncHome == 0) {
                homeStatusDot.setBackground(round(
                        Color.rgb(198, 40, 40), 999));
                homeStatusText.setText("Sincronizando...");
                homeUltimasSub.setText("Carregando...");
            } else if (estadoSyncHome == 3) {
                homeStatusDot.setBackground(round(
                        Color.rgb(198, 40, 40), 999));
                homeStatusText.setText(st.isEmpty()
                        ? "Não sincronizado" : st);
                homeUltimasSub.setText("Nenhuma gravação ainda");
            } else {
                homeStatusDot.setBackground(round(
                        Color.rgb(245, 166, 35), 999));
                homeStatusText.setText(st.isEmpty()
                        ? "Sem gravações ainda" : st);
                homeUltimasSub.setText("Nenhuma gravação ainda");
            }
            homeStatusSub.setText(fonteAtual());
        }
        homeArmazenamentoLabel.setText(fonteAtual());
        homeSiteLocalText.setText(presenca.isEmpty()
                ? "Site local: sem informação do gravador."
                : presenca);
        homeSiteLocalBtn.setVisibility(siteAtivo
                ? View.GONE : View.VISIBLE);
        homeResumoBox.removeAllViews();
        String[] chips = {
                nf.format(segmentos.size()) + " segmentos",
                canais.size() + (canais.size() == 1
                        ? " canal" : " canais"),
                ViewerDrive.loggedIn(this)
                        ? "Google conectado" : "Google desconectado",
                siteAtivo ? "Site local ativo"
                        : "Site local desligado"};
        for (String c : chips) {
            TextView chip = text(c, 13, INK, false);
            chip.setSingleLine(true);
            chip.setBackground(round(
                    CHIP_BG, 999));
            chip.setPadding(dp(14), dp(7), dp(14), dp(7));
            LinearLayout.LayoutParams lp =
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(8);
            homeResumoBox.addView(chip, lp);
        }
        atualizarAjustes();
    }

    // ---------- Ajustes em cards (referencia 15/12) ----------
    // Tema / Sincronizacao e Conta / Aparelho e Rede Local /
    // Logs e Registros / Sobre, com icones de linha e estado
    // real (Google, pasta, convite, site local). Responsivo:
    // botoes lado a lado viram pilha em tela estreita.
    private TextView ajustesStatusText, ajustesSiteText;
    private Button ajustesSiteBtn;

    private LinearLayout ajustesTitulo(LinearLayout card,
                                       int iconRes, String titulo) {
        LinearLayout row = row();
        ImageView icon = homeIcon(iconRes, 24);
        icon.setColorFilter(INK);
        row.addView(icon);
        TextView t = text(titulo, 17, INK, true);
        t.setPadding(dp(10), 0, 0, 0);
        row.addView(t, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(row);
        return row;
    }

    private void botaoComIcone(Button b, int iconRes) {
        botaoComIcone(b, iconRes, 20, 8);
    }

    private void botaoComIcone(Button b, int iconRes,
                               int iconDp, int padDp) {
        Drawable icon = getResources().getDrawable(iconRes).mutate();
        icon.setTint(INK);
        icon.setBounds(0, 0, dp(iconDp), dp(iconDp));
        b.setCompoundDrawables(icon, null, null, null);
        b.setCompoundDrawablePadding(dp(padDp));
    }

    private LinearLayout.LayoutParams wrapEsquerda(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.START;
        lp.topMargin = dp(topDp);
        return lp;
    }

    private void atualizarAjustes() {
        if (ajustesStatusText != null && status != null)
            ajustesStatusText.setText(status.getText());
        String presenca = presenceLabel == null ? ""
                : presenceLabel.getText().toString();
        boolean siteAtivo = presenca.startsWith("Site local ativo");
        if (ajustesSiteText != null)
            ajustesSiteText.setText(presenca.isEmpty()
                    ? "Site local: sem informação do gravador."
                    : presenca);
        if (ajustesSiteBtn != null)
            ajustesSiteBtn.setVisibility(siteAtivo
                    ? View.GONE : View.VISIBLE);
        for (Button b : loginButtons) pintarLogin(b);
    }

    private void buildAjustes(LinearLayout page) {
        int w = larguraDp();
        TextView titulo = text("Ajustes", 24, INK, true);
        titulo.setPadding(0, dp(14), 0, 0);
        page.addView(titulo);

        // Tema do aplicativo: Escuro / Claro / Sistema,
        // funcional (paleta inteira acompanha).
        LinearLayout tema = homeCard(page);
        ajustesTitulo(tema, R.drawable.ic_palette,
                "Tema do aplicativo");
        int mode = prefs().getInt("theme", 0);
        String[] nomes = {"Escuro", "Claro", "Sistema"};
        int[] modos = {2, 1, 0};
        int[] temaIcons = {R.drawable.ic_moon,
                R.drawable.ic_sun, R.drawable.ic_phone};
        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(w >= 340
                ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        GradientDrawable segBg = round(Color.TRANSPARENT, 999);
        segBg.setStroke(dp(1), MUTED);
        seg.setBackground(segBg);
        seg.setPadding(dp(4), dp(4), dp(4), dp(4));
        for (int i = 0; i < nomes.length; i++) {
            final int m = modos[i];
            boolean sel = mode == m;
            Button b = pill(nomes[i],
                    sel ? SOFT_BLUE : Color.TRANSPARENT, INK);
            b.setTextSize(14);
            b.setSingleLine(true);
            b.setPadding(dp(6), dp(8), dp(6), dp(8));
            if (sel) b.setTypeface(
                    android.graphics.Typeface.DEFAULT_BOLD);
            b.setMinHeight(dp(46));
            botaoComIcone(b, temaIcons[i], 18, 5);
            b.setContentDescription("Tema " + nomes[i]
                    + (sel ? ", selecionado" : ""));
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (prefs().getInt("theme", 0) == m) return;
                    prefs().edit().putInt("theme", m).apply();
                    DiagLog.log("Viewer tema -> " + m);
                    reconstruir();
                }
            });
            LinearLayout.LayoutParams lp = w >= 340
                    ? new LinearLayout.LayoutParams(0,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    : matchWrap(i == 0 ? 0 : 4);
            seg.addView(b, lp);
        }
        tema.addView(seg, matchWrap(14));
        TextView temaDesc = text("Ajustar o visual do aplicativo.",
                13, MUTED, false);
        temaDesc.setPadding(0, dp(10), 0, 0);
        tema.addView(temaDesc);

        // Sincronizacao e Conta
        LinearLayout sinc = homeCard(page);
        ajustesTitulo(sinc, R.drawable.ic_cloud,
                "Sincronização e Conta");
        Button login = botaoLogin();
        login.setMinHeight(dp(48));
        sinc.addView(login, wrapEsquerda(14));
        Button familia = pill("Escolher pasta da família",
                SOFT_PEACH, INK);
        familia.setMinHeight(dp(48));
        familia.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                escolherPastaFamilia();
            }
        });
        familiaButtons.add(familia);
        pintarPasta();
        sinc.addView(familia, wrapEsquerda(10));
        Button invite = pill("Aceitar convite", SOFT_PEACH, INK);
        invite.setMinHeight(dp(48));
        invite.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                aceitarConvite();
            }
        });
        inviteButtons.add(invite);
        pintarConvite();
        sinc.addView(invite, wrapEsquerda(10));
        ajustesStatusText = text("", 14, MUTED, false);
        ajustesStatusText.setPadding(0, dp(14), 0, 0);
        sinc.addView(ajustesStatusText);
        Button refresh = pill("Atualizar gravações",
                SOFT_BLUE, INK);
        refresh.setMinHeight(dp(54));
        botaoComIcone(refresh, R.drawable.ic_refresh);
        refresh.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (ViewerSaf.temPasta(ViewerActivity.this))
                    carregarFamilia(false);
                else if (ViewerDrive.loggedIn(ViewerActivity.this))
                    carregarNuvem(false);
                else carregarLocal(false);
                mostrarAba(1);
            }
        });
        sinc.addView(refresh, matchWrap(14));

        // Aparelho e Rede Local
        LinearLayout rede = homeCard(page);
        ajustesTitulo(rede, R.drawable.ic_wifi,
                "Aparelho e Rede Local");
        LinearLayout siteRow = row();
        siteRow.addView(homeIcon(R.drawable.ic_warning, 22));
        ajustesSiteText = text("", 14, MUTED, false);
        ajustesSiteText.setPadding(dp(10), 0, 0, 0);
        siteRow.addView(ajustesSiteText,
                new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        rede.addView(siteRow, matchWrap(14));
        ajustesSiteBtn = pill("Ativar site local",
                SOFT_PEACH, INK);
        ajustesSiteBtn.setMinHeight(dp(54));
        botaoComIcone(ajustesSiteBtn, R.drawable.ic_toggle);
        ajustesSiteBtn.setOnClickListener(
                new View.OnClickListener() {
            @Override public void onClick(View v) {
                ativarSiteLocal();
            }
        });
        rede.addView(ajustesSiteBtn, matchWrap(14));

        // Logs e Registros
        LinearLayout logs = homeCard(page);
        ajustesTitulo(logs, R.drawable.ic_doc_log,
                "Logs e Registros");
        Button shareLog = pill("Compartilhar registro (.txt)",
                SOFT_BLUE, INK);
        shareLog.setMinHeight(dp(54));
        botaoComIcone(shareLog, R.drawable.ic_share);
        shareLog.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                compartilharRegistro();
            }
        });
        Button copyLog = pill("Copiar registro", SOFT_BLUE, INK);
        copyLog.setMinHeight(dp(54));
        botaoComIcone(copyLog, R.drawable.ic_copy);
        copyLog.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String all = DiagLog.all();
                android.content.ClipboardManager cm =
                        (android.content.ClipboardManager)
                        getSystemService(CLIPBOARD_SERVICE);
                cm.setPrimaryClip(android.content.ClipData
                        .newPlainText("NV-CAT Viewer registro", all));
                toast("Registro copiado (" + all.length()
                        + " caracteres). Cole na conversa.");
            }
        });
        if (w >= 560) {
            LinearLayout logRow = row();
            LinearLayout.LayoutParams a = new LinearLayout
                    .LayoutParams(0,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f);
            a.rightMargin = dp(6);
            logRow.addView(shareLog, a);
            LinearLayout.LayoutParams b = new LinearLayout
                    .LayoutParams(0,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            b.leftMargin = dp(6);
            logRow.addView(copyLog, b);
            logs.addView(logRow, matchWrap(14));
        } else {
            logs.addView(shareLog, matchWrap(14));
            logs.addView(copyLog, matchWrap(10));
        }

        // Sobre
        LinearLayout sobre = homeCard(page);
        ajustesTitulo(sobre, R.drawable.ic_info,
                "Sobre o NV-CAT Viewer");
        TextView sobreTxt = text("NV-CAT Viewer · By @thianmatos\n"
                + "Só assistir: sem ao vivo, sem gravar câmeras. "
                + "As gravações ficam no seu aparelho ou no seu "
                + "Google Drive.\nVersão " + appVersion(),
                14, MUTED, false);
        sobreTxt.setPadding(0, dp(12), 0, 0);
        sobreTxt.setLineSpacing(0, 1.25f);
        sobre.addView(sobreTxt);
        atualizarAjustes();
    }

    // Tela preta honesta antes do play: cobre o ultimo
    // quadro que a TextureView guarda (ex.: imagem da
    // camera anterior ao trocar de canal) ate reproduzir.
    private TextView criarPlaceholderVideo(boolean telaCheia) {
        TextView ph = text("\u25b6  Clique em Reproduzir\nOu arraste a Timeline", 17,
                Color.WHITE, true);
        ph.setGravity(Gravity.CENTER);
        ph.setLineSpacing(0, 1.3f);
        ph.setBackgroundColor(Color.BLACK);
        ph.setPadding(dp(16), dp(16), dp(16), dp(16));
        ph.setText(carregandoImagem ? "..."
                : "\u25b6  Clique em Reproduzir\nOu arraste a Timeline");
        ph.setVisibility(aguardandoPlay || carregandoImagem
                ? View.VISIBLE : View.GONE);
        ph.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (telaCheia) {
                    if (fsPanel != null && fsPanel.getVisibility()
                            == View.VISIBLE) esconderPainelFs();
                    else mostrarPainelFs();
                } else {
                    togglePlay();
                }
            }
        });
        videoPlaceholder = ph;
        return ph;
    }

    private void atualizarPlaceholderVideo() {
        if (videoPlaceholder == null) return;
        videoPlaceholder.setText(carregandoImagem ? "..."
                : "\u25b6  Clique em Reproduzir\nOu arraste a Timeline");
        videoPlaceholder.setVisibility(
                aguardandoPlay || carregandoImagem
                        ? View.VISIBLE : View.GONE);
    }

    private void buildGravacoes(LinearLayout page) {
        // Tablet paisagem: video a esquerda, painel a direita.
        // Retrato/celular: empilha. Nada corta: fileiras rolam.
        boolean lado = paisagemLarga();
        LinearLayout split = new LinearLayout(this);
        split.setOrientation(lado ? LinearLayout.HORIZONTAL
                : LinearLayout.VERTICAL);
        LinearLayout esquerda = pagina();
        LinearLayout direita = pagina();
        if (lado) {
            split.addView(esquerda, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.6f));
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            rp.leftMargin = dp(16);
            split.addView(direita, rp);
        } else {
            split.addView(esquerda);
            split.addView(direita);
        }
        page.addView(split);

        // Video 16:9 pela largura real da coluna.
        FrameLayout videoBox = new FrameLayout(this);
        videoBox.setBackground(round(Color.BLACK, 16));
        texture = new TextureView(this);
        texture.setSurfaceTextureListener(
                new TextureView.SurfaceTextureListener() {
                    @Override public void onSurfaceTextureAvailable(
                            SurfaceTexture st, int w, int h) {
                        surface = new Surface(st);
                        tentarRetomar();
                    }
                    @Override public void onSurfaceTextureSizeChanged(
                            SurfaceTexture st, int w, int h) {}
                    @Override public boolean onSurfaceTextureDestroyed(
                            SurfaceTexture st) {
                        surface = null;
                        return true;
                    }
                    @Override public void onSurfaceTextureUpdated(
                            SurfaceTexture st) {}
                });
        texture.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { togglePlay(); }
        });
        videoBox.addView(texture, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        videoBox.addView(criarPlaceholderVideo(false),
                new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(220));
        vlp.setMargins(0, dp(12), 0, dp(8));
        esquerda.addView(videoBox, vlp);
        Button fsBtn = new Button(this);
        fsBtn.setBackground(round(Color.argb(150, 0, 0, 0), 999));
        fsBtn.setContentDescription("Tela cheia");
        Drawable fsIcon = getResources().getDrawable(
                R.drawable.ic_fullscreen).mutate();
        fsIcon.setTint(Color.WHITE);
        fsBtn.setCompoundDrawablesWithIntrinsicBounds(
                null, fsIcon, null, null);
        fsBtn.setPadding(dp(12), dp(12), dp(12), dp(12));
        fsBtn.setMinWidth(dp(48));
        fsBtn.setMinHeight(dp(48));
        fsBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                entrarTelaCheia();
            }
        });
        FrameLayout.LayoutParams fsLp = new FrameLayout.LayoutParams(
                dp(48), dp(48), Gravity.TOP | Gravity.RIGHT);
        fsLp.setMargins(0, dp(10), dp(10), 0);
        videoBox.addView(fsBtn, fsLp);
        videoBox.addOnLayoutChangeListener(
                new View.OnLayoutChangeListener() {
                    @Override public void onLayoutChange(View v,
                            int l, int t, int r, int b,
                            int ol, int ot, int orr, int ob) {
                        int w = r - l;
                        if (w > 0 && v.getHeight() != w * 9 / 16) {
                            ViewGroup.LayoutParams lp =
                                    v.getLayoutParams();
                            lp.height = w * 9 / 16;
                            v.setLayoutParams(lp);
                        }
                    }
                });

        // Controles sob o video
        LinearLayout controls = row();
        playBtn = pill("▶ Reproduzir", Color.BLACK, Color.WHITE);
        playBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { togglePlay(); }
        });
        addSpaced(controls, playBtn);
        clockLabel = text("--:--:--", 18, INK, true);
        addSpaced(controls, clockLabel);
        final float[] speeds = {0.5f, 1f, 2f, 4f};
        for (final float s : speeds) {
            Button sb = pill((s == 1f ? "1x" : s + "x")
                    .replace(".0x", "x").replace(".", ","),
                    SOFT_BLUE, INK);
            sb.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    velocidade = s;
                    if (player != null) player.setSpeed(s);
                    toast("Velocidade " + s + "x");
                }
            });
            addSpaced(controls, sb);
        }
        esquerda.addView(hscroll(controls));

        LinearLayout tools = row();
        Button foto = pill("Foto", PTZ_BLUE, Color.WHITE);
        pintarBotaoFerramenta(foto, R.drawable.ic_camera_foto,
                Color.WHITE, PTZ_BLUE, Color.WHITE);
        foto.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { tirarFoto(); }
        });
        addSpaced(tools, foto);
        clipBtn = pill("Gravar trecho", PTZ_LIGHT, PTZ_INK);
        pintarBotaoFerramenta(clipBtn, R.drawable.ic_record,
                Color.rgb(239, 83, 80), PTZ_LIGHT, PTZ_INK);
        clipBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { trechoClick(); }
        });
        addSpaced(tools, clipBtn);
        esquerda.addView(hscroll(tools));

        // Painel direito: canais, dia/zoom, timeline
        channelRow = row();
        direita.addView(hscroll(channelRow));
        // Data EM CIMA da timeline, zoom EMBAIXO (pedido do
        // Christian no tablet): distribuidos por peso na
        // largura da coluna, sem scroll horizontal.
        LinearLayout dayRow = row();
        Button prev = pill("\u2039", SOFT_BLUE, INK);
        prev.setPadding(dp(4), dp(8), dp(4), dp(8));
        prev.setContentDescription("Dia anterior");
        prev.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                trocarDia(diaAtualMs - 86400000L);
            }
        });
        final Button dayBtn = pill("", SOFT_BLUE, INK);
        dayBtn.setId(1001);
        dayBtn.setPadding(dp(4), dp(8), dp(4), dp(8));
        dayBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { escolherDia(); }
        });
        Button next = pill("\u203a", SOFT_BLUE, INK);
        next.setPadding(dp(4), dp(8), dp(4), dp(8));
        next.setContentDescription("Pr\u00f3ximo dia");
        next.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                trocarDia(diaAtualMs + 86400000L);
            }
        });
        View[] dataBotoes = {prev, dayBtn, next};
        float[] dataPesos = {1f, 2f, 1f};
        for (int i = 0; i < dataBotoes.length; i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT,
                    dataPesos[i]);
            lp.setMargins(dp(4), dp(4), dp(4), dp(4));
            dayRow.addView(dataBotoes[i], lp);
        }
        direita.addView(dayRow);
        atualizarBotaoDia();
        direita.addView(text("Toque na timeline para ir ao horário. "
                + "Arraste para mover.", 13, MUTED, false));
        LinearLayout tlCard = new LinearLayout(this);
        tlCard.setOrientation(LinearLayout.VERTICAL);
        tlCard.setBackground(round(CARD, 16));
        tlCard.setPadding(dp(8), dp(8), dp(8), dp(8));
        timeline = new TimelineView(this);
        timeline.setColors(isDark() ? Color.rgb(38, 54, 84)
                : Color.rgb(226, 238, 250), BLUE,
                Color.rgb(211, 47, 47), MUTED, Color.rgb(211, 47, 47));
        timeline.setListener(new TimelineView.Listener() {
            @Override public void onScrub(long timeMs) {
                playheadMs = timeMs;
                atualizarRelogio();
            }
            @Override public void onOpen(long timeMs) {
                buscarHorario(timeMs);
            }
            @Override public void onWindowChanged(long ws, long wd) {}
        });
        tlCard.addView(timeline, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(110)));
        TimelineScrollBar bar = new TimelineScrollBar(this);
        bar.bind(timeline, isDark() ? Color.rgb(52, 84, 128)
                : Color.rgb(203, 220, 238), INK);
        timeline.setScrollBar(bar);
        tlCard.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.setMargins(0, dp(8), 0, dp(8));
        direita.addView(tlCard, tlp);
        LinearLayout zoomRow = row();
        final String[] zooms = {"24h", "6h", "1h", "10min"};
        for (int i = 0; i < zooms.length; i++) {
            final long dur = TimelineMath.ZOOM_LEVELS[i];
            Button zb = pill(zooms[i], SOFT_BLUE, INK);
            zb.setPadding(dp(4), dp(8), dp(4), dp(8));
            zb.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    aplicarTimeline(dur);
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(dp(4), dp(4), dp(4), dp(4));
            zoomRow.addView(zb, lp);
        }
        direita.addView(zoomRow);
        direita.addView(text("Puxe a barra para os lados e solte; "
                + "puxe de novo para continuar movendo a timeline.",
                13, MUTED, false));
    }

    // Botao do painel flutuante: icone em cima, rotulo embaixo,
    // pilula nas cores do painel PTZ do NV-CAT (azul com texto
    // branco no destaque, pilula clara com texto escuro nos
    // demais), igual Foto/Girar da referencia.
    private Button botaoPainelFs(String label, int iconRes,
                                 int tint, int bg, int fg) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(11);
        b.setAllCaps(false);
        b.setPadding(dp(4), dp(6), dp(4), dp(4));
        b.setMinHeight(dp(58));
        b.setFocusable(true);
        pintarBotaoFs(b, iconRes, tint, bg, fg);
        return b;
    }

    private void pintarBotaoFs(Button b, int iconRes, int tint,
                               int bg, int fg) {
        b.setTextColor(fg);
        b.setBackground(round(bg, 24));
        Drawable icon = getResources().getDrawable(iconRes).mutate();
        icon.setTint(tint);
        icon.setBounds(0, 0, dp(25), dp(25));
        b.setCompoundDrawables(null, icon, null, null);
        b.setCompoundDrawablePadding(dp(2));
    }

    private void mostrarPainelFs() {
        if (fsPanel != null) fsPanel.setVisibility(View.VISIBLE);
        if (fsStatusBox != null)
            fsStatusBox.setVisibility(View.VISIBLE);
        if (fsClockBox != null)
            fsClockBox.setVisibility(View.VISIBLE);
    }

    private int alturaBarraStatus() {
        int id = getResources().getIdentifier(
                "status_bar_height", "dimen", "android");
        return id > 0 ? getResources()
                .getDimensionPixelSize(id) : dp(24);
    }

    private void buildTelaCheia() {
        // Referencias da tela normal nao existem aqui.
        paginas = new LinearLayout[4];
        navBar = null;
        channelRow = null;
        timeline = null;
        galeriaBox = null;
        root = null;
        aplicarImersivo(true);
        FrameLayout shell = new FrameLayout(this);
        shell.setBackgroundColor(Color.BLACK);

        // Video 16:9 centrado ocupando o maximo da tela.
        android.util.DisplayMetrics dm =
                getResources().getDisplayMetrics();
        int vw = dm.widthPixels;
        int vh = vw * 9 / 16;
        if (vh > dm.heightPixels) {
            vh = dm.heightPixels;
            vw = vh * 16 / 9;
        }
        FrameLayout videoBox = new FrameLayout(this);
        videoBox.setBackgroundColor(Color.BLACK);
        texture = new TextureView(this);
        texture.setSurfaceTextureListener(
                new TextureView.SurfaceTextureListener() {
                    @Override public void onSurfaceTextureAvailable(
                            SurfaceTexture st, int w, int h) {
                        surface = new Surface(st);
                        tentarRetomar();
                    }
                    @Override public void onSurfaceTextureSizeChanged(
                            SurfaceTexture st, int w, int h) {}
                    @Override public boolean onSurfaceTextureDestroyed(
                            SurfaceTexture st) {
                        surface = null;
                        return true;
                    }
                    @Override public void onSurfaceTextureUpdated(
                            SurfaceTexture st) {}
                });
        texture.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (fsPanel != null && fsPanel.getVisibility()
                        == View.VISIBLE) {
                    esconderPainelFs();
                } else {
                    mostrarPainelFs();
                }
            }
        });
        videoBox.addView(texture, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        videoBox.addView(criarPlaceholderVideo(true),
                new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        shell.addView(videoBox, new FrameLayout.LayoutParams(
                vw, vh, Gravity.CENTER));

        // Status (canto superior esquerdo) e relogio (direito),
        // pilulas translucidas que somem junto com o painel.
        status = text("", 13, Color.WHITE, false);
        fsStatusBox = status;
        status.setBackground(round(Color.argb(140, 0, 0, 0), 999));
        status.setPadding(dp(12), dp(6), dp(12), dp(6));
        status.setMaxLines(2);
        status.setEllipsize(android.text.TextUtils
                .TruncateAt.END);
        int topoSeguro = alturaBarraStatus() + dp(16);
        FrameLayout.LayoutParams stLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.LEFT);
        stLp.setMargins(dp(16), topoSeguro, dp(16), 0);
        status.setMaxWidth(Math.max(dp(160),
                dm.widthPixels * 55 / 100));
        shell.addView(status, stLp);
        presenceLabel = text("", 1, Color.TRANSPARENT, false);
        clockLabel = text("--:--:--", 15, Color.WHITE, true);
        fsClockBox = clockLabel;
        clockLabel.setBackground(round(Color.argb(140, 0, 0, 0), 999));
        clockLabel.setPadding(dp(12), dp(6), dp(12), dp(6));
        FrameLayout.LayoutParams ckLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.RIGHT);
        ckLp.setMargins(dp(16), topoSeguro, dp(16), 0);
        shell.addView(clockLabel, ckLp);

        // Painel flutuante nas cores do painel PTZ do NV-CAT
        // (cartao cinza, Foto azul, demais pilulas claras):
        // Foto / Gravar trecho (vira Salvar trecho) /
        // Play-Pause / Minimizar.
        fsPanel = new LinearLayout(this);
        fsPanel.setOrientation(LinearLayout.HORIZONTAL);
        fsPanel.setGravity(Gravity.CENTER);
        fsPanel.setPadding(dp(10), dp(10), dp(10), dp(10));
        fsPanel.setBackground(round(
                Color.argb(242, 112, 113, 117), 32));
        Button foto = botaoPainelFs("Foto",
                R.drawable.ic_camera_foto, Color.WHITE,
                PTZ_BLUE, Color.WHITE);
        foto.setContentDescription("Foto da gravação");
        foto.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                tirarFoto();
                mostrarPainelFs();
            }
        });
        clipBtn = botaoPainelFs("Gravar trecho",
                R.drawable.ic_record, Color.rgb(239, 83, 80),
                PTZ_LIGHT, PTZ_INK);
        clipBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                trechoClick();
                mostrarPainelFs();
            }
        });
        playBtn = botaoPainelFs("Reproduzir",
                R.drawable.ic_play, PTZ_INK, PTZ_LIGHT, PTZ_INK);
        playBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                togglePlay();
                mostrarPainelFs();
            }
        });
        Button minimizar = botaoPainelFs("Minimizar",
                R.drawable.ic_fullscreen_exit, PTZ_INK,
                PTZ_LIGHT, PTZ_INK);
        minimizar.setContentDescription(
                "Minimizar, sair da tela cheia");
        minimizar.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                sairTelaCheia();
            }
        });
        Button[] botoes = {foto, clipBtn, playBtn, minimizar};
        for (int i = 0; i < botoes.length; i++) {
            LinearLayout.LayoutParams blp =
                    new LinearLayout.LayoutParams(0,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) blp.leftMargin = dp(8);
            fsPanel.addView(botoes[i], blp);
        }
        int larguraPainel = Math.min(dp(560),
                dm.widthPixels - dp(24));
        FrameLayout.LayoutParams pnLp = new FrameLayout.LayoutParams(
                larguraPainel, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        pnLp.bottomMargin = dp(24);
        shell.addView(fsPanel, pnLp);
        setContentView(shell);
        atualizarBotoesReproducao();
        mostrarPainelFs();
    }

    // Mantem botoes (tela normal e painel tela cheia) em
    // sincronia com tocando/pausado e com o trecho em curso.
    private void atualizarBotoesReproducao() {
        boolean pausado = player != null && player.isPaused();
        boolean tocandoAgora = tocando && !pausado;
        if (playBtn != null) {
            if (telaCheia) {
                playBtn.setText(tocandoAgora ? "Pausar"
                        : "Reproduzir");
                pintarBotaoFs(playBtn,
                        tocandoAgora ? R.drawable.ic_pause
                                : R.drawable.ic_play,
                        PTZ_INK, PTZ_LIGHT, PTZ_INK);
            } else {
                playBtn.setText(tocandoAgora ? "❚❚ Pausar"
                        : "▶ Reproduzir");
            }
        }
        if (clipBtn != null) {
            boolean gravandoTrecho = trechoInicioMs >= 0;
            if (telaCheia) {
                clipBtn.setText(gravandoTrecho ? "Salvar trecho"
                        : "Gravar trecho");
                // Gravando trecho = estado ativo: pilula azul
                // com branco, igual ao Foto da referencia PTZ.
                if (gravandoTrecho)
                    pintarBotaoFs(clipBtn, R.drawable.ic_floppy,
                            Color.WHITE, PTZ_BLUE, Color.WHITE);
                else
                    pintarBotaoFs(clipBtn, R.drawable.ic_record,
                            Color.rgb(239, 83, 80), PTZ_LIGHT, PTZ_INK);
            } else {
                clipBtn.setText(gravandoTrecho
                        ? "Salvar trecho"
                        : "Gravar trecho");
                if (gravandoTrecho)
                    pintarBotaoFerramenta(clipBtn,
                            R.drawable.ic_floppy, Color.WHITE,
                            PTZ_BLUE, Color.WHITE);
                else
                    pintarBotaoFerramenta(clipBtn,
                            R.drawable.ic_record,
                            Color.rgb(239, 83, 80), PTZ_LIGHT, PTZ_INK);
            }
        }
    }

    private void compartilharRegistro() {
        try {
            DiagLog.log("Viewer registro compartilhado: pasta="
                    + ViewerSaf.temPasta(this) + " login="
                    + ViewerDrive.loggedIn(this) + " convite="
                    + (ViewerDrive.conviteSalvo(this) != null)
                    + " segmentos=" + segmentos.size()
                    + " canais=" + canais.size());
            java.io.File dir = new java.io.File(getCacheDir(),
                    "logs");
            if (!dir.exists()) dir.mkdirs();
            String nome = "NV-CAT-Viewer-registro-"
                    + new java.text.SimpleDateFormat(
                            "yyyyMMdd-HHmmss", java.util.Locale.US)
                            .format(new java.util.Date()) + ".txt";
            java.io.File f = new java.io.File(dir, nome);
            java.io.FileOutputStream fos =
                    new java.io.FileOutputStream(f);
            fos.write(DiagLog.all().getBytes("UTF-8"));
            fos.close();
            android.net.Uri uri = android.net.Uri.parse(
                    "content://com.christian.nvcat.viewer"
                            + ".updatefiles/" + nome);
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("text/plain");
            i.putExtra(Intent.EXTRA_STREAM, uri);
            i.putExtra(Intent.EXTRA_SUBJECT,
                    "Registro NV-CAT Viewer");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            i.setClipData(android.content.ClipData.newRawUri(
                    "Registro NV-CAT Viewer", uri));
            startActivity(Intent.createChooser(i,
                    "Compartilhar registro NV-CAT Viewer"));
        } catch (Exception e) {
            toast("Não foi possível compartilhar o registro: "
                    + e.getMessage());
        }
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private void refreshStatus() {
        if (ViewerSaf.temPasta(this)) {
            status.setText("Pasta da família escolhida. "
                    + "Gravações compartilhadas da casa.");
        } else if (ViewerDrive.loggedIn(this)) {
            status.setText(ViewerDrive.conviteSalvo(this) != null
                    ? "Conectado como convidado, mas nenhuma "
                            + "pasta escolhida — toque em "
                            + "\"Escolher pasta da família\"."
                    : "Conectado ao Google Drive. "
                            + "Gravações da nuvem (NV-CAT).");
        } else {
            status.setText("Entre com Google para ver as gravações "
                    + "da nuvem, ou use as deste aparelho.");
        }
        atualizarHome();
    }


    // Convite de familia: colar o codigo NVCAT1. que o dono
    // mandou; entrar com a conta Google convidada; assistir.
    private void aceitarConvite() {
        final EditText campo = new EditText(this);
        campo.setHint("Cole o código NVCAT1....");
        campo.setSingleLine(false);
        ViewerDrive.Convite salvo = ViewerDrive.conviteSalvo(this);
        String atual = salvo == null ? ""
                : "\n\nConvite atual: " + salvo.casa
                        + (salvo.dono.isEmpty() ? ""
                                : " (" + salvo.dono + ")");
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle("Aceitar convite da família")
                .setMessage("O dono da casa convida pelo NV-CAT "
                        + "gravador (Ajustes > Convidar família) "
                        + "para o seu e-mail Google e te manda um "
                        + "código. Cole o código aqui, entre com "
                        + "essa mesma conta Google e as gravações "
                        + "da casa aparecem na nuvem." + atual)
                .setView(campo)
                .setPositiveButton("Aceitar", new android.content
                        .DialogInterface.OnClickListener() {
                    @Override public void onClick(
                            android.content.DialogInterface d, int w) {
                        try {
                            ViewerDrive.Convite cv = ViewerDrive
                                    .aceitarCodigoConvite(
                                            ViewerActivity.this,
                                            campo.getText().toString());
                            toast("Convite aceito: " + cv.casa);
                            atualizarHome();
                            if (ViewerSaf.temPasta(
                                    ViewerActivity.this))
                                carregarFamilia(false);
                            else if (ViewerDrive.loggedIn(
                                    ViewerActivity.this))
                                carregarNuvem(false);
                            else
                                status.setText("Convite guardado. "
                                        + "Agora entre com a conta "
                                        + "Google convidada.");
                        } catch (Exception e) {
                            toast("Código inválido: "
                                    + e.getMessage());
                        }
                    }
                })
                .setNegativeButton("Cancelar", null);
        if (salvo != null)
            b.setNeutralButton("Esquecer convite", new android.content
                    .DialogInterface.OnClickListener() {
                @Override public void onClick(
                        android.content.DialogInterface d, int w) {
                    ViewerDrive.esquecerConvite(ViewerActivity.this);
                    toast("Convite esquecido.");
                    atualizarHome();
                }
            });
        b.show();
    }

    // Plano B3: convidado escolhe a pasta NV-CAT compartilhada
    // no seletor do Android (provedor do Google Drive). A
    // permissao da arvore fica guardada; segmentos novos
    // aparecem ao atualizar, sem escolher de novo.
    private static final int REQ_PASTA_FAMILIA = 4711;

    private void escolherPastaFamilia() {
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle("Escolher pasta da família")
                .setMessage("Para assistir às gravações da casa "
                        + "que compartilharam com você:\n\n"
                        + "Passo 1: toque em \"Abrir app "
                        + "Drive\" e confira a pasta NV-CAT "
                        + "em \"Compartilhados comigo\" "
                        + "(isso sincroniza o Drive). "
                        + "Volte pra ca.\n"
                        + "Passo 2: toque em \"Escolher "
                        + "pasta\". O seletor do Android "
                        + "tenta abrir ja dentro do Drive; "
                        + "selecione a pasta NV-CAT e "
                        + "confirme.\n\n"
                        + "Se abrir o gerenciador local sem "
                        + "o Drive na lista, volte e toque "
                        + "em Escolher pasta de novo: cada "
                        + "tentativa usa um caminho "
                        + "diferente.\n\n"
                        + "É só uma vez: depois as gravações "
                        + "novas aparecem sozinhas ao atualizar."
                        + (diagnosticarProvedorDrive() ? ""
                                : "\n\n⚠ Não achei o provedor "
                                        + "do Google Drive neste "
                                        + "aparelho. Abra o app "
                                        + "Google Drive, confira se "
                                        + "está atualizado e "
                                        + "ativado (Ajustes > "
                                        + "Apps > Google Drive > "
                                        + "Ativar) e tente de novo.")
                        + (ViewerSaf.temPasta(this)
                                ? "\n\nVocê já tem uma pasta "
                                        + "escolhida; escolher "
                                        + "outra troca a casa."
                                : ""))
                .setPositiveButton("Escolher pasta",
                        new android.content.DialogInterface
                                .OnClickListener() {
                    @Override public void onClick(
                            android.content.DialogInterface d,
                            int w) {
                        abrirSeletorPastaFamilia();
                    }
                })
                .setNegativeButton("Cancelar", null);
        if (!ViewerSaf.temPasta(this))
            b.setNeutralButton("Abrir app Drive",
                    new android.content.DialogInterface
                            .OnClickListener() {
                @Override public void onClick(
                        android.content.DialogInterface d,
                        int w) {
                    abrirAppDrive();
                }
            });
        if (ViewerSaf.temPasta(this))
            b.setNeutralButton("Esquecer pasta",
                    new android.content.DialogInterface
                            .OnClickListener() {
                @Override public void onClick(
                        android.content.DialogInterface d, int w) {
                    ViewerSaf.esquecerPasta(ViewerActivity.this);
                    toast("Pasta da família esquecida.");
                    atualizarHome();
                    refreshStatus();
                    if (ViewerDrive.loggedIn(ViewerActivity.this))
                        carregarNuvem(false);
                    else carregarLocal(false);
                }
            });
        b.show();
    }

    // Escada de tentativas (tablet do Christian: DocumentsUI
    // ignorava EXTRA_INITIAL_URI e nem listava o Drive):
    // 1) intent restrita ao pacote do Drive, se alguma
    //    atividade dele resolver OPEN_DOCUMENT_TREE;
    // 2) seletor do sistema com URI inicial de RAIZ do
    //    provedor Drive ("shared" = Compartilhados comigo);
    // 3) seletor normal. Tudo logado p/ diagnostico.
    private static final String DRIVE_PKG =
            "com.google.android.apps.docs";
    private static final String DRIVE_AUTHORITY =
            "com.google.android.apps.docs.storage";

    private Intent intentPastaFamilia() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        return i;
    }

    private void abrirSeletorPastaFamilia() {
        diagnosticarProvedorDrive();
        // 1) Forcar o pacote do Drive, se ele tiver atividade
        //    que responda a OPEN_DOCUMENT_TREE.
        try {
            Intent forcada = intentPastaFamilia();
            forcada.setPackage(DRIVE_PKG);
            ResolveInfo r = getPackageManager().resolveActivity(
                    forcada, PackageManager.MATCH_DEFAULT_ONLY);
            DiagLog.log("Viewer SAF pacote Drive resolve="
                    + (r == null ? "null"
                            : r.activityInfo.packageName + "/"
                                    + r.activityInfo.name));
            if (r != null) {
                startActivityForResult(forcada,
                        REQ_PASTA_FAMILIA);
                DiagLog.log("Viewer SAF caminho=pacote-drive");
                return;
            }
        } catch (Exception e) {
            DiagLog.log("Viewer SAF pacote Drive falhou: " + e);
        }
        // 2) Seletor do sistema + URI inicial de raiz shared.
        try {
            Intent i = intentPastaFamilia();
            if (Build.VERSION.SDK_INT >= 26) {
                // EXTRA_INITIAL_URI pede URI de documento/
                // arvore, nao de raiz: raiz "shared" era
                // ignorada. Document URI faz o DocumentsUI
                // consultar o provedor direto, mesmo sem a
                // raiz na lateral. DocIds virtuais do Drive
                // nao sao publicos: rotaciona candidatos a
                // cada cancelamento (logado).
                String[] candidatos = {
                    "acc=1;doc=shared", "acc=1;doc=root",
                    "acc=0;doc=shared", "acc=0;doc=root",
                    "shared", "root"};
                android.content.SharedPreferences sp =
                        getSharedPreferences("viewer",
                                MODE_PRIVATE);
                int t = sp.getInt("saf_tentativa", 0)
                        % candidatos.length;
                Uri inicial = DocumentsContract
                        .buildDocumentUri(DRIVE_AUTHORITY,
                                candidatos[t]);
                i.putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                        inicial);
                DiagLog.log("Viewer SAF URI inicial doc="
                        + candidatos[t] + " tentativa=" + t);
            }
            ResolveInfo r = getPackageManager().resolveActivity(
                    i, PackageManager.MATCH_DEFAULT_ONLY);
            DiagLog.log("Viewer SAF seletor sistema="
                    + (r == null ? "null"
                            : r.activityInfo.packageName + "/"
                                    + r.activityInfo.name));
            startActivityForResult(i, REQ_PASTA_FAMILIA);
            DiagLog.log("Viewer SAF caminho=sistema+doc-drive");
            return;
        } catch (Exception e) {
            DiagLog.log("Viewer SAF sistema falhou: " + e);
        }
        // 3) Seletor normal, sem extras.
        try {
            startActivityForResult(intentPastaFamilia(),
                    REQ_PASTA_FAMILIA);
            DiagLog.log("Viewer SAF caminho=normal");
        } catch (Exception e) {
            DiagLog.log("Viewer SAF normal falhou: " + e);
            toast("Não consegui abrir o seletor de pastas.");
        }
    }

    // Passo 1 guiado: abre o APP Drive (sincroniza e a
    // pessoa confere a pasta); a permissao em si so vem do
    // seletor SAF no passo 2 - o app Drive nao concede.
    private void abrirAppDrive() {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://drive.google.com"
                            + "/drive/shared-with-me"));
            i.setPackage(DRIVE_PKG);
            startActivity(i);
            DiagLog.log("Viewer SAF abriu app Drive shared");
            return;
        } catch (Exception e) {
            DiagLog.log("Viewer SAF deep link Drive: " + e);
        }
        try {
            Intent launch = getPackageManager()
                    .getLaunchIntentForPackage(DRIVE_PKG);
            if (launch != null) { startActivity(launch); return; }
        } catch (Exception e) {
            DiagLog.log("Viewer SAF launch Drive: " + e);
        }
        toast("Nao consegui abrir o app Google Drive.");
    }

    // O provedor do Drive existe/esta ativo neste aparelho?
    // Se nao, o seletor nunca vai listar o Drive: orientar.
    private boolean diagnosticarProvedorDrive() {
        boolean ok = false;
        try {
            String versao = "?";
            try {
                versao = getPackageManager().getPackageInfo(
                        DRIVE_PKG, 0).versionName;
            } catch (Exception e) { versao = "ausente"; }
            ProviderInfo prov = getPackageManager()
                    .resolveContentProvider(DRIVE_AUTHORITY, 0);
            ok = prov != null && prov.enabled
                    && prov.applicationInfo.enabled;
            DiagLog.log("Viewer SAF diag sdk="
                    + Build.VERSION.SDK_INT
                    + " drive=" + versao
                    + " provedor=" + (prov == null ? "null"
                            : prov.packageName + "/" + prov.name
                                    + " enabled=" + prov.enabled
                                    + " appEnabled="
                                    + prov.applicationInfo.enabled));
        } catch (Exception e) {
            DiagLog.log("Viewer SAF diag falhou: " + e);
        }
        return ok;
    }

    @Override protected void onActivityResult(int requestCode,
            int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PASTA_FAMILIA) return;
        if (resultCode != RESULT_OK || data == null
                || data.getData() == null) {
            DiagLog.log("Viewer SAF seletor cancelado/sem pasta"
                    + " result=" + resultCode);
            android.content.SharedPreferences sp =
                    getSharedPreferences("viewer", MODE_PRIVATE);
            sp.edit().putInt("saf_tentativa",
                    sp.getInt("saf_tentativa", 0) + 1).apply();
            toast("Nenhuma pasta escolhida. Se o Google Drive "
                    + "não apareceu na lista, compartilhe o "
                    + "registro nos Ajustes.");
            return;
        }
        DiagLog.log("Viewer SAF pasta escolhida authority="
                + data.getData().getAuthority());
        try {
            ViewerSaf.guardarPasta(this, data.getData());
            toast("Pasta da família guardada.");
            atualizarHome();
            carregarFamilia(false);
            mostrarAba(1);
        } catch (Exception e) {
            DiagLog.log("Viewer SAF guardar pasta: " + e);
            toast("Não consegui guardar essa pasta. "
                    + "Tente de novo.");
        }
    }

    private void carregarFamilia(final boolean silencioso) {
        if (!silencioso) invalidarPreload("recarregar gravacoes");
        modoNuvem = true;
        cargasEmVoo++;
        // Silencioso com Home ja sincronizada nao volta o
        // botao pro vermelho; se estava em falha, tenta
        // recuperar (vermelho -> verde -> azul).
        final int genSync = silencioso && estadoSyncHome != 3
                ? -1 : iniciarSincronizacaoHome();
        if (!silencioso)
            status.setText("Buscando gravações da família...");
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    final ViewerSaf.Resultado r =
                            ViewerSaf.lerCasa(ViewerActivity.this);
                    ui.post(new Runnable() {
                        @Override public void run() {
                            cargasEmVoo--;
                            if (r == null) {
                                if (!silencioso)
                                    status.setText("Escolha a pasta "
                                            + "da família para ver as "
                                            + "gravações "
                                            + "compartilhadas.");
                                concluirSincronizacaoHome(
                                        genSync, false);
                                return;
                            }
                            int canaisAntes = canais.size();
                            segmentos.clear();
                            segmentos.addAll(r.indice.segmentos);
                            canais.clear();
                            canais.addAll(r.indice.canais);
                            if (canais.isEmpty()) derivarCanais();
                            if (silencioso) {
                                // sem tocar no status da
                                // reproducao em curso
                            } else if (segmentos.isEmpty())
                                status.setText("Pasta da família: "
                                        + "0 segmentos encontrados ("
                                        + r.arquivos + " arquivos "
                                        + "vistos, index="
                                        + (r.achouIndex ? "sim"
                                                : "não")
                                        + "). Confira se escolheu "
                                        + "a pasta NV-CAT em "
                                        + "\"Compartilhados comigo\" "
                                        + "e toque em \"Atualizar "
                                        + "gravações\" nos Ajustes. "
                                        + "Se continuar, compartilhe "
                                        + "o registro nos Ajustes.");
                            else
                                status.setText("Pasta da família: "
                                        + segmentos.size()
                                        + " segmentos · mais "
                                        + "recente "
                                        + new SimpleDateFormat(
                                                "dd/MM HH:mm",
                                                Locale.US).format(
                                                new Date(
                                                r.maisRecenteMs))
                                        + " · atualizado "
                                        + new SimpleDateFormat(
                                                "HH:mm:ss",
                                                Locale.US).format(
                                                new Date())
                                        + (r.mesclados > 0
                                                ? " (" + r.mesclados
                                                + " pelo índice, "
                                                + "provedor "
                                                + "atrasado)"
                                                : "")
                                        + ".");
                            mostrarPresenca(r.presenca);
                            if (silencioso)
                                aplicarAtualizacaoSilenciosa(
                                        canaisAntes);
                            else prepararSelecao();
                            concluirSincronizacaoHome(genSync, true);
                        }
                    });
                } catch (final Exception e) {
                    DiagLog.log("Viewer SAF ler casa: " + e);
                    ui.post(new Runnable() {
                        @Override public void run() {
                            cargasEmVoo--;
                            if (silencioso) {
                                // Mantem lista/timeline atuais;
                                // tenta de novo no proximo
                                // minuto.
                                concluirSincronizacaoHome(
                                        genSync, false);
                                return;
                            }
                            status.setText("Não consegui ler a "
                                    + "pasta da família. Toque em "
                                    + "\"Escolher pasta da "
                                    + "família\" e selecione a "
                                    + "pasta NV-CAT de novo.");
                            concluirSincronizacaoHome(
                                    genSync, false);
                        }
                    });
                }
            }
        }, "viewer-familia").start();
    }

    private void loginClick() {
        if (!ViewerDrive.loginConfigurado()) {
            new AlertDialog.Builder(this)
                    .setTitle("Login Google indisponível")
                    .setMessage("O login com Google está indisponível "
                            + "nesta versão. Você ainda pode ver as "
                            + "gravações deste aparelho.")
                    .setPositiveButton("Entendi", null)
                    .show();
            return;
        }
        if (ViewerDrive.loggedIn(this)) {
            String email = ViewerDrive.accountEmail(this);
            new AlertDialog.Builder(this)
                    .setTitle("Google conectado")
                    .setMessage(email.isEmpty()
                            ? "Você está conectado ao Google."
                            : "Conta conectada: " + email)
                    .setPositiveButton("Trocar de conta",
                            new android.content.DialogInterface
                                    .OnClickListener() {
                        @Override public void onClick(
                                android.content.DialogInterface d,
                                int w) {
                            ViewerDrive.logout(ViewerActivity.this);
                            refreshLoginButtons();
                            refreshStatus();
                            if (!ViewerDrive.iniciarLogin(
                                    ViewerActivity.this))
                                toast("Não consegui abrir o login.");
                        }
                    })
                    .setNegativeButton("Sair",
                            new android.content.DialogInterface
                                    .OnClickListener() {
                        @Override public void onClick(
                                android.content.DialogInterface d,
                                int w) {
                            ViewerDrive.logout(ViewerActivity.this);
                            toast("Saiu do Google.");
                            refreshLoginButtons();
                            refreshStatus();
                            carregarLocal(false);
                        }
                    })
                    .setNeutralButton("Cancelar", null)
                    .show();
            return;
        }
        if (!ViewerDrive.iniciarLogin(this))
            toast("Não consegui abrir o login.");
    }

    // ---------- dados ----------
    private long inicioDoDia(long ms) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(ms);
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    private void carregarNuvem(final boolean silencioso) {
        if (!silencioso) invalidarPreload("recarregar gravacoes");
        modoNuvem = true;
        cargasEmVoo++;
        final int genSync = silencioso && estadoSyncHome != 3
                ? -1 : iniciarSincronizacaoHome();
        if (!silencioso)
            status.setText("Buscando gravações na nuvem...");
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    final ViewerDrive.Indice idx =
                            ViewerDrive.lerIndice(ViewerActivity.this);
                    final ViewerDrive.Presenca pres =
                            ViewerDrive.lerPresenca(ViewerActivity.this);
                    ui.post(new Runnable() {
                        @Override public void run() {
                            cargasEmVoo--;
                            if (idx == null) {
                                if (ViewerSaf.temPasta(
                                        ViewerActivity.this)) {
                                    carregarFamilia(silencioso);
                                    return;
                                }
                                if (!silencioso)
                                status.setText("Conectado, mas as "
                                        + "gravações da casa ainda "
                                        + "não aparecem. Se você foi "
                                        + "convidado(a), toque em "
                                        + "\"Escolher pasta da "
                                        + "família\" e selecione a "
                                        + "pasta NV-CAT "
                                        + "compartilhada.");
                                concluirSincronizacaoHome(
                                        genSync, false);
                                return;
                            }
                            int canaisAntes = canais.size();
                            segmentos.clear();
                            segmentos.addAll(idx.segmentos);
                            canais.clear();
                            canais.addAll(idx.canais);
                            if (canais.isEmpty()) derivarCanais();
                            if (silencioso) {
                            } else if (segmentos.isEmpty()
                                    && !ViewerSaf.temPasta(
                                            ViewerActivity.this))
                                status.setText("Conectado, canais "
                                        + "visíveis, mas 0 segmentos "
                                        + "e nenhuma pasta escolhida "
                                        + "— toque em \"Escolher "
                                        + "pasta da família\" na Home "
                                        + "e selecione a pasta "
                                        + "NV-CAT compartilhada.");
                            else
                                status.setText("Nuvem: "
                                        + segmentos.size()
                                        + " segmento(s)"
                                        + (idx.fuso.isEmpty() ? ""
                                                : " · fuso "
                                                        + idx.fuso));
                            mostrarPresenca(pres);
                            if (silencioso)
                                aplicarAtualizacaoSilenciosa(
                                        canaisAntes);
                            else prepararSelecao();
                            concluirSincronizacaoHome(genSync, true);
                        }
                    });
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        @Override public void run() {
                            cargasEmVoo--;
                            if (!silencioso)
                                status.setText("Erro na nuvem: "
                                        + e.getMessage());
                            concluirSincronizacaoHome(
                                    genSync, false);
                        }
                    });
                }
            }
        }, "viewer-nuvem").start();
    }

    private void mostrarPresenca(ViewerDrive.Presenca p) {
        if (p == null) {
            presenceLabel.setText("");
            atualizarHome();
            return;
        }
        if (p.online && !p.localUrl.isEmpty())
            presenceLabel.setText("Site local ativo em " + p.localUrl
                    + (p.aparelho.isEmpty() ? "" : " (" + p.aparelho + ")"));
        else if (p.needsPassword)
            presenceLabel.setText("Aparelho gravador sem senha do "
                    + "site local (criar no NV-CAT > Ajustes).");
        else
            presenceLabel.setText("Site local desligado no aparelho "
                    + "gravador. Use \"Ativar site local\".");
        atualizarHome();
    }

    private void derivarCanais() {
        java.util.Set<Integer> seen = new java.util.TreeSet<Integer>();
        for (ViewerDrive.Segmento s : segmentos) seen.add(s.canal);
        for (Integer c : seen) {
            ViewerDrive.Canal canal = new ViewerDrive.Canal();
            canal.canal = c;
            canais.add(canal);
        }
    }

    // Modo aparelho: segmentos publicados pelo NV-CAT em
    // Download/Gravacoes NV-CAT/canalNN_.../<dia>/segmentos/*.mp4
    private void carregarLocal(final boolean silencioso) {
        if (!silencioso) invalidarPreload("recarregar gravacoes");
        modoNuvem = false;
        cargasEmVoo++;
        final int genSync = silencioso && estadoSyncHome != 3
                ? -1 : iniciarSincronizacaoHome();
        if (!silencioso)
            status.setText("Lendo gravações deste aparelho...");
        new Thread(new Runnable() {
            @Override public void run() {
              try {
                final List<ViewerDrive.Segmento> out =
                        new ArrayList<ViewerDrive.Segmento>();
                Pattern canalPat = Pattern.compile("canal0*(\\d+)");
                SimpleDateFormat fmt = new SimpleDateFormat(
                        "yyyy-MM-dd_HH-mm-ss", Locale.US);
                for (PublicStorage.Entry e :
                        PublicStorage.querySegments(
                                ViewerActivity.this)) {
                    ViewerDrive.Segmento s = new ViewerDrive.Segmento();
                    Matcher m = canalPat.matcher(e.relPath);
                    s.canal = m.find() ? Integer.parseInt(m.group(1)) : 1;
                    String base = e.name.replace(".mp4", "")
                            .replace(".part", "");
                    try {
                        s.inicioMs = fmt.parse(base).getTime();
                    } catch (Exception ex) {
                        s.inicioMs = e.modifiedMs - 60000;
                    }
                    s.fimMs = s.inicioMs + 60000;
                    s.duracaoMs = 60000;
                    s.bytes = e.size;
                    s.nome = e.name;
                    s.uriLocal = e.uri;
                    s.arquivoLocal = e.file();
                    out.add(s);
                }
                Collections.sort(out,
                        new Comparator<ViewerDrive.Segmento>() {
                            @Override public int compare(
                                    ViewerDrive.Segmento a,
                                    ViewerDrive.Segmento b) {
                                return Long.compare(a.inicioMs,
                                        b.inicioMs);
                            }
                        });
                ui.post(new Runnable() {
                    @Override public void run() {
                        cargasEmVoo--;
                        int canaisAntes = canais.size();
                        segmentos.clear();
                        segmentos.addAll(out);
                        canais.clear();
                        derivarCanais();
                        if (!silencioso)
                        status.setText(out.isEmpty()
                                ? "Nenhum segmento do NV-CAT neste "
                                        + "aparelho (Download/Gravações "
                                        + "NV-CAT)."
                                : "Neste aparelho: " + out.size()
                                        + " segmento(s).");
                        if (!silencioso) presenceLabel.setText("");
                        if (silencioso)
                            aplicarAtualizacaoSilenciosa(
                                    canaisAntes);
                        else prepararSelecao();
                        concluirSincronizacaoHome(genSync, true);
                    }
                });
              } catch (final Exception e) {
                ui.post(new Runnable() {
                    @Override public void run() {
                        cargasEmVoo--;
                        if (!silencioso)
                            status.setText("Erro lendo este "
                                    + "aparelho: " + e.getMessage());
                        concluirSincronizacaoHome(genSync, false);
                    }
                });
              }
            }
        }, "viewer-local").start();
    }

    // Aplica a lista nova do auto-refresh sem atrapalhar:
    // canal/dia/playhead/zoom/janela ficam onde estavam,
    // o player segue no segmento atual (proximoSegmento
    // casa por canal+inicio, nao por objeto) e o preload
    // nao e invalidado. So as faixas da timeline crescem
    // e os contadores da Home acompanham.
    private void aplicarAtualizacaoSilenciosa(
            int canaisAntes) {
        if (canais.size() != canaisAntes) renderCanais();
        if (timeline != null
                && timeline.getDayStart() == diaAtualMs) {
            List<TimelineMath.Band> bands =
                    new ArrayList<TimelineMath.Band>();
            for (ViewerDrive.Segmento seg : segmentosDoDia())
                bands.add(new TimelineMath.Band(
                        seg.inicioMs, seg.fimMs, false));
            timeline.updateBands(bands);
        }
        atualizarHome();
    }

    private void prepararSelecao() {
        if (!canais.isEmpty()) {
            boolean existe = false;
            for (ViewerDrive.Canal c : canais)
                if (c.canal == canalAtual) existe = true;
            if (!existe) canalAtual = canais.get(0).canal;
        }
        if (!segmentos.isEmpty()) {
            ViewerDrive.Segmento ultimo = null;
            for (ViewerDrive.Segmento s : segmentos)
                if (s.canal == canalAtual) ultimo = s;
            if (ultimo != null) {
                diaAtualMs = inicioDoDia(ultimo.inicioMs);
                playheadMs = ultimo.inicioMs;
            }
        }
        renderCanais();
        atualizarBotaoDia();
        aplicarTimeline(TimelineMath.ZOOM_LEVELS[2]);
        atualizarRelogio();
        atualizarHome();
    }

    private void renderCanais() {
        if (channelRow == null) return;
        channelRow.removeAllViews();
        for (final ViewerDrive.Canal c : canais) {
            boolean ativo = c.canal == canalAtual;
            Button b = pill("Canal " + c.canal
                    + (c.nome.isEmpty() ? "" : " · " + c.nome),
                    ativo ? Color.BLACK : SOFT_BLUE,
                    ativo ? Color.WHITE : INK);
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    canalAtual = c.canal;
                    invalidarPreload("troca de canal");
                    pararPlayer();
                    ViewerDrive.Segmento ultimo = null;
                    for (ViewerDrive.Segmento s : segmentosDoDia())
                        ultimo = s;
                    if (ultimo != null) playheadMs = ultimo.inicioMs;
                    renderCanais();
                    aplicarTimeline(timeline.getWindowDur());
                    atualizarRelogio();
                }
            });
            addSpaced(channelRow, b);
        }
    }

    private List<ViewerDrive.Segmento> segmentosDoDia() {
        List<ViewerDrive.Segmento> out =
                new ArrayList<ViewerDrive.Segmento>();
        long fim = diaAtualMs + 86400000L;
        for (ViewerDrive.Segmento s : segmentos)
            if (s.canal == canalAtual && s.fimMs > diaAtualMs
                    && s.inicioMs < fim) out.add(s);
        return out;
    }

    private void aplicarTimeline(long windowDur) {
        if (timeline == null) return;
        List<TimelineMath.Band> bands =
                new ArrayList<TimelineMath.Band>();
        for (ViewerDrive.Segmento s : segmentosDoDia())
            bands.add(new TimelineMath.Band(s.inicioMs, s.fimMs, false));
        long ws = playheadMs - windowDur / 2;
        timeline.setData(diaAtualMs, bands, ws, windowDur, playheadMs);
    }

    private void atualizarBotaoDia() {
        if (root == null) return;
        Button b = (Button) root.findViewById(1001);
        if (b != null) b.setText(new SimpleDateFormat(
                "dd/MM/yyyy", Locale.US).format(new Date(diaAtualMs)));
    }

    private void trocarDia(long diaMs) {
        diaAtualMs = inicioDoDia(diaMs);
        invalidarPreload("troca de dia");
        pararPlayer();
        List<ViewerDrive.Segmento> doDia = segmentosDoDia();
        playheadMs = doDia.isEmpty() ? diaAtualMs
                : doDia.get(doDia.size() - 1).inicioMs;
        atualizarBotaoDia();
        aplicarTimeline(timeline.getWindowDur());
        atualizarRelogio();
        if (doDia.isEmpty())
            toast("Nenhuma gravação neste dia para esta câmera.");
    }

    private void escolherDia() {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(diaAtualMs);
        new DatePickerDialog(this,
                new DatePickerDialog.OnDateSetListener() {
                    @Override public void onDateSet(
                            android.widget.DatePicker v,
                            int ano, int mes, int dia) {
                        Calendar n = Calendar.getInstance();
                        n.set(ano, mes, dia, 0, 0, 0);
                        n.set(Calendar.MILLISECOND, 0);
                        trocarDia(n.getTimeInMillis());
                    }
                }, c.get(Calendar.YEAR), c.get(Calendar.MONTH),
                c.get(Calendar.DAY_OF_MONTH)).show();
    }

    private void atualizarRelogio() {
        if (clockLabel == null) return;
        clockLabel.setText(new SimpleDateFormat("HH:mm:ss", Locale.US)
                .format(new Date(playheadMs)));
    }

    // ---------- reproducao ----------
    private void togglePlay() {
        if (carregandoImagem) return;
        if (player != null && player.isPlaying()) {
            player.pause();
            tocando = false;
            atualizarBotoesReproducao();
            return;
        }
        if (player != null && player.isPaused()) {
            player.resume();
            tocando = true;
            atualizarBotoesReproducao();
            if (atual != null) acompanharPlayhead(atual);
            return;
        }
        buscarHorario(playheadMs);
    }

    private void pararPlayer() {
        carregandoSeq++;
        if (player != null) {
            player.release();
            player = null;
        }
        atual = null;
        tocando = false;
        carregandoImagem = false;
        // Troca de canal/dia volta p/ a tela preta com o
        // texto; reconstrucao p/ retomar (girar/tela cheia)
        // nao, pois vai reproduzir de novo em seguida.
        if (retomarSeg == null) aguardandoPlay = true;
        atualizarPlaceholderVideo();
        atualizarBotoesReproducao();
    }

    private void buscarHorario(long epochMs) {
        ViewerDrive.Segmento alvo = null;
        for (ViewerDrive.Segmento s : segmentos) {
            if (s.canal != canalAtual) continue;
            if (epochMs >= s.inicioMs && epochMs < s.fimMs) {
                alvo = s;
                break;
            }
            if (s.inicioMs > epochMs) { alvo = s; break; }
        }
        if (alvo == null) {
            toast("Sem gravação neste horário.");
            return;
        }
        long offset = Math.max(0, epochMs - alvo.inicioMs);
        if (offset >= alvo.duracaoMs) offset = 0;
        reproduzir(alvo, offset);
    }

    // ---------- pre-carregamento do proximo segmento ----------
    private static boolean mesmoSegmento(ViewerDrive.Segmento a,
                                         ViewerDrive.Segmento b) {
        return a != null && b != null && a.canal == b.canal
                && a.inicioMs == b.inicioMs;
    }

    private static String chaveSegmento(ViewerDrive.Segmento seg) {
        return seg.canal + "@" + seg.inicioMs;
    }

    // Proximo segmento do mesmo canal (o mesmo do avanco
    // automatico; atravessa meia-noite/dia se for o seguinte).
    // Por canal+inicio, nao por identidade: vale mesmo se a
    // lista foi recarregada e o objeto atual e antigo.
    private ViewerDrive.Segmento proximoSegmento(
            ViewerDrive.Segmento seg) {
        ViewerDrive.Segmento prox = null;
        for (ViewerDrive.Segmento s : segmentos) {
            if (s.canal != seg.canal
                    || s.inicioMs <= seg.inicioMs) continue;
            if (prox == null || s.inicioMs < prox.inicioMs)
                prox = s;
        }
        return prox;
    }

    // Esquece o preload corrente (troca de canal/dia, seek
    // longe, recarregar gravacoes, fechar). Download/copia ja
    // em voo nao e cancelado (HTTP/SAF sem cancelamento
    // limpo): termina p/ o cache, mas o resultado nao vira
    // preloadArquivo; buscasEmVoo continua deduplicando quem
    // pedir o mesmo segmento nesse meio-tempo.
    private void invalidarPreload(String motivo) {
        synchronized (arquivoLock) {
            if (preloadDe == null && preloadAlvo == null) return;
            preloadGeracao++;
            preloadDe = null;
            preloadAlvo = null;
            preloadArquivo = null;
            preloadFalhou = false;
        }
        DiagLog.log("Viewer preload invalidado: " + motivo);
    }

    // Chamado a cada tick do relogio (500ms) e ao iniciar o
    // player: faltando <=25s de relogio p/ acabar o segmento
    // (em 2x/4x o limiar sobe p/ garantir ~25s reais de
    // download; em 0,5x/1x e exatamente 25s de relogio),
    // dispara UMA vez o download/copia do proximo p/ o cache.
    // Pausado nao dispara; o que ja esta em voo termina.
    private void talvezPrecarregar(final ViewerDrive.Segmento seg) {
        if (!tocando || player == null || atual != seg) return;
        long restanteRelogioMs = seg.fimMs - playheadMs;
        long limiarMs = Math.max(PRELOAD_RESTANTE_MS,
                (long) (PRELOAD_RESTANTE_MS * velocidade));
        if (restanteRelogioMs > limiarMs) return;
        final ViewerDrive.Segmento prox;
        final int geracao;
        synchronized (arquivoLock) {
            // Par (atual -> proximo) ja tentado: em andamento,
            // pronto, falhou ou sem proximo. Nao redispara.
            if (mesmoSegmento(preloadDe, seg)) return;
            prox = proximoSegmento(seg);
            preloadDe = seg;
            preloadAlvo = prox;
            preloadArquivo = null;
            preloadFalhou = false;
            geracao = preloadGeracao;
        }
        if (prox == null) return;
        // Ja esta no aparelho/cache (modo local, sessao
        // anterior, seek de volta): pronto sem thread/rede.
        File jaTem = ViewerDrive.arquivoValido(prox,
                prox.arquivoLocal) ? prox.arquivoLocal
                : ViewerDrive.arquivoCache(this, prox);
        if (ViewerDrive.arquivoValido(prox, jaTem)) {
            jaTem.setLastModified(System.currentTimeMillis());
            synchronized (arquivoLock) {
                if (geracao == preloadGeracao
                        && mesmoSegmento(preloadAlvo, prox))
                    preloadArquivo = jaTem;
            }
            prox.arquivoLocal = jaTem;
            DiagLog.log("Viewer preload pronto (cache) canal="
                    + prox.canal + " inicio=" + prox.inicioMs);
            return;
        }
        DiagLog.log("Viewer preload inicio canal=" + prox.canal
                + " inicio=" + prox.inicioMs + " restanteRelogioMs="
                + restanteRelogioMs + " velocidade=" + velocidade);
        Thread preloadThread = new Thread(new Runnable() {
            @Override public void run() {
                long t0 = System.currentTimeMillis();
                try {
                    File arquivo = obterArquivo(prox, false);
                    if (!ViewerDrive.arquivoValido(prox, arquivo))
                        throw new Exception(
                                "sem arquivo p/ pre-carregar");
                    prox.arquivoLocal = arquivo;
                    boolean vigente;
                    synchronized (arquivoLock) {
                        vigente = geracao == preloadGeracao
                                && mesmoSegmento(preloadAlvo, prox);
                        if (vigente) preloadArquivo = arquivo;
                    }
                    DiagLog.log("Viewer preload pronto canal="
                            + prox.canal + " inicio=" + prox.inicioMs
                            + " bytes=" + arquivo.length() + " ms="
                            + (System.currentTimeMillis() - t0)
                            + (vigente ? ""
                                    : " (invalidado, ficou no cache)"));
                } catch (Exception e) {
                    // Silencioso na tela: reproduzir() tenta de
                    // novo e ai sim mostra o erro, se repetir.
                    synchronized (arquivoLock) {
                        if (geracao == preloadGeracao
                                && mesmoSegmento(preloadAlvo, prox))
                            preloadFalhou = true;
                    }
                    DiagLog.log("Viewer preload falhou canal="
                            + prox.canal + " inicio=" + prox.inicioMs
                            + " erro=" + e.getMessage());
                }
            }
        }, "viewer-preload");
        // Preload baixa ~7MB durante a reproducao: prioridade
        // minima p/ nao disputar CPU/rede com decoder e pacing.
        preloadThread.setPriority(Thread.MIN_PRIORITY);
        preloadThread.start();
    }

    // Obtem o arquivo local do segmento deduplicando buscas
    // simultaneas do mesmo canal+inicio (preload x
    // reproduzir): quem chega depois entra na busca em voo em
    // vez de baixar/copiar de novo. podeRetentar=true
    // (reproduzir): se a busca alheia falhar, faz uma
    // tentativa propria, como antes do preload existir.
    // Fora da UI thread (espera/download bloqueantes).
    private File obterArquivo(ViewerDrive.Segmento seg,
                              boolean podeRetentar)
            throws Exception {
        String chave = chaveSegmento(seg);
        boolean jaRetentou = false;
        while (true) {
            BuscaArquivo busca;
            boolean criador;
            synchronized (arquivoLock) {
                busca = buscasEmVoo.get(chave);
                if (busca == null) {
                    busca = new BuscaArquivo();
                    buscasEmVoo.put(chave, busca);
                    criador = true;
                } else {
                    criador = false;
                }
            }
            if (!criador) {
                synchronized (arquivoLock) {
                    while (!busca.concluida) arquivoLock.wait();
                }
                if (ViewerDrive.arquivoValido(seg, busca.arquivo)
                        || (busca.arquivo != null
                                && busca.arquivo.isFile()))
                    return busca.arquivo;
                if (!podeRetentar || jaRetentou) {
                    if (busca.erro != null) throw busca.erro;
                    return busca.arquivo;
                }
                jaRetentou = true;
                continue;
            }
            try {
                busca.arquivo = baixarOuCopiar(seg);
                return busca.arquivo;
            } catch (Exception e) {
                busca.erro = e;
                throw e;
            } finally {
                synchronized (arquivoLock) {
                    busca.concluida = true;
                    if (buscasEmVoo.get(chave) == busca)
                        buscasEmVoo.remove(chave);
                    arquivoLock.notifyAll();
                }
            }
        }
    }

    // Baixa (Drive) ou copia (SAF familia) o segmento p/ o
    // cache; reusa arquivo valido ja presente sem rede nem
    // revarredura da arvore. Modo local: arquivo direto do
    // aparelho. Sem arquivo local possivel, devolve o que ha
    // (null/invalido) p/ o player tentar pela Uri, como antes.
    private File baixarOuCopiar(ViewerDrive.Segmento seg)
            throws Exception {
        File cache = ViewerDrive.arquivoCache(this, seg);
        if (ViewerDrive.arquivoValido(seg, cache)) {
            cache.setLastModified(System.currentTimeMillis());
            return cache;
        }
        File arquivo = seg.arquivoLocal;
        if (ViewerDrive.arquivoValido(seg, arquivo))
            return arquivo;
        if (modoNuvem || arquivo == null || !arquivo.isFile()) {
            if (ViewerSaf.temPasta(this)) {
                // Familia: arquivo da arvore primeiro; segmento
                // so do indice -> revarre procurando o .mp4
                // (provedor atrasado).
                if (seg.uriLocal == null)
                    seg.uriLocal = ViewerSaf.procurarSegmento(
                            this, seg);
                if (seg.uriLocal != null
                        && "content".equals(
                                seg.uriLocal.getScheme()))
                    arquivo = ViewerSaf.copiarSegmento(this, seg);
            }
            if ((arquivo == null || !arquivo.isFile())
                    && !seg.fileId.isEmpty())
                arquivo = ViewerDrive.baixarSegmento(this, seg);
        }
        return arquivo;
    }

    private void reproduzir(final ViewerDrive.Segmento seg,
                            final long offsetMs) {
        // Seek longe (outro segmento que nao e o atual, nem o
        // proximo/pre-carregado, nem volta p/ o segmento do
        // preload) invalida o preload; avanco automatico,
        // retomar tela cheia e seek dentro/perto mantem.
        if (atual != null && !mesmoSegmento(seg, atual)
                && !mesmoSegmento(seg, preloadAlvo)
                && !mesmoSegmento(seg, preloadDe)
                && !mesmoSegmento(seg, proximoSegmento(atual)))
            invalidarPreload("seek longe");
        final int seq = ++carregandoSeq;
        aguardandoPlay = false;
        carregandoImagem = true;
        atualizarPlaceholderVideo();
        atual = seg;
        playheadMs = seg.inicioMs + offsetMs;
        if (timeline != null) timeline.setPlayhead(playheadMs);
        atualizarRelogio();
        status.setText("Carregando Canal " + seg.canal + " · "
                + new SimpleDateFormat("dd/MM HH:mm:ss", Locale.US)
                        .format(new Date(seg.inicioMs)) + "...");
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    // Reaproveita o pre-carregamento pronto;
                    // se ainda esta em voo, obterArquivo entra
                    // na mesma busca (dedupe); se ele falhou,
                    // tenta de novo aqui e o erro aparece.
                    File arquivo = null;
                    synchronized (arquivoLock) {
                        if (mesmoSegmento(preloadAlvo, seg)
                                && ViewerDrive.arquivoValido(seg,
                                        preloadArquivo))
                            arquivo = preloadArquivo;
                    }
                    if (arquivo != null) {
                        arquivo.setLastModified(
                                System.currentTimeMillis());
                        DiagLog.log("Viewer reproduzir "
                                + "reaproveitou preload canal="
                                + seg.canal + " inicio="
                                + seg.inicioMs);
                    } else {
                        arquivo = obterArquivo(seg, true);
                    }
                    if (ViewerDrive.arquivoValido(seg, arquivo))
                        seg.arquivoLocal = arquivo;
                    final File pronto = arquivo;
                    ui.post(new Runnable() {
                        @Override public void run() {
                            if (seq != carregandoSeq) return;
                            iniciarPlayer(seg, pronto, offsetMs);
                        }
                    });
                } catch (final Exception e) {
                    DiagLog.log("Viewer reproduzir falhou canal="
                            + seg.canal + " inicio=" + seg.inicioMs
                            + " fileId=" + !seg.fileId.isEmpty()
                            + " erro=" + e.getMessage());
                    ui.post(new Runnable() {
                        @Override public void run() {
                            if (seq != carregandoSeq) return;
                            carregandoImagem = false;
                            aguardandoPlay = true;
                            atualizarPlaceholderVideo();
                            status.setText("Não consegui tocar "
                                    + "este segmento: "
                                    + e.getMessage());
                            toast("Não consegui tocar este "
                                    + "segmento. Veja o status.");
                        }
                    });
                }
            }
        }, "viewer-download").start();
    }

    private void iniciarPlayer(final ViewerDrive.Segmento seg,
                               File arquivo, long offsetMs) {
        if (surface == null) {
            carregandoImagem = false;
            aguardandoPlay = true;
            atualizarPlaceholderVideo();
            toast("Aguarde a tela de vídeo preparar.");
            return;
        }
        if (player != null) player.release();
        SegmentPlayer.Listener listener = new SegmentPlayer.Listener() {
            @Override public void onPrepared(long dur, int w, int h) {
                status.setText("Canal " + seg.canal + " · "
                        + new SimpleDateFormat("dd/MM HH:mm", Locale.US)
                                .format(new Date(seg.inicioMs)));
            }
            @Override public void onPreparing(boolean preparing) {
                if (preparing) {
                    status.setText("Preparando imagem...");
                } else {
                    // Primeiro quadro pronto (botao em
                    // Pausar, ou pausado retomando): revela.
                    carregandoImagem = false;
                    atualizarPlaceholderVideo();
                }
            }
            @Override public void onError(String friendly) {
                carregandoImagem = false;
                aguardandoPlay = true;
                atualizarPlaceholderVideo();
                status.setText(friendly);
            }
            @Override public void onCompletion() {
                // Avanco automatico para o proximo segmento
                // (o mesmo que o preload pre-carregou).
                ViewerDrive.Segmento prox = proximoSegmento(atual != null ? atual : seg);
                if (prox != null) reproduzir(prox, 0);
                else {
                    tocando = false;
                    carregandoImagem = false;
                    aguardandoPlay = true;
                    atualizarPlaceholderVideo();
                    atualizarBotoesReproducao();
                    status.setText("Fim das gravações deste canal.");
                }
            }
        };
        player = (arquivo != null && arquivo.isFile())
                ? new SegmentPlayer(arquivo, surface, listener)
                : new SegmentPlayer(this, seg.arquivoLocal,
                        seg.uriLocal, surface, listener);
        player.setSpeed(velocidade);
        // Emenda gapless: proximo segmento entra no mesmo
        // decoder; sem arquivo pronto, fallback EOS antigo.
        player.setNextProvider(new SegmentPlayer.NextProvider() {
            @Override public SegmentPlayer.Next nextAfter(File cur) {
                ViewerDrive.Segmento prox = atual == null ? null
                        : proximoSegmento(atual);
                if (prox == null) return null;
                File arq = null;
                synchronized (arquivoLock) {
                    if (mesmoSegmento(preloadAlvo, prox))
                        arq = preloadArquivo;
                }
                if (!ViewerDrive.arquivoValido(prox, arq)) {
                    try { arq = obterArquivo(prox, false); }
                    catch (Exception e) { return null; }
                }
                if (!ViewerDrive.arquivoValido(prox, arq))
                    return null;
                prox.arquivoLocal = arq;
                return new SegmentPlayer.Next(arq, null,
                        prox.inicioMs, prox);
            }
            @Override public void onSpliced(SegmentPlayer.Next nx) {
                atual = (ViewerDrive.Segmento) nx.tag;
                playheadMs = atual.inicioMs;
                status.setText("Canal " + atual.canal + " \u00b7 "
                        + new SimpleDateFormat("dd/MM HH:mm",
                                Locale.US).format(
                                        new Date(atual.inicioMs)));
                acompanharPlayhead(atual);
                talvezPrecarregar(atual);
            }
        }, seg.inicioMs);
        if (offsetMs > 0) player.seekToMs(offsetMs);
        player.start();
        if (pausarAoIniciar) {
            pausarAoIniciar = false;
            player.pause();
            tocando = false;
        } else {
            tocando = true;
        }
        atualizarBotoesReproducao();
        acompanharPlayhead(seg);
        // Seek/retomar ja perto do fim: nao espera o 1o tick.
        talvezPrecarregar(seg);
    }

    private int acompanharSeq;
    private void acompanharPlayhead(final ViewerDrive.Segmento seg) {
        final int seq = ++acompanharSeq;
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                if (seq != acompanharSeq) return;
                if (player == null || atual != seg) return;
                playheadMs = seg.inicioMs + player.positionMs();
                if (timeline != null)
                    timeline.setPlayhead(playheadMs);
                atualizarRelogio();
                talvezPrecarregar(seg);
                if (tocando) {
                    acompanharSeq--;
                    acompanharPlayhead(seg);
                }
            }
        }, 500);
    }

    @Override protected void onDestroy() {
        ui.removeCallbacks(autoRefreshRunnable);
        autoRefreshAgendado = false;
        if (shutter != null) {
            try { shutter.release(); } catch (Exception ignored) {}
            shutter = null;
        }
        invalidarPreload("fechar");
        pararPlayer();
        pararGaleriaPlayer(false);
        super.onDestroy();
    }

    // ---------- foto / trecho / galeria ----------
    private android.media.MediaActionSound shutter;

    private void somFoto() {
        try {
            if (shutter == null) {
                shutter = new android.media.MediaActionSound();
                shutter.load(
                        android.media.MediaActionSound.SHUTTER_CLICK);
            }
            shutter.play(
                    android.media.MediaActionSound.SHUTTER_CLICK);
        } catch (Exception ignored) {}
    }

    // Overlay polaroid imprimindo: a animacao SO para quando o
    // arquivo estiver pronto na galeria (publishToGallery
    // retornou item), respeitando o minimo de 1,8s de um ciclo
    // inteiro, igual ao gravador. Tocar enquanto imprime agenda
    // a abertura da galeria para quando ficar pronto, sem abrir
    // antes da hora. Falha no salvamento dispensa a polaroid.
    private static class PolaroidSave {
        FrameLayout overlay;
        PolaroidView polaroid;
        Runnable aoTocar;
        long startedAt;
        boolean pronto;
        boolean sucesso;
        boolean abrirQuandoPronto;
        boolean encerrado;
    }

    private PolaroidSave mostrarPolaroid(final Runnable aoTocar) {
        final PolaroidSave save = new PolaroidSave();
        save.aoTocar = aoTocar;
        save.startedAt = System.currentTimeMillis();
        final FrameLayout overlay = new FrameLayout(this);
        save.overlay = overlay;
        overlay.setBackgroundColor(Color.argb(90, 0, 0, 0));
        final PolaroidView polaroid = new PolaroidView(this);
        save.polaroid = polaroid;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                dp(190), dp(212), Gravity.CENTER);
        overlay.addView(polaroid, lp);
        addContentView(overlay, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        polaroid.startPrinting();
        overlay.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!save.pronto) {
                    save.abrirQuandoPronto = true;
                    toast("Imprimindo\u2026 j\u00e1 abre na "
                            + "Galeria NV-CAT.");
                    return;
                }
                dispensarPolaroid(save);
                if (save.sucesso && save.aoTocar != null)
                    save.aoTocar.run();
            }
        });
        // Seguranca: se o salvamento travar, nao fica para sempre.
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                if (!save.pronto) dispensarPolaroid(save);
            }
        }, 180000);
        return save;
    }

    private void dispensarPolaroid(PolaroidSave save) {
        if (save == null || save.encerrado) return;
        save.encerrado = true;
        if (save.polaroid != null) save.polaroid.stopPrinting();
        if (save.overlay != null
                && save.overlay.getParent() instanceof ViewGroup)
            ((ViewGroup) save.overlay.getParent())
                    .removeView(save.overlay);
    }

    // Chamado na thread de UI quando o arquivo ja esta publicado
    // na galeria (sucesso) ou o salvamento falhou.
    private void concluirPolaroid(final PolaroidSave save,
            final boolean sucesso) {
        if (save == null || save.encerrado || save.pronto) return;
        long elapsed = System.currentTimeMillis() - save.startedAt;
        if (elapsed < 1800) {
            ui.postDelayed(new Runnable() {
                @Override public void run() {
                    concluirPolaroid(save, sucesso);
                }
            }, 1800 - elapsed);
            return;
        }
        save.pronto = true;
        save.sucesso = sucesso;
        if (!sucesso) {
            dispensarPolaroid(save);
            return;
        }
        if (save.abrirQuandoPronto) {
            dispensarPolaroid(save);
            if (save.aoTocar != null) save.aoTocar.run();
            return;
        }
        if (save.overlay == null
                || save.overlay.getParent() == null) return;
        save.polaroid.stopPrinting();
        save.overlay.removeAllViews();
        ImageView icon = new ImageView(ViewerActivity.this);
        icon.setImageResource(R.drawable.ic_galeria);
        save.overlay.addView(icon, new FrameLayout.LayoutParams(
                dp(72), dp(72), Gravity.CENTER));
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                dispensarPolaroid(save);
            }
        }, 1400);
    }

    private void abrirGaleriaAposSalvar() {
        if (telaCheia) {
            abaAtual = 2;
            sairTelaCheia();
        } else {
            mostrarAba(2);
        }
    }

    private void tirarFoto() {
        if (atual == null) {
            toast("Reproduza uma gravação primeiro.");
            return;
        }
        Bitmap bmp = texture.getBitmap();
        if (bmp == null) {
            toast("Sem imagem para fotografar ainda.");
            return;
        }
        somFoto();
        final PolaroidSave polaroidFoto =
                mostrarPolaroid(new Runnable() {
            @Override public void run() {
                abrirGaleriaAposSalvar();
            }
        });
        final Bitmap foto = Watermark.applyToPhoto(bmp, this);
        final long quando = playheadMs;
        final int canal = canalAtual;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    String nome = "foto_canal" + canal + "_"
                            + new SimpleDateFormat(
                                    "yyyy-MM-dd_HH-mm-ss", Locale.US)
                                    .format(new Date(quando)) + ".jpg";
                    File tmp = new File(getCacheDir(), nome);
                    FileOutputStream os = new FileOutputStream(tmp);
                    foto.compress(Bitmap.CompressFormat.JPEG, 92, os);
                    os.close();
                    final PublicStorage.GalleryItem item =
                            PublicStorage.publishToGallery(
                                    ViewerActivity.this, tmp, false);
                    ui.post(new Runnable() {
                        @Override public void run() {
                            concluirPolaroid(polaroidFoto,
                                    item != null);
                            toast(item != null
                                    ? "Foto salva na Galeria NV-CAT."
                                    : "Não consegui salvar a foto.");
                        }
                    });
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        @Override public void run() {
                            concluirPolaroid(polaroidFoto, false);
                            toast("Erro na foto: " + e.getMessage());
                        }
                    });
                }
            }
        }, "viewer-foto").start();
    }

    private void trechoClick() {
        if (trechoInicioMs < 0) {
            trechoInicioMs = playheadMs;
            atualizarBotoesReproducao();
            toast("Início do trecho em " + new SimpleDateFormat(
                    "HH:mm:ss", Locale.US)
                    .format(new Date(trechoInicioMs))
                    + ". Avance e marque o fim.");
            return;
        }
        long inicio = trechoInicioMs;
        long fim = playheadMs;
        trechoInicioMs = -1;
        atualizarBotoesReproducao();
        if (fim <= inicio) {
            toast("O fim precisa ser depois do início.");
            return;
        }
        exportarTrecho(inicio, fim);
    }

    private byte[] lerBytesSegmento(ViewerDrive.Segmento s)
            throws Exception {
        File f = s.arquivoLocal;
        if ((f == null || !f.isFile()) && !s.fileId.isEmpty())
            f = ViewerDrive.baixarSegmento(this, s);
        if ((f == null || !f.isFile()) && s.uriLocal != null
                && ViewerSaf.temPasta(this))
            f = ViewerSaf.copiarSegmento(this, s);
        InputStream in;
        if (f != null && f.isFile())
            in = new java.io.FileInputStream(f);
        else if (s.uriLocal != null)
            in = getContentResolver().openInputStream(s.uriLocal);
        else return null;
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        in.close();
        return bos.toByteArray();
    }

    // Trecho: junta os segmentos do intervalo com Fmp4.Writer
    // (mesmo sistema do NV-CAT), marca d'agua so-logo e publica
    // em Movies/NV-CAT (galeria).
    private void exportarTrecho(final long inicioMs, final long fimMs) {
        status.setText("Gerando trecho...");
        final PolaroidSave polaroidTrecho =
                mostrarPolaroid(new Runnable() {
            @Override public void run() {
                abrirGaleriaAposSalvar();
            }
        });
        final int canal = canalAtual;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    List<ViewerDrive.Segmento> segs =
                            new ArrayList<ViewerDrive.Segmento>();
                    for (ViewerDrive.Segmento s : segmentos)
                        if (s.canal == canal && s.fimMs > inicioMs
                                && s.inicioMs < fimMs) segs.add(s);
                    if (segs.isEmpty())
                        throw new Exception("sem segmentos no trecho");
                    String nome = "trecho_canal" + canal + "_"
                            + new SimpleDateFormat(
                                    "yyyy-MM-dd_HH-mm-ss", Locale.US)
                                    .format(new Date(inicioMs))
                            + "_a_" + new SimpleDateFormat(
                                    "HH-mm-ss", Locale.US)
                                    .format(new Date(fimMs)) + ".mp4";
                    File staging = new File(getCacheDir(), nome);
                    Fmp4.Writer writer = null;
                    long outPtsUs = 0;
                    long firstClock = -1;
                    boolean started = false;
                    for (ViewerDrive.Segmento seg : segs) {
                        byte[] data = lerBytesSegmento(seg);
                        Fmp4.Info info = data == null ? null
                                : Fmp4.parse(data);
                        if (info == null || !info.playable()) continue;
                        Fmp4.fixBrokenTiming(info);
                        if (writer == null) {
                            HevcConfig cfg =
                                    HevcConfig.configFromAnnexB(
                                            info.csd, info.hevc);
                            if (!cfg.complete(info.hevc))
                                throw new Exception(
                                        "config do vídeo incompleta");
                            writer = info.audioRate > 0
                                    ? new Fmp4.Writer(staging,
                                            info.hevc, cfg.vps, cfg.sps,
                                            cfg.pps, info.width,
                                            info.height, info.audioRate,
                                            info.audioChannels,
                                            info.audioAsc)
                                    : new Fmp4.Writer(staging,
                                            info.hevc, cfg.vps, cfg.sps,
                                            cfg.pps, info.width,
                                            info.height);
                        }
                        int first = 0;
                        if (!started) {
                            first = -1;
                            for (int i = 0;
                                    i < info.samples.size(); i++) {
                                Fmp4.Sample sm = info.samples.get(i);
                                long clock = seg.inicioMs
                                        + sm.ptsUs / 1000;
                                if (sm.key && clock <= inicioMs)
                                    first = i;
                                if (clock > inicioMs) break;
                            }
                            if (first < 0) {
                                for (int i = 0;
                                        i < info.samples.size(); i++) {
                                    Fmp4.Sample sm =
                                            info.samples.get(i);
                                    if (sm.key && seg.inicioMs
                                            + sm.ptsUs / 1000
                                            >= inicioMs) {
                                        first = i;
                                        break;
                                    }
                                }
                            }
                            if (first < 0) continue;
                        }
                        int ai = 0;
                        for (int i = first;
                                i < info.samples.size(); i++) {
                            Fmp4.Sample sm = info.samples.get(i);
                            long clock = seg.inicioMs + sm.ptsUs / 1000;
                            if (clock > fimMs) break;
                            byte[] frame = Fmp4.sampleToAnnexB(
                                    data, sm, info.hevc);
                            if (frame.length == 0) continue;
                            if (firstClock < 0) firstClock = clock;
                            writer.writeSample(frame, outPtsUs, sm.key);
                            started = true;
                            if (writer.hasAudio()) {
                                while (ai < info.audioSamples.size()) {
                                    Fmp4.Sample as =
                                            info.audioSamples.get(ai);
                                    long aClock = seg.inicioMs
                                            + as.ptsUs / 1000;
                                    if (aClock > clock) break;
                                    ai++;
                                    if (aClock < firstClock
                                            || aClock > fimMs) continue;
                                    byte[] aac = new byte[as.size];
                                    System.arraycopy(data, as.offset,
                                            aac, 0, as.size);
                                    writer.writeAudioSample(aac,
                                            (aClock - firstClock) * 1000
                                                    + (as.ptsUs % 1000));
                                }
                            }
                            long durUs = 66666;
                            if (i + 1 < info.samples.size()) {
                                long d = info.samples.get(i + 1).ptsUs
                                        - sm.ptsUs;
                                if (d >= 20000 && d <= 200000)
                                    durUs = d;
                            }
                            outPtsUs += durUs;
                        }
                    }
                    if (writer == null || !started)
                        throw new Exception("trecho vazio");
                    writer.close();
                    File marcado = new File(getCacheDir(),
                            "marcado_" + nome);
                    File publicar = staging;
                    try {
                        if (Watermark.transcodeClip(staging, marcado,
                                ViewerActivity.this)
                                && marcado.isFile()
                                && marcado.length() > 1024) {
                            marcado.renameTo(new File(getCacheDir(),
                                    nome + ".tmp"));
                            new File(getCacheDir(), nome + ".tmp")
                                    .renameTo(staging);
                            publicar = staging;
                        }
                    } catch (Exception ignored) {}
                    final PublicStorage.GalleryItem item =
                            PublicStorage.publishToGallery(
                                    ViewerActivity.this, publicar, true);
                    ui.post(new Runnable() {
                        @Override public void run() {
                            concluirPolaroid(polaroidTrecho,
                                    item != null);
                            status.setText(item != null
                                    ? "Trecho salvo na Galeria NV-CAT."
                                    : "Não consegui salvar o trecho.");
                            toast(item != null
                                    ? "Trecho salvo na galeria."
                                    : "Falha ao salvar trecho.");
                        }
                    });
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        @Override public void run() {
                            concluirPolaroid(polaroidTrecho, false);
                            status.setText("Erro no trecho: "
                                    + e.getMessage());
                        }
                    });
                }
            }
        }, "viewer-trecho").start();
    }

    private void abrirGaleria() {
        status.setText("Abrindo galeria...");
        new Thread(new Runnable() {
            @Override public void run() {
                List<PublicStorage.GalleryItem> tmp;
                try {
                    tmp = PublicStorage.queryGallery(
                            ViewerActivity.this);
                } catch (Exception e) {
                    tmp = new java.util.ArrayList<
                            PublicStorage.GalleryItem>();
                }
                final List<PublicStorage.GalleryItem> itens = tmp;
                ui.post(new Runnable() {
                    @Override public void run() {
                        mostrarGaleria(itens);
                    }
                });
            }
        }, "viewer-galeria").start();
    }

    private void mostrarGaleria(
            final List<PublicStorage.GalleryItem> todos) {
        refreshStatus();
        galeriaTodos = todos;
        final List<PublicStorage.GalleryItem> itens =
                new ArrayList<PublicStorage.GalleryItem>();
        for (PublicStorage.GalleryItem it : todos) {
            if (galeriaFiltro == 1 && it.video) continue;
            if (galeriaFiltro == 2 && !it.video) continue;
            itens.add(it);
        }
        galeriaItens = itens;
        if (galeriaBox == null) return;
        // Detalhe aberto (ex.: girou a tela): reconstroi o
        // detalhe em vez de voltar pra grade. Em tela cheia
        // NAO reconstruir: o player mora no overlay e o
        // detalhe reconstruido o matava (tela preta eterna
        // em "Preparando imagem...", bug 15/12).
        if (galeriaItem != null) {
            for (PublicStorage.GalleryItem c : todos)
                if (c.uri != null && galeriaItem.uri != null
                        && c.uri.equals(galeriaItem.uri))
                    galeriaItem = c;
            if (!galeriaTelaCheia) mostrarDetalheGaleria();
            return;
        }
        galeriaBox.removeAllViews();
        LinearLayout box = galeriaBox;
        LinearLayout head = row();
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_galeria);
        head.addView(icon, new LinearLayout.LayoutParams(dp(40), dp(40)));
        head.addView(text("  Galeria NV-CAT", 22, INK, true));
        box.addView(head);
        box.addView(text(itens.size() + " item(ns) · toque abre "
                + "aqui no app, segurar seleciona", 13, MUTED, false));
        // Seletor Tudo/Fotos/Videos igual ao gravador.
        // Selecionado azul/branco (contraste nos dois temas);
        // nao selecionado card do tema com contorno.
        LinearLayout chips = row();
        String[] rotulos = {"Tudo", "Fotos", "Vídeos"};
        for (int i = 0; i < rotulos.length; i++) {
            final int filtro = i;
            boolean sel = galeriaFiltro == i;
            Button chip = pill(rotulos[i],
                    sel ? BLUE : CARD, sel ? Color.WHITE : INK);
            chip.setTextSize(14);
            chip.setSingleLine(true);
            if (!sel) {
                GradientDrawable bg = round(CARD, 24);
                bg.setStroke(Math.max(1, dp(1)), MUTED);
                chip.setBackground(bg);
            }
            chip.setContentDescription("Mostrar "
                    + rotulos[i].toLowerCase(Locale.US)
                    + " na Galeria NV-CAT"
                    + (sel ? ", selecionado" : ""));
            chip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (galeriaFiltro == filtro) return;
                    galeriaFiltro = filtro;
                    galeriaSelecionando = false;
                    galeriaSelecionados.clear();
                    galeriaSelCount = null;
                    galeriaSelDelete = null;
                    mostrarGaleria(todos);
                }
            });
            LinearLayout.LayoutParams cp =
                    new LinearLayout.LayoutParams(0, dp(46), 1f);
            if (i > 0) cp.leftMargin = dp(8);
            chips.addView(chip, cp);
        }
        box.addView(chips, matchWrap(12));
        if (galeriaSelecionando) barraSelecaoGaleria(box);
        galeriaCelulas.clear();
        galeriaChecks.clear();
        // Colunas pela largura: celular 3, tablet 5-6, TV mais.
        int cols = Math.max(3, larguraDp() / 140);
        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(cols);
        int cellW = Math.max(dp(96),
                (dp(larguraDp()) - dp(64)) / cols);
        for (final PublicStorage.GalleryItem item : itens) {
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setBackground(round(CARD, 12));
            cell.setPadding(dp(6), dp(6), dp(6), dp(6));
            FrameLayout wrap = new FrameLayout(this);
            wrap.setBackgroundColor(isDark()
                    ? Color.rgb(15, 23, 42)
                    : Color.rgb(226, 232, 240));
            final ImageView thumb = new ImageView(this);
            thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            wrap.addView(thumb, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            if (item.video) {
                ImageView badge = new ImageView(this);
                badge.setImageResource(R.drawable.ic_play);
                Drawable bd = badge.getDrawable().mutate();
                bd.setTint(Color.WHITE);
                badge.setImageDrawable(bd);
                badge.setBackground(round(
                        Color.argb(170, 0, 0, 0), 999));
                badge.setPadding(dp(5), dp(5), dp(5), dp(5));
                FrameLayout.LayoutParams bp =
                        new FrameLayout.LayoutParams(dp(30), dp(30));
                bp.gravity = Gravity.BOTTOM | Gravity.LEFT;
                bp.leftMargin = dp(6);
                bp.bottomMargin = dp(6);
                wrap.addView(badge, bp);
            }
            TextView check = text("", 15, Color.WHITE, true);
            check.setGravity(Gravity.CENTER);
            FrameLayout.LayoutParams ckp =
                    new FrameLayout.LayoutParams(dp(28), dp(28));
            ckp.gravity = Gravity.TOP | Gravity.RIGHT;
            ckp.topMargin = dp(6);
            ckp.rightMargin = dp(6);
            wrap.addView(check, ckp);
            if (item.uri != null) {
                galeriaCelulas.put(item.uri.toString(), cell);
                galeriaChecks.put(item.uri.toString(), check);
            }
            estilizarCelulaGaleria(cell, check, item);
            cell.addView(wrap, new LinearLayout.LayoutParams(
                    cellW - dp(20), (cellW - dp(20)) * 7 / 10));
            TextView nome = text((item.video ? "▶ " : "") + item.name,
                    11, INK, false);
            nome.setMaxLines(2);
            cell.addView(nome);
            GridLayout.LayoutParams glp = new GridLayout.LayoutParams();
            glp.setMargins(dp(4), dp(4), dp(4), dp(4));
            grid.addView(cell, glp);
            carregarThumb(item, thumb);
            final TextView checkRef = check;
            cell.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (galeriaSelecionando && item.uri != null) {
                        String key = item.uri.toString();
                        if (galeriaSelecionados.contains(key))
                            galeriaSelecionados.remove(key);
                        else galeriaSelecionados.add(key);
                        estilizarCelulaGaleria(v, checkRef, item);
                        atualizarContagemSelecao();
                    } else {
                        abrirItemGaleria(item);
                    }
                }
            });
            cell.setOnLongClickListener(
                    new View.OnLongClickListener() {
                        @Override public boolean onLongClick(View v) {
                            buzzForte();
                            if (!galeriaSelecionando) {
                                galeriaSelecionando = true;
                                galeriaSelecionados.clear();
                                if (item.uri != null)
                                    galeriaSelecionados.add(
                                            item.uri.toString());
                                mostrarGaleria(todos);
                            } else if (item.uri != null) {
                                String key = item.uri.toString();
                                if (galeriaSelecionados.contains(key))
                                    galeriaSelecionados.remove(key);
                                else galeriaSelecionados.add(key);
                                estilizarCelulaGaleria(v, checkRef,
                                        item);
                                atualizarContagemSelecao();
                            }
                            return true;
                        }
                    });
        }
        box.addView(grid);
        if (itens.isEmpty())
            box.addView(text(galeriaFiltro == 1
                    ? "Nenhuma foto ainda."
                    : galeriaFiltro == 2
                            ? "Nenhum vídeo ainda."
                            : "Nada ainda. Tire uma foto ou salve "
                                    + "um trecho na aba Gravações.",
                    14, MUTED, false), matchWrap(12));
    }

    private void carregarThumb(
            final PublicStorage.GalleryItem item,
            final ImageView thumb) {
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    Bitmap bmp = null;
                    if (item.video) {
                        bmp = ThumbnailUtils.createVideoThumbnail(
                                item.filePath,
                                MediaStore.Video.Thumbnails.MINI_KIND);
                        if (bmp == null && item.uri != null) {
                            android.media.MediaMetadataRetriever mmr =
                                    new android.media
                                            .MediaMetadataRetriever();
                            mmr.setDataSource(ViewerActivity.this,
                                    item.uri);
                            bmp = mmr.getFrameAtTime(0);
                            mmr.release();
                        }
                    } else if (item.uri != null) {
                        InputStream in = getContentResolver()
                                .openInputStream(item.uri);
                        bmp = BitmapFactory.decodeStream(in);
                        if (in != null) in.close();
                    }
                    final Bitmap pronto = bmp;
                    if (pronto != null) ui.post(new Runnable() {
                        @Override public void run() {
                            thumb.setImageBitmap(pronto);
                        }
                    });
                } catch (Exception ignored) {}
            }
        }, "viewer-thumb").start();
    }

    // ---------- Galeria completa (porte do gravador) ----------
    // Toque abre o detalhe dentro do app; tocar na foto/trecho
    // abre tela cheia horizontal; foto com pinca/zoom; trecho
    // no decodificador proprio (SegmentPlayer) com controles
    // -10s/Tocar-Pausar/+10s/barra/tempos. Segurar entra na
    // selecao multipla com vibracao (igual ao gravador):
    // contagem so no topo, sem bola no Apagar.

    private void buzzForte() {
        try {
            android.os.Vibrator v = (android.os.Vibrator)
                    getSystemService(VIBRATOR_SERVICE);
            if (v == null || !v.hasVibrator()) return;
            if (Build.VERSION.SDK_INT >= 26)
                v.vibrate(android.os.VibrationEffect
                        .createOneShot(110,
                                android.os.VibrationEffect
                                        .DEFAULT_AMPLITUDE));
            else v.vibrate(110);
        } catch (Exception ignored) {}
    }

    private void estilizarCelulaGaleria(View cell, TextView check,
            PublicStorage.GalleryItem item) {
        boolean sel = galeriaSelecionando && item.uri != null
                && galeriaSelecionados.contains(item.uri.toString());
        GradientDrawable bg = round(sel ? SOFT_BLUE : CARD, 12);
        bg.setStroke(sel ? Math.max(2, dp(3)) : Math.max(1, dp(1)),
                sel ? BLUE : isDark() ? Color.rgb(51, 65, 85)
                        : Color.rgb(203, 213, 225));
        cell.setBackground(bg);
        if (check != null) {
            check.setVisibility(galeriaSelecionando
                    ? View.VISIBLE : View.GONE);
            check.setText(sel ? "✓" : "");
            GradientDrawable circle = round(sel ? BLUE
                    : Color.argb(200, 255, 255, 255), 999);
            circle.setStroke(Math.max(1, dp(2)), BLUE);
            check.setBackground(circle);
            check.setTextColor(Color.WHITE);
        }
    }

    private void atualizarContagemSelecao() {
        int n = galeriaSelecionados.size();
        if (galeriaSelCount != null)
            galeriaSelCount.setText(n == 1
                    ? "1 selecionado" : n + " selecionados");
        if (galeriaSelDelete != null)
            galeriaSelDelete.setContentDescription(n == 1
                    ? "Apagar 1 item selecionado"
                    : "Apagar " + n + " itens selecionados");
    }

    private void refrescarSelecaoGaleria() {
        if (galeriaItens != null)
            for (PublicStorage.GalleryItem it : galeriaItens) {
                if (it.uri == null) continue;
                View cell = galeriaCelulas.get(it.uri.toString());
                if (cell != null)
                    estilizarCelulaGaleria(cell,
                            galeriaChecks.get(it.uri.toString()), it);
            }
        atualizarContagemSelecao();
    }

    private void sairSelecaoGaleria() {
        galeriaSelecionando = false;
        galeriaSelecionados.clear();
        galeriaSelCount = null;
        galeriaSelDelete = null;
        if (galeriaTodos != null) mostrarGaleria(galeriaTodos);
        else abrirGaleria();
    }

    private void confirmarApagarSelecao() {
        final List<PublicStorage.GalleryItem> doomed =
                new ArrayList<PublicStorage.GalleryItem>();
        if (galeriaItens != null)
            for (PublicStorage.GalleryItem it : galeriaItens)
                if (it.uri != null && galeriaSelecionados
                        .contains(it.uri.toString()))
                    doomed.add(it);
        if (doomed.isEmpty()) {
            toast("Nenhum item selecionado.");
            return;
        }
        int n = doomed.size();
        new AlertDialog.Builder(this)
                .setTitle(n == 1 ? "Apagar 1 item?"
                        : "Apagar " + n + " itens?")
                .setMessage("Apaga da Galeria NV-CAT e da galeria "
                        + "do aparelho. As gravações não são "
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
                                        int ok = 0;
                                        for (PublicStorage.GalleryItem it
                                                : doomed)
                                            if (PublicStorage
                                                    .deleteGalleryItem(
                                                            ViewerActivity.this,
                                                            it))
                                                ok++;
                                        final int done = ok;
                                        ui.post(new Runnable() {
                                            @Override public void run() {
                                                toast(done == doomed.size()
                                                        ? done + (done == 1
                                                                ? " item apagado."
                                                                : " itens apagados.")
                                                        : "Apaguei " + done
                                                                + " de "
                                                                + doomed.size()
                                                                + ".");
                                                galeriaSelecionando = false;
                                                galeriaSelecionados.clear();
                                                galeriaSelCount = null;
                                                galeriaSelDelete = null;
                                                abrirGaleria();
                                            }
                                        });
                                    }
                                }, "viewer-galeria-apagar-lote").start();
                            }
                        })
                .show();
    }

    private void barraSelecaoGaleria(LinearLayout box) {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setBackground(round(SOFT_BLUE, 18));
        bar.setPadding(dp(14), dp(12), dp(14), dp(12));
        box.addView(bar, matchWrap(10));
        galeriaSelCount = text("", 16, INK, true);
        bar.addView(galeriaSelCount);
        Button voltar = pill("Voltar", CARD, INK);
        voltar.setTextSize(12);
        voltar.setContentDescription("Sair do modo de seleção");
        voltar.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                sairSelecaoGaleria();
            }
        });
        Button todas = pill("Selecionar todas", CARD, INK);
        todas.setTextSize(12);
        todas.setContentDescription("Selecionar todas");
        todas.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (galeriaItens != null)
                    for (PublicStorage.GalleryItem it : galeriaItens)
                        if (it.uri != null)
                            galeriaSelecionados.add(it.uri.toString());
                refrescarSelecaoGaleria();
            }
        });
        galeriaSelDelete = pill("Apagar",
                isDark() ? Color.rgb(127, 29, 29) : SOFT_PEACH,
                isDark() ? Color.rgb(254, 202, 202)
                        : Color.rgb(185, 28, 28));
        galeriaSelDelete.setTextSize(12);
        Drawable trash = getResources()
                .getDrawable(R.drawable.ic_trash).mutate();
        trash.setTint(isDark() ? Color.rgb(254, 202, 202)
                : Color.rgb(185, 28, 28));
        trash.setBounds(0, 0, dp(18), dp(18));
        galeriaSelDelete.setCompoundDrawables(trash, null, null, null);
        galeriaSelDelete.setCompoundDrawablePadding(dp(6));
        galeriaSelDelete.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                confirmarApagarSelecao();
            }
        });
        Button[] btns = {voltar, todas, galeriaSelDelete};
        for (Button b : btns) {
            b.setPadding(dp(8), dp(6), dp(8), dp(6));
            b.setMinHeight(dp(46));
            b.setEllipsize(null);
        }
        todas.setSingleLine(false);
        todas.setMaxLines(2);
        LinearLayout row = row();
        row.addView(voltar, new LinearLayout.LayoutParams(
                0, dp(46), 0.8f));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                0, dp(46), 1.4f);
        tp.leftMargin = dp(8);
        row.addView(todas, tp);
        if (larguraDp() >= 360) {
            LinearLayout.LayoutParams dp2 =
                    new LinearLayout.LayoutParams(0, dp(46), 1f);
            dp2.leftMargin = dp(8);
            row.addView(galeriaSelDelete, dp2);
            bar.addView(row, matchWrap(10));
        } else {
            bar.addView(row, matchWrap(10));
            LinearLayout.LayoutParams delLp = matchWrap(8);
            delLp.height = dp(46);
            bar.addView(galeriaSelDelete, delLp);
        }
        atualizarContagemSelecao();
    }

    private void abrirItemGaleria(PublicStorage.GalleryItem item) {
        galeriaItem = item;
        galeriaResumeMs = 0;
        galeriaResumePausado = false;
        galeriaEnded = false;
        mostrarDetalheGaleria();
    }

    private void voltarGaleria() {
        pararGaleriaPlayer(false);
        galeriaItem = null;
        abrirGaleria();
    }

    private void pararGaleriaPlayer(boolean salvarPosicao) {
        galeriaGen++;
        if (galeriaPlayer != null) {
            if (salvarPosicao) {
                galeriaResumeMs = Math.max(0,
                        galeriaPlayer.positionMs());
                galeriaResumePausado = galeriaPlayer.isPaused();
            }
            galeriaPlayer.release();
            galeriaPlayer = null;
        }
    }

    private String fmtTempoGaleria(long ms) {
        long s = Math.max(0, ms / 1000);
        return (s / 60) + ":" + String.format(Locale.US, "%02d", s % 60);
    }

    private String fmtTamanhoGaleria(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024)
            return String.format(Locale.US, "%.0f KB", bytes / 1024f);
        return String.format(Locale.US, "%.1f MB",
                bytes / (1024f * 1024f));
    }

    // Foto em alta resolucao com amostragem (zoom nao borra,
    // sem estourar memoria em aparelho fraco).
    private void carregarFotoGaleria(final ImageView img,
            final PublicStorage.GalleryItem item, final int targetPx) {
        final String key = item.uri + "#" + targetPx;
        img.setTag(key);
        new Thread(new Runnable() {
            @Override public void run() {
                Bitmap bmp = null;
                try {
                    BitmapFactory.Options bounds =
                            new BitmapFactory.Options();
                    bounds.inJustDecodeBounds = true;
                    InputStream in = getContentResolver()
                            .openInputStream(item.uri);
                    if (in != null) {
                        BitmapFactory.decodeStream(in, null, bounds);
                        in.close();
                    }
                    int sample = 1;
                    while (bounds.outWidth / (sample * 2) >= targetPx
                            && bounds.outHeight / (sample * 2) >= targetPx)
                        sample *= 2;
                    BitmapFactory.Options opts =
                            new BitmapFactory.Options();
                    opts.inSampleSize = sample;
                    in = getContentResolver().openInputStream(item.uri);
                    if (in != null) {
                        bmp = BitmapFactory.decodeStream(in, null, opts);
                        in.close();
                    }
                } catch (Exception ignored) {}
                final Bitmap pronto = bmp;
                if (pronto != null) ui.post(new Runnable() {
                    @Override public void run() {
                        if (key.equals(img.getTag()))
                            img.setImageBitmap(pronto);
                    }
                });
            }
        }, "viewer-galeria-foto").start();
    }

    // Foto do detalhe: proporcao da fonte, nunca estica
    // (desenho direto no canvas, igual ao gravador).
    private class AspectFitImageView extends ImageView {
        private Bitmap bmp = null;
        private final android.graphics.Paint paint =
                new android.graphics.Paint(
                        android.graphics.Paint.FILTER_BITMAP_FLAG);
        AspectFitImageView(android.content.Context c) { super(c); }
        @Override public void setImageBitmap(Bitmap b) {
            bmp = b;
            requestLayout();
            invalidate();
        }
        @Override public void setImageResource(int resId) {
            try {
                bmp = BitmapFactory.decodeResource(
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

    // Foto em tela cheia: pinca da zoom, arrastar move com
    // zoom, toque duplo alterna, toque simples mostra/esconde
    // o voltar (nao some sozinho: regra do Viewer).
    private class ZoomImageView extends ImageView {
        private Bitmap bmp = null;
        private float zoom = 1f;
        private float panX = 0f, panY = 0f;
        private float lastX = 0f, lastY = 0f;
        private boolean dragging = false;
        Runnable onTapToggle = null;
        private final android.view.ScaleGestureDetector pinch;
        private final android.view.GestureDetector taps;
        private final android.graphics.Paint paint =
                new android.graphics.Paint(
                        android.graphics.Paint.FILTER_BITMAP_FLAG);

        ZoomImageView(android.content.Context c) {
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
                bmp = BitmapFactory.decodeResource(
                        getResources(), resId);
            } catch (Exception e) { bmp = null; }
            resetZoom();
        }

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
            cv.save();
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
            float maxX = Math.max(0f,
                    (fit.width() * zoom - getWidth()) / 2f);
            float maxY = Math.max(0f,
                    (fit.height() * zoom - getHeight()) / 2f);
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

    // Controles do trecho (detalhe e tela cheia): -10s,
    // Tocar/Pausar, +10s, barra e tempos, no nosso estilo.
    private LinearLayout controlesTrechoGaleria(
            final PublicStorage.GalleryItem item,
            final boolean telaCheia) {
        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setBackground(round(SOFT_BLUE, 18));
        controls.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout btnRow = row();
        final Button back10 = pill("-10s", CARD, INK);
        back10.setContentDescription("Voltar 10 segundos");
        final Button playPause = pill("", Color.BLACK, Color.WHITE);
        pintarBotaoFerramenta(playPause, R.drawable.ic_pause,
                Color.WHITE, Color.BLACK, Color.WHITE);
        playPause.setText(galeriaEnded ? "Tocar de novo" : "Pausar");
        playPause.setContentDescription("Pausar o trecho");
        final Button fwd10 = pill("+10s", CARD, INK);
        fwd10.setContentDescription("Avançar 10 segundos");
        btnRow.addView(back10, new LinearLayout.LayoutParams(
                0, dp(46), 1f));
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(
                0, dp(46), 1.3f);
        pp.leftMargin = dp(8); pp.rightMargin = dp(8);
        btnRow.addView(playPause, pp);
        btnRow.addView(fwd10, new LinearLayout.LayoutParams(
                0, dp(46), 1f));
        controls.addView(btnRow);
        LinearLayout seekRow = row();
        final TextView posLabel = text("0:00", 13, INK, true);
        final TextView durLabel = text("0:00", 13,
                isDark() ? Color.WHITE : MUTED, false);
        final SeekBar seek = new SeekBar(this);
        seek.setProgressTintList(
                android.content.res.ColorStateList.valueOf(
                        isDark() ? Color.rgb(147, 197, 253) : BLUE));
        seek.setProgressBackgroundTintList(
                android.content.res.ColorStateList.valueOf(
                        isDark() ? Color.rgb(30, 41, 59)
                                : Color.rgb(203, 213, 225)));
        seek.setThumbTintList(
                android.content.res.ColorStateList.valueOf(
                        isDark() ? Color.WHITE : BLUE));
        seek.setMax(1000);
        seek.setContentDescription("Posição do trecho");
        seekRow.addView(posLabel);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        sp.leftMargin = dp(8); sp.rightMargin = dp(8);
        seekRow.addView(seek, sp);
        seekRow.addView(durLabel);
        controls.addView(seekRow, matchWrap(6));
        controls.setTag(new Object[]{playPause, seek, posLabel,
                durLabel});
        final boolean[] scrubbing = {false};
        // O ticker vive enquanto ESTES controles estiverem na
        // tela. Antes ele capturava galeriaGen, mas ligar o
        // player (onSurfaceTextureAvailable ->
        // pararGaleriaPlayer) incrementa a geracao logo depois
        // de os controles nascerem: o ticker morria na primeira
        // volta e a barra/tempo ficavam congelados (15/12).
        // Desanexado por varias voltas = tela saiu, para.
        final int[] detachedTicks = {0};
        final Runnable[] ticker = new Runnable[1];
        ticker[0] = new Runnable() {
            @Override public void run() {
                if (seek.isAttachedToWindow()) {
                    detachedTicks[0] = 0;
                } else if (++detachedTicks[0] > 20) {
                    return;
                }
                if (galeriaPlayer != null && !scrubbing[0]) {
                    long dur = Math.max(1, galeriaPlayer.durationMs());
                    long pos = Math.min(dur,
                            galeriaPlayer.positionMs());
                    seek.setProgress((int) (pos * 1000 / dur));
                    posLabel.setText(fmtTempoGaleria(pos));
                    durLabel.setText(fmtTempoGaleria(dur));
                }
                ui.postDelayed(ticker[0], 250);
            }
        };
        ui.post(ticker[0]);
        playPause.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                alternarPlayPauseGaleria(playPause, telaCheia);
            }
        });
        back10.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (galeriaPlayer != null && !galeriaEnded)
                    galeriaPlayer.seekToMs(Math.max(0,
                            galeriaPlayer.positionMs() - 10000));
            }
        });
        fwd10.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (galeriaPlayer != null && !galeriaEnded)
                    galeriaPlayer.seekToMs(
                            galeriaPlayer.positionMs() + 10000);
            }
        });
        seek.setOnSeekBarChangeListener(
                new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb,
                    int progress, boolean fromUser) {
                if (fromUser && galeriaPlayer != null) {
                    long dur = Math.max(1,
                            galeriaPlayer.durationMs());
                    posLabel.setText(fmtTempoGaleria(
                            progress * dur / 1000));
                }
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {
                scrubbing[0] = true;
            }
            @Override public void onStopTrackingTouch(SeekBar sb) {
                scrubbing[0] = false;
                if (galeriaPlayer != null && !galeriaEnded) {
                    long dur = Math.max(1,
                            galeriaPlayer.durationMs());
                    galeriaPlayer.seekToMs(
                            sb.getProgress() * dur / 1000);
                }
            }
        });
        return controls;
    }

    // Play/pause do trecho: botao E toque no video (detalhe).
    // Tela cheia e so pelo botao do canto -- gestos separados
    // pra nao confundir (pedido do Christian, 15/12).
    private void alternarPlayPauseGaleria(Button playPause,
            boolean telaCheia) {
        if (galeriaEnded) {
            galeriaEnded = false;
            galeriaResumeMs = 0;
            galeriaResumePausado = false;
            if (telaCheia) adicionarOverlayGaleria();
            else mostrarDetalheGaleria();
            return;
        }
        if (galeriaPlayer == null) return;
        if (galeriaPlayer.isPaused()) {
            galeriaResumePausado = false;
            galeriaPlayer.resume();
            pintarBotaoFerramenta(playPause,
                    R.drawable.ic_pause, Color.WHITE,
                    Color.BLACK, Color.WHITE);
            playPause.setText("Pausar");
            playPause.setContentDescription("Pausar o trecho");
        } else {
            galeriaResumePausado = true;
            galeriaPlayer.pause();
            pintarBotaoFerramenta(playPause,
                    R.drawable.ic_play, Color.WHITE,
                    Color.BLACK, Color.WHITE);
            playPause.setText("Tocar");
            playPause.setContentDescription("Tocar o trecho");
        }
    }

    // Botao redondo de tela cheia no canto da midia (detalhe).
    private Button botaoTelaCheiaGaleria(String descricao) {
        Button b = new Button(this);
        b.setBackground(round(Color.argb(205, 0, 0, 0), 999));
        Drawable icon = getResources()
                .getDrawable(R.drawable.ic_fullscreen).mutate();
        icon.setTint(Color.WHITE);
        icon.setBounds(0, 0, dp(22), dp(22));
        b.setCompoundDrawables(icon, null, null, null);
        b.setContentDescription(descricao);
        b.setElevation(dp(8));
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                entrarGaleriaTelaCheia();
            }
        });
        return b;
    }

    // Liga o SegmentPlayer numa TextureView (trecho HEVC
    // fragmentado: player padrao do Android mostra preto).
    private void ligarTrechoGaleria(final TextureView texture,
            final TextView vStatus, final LinearLayout controls,
            final PublicStorage.GalleryItem item,
            final boolean telaCheia) {
        final Object[] partes = (Object[]) controls.getTag();
        final Button playPause = (Button) partes[0];
        final TextView durLabel = (TextView) partes[3];
        final int[] videoSize = {16, 9};
        final Runnable applyFit = new Runnable() {
            @Override public void run() {
                if (!telaCheia) return;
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
        texture.setSurfaceTextureListener(
                new TextureView.SurfaceTextureListener() {
            @Override public void onSurfaceTextureAvailable(
                    SurfaceTexture st, int w, int h) {
                pararGaleriaPlayer(false);
                File f = item.filePath != null
                        && !item.filePath.isEmpty()
                        ? new File(item.filePath)
                        : new File(item.name);
                galeriaPlayer = new SegmentPlayer(
                        ViewerActivity.this, f, item.uri,
                        new Surface(st),
                        new SegmentPlayer.Listener() {
                    @Override public void onPrepared(long durMs,
                            int vw, int vh) {
                        durLabel.setText(fmtTempoGaleria(durMs));
                        if (vw > 0 && vh > 0) {
                            videoSize[0] = vw;
                            videoSize[1] = vh;
                        }
                        texture.post(applyFit);
                        DiagLog.log("Galeria trecho: " + vw + "x"
                                + vh + " dur=" + (durMs / 1000)
                                + "s (decodificador proprio)");
                        if (galeriaResumeMs > 0
                                && galeriaPlayer != null)
                            galeriaPlayer.seekToMs(galeriaResumeMs);
                        if (galeriaResumePausado) {
                            pintarBotaoFerramenta(playPause,
                                    R.drawable.ic_play, Color.WHITE,
                                    Color.BLACK, Color.WHITE);
                            playPause.setText("Tocar");
                            final SegmentPlayer p = galeriaPlayer;
                            ui.postDelayed(new Runnable() {
                                @Override public void run() {
                                    if (galeriaPlayer == p
                                            && galeriaResumePausado)
                                        p.pause();
                                }
                            }, 700);
                        }
                    }
                    @Override public void onPreparing(
                            boolean preparing) {
                        vStatus.setVisibility(preparing
                                ? View.VISIBLE : View.GONE);
                        if (preparing)
                            vStatus.setText("Preparando imagem…");
                    }
                    @Override public void onError(String friendly) {
                        vStatus.setVisibility(View.VISIBLE);
                        vStatus.setText(friendly);
                        galeriaEnded = true;
                        pintarBotaoFerramenta(playPause,
                                R.drawable.ic_play, Color.WHITE,
                                Color.BLACK, Color.WHITE);
                        playPause.setText("Tocar de novo");
                    }
                    @Override public void onCompletion() {
                        galeriaEnded = true;
                        galeriaResumeMs = 0;
                        pintarBotaoFerramenta(playPause,
                                R.drawable.ic_play, Color.WHITE,
                                Color.BLACK, Color.WHITE);
                        playPause.setText("Tocar de novo");
                    }
                });
                galeriaPlayer.start();
                texture.post(applyFit);
            }
            @Override public void onSurfaceTextureSizeChanged(
                    SurfaceTexture st, int w, int h) {
                texture.post(applyFit);
            }
            @Override public boolean onSurfaceTextureDestroyed(
                    SurfaceTexture st) {
                pararGaleriaPlayer(true);
                return true;
            }
            @Override public void onSurfaceTextureUpdated(
                    SurfaceTexture st) {}
        });
    }

    private void mostrarDetalheGaleria() {
        if (galeriaBox == null || galeriaItem == null) return;
        final PublicStorage.GalleryItem item = galeriaItem;
        // Em tela cheia o player e do overlay; parar aqui
        // deixava a tela cheia preta pra sempre.
        if (!galeriaTelaCheia) pararGaleriaPlayer(true);
        galeriaBox.removeAllViews();
        LinearLayout box = galeriaBox;
        LinearLayout head = row();
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_galeria);
        head.addView(icon, new LinearLayout.LayoutParams(dp(40), dp(40)));
        head.addView(text("  Galeria NV-CAT", 22, INK, true));
        box.addView(head);
        box.addView(text(item.video ? "Trecho exportado"
                : "Foto da câmera", 13, MUTED, false));
        Button back = pill("Voltar à galeria", CARD, INK);
        botaoComIcone(back, R.drawable.ic_back);
        back.setContentDescription("Voltar à Galeria NV-CAT");
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { voltarGaleria(); }
        });
        // Tablet/tela larga (>=720dp): igual ao visualizador
        // de gravacoes -- midia a esquerda, controles/info a
        // direita, pra foto/trecho nao ficar enorme na tela
        // (pedido do Christian, 15/12). Celular: empilha como
        // estava, sem mudanca.
        boolean lado = larguraDp() >= 720;
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(round(CARD, 20));
        card.setPadding(dp(14), dp(14), dp(14), dp(14));
        LinearLayout split = new LinearLayout(this);
        split.setOrientation(lado ? LinearLayout.HORIZONTAL
                : LinearLayout.VERTICAL);
        LinearLayout esquerda = pagina();
        LinearLayout direita = pagina();
        if (lado) {
            split.addView(esquerda, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.6f));
            LinearLayout.LayoutParams rp =
                    new LinearLayout.LayoutParams(0,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            rp.leftMargin = dp(16);
            split.addView(direita, rp);
        } else {
            split.addView(esquerda);
            split.addView(direita);
        }
        LinearLayout.LayoutParams backLp = matchWrap(12);
        backLp.height = dp(48);
        if (lado) {
            // Voltar mora na coluna de controles, nao vira
            // pilula gigante atravessando o tablet.
            LinearLayout.LayoutParams blp = matchWrap(0);
            blp.height = dp(48);
            direita.addView(back, blp);
        } else {
            box.addView(back, backLp);
        }
        card.addView(split);
        box.addView(card, matchWrap(12));
        if (item.video) {
            FrameLayout vFrame = new FrameLayout(this);
            vFrame.setBackground(round(Color.BLACK, 18));
            vFrame.setClipToOutline(true);
            int colunaDp = lado
                    ? (larguraDp() - 92) * 16 / 26
                    : larguraDp() - 76;
            int videoH = Math.max(160, Math.min(520,
                    colunaDp * 9 / 16));
            esquerda.addView(vFrame, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(videoH)));
            TextureView texture = new TextureView(this);
            texture.setContentDescription("Trecho " + item.name
                    + ". Toque para tocar ou pausar. "
                    + "Tela cheia no botão do canto.");
            vFrame.addView(texture, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            TextView vStatus = text("Abrindo trecho…",
                    14, Color.WHITE, true);
            vStatus.setGravity(Gravity.CENTER);
            // Status por cima NAO pode roubar o toque do video.
            vStatus.setClickable(false);
            vStatus.setFocusable(false);
            vFrame.addView(vStatus, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            Button fsBtn = botaoTelaCheiaGaleria(
                    "Ver o trecho em tela cheia");
            FrameLayout.LayoutParams fsLp =
                    new FrameLayout.LayoutParams(dp(48), dp(48));
            fsLp.gravity = Gravity.TOP | Gravity.RIGHT;
            fsLp.topMargin = dp(10); fsLp.rightMargin = dp(10);
            vFrame.addView(fsBtn, fsLp);
            LinearLayout controls =
                    controlesTrechoGaleria(item, false);
            direita.addView(controls, matchWrap(12));
            final Button ppBtn =
                    (Button) ((Object[]) controls.getTag())[0];
            texture.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (!galeriaEnded)
                        alternarPlayPauseGaleria(ppBtn, false);
                }
            });
            // Em tela cheia o player mora no overlay; aqui so
            // liga quando nao esta nela (evita dois decodificadores).
            if (!galeriaTelaCheia)
                ligarTrechoGaleria(texture, vStatus, controls,
                        item, false);
        } else {
            final AspectFitImageView img = new AspectFitImageView(this);
            img.setImageResource(R.drawable.ic_galeria);
            img.setClickable(true);
            img.setFocusable(true);
            img.setContentDescription("Foto " + item.name
                    + ". Toque para ver em tela cheia.");
            img.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    entrarGaleriaTelaCheia();
                }
            });
            FrameLayout imgFrame = new FrameLayout(this);
            imgFrame.addView(img, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            Button fsBtnFoto = botaoTelaCheiaGaleria(
                    "Ver a foto em tela cheia");
            FrameLayout.LayoutParams fsFotoLp =
                    new FrameLayout.LayoutParams(dp(48), dp(48));
            fsFotoLp.gravity = Gravity.TOP | Gravity.RIGHT;
            fsFotoLp.topMargin = dp(10); fsFotoLp.rightMargin = dp(10);
            imgFrame.addView(fsBtnFoto, fsFotoLp);
            esquerda.addView(imgFrame, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            carregarFotoGaleria(img, item,
                    getResources().getDisplayMetrics().widthPixels);
        }
        SimpleDateFormat fmt = new SimpleDateFormat(
                "dd/MM/yyyy HH:mm:ss", Locale.US);
        TextView nome = text(item.name, 15, INK, true);
        direita.addView(nome, matchWrap(12));
        direita.addView(text(fmt.format(new Date(item.modifiedMs))
                + " · " + fmtTamanhoGaleria(item.size)
                + (item.legacy
                        ? " · pasta antiga da câmera"
                        : " · " + (item.video
                                ? PublicStorage.GALLERY_CLIPS_REL
                                : PublicStorage.GALLERY_PHOTOS_REL)),
                13, MUTED, false), matchWrap(4));
        final int index = galeriaItens == null ? -1
                : galeriaItens.indexOf(item);
        LinearLayout navRow = row();
        Button prev = pill("Anterior", SOFT_BLUE, INK);
        botaoComIcone(prev, R.drawable.ic_prev);
        prev.setEnabled(index > 0);
        prev.setAlpha(index > 0 ? 1f : 0.4f);
        prev.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (index > 0)
                    abrirItemGaleria(galeriaItens.get(index - 1));
            }
        });
        Button next = pill("Próxima", SOFT_BLUE, INK);
        botaoComIcone(next, R.drawable.ic_next);
        boolean hasNext = galeriaItens != null && index >= 0
                && index < galeriaItens.size() - 1;
        next.setEnabled(hasNext);
        next.setAlpha(hasNext ? 1f : 0.4f);
        next.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (galeriaItens != null && index >= 0
                        && index < galeriaItens.size() - 1)
                    abrirItemGaleria(galeriaItens.get(index + 1));
            }
        });
        navRow.addView(prev, new LinearLayout.LayoutParams(
                0, dp(48), 1f));
        LinearLayout.LayoutParams nextLp =
                new LinearLayout.LayoutParams(0, dp(48), 1f);
        nextLp.leftMargin = dp(8);
        navRow.addView(next, nextLp);
        direita.addView(navRow, matchWrap(14));
        LinearLayout actionRow = row();
        Button share = pill("Compartilhar", BLUE, Color.WHITE);
        pintarBotaoFerramenta(share, R.drawable.ic_share,
                Color.WHITE, BLUE, Color.WHITE);
        share.setText("Compartilhar");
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
        Button delete = pill("Apagar",
                isDark() ? Color.rgb(127, 29, 29) : SOFT_PEACH,
                isDark() ? Color.rgb(254, 202, 202)
                        : Color.rgb(185, 28, 28));
        Drawable trash = getResources()
                .getDrawable(R.drawable.ic_trash).mutate();
        trash.setTint(isDark() ? Color.rgb(254, 202, 202)
                : Color.rgb(185, 28, 28));
        trash.setBounds(0, 0, dp(20), dp(20));
        delete.setCompoundDrawables(trash, null, null, null);
        delete.setCompoundDrawablePadding(dp(8));
        delete.setContentDescription("Apagar "
                + (item.video ? "o trecho" : "a foto") + " da galeria");
        delete.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                new AlertDialog.Builder(ViewerActivity.this)
                        .setTitle(item.video ? "Apagar trecho?"
                                : "Apagar foto?")
                        .setMessage(item.name + "\n\nApaga da Galeria "
                                + "NV-CAT e da galeria do aparelho. "
                                + "As gravações não são afetadas.")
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
                                                                ViewerActivity.this,
                                                                item);
                                                ui.post(new Runnable() {
                                                    @Override public void run() {
                                                        toast(ok
                                                                ? "Apagado da galeria."
                                                                : "Não consegui apagar.");
                                                        if (ok) voltarGaleria();
                                                    }
                                                });
                                            }
                                        }, "viewer-galeria-apagar").start();
                                    }
                                })
                        .show();
            }
        });
        actionRow.addView(share, new LinearLayout.LayoutParams(
                0, dp(48), 1f));
        LinearLayout.LayoutParams delLp =
                new LinearLayout.LayoutParams(0, dp(48), 1f);
        delLp.leftMargin = dp(8);
        actionRow.addView(delete, delLp);
        direita.addView(actionRow, matchWrap(10));
    }

    private void entrarGaleriaTelaCheia() {
        if (galeriaTelaCheia || galeriaItem == null) return;
        pararGaleriaPlayer(true);
        galeriaTelaCheia = true;
        orientacaoAntesGaleria = getRequestedOrientation();
        aplicarImersivo(true);
        if (!isTv())
            setRequestedOrientation(
                    ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
        boolean jaPaisagem = getResources().getConfiguration()
                .orientation == android.content.res.Configuration
                        .ORIENTATION_LANDSCAPE;
        if (jaPaisagem || isTv()) {
            adicionarOverlayGaleria();
        } else {
            // Espera girar: reconstruir() cria o overlay uma
            // vez so, ja em paisagem (criar antes e de novo
            // na rotacao reiniciava o player duas vezes).
            ui.postDelayed(new Runnable() {
                @Override public void run() {
                    if (galeriaTelaCheia && galeriaOverlay == null)
                        adicionarOverlayGaleria();
                }
            }, 900);
        }
    }

    private void sairGaleriaTelaCheia() {
        if (!galeriaTelaCheia) return;
        pararGaleriaPlayer(true);
        galeriaTelaCheia = false;
        if (galeriaOverlay != null
                && galeriaOverlay.getParent() != null)
            ((ViewGroup) galeriaOverlay.getParent())
                    .removeView(galeriaOverlay);
        galeriaOverlay = null;
        aplicarImersivo(false);
        setRequestedOrientation(orientacaoAntesGaleria);
        mostrarDetalheGaleria();
    }

    private Button botaoVoltarOverlay(String descricao) {
        Button back = new Button(this);
        back.setText("‹");
        back.setTextSize(30);
        back.setTextColor(Color.WHITE);
        back.setAllCaps(false);
        back.setBackground(round(Color.argb(205, 0, 0, 0), 999));
        back.setContentDescription(descricao);
        back.setElevation(dp(8));
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                sairGaleriaTelaCheia();
            }
        });
        return back;
    }

    private void adicionarOverlayGaleria() {
        if (galeriaItem == null) return;
        final PublicStorage.GalleryItem item = galeriaItem;
        pararGaleriaPlayer(true);
        if (galeriaOverlay != null
                && galeriaOverlay.getParent() != null)
            ((ViewGroup) galeriaOverlay.getParent())
                    .removeView(galeriaOverlay);
        FrameLayout overlay = new FrameLayout(this);
        overlay.setBackgroundColor(Color.BLACK);
        galeriaOverlay = overlay;
        final Button back = botaoVoltarOverlay(item.video
                ? "Voltar ao painel do trecho"
                : "Voltar ao painel da foto");
        if (item.video) {
            TextureView texture = new TextureView(this);
            texture.setContentDescription("Trecho " + item.name
                    + ". Toque para mostrar ou esconder os controles.");
            overlay.addView(texture, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            TextView vStatus = text("Abrindo trecho…",
                    14, Color.WHITE, true);
            vStatus.setGravity(Gravity.CENTER);
            vStatus.setClickable(false);
            vStatus.setFocusable(false);
            overlay.addView(vStatus, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            final LinearLayout controls =
                    controlesTrechoGaleria(item, true);
            controls.setElevation(dp(8));
            controls.setClickable(true);
            FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(
                    larguraDp() > 700 ? dp(640)
                            : ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            cp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            cp.leftMargin = dp(16); cp.rightMargin = dp(16);
            cp.bottomMargin = dp(16);
            overlay.addView(controls, cp);
            // Toque fora do painel alterna mostrar/esconder;
            // nao some sozinho (regra do Viewer).
            texture.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    boolean mostrar = controls.getVisibility()
                            != View.VISIBLE;
                    controls.setVisibility(mostrar
                            ? View.VISIBLE : View.GONE);
                    back.setVisibility(mostrar
                            ? View.VISIBLE : View.GONE);
                }
            });
            ligarTrechoGaleria(texture, vStatus, controls, item, true);
        } else {
            final ZoomImageView img = new ZoomImageView(this);
            img.setImageResource(R.drawable.ic_galeria);
            img.setContentDescription("Foto " + item.name
                    + ". Toque para mostrar ou esconder o botão "
                    + "voltar. Pinça para dar zoom.");
            overlay.addView(img, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            img.onTapToggle = new Runnable() {
                @Override public void run() {
                    back.setVisibility(back.getVisibility()
                            == View.VISIBLE
                            ? View.GONE : View.VISIBLE);
                }
            };
            carregarFotoGaleria(img, item, 2048);
        }
        FrameLayout.LayoutParams bp =
                new FrameLayout.LayoutParams(dp(48), dp(48));
        bp.gravity = Gravity.TOP | Gravity.LEFT;
        bp.leftMargin = dp(16);
        bp.topMargin = dp(16);
        overlay.addView(back, bp);
        FrameLayout content = (FrameLayout) findViewById(
                android.R.id.content);
        content.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
    }


    // ---------- site local ----------
    private void ativarSiteLocal() {
        if (!ViewerDrive.loggedIn(this)) {
            toast("Entre com Google primeiro (a ativação passa "
                    + "pelo Drive, igual ao site).");
            return;
        }
        status.setText("Pedindo ativação do site local...");
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    boolean ok = ViewerDrive.pedirSiteLocal(
                            ViewerActivity.this);
                    if (!ok) throw new Exception(
                            "não consegui gravar o pedido no Drive");
                    for (int i = 0; i < 12; i++) {
                        Thread.sleep(5000);
                        final ViewerDrive.Presenca p =
                                ViewerDrive.lerPresenca(
                                        ViewerActivity.this);
                        if (p != null && p.online
                                && !p.localUrl.isEmpty()) {
                            ui.post(new Runnable() {
                                @Override public void run() {
                                    mostrarPresenca(p);
                                    status.setText(
                                            "Site local ativo: "
                                                    + p.localUrl);
                                    new AlertDialog.Builder(
                                            ViewerActivity.this)
                                            .setTitle("Site local ativo")
                                            .setMessage(p.localUrl
                                                    + "\n\nAbrir no "
                                                    + "navegador? "
                                                    + "A senha é a do "
                                                    + "NV-CAT do aparelho "
                                                    + "gravador.")
                                            .setPositiveButton("Abrir",
                                                    new android.content.DialogInterface.OnClickListener() {
                                                        @Override public void onClick(android.content.DialogInterface d, int w) {
                                                            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(p.localUrl)));
                                                        }
                                                    })
                                            .setNegativeButton(
                                                    "Depois", null)
                                            .show();
                                }
                            });
                            return;
                        }
                        if (p != null && p.needsPassword) {
                            ui.post(new Runnable() {
                                @Override public void run() {
                                    mostrarPresenca(p);
                                    status.setText("Falta criar a "
                                            + "senha do site local no "
                                            + "NV-CAT gravador.");
                                }
                            });
                            return;
                        }
                    }
                    ui.post(new Runnable() {
                        @Override public void run() {
                            status.setText("Pedido enviado, mas o "
                                    + "aparelho gravador não respondeu "
                                    + "em 1 min. Ele está ligado e com "
                                    + "Drive conectado?");
                        }
                    });
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        @Override public void run() {
                            status.setText("Erro ao ativar site local: "
                                    + e.getMessage());
                        }
                    });
                }
            }
        }, "viewer-site-local").start();
    }

    // ---------- atualizacao (GitHub Releases) ----------
    // Logo do cabecalho clicavel + verificacao silenciosa 1x/dia
    // (replicado do NV-CAT original; asset do Viewer).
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
                ? "Atualização baixada (v" + ver
                        + ") — toque para instalar"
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
    private java.io.File pendingDownloadedApk() {
        String ver = prefs().getString("update_pending_version", "");
        String name = prefs().getString("update_pending_name", "");
        java.io.File dir = new java.io.File(getCacheDir(), "updates");
        java.io.File f = name.isEmpty() ? null : new java.io.File(dir, name);
        if (f == null || !f.exists() || f.length() == 0) {
            // Sem registro: procura APK no cache e le a versao do nome.
            java.io.File[] files = dir.listFiles();
            if (files != null) for (java.io.File x : files) {
                String ln = x.getName().toLowerCase(Locale.US);
                if (ln.endsWith(".apk") && ln.contains("viewer")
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

    private boolean reproduzindoAgora() {
        return tocando && player != null && !player.isPaused();
    }
    private boolean bloquearModalAtualizacao() {
        if (updateDialogShowing) return true;
        if (reproduzindoAgora() || updateDialogShownSession) {
            updateBannerDismissed = false;
            refreshUpdateBanner();
            return true;
        }
        return false;
    }
    private void onLogoUpdateTap() {
        if (bloquearModalAtualizacao()) return;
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
        card.setBackground(round(CARD, 28));
        boolean compact = !isTv() && (alturaDp() < 640 || larguraDp() < 360);
        card.setPadding(dp(compact ? 20 : 28), dp(compact ? 16 : 24), dp(compact ? 20 : 28), dp(compact ? 16 : 24));
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.logo_viewer);
        logo.setAdjustViewBounds(true);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int lw = dp(isTv() ? 56 : compact ? 40 : 64);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                lw, Math.round(lw * 2145f / 1576f));
        llp.gravity = Gravity.CENTER_HORIZONTAL;
        card.addView(logo, llp);
        TextView title = new TextView(this);
        title.setText("Atualização baixada");
        title.setTextSize(isTv() ? 26 : compact ? 19 : 23);
        title.setTextColor(INK);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        card.addView(title, matchWrap(14));
        TextView sub = new TextView(this);
        sub.setText("A v" + ver + " já foi baixada e ainda não foi instalada.");
        sub.setTextSize(isTv() ? 17 : 15);
        sub.setTextColor(MUTED);
        sub.setGravity(Gravity.CENTER);
        card.addView(sub, matchWrap(10));
        final Button install = pill("Instalar agora",
                Color.rgb(17, 17, 17), Color.WHITE);
        install.setTextSize(isTv() ? 17 : 15);
        card.addView(install, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(isTv() ? 56 : 52)));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        final Button again = pill("Baixar novamente",
                Color.rgb(237, 242, 247), Color.rgb(17, 24, 39));
        again.setTextSize(isTv() ? 16 : 14);
        final Button later = pill("Depois",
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
                ? Math.min(dp(640), dp(larguraDp() * 82 / 100))
                : Math.min(dp(460), dp(larguraDp() - 36));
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
        updateDialogShownSession = true; updateDialogShowing = true;
        dialog.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() { @Override public void onDismiss(android.content.DialogInterface d) { updateDialogShowing = false; } });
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
                try {
                    HttpURLConnection c = (HttpURLConnection)
                            new URL(UPDATE_API).openConnection();
                    c.setConnectTimeout(8000);
                    c.setReadTimeout(8000);
                    c.setRequestProperty("Accept", "application/vnd.github+json");
                    c.setRequestProperty("User-Agent", "NV-CAT-Viewer/" + appVersion());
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
                            // So o asset do Viewer:
                            // NV-CAT.Viewer.vX.Y.apk (a versao do
                            // Viewer e independente da tag).
                            java.util.regex.Matcher m =
                                    java.util.regex.Pattern.compile(
                                    "(?i)viewer\\.v(\\d+\\.\\d+(?:\\.\\d+)?)\\.apk$")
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
                ui.post(new Runnable() {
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
                            // Automatico: so a faixa dentro do app.
                            // Manual (logo): janela completa.
                            if (manual) showUpdateDialog(latest, fSize,
                                    fBody, fUrl, fName);
                        } else if (!latest.isEmpty()
                                && compareVersions(latest, appVersion()) <= 0) {
                            clearCachedUpdate();
                            if (manual)
                                toast("Você já está na versão mais recente");
                        } else if (manual && (latest.isEmpty()
                                || compareVersions(latest, appVersion()) > 0)) {
                            DiagLog.log("Atualizacao: sem asset do Viewer "
                                    + "na release " + fTag);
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
        if (bloquearModalAtualizacao()) return;
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        // Tela pequena/baixa: janela compacta, caixa de novidades
        // com altura maxima e rolagem interna, botoes sempre
        // visiveis embaixo (lista longa nao empurra o instalar
        // para fora da tela).
        final boolean compact = !isTv() && (alturaDp() < 640
                || larguraDp() < 360);
        FrameLayout outer = new FrameLayout(this);
        int outerPad = dp(compact ? 12 : 18);
        outer.setPadding(outerPad, outerPad, outerPad, outerPad);
        final int cardMaxH = dp(Math.max(240,
                alturaDp() - (compact ? 24 : 36)));
        LinearLayout card = new LinearLayout(this) {
            @Override protected void onMeasure(int wSpec, int hSpec) {
                super.onMeasure(wSpec, MeasureSpec.makeMeasureSpec(
                        cardMaxH, MeasureSpec.AT_MOST));
            }
        };
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable cardBg = round(CARD, 28);
        cardBg.setStroke(dp(1), isDark()
                ? Color.rgb(52, 72, 104)
                : Color.rgb(226, 232, 240));
        card.setBackground(cardBg);
        card.setPadding(dp(isTv() ? 40 : compact ? 20 : 26),
                dp(isTv() ? 22 : compact ? 18 : 28),
                dp(isTv() ? 40 : compact ? 20 : 26),
                dp(isTv() ? 20 : compact ? 16 : 24));
        if (isTv()) card.setElevation(dp(12));

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.logo_viewer);
        logo.setAdjustViewBounds(true);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int logoW = dp(isTv() ? 56 : compact ? 44 : 64);
        int logoH = Math.round(logoW * 2145f / 1576f);
        LinearLayout.LayoutParams logoLp =
                new LinearLayout.LayoutParams(logoW, logoH);
        logoLp.gravity = Gravity.CENTER_HORIZONTAL;
        card.addView(logo, logoLp);

        TextView title = new TextView(this);
        title.setText("Nova atualização disponível");
        title.setTextSize(isTv() ? 26 : compact ? 20 : 23);
        title.setTextColor(INK);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams titleLp = matchWrap(isTv() ? 10 : compact ? 10 : 16);
        card.addView(title, titleLp);

        TextView pill = new TextView(this);
        String sizeText = formatSize(size);
        pill.setText("v" + version + (sizeText.isEmpty() ? "" : " • " + sizeText));
        pill.setTextSize(isTv() ? 15 : 14);
        pill.setTextColor(Color.rgb(55, 48, 38));
        pill.setBackground(round(Color.rgb(250, 238, 222), 999));
        pill.setPadding(dp(16), dp(6), dp(16), dp(6));
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pillLp.gravity = Gravity.CENTER_HORIZONTAL;
        pillLp.topMargin = dp(isTv() ? 8 : compact ? 8 : 12);
        card.addView(pill, pillLp);

        LinearLayout notes = new LinearLayout(this);
        notes.setOrientation(LinearLayout.VERTICAL);
        notes.setBackground(round(CHIP_BG, 18));
        notes.setPadding(dp(compact ? 14 : 18), dp(compact ? 10 : 14),
                dp(compact ? 14 : 18), dp(compact ? 10 : 14));
        TextView notesTitle = new TextView(this);
        notesTitle.setText("O que há de novo:");
        notesTitle.setTextSize(isTv() ? 17 : 16);
        notesTitle.setTextColor(INK);
        notesTitle.setTypeface(Typeface.DEFAULT_BOLD);
        notes.addView(notesTitle);
        for (String bullet : releaseBullets(body)) {
            TextView b = new TextView(this);
            b.setText("•  " + bullet);
            b.setTextSize(isTv() ? 16 : 15);
            b.setTextColor(MUTED);
            LinearLayout.LayoutParams blp = matchWrap(6);
            notes.addView(b, blp);
        }
        // Altura maxima da caixa: o que sobra da tela depois do
        // cabecalho e dos botoes. Passou disso, rola por dentro.
        final int notesMaxDp = Math.max(72, Math.min(
                isTv() ? 320 : 260,
                alturaDp() - (compact ? 292 : 356)));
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
        final Button later = pill("Atualizar depois",
                Color.rgb(237, 242, 247), Color.rgb(17, 24, 39));
        later.setTextSize(isTv() ? 17 : compact ? 13.5f : 15);
        final Button now = pill("Atualizar agora",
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
                ? Math.min(dp(680), dp(larguraDp() * 82 / 100))
                : Math.min(dp(460), dp(larguraDp() - 36));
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
        updateDialogShownSession = true; updateDialogShowing = true;
        dialog.setOnDismissListener(new android.content.DialogInterface.OnDismissListener() { @Override public void onDismiss(android.content.DialogInterface d) { updateDialogShowing = false; } });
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

    private void startUpdateDownload(final String url, String assetName,
                                     final String version) {
        final String name = (assetName == null || assetName.isEmpty())
                ? "NV-CAT.Viewer.v" + version + ".apk" : assetName;
        pendingUpdateName = name;
        pendingUpdateUrl = url;
        DiagLog.log("Atualizacao: download no app iniciado arquivo=" + name);
        final Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCancelable(false);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(round(CARD, 28));
        card.setPadding(dp(28), dp(24), dp(28), dp(24));
        TextView title = new TextView(this);
        title.setText("Baixando atualização…");
        title.setTextSize(20);
        title.setTextColor(INK);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        card.addView(title);
        final TextView pct = new TextView(this);
        pct.setText("0%");
        pct.setTextSize(28);
        pct.setTextColor(INK);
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
                    c.setRequestProperty("User-Agent", "NV-CAT-Viewer/" + appVersion());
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
                            ui.post(new Runnable() {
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
                            .putString("update_pending_version",
                                    versionFromApkName(name).isEmpty()
                                            ? version
                                            : versionFromApkName(name))
                            .putString("update_pending_name", name)
                            .putString("update_pending_url", url)
                            .apply();
                    ui.post(new Runnable() {
                        @Override public void run() {
                            dialog.dismiss();
                            updateBannerDismissed = false;
                            refreshUpdateBanner();
                            if (!reproduzindoAgora()) {
                                if (canInstallPackages()) launchUpdateInstaller();
                                else requestInstallPermission();
                            }
                        }
                    });
                } catch (final Exception e) {
                    DiagLog.log("Atualizacao: download falhou: " + e);
                    ui.post(new Runnable() {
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
            aguardandoPermissaoInstalar = true;
            toast("Permita instalar apps pelo NV-CAT Viewer para concluir a atualização.");
            Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            DiagLog.log("Atualizacao: permissao instalacao: " + e);
        }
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
}
