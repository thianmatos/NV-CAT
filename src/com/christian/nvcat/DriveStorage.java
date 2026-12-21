package com.christian.nvcat;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

// v1.04-teste (14/12/2026): armazenamento Google Drive (nuvem),
// aprovado pelo Christian: login Google, segmentos MP4 fragmentados
// de 1 minuto sobem por fila persistente (internet caiu = fila
// espera e retoma quando voltar), seletor de teto em GB com
// exclusao dos mais antigos na nuvem. Modulo isolado/removivel:
// apagar este arquivo + radio/painel nos Ajustes + gancho no
// CamRecorder.closeSegment remove o recurso sem tocar no resto.
//
// Login: OAuth 2.0 Authorization Code + PKCE no navegador do
// sistema (sem dependencia Play Services), escopo drive.file
// (o app so enxerga arquivos que ele mesmo criou).
//
// v1.07-teste (14/12/2026): correcao do login -- cliente tipo
// ANDROID nao faz fluxo PKCE no navegador (campo v1.06: Erro 400
// invalid_request). Troca p/ clientes tipo iOS do mesmo projeto
// (bundle = pacote de cada variante), que aceitam redirect no
// esquema reverso do client ID sem client_secret. Resto igual.
// v1.06-teste (14/12/2026): login LIGADO. Projeto Google Cloud
// "NV-CAT" (nv-cat, n. 355967520448), Drive API ativa, tela de
// consentimento External/Testing, escopo drive.file, usuario de
// teste matoschristian682@gmail.com. Escolha de fluxo: cliente
// OAuth tipo ANDROID (pacote + SHA-1 do certificado) + PKCE,
// SEM client_secret -- cliente Web exigiria o segredo na troca
// do codigo (e segredo nao vai embutido em APK), e o cliente
// Android e cliente publico: a troca/refresh so com client_id
// + code_verifier. Redirect no esquema reverso do client ID
// (com.googleusercontent.apps.<id>:/oauth2redirect), forma
// documentada pelo Google p/ apps instalados; o esquema antigo
// nvcatdrive://oauth nao tinha ponto e seria recusado
// (redirect_uri_mismatch). Client ID Web existe no projeto mas
// NAO e usado (exigiria segredo). Tokens em prefs privadas,
// NUNCA logados; erro do Google loga so o codigo do erro.
public final class DriveStorage {
    private DriveStorage() {}

    // Clientes OAuth tipo iOS (publicos, sem segredo), um por
    // pacote/bundle (v1.07; tipo Android recusou o navegador). Client IDs nao sao
    // segredo. O Web (355967520448-e5dertemftrcofobdmlfa7bm9iolit8k)
    // fica de fora de proposito: exigiria client_secret.
    private static final String CLIENT_ID_OFICIAL =
            "355967520448-sfevb6vnnlch4rscgpanobfdnunt0g98"
                    + ".apps.googleusercontent.com";
    private static final String CLIENT_ID_TESTE =
            "355967520448-vva632jitrurefvbv3rfm8cs02utfqd5"
                    + ".apps.googleusercontent.com";

    private static String clientId(Context ctx) {
        return ctx.getPackageName().endsWith(".teste")
                ? CLIENT_ID_TESTE : CLIENT_ID_OFICIAL;
    }
    // Esquema reverso do client ID, ex.:
    // com.googleusercontent.apps.355967520448-vva6...:/oauth2redirect
    private static String redirectUri(Context ctx) {
        String id = clientId(ctx);
        String core = id.substring(0, id.indexOf('.'));
        return "com.googleusercontent.apps." + core + ":/oauth2redirect";
    }
    private static final String SCOPE =
            "openid email https://www.googleapis.com/auth/drive.file";
    private static final String PREFS = "nvcat_drive";
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final long GB = 1024L * 1024L * 1024L;
    public static final int[] CAP_CHOICES_GB =
            {5, 10, 15, 20, 30, 50, 75, 100, 150, 200, 300,
             400, 500, 750, 1000};
    public static final int CAP_MAX_GB = 1000; // 1 TB
    // Margem de seguranca (16/12/2026, pedido do Christian):
    // o teto definido nunca e usado inteiro -- sempre sobram
    // 2 GB livres p/ Gmail/Fotos/lixeira e p/ a fila nao travar
    // na cota cheia. Teto definido 15 GB = uso maximo 13 GB.
    public static final int SAFETY_MARGIN_GB = 2;

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
    private static SharedPreferences appPrefs(Context ctx) {
        return ctx.getSharedPreferences("nvcat", Context.MODE_PRIVATE);
    }

    public static boolean configured() {
        return true; // client IDs iOS embutidos (v1.07)
    }
    public static boolean loggedIn(Context ctx) {
        return !prefs(ctx).getString("refresh_token", "").isEmpty()
                || !prefs(ctx).getString("access_token", "").isEmpty();
    }
    public static String accountEmail(Context ctx) {
        return prefs(ctx).getString("email", "");
    }
    public static int capGb(Context ctx) {
        int v = appPrefs(ctx).getInt("drive_cap_gb", 5);
        if (v < 1) return 5;
        return Math.min(v, CAP_MAX_GB);
    }
    public static void setCapGb(Context ctx, int gb) {
        gb = Math.max(1, Math.min(gb, CAP_MAX_GB));
        appPrefs(ctx).edit().putInt("drive_cap_gb", gb).apply();
        DiagLog.log("Drive: teto de nuvem definido para " + gb
                + " GB (margem de seguranca de " + SAFETY_MARGIN_GB
                + " GB; uso maximo " + effectiveCapGb(ctx) + " GB).");
        kick(ctx);
    }
    // Teto efetivo: definido menos a margem de 2 GB (nunca
    // abaixo de 1 GB, p/ os tetos pequenos continuarem usaveis).
    public static int effectiveCapGb(Context ctx) {
        return Math.max(1, capGb(ctx) - SAFETY_MARGIN_GB);
    }
    private static long effectiveCapBytes(Context ctx) {
        return (long) effectiveCapGb(ctx) * GB;
    }
    public static boolean wifiOnly(Context ctx) {
        return appPrefs(ctx).getBoolean("drive_wifi_only", true);
    }
    public static void setWifiOnly(Context ctx, boolean v) {
        appPrefs(ctx).edit().putBoolean("drive_wifi_only", v).apply();
        kick(ctx);
    }
    public static boolean backupEnabled(Context ctx) {
        return appPrefs(ctx).getBoolean("drive_backup", false);
    }
    public static void setBackupEnabled(Context ctx, boolean v) {
        appPrefs(ctx).edit().putBoolean("drive_backup", v).apply();
        kick(ctx);
    }
    // Enfileira quando o Drive e o armazenamento escolhido ou
    // quando o backup pra nuvem esta ligado.
    public static boolean active(Context ctx) {
        return NvrService.MODE_DRIVE.equals(NvrService.storageMode(ctx))
                || backupEnabled(ctx);
    }
    public static long uploadedCount(Context ctx) {
        return prefs(ctx).getLong("uploaded_count", 0);
    }
    public static long uploadedBytes(Context ctx) {
        return prefs(ctx).getLong("uploaded_bytes", 0);
    }
    public static String lastError(Context ctx) {
        return prefs(ctx).getString("last_error", "");
    }
    public static void logout(Context ctx) {
        indexSyncDone = false;
        // Indice por dia: outra conta nao pode herdar os
        // metadados de publicacao desta (pularia dias que
        // nunca subiram na conta nova).
        synchronized (DIAS_LOCK) {
            diasSujos.clear();
            indexDiasPublicado = false;
            manifestoDiasPendente = true;
        }
        try { indexDiasMetaFile(ctx).delete(); }
        catch (Exception ignored) {}
        prefs(ctx).edit().clear().apply();
        DiagLog.log("Drive: sessao encerrada pelo usuario (tokens apagados).");
    }

    // ---------- Login OAuth PKCE ----------
    public static Intent loginIntent(Context ctx) {
        if (!configured()) return null;
        byte[] raw = new byte[48];
        new SecureRandom().nextBytes(raw);
        String verifier = Base64.encodeToString(raw,
                Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        byte[] rawState = new byte[24];
        new SecureRandom().nextBytes(rawState);
        String state = Base64.encodeToString(rawState,
                Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        prefs(ctx).edit().putString("pkce_verifier", verifier)
                .putString("oauth_state", state).apply();
        String challenge;
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            challenge = Base64.encodeToString(
                    sha.digest(verifier.getBytes(UTF8)),
                    Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        } catch (Exception e) {
            DiagLog.log("Drive: PKCE falhou: " + e);
            return null;
        }
        String url = "https://accounts.google.com/o/oauth2/v2/auth"
                + "?client_id=" + enc(clientId(ctx))
                + "&redirect_uri=" + enc(redirectUri(ctx))
                + "&state=" + enc(state)
                + "&response_type=code"
                + "&scope=" + enc(SCOPE)
                + "&code_challenge=" + enc(challenge)
                + "&code_challenge_method=S256"
                + "&access_type=offline&prompt=consent";
        return new Intent(Intent.ACTION_VIEW, Uri.parse(url));
    }

    public static boolean isRedirect(Uri uri) {
        if (uri == null || uri.getScheme() == null) return false;
        return uri.getScheme().startsWith(
                        "com.googleusercontent.apps.355967520448-")
                && "/oauth2redirect".equals(uri.getPath());
    }

    // Troca o codigo por tokens (thread de fundo). Callback na
    // thread chamadora do exchange; quem chama posta na UI.
    public static String handleRedirect(Context ctx, Uri uri) {
        String code = uri == null ? null : uri.getQueryParameter("code");
        String error = uri == null ? null : uri.getQueryParameter("error");
        if (error != null) return "Login cancelado/recusado: " + error;
        String expectedState = prefs(ctx).getString("oauth_state", "");
        String gotState = uri == null ? null
                : uri.getQueryParameter("state");
        if (expectedState.isEmpty() || !expectedState.equals(gotState)) {
            DiagLog.log("Drive: retorno de login com state invalido; "
                    + "ignorado por seguranca.");
            return "Retorno do login nao confere (state). Tente de novo.";
        }
        if (code == null || code.isEmpty()) return "Retorno do login sem codigo.";
        try {
            String verifier = prefs(ctx).getString("pkce_verifier", "");
            String body = "code=" + enc(code)
                    + "&client_id=" + enc(clientId(ctx))
                    + "&redirect_uri=" + enc(redirectUri(ctx))
                    + "&grant_type=authorization_code"
                    + "&code_verifier=" + enc(verifier);
            JSONObject tok = postForm("https://oauth2.googleapis.com/token", body);
            String emailAntes = accountEmail(ctx);
            saveTokens(ctx, tok);
            // Consentimento granular do Google: a pessoa pode
            // desmarcar a permissao do Drive e o login "conclui"
            // so com openid/email -- ai TODA chamada Drive da
            // 403 insufficientPermissions. Registrar o escopo
            // concedido (nunca o token) e avisar no log.
            String concedido = tok.optString("scope", "");
            DiagLog.log("Drive: escopos concedidos no login: "
                    + (concedido.isEmpty() ? "(nao informado)"
                                            : concedido));
            if (!concedido.isEmpty()
                    && !concedido.contains("auth/drive.file"))
                DiagLog.log("Drive: ATENCAO -- permissao do "
                        + "Drive NAO foi concedida na tela do "
                        + "Google. Saia e entre de novo marcando "
                        + "a permissao do Google Drive; sem ela "
                        + "tudo retorna 403.");
            fetchEmail(ctx);
            String emailAgora = accountEmail(ctx);
            if (!emailAntes.isEmpty() && !emailAgora.isEmpty()
                    && !emailAntes.equalsIgnoreCase(emailAgora)) {
                // Troca de conta sem sair: IDs de pasta/arquivo
                // cacheados sao da conta antiga e geram 403/404
                // na nova. Limpar so os caches de ID.
                SharedPreferences.Editor ed = prefs(ctx).edit();
                int limpos = 0;
                for (String k : prefs(ctx).getAll().keySet())
                    if (k.startsWith("folder_")
                            || k.startsWith("jsonfile_")) {
                        ed.remove(k); limpos++;
                    }
                ed.apply();
                DiagLog.log("Drive: conta trocada (" + emailAntes
                        + " -> " + emailAgora + "); limpei "
                        + limpos + " ID(s) de pasta/arquivo "
                        + "cacheados da conta antiga.");
            }
            DiagLog.log("Drive: login concluido"
                    + (accountEmail(ctx).isEmpty() ? "."
                            : " (" + accountEmail(ctx) + ")."));
            // v1.12-teste: publica presenca + manifesto rastreado.
            indexSyncDone = false;
            // Conta (re)logada: republica todos os dias, eles
            // podem nao existir nesta conta do Drive.
            synchronized (DIAS_LOCK) {
                indexDiasPublicado = false;
                manifestoDiasPendente = true;
            }
            indexDirty = true;
            schedulePresence(ctx, true);
            kick(ctx);
            return null;
        } catch (Exception e) {
            DiagLog.log("Drive: troca de codigo falhou: " + safe(e));
            return "Nao consegui concluir o login Google. Veja o Diagnostico.";
        }
    }

    private static void saveTokens(Context ctx, JSONObject tok) {
        SharedPreferences.Editor e = prefs(ctx).edit();
        String access = tok.optString("access_token", "");
        if (!access.isEmpty()) e.putString("access_token", access);
        String refresh = tok.optString("refresh_token", "");
        if (!refresh.isEmpty()) e.putString("refresh_token", refresh);
        long exp = System.currentTimeMillis()
                + Math.max(60, tok.optLong("expires_in", 3600) - 120) * 1000L;
        e.putLong("access_expires", exp);
        e.remove("pkce_verifier");
        e.remove("oauth_state");
        e.apply();
    }

    private static void fetchEmail(Context ctx) {
        try {
            String token = accessToken(ctx);
            if (token == null) return;
            JSONObject me = getJson(
                    "https://openidconnect.googleapis.com/v1/userinfo", token);
            String email = me.optString("email", "");
            if (!email.isEmpty())
                prefs(ctx).edit().putString("email", email).apply();
        } catch (Exception e) {
            DiagLog.log("Drive: nao li o e-mail da conta: " + safe(e));
        }
    }

    private static String accessToken(Context ctx) throws Exception {
        SharedPreferences p = prefs(ctx);
        String access = p.getString("access_token", "");
        if (!access.isEmpty()
                && System.currentTimeMillis() < p.getLong("access_expires", 0))
            return access;
        String refresh = p.getString("refresh_token", "");
        if (refresh.isEmpty() || !configured()) return null;
        String body = "client_id=" + enc(clientId(ctx))
                + "&grant_type=refresh_token"
                + "&refresh_token=" + enc(refresh);
        JSONObject tok = postForm("https://oauth2.googleapis.com/token", body);
        saveTokens(ctx, tok);
        return prefs(ctx).getString("access_token", "");
    }

    // ---------- Fila persistente ----------
    // Arquivo texto no diretorio privado: caminho \t tamanho \t
    // canal \t nomeCamera \t tentativas \t proximaTentativaMs
    private static File queueFile(Context ctx) {
        return new File(ctx.getFilesDir(), "drive-queue.tsv");
    }
    private static final Object QUEUE_LOCK = new Object();

    static class Item {
        String path; long size; int channel; String camName;
        int attempts; long nextTry;
    }

    private static List<Item> readQueue(Context ctx) {
        List<Item> out = new ArrayList<Item>();
        File f = queueFile(ctx);
        if (!f.exists()) return out;
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(
                    new FileInputStream(f), UTF8));
            String line;
            while ((line = r.readLine()) != null) {
                String[] p = line.split("\t", -1);
                if (p.length < 6) continue;
                Item it = new Item();
                it.path = p[0];
                it.size = parseLong(p[1]);
                it.channel = (int) parseLong(p[2]);
                it.camName = p[3];
                it.attempts = (int) parseLong(p[4]);
                it.nextTry = parseLong(p[5]);
                out.add(it);
            }
            r.close();
        } catch (Exception e) {
            DiagLog.log("Drive: leitura da fila falhou: " + safe(e));
        }
        return out;
    }

    private static void writeQueue(Context ctx, List<Item> items) {
        File f = queueFile(ctx);
        File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
        try {
            FileOutputStream out = new FileOutputStream(tmp);
            for (Item it : items) {
                String line = it.path + "\t" + it.size + "\t" + it.channel
                        + "\t" + it.camName.replace("\t", " ").replace("\n", " ")
                        + "\t" + it.attempts + "\t" + it.nextTry + "\n";
                out.write(line.getBytes(UTF8));
            }
            out.close();
            if (!tmp.renameTo(f)) {
                // Ultimo recurso: escreve direto.
                FileOutputStream direct = new FileOutputStream(f);
                FileInputStream in = new FileInputStream(tmp);
                byte[] buf = new byte[8192]; int n;
                while ((n = in.read(buf)) > 0) direct.write(buf, 0, n);
                in.close(); direct.close(); tmp.delete();
            }
        } catch (Exception e) {
            DiagLog.log("Drive: escrita da fila falhou: " + safe(e));
        }
    }

    public static int pendingCount(Context ctx) {
        synchronized (QUEUE_LOCK) { return readQueue(ctx).size(); }
    }
    public static long pendingBytes(Context ctx) {
        long total = 0;
        synchronized (QUEUE_LOCK) {
            for (Item it : readQueue(ctx)) total += it.size;
        }
        return total;
    }

    // Chave estavel de um segmento: canal + inicio da gravacao.
    // E a identidade usada p/ saber se ele ja esta no Drive, na
    // fila ou se ja subiu um dia (fileId muda a cada reenvio).
    static String chaveSegmento(int channel, long startMs) {
        return channel + "@" + startMs;
    }
    static String chaveSegmento(File f, int channel) {
        return chaveSegmento(channel,
                StorageProtocol.segmentStartMs(f, f.lastModified()));
    }

    // ---------- protecao da retencao local (16/12/2026) ----------
    // A poda local (manter 5 GB livres no aparelho) nunca pode
    // apagar copia que ainda nao subiu pro Drive: ela e a unica
    // copia. Snapshot unico por poda (fila + rastreio + lapides)
    // p/ nao reler os arquivos a cada segmento.
    public static class RetencaoLocal {
        boolean driveAtivo;
        final java.util.Set<String> naFila =
                new java.util.HashSet<String>();
        final java.util.Set<String> noDrive =
                new java.util.HashSet<String>();
        final java.util.Set<String> lapides =
                new java.util.HashSet<String>();
        // Inicio do segmento mais antigo ainda no manifesto.
        // Sem rastreio: MAX (tudo protegido, ver abaixo).
        long maisAntigoRastreado = Long.MAX_VALUE;

        // exigirDrive=false: modo so-local (ou pasta publica,
        // onde o fechamento nao enfileira) -- sobrescrita NVR
        // normal, so a fila protege.
        public boolean podeApagar(int channel, long startMs,
                                  boolean exigirDrive) {
            String chave = chaveSegmento(channel, startMs);
            // Na fila de upload: ainda nao subiu (ou reenvio a
            // caminho). Nunca apagar.
            if (naFila.contains(chave)) return false;
            if (!exigirDrive || !driveAtivo) return true;
            // Confirmado no Drive, ou apagado de la pelo teto de
            // proposito (lapide): a retencao local pode apagar.
            if (noDrive.contains(chave) || lapides.contains(chave))
                return true;
            // Nao rastreado dentro da era do manifesto: sumiu do
            // Drive sem lapide (ex.: teto apagou errado em
            // 15/12) ou nunca enfileirou -- copia de recuperacao,
            // proteger (o botao de reenvio resolve). Mais antigo
            // que o manifesto: ja saiu do index (teto de 5000) ou
            // e de antes do Drive; sem essa saida a poda travaria
            // e o aparelho encheria ate parar de gravar.
            // Copia nao rastreada com mais de 48h tambem sai:
            // sem isso, segmentos que nunca enfileiram (ex.:
            // conversao da teimosa) travam a poda e o aparelho
            // enche abaixo da reserva de 5 GB (18/12/2026:
            // 2800 protegidos, 3,6 GB livres).
            return startMs < maisAntigoRastreado
                    || startMs < System.currentTimeMillis()
                            - 48L * 3600 * 1000;
        }
    }

    public static RetencaoLocal retencaoLocal(Context ctx) {
        RetencaoLocal r = new RetencaoLocal();
        if (ctx == null) {
            // Sem contexto nao da p/ confirmar nada: protege tudo
            // que nao for so-local declarado por quem chama.
            r.driveAtivo = true;
            return r;
        }
        r.driveAtivo = active(ctx);
        synchronized (QUEUE_LOCK) {
            for (Item it : readQueue(ctx))
                r.naFila.add(chaveSegmento(new File(it.path),
                        it.channel));
        }
        synchronized (INDEX_LOCK) {
            for (Tracked t : readTracking(ctx)) {
                r.noDrive.add(chaveSegmento(t.channel, t.startMs));
                if (t.startMs < r.maisAntigoRastreado)
                    r.maisAntigoRastreado = t.startMs;
            }
        }
        r.lapides.addAll(readTombstones(ctx));
        return r;
    }

    // Chamado ao fechar cada segmento (thread de gravacao):
    // so enfileira e acorda o trabalhador, nunca bloqueia.
    public static void enqueue(Context ctx, File segment, int channel,
                               String camName) {
        if (ctx == null || segment == null || !segment.exists()) return;
        synchronized (QUEUE_LOCK) {
            List<Item> items = readQueue(ctx);
            for (Item it : items)
                if (it.path.equals(segment.getAbsolutePath())) return;
            Item it = new Item();
            it.path = segment.getAbsolutePath();
            it.size = segment.length();
            it.channel = channel;
            it.camName = camName == null ? "" : camName;
            it.attempts = 0;
            it.nextTry = 0;
            items.add(it);
            writeQueue(ctx, items);
            DiagLog.log("Drive: segmento enfileirado " + segment.getName()
                    + " (" + it.size + " bytes); pendentes=" + items.size()
                    + (configured() ? "" : "; aguardando projeto Google")
                    + (loggedIn(ctx) ? "" : "; aguardando login") + ".");
        }
        kick(ctx);
    }

    // Enfileira um lote (reenvio de copias locais) com uma so
    // leitura/escrita da fila; pula caminho ou canal+inicio que
    // ja estejam na fila. Retorna quantos entraram.
    private static int enqueueLote(Context ctx, List<Item> novos) {
        int added = 0;
        synchronized (QUEUE_LOCK) {
            List<Item> items = readQueue(ctx);
            java.util.Set<String> caminhos =
                    new java.util.HashSet<String>();
            java.util.Set<String> chaves =
                    new java.util.HashSet<String>();
            for (Item it : items) {
                caminhos.add(it.path);
                chaves.add(chaveSegmento(new File(it.path), it.channel));
            }
            for (Item it : novos) {
                String chave = chaveSegmento(new File(it.path),
                        it.channel);
                if (caminhos.contains(it.path)
                        || chaves.contains(chave)) continue;
                items.add(it);
                caminhos.add(it.path);
                chaves.add(chave);
                added++;
            }
            if (added > 0) writeQueue(ctx, items);
        }
        if (added > 0) kick(ctx);
        return added;
    }

    // ---------- Trabalhador de upload ----------
    private static volatile boolean workerRunning = false;

    public static void kick(final Context ctx) {
        if (ctx == null) return;
        kickShareWorker(ctx);
        startPresenceHeartbeat(ctx);
        final Context app = ctx.getApplicationContext();
        synchronized (DriveStorage.class) {
            if (workerRunning) return;
            workerRunning = true;
        }
        new Thread(new Runnable() {
            @Override public void run() {
                try { workerLoop(app); }
                catch (Exception e) {
                    DiagLog.log("Drive: trabalhador parou: " + safe(e));
                } finally {
                    synchronized (DriveStorage.class) { workerRunning = false; }
                }
            }
        }, "nvcat-drive").start();
    }

    private static void workerLoop(Context ctx) throws Exception {
        while (true) {
            Item head;
            synchronized (QUEUE_LOCK) {
                List<Item> items = readQueue(ctx);
                if (items.isEmpty()) return;
                // Prioridade: segmento recente (ultimos 30 min)
                // fura o backlog de reenvio de copias antigas --
                // a familia nao espera horas pelo video novo so
                // porque um reenvio grande esta na frente. Sem
                // recente devido, vai o mais antigo devido; se
                // todos estao em backoff, o de menor nextTry.
                long agora = System.currentTimeMillis();
                head = null;
                long headStart = Long.MAX_VALUE;
                for (Item it : items) {
                    if (it.nextTry > agora) continue;
                    long start = StorageProtocol.segmentStartMs(
                            new File(it.path), 0);
                    boolean recente = start > agora - 30L * 60L * 1000L;
                    boolean headRecente = head != null
                            && headStart > agora - 30L * 60L * 1000L;
                    if (head == null
                            || (recente && !headRecente)
                            || (recente == headRecente
                                    && start < headStart)) {
                        head = it;
                        headStart = start;
                    }
                }
                if (head == null) {
                    head = items.get(0);
                    for (Item it : items)
                        if (it.nextTry < head.nextTry) head = it;
                }
            }
            if (!configured() || !loggedIn(ctx)) {
                DiagLog.log("Drive: fila aguardando "
                        + (!configured() ? "projeto Google (client ID)"
                                          : "login Google")
                        + "; pendentes=" + pendingCount(ctx) + ".");
                return;
            }
            long wait = head.nextTry - System.currentTimeMillis();
            if (wait > 0) { Thread.sleep(Math.min(wait, 60000)); continue; }
            if (!networkAllowed(ctx)) {
                // Internet caiu ou so-Wi-Fi ligado em rede movel:
                // espera e tenta de novo (a fila e persistente).
                Thread.sleep(30000);
                continue;
            }
            File file = new File(head.path);
            if (!file.exists() || file.length() < 1024) {
                DiagLog.log("Drive: segmento sumiu do disco, saindo da fila: "
                        + head.path);
                removeFromQueue(ctx, head.path);
                continue;
            }
            try {
                String fileId = uploadOne(ctx, head, file);
                removeFromQueue(ctx, head.path);
                // v1.12-teste: guarda o fileId p/ o index.json
                // (manifesto da nuvem que o site le). Falha aqui
                // nunca desfaz o upload nem trava a fila.
                recordUploaded(ctx, head, file, fileId);
                enfileirarCompartilhar(ctx, fileId);
                SharedPreferences p = prefs(ctx);
                p.edit().putLong("uploaded_count", uploadedCount(ctx) + 1)
                        .putLong("uploaded_bytes",
                                uploadedBytes(ctx) + file.length())
                        .putString("last_error", "").apply();
                DiagLog.log("Drive: enviado " + file.getName()
                        + " (" + file.length() + " bytes); pendentes="
                        + pendingCount(ctx) + ". Copia local mantida "
                        + "(teste nao apaga gravacao local).");
                enforceCap(ctx, file.length(), fileId);
            } catch (Exception e) {
                String msg = safe(e);
                prefs(ctx).edit().putString("last_error", msg).apply();
                long backoff = Math.min(15L * 60L * 1000L,
                        30000L << Math.min(head.attempts, 5));
                // 403 no upload = Drive cheio (cota). O teto so
                // apagava DEPOIS de um upload dar certo, entao com
                // a cota cheia nada subia, nada era apagado e a
                // fila travava p/ sempre (16/12 05:32, 166
                // pendentes). Liberar espaco um a um ANTES da
                // nova tentativa quebra o impasse.
                // 403 so e cota cheia com o reason confirmado
                // no corpo (storageQuotaExceeded/quotaExceeded).
                // 403 de permissao (conta nova sem escopo
                // drive.file concedido, pasta de outra conta)
                // NAO apaga nada e o log diz o motivo real --
                // campo 17/12/2026.
                boolean cotaConfirmada = msg.contains("HTTP 403")
                        && (msg.contains("storageQuotaExceeded")
                            || msg.contains("quotaExceeded"));
                if (msg.contains("HTTP 403") && !cotaConfirmada)
                    DiagLog.log("Drive: upload levou 403 SEM "
                            + "confirmacao de cota; nao apago "
                            + "nada. Motivo no erro abaixo.");
                if (cotaConfirmada
                        && liberarEspacoQuota(ctx, file.length()) > 0)
                    backoff = 30000L;
                synchronized (QUEUE_LOCK) {
                    List<Item> items = readQueue(ctx);
                    for (Item it : items) {
                        if (it.path.equals(head.path)) {
                            it.attempts++;
                            it.nextTry = System.currentTimeMillis() + backoff;
                        }
                    }
                    writeQueue(ctx, items);
                }
                DiagLog.log("Drive: upload falhou (" + file.getName()
                        + "): " + msg + "; nova tentativa em "
                        + (backoff / 1000) + "s.");
                Thread.sleep(Math.min(backoff, 60000));
            }
        }
    }

    private static void removeFromQueue(Context ctx, String path) {
        synchronized (QUEUE_LOCK) {
            List<Item> items = readQueue(ctx);
            List<Item> keep = new ArrayList<Item>();
            for (Item it : items) if (!it.path.equals(path)) keep.add(it);
            writeQueue(ctx, keep);
        }
    }

    private static boolean networkAllowed(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            if (Build.VERSION.SDK_INT >= 23) {
                Network net = cm.getActiveNetwork();
                if (net == null) return false;
                NetworkCapabilities caps = cm.getNetworkCapabilities(net);
                if (caps == null
                        || !caps.hasCapability(
                                NetworkCapabilities.NET_CAPABILITY_INTERNET))
                    return false;
                if (wifiOnly(ctx)
                        && !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                        && !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
                    return false;
                return true;
            }
            android.net.NetworkInfo info = cm.getActiveNetworkInfo();
            if (info == null || !info.isConnected()) return false;
            if (wifiOnly(ctx)
                    && info.getType() != ConnectivityManager.TYPE_WIFI
                    && info.getType() != ConnectivityManager.TYPE_ETHERNET)
                return false;
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    // ---------- Drive API v3 ----------
    // Retorna o fileId criado no Drive (v1.12-teste, p/ o
    // index.json); "" se a resposta final nao trouxer o id.
    private static String uploadOne(Context ctx, Item item, File file)
            throws Exception {
        String token = accessToken(ctx);
        if (token == null || token.isEmpty())
            throw new Exception("sem token (login necessario)");
        // Estrutura: NV-CAT/canalNN_nome/AAAA-MM-DD/segmento.mp4
        String rel = PublicStorage.relativeDirFor(file);
        String[] parts = rel.split("/");
        String folderId = ensureFolder(ctx, token, "NV-CAT", null);
        // rel = Download/Gravacoes NV-CAT/canalNN_nome/AAAA-MM-DD/segmentos
        boolean achouCanal = false;
        for (int i = 0; i < parts.length; i++) {
            if (parts[i].startsWith("canal")) {
                folderId = ensureFolder(ctx, token, parts[i], folderId);
                if (i + 1 < parts.length)
                    folderId = ensureFolder(ctx, token, parts[i + 1], folderId);
                achouCanal = true;
                break;
            }
        }
        if (!achouCanal) {
            // Copia local fora do layout canalNN (ex.: pasta
            // publica no reenvio): monta canal/data pelo item,
            // nunca joga o segmento solto na raiz do Drive.
            long start = StorageProtocol.segmentStartMs(file,
                    file.lastModified());
            String canal = String.format(Locale.US, "canal%02d_%s",
                    item.channel + 1,
                    StorageProtocol.sanitizeName(
                            item.camName == null || item.camName.isEmpty()
                                    ? "Camera " + (item.channel + 1)
                                    : item.camName));
            folderId = ensureFolder(ctx, token, canal, folderId);
            folderId = ensureFolder(ctx, token,
                    StorageProtocol.dayName(start), folderId);
        }

        JSONObject meta = new JSONObject();
        meta.put("name", file.getName());
        meta.put("mimeType", "video/mp4");
        JSONArray parents = new JSONArray();
        parents.put(folderId);
        meta.put("parents", parents);

        HttpURLConnection init = open(
                "https://www.googleapis.com/upload/drive/v3/files"
                        + "?uploadType=resumable");
        init.setRequestMethod("POST");
        init.setRequestProperty("Authorization", "Bearer " + token);
        init.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        init.setRequestProperty("X-Upload-Content-Type", "video/mp4");
        init.setRequestProperty("X-Upload-Content-Length",
                String.valueOf(file.length()));
        init.setDoOutput(true);
        OutputStream os = init.getOutputStream();
        os.write(meta.toString().getBytes(UTF8));
        os.close();
        int code = init.getResponseCode();
        String session = init.getHeaderField("Location");
        String erroInit = "";
        if (code >= 400) {
            try { erroInit = readAll(init.getErrorStream()); }
            catch (Exception ignored) {}
        }
        drain(init);
        if ((code != 200 && code != 201) || session == null)
            throw new Exception("inicio do upload HTTP " + code
                    + resumoErro(erroInit));

        // Envio em blocos retomaveis (multiplo de 256 KB, como a
        // API exige), em streaming: nunca carrega o bloco inteiro
        // na memoria (v1.16, celular fraco). Bloco de 1 MB em
        // aparelho fraco, 4 MB nos demais.
        MemProfile.init(ctx);
        long blocoMax = MemProfile.tier() == MemProfile.HIGH
                ? 4L * 1024L * 1024L : 1L * 1024L * 1024L;
        long offset = 0;
        long total = file.length();
        String fileId = "";
        RandomAccessFile raf = new RandomAccessFile(file, "r");
        byte[] buf = new byte[64 * 1024];
        try {
            while (offset < total) {
                int chunk = (int) Math.min(blocoMax, total - offset);
                raf.seek(offset);
                HttpURLConnection put = open(session);
                put.setRequestMethod("PUT");
                put.setRequestProperty("Content-Range",
                        "bytes " + offset + "-" + (offset + chunk - 1)
                                + "/" + total);
                put.setDoOutput(true);
                put.setFixedLengthStreamingMode(chunk);
                OutputStream po = put.getOutputStream();
                int restante = chunk;
                while (restante > 0) {
                    int n = raf.read(buf, 0, Math.min(buf.length, restante));
                    if (n < 0) break;
                    po.write(buf, 0, n);
                    restante -= n;
                }
                po.close();
                int pc = put.getResponseCode();
                String range = put.getHeaderField("Range");
                // Resposta final (200/201) traz o recurso criado
                // com o fileId; 308/erro nao tem corpo util.
                String respBody = "";
                try {
                    respBody = readAll(pc >= 400
                            ? put.getErrorStream()
                            : put.getInputStream());
                } catch (Exception ignored) {}
                if (pc == 200 || pc == 201) {
                    try {
                        fileId = new JSONObject(respBody)
                                .optString("id", "");
                    } catch (Exception ignored) {}
                    offset = total;
                    break;
                }
                if (pc == 308) {
                    long next = offset + chunk;
                    if (range != null && range.startsWith("bytes=0-")) {
                        try {
                            next = Long.parseLong(
                                    range.substring(8).trim()) + 1;
                        } catch (Exception ignored) {}
                    }
                    offset = next;
                    continue;
                }
                throw new Exception("bloco do upload HTTP " + pc
                        + resumoErro(respBody));
            }
        } finally {
            raf.close();
        }
        if (fileId.isEmpty()) {
            // Reserva: procura o arquivo recem-criado na pasta.
            try {
                fileId = findFileId(ctx, token, folderId, file.getName());
            } catch (Exception ignored) {}
        }
        return fileId;
    }

    private static String findFileId(Context ctx, String token,
                                     String parentId, String name)
            throws Exception {
        String q = "name='" + name.replace("'", "\\'")
                + "' and trashed=false"
                + (parentId == null ? ""
                        : " and '" + parentId + "' in parents");
        JSONObject list = getJson("https://www.googleapis.com/drive/v3/files"
                + "?q=" + enc(q)
                + "&fields=files(id,name,createdTime)"
                + "&orderBy=createdTime desc&pageSize=5", token);
        JSONArray files = list.optJSONArray("files");
        if (files != null && files.length() > 0)
            return files.getJSONObject(0).optString("id", "");
        return "";
    }

    private static String ensureFolder(Context ctx, String token,
                                       String name, String parentId)
            throws Exception {
        String cacheKey = "folder_" + (parentId == null ? "root" : parentId)
                + "_" + name;
        String cached = prefs(ctx).getString(cacheKey, "");
        if (!cached.isEmpty()) return cached;
        String q = "name='" + name.replace("'", "\\'")
                + "' and mimeType='application/vnd.google-apps.folder'"
                + " and trashed=false"
                + (parentId == null ? "" : " and '" + parentId + "' in parents");
        JSONObject list = getJson("https://www.googleapis.com/drive/v3/files"
                + "?q=" + enc(q) + "&fields=files(id,name)&pageSize=5", token);
        JSONArray files = list.optJSONArray("files");
        if (files != null && files.length() > 0) {
            String id = files.getJSONObject(0).optString("id", "");
            if (!id.isEmpty()) {
                prefs(ctx).edit().putString(cacheKey, id).apply();
                return id;
            }
        }
        JSONObject meta = new JSONObject();
        meta.put("name", name);
        meta.put("mimeType", "application/vnd.google-apps.folder");
        if (parentId != null) {
            JSONArray parents = new JSONArray();
            parents.put(parentId);
            meta.put("parents", parents);
        }
        JSONObject created = postJson(
                "https://www.googleapis.com/drive/v3/files?fields=id",
                meta.toString(), token);
        String id = created.optString("id", "");
        if (id.isEmpty()) throw new Exception("nao criei a pasta " + name);
        prefs(ctx).edit().putString(cacheKey, id).apply();
        return id;
    }

    // Data da gravacao pelo nome AAAA-MM-DD_HH-MM-SS.mp4.
    // Nome invalido: Long.MAX_VALUE (vai pro fim da fila de
    // exclusao -- nunca apagar primeiro o que nao sabemos datar).
    private static long gravacaoMs(JSONObject f) {
        try {
            String n = f.optString("name", "");
            if (n.length() >= 19)
                return new java.text.SimpleDateFormat(
                        "yyyy-MM-dd_HH-mm-ss", Locale.US)
                        .parse(n.substring(0, 19)).getTime();
        } catch (Exception ignored) {}
        return Long.MAX_VALUE;
    }

    // Teto de GB (16/12/2026, pedido do Christian): margem de
    // seguranca de 2 GB -- teto definido 15 GB = uso maximo
    // 13 GB. Acima do teto efetivo, apaga os mais antigos UM A
    // UM (sequencial, nunca em lote) ate restaurar a margem.
    // Caminho normal usa a soma do rastreio local (sem listar o
    // Drive a cada segmento, que pesava no celular fraco); uma
    // auditoria com listagem a cada ~30 min pega o que o rastreio
    // nao ve (duplicados/orfaos), tambem com limite pequeno.
    private static volatile long lastCapCheckMs = 0;

    private static boolean apagarDoDrive(String token, String id) {
        try {
            HttpURLConnection del = open(
                    "https://www.googleapis.com/drive/v3/files/" + enc(id));
            del.setRequestMethod("DELETE");
            del.setRequestProperty("Authorization", "Bearer " + token);
            int code = del.getResponseCode();
            drain(del);
            return code == 200 || code == 204;
        } catch (Exception e) {
            return false;
        }
    }

    // Resumo curto do corpo de erro da API p/ o log dizer o
    // motivo real (ex.: storageQuotaExceeded) em vez de so "403".
    private static String resumoErro(String body) {
        if (body == null || body.trim().isEmpty()) return "";
        // Corpo padrao da API: {error:{code,message,errors:[
        // {domain,reason,message}],status}}. reason e o que
        // distingue cota cheia (storageQuotaExceeded) de
        // permissao negada (insufficientPermissions /
        // appNotAuthorizedToFile) -- campo 17/12/2026: conta
        // nova so retornava "403" pelado e nao dava p/ saber.
        try {
            JSONObject err = new JSONObject(body)
                    .optJSONObject("error");
            if (err != null) {
                String reason = "", msg = err.optString("message", "");
                JSONArray errs = err.optJSONArray("errors");
                if (errs != null && errs.length() > 0) {
                    JSONObject e0 = errs.optJSONObject(0);
                    if (e0 != null) {
                        reason = e0.optString("reason", "");
                        if (msg.isEmpty())
                            msg = e0.optString("message", "");
                    }
                }
                String status = err.optString("status", "");
                StringBuilder sb = new StringBuilder(" [");
                if (!reason.isEmpty()) sb.append(reason);
                if (!status.isEmpty() && !status.equals(reason))
                    sb.append(sb.length() > 2 ? "/" : "").append(status);
                if (!msg.isEmpty()) {
                    if (msg.length() > 140)
                        msg = msg.substring(0, 140) + "...";
                    sb.append(sb.length() > 2 ? ": " : "").append(msg);
                }
                sb.append("]");
                if (sb.length() > 3) return sb.toString();
            }
        } catch (Exception ignored) {}
        String b = body.replaceAll("\\s+", " ").trim();
        if (b.length() > 180) b = b.substring(0, 180) + "...";
        return " [" + b + "]";
    }

    // Drive cheio (403 de cota): apaga os segmentos MAIS ANTIGOS
    // um a um ate o uso voltar ao teto efetivo (definido menos
    // a margem de 2 GB) -- e essa margem que destrava a fila.
    // Se o rastreio ja esta dentro do teto efetivo, libera so o
    // necessario p/ caber o proximo upload (max. 4 por rodada):
    // a cota real inclui Gmail/Fotos/lixeira e duplicados que o
    // rastreio nao ve. Retorna bytes liberados.
    private static long liberarEspacoQuota(Context ctx,
                                           long bytesNecessarios) {
        try {
            String token = accessToken(ctx);
            if (token == null || token.isEmpty()) return 0;
            List<Tracked> tracked = readTracking(ctx);
            Collections.sort(tracked, new Comparator<Tracked>() {
                @Override public int compare(Tracked a, Tracked b) {
                    if (a.startMs != b.startMs)
                        return Long.compare(a.startMs, b.startMs);
                    return a.name.compareTo(b.name);
                }
            });
            long total = 0;
            for (Tracked t : tracked) total += t.bytes;
            long capEfetivo = effectiveCapBytes(ctx);
            // Acima do teto efetivo: apagar um a um ate a margem
            // (sem limite de 4 -- e o que restaura os 2 GB livres).
            // Dentro dele: so o folego p/ o proximo upload.
            boolean ateMargem = total > capEfetivo;
            long alvo = ateMargem
                    ? total - capEfetivo
                    : Math.max(bytesNecessarios * 2, 1);
            long liberado = 0;
            int deleted = 0;
            String primeiro = "", ultimo = "";
            List<String> deletedIds = new ArrayList<String>();
            for (Tracked t : tracked) {
                if (liberado >= alvo
                        || (!ateMargem && deleted >= 4)) break;
                if (t.fileId == null || t.fileId.isEmpty()) continue;
                if (!apagarDoDrive(token, t.fileId)) continue;
                liberado += t.bytes;
                deleted++;
                if (primeiro.isEmpty()) primeiro = t.name;
                ultimo = t.name;
                deletedIds.add(t.fileId);
            }
            if (!deletedIds.isEmpty())
                removeFromTracking(ctx, deletedIds);
            if (deleted > 0)
                DiagLog.log("Drive: cota cheia (403): apaguei "
                        + deleted + " segmento(s) antigo(s) um a um ("
                        + primeiro + " .. " + ultimo + "), liberados ~"
                        + NvrService.formatBytes(liberado)
                        + (ateMargem
                            ? " p/ restaurar a margem de "
                              + SAFETY_MARGIN_GB + " GB (teto "
                              + capGb(ctx) + " GB, uso maximo "
                              + effectiveCapGb(ctx) + " GB; uso agora ~"
                              + NvrService.formatBytes(total - liberado)
                              + ")."
                            : " p/ a fila voltar a subir."));
            else
                DiagLog.log("Drive: cota cheia (403), mas nao "
                        + "consegui apagar segmento antigo p/ "
                        + "liberar espaco.");
            return liberado;
        } catch (Exception e) {
            DiagLog.log("Drive: liberar espaco da cota falhou: "
                    + safe(e));
            return 0;
        }
    }

    private static void enforceCap(Context ctx, long bytesNovos,
                                   String fileIdNovo) {
        // Margem de seguranca de 2 GB (16/12/2026): uso acima do
        // teto efetivo (definido - 2 GB) apaga os mais antigos
        // UM A UM ate voltar a margem, mesmo com fila grande --
        // sem margem a cota enche e a fila trava (403). Nunca
        // apaga o segmento que acabou de subir.
        try {
            long cap = effectiveCapBytes(ctx);
            List<Tracked> tracked = readTracking(ctx);
            Collections.sort(tracked, new Comparator<Tracked>() {
                @Override public int compare(Tracked a, Tracked b) {
                    if (a.startMs != b.startMs)
                        return Long.compare(a.startMs, b.startMs);
                    return a.name.compareTo(b.name);
                }
            });
            long total = 0;
            for (Tracked t : tracked) total += t.bytes;
            if (total > cap) {
                String token = accessToken(ctx);
                if (token == null || token.isEmpty()) return;
                long liberado = 0;
                int deleted = 0;
                String primeiro = "", ultimo = "";
                List<String> deletedIds = new ArrayList<String>();
                for (Tracked t : tracked) {
                    if (total <= cap) break;
                    if (t.fileId == null || t.fileId.isEmpty()) continue;
                    // Nunca apagar o segmento que acabou de subir.
                    if (t.fileId.equals(fileIdNovo)) continue;
                    if (!apagarDoDrive(token, t.fileId)) continue;
                    total -= t.bytes;
                    liberado += t.bytes;
                    deleted++;
                    if (primeiro.isEmpty()) primeiro = t.name;
                    ultimo = t.name;
                    deletedIds.add(t.fileId);
                }
                if (!deletedIds.isEmpty())
                    removeFromTracking(ctx, deletedIds);
                if (deleted > 0)
                    DiagLog.log("Drive: teto de " + capGb(ctx)
                            + " GB (uso maximo " + effectiveCapGb(ctx)
                            + " GB, margem de " + SAFETY_MARGIN_GB
                            + " GB): apaguei " + deleted
                            + " segmento(s) antigo(s) um a um ("
                            + primeiro + " .. " + ultimo
                            + ") ate restaurar a margem; uso ~"
                            + NvrService.formatBytes(total)
                            + (total > cap
                                ? "; ainda faltam ~"
                                  + NvrService.formatBytes(total - cap)
                                  + " (nao consegui apagar mais antigos "
                                  + "nesta rodada)."
                                : "."));
                return;
            }
            // Rastreio dentro do teto: auditoria periodica com
            // listagem pega duplicados/orfaos fora do rastreio.
            long agora = System.currentTimeMillis();
            if (agora - lastCapCheckMs < 30L * 60L * 1000L) return;
            lastCapCheckMs = agora;
            String token = accessToken(ctx);
            if (token == null || token.isEmpty()) return;
            List<JSONObject> all = new ArrayList<JSONObject>();
            String pageToken = null;
            do {
                String url = "https://www.googleapis.com/drive/v3/files"
                        + "?q=" + enc("mimeType='video/mp4' and trashed=false")
                        + "&fields=nextPageToken,files(id,name,size,createdTime)"
                        + "&orderBy=createdTime&pageSize=1000"
                        + (pageToken == null ? ""
                                : "&pageToken=" + enc(pageToken));
                JSONObject page = getJson(url, token);
                JSONArray files = page.optJSONArray("files");
                if (files != null)
                    for (int i = 0; i < files.length(); i++)
                        all.add(files.getJSONObject(i));
                pageToken = page.optString("nextPageToken", null);
            } while (pageToken != null && !pageToken.isEmpty());
            // Quem manda e a data da GRAVACAO (nome do arquivo);
            // createdTime (data do upload) so desempata -- ordenar
            // por ele apagou o meio de 15/12 mantendo 14/12.
            Collections.sort(all, new Comparator<JSONObject>() {
                @Override public int compare(JSONObject a, JSONObject b) {
                    long ga = gravacaoMs(a), gb = gravacaoMs(b);
                    if (ga != gb) return Long.compare(ga, gb);
                    return a.optString("createdTime", "")
                            .compareTo(b.optString("createdTime", ""));
                }
            });
            long totalReal = 0;
            for (JSONObject f : all)
                totalReal += parseLong(f.optString("size", "0"));
            if (totalReal <= cap) return;
            // Auditoria tambem apaga um a um ate a margem.
            int deleted = 0;
            String primeiro = "", ultimo = "";
            List<String> deletedIds = new ArrayList<String>();
            for (JSONObject f : all) {
                if (totalReal <= cap) break;
                String id = f.optString("id", "");
                long size = parseLong(f.optString("size", "0"));
                if (id.isEmpty() || id.equals(fileIdNovo)) continue;
                if (!apagarDoDrive(token, id)) continue;
                totalReal -= size;
                deleted++;
                if (primeiro.isEmpty()) primeiro = f.optString("name", "?");
                ultimo = f.optString("name", "?");
                deletedIds.add(id);
            }
            if (!deletedIds.isEmpty()) removeFromTracking(ctx, deletedIds);
            if (deleted > 0)
                DiagLog.log("Drive: auditoria do teto de " + capGb(ctx)
                        + " GB (uso maximo " + effectiveCapGb(ctx)
                        + " GB, margem de " + SAFETY_MARGIN_GB
                        + " GB): apaguei " + deleted
                        + " segmento(s) antigo(s) um a um ("
                        + primeiro + " .. " + ultimo + "); uso real ~"
                        + NvrService.formatBytes(totalReal)
                        + (totalReal > cap
                            ? "; ainda faltam ~"
                              + NvrService.formatBytes(totalReal - cap)
                              + " p/ a margem."
                            : "."));
        } catch (Exception e) {
            DiagLog.log("Drive: conferir teto falhou: " + safe(e));
        }
    }

    // ---------- Convites de familia (15/12/2026) ----------
    // Um aparelho grava; a familia assiste no NV-CAT Viewer.
    // Mecanismo: compartilhar (reader) a pasta NV-CAT + index.json
    // + presence.json com o e-mail Google do convidado via
    // permissions.create. O escopo drive.file permite compartilhar
    // arquivos que o app criou (metodo lista drive.file como
    // escopo aceito). O lado convidado e o gargalo conhecido:
    // drive.file so enxerga arquivos criados/abertos pelo app para
    // AQUELE usuario, entao o Viewer tenta sharedWithMe + IDs
    // diretos do codigo de convite e loga o resultado; se o Google
    // esconder, o caminho garantido e drive.readonly (restrito,
    // verificacao + auditoria CASA) -- nao adotado.
    public static class Convidado {
        public String email = "", nome = "", permissaoId = "", papel = "";
    }

    private static String pastaRaizId(Context ctx, String token)
            throws Exception {
        return ensureFolder(ctx, token, "NV-CAT", null);
    }

    private static String compartilharReader(String token, String fileId,
                                             String email,
                                             boolean notificar)
            throws Exception {
        JSONObject body = new JSONObject();
        body.put("type", "user");
        body.put("role", "reader");
        body.put("emailAddress", email);
        String url = "https://www.googleapis.com/drive/v3/files/"
                + enc(fileId) + "/permissions?fields=id,emailAddress,role"
                + "&sendNotificationEmail=" + (notificar ? "true" : "false");
        if (notificar) {
            String msg = "Voce foi convidado para assistir as gravacoes "
                    + "das cameras da familia no NV-CAT Viewer. "
                    + "Instale o NV-CAT Viewer e entre com esta conta Google.";
            url += "&emailMessage=" + enc(msg);
        }
        JSONObject r = postJson(url, body.toString(), token);
        return r.optString("id", "");
    }
    private static void compartilharReader(String token, String fileId,
                                           String email) throws Exception {
        compartilharReader(token, fileId, email, true);
    }

    // ---------- Compartilhar segmentos com convidados ----------
    // Causa raiz (campo 15/12/2026): pasta/index/presence eram
    // compartilhados no convite, mas cada segmento novo subia SEM
    // permissao individual; com drive.file o Viewer do convidado
    // recebia HTTP 404 ao baixar pelo fileId e dependia do
    // provedor SAF (que congela em cache). Correcao: fila
    // persistente assincrona que aplica reader (sem e-mail) em
    // cada segmento/index/presence para cada convidado ativo,
    // guarda o permissionId p/ revogar depois, retry com backoff
    // e ritmo limitado (1 a cada ~250 ms) p/ nao bater rate limit.
    private static final Object SHARE_LOCK = new Object();
    private static volatile boolean shareWorkerRunning = false;
    private static final int RETROATIVO_MAX = 500;

    private static java.util.List<String> convidadosLocais(Context ctx) {
        java.util.List<String> out = new ArrayList<String>();
        String raw = prefs(ctx).getString("familia_convidados", "");
        for (String e : raw.split("\n")) {
            e = e.trim().toLowerCase();
            if (!e.isEmpty() && !out.contains(e)) out.add(e);
        }
        return out;
    }
    private static void salvarConvidadoLocal(Context ctx, String email,
                                             boolean adicionar) {
        java.util.List<String> lista = convidadosLocais(ctx);
        String e = email.trim().toLowerCase();
        if (adicionar) { if (!lista.contains(e)) lista.add(e); }
        else lista.remove(e);
        StringBuilder sb = new StringBuilder();
        for (String x : lista) sb.append(x).append("\n");
        prefs(ctx).edit().putString("familia_convidados",
                sb.toString()).apply();
    }

    private static File shareQueueFile(Context ctx) {
        return new File(ctx.getFilesDir(), "drive-share-queue.tsv");
    }
    private static File sharePermsFile(Context ctx) {
        return new File(ctx.getFilesDir(), "drive-share-perms.tsv");
    }
    // linhas: acao(S/R) \t fileId \t email \t permissionId \t tentativas \t proximaMs
    private static java.util.List<String[]> lerTsv(File f) {
        java.util.List<String[]> out = new ArrayList<String[]>();
        if (!f.exists()) return out;
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(
                    new FileInputStream(f), UTF8));
            String line;
            while ((line = r.readLine()) != null) {
                String[] p = line.split("\t", -1);
                if (p.length >= 3) out.add(p);
            }
            r.close();
        } catch (Exception e) {
            DiagLog.log("Familia: leitura de " + f.getName()
                    + " falhou: " + safe(e));
        }
        return out;
    }
    private static void escreverTsv(File f, java.util.List<String[]> rows) {
        File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
        try {
            FileOutputStream out = new FileOutputStream(tmp);
            for (String[] p : rows) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < p.length; i++) {
                    if (i > 0) sb.append("\t");
                    sb.append(p[i] == null ? "" : p[i]);
                }
                out.write((sb.toString() + "\n").getBytes(UTF8));
            }
            out.close();
            if (!tmp.renameTo(f)) {
                FileOutputStream direct = new FileOutputStream(f);
                FileInputStream in = new FileInputStream(tmp);
                byte[] buf = new byte[8192]; int n;
                while ((n = in.read(buf)) > 0) direct.write(buf, 0, n);
                in.close(); direct.close(); tmp.delete();
            }
        } catch (Exception e) {
            DiagLog.log("Familia: escrita de " + f.getName()
                    + " falhou: " + safe(e));
        }
    }
    private static boolean jaCompartilhado(Context ctx, String fileId,
                                           String email) {
        for (String[] p : lerTsv(sharePermsFile(ctx)))
            if (p[0].equals(fileId) && p[1].equalsIgnoreCase(email))
                return true;
        return false;
    }
    // Enfileira reader p/ todos os convidados ativos (nao bloqueia).
    // PRIORIDADE (campo 15/12/2026): segmento novo fura a fila.
    // Antes ele entrava no FIM, atras de backlog de milhares de
    // permissoes antigas (reconstrucao do index), e o convidado
    // tomava 404 justamente nos segmentos recentes. Se ja estiver
    // na fila fundo, promove pra frente.
    static void enfileirarCompartilhar(Context ctx, String fileId) {
        if (ctx == null || fileId == null || fileId.isEmpty()) return;
        java.util.List<String> guests = convidadosLocais(ctx);
        if (guests.isEmpty()) return;
        synchronized (SHARE_LOCK) {
            java.util.List<String[]> q = lerTsv(shareQueueFile(ctx));
            java.util.List<String[]> frente =
                    new ArrayList<String[]>();
            for (String email : guests) {
                if (jaCompartilhado(ctx, fileId, email)) continue;
                String[] existente = null;
                for (String[] p : q)
                    if ("S".equals(p[0]) && p[1].equals(fileId)
                            && p[2].equalsIgnoreCase(email))
                        existente = p;
                if (existente != null) q.remove(existente);
                frente.add(existente != null ? existente
                        : new String[]{"S", fileId, email, "", "0", "0"});
            }
            if (!frente.isEmpty()) {
                q.addAll(0, frente);
                escreverTsv(shareQueueFile(ctx), q);
            }
        }
        kickShareWorker(ctx);
    }
    // Pendentes de compartilhamento familia (status Ajustes).
    public static int sharePendingCount(Context ctx) {
        synchronized (SHARE_LOCK) {
            return lerTsv(shareQueueFile(ctx)).size();
        }
    }
    // Remove/atualiza a linha exata (acao+fileId+email): com a
    // prioridade, a cabeca pode mudar enquanto o trabalhador
    // processa -- remover q.get(0) apagaria a linha errada.
    private static int indiceNaFila(java.util.List<String[]> q,
            String acao, String fileId, String email) {
        for (int i = 0; i < q.size(); i++) {
            String[] p = q.get(i);
            if (p[0].equals(acao) && p[1].equals(fileId)
                    && p[2].equalsIgnoreCase(email)) return i;
        }
        return -1;
    }
    private static void kickShareWorker(final Context ctx) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        synchronized (DriveStorage.class) {
            if (shareWorkerRunning) return;
            shareWorkerRunning = true;
        }
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try { shareWorkerLoop(app); }
                catch (Exception e) {
                    DiagLog.log("Familia: trabalhador de compartilhamento "
                            + "parou: " + safe(e));
                } finally {
                    synchronized (DriveStorage.class) {
                        shareWorkerRunning = false;
                    }
                }
            }
        }, "nvcat-familia-share");
        t.setDaemon(true);
        t.start();
    }
    private static volatile boolean convidadosSincronizados = false;
    private static void shareWorkerLoop(Context ctx) throws Exception {
        // Bootstrap: convite feito antes desta versao nao esta na
        // lista local. Uma vez por processo, le quem tem acesso a
        // pasta, salva local e enfileira o retroativo deles.
        if (!convidadosSincronizados && loggedIn(ctx)
                && networkAllowed(ctx)) {
            convidadosSincronizados = true;
            try {
                java.util.List<Convidado> atuais = listarConvidados(ctx);
                for (Convidado c : atuais)
                    if (!retroativoConvidado(ctx, c.email))
                        convidadosSincronizados = false;
                if (!atuais.isEmpty())
                    DiagLog.log("Familia: " + atuais.size()
                            + " convidado(s) sincronizado(s) da pasta; "
                            + "segmentos novos passam a ser "
                            + "compartilhados automaticamente.");
            } catch (Exception e) {
                convidadosSincronizados = false;
                DiagLog.log("Familia: sincronizar convidados falhou: "
                        + safe(e));
            }
        }
        int feitos = 0;
        while (true) {
            String[] head;
            synchronized (SHARE_LOCK) {
                java.util.List<String[]> q = lerTsv(shareQueueFile(ctx));
                if (q.isEmpty()) {
                    if (feitos > 0)
                        DiagLog.log("Familia: compartilhamento em dia ("
                                + feitos + " permissao(oes) aplicada(s)"
                                + " nesta rodada).");
                    return;
                }
                head = q.get(0);
            }
            if (!loggedIn(ctx) || !networkAllowed(ctx)) {
                Thread.sleep(30000);
                continue;
            }
            long nextTry = head.length > 5 ? parseLong(head[5]) : 0;
            long wait = nextTry - System.currentTimeMillis();
            if (wait > 0) { Thread.sleep(Math.min(wait, 60000)); continue; }
            String acao = head[0], fileId = head[1], email = head[2];
            try {
                String token = accessToken(ctx);
                if (token == null || token.isEmpty())
                    throw new Exception("sem token");
                if ("R".equals(acao)) {
                    String permId = head.length > 3 ? head[3] : "";
                    if (!permId.isEmpty()) {
                        HttpURLConnection c = open(
                            "https://www.googleapis.com/drive/v3/files/"
                            + enc(fileId) + "/permissions/" + enc(permId));
                        c.setRequestMethod("DELETE");
                        c.setRequestProperty("Authorization",
                                "Bearer " + token);
                        int code = c.getResponseCode();
                        drain(c);
                        if (code >= 400 && code != 404)
                            throw new Exception("Drive HTTP " + code);
                    }
                    synchronized (SHARE_LOCK) {
                        java.util.List<String[]> perms =
                                lerTsv(sharePermsFile(ctx));
                        java.util.List<String[]> keep =
                                new ArrayList<String[]>();
                        for (String[] p : perms)
                            if (!(p[0].equals(fileId)
                                    && p[1].equalsIgnoreCase(email)))
                                keep.add(p);
                        escreverTsv(sharePermsFile(ctx), keep);
                    }
                } else {
                    String permId = compartilharReader(token, fileId,
                            email, false);
                    synchronized (SHARE_LOCK) {
                        java.util.List<String[]> perms =
                                lerTsv(sharePermsFile(ctx));
                        boolean existe = false;
                        for (String[] p : perms)
                            if (p[0].equals(fileId)
                                    && p[1].equalsIgnoreCase(email))
                                existe = true;
                        if (!existe) {
                            perms.add(new String[]{fileId, email, permId});
                            escreverTsv(sharePermsFile(ctx), perms);
                        }
                    }
                }
                int restantes;
                synchronized (SHARE_LOCK) {
                    java.util.List<String[]> q = lerTsv(shareQueueFile(ctx));
                    int idx = indiceNaFila(q, acao, fileId, email);
                    if (idx >= 0) q.remove(idx);
                    escreverTsv(shareQueueFile(ctx), q);
                    restantes = q.size();
                }
                feitos++;
                if (feitos % 100 == 0)
                    DiagLog.log("Familia: compartilhamento progresso: "
                            + feitos + " permissao(oes) aplicada(s) "
                            + "nesta rodada, " + restantes
                            + " pendente(s) na fila.");
                Thread.sleep(250); // ritmo anti rate-limit
            } catch (Exception e) {
                String msg = safe(e);
                // 404: arquivo sumiu (teto apagou) -- descarta.
                boolean descartar = msg.contains("404");
                synchronized (SHARE_LOCK) {
                    java.util.List<String[]> q = lerTsv(shareQueueFile(ctx));
                    int idx = indiceNaFila(q, acao, fileId, email);
                    if (idx >= 0) {
                        if (descartar) q.remove(idx);
                        else {
                            String[] h = q.get(idx);
                            int tent = (h.length > 4
                                    ? (int) parseLong(h[4]) : 0) + 1;
                            long backoff = Math.min(15L * 60L * 1000L,
                                    30000L << Math.min(tent, 5));
                            q.set(idx, new String[]{h[0], h[1], h[2],
                                    h.length > 3 ? h[3] : "",
                                    String.valueOf(tent),
                                    String.valueOf(
                                        System.currentTimeMillis()
                                        + backoff)});
                            DiagLog.log("Familia: compartilhar " + acao
                                    + " falhou (" + msg + "); nova "
                                    + "tentativa em " + (backoff / 1000)
                                    + "s.");
                        }
                    }
                    escreverTsv(shareQueueFile(ctx), q);
                }
                Thread.sleep(descartar ? 250 : 5000);
            }
        }
    }
    // Ao convidar/bootstrap: compartilha retroativamente os
    // segmentos recentes (limite) + index/presence.
    // Correcao 15/12/2026: o bootstrap rodava antes do rastreio
    // local estar disponivel e enfileirava 0 mesmo com o
    // index.json cheio no Drive. Agora a fonte e a mescla do
    // rastreio local com o index.json baixado do Drive; se as
    // duas vierem vazias, NAO marca feito e agenda nova
    // tentativa. Marcador por convidado evita repetir infinito.
    private static String retroativoKey(String email) {
        return "familia_retroativo_" + email.trim().toLowerCase();
    }
    private static volatile boolean retroativoRetryAgendado = false;
    private static void agendarRetryRetroativo(final Context ctx) {
        synchronized (DriveStorage.class) {
            if (retroativoRetryAgendado) return;
            retroativoRetryAgendado = true;
        }
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try { Thread.sleep(60000); }
                catch (InterruptedException e) { return; }
                synchronized (DriveStorage.class) {
                    retroativoRetryAgendado = false;
                    convidadosSincronizados = false;
                }
                kickShareWorker(ctx);
            }
        }, "nvcat-familia-retroativo-retry");
        t.setDaemon(true);
        t.start();
    }
    // fileIds recentes: rastreio local + index.json do Drive,
    // ordenados por inicio (mais recentes por ultimo).
    private static java.util.List<String> fileIdsRecentes(Context ctx) {
        java.util.Map<String, Long> porId =
                new java.util.LinkedHashMap<String, Long>();
        synchronized (INDEX_LOCK) {
            for (Tracked t : readTracking(ctx))
                if (t.fileId != null && !t.fileId.isEmpty())
                    porId.put(t.fileId, t.startMs);
        }
        int doRastreio = porId.size();
        try {
            String token = accessToken(ctx);
            if (token != null && !token.isEmpty()) {
                String pasta = pastaRaizId(ctx, token);
                String id = findFileId(ctx, token, pasta, "index.json");
                String body = id.isEmpty() ? null
                        : downloadText(token, id);
                if (body != null && !body.trim().isEmpty()) {
                    JSONArray segs = new JSONObject(body)
                            .optJSONArray("segmentos");
                    if (segs != null)
                        for (int i = 0; i < segs.length(); i++) {
                            JSONObject o = segs.optJSONObject(i);
                            if (o == null) continue;
                            String fid = o.optString("fileId", "");
                            if (!fid.isEmpty() && !porId.containsKey(fid))
                                porId.put(fid,
                                        o.optLong("inicioEpochMs", 0));
                        }
                }
            }
        } catch (Exception e) {
            DiagLog.log("Familia: ler index.json do Drive p/ "
                    + "retroativo falhou: " + safe(e));
        }
        java.util.List<java.util.Map.Entry<String, Long>> lista =
                new ArrayList<java.util.Map.Entry<String, Long>>(
                        porId.entrySet());
        Collections.sort(lista,
                new Comparator<java.util.Map.Entry<String, Long>>() {
                    @Override public int compare(
                            java.util.Map.Entry<String, Long> a,
                            java.util.Map.Entry<String, Long> b) {
                        return Long.compare(a.getValue(), b.getValue());
                    }
                });
        java.util.List<String> out = new ArrayList<String>();
        for (java.util.Map.Entry<String, Long> e : lista)
            out.add(e.getKey());
        DiagLog.log("Familia: retroativo fonte: rastreio local="
                + doRastreio + " total com index.json do Drive="
                + out.size() + ".");
        return out;
    }
    private static boolean retroativoConvidado(Context ctx,
                                               String email) {
        String e = email.trim().toLowerCase();
        if (prefs(ctx).getLong(retroativoKey(e), 0) > 0) {
            DiagLog.log("Familia: retroativo ja feito p/ convidado; "
                    + "segmentos novos entram ao subir.");
            return true;
        }
        java.util.List<String> todos = fileIdsRecentes(ctx);
        if (todos.isEmpty()) {
            DiagLog.log("Familia: retroativo aguardando index "
                    + "(rastreio e index.json vazios); nova "
                    + "tentativa em ~1 min.");
            agendarRetryRetroativo(ctx);
            return false;
        }
        int inicio = Math.max(0, todos.size() - RETROATIVO_MAX);
        int n = 0, jaFila = 0, jaComp = 0;
        synchronized (SHARE_LOCK) {
            java.util.List<String[]> q = lerTsv(shareQueueFile(ctx));
            java.util.Set<String> naFila =
                    new java.util.HashSet<String>();
            for (String[] p : q)
                if ("S".equals(p[0])
                        && p[2].equalsIgnoreCase(e)) naFila.add(p[1]);
            java.util.Set<String> compartilhados =
                    new java.util.HashSet<String>();
            for (String[] p : lerTsv(sharePermsFile(ctx)))
                if (p[1].equalsIgnoreCase(e)) compartilhados.add(p[0]);
            for (int i = inicio; i < todos.size(); i++) {
                String fid = todos.get(i);
                if (compartilhados.contains(fid)) { jaComp++; continue; }
                if (naFila.contains(fid)) { jaFila++; continue; }
                q.add(new String[]{"S", fid, e, "", "0", "0"});
                n++;
            }
            escreverTsv(shareQueueFile(ctx), q);
        }
        prefs(ctx).edit().putLong(retroativoKey(e),
                System.currentTimeMillis()).apply();
        DiagLog.log("Familia: retroativo: " + n
                + " segmento(s) recente(s) enfileirado(s), "
                + jaFila + " ja na fila, " + jaComp
                + " ja compartilhado(s) (limite " + RETROATIVO_MAX
                + " de " + todos.size() + " no index).");
        kickShareWorker(ctx);
        return true;
    }

    // Nomes de indice p/ compartilhar/revogar com convidado:
    // index/presence de sempre + manifesto e indices por dia
    // (v1.59). Os dias vem do rastreio (o que existe de fato);
    // pasta ja compartilhada cobre o caminho SAF, isto cobre
    // a leitura via API do convidado.
    private static java.util.List<String>
            nomesIndexParaCompartilhar(Context ctx) {
        java.util.LinkedHashSet<String> nomes =
                new java.util.LinkedHashSet<String>();
        nomes.add("index.json");
        nomes.add("presence.json");
        nomes.add("index-dias.json");
        try {
            synchronized (INDEX_LOCK) {
                for (Tracked t : readTracking(ctx))
                    if (t.startMs > 0)
                        nomes.add("index-" + diaDe(t.startMs)
                                + ".json");
            }
        } catch (Exception e) {
            DiagLog.log("IndexDias: listar dias p/ compartilhar "
                    + "falhou: " + safe(e));
        }
        return new ArrayList<String>(nomes);
    }

    // Compartilhamento pos-reconstrucao (campo 15/12/2026 07:28):
    // a reconstrucao do index trouxe de volta ~2200 segmentos,
    // mas eles nao tinham permissao individual p/ o convidado
    // (o retroativo de 500 ja estava marcado feito ANTES da
    // reconstrucao), entao tocar num segmento mesclado dava
    // HTTP 404 no Viewer. Correcao: apos reconstruir (automatica
    // ou botao manual), enfileirar reader p/ TODOS os segmentos
    // do index ainda nao compartilhados com cada convidado.
    // Marcador por segmento+convidado = drive-share-perms.tsv
    // (ja aplicado) + a propria fila (pendente): repetir a
    // chamada nao duplica. Mais recentes primeiro (sao os que
    // a familia toca), ritmo do trabalhador ~250 ms/permissao.
    // Retorna quantas permissoes foram enfileiradas.
    private static int enfileirarCompartilharIndex(Context ctx,
                                                   String motivo) {
        java.util.List<String> guests = convidadosLocais(ctx);
        if (guests.isEmpty()) {
            // Reinstalacao: lista local vazia mas convite mora no
            // Drive. Sincroniza uma vez a partir da pasta.
            try { listarConvidados(ctx); } catch (Exception e) {
                DiagLog.log("Familia: sincronizar convidados p/ "
                        + "compartilhar index falhou: " + safe(e));
            }
            guests = convidadosLocais(ctx);
        }
        if (guests.isEmpty()) {
            DiagLog.log("Familia: compartilhar index (" + motivo
                    + "): nenhum convidado ativo.");
            return 0;
        }
        java.util.List<Tracked> items;
        synchronized (INDEX_LOCK) { items = readTracking(ctx); }
        // mais recentes primeiro
        Collections.sort(items, new Comparator<Tracked>() {
            @Override public int compare(Tracked a, Tracked b) {
                return Long.compare(b.startMs, a.startMs);
            }
        });
        int n = 0, jaFila = 0, jaComp = 0;
        synchronized (SHARE_LOCK) {
            java.util.List<String[]> q = lerTsv(shareQueueFile(ctx));
            java.util.Set<String> naFila =
                    new java.util.HashSet<String>();
            for (String[] r : q)
                if ("S".equals(r[0]))
                    naFila.add(r[1] + "\t" + r[2].toLowerCase());
            java.util.Set<String> compartilhados =
                    new java.util.HashSet<String>();
            for (String[] r : lerTsv(sharePermsFile(ctx)))
                compartilhados.add(r[0] + "\t" + r[1].toLowerCase());
            for (Tracked t : items) {
                if (t.fileId == null || t.fileId.isEmpty()) continue;
                for (String email : guests) {
                    String chave = t.fileId + "\t" + email;
                    if (compartilhados.contains(chave)) { jaComp++; continue; }
                    if (naFila.contains(chave)) { jaFila++; continue; }
                    q.add(new String[]{"S", t.fileId, email,
                            "", "0", "0"});
                    naFila.add(chave);
                    n++;
                }
            }
            // Manifesto + indices por dia ja publicados (ids
            // guardados pelo upsertJson): convidado le via API
            // sem depender so da pasta compartilhada. Arquivo
            // novo de dia entra pelo enfileirarCompartilhar do
            // proprio upsertJson ao publicar.
            for (java.util.Map.Entry<String, ?> en
                    : prefs(ctx).getAll().entrySet()) {
                String k = en.getKey();
                if (!k.startsWith("jsonfile_index-")) continue;
                Object v = en.getValue();
                if (!(v instanceof String)) continue;
                String fid = (String) v;
                if (fid.isEmpty()) continue;
                for (String email : guests) {
                    String chave = fid + "\t" + email;
                    if (compartilhados.contains(chave)) { jaComp++; continue; }
                    if (naFila.contains(chave)) { jaFila++; continue; }
                    q.add(new String[]{"S", fid, email,
                            "", "0", "0"});
                    naFila.add(chave);
                    n++;
                }
            }
            if (n > 0) escreverTsv(shareQueueFile(ctx), q);
        }
        DiagLog.log("Familia: compartilhar index (" + motivo + "): "
                + n + " permissao(oes) enfileirada(s) p/ "
                + guests.size() + " convidado(s), " + jaFila
                + " ja na fila, " + jaComp + " ja compartilhada(s), "
                + "index=" + items.size() + " segmento(s); ritmo "
                + "~250 ms/permissao.");
        if (n > 0) kickShareWorker(ctx);
        return n;
    }

    public static String convidarFamilia(Context ctx, String email)
            throws Exception {
        String e = email == null ? "" : email.trim().toLowerCase();
        if (!e.contains("@") || !e.contains("."))
            throw new Exception("e-mail invalido");
        String token = accessToken(ctx);
        if (token == null || token.isEmpty())
            throw new Exception("entre com Google primeiro");
        String pasta = pastaRaizId(ctx, token);
        compartilharReader(token, pasta, e);
        for (String nome : nomesIndexParaCompartilhar(ctx)) {
            String id = findFileId(ctx, token, pasta, nome);
            if (!id.isEmpty()) {
                try { compartilharReader(token, id, e); }
                catch (Exception ex) {
                    DiagLog.log("Familia: compartilhar " + nome
                            + " falhou: " + safe(ex));
                }
            }
        }
        salvarConvidadoLocal(ctx, e, true);
        retroativoConvidado(ctx, e);
        // Alem dos 500 recentes: todo o index (segmentos antigos
        // reconstruidos tambem precisam de permissao individual).
        enfileirarCompartilharIndex(ctx, "convite novo");
        DiagLog.log("Familia: convite enviado para " + e
                + " (reader na pasta NV-CAT + segmentos).");
        return codigoConvite(ctx);
    }

    public static java.util.List<Convidado> listarConvidados(Context ctx)
            throws Exception {
        java.util.List<Convidado> out = new ArrayList<Convidado>();
        String token = accessToken(ctx);
        if (token == null || token.isEmpty()) return out;
        String pasta = pastaRaizId(ctx, token);
        JSONObject r = getJson("https://www.googleapis.com/drive/v3/files/"
                + enc(pasta) + "/permissions?fields=permissions"
                + "(id,type,role,emailAddress,displayName)&pageSize=100",
                token);
        JSONArray ps = r.optJSONArray("permissions");
        if (ps != null) for (int i = 0; i < ps.length(); i++) {
            JSONObject o = ps.getJSONObject(i);
            if (!"user".equals(o.optString("type"))) continue;
            if ("owner".equals(o.optString("role"))) continue;
            Convidado c = new Convidado();
            c.email = o.optString("emailAddress", "");
            c.nome = o.optString("displayName", "");
            c.permissaoId = o.optString("id", "");
            c.papel = o.optString("role", "");
            if (!c.email.isEmpty()) out.add(c);
        }
        // Mantem a lista local (usada p/ compartilhar segmentos
        // novos) em dia com quem realmente tem acesso a pasta --
        // cobre convites feitos antes desta versao.
        for (Convidado c : out) salvarConvidadoLocal(ctx, c.email, true);
        return out;
    }

    public static void revogarConvidado(Context ctx, String email)
            throws Exception {
        String token = accessToken(ctx);
        if (token == null || token.isEmpty())
            throw new Exception("entre com Google primeiro");
        String pasta = pastaRaizId(ctx, token);
        java.util.List<String> alvos = new ArrayList<String>();
        alvos.add(pasta);
        for (String nome : nomesIndexParaCompartilhar(ctx)) {
            String id = findFileId(ctx, token, pasta, nome);
            if (!id.isEmpty()) alvos.add(id);
        }
        int removidas = 0;
        for (String fileId : alvos) {
            JSONObject r = getJson(
                    "https://www.googleapis.com/drive/v3/files/"
                    + enc(fileId) + "/permissions?fields=permissions"
                    + "(id,type,role,emailAddress)&pageSize=100", token);
            JSONArray ps = r.optJSONArray("permissions");
            if (ps == null) continue;
            for (int i = 0; i < ps.length(); i++) {
                JSONObject o = ps.getJSONObject(i);
                if (!email.equalsIgnoreCase(
                        o.optString("emailAddress", ""))) continue;
                if ("owner".equals(o.optString("role"))) continue;
                HttpURLConnection c = open(
                        "https://www.googleapis.com/drive/v3/files/"
                        + enc(fileId) + "/permissions/"
                        + enc(o.optString("id", "")));
                c.setRequestMethod("DELETE");
                c.setRequestProperty("Authorization", "Bearer " + token);
                int code = c.getResponseCode();
                drain(c);
                if (code >= 200 && code < 300) removidas++;
            }
        }
        salvarConvidadoLocal(ctx, email, false);
        prefs(ctx).edit().remove(retroativoKey(email)).apply();
        synchronized (SHARE_LOCK) {
            java.util.List<String[]> q = lerTsv(shareQueueFile(ctx));
            java.util.List<String[]> keep = new ArrayList<String[]>();
            for (String[] p : q)
                if (!("S".equals(p[0])
                        && p[2].equalsIgnoreCase(email))) keep.add(p);
            int revogacoes = 0;
            for (String[] p : lerTsv(sharePermsFile(ctx))) {
                if (p[1].equalsIgnoreCase(email)) {
                    keep.add(new String[]{"R", p[0], email,
                            p.length > 2 ? p[2] : "", "0", "0"});
                    revogacoes++;
                }
            }
            escreverTsv(shareQueueFile(ctx), keep);
            DiagLog.log("Familia: revogacao de " + email + ": "
                    + revogacoes + " permissao(oes) de segmento(s) "
                    + "na fila de remocao.");
        }
        kickShareWorker(ctx);
        DiagLog.log("Familia: convite de " + email + " revogado ("
                + removidas + " permissao(oes) removida(s)).");
        if (removidas == 0)
            throw new Exception("nenhuma permissao encontrada para "
                    + email);
    }

    // Codigo de convite: IDs da casa (pasta/index/presence) +
    // e-mail do dono, em Base64url. Nao e senha: sem o convite
    // por e-mail (permissao reader) o codigo sozinho nao abre
    // nada no Drive.
    public static String codigoConvite(Context ctx) throws Exception {
        String token = accessToken(ctx);
        if (token == null || token.isEmpty())
            throw new Exception("entre com Google primeiro");
        String pasta = pastaRaizId(ctx, token);
        JSONObject o = new JSONObject();
        o.put("v", 1);
        o.put("pastaId", pasta);
        o.put("indexId", findFileId(ctx, token, pasta, "index.json"));
        o.put("presenceId",
                findFileId(ctx, token, pasta, "presence.json"));
        o.put("dono", accountEmail(ctx));
        o.put("casa", "Casa " + Build.MODEL);
        return "NVCAT1." + android.util.Base64.encodeToString(
                o.toString().getBytes(UTF8),
                android.util.Base64.URL_SAFE
                        | android.util.Base64.NO_WRAP
                        | android.util.Base64.NO_PADDING);
    }

    // ---------- HTTP/JSON minimos ----------
    private static HttpURLConnection open(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(120000);
        return c;
    }
    private static String readAll(InputStream in) throws Exception {
        if (in == null) return "";
        ByteArrayOutputStreamHolder h = new ByteArrayOutputStreamHolder();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) h.out.write(buf, 0, n);
        in.close();
        return new String(h.out.toByteArray(), UTF8);
    }
    private static class ByteArrayOutputStreamHolder {
        final java.io.ByteArrayOutputStream out =
                new java.io.ByteArrayOutputStream();
    }
    private static void drain(HttpURLConnection c) {
        try { readAll(c.getInputStream()); }
        catch (Exception e) {
            try { readAll(c.getErrorStream()); } catch (Exception ignored) {}
        }
    }
    private static JSONObject postForm(String url, String body)
            throws Exception {
        HttpURLConnection c = open(url);
        c.setRequestMethod("POST");
        c.setRequestProperty("Content-Type",
                "application/x-www-form-urlencoded");
        c.setDoOutput(true);
        OutputStream os = c.getOutputStream();
        os.write(body.getBytes(UTF8));
        os.close();
        int code = c.getResponseCode();
        String resp = readAll(code >= 400 ? c.getErrorStream()
                                          : c.getInputStream());
        if (code >= 400) {
            // So o codigo do erro do Google (ex.: invalid_client,
            // redirect_uri_mismatch), nunca token/codigo de login.
            String gerr = "";
            try {
                gerr = new JSONObject(resp).optString("error", "");
            } catch (Exception ignored) {}
            if (!gerr.matches("[a-z0-9_]{1,64}")) gerr = "";
            throw new Exception("HTTP " + code + " no servico Google"
                    + (gerr.isEmpty() ? "" : " (" + gerr + ")"));
        }
        return new JSONObject(resp);
    }
    private static JSONObject postJson(String url, String json, String token)
            throws Exception {
        HttpURLConnection c = open(url);
        c.setRequestMethod("POST");
        c.setRequestProperty("Authorization", "Bearer " + token);
        c.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        c.setDoOutput(true);
        OutputStream os = c.getOutputStream();
        os.write(json.getBytes(UTF8));
        os.close();
        int code = c.getResponseCode();
        String resp = readAll(code >= 400 ? c.getErrorStream()
                                          : c.getInputStream());
        if (code >= 400) throw new Exception("Drive HTTP " + code
                + resumoErro(resp));
        return new JSONObject(resp);
    }
    private static JSONObject getJson(String url, String token)
            throws Exception {
        HttpURLConnection c = open(url);
        c.setRequestProperty("Authorization", "Bearer " + token);
        int code = c.getResponseCode();
        String resp = readAll(code >= 400 ? c.getErrorStream()
                                          : c.getInputStream());
        if (code >= 400) throw new Exception("Drive HTTP " + code
                + resumoErro(resp));
        return new JSONObject(resp);
    }
    private static String enc(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); }
        catch (Exception e) { return s; }
    }
    private static long parseLong(String s) {
        try { return Long.parseLong(s.trim()); }
        catch (Exception e) { return 0; }
    }
    // Erro sem vazar token/codigo: so tipo + mensagem curta.
    private static String safe(Exception e) {
        String m = e.getMessage();
        if (m == null) m = "";
        if (m.length() > 420) m = m.substring(0, 420);
        return e.getClass().getSimpleName() + (m.isEmpty() ? "" : ": " + m);
    }

    // ---------- v1.12-teste: presenca + manifesto da nuvem ----------
    // SOB DEMANDA (ajuste do Christian): o site principal (login
    // Google) grava request-local.json {requestedAtEpochMs, nonce}
    // na pasta NV-CAT do Drive quando a pessoa pede o site local.
    // Este ciclo confere o pedido a cada ~60 s (so com Drive
    // conectado + ativacao permitida nos Ajustes; falha = backoff
    // ate 15 min, sem martelar bateria/rede nem tocar na fila).
    // Pedido fresco (< 5 min) e nonce novo: liga o servidor
    // local e publica presence.json {online, localUrl,
    // expiresAtEpochMs, nonce ecoado}. Sem senha definida: nao
    // liga e a presenca avisa needsPassword. O servidor desliga
    // sozinho (30 min sem uso / teto 2 h) e ai sai um ultimo
    // presence offline. Servidor desligado = sem heartbeat de
    // presenca (cartao velho/offline e o estado normal).
    // Quem le deve considerar online so com updatedAtEpochMs
    // recente e expiresAtEpochMs no futuro.
    //
    // Manifesto da nuvem (index.json, mesma pasta): segmentos ja
    // enviados com fileId/canal/inicio/fim/bytes/codec, p/ o site
    // desenhar a timeline sem adivinhar nome nem data. A fila
    // antiga nao guardava fileId: o rastreio vale da v1.12 em
    // diante (segmento antigo na nuvem nao entra no manifesto).
    private static final Object INDEX_LOCK = new Object();
    private static final Object TICK_LOCK = new Object();
    private static volatile boolean heartbeatRunning = false;
    private static volatile boolean presenceForce = false;
    private static volatile boolean lastPresenceOnline = false;
    private static volatile String lastPresenceUrl = "";
    private static volatile long lastPresenceAt = 0;
    private static volatile long nextPresenceRetry = 0;
    private static volatile String lastPresenceSignature = "";
    private static volatile boolean presenceNeedsPassword = false;
    private static volatile String presenceNonce = "";
    private static volatile long nextRequestPollAt = 0;
    private static volatile int requestPollFailures = 0;
    private static volatile boolean indexDirty = false;
    private static volatile long lastIndexAt = 0;
    private static volatile long nextIndexRetry = 0;

    public static void startPresenceHeartbeat(final Context ctx) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        synchronized (DriveStorage.class) {
            if (heartbeatRunning) return;
            heartbeatRunning = true;
        }
        // Republicar o manifesto rastreado uma vez por abertura
        // (cobre falha de upload do index numa sessao anterior).
        try {
            File tracked = trackingFile(app);
            if (tracked.exists() && tracked.length() > 0)
            indexDirty = true;
        } catch (Exception ignored) {}
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                while (true) {
                    try { presenceTick(app); }
                    catch (Exception e) {
                        DiagLog.log("Presenca: ciclo falhou: " + safe(e));
                    }
                    try { Thread.sleep(30000); }
                    catch (InterruptedException e) { return; }
                }
            }
        }, "nvcat-presenca");
        t.setDaemon(true);
        t.start();
    }

    // Pede um ciclo agora (ligar/desligar o site local, login,
    // segmento enviado). O ciclo respeita os intervalos minimos.
    public static void schedulePresence(final Context ctx, boolean force) {
        if (ctx == null) return;
        if (force) presenceForce = true;
        startPresenceHeartbeat(ctx);
        final Context app = ctx.getApplicationContext();
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try { presenceTick(app); }
                catch (Exception e) {
                    DiagLog.log("Presenca: ciclo falhou: " + safe(e));
                }
            }
        }, "nvcat-presenca-agora");
        t.setDaemon(true);
        t.start();
    }

    private static void presenceTick(Context ctx) {
        synchronized (TICK_LOCK) {
            if (!loggedIn(ctx)) {
                presenceForce = false;
                return;
            }
            long now = System.currentTimeMillis();
            // 1) Pedido do site (pode ligar o servidor) e
            //    expiracao da janela (pode desligar).
            pollLocalRequest(ctx, now);
            pollLiveRequest(ctx, now);
            LocalSiteServer.checkExpiry(ctx);
            if (LocalSiteServer.hasPassword(ctx))
                presenceNeedsPassword = false;
            // 2) Presenca: heartbeat so com servidor ligado; ao
            //    desligar, um ultimo offline; needsPassword sai
            //    uma vez por mudanca de estado.
            String url = LocalSiteServer.localUrl(ctx);
            boolean serverOn = LocalSiteServer.running()
                    && !url.isEmpty();
            if (!serverOn) url = "";
            String nonce = serverOn
                    ? LocalSiteServer.activatedNonce() : presenceNonce;
            boolean liveOn = LiveServer.transmitting();
            String signature = serverOn + "|" + url + "|" + nonce
                    + "|" + presenceNeedsPassword + "|"
                    + LocalSiteServer.mode() + "|"
                    + LocalSiteServer.expiresAtMs()
                    + "|live=" + liveOn + "/"
                    + LiveServer.viewersFresh()
                    + "|" + LocalSiteServer.ip(ctx)
                    + "|vpn=" + LiveVpn.vpnOnline() + "/"
                    + LiveVpn.vpnIp()
                    + "|liveEnabled=" + LiveServer.enabled(ctx)
                    + "|bat=" + BatteryState.read(ctx).pct + "/"
                    + BatteryState.read(ctx).plugged;
            boolean wantPresence =
                    (!LiveServer.enabled(ctx)
                            && (!signature.equals(
                                    lastPresenceSignature)
                            || now - lastPresenceAt
                                    >= 15L * 60L * 1000L))
                    || (LiveServer.enabled(ctx)
                            && (!signature.equals(
                                    lastPresenceSignature)
                            || now - lastPresenceAt
                                    >= 5L * 60L * 1000L))
                    || (serverOn && (!signature.equals(
                                    lastPresenceSignature)
                            || now - lastPresenceAt
                                    >= 5L * 60L * 1000L))
                    || (!serverOn && lastPresenceOnline)
                    || (presenceNeedsPassword
                            && !signature.equals(lastPresenceSignature))
                    || (presenceForce && (serverOn
                            || lastPresenceOnline
                            || presenceNeedsPassword
                            || !signature.equals(
                                    lastPresenceSignature)));
            if (wantPresence && now >= nextPresenceRetry) {
                try {
                    upsertJson(ctx, "presence.json",
                            presenceJson(ctx, serverOn, url, nonce)
                                    .toString());
                    lastPresenceOnline = serverOn;
                    lastPresenceUrl = url;
                    lastPresenceAt = now;
                    lastPresenceSignature = signature;
                    presenceForce = false;
                    DiagLog.log("Presenca: presence.json atualizado bateria="
                            + BatteryState.read(ctx).pct + "%/"
                            + (BatteryState.read(ctx).plugged
                                    ? "tomada" : "fora") + " ("
                            + (serverOn ? "online " + url
                                    : presenceNeedsPassword
                                            ? "offline, falta senha"
                                            : "offline")
                            + ").");
                } catch (Exception e) {
                    presenceForce = false;
                    nextPresenceRetry = now + 5L * 60L * 1000L;
                    DiagLog.log("Presenca: nao atualizei presence.json: "
                            + safe(e) + "; tento de novo em ~5 min.");
                }
            } else if (presenceForce && !wantPresence) {
                // Desligado e nada mudou: nao republica presenca.
                presenceForce = false;
            }
            // 3) Manifesto da nuvem (independente do site local).
            if (indexDirty && now >= nextIndexRetry
                    && now - lastIndexAt >= 60000) {
                try {
                    int total = syncAndWriteIndex(ctx);
                    indexDirty = false;
                    lastIndexAt = now;
                    DiagLog.log("Presenca: index.json atualizado ("
                            + total + " segmento(s) na nuvem).");
                } catch (Exception e) {
                    nextIndexRetry = now + 5L * 60L * 1000L;
                    DiagLog.log("Presenca: nao atualizei index.json: "
                            + safe(e) + "; tento de novo em ~5 min.");
                }
            }
        }
    }

    // Confere request-local.json no Drive (no maximo 1x/min;
    // falha empurra com backoff 2/4/8... ate 15 min). So com
    // ativacao permitida nos Ajustes. Sem segredo no log.
    private static void pollLocalRequest(Context ctx, long now) {
        if (!LocalSiteServer.remoteEnabled(ctx)) return;
        if (now < nextRequestPollAt) return;
        nextRequestPollAt = now + 60000L;
        try {
            String token = accessToken(ctx);
            if (token == null || token.isEmpty())
                throw new Exception("sem token (login necessario)");
            String folderId = ensureFolder(ctx, token, "NV-CAT", null);
            String id = prefs(ctx).getString("request_file_id", "");
            String body = null;
            if (!id.isEmpty()) {
                body = downloadText(token, id);
                if (body == null) {
                    prefs(ctx).edit().remove("request_file_id").apply();
                    id = "";
                }
            }
            if (id.isEmpty()) {
                id = findFileId(ctx, token, folderId,
                        "request-local.json");
                if (id.isEmpty()) {
                    requestPollFailures = 0;
                    return; // site nunca pediu: estado normal
                }
                prefs(ctx).edit().putString("request_file_id", id)
                        .apply();
                body = downloadText(token, id);
                if (body == null) {
                    requestPollFailures = 0;
                    return;
                }
            }
            requestPollFailures = 0;
            JSONObject req = new JSONObject(body);
            long requestedAt = req.optLong("requestedAtEpochMs",
                    req.optLong("requestedAt", 0));
            String nonce = req.optString("nonce", "");
            if (nonce.isEmpty() || requestedAt <= 0) return;
            String seen = prefs(ctx).getString(
                    "local_site_seen_nonce", "");
            if (nonce.equals(seen)) return;
            // Marca como visto ja: pedido velho ou sem senha nao
            // fica re-disparando a cada minuto.
            prefs(ctx).edit()
                    .putString("local_site_seen_nonce", nonce).apply();
            boolean fresh = requestedAt > now - 5L * 60L * 1000L
                    && requestedAt < now + 2L * 60L * 1000L;
            if (!fresh) {
                DiagLog.log("Site local: pedido do site ignorado "
                        + "(velho demais).");
                return;
            }
            presenceNonce = nonce;
            if (!LocalSiteServer.hasPassword(ctx)) {
                presenceNeedsPassword = true;
                // Guarda o pendente p/ ativar ao criar a senha.
                LocalSiteServer.activateRemote(ctx, nonce);
                DiagLog.log("Site local: pedido do site recebido, "
                        + "mas falta definir a senha nos Ajustes.");
                return;
            }
            presenceNeedsPassword = false;
            if (LocalSiteServer.activateRemote(ctx, nonce))
                presenceForce = true;
        } catch (Exception e) {
            requestPollFailures++;
            long delay = Math.min(15L * 60L * 1000L,
                    60000L << Math.min(requestPollFailures, 4));
            nextRequestPollAt = now + delay;
            DiagLog.log("Site local: conferir pedido no Drive "
                    + "falhou: " + safe(e) + "; proxima em ~"
                    + (delay / 1000) + "s.");
        }
    }


    // Prototipo ao vivo fase 1: confere pedido-ao-vivo.json
    // no Drive (mesmo padrao do request-local.json). Pedido
    // fresco (<5 min) e nonce novo acorda a transmissao.
    // NOTA honesta: o Viewer hoje tem escopo drive.readonly
    // e NAO consegue gravar esse arquivo; nesta fase ele pede
    // direto na rede local (IP vindo do presence.json). Este
    // caminho fica pronto p/ quando houver escrita (site ou
    // escopo novo) e p/ a fase 2 (tunel).
    private static volatile long nextLivePollAt = 0;
    private static void pollLiveRequest(Context ctx, long now) {
        if (!LiveServer.enabled(ctx)) return;
        if (now < nextLivePollAt) return;
        nextLivePollAt = now + 30000L;
        try {
            String token = accessToken(ctx);
            if (token == null || token.isEmpty()) return;
            String folderId = ensureFolder(ctx, token, "NV-CAT", null);
            String id = findFileId(ctx, token, folderId,
                    "pedido-ao-vivo.json");
            if (id.isEmpty()) return;
            String body = downloadText(token, id);
            if (body == null) return;
            JSONObject req = new JSONObject(body);
            long requestedAt = req.optLong("requestedAtEpochMs", 0);
            String nonce = req.optString("nonce", "");
            if (nonce.isEmpty() || requestedAt <= 0) return;
            String seen = prefs(ctx).getString(
                    "live_seen_nonce", "");
            if (nonce.equals(seen)) return;
            prefs(ctx).edit().putString("live_seen_nonce", nonce)
                    .apply();
            boolean fresh = requestedAt > now - 5L * 60L * 1000L
                    && requestedAt < now + 2L * 60L * 1000L;
            if (!fresh) return;
            DiagLog.log("Ao vivo: pedido recebido pelo Drive.");
            LiveServer.wake(ctx,
                    req.optString("viewerId", "viewer-drive"),
                    "Drive");
        } catch (Exception e) {
            DiagLog.log("Ao vivo: conferir pedido no Drive "
                    + "falhou: " + safe(e));
        }
    }

    // Baixa um arquivo pequeno do Drive; null em 404 (sumiu).
    private static String downloadText(String token, String id)
            throws Exception {
        HttpURLConnection c = open(
                "https://www.googleapis.com/drive/v3/files/"
                        + enc(id) + "?alt=media");
        c.setConnectTimeout(10000);
        c.setReadTimeout(15000);
        c.setRequestProperty("Authorization", "Bearer " + token);
        int code = c.getResponseCode();
        if (code == 404) {
            drain(c);
            return null;
        }
        String resp = readAll(code >= 400 ? c.getErrorStream()
                                          : c.getInputStream());
        if (code >= 400) throw new Exception("Drive HTTP " + code
                + resumoErro(resp));
        return resp;
    }

    private static JSONArray channelsJson(Context ctx) throws Exception {
        JSONArray arr = new JSONArray();
        SharedPreferences p = appPrefs(ctx);
        for (int ch = 0; ch < 10; ch++) {
            if (!p.getBoolean("ch" + ch + "_configured", false)) continue;
            JSONObject c = new JSONObject();
            c.put("canal", ch + 1);
            c.put("nome", p.getString("cam_ch" + ch + "_nome",
                    "Câmera " + (ch + 1)));
            arr.put(c);
        }
        return arr;
    }

    private static JSONObject presenceJson(Context ctx, boolean online,
                                           String url, String nonce)
            throws Exception {
        JSONObject o = new JSONObject();
        o.put("versao", 1);
        o.put("aparelho", Build.MODEL);
        o.put("appVersion", LocalSiteServer.appVersion(ctx));
        o.put("localUrl", url);
        o.put("ip", online ? LocalSiteServer.ip(ctx) : "");
        o.put("port", LocalSiteServer.PORT);
        o.put("online", online);
        o.put("mode", online ? LocalSiteServer.mode() : "off");
        o.put("expiresAtEpochMs",
                online ? LocalSiteServer.expiresAtMs() : 0);
        o.put("nonce", nonce == null ? "" : nonce);
        o.put("needsPassword", !online && presenceNeedsPassword);
        o.put("remoteActivationEnabled",
                LocalSiteServer.remoteEnabled(ctx));
        o.put("updatedAtEpochMs", System.currentTimeMillis());
        o.put("timezone", TimeZone.getDefault().getID());
        o.put("channels", channelsJson(ctx));
        // Prototipo ao vivo fase 1: onde o Viewer encontra o
        // gravador e se ele ja esta transmitindo.
        o.put("liveEnabled", LiveServer.enabled(ctx));
        // Comunicacao inicial pelo Drive do usuario
        // (18/12/2026): identidade minima p/ o Viewer
        // saber qual gravador procurar no tunel. Sem
        // senha, sem camera, sem localizacao.
        o.put("vpnHost", LiveVpn.HOSTNAME);
        o.put("gravacoesRemotas", true);
        o.put("liveOnline", LiveServer.transmitting());
        o.put("liveViewers", LiveServer.viewersFresh());
        o.put("livePort", LiveServer.PORT);
        o.put("liveIp", LocalSiteServer.ip(ctx));
        // Bateria do gravador de fora (21/12/2026): presence
        // republica quando % ou tomada muda (assinatura).
        BatteryState.Info bat = BatteryState.read(ctx);
        o.put("bateriaPct", bat.pct);
        o.put("bateriaTomada", bat.plugged);
        o.put("bateriaCarregando", bat.charging);
        o.put("bateriaAtualizadaEpochMs", bat.atMs);
        // Fase 2: endereco na rede privada p/ o Viewer achar
        // o gravador de fora de casa. So existe com o motor
        // ligado e conectado; ao desligar, some do presence.
        if (LiveVpn.vpnOnline()) {
            o.put("vpnOnline", true);
            o.put("vpnIp", LiveVpn.vpnIp());
            o.put("vpnPort", LiveServer.PORT);
        }
        return o;
    }

    // Cria ou atualiza um JSON pequeno na pasta NV-CAT do Drive
    // (escopo drive.file: so enxerga o que o app criou).
    private static void upsertJson(Context ctx, String name, String json)
            throws Exception {
        String token = accessToken(ctx);
        if (token == null || token.isEmpty())
            throw new Exception("sem token (login necessario)");
        String folderId = ensureFolder(ctx, token, "NV-CAT", null);
        String cacheKey = "jsonfile_" + name;
        String id = prefs(ctx).getString(cacheKey, "");
        if (!id.isEmpty()) {
            int code = patchJsonFile(token, id, json);
            if (code == 200) { enfileirarCompartilhar(ctx, id); return; }
            if (code == 404) {
                prefs(ctx).edit().remove(cacheKey).apply();
                id = "";
            } else {
                throw new Exception("atualizar " + name + " HTTP " + code
                        + lastPatchErro);
            }
        }
        id = findFileId(ctx, token, folderId, name);
        if (id.isEmpty()) {
            JSONObject meta = new JSONObject();
            meta.put("name", name);
            meta.put("mimeType", "application/json");
            JSONArray parents = new JSONArray();
            parents.put(folderId);
            meta.put("parents", parents);
            JSONObject created = postJson(
                    "https://www.googleapis.com/drive/v3/files?fields=id",
                    meta.toString(), token);
            id = created.optString("id", "");
            if (id.isEmpty())
                throw new Exception("nao criei " + name + " no Drive");
        }
        prefs(ctx).edit().putString(cacheKey, id).apply();
        int code = patchJsonFile(token, id, json);
        if (code != 200)
            throw new Exception("gravar " + name + " HTTP " + code
                        + lastPatchErro);
        enfileirarCompartilhar(ctx, id);
    }

    private static volatile String lastPatchErro = "";
    private static int patchJsonFile(String token, String id, String json)
            throws Exception {
        String url = "https://www.googleapis.com/upload/drive/v3/files/"
                + enc(id) + "?uploadType=media";
        try {
            return patchJsonFileMethod(token, url, json, "PATCH", false);
        } catch (java.net.ProtocolException e) {
            // Reserva p/ pilha HTTP que recusa PATCH direto.
            return patchJsonFileMethod(token, url, json, "POST", true);
        }
    }

    private static int patchJsonFileMethod(String token, String url,
                                           String json, String method,
                                           boolean override)
            throws Exception {
        HttpURLConnection c = open(url);
        c.setRequestMethod(method);
        if (override)
            c.setRequestProperty("X-HTTP-Method-Override", "PATCH");
        c.setRequestProperty("Authorization", "Bearer " + token);
        c.setRequestProperty("Content-Type",
                "application/json; charset=UTF-8");
        c.setDoOutput(true);
        OutputStream os = c.getOutputStream();
        os.write(json.getBytes(UTF8));
        os.close();
        int code = c.getResponseCode();
        String resp = "";
        try {
            resp = readAll(code >= 400 ? c.getErrorStream()
                                       : c.getInputStream());
        } catch (Exception ignored) {}
        lastPatchErro = code >= 400 ? resumoErro(resp) : "";
        return code;
    }

    // ---------- rastreio p/ index.json ----------
    static class Tracked {
        String fileId; int channel; String camName;
        long startMs; long endMs; long bytes; String codec; String name;
    }

    private static File trackingFile(Context ctx) {
        return new File(ctx.getFilesDir(), "drive-index.tsv");
    }

    private static List<Tracked> readTracking(Context ctx) {
        List<Tracked> out = new ArrayList<Tracked>();
        File f = trackingFile(ctx);
        if (!f.exists()) return out;
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(
                    new FileInputStream(f), UTF8));
            String line;
            while ((line = r.readLine()) != null) {
                String[] p = line.split("\t", -1);
                if (p.length < 8) continue;
                Tracked t = new Tracked();
                t.fileId = p[0];
                t.channel = (int) parseLong(p[1]);
                t.camName = p[2];
                t.startMs = parseLong(p[3]);
                t.endMs = parseLong(p[4]);
                t.bytes = parseLong(p[5]);
                t.codec = p[6];
                t.name = p[7];
                if (!t.fileId.isEmpty()) out.add(t);
            }
            r.close();
        } catch (Exception e) {
            DiagLog.log("Drive: leitura do rastreio falhou: " + safe(e));
        }
        return out;
    }

    // Teto do rastreio (v1.59): escala com o teto efetivo de
    // GB (~220 segmentos/GB) com piso de 5000 (comportamento
    // antigo p/ tetos pequenos) e teto de seguranca de 60000
    // p/ aparelho fraco. Teto definido 100 GB = efetivo 98 GB
    // = 21560 segmentos (~3,7 dias com 4 cameras), em vez dos
    // 5000 fixos (~21 h) que escondiam o resto do Drive.
    static int limiteRastreio(Context ctx) {
        long v = (long) effectiveCapGb(ctx) * 220L;
        if (v < 5000) v = 5000;
        if (v > 60000) v = 60000;
        return (int) v;
    }

    private static void writeTracking(Context ctx, List<Tracked> items) {
        Collections.sort(items, new Comparator<Tracked>() {
            @Override public int compare(Tracked a, Tracked b) {
                return Long.compare(a.startMs, b.startMs);
            }
        });
        int limite = limiteRastreio(ctx);
        if (items.size() > limite) {
            int podados = items.size() - limite;
            // Dia podado muda no Drive: republicar o indice
            // daquele dia sem os segmentos que sairam.
            for (int i = 0; i < podados; i++)
                marcarDiaSujo(items.get(i).startMs);
            items.subList(0, podados).clear();
            DiagLog.log("IndexDias: rastreio podado: " + podados
                    + " segmento(s) mais antigo(s) fora (limite "
                    + limite + ", teto efetivo "
                    + effectiveCapGb(ctx) + " GB).");
        }
        File f = trackingFile(ctx);
        File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
        try {
            FileOutputStream out = new FileOutputStream(tmp);
            for (Tracked t : items) {
                String line = t.fileId + "\t" + t.channel + "\t"
                        + clean(t.camName) + "\t" + t.startMs + "\t"
                        + t.endMs + "\t" + t.bytes + "\t" + clean(t.codec)
                        + "\t" + clean(t.name) + "\n";
                out.write(line.getBytes(UTF8));
            }
            out.close();
            if (!tmp.renameTo(f)) {
                FileOutputStream direct = new FileOutputStream(f);
                FileInputStream in = new FileInputStream(tmp);
                byte[] buf = new byte[8192]; int n;
                while ((n = in.read(buf)) > 0) direct.write(buf, 0, n);
                in.close(); direct.close(); tmp.delete();
            }
        } catch (Exception e) {
            DiagLog.log("Drive: escrita do rastreio falhou: " + safe(e));
        }
    }

    private static String clean(String s) {
        return s == null ? "" : s.replace("\t", " ").replace("\n", " ");
    }

    private static void recordUploaded(Context ctx, Item item, File file,
                                       String fileId) {
        try {
            if (fileId == null || fileId.isEmpty()) {
                DiagLog.log("Drive: upload sem fileId na resposta; "
                        + "segmento fora do index.json (upload ok).");
                return;
            }
            Tracked t = new Tracked();
            t.fileId = fileId;
            t.channel = item.channel;
            t.camName = item.camName;
            long modified = file.lastModified();
            t.startMs = StorageProtocol.segmentStartMs(file, modified);
            t.endMs = StorageProtocol.segmentEndMs(t.startMs, modified, 0);
            t.bytes = file.length();
            t.codec = StorageProtocol.sniffCodec(file);
            t.name = file.getName();
            synchronized (INDEX_LOCK) {
                List<Tracked> items = readTracking(ctx);
                List<Tracked> keep = new ArrayList<Tracked>();
                for (Tracked old : items)
                    // Duplicado canal+inicio (reenvio de copia que
                    // ja tinha subido): fica so a entrada nova,
                    // senao o index infla e o teto conta dobrado.
                    if (!old.fileId.equals(t.fileId)
                            && !(old.channel == t.channel
                                    && old.startMs == t.startMs))
                        keep.add(old);
                keep.add(t);
                writeTracking(ctx, keep);
            }
            marcarDiaSujo(t.startMs);
            // Subiu (de novo): a lapide antiga nao pode derrubar
            // este segmento numa mescla/reenvio futuro.
            removeTombstones(ctx, java.util.Arrays.asList(
                    t.fileId, chaveSegmento(t.channel, t.startMs)));
            indexDirty = true;
            schedulePresence(ctx, false);
        } catch (Exception e) {
            DiagLog.log("Drive: rastrear segmento falhou: " + safe(e));
        }
    }

    private static void removeFromTracking(Context ctx,
                                           List<String> fileIds) {
        try {
            addTombstones(ctx, fileIds);
            synchronized (INDEX_LOCK) {
                List<Tracked> items = readTracking(ctx);
                List<Tracked> keep = new ArrayList<Tracked>();
                // Lapide tambem por canal+inicio: o reenvio de
                // copias locais nao ressuscita o que o teto de
                // GB apagou de proposito (fileId novo escaparia
                // da lapide antiga).
                List<String> chavesApagadas = new ArrayList<String>();
                for (Tracked t : items) {
                    if (!fileIds.contains(t.fileId)) keep.add(t);
                    else {
                        chavesApagadas.add(
                                chaveSegmento(t.channel, t.startMs));
                        // Teto apagou: indice do dia (mesmo dia
                        // fechado) precisa refletir a exclusao.
                        marcarDiaSujo(t.startMs);
                    }
                }
                addTombstones(ctx, chavesApagadas);
                if (keep.size() != items.size())
                    writeTracking(ctx, keep);
            }
            indexDirty = true;
            schedulePresence(ctx, false);
        } catch (Exception e) {
            DiagLog.log("Drive: limpar rastreio falhou: " + safe(e));
        }
    }


    // ---------- protecao/reconstrucao do index.json ----------
    // Incidente 15/12/2026: apos reinstalar, o rastreio local
    // vazio sobrescreveu o index.json de 2144 segmentos com 0/1.
    // Os .mp4 continuaram no Drive; so o manifesto se perdeu.
    // Regras novas: (1) nunca gravar index sem antes baixar e
    // mesclar o existente (falha ao baixar = nao grava);
    // (2) na primeira sincronizacao do processo/login (e no
    // botao manual), varrer NV-CAT/canal*/data/*.mp4 via API e
    // reconstruir o rastreio mesclando; (3) exclusoes do teto
    // viram lapides p/ a mescla nao ressuscitar apagados.
    private static volatile boolean indexSyncDone = false;

    private static File tombstoneFile(Context ctx) {
        return new File(ctx.getFilesDir(), "drive-index-apagados.tsv");
    }
    private static java.util.Set<String> readTombstones(Context ctx) {
        java.util.Set<String> out = new java.util.HashSet<String>();
        File f = tombstoneFile(ctx);
        if (!f.exists()) return out;
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(
                    new FileInputStream(f), UTF8));
            String line;
            while ((line = r.readLine()) != null)
                if (!line.trim().isEmpty()) out.add(line.trim());
            r.close();
        } catch (Exception ignored) {}
        return out;
    }
    private static void addTombstones(Context ctx, List<String> ids) {
        if (ids == null || ids.isEmpty()) return;
        synchronized (INDEX_LOCK) {
            java.util.Set<String> all = readTombstones(ctx);
            all.addAll(ids);
            List<String> lista = new ArrayList<String>(all);
            while (lista.size() > 10000) lista.remove(0);
            try {
                FileOutputStream out =
                        new FileOutputStream(tombstoneFile(ctx));
                for (String id : lista)
                    out.write((id + "\n").getBytes(UTF8));
                out.close();
            } catch (Exception ignored) {}
        }
    }

    private static void removeTombstones(Context ctx,
                                         List<String> ids) {
        if (ids == null || ids.isEmpty()) return;
        synchronized (INDEX_LOCK) {
            java.util.Set<String> all = readTombstones(ctx);
            if (!all.removeAll(ids)) return;
            try {
                FileOutputStream out =
                        new FileOutputStream(tombstoneFile(ctx));
                for (String id : all)
                    out.write((id + "\n").getBytes(UTF8));
                out.close();
            } catch (Exception ignored) {}
        }
    }

    // Mescla entradas no rastreio local (uniao por fileId e por
    // canal+inicio; lapides ficam fora). Retorna quantas entraram.
    private static int mergeIntoTracking(Context ctx,
                                         List<Tracked> incoming) {
        if (incoming == null || incoming.isEmpty()) return 0;
        synchronized (INDEX_LOCK) {
            List<Tracked> items = readTracking(ctx);
            java.util.Set<String> ids = new java.util.HashSet<String>();
            java.util.Set<String> chaves =
                    new java.util.HashSet<String>();
            for (Tracked t : items) {
                ids.add(t.fileId);
                chaves.add(t.channel + "@" + t.startMs);
            }
            java.util.Set<String> lapides = readTombstones(ctx);
            int added = 0;
            for (Tracked t : incoming) {
                if (t == null || t.fileId == null
                        || t.fileId.isEmpty()) continue;
                if (lapides.contains(t.fileId)) continue;
                if (ids.contains(t.fileId)) continue;
                if (t.startMs > 0
                        && chaves.contains(t.channel + "@" + t.startMs))
                    continue;
                items.add(t);
                ids.add(t.fileId);
                chaves.add(t.channel + "@" + t.startMs);
                marcarDiaSujo(t.startMs);
                added++;
            }
            if (added > 0) writeTracking(ctx, items);
            return added;
        }
    }

    private static List<Tracked> parseRemoteIndex(String body) {
        List<Tracked> out = new ArrayList<Tracked>();
        try {
            JSONArray segs = new JSONObject(body)
                    .optJSONArray("segmentos");
            if (segs == null) return out;
            for (int i = 0; i < segs.length(); i++) {
                JSONObject o = segs.optJSONObject(i);
                if (o == null) continue;
                Tracked t = new Tracked();
                t.fileId = o.optString("fileId", "");
                int canal = o.optInt("canal", o.optInt("channel", 0));
                t.channel = Math.max(0, canal - 1);
                t.camName = o.optString("nome", "");
                t.startMs = o.optLong("inicioEpochMs",
                        o.optLong("startEpochMs", 0));
                t.endMs = o.optLong("fimEpochMs",
                        o.optLong("endEpochMs", t.startMs + 60000));
                if (t.endMs <= t.startMs) t.endMs = t.startMs + 60000;
                t.bytes = o.optLong("bytes", 0);
                t.codec = o.optString("codec", "");
                t.name = "";
                if (!t.fileId.isEmpty()) out.add(t);
            }
        } catch (Exception e) {
            DiagLog.log("Index: parse do index remoto falhou: "
                    + safe(e));
        }
        return out;
    }

    // null = nao consegui baixar (NAO gravar por cima);
    // lista vazia = nao existe index ainda (usuario novo).
    private static List<Tracked> downloadRemoteIndex(Context ctx,
                                                     String token)
            throws Exception {
        String pasta = pastaRaizId(ctx, token);
        String id = findFileId(ctx, token, pasta, "index.json");
        if (id.isEmpty()) return new ArrayList<Tracked>();
        String body = downloadText(token, id);
        if (body == null || body.trim().isEmpty())
            throw new Exception("index.json vazio/ilegivel no Drive");
        return parseRemoteIndex(body);
    }

    private static List<JSONObject> listChildren(String token,
                                                 String parentId)
            throws Exception {
        List<JSONObject> out = new ArrayList<JSONObject>();
        String pageToken = null;
        do {
            String q = "'" + parentId + "' in parents and trashed=false";
            String url = "https://www.googleapis.com/drive/v3/files"
                    + "?q=" + enc(q)
                    + "&fields=" + enc("nextPageToken,files(id,name,"
                            + "mimeType,size,createdTime,modifiedTime,"
                            + "videoMediaMetadata(durationMillis))")
                    + "&pageSize=1000"
                    + (pageToken == null ? ""
                            : "&pageToken=" + enc(pageToken));
            JSONObject page = getJson(url, token);
            JSONArray files = page.optJSONArray("files");
            if (files != null)
                for (int i = 0; i < files.length(); i++)
                    out.add(files.getJSONObject(i));
            pageToken = page.optString("nextPageToken", null);
        } while (pageToken != null && !pageToken.isEmpty());
        return out;
    }

    private static long parseSegmentNameMs(String name) {
        try {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("(\\d{4}-\\d{2}-\\d{2})_(\\d{2})-(\\d{2})-(\\d{2})")
                    .matcher(name == null ? "" : name);
            if (m.find()) {
                java.text.SimpleDateFormat f =
                        new java.text.SimpleDateFormat(
                                "yyyy-MM-dd_HH-mm-ss", Locale.US);
                return f.parse(m.group(1) + "_" + m.group(2) + "-"
                        + m.group(3) + "-" + m.group(4)).getTime();
            }
        } catch (Exception ignored) {}
        return 0;
    }
    private static long parseRfc3339Ms(String s) {
        if (s == null || s.isEmpty()) return 0;
        String[] fmts = {"yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
                "yyyy-MM-dd'T'HH:mm:ss'Z'"};
        for (String fmt : fmts) {
            try {
                java.text.SimpleDateFormat f =
                        new java.text.SimpleDateFormat(fmt, Locale.US);
                f.setTimeZone(TimeZone.getTimeZone("UTC"));
                return f.parse(s).getTime();
            } catch (Exception ignored) {}
        }
        return 0;
    }

    // Varre NV-CAT/canalNN_nome/AAAA-MM-DD/*.mp4 (conta dona,
    // escopo drive.file enxerga os arquivos do app) e devolve
    // as entradas reconstruidas. Duracao: videoMediaMetadata
    // quando o Drive ja processou; senao estimativa de 60 s.
    private static List<Tracked> scanDriveSegments(Context ctx,
                                                   String token)
            throws Exception {
        List<Tracked> out = new ArrayList<Tracked>();
        String raiz = pastaRaizId(ctx, token);
        // fila: {folderId, canal(0-based ou -1), nomeCamera, nivel}
        List<String[]> fila = new ArrayList<String[]>();
        fila.add(new String[]{raiz, "-1", "", "0"});
        int pastas = 0;
        while (!fila.isEmpty()) {
            String[] atual = fila.remove(0);
            int nivel = (int) parseLong(atual[3]);
            if (nivel > 4) continue;
            pastas++;
            for (JSONObject f : listChildren(token, atual[0])) {
                String nome = f.optString("name", "");
                String mime = f.optString("mimeType", "");
                String id = f.optString("id", "");
                if (id.isEmpty()) continue;
                if ("application/vnd.google-apps.folder".equals(mime)) {
                    int canal = (int) parseLong(atual[1]);
                    String cam = atual[2];
                    java.util.regex.Matcher m = java.util.regex.Pattern
                            .compile("^canal(\\d+)[_\\- ]?(.*)$")
                            .matcher(nome);
                    if (m.find()) {
                        canal = Math.max(0,
                                (int) parseLong(m.group(1)) - 1);
                        cam = m.group(2).replace('_', ' ').trim();
                        // tira sufixo de MAC (6 hex) do nome
                        cam = cam.replaceAll("\\s+[0-9a-fA-F]{6}$", "");
                        if (cam.isEmpty()) cam = "Câmera " + (canal + 1);
                    }
                    fila.add(new String[]{id, String.valueOf(canal),
                            cam, String.valueOf(nivel + 1)});
                } else if (nome.toLowerCase(Locale.US).endsWith(".mp4")) {
                    int canal = (int) parseLong(atual[1]);
                    if (canal < 0) continue; // fora de canalNN: ignora
                    Tracked t = new Tracked();
                    t.fileId = id;
                    t.channel = canal;
                    t.camName = atual[2].isEmpty()
                            ? "Câmera " + (canal + 1) : atual[2];
                    t.startMs = parseSegmentNameMs(nome);
                    if (t.startMs <= 0) {
                        long criado = parseRfc3339Ms(
                                f.optString("createdTime", ""));
                        t.startMs = criado > 60000
                                ? criado - 60000 : criado;
                    }
                    long dur = 60000;
                    JSONObject vm = f.optJSONObject("videoMediaMetadata");
                    if (vm != null) {
                        long d = parseLong(
                                vm.optString("durationMillis", "0"));
                        if (d >= 1000 && d <= 180000) dur = d;
                    }
                    t.endMs = t.startMs + dur;
                    t.bytes = parseLong(f.optString("size", "0"));
                    t.codec = "";
                    t.name = nome;
                    out.add(t);
                }
            }
        }
        DiagLog.log("Index: varredura Drive: " + pastas
                + " pasta(s), " + out.size() + " .mp4 de segmento.");
        return out;
    }

    // ---------- reenvio de copias locais (16/12/2026) ----------
    // Incidente: o teto de GB apagou o meio de 15/12 do Drive
    // (ordenava por data de upload; corrigido v1.51), mas as
    // copias locais no aparelho gravador continuam existindo.
    // Isto varre as copias locais e enfileira pra subir de
    // novo so o que NAO esta no Drive (index + varredura),
    // nao esta na fila e nao foi apagado pelo teto de
    // proposito (lapide canal+inicio). Manual, pelo botao
    // nos Ajustes (nada sobe sozinho sem ele pedir).
    private static List<File> copiasLocais(Context ctx) {
        List<File> out = new ArrayList<File>();
        java.util.Set<String> vistos = new java.util.HashSet<String>();
        java.util.Set<String> vistosSegmento =
                new java.util.HashSet<String>();
        // Pasta publica primeiro (copia facil de achar); a
        // mesma gravacao em dois lugares sobe uma vez so.
        for (PublicStorage.Entry e : PublicStorage.querySegments(ctx)) {
            File f = e.file();
            String seg = StorageProtocol.channelOf(f) + "|"
                    + f.getName() + "|" + e.size;
            if (vistos.add(f.getAbsolutePath())
                    && vistosSegmento.add(seg)) out.add(f);
        }
        List<File> raizes = new ArrayList<File>();
        for (NvrService.Volume v : NvrService.recordingVolumes(ctx)) {
            raizes.add(v.recordingsDir());
            raizes.add(new File(v.base, "MeuAndroidCam"));
        }
        try {
            File ext = android.os.Environment
                    .getExternalStorageDirectory();
            if (ext != null) {
                raizes.add(new File(ext, "NV-CAT"));
                raizes.add(new File(ext, "MeuAndroidCam"));
            }
        } catch (Exception ignored) {}
        for (File raiz : raizes) {
            for (File f : StorageProtocol.scanSegments(raiz)) {
                String seg = StorageProtocol.channelOf(f) + "|"
                        + f.getName() + "|" + f.length();
                if (vistos.add(f.getAbsolutePath())
                        && vistosSegmento.add(seg)) out.add(f);
            }
        }
        return out;
    }

    // presentes = chaves canal@inicio confirmadas no Drive
    // (index remoto + varredura + rastreio). Retorna a
    // mensagem pro usuario/log.
    private static String reenviarFaltantes(Context ctx,
                                            java.util.Set<String> presentes) {
        java.util.Set<String> lapides = readTombstones(ctx);
        java.util.Set<String> naFila = new java.util.HashSet<String>();
        synchronized (QUEUE_LOCK) {
            for (Item it : readQueue(ctx))
                naFila.add(chaveSegmento(new File(it.path), it.channel));
        }
        long agora = System.currentTimeMillis();
        List<Item> novos = new ArrayList<Item>();
        int locais = 0, jaLa = 0, recentes = 0, ressuscitados = 0;
        long bytes = 0;
        String primeiro = "", ultimo = "";
        List<File> copias = copiasLocais(ctx);
        Collections.sort(copias, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return Long.compare(
                        StorageProtocol.segmentStartMs(a, a.lastModified()),
                        StorageProtocol.segmentStartMs(b, b.lastModified()));
            }
        });
        for (File f : copias) {
            String path = f.getAbsolutePath().replace('\\', '/');
            if (path.contains("/exportacoes/")
                    || path.contains("/fotos/")
                    || path.contains("/logs/")) continue;
            int canal = StorageProtocol.channelOf(f);
            if (canal < 0) continue;
            locais++;
            String chave = chaveSegmento(f, canal);
            if (presentes.contains(chave) || naFila.contains(chave)) {
                jaLa++;
                continue;
            }
            // Lapide NAO bloqueia o reenvio manual: quem apertou
            // o botao quer a gravacao de volta, mesmo que o teto
            // ja a tenha apagado uma vez (16/12/2026: o teto
            // apagou a manha de 15/12 recem-reenviada e a lapide
            // impedia qualquer nova tentativa).
            if (lapides.contains(chave)) ressuscitados++;
            // Fechou ha pouco: pode estar convertendo ou a
            // caminho da fila pelo fechamento normal. O
            // proximo reenvio (ou o fechamento) resolve.
            if (agora - f.lastModified() < 75000) {
                recentes++;
                continue;
            }
            Item it = new Item();
            it.path = f.getAbsolutePath();
            it.size = f.length();
            it.channel = canal;
            String nome = appPrefs(ctx).getString(
                    "cam_ch" + canal + "_nome", "");
            it.camName = nome.isEmpty() ? "Câmera " + (canal + 1) : nome;
            it.attempts = 0;
            it.nextTry = 0;
            novos.add(it);
            bytes += it.size;
            if (primeiro.isEmpty()) primeiro = f.getName();
            ultimo = f.getName();
        }
        int entraram = enqueueLote(ctx, novos);
        // Aviso de teto: se o que ja esta na nuvem + o reenvio
        // nao cabe no teto de GB, o teto apaga os mais antigos
        // (justamente os reenviados) quando a fila drenar.
        long naNuvem = 0;
        synchronized (INDEX_LOCK) {
            for (Tracked t : readTracking(ctx)) naNuvem += t.bytes;
        }
        long tetoBytes = effectiveCapBytes(ctx);
        String avisoTeto = "";
        if (entraram > 0 && naNuvem + bytes > tetoBytes) {
            long precisaGb = (naNuvem + bytes + GB - 1) / GB
                    + SAFETY_MARGIN_GB;
            avisoTeto = " ATENCAO: nuvem (" + NvrService.formatBytes(naNuvem)
                    + ") + reenvio (" + NvrService.formatBytes(bytes)
                    + ") passa do uso maximo de " + effectiveCapGb(ctx)
                    + " GB (teto " + capGb(ctx) + " GB menos margem de "
                    + SAFETY_MARGIN_GB + " GB); aumente o teto para ~"
                    + precisaGb
                    + " GB ou o teto apagara os mais antigos de novo.";
        }
        String msg = "Reenvio de copias locais: " + locais
                + " copia(s) local(is), " + jaLa
                + " ja no Drive/fila, " + entraram
                + " enfileirada(s) p/ subir de novo ("
                + NvrService.formatBytes(bytes) + ")"
                + (entraram > 0
                        ? " de " + primeiro + " a " + ultimo : "")
                + (recentes > 0
                        ? "; " + recentes + " recente(s) aguardando"
                                + " fechar/converter" : "")
                + (ressuscitados > 0
                        ? "; " + ressuscitados
                                + " ja tinham sido apagados pelo teto"
                                + " e voltam mesmo assim" : "")
                + "." + avisoTeto;
        DiagLog.log("Drive: " + msg);
        return msg;
    }

    // Botao manual: primeiro confirma o que existe no Drive
    // (reconstrucao do index), depois enfileira o que falta.
    public static String reenviarCopiasLocais(Context ctx)
            throws Exception {
        if (!loggedIn(ctx))
            throw new Exception("entre com Google primeiro");
        java.util.Set<String> presentes = reconstruirIndex(ctx).chaves;
        return reenviarFaltantes(ctx, presentes);
    }

    private static class ResultadoIndex {
        String msg = "";
        java.util.Set<String> chaves = new java.util.HashSet<String>();
    }

    // Reconstrucao completa (botao manual / automatica):
    // mescla index remoto + varredura no rastreio e regrava.
    public static String rebuildIndexFromDrive(Context ctx)
            throws Exception {
        return reconstruirIndex(ctx).msg;
    }

    private static ResultadoIndex reconstruirIndex(Context ctx)
            throws Exception {
        String token = accessToken(ctx);
        if (token == null || token.isEmpty())
            throw new Exception("entre com Google primeiro");
        int antes;
        synchronized (INDEX_LOCK) { antes = readTracking(ctx).size(); }
        List<Tracked> remoto = downloadRemoteIndex(ctx, token);
        int doIndex = mergeIntoTracking(ctx, remoto);
        List<Tracked> varridos = scanDriveSegments(ctx, token);
        int daVarredura = mergeIntoTracking(ctx, varridos);
        int total;
        synchronized (INDEX_LOCK) { total = readTracking(ctx).size(); }
        upsertJson(ctx, "index.json", indexJson(ctx).toString());
        publicarIndexDiasSeguro(ctx);
        int compartilhando = enfileirarCompartilharIndex(ctx,
                "reconstrucao manual");
        indexSyncDone = true;
        indexDirty = false;
        lastIndexAt = System.currentTimeMillis();
        String msg = "Index reconstruido: rastreio " + antes
                + " -> " + total + " segmento(s) (+" + doIndex
                + " do index remoto, +" + daVarredura
                + " da varredura de " + varridos.size() + " .mp4; "
                + compartilhando + " permissao(oes) de convidado "
                + "enfileirada(s)).";
        DiagLog.log("Index: " + msg);
        ResultadoIndex r = new ResultadoIndex();
        r.msg = msg;
        for (Tracked t : remoto)
            r.chaves.add(chaveSegmento(t.channel, t.startMs));
        for (Tracked t : varridos)
            r.chaves.add(chaveSegmento(t.channel, t.startMs));
        synchronized (INDEX_LOCK) {
            for (Tracked t : readTracking(ctx))
                r.chaves.add(chaveSegmento(t.channel, t.startMs));
        }
        return r;
    }

    // Caminho normal de gravacao do index: baixa+mescla o
    // remoto ANTES (falha = excecao, nada sobrescrito); na
    // primeira vez do processo/login, varre e reconstrói
    // (cobre reinstalacao com rastreio vazio e index perdido).
    private static int syncAndWriteIndex(Context ctx) throws Exception {
        String token = accessToken(ctx);
        if (token == null || token.isEmpty())
            throw new Exception("sem token (login necessario)");
        int antes;
        synchronized (INDEX_LOCK) { antes = readTracking(ctx).size(); }
        List<Tracked> remoto = downloadRemoteIndex(ctx, token);
        int doIndex = mergeIntoTracking(ctx, remoto);
        if (doIndex > 0)
            DiagLog.log("Index: mesclei " + doIndex
                    + " segmento(s) do index remoto (local tinha "
                    + antes + ", remoto " + remoto.size() + ").");
        boolean primeiraSync = !indexSyncDone;
        if (primeiraSync) {
            try {
                List<Tracked> varridos = scanDriveSegments(ctx, token);
                int daVarredura = mergeIntoTracking(ctx, varridos);
                if (daVarredura > 0 || varridos.size() > antes)
                    DiagLog.log("Index: reconstrucao automatica: +"
                            + daVarredura + " segmento(s) da varredura"
                            + " (arquivos no Drive=" + varridos.size()
                            + ", rastreio local tinha " + antes + ").");
                indexSyncDone = true;
            } catch (Exception e) {
                // Varredura falhou mas a mescla do remoto ja
                // protege contra encolher: grava o mesclado e
                // tenta reconstruir no proximo ciclo.
                DiagLog.log("Index: varredura de reconstrucao "
                        + "falhou: " + safe(e)
                        + "; gravo so o mesclado e tento de novo.");
            }
        }
        int total;
        synchronized (INDEX_LOCK) { total = readTracking(ctx).size(); }
        if (primeiraSync)
            // Mesmo se a varredura nao trouxe nada novo (index ja
            // reconstruido por versao anterior), os segmentos do
            // index podem estar sem permissao p/ o convidado.
            enfileirarCompartilharIndex(ctx,
                    "primeira sincronizacao/reconstrucao automatica");
        if (total < remoto.size())
            // So encolhe por lapide (apagado no teto), duplicado
            // canal+inicio ou teto do rastreio -- a mescla
            // acima ja uniu tudo que existia no remoto (o
            // index.json e so a janela recente de 5000).
            DiagLog.log("Index: total " + total + " < remoto "
                    + remoto.size() + " apos mescla (lapides/"
                    + "duplicados/teto); gravando o mesclado.");
        upsertJson(ctx, "index.json", indexJson(ctx).toString());
        // Dias + manifesto depois do index.json: falha aqui
        // nao derruba o index ja gravado (log IndexDias: e
        // nova tentativa no proximo ciclo de sincronizacao).
        publicarIndexDiasSeguro(ctx);
        return total;
    }

    private static JSONObject segmentoJson(Tracked t)
            throws Exception {
        JSONObject s = new JSONObject();
        s.put("canal", t.channel + 1);
        s.put("channel", t.channel + 1);
        s.put("nome", t.camName);
        s.put("inicioEpochMs", t.startMs);
        s.put("startEpochMs", t.startMs);
        s.put("fimEpochMs", t.endMs);
        s.put("endEpochMs", t.endMs);
        s.put("duracaoMs", t.endMs - t.startMs);
        s.put("fileId", t.fileId);
        s.put("bytes", t.bytes);
        s.put("codec", t.codec);
        return s;
    }

    // index.json continua sendo a JANELA RECENTE (5000 mais
    // novos, ~1,2 MB): site e Viewer antigo leem igual a
    // antes. O historico completo vai nos indices por dia.
    private static JSONObject indexJson(Context ctx) throws Exception {
        List<Tracked> items;
        synchronized (INDEX_LOCK) { items = readTracking(ctx); }
        if (items.size() > 5000)
            items = new ArrayList<Tracked>(
                    items.subList(items.size() - 5000, items.size()));
        JSONObject o = new JSONObject();
        o.put("versao", 1);
        o.put("aparelho", Build.MODEL);
        o.put("appVersion", LocalSiteServer.appVersion(ctx));
        o.put("fuso", TimeZone.getDefault().getID());
        o.put("timezone", TimeZone.getDefault().getID());
        o.put("atualizadoEmEpochMs", System.currentTimeMillis());
        o.put("updatedAtEpochMs", System.currentTimeMillis());
        o.put("canais", channelsJson(ctx));
        JSONArray segs = new JSONArray();
        for (Tracked t : items) segs.put(segmentoJson(t));
        o.put("segmentos", segs);
        return o;
    }

    // ---------- indice dividido por dia (v1.59) ----------
    // index-AAAA-MM-DD.json por dia de gravacao (fuso local,
    // mesmo formato de segmentos do index.json + campo dia)
    // + manifesto pequeno index-dias.json. So dia alterado e
    // reescrito; dia fechado nao muda (exceto teto apagando
    // segmento dele, que marca o dia sujo). Dia que esvaziou:
    // publica o arquivo com segmentos=[] e SAI do manifesto
    // (Viewer novo le so dias do manifesto; SAF idem quando
    // ha manifesto). Metadados locais (dia, atualizadoEm,
    // segmentos, hash) persistem em index-dias-meta.tsv p/
    // o manifesto nao trocar o atualizadoEm de dia intacto
    // (senao o Viewer rebaixaria todos os dias a cada minuto)
    // e p/ detectar mudanca mesmo se o processo morrer com
    // dia sujo pendente (contagem/hash divergem = republica).
    private static final Object DIAS_LOCK = new Object();
    private static final java.util.Set<String> diasSujos =
            new java.util.HashSet<String>();
    private static volatile boolean indexDiasPublicado = false;
    private static volatile boolean manifestoDiasPendente = true;

    static String diaDe(long startMs) {
        return new java.text.SimpleDateFormat("yyyy-MM-dd",
                Locale.US).format(new java.util.Date(startMs));
    }

    private static void marcarDiaSujo(long startMs) {
        if (startMs <= 0) return;
        synchronized (DIAS_LOCK) { diasSujos.add(diaDe(startMs)); }
    }

    private static File indexDiasMetaFile(Context ctx) {
        return new File(ctx.getFilesDir(), "index-dias-meta.tsv");
    }

    // dia -> {atualizadoEm, segmentos, hash}
    private static java.util.Map<String, long[]> lerMetaDias(
            Context ctx) {
        java.util.Map<String, long[]> out =
                new java.util.TreeMap<String, long[]>();
        File f = indexDiasMetaFile(ctx);
        if (!f.exists()) return out;
        try {
            BufferedReader r = new BufferedReader(
                    new InputStreamReader(
                            new FileInputStream(f), UTF8));
            String line;
            while ((line = r.readLine()) != null) {
                String[] p = line.split("\t", -1);
                if (p.length < 4) continue;
                out.put(p[0], new long[]{parseLong(p[1]),
                        parseLong(p[2]), parseLong(p[3])});
            }
            r.close();
        } catch (Exception e) {
            DiagLog.log("IndexDias: leitura de metadados "
                    + "falhou: " + safe(e));
        }
        return out;
    }

    private static void escreverMetaDias(Context ctx,
            java.util.Map<String, long[]> meta) {
        File f = indexDiasMetaFile(ctx);
        File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
        try {
            FileOutputStream out = new FileOutputStream(tmp);
            for (java.util.Map.Entry<String, long[]> e
                    : meta.entrySet()) {
                long[] v = e.getValue();
                out.write((e.getKey() + "\t" + v[0] + "\t" + v[1]
                        + "\t" + v[2] + "\n").getBytes(UTF8));
            }
            out.close();
            if (!tmp.renameTo(f)) {
                FileOutputStream direct = new FileOutputStream(f);
                FileInputStream in = new FileInputStream(tmp);
                byte[] buf = new byte[8192]; int n;
                while ((n = in.read(buf)) > 0)
                    direct.write(buf, 0, n);
                in.close(); direct.close(); tmp.delete();
            }
        } catch (Exception e) {
            DiagLog.log("IndexDias: escrita de metadados "
                    + "falhou: " + safe(e));
        }
    }

    private static long hashDia(List<Tracked> items) {
        long h = 1125899906842597L;
        for (Tracked t : items) {
            h = h * 31 + (t.fileId == null ? 0 : t.fileId.hashCode());
            h = h * 31 + t.channel;
            h = h * 31 + t.startMs;
            h = h * 31 + t.endMs;
        }
        return h;
    }

    private static JSONObject diaJson(Context ctx, String dia,
            List<Tracked> items) throws Exception {
        JSONObject o = new JSONObject();
        o.put("versao", 2);
        o.put("dia", dia);
        o.put("aparelho", Build.MODEL);
        o.put("appVersion", LocalSiteServer.appVersion(ctx));
        o.put("fuso", TimeZone.getDefault().getID());
        o.put("timezone", TimeZone.getDefault().getID());
        o.put("atualizadoEmEpochMs", System.currentTimeMillis());
        o.put("updatedAtEpochMs", System.currentTimeMillis());
        o.put("canais", channelsJson(ctx));
        JSONArray segs = new JSONArray();
        for (Tracked t : items) segs.put(segmentoJson(t));
        o.put("segmentos", segs);
        return o;
    }

    private static void publicarIndexDiasSeguro(Context ctx) {
        try { publicarIndexDias(ctx); }
        catch (Exception e) {
            DiagLog.log("IndexDias: publicar falhou: " + safe(e)
                    + "; index.json ja gravado fica valendo, "
                    + "tento de novo no proximo ciclo.");
        }
    }

    private static void publicarIndexDias(Context ctx) {
        List<Tracked> items;
        synchronized (INDEX_LOCK) { items = readTracking(ctx); }
        java.text.SimpleDateFormat fmt =
                new java.text.SimpleDateFormat("yyyy-MM-dd",
                        Locale.US);
        java.util.Map<String, List<Tracked>> porDia =
                new java.util.TreeMap<String, List<Tracked>>();
        int semData = 0;
        for (Tracked t : items) {
            if (t.startMs <= 0) { semData++; continue; }
            String dia = fmt.format(new java.util.Date(t.startMs));
            List<Tracked> lista = porDia.get(dia);
            if (lista == null) {
                lista = new ArrayList<Tracked>();
                porDia.put(dia, lista);
            }
            lista.add(t);
        }
        java.util.Map<String, long[]> meta = lerMetaDias(ctx);
        java.util.Set<String> sujos;
        boolean primeira;
        synchronized (DIAS_LOCK) {
            sujos = new java.util.HashSet<String>(diasSujos);
            primeira = !indexDiasPublicado;
        }
        // Dias a (re)publicar: primeira vez todos; depois so
        // sujos ou divergentes dos metadados (processo morreu
        // com pendencia, reinstalacao, troca de conta).
        java.util.Set<String> publicar =
                new java.util.TreeSet<String>();
        for (java.util.Map.Entry<String, List<Tracked>> e
                : porDia.entrySet()) {
            long[] m = meta.get(e.getKey());
            if (primeira || sujos.contains(e.getKey()) || m == null
                    || m[1] != e.getValue().size()
                    || m[2] != hashDia(e.getValue()))
                publicar.add(e.getKey());
        }
        // Dia sujo que esvaziou (teto apagou tudo): publica
        // vazio e sai do manifesto.
        for (String dia : sujos)
            if (!porDia.containsKey(dia)) publicar.add(dia);
        int ok = 0, falhas = 0;
        boolean metaMudou = false;
        for (String dia : publicar) {
            List<Tracked> lista = porDia.get(dia);
            if (lista == null) lista = new ArrayList<Tracked>();
            try {
                upsertJson(ctx, "index-" + dia + ".json",
                        diaJson(ctx, dia, lista).toString());
                if (lista.isEmpty()) meta.remove(dia);
                else meta.put(dia, new long[]{
                        System.currentTimeMillis(), lista.size(),
                        hashDia(lista)});
                metaMudou = true;
                synchronized (DIAS_LOCK) { diasSujos.remove(dia); }
                ok++;
                DiagLog.log("IndexDias: index-" + dia + ".json "
                        + "publicado (" + lista.size()
                        + " segmento(s)).");
            } catch (Exception e) {
                falhas++;
                DiagLog.log("IndexDias: publicar index-" + dia
                        + ".json falhou: " + safe(e)
                        + "; dia fica pendente p/ proximo ciclo, "
                        + "outros dias e index.json nao sao "
                        + "afetados.");
            }
        }
        if (metaMudou) escreverMetaDias(ctx, meta);
        synchronized (DIAS_LOCK) { indexDiasPublicado = true; }
        if (ok == 0 && !manifestoDiasPendente && !primeira) {
            DiagLog.log("IndexDias: nenhum dia alterado ("
                    + porDia.size() + " dia(s), " + items.size()
                    + " segmento(s) no rastreio"
                    + (semData > 0 ? ", " + semData
                            + " sem data fora dos dias" : "")
                    + "); manifesto nao reescrito.");
            return;
        }
        // Manifesto reflete o que esta PUBLICADO (metadados):
        // dia que falhou mantem entrada antiga (ou fica fora
        // se nunca publicou) e o Viewer nao rebaixa a toa.
        try {
            JSONObject man = new JSONObject();
            man.put("versao", 2);
            man.put("aparelho", Build.MODEL);
            man.put("appVersion", LocalSiteServer.appVersion(ctx));
            man.put("fuso", TimeZone.getDefault().getID());
            man.put("timezone", TimeZone.getDefault().getID());
            man.put("atualizadoEmEpochMs",
                    System.currentTimeMillis());
            man.put("canais", channelsJson(ctx));
            JSONArray dias = new JSONArray();
            int totalSegs = 0;
            for (String dia : porDia.keySet()) {
                long[] m = meta.get(dia);
                if (m == null) continue;
                JSONObject d = new JSONObject();
                d.put("dia", dia);
                d.put("arquivo", "index-" + dia + ".json");
                d.put("segmentos", m[1]);
                d.put("atualizadoEmEpochMs", m[0]);
                dias.put(d);
                totalSegs += (int) m[1];
            }
            man.put("dias", dias);
            upsertJson(ctx, "index-dias.json", man.toString());
            manifestoDiasPendente = false;
            DiagLog.log("IndexDias: manifesto index-dias.json "
                    + "publicado: " + dias.length() + " dia(s), "
                    + totalSegs + " segmento(s) no total; "
                    + ok + " dia(s) reescrito(s) neste ciclo, "
                    + falhas + " falha(s), rastreio="
                    + items.size() + " (limite "
                    + limiteRastreio(ctx) + ").");
        } catch (Exception e) {
            manifestoDiasPendente = true;
            DiagLog.log("IndexDias: publicar manifesto falhou: "
                    + safe(e) + "; tento de novo no proximo "
                    + "ciclo (dias ja publicados ficam valendo).");
        }
    }
}
