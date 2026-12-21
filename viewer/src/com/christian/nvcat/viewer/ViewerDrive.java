package com.christian.nvcat.viewer;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Comparator;
import java.util.List;

// Camada Google Drive do NV-CAT Viewer: mesmo sistema do site
// companheiro. Login OAuth PKCE (escopo drive.file), le
// presence.json/index.json da pasta NV-CAT do Drive do usuario,
// baixa segmentos para cache e escreve request-local.json para
// ativar o site local do aparelho gravador.
//
// Cliente OAuth tipo iOS criado 15/12/2026 no projeto Google
// Cloud "nv-cat" (355967520448), bundle
// com.christian.nvcat.viewer. Nenhum segredo e embutido
// (cliente iOS + PKCE, igual ao NV-CAT).
public class ViewerDrive {

    public static final String CLIENT_ID =
            "355967520448-qke1rp4kug2mv904f08464nitpb858eb.apps.googleusercontent.com";

    private static final String SCOPE =
            "openid email https://www.googleapis.com/auth/drive.readonly";
    private static final String API = "https://www.googleapis.com/drive/v3";
    private static final String UPLOAD =
            "https://www.googleapis.com/upload/drive/v3";

    public static boolean loginConfigurado() {
        return CLIENT_ID != null && !CLIENT_ID.isEmpty();
    }

    public static class Segmento {
        public int canal;
        public long inicioMs, fimMs, duracaoMs, bytes;
        public String fileId = "", codec = "", nome = "";
        public String remotoId = ""; // gravacoes do gravador
                                     // de fora (id opaco, sem Drive)
        public Uri uriLocal;      // modo aparelho (MediaStore)
        public File arquivoLocal; // cache baixado / arquivo direto
    }

    public static class Canal {
        public int canal;
        public String nome = "";
    }

    public static class Indice {
        public String fuso = "";
        public final List<Canal> canais = new ArrayList<Canal>();
        public final List<Segmento> segmentos = new ArrayList<Segmento>();
    }

    public static class Presenca {
        public boolean online, needsPassword, remoteEnabled;
        public String localUrl = "", aparelho = "", timezone = "";
        public long expiresAtMs, updatedAtMs;
        // Prototipo ao vivo fase 1 (17/12/2026).
        public boolean liveEnabled, liveOnline;
        public int liveViewers, livePort;
        public String liveIp = "";
        // Ao vivo de fora (17/12/2026): IP privado do
        // gravador na rede privada (motor VPN embutido em
        // espera leve); vazio = recurso desligado la.
        public String vpnIp = "";
        public int vpnPort;
        // Comunicacao inicial pelo Drive (18/12/2026):
        // presence.json diz quem e o gravador na rede
        // privada e se ele serve gravacoes locais.
        public String vpnHost = "", appVersion = "";
        public boolean gravacoesRemotas;
        // Bateria do gravador (21/12/2026): % + tomada,
        // via presence (fora de casa) e /live/status.
        public int bateriaPct = -1;
        public boolean bateriaTomada, bateriaCarregando;
        public long bateriaAtualizadaMs;
        public final List<Canal> canais = new ArrayList<Canal>();
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("nvcat_viewer", Context.MODE_PRIVATE);
    }

    public static boolean loggedIn(Context ctx) {
        return prefs(ctx).getBoolean("escopo_readonly", false)
                && (!prefs(ctx).getString("refresh_token", "").isEmpty()
                || !prefs(ctx).getString("access_token", "").isEmpty());
    }

    public static String accountEmail(Context ctx) {
        return prefs(ctx).getString("email", "");
    }

    // Sai da conta sem apagar o convite da familia nem a pasta
    // escolhida (SAF): so os tokens/e-mail da sessao.
    // Cache vinculado a conta (campo 17/12/2026: Viewer
    // logado na conta nova exibia timeline da conta
    // anterior). Trocar/sair de conta apaga indice em disco,
    // segmentos baixados e ao vivo em cache; nunca exibir
    // gravacao de outra conta.
    public static void limparCacheConta(Context ctx, String motivo) {
        apagarRecursivo(new File(ctx.getFilesDir(),
                "index-dias-cache"));
        apagarRecursivo(new File(ctx.getCacheDir(), "segmentos"));
        apagarRecursivo(new File(ctx.getCacheDir(), "aovivo"));
        DiagLog.log("Viewer cache da conta limpo (" + motivo + ").");
    }

    private static void apagarRecursivo(File f) {
        try {
            if (f == null || !f.exists()) return;
            if (f.isDirectory()) {
                File[] filhos = f.listFiles();
                if (filhos != null)
                    for (File filho : filhos)
                        apagarRecursivo(filho);
            }
            f.delete();
        } catch (Exception ignored) {}
    }

    public static void logout(Context ctx) {
        limparCacheConta(ctx, "sair/trocar de conta");
        prefs(ctx).edit()
                .remove("access_token").remove("refresh_token")
                .remove("access_expires_at").remove("email")
                .remove("pkce_verifier").remove("oauth_state")
                .remove("email_sem_escopo")
                .remove("escopo_readonly")
                .remove("convite_detectado_pasta")
                .remove("convite_detectado_conta").apply();
    }

    // Le o e-mail da conta (userinfo). Bloqueante: fora da UI.
    // Contas logadas antes desta versao nao tinham o e-mail
    // guardado; na proxima abertura ele e buscado uma vez.
    public static String buscarEmail(Context ctx) {
        String atual = accountEmail(ctx);
        if (!atual.isEmpty() || !loggedIn(ctx)) return atual;
        // Login antigo sem escopo openid/email: userinfo da
        // 401 sempre; nao repetir a cada abertura (log 15/12).
        if (prefs(ctx).getBoolean("email_sem_escopo", false))
            return "";
        try {
            String token = accessToken(ctx);
            if (token == null || token.isEmpty()) return "";
            JSONObject me = getJson(
                    "https://openidconnect.googleapis.com/v1/userinfo",
                    token);
            String email = me == null ? ""
                    : me.optString("email", "");
            if (me == null)
                prefs(ctx).edit()
                        .putBoolean("email_sem_escopo", true)
                        .apply();
            if (!email.isEmpty())
                prefs(ctx).edit().putString("email", email).apply();
            return email;
        } catch (Exception e) {
            DiagLog.log("Viewer e-mail da conta: " + e);
            return "";
        }
    }

    private static String redirectUri() {
        String id = CLIENT_ID;
        int dot = id.indexOf('.');
        String core = dot > 0 ? id.substring(0, dot) : id;
        // client iOS: <numero>-<hash>.apps.googleusercontent.com
        String semSufixo = id.replace(".apps.googleusercontent.com", "");
        return "com.googleusercontent.apps." + semSufixo
                + ":/oauth2redirect";
    }

    private static String enc(String s) throws Exception {
        return URLEncoder.encode(s, "UTF-8");
    }

    private static String b64url(byte[] b) {
        return Base64.encodeToString(b,
                Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    // Abre o navegador para o login Google (PKCE).
    public static boolean iniciarLogin(Context ctx) {
        if (!loginConfigurado()) return false;
        try {
            byte[] raw = new byte[32];
            new SecureRandom().nextBytes(raw);
            String verifier = b64url(raw);
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            String challenge = b64url(md.digest(
                    verifier.getBytes(StandardCharsets.US_ASCII)));
            byte[] rawState = new byte[16];
            new SecureRandom().nextBytes(rawState);
            String state = b64url(rawState);
            prefs(ctx).edit()
                    .putString("pkce_verifier", verifier)
                    .putString("oauth_state", state).apply();
            String url = "https://accounts.google.com/o/oauth2/v2/auth"
                    + "?client_id=" + enc(CLIENT_ID)
                    + "&redirect_uri=" + enc(redirectUri())
                    + "&response_type=code"
                    + "&scope=" + enc(SCOPE)
                    + "&code_challenge=" + enc(challenge)
                    + "&code_challenge_method=S256"
                    + "&state=" + enc(state)
                    + "&access_type=offline&prompt=consent";
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            return true;
        } catch (Exception e) {
            DiagLog.log("Viewer login: " + e);
            return false;
        }
    }

    public static boolean ehRetornoLogin(Uri uri) {
        return uri != null && "/oauth2redirect".equals(uri.getPath());
    }

    // Troca o code por tokens. Rodar fora da UI thread.
    public static boolean concluirLogin(Context ctx, Uri uri) {
        try {
            String code = uri.getQueryParameter("code");
            String state = uri.getQueryParameter("state");
            String expected = prefs(ctx).getString("oauth_state", "");
            if (code == null || code.isEmpty()
                    || !expected.equals(state)) return false;
            String body = "code=" + enc(code)
                    + "&client_id=" + enc(CLIENT_ID)
                    + "&redirect_uri=" + enc(redirectUri())
                    + "&grant_type=authorization_code"
                    + "&code_verifier=" + enc(
                            prefs(ctx).getString("pkce_verifier", ""));
            JSONObject tok = postForm("https://oauth2.googleapis.com/token",
                    body);
            if (tok == null) return false;
            SharedPreferences.Editor e = prefs(ctx).edit();
            e.putString("access_token", tok.optString("access_token", ""));
            e.putLong("access_expires_at", System.currentTimeMillis()
                    + tok.optLong("expires_in", 3600) * 1000L);
            String refresh = tok.optString("refresh_token", "");
            if (!refresh.isEmpty()) e.putString("refresh_token", refresh);
            // E-mail guardado pode ser da conta ANTERIOR:
            // buscarEmail() desistia se ja havia um, e o cache
            // (chaveado pelo e-mail) continuava sendo o da
            // outra conta. Limpar antes e comparar depois.
            String emailAntes = accountEmail(ctx);
            e.remove("pkce_verifier").remove("oauth_state")
                    .remove("email_sem_escopo").remove("email")
                    .remove("convite_detectado_pasta")
                    .remove("convite_detectado_conta")
                    .putBoolean("escopo_readonly", true).apply();
            if (loggedIn(ctx)) buscarEmail(ctx);
            String emailAgora = accountEmail(ctx);
            if (!emailAntes.equalsIgnoreCase(emailAgora))
                limparCacheConta(ctx, "conta trocada no login: "
                        + (emailAntes.isEmpty() ? "(nenhuma)"
                                                : emailAntes)
                        + " -> "
                        + (emailAgora.isEmpty() ? "(desconhecida)"
                                                 : emailAgora));
            return loggedIn(ctx);
        } catch (Exception e) {
            DiagLog.log("Viewer concluir login: " + e);
            return false;
        }
    }

    private static String accessToken(Context ctx) throws Exception {
        return accessToken(ctx, false);
    }

    // forcar=true ignora a validade guardada e renova com o
    // refresh_token (resposta 401 da API: token revogado/
    // expirado antes da hora). Sem refresh, devolve o atual.
    private static String accessToken(Context ctx, boolean forcar)
            throws Exception {
        SharedPreferences p = prefs(ctx);
        String token = p.getString("access_token", "");
        long exp = p.getLong("access_expires_at", 0);
        if (!forcar && !token.isEmpty()
                && System.currentTimeMillis() < exp - 60000) return token;
        String refresh = p.getString("refresh_token", "");
        if (refresh.isEmpty()) return token;
        String body = "client_id=" + enc(CLIENT_ID)
                + "&refresh_token=" + enc(refresh)
                + "&grant_type=refresh_token";
        JSONObject tok = postForm("https://oauth2.googleapis.com/token",
                body);
        if (tok == null) return token;
        token = tok.optString("access_token", token);
        p.edit().putString("access_token", token)
                .putLong("access_expires_at", System.currentTimeMillis()
                        + tok.optLong("expires_in", 3600) * 1000L)
                .apply();
        return token;
    }

    // ---------- HTTP ----------
    private static HttpURLConnection open(String url, String token)
            throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url)
                .openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(60000);
        if (token != null && !token.isEmpty())
            c.setRequestProperty("Authorization", "Bearer " + token);
        return c;
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        in.close();
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static JSONObject postForm(String url, String body)
            throws Exception {
        HttpURLConnection c = open(url, null);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type",
                "application/x-www-form-urlencoded");
        OutputStream out = c.getOutputStream();
        out.write(body.getBytes(StandardCharsets.UTF_8));
        out.close();
        int code = c.getResponseCode();
        InputStream in = code >= 200 && code < 300
                ? c.getInputStream() : c.getErrorStream();
        String txt = in == null ? "" : readAll(in);
        if (code < 200 || code >= 300) {
            DiagLog.log("Viewer token HTTP " + code);
            return null;
        }
        return new JSONObject(txt);
    }

    private static JSONObject getJson(String url, String token)
            throws Exception {
        HttpURLConnection c = open(url, token);
        int code = c.getResponseCode();
        if (code < 200 || code >= 300) {
            DiagLog.log("Viewer GET HTTP " + code + " " + url);
            return null;
        }
        return new JSONObject(readAll(c.getInputStream()));
    }

    private static String downloadText(String token, String fileId)
            throws Exception {
        HttpURLConnection c = open(API + "/files/" + enc(fileId)
                + "?alt=media", token);
        int code = c.getResponseCode();
        if (code < 200 || code >= 300) {
            DiagLog.log("Viewer downloadText HTTP " + code);
            return null;
        }
        String txt = readAll(c.getInputStream());
        if (txt.trim().isEmpty()) {
            DiagLog.log("Viewer downloadText vazio (arquivo "
                    + "sendo reescrito?)");
            return null;
        }
        return txt;
    }

    // Pasta NV-CAT (criada pelo app gravador; escopo drive.file do
    // mesmo projeto enxerga, igual ao site).
    // Cache curto da pasta propria (18/12/2026): a busca se
    // repetia a cada sincronizacao. Chave = token, entao
    // trocar de conta nao reaproveita a pasta da outra.
    private static String pastaCacheToken, pastaCacheId;
    private static long pastaCacheEm;
    private static String pastaNvCat(String token) throws Exception {
        long agora = System.currentTimeMillis();
        if (token != null && token.equals(pastaCacheToken)
                && pastaCacheId != null && !pastaCacheId.isEmpty()
                && agora - pastaCacheEm < 600_000)
            return pastaCacheId;
        String q = "name='NV-CAT' and mimeType="
                + "'application/vnd.google-apps.folder' and trashed=false";
        // sharedWithMe NAO e campo de resposta (so termo de
        // busca): pedi-lo derrubava a consulta com HTTP 400
        // (18/12/2026). ownedByMe e o campo certo.
        JSONObject r = getJson(API + "/files?q=" + enc(q)
                + "&fields=files(id,name,ownedByMe)"
                + "&pageSize=10", token);
        if (r == null) return "";
        JSONArray files = r.optJSONArray("files");
        if (files == null) return "";
        // Com drive.readonly a busca enxerga tambem a pasta
        // compartilhada de outra casa: ela NAO e casa propria.
        // Propria = dono sou eu; compartilhada e tratada no
        // passo 3 de lerJsonNome (e registra convite detectado).
        for (int i = 0; i < files.length(); i++) {
            JSONObject f = files.getJSONObject(i);
            if (f.optBoolean("ownedByMe", false)) {
                pastaCacheToken = token;
                pastaCacheId = f.optString("id", "");
                pastaCacheEm = agora;
                return pastaCacheId;
            }
        }
        return "";
    }

    private static String acharArquivo(String token, String pastaId,
                                       String nome) throws Exception {
        String q = "name='" + nome + "' and trashed=false"
                + (pastaId.isEmpty() ? "" : " and '" + pastaId
                        + "' in parents");
        JSONObject r = getJson(API + "/files?q=" + enc(q)
                + "&fields=files(id,name,modifiedTime)&pageSize=10"
                + "&orderBy=modifiedTime desc", token);
        if (r == null) return "";
        JSONArray files = r.optJSONArray("files");
        if (files == null || files.length() == 0) return "";
        return files.getJSONObject(0).optString("id", "");
    }

    // Cache de ID por pasta|nome (21/12/2026, sincronizacao
    // lenta): cada lerJsonNome fazia busca + download; numa
    // sincronizacao sao manifesto + dias + presenca, buscas
    // repetidas na mesma pasta. ID de arquivo reescrito no
    // Drive nao muda; se o download pelo ID cacheado falhar
    // (apagado/recriado), invalida e busca de novo uma vez.
    private static final Map<String, String> ID_CACHE =
            new HashMap<String, String>();

    private static String lerDaPasta(String token, String pastaId,
                                     String nome) throws Exception {
        String chave = pastaId + "|" + nome;
        String id;
        synchronized (ID_CACHE) { id = ID_CACHE.get(chave); }
        if (id != null && !id.isEmpty()) {
            String txt = downloadText(token, id);
            if (txt != null) return txt;
            synchronized (ID_CACHE) { ID_CACHE.remove(chave); }
        }
        id = acharArquivo(token, pastaId, nome);
        if (id.isEmpty()) return null;
        String txt = downloadText(token, id);
        if (txt != null)
            synchronized (ID_CACHE) { ID_CACHE.put(chave, id); }
        return txt;
    }

    private static String lerJsonNome(Context ctx, String nome)
            throws Exception {
        String token = accessToken(ctx);
        if (token == null || token.isEmpty()) return null;
        // 1) Casa propria (pasta criada pelo gravador nesta conta).
        String pasta = pastaNvCat(token);
        if (!pasta.isEmpty()) {
            String txt = lerDaPasta(token, pasta, nome);
            if (txt != null) return txt;
        }
        // 2) Convite: IDs diretos do codigo.
        Convite cv = conviteSalvo(ctx);
        if (cv != null) {
            // ID direto do codigo so existe p/ index/presence;
            // manifesto e indices por dia (v0.56) sao achados
            // pelo nome na pasta do convite/compartilhada.
            String direto = "index.json".equals(nome)
                    ? cv.indexId
                    : "presence.json".equals(nome)
                            ? cv.presenceId : "";
            if (!direto.isEmpty()) {
                String txt = downloadText(token, direto);
                DiagLog.log("Viewer convite " + nome + " direto: "
                        + (txt == null ? "falhou (drive.file pode "
                                + "esconder arquivo de outra conta)"
                                : "ok"));
                if (txt != null) {
                    registrarConviteDetectado(ctx, cv.pastaId);
                    return txt;
                }
            }
            if (!cv.pastaId.isEmpty()) {
                String txt = lerDaPasta(token, cv.pastaId, nome);
                if (txt != null) {
                    registrarConviteDetectado(ctx, cv.pastaId);
                    return txt;
                }
            }
        }
        // 3) Convite sem codigo: procurar pasta compartilhada.
        for (String compartilhada : pastasCompartilhadas(token)) {
            String txt = lerDaPasta(token, compartilhada, nome);
            DiagLog.log("Viewer compartilhada " + nome + ": "
                    + (txt == null ? "falhou" : "ok"));
            if (txt != null) {
                registrarConviteDetectado(ctx, compartilhada);
                return txt;
            }
        }
        return null;
    }


    // ---------- Convite de familia (15/12/2026) ----------
    // O dono convida pelo NV-CAT gravador (permissao reader na
    // pasta NV-CAT + index/presence) e manda um codigo NVCAT1.
    // com os IDs da casa. Aqui: guardar o codigo, procurar a casa
    // compartilhada (sharedWithMe) e tentar ler pelos IDs diretos.
    // Limite conhecido do escopo drive.file: ele so enxerga
    // arquivos criados/abertos pelo app para ESTE usuario; pasta
    // compartilhada por outra conta pode vir invisivel (404/vazio)
    // mesmo com permissao reader. Por isso cada tentativa loga
    // HTTP/quantidade no DiagLog: o teste de campo com duas contas
    // decide se basta isso ou se um dia vale pedir drive.readonly
    // (escopo restrito: verificacao + auditoria CASA do Google).
    public static class Convite {
        public String pastaId = "", indexId = "", presenceId = "";
        public String dono = "", casa = "";
    }

    public static Convite aceitarCodigoConvite(Context ctx, String codigo)
            throws Exception {
        String c = codigo == null ? "" : codigo.trim();
        int pos = c.indexOf("NVCAT1.");
        if (pos < 0) throw new Exception("codigo sem NVCAT1.");
        c = c.substring(pos + 7).split("\\s")[0];
        byte[] raw = Base64.decode(c, Base64.URL_SAFE);
        JSONObject o = new JSONObject(
                new String(raw, StandardCharsets.UTF_8));
        Convite cv = new Convite();
        cv.pastaId = o.optString("pastaId", "");
        cv.indexId = o.optString("indexId", "");
        cv.presenceId = o.optString("presenceId", "");
        cv.dono = o.optString("dono", "");
        cv.casa = o.optString("casa", "");
        if (cv.pastaId.isEmpty() && cv.indexId.isEmpty())
            throw new Exception("codigo sem IDs da casa");
        prefs(ctx).edit()
                .putString("convite_pasta", cv.pastaId)
                .putString("convite_index", cv.indexId)
                .putString("convite_presence", cv.presenceId)
                .putString("convite_dono", cv.dono)
                .putString("convite_casa", cv.casa)
                .apply();
        DiagLog.log("Viewer convite aceito: casa=" + cv.casa
                + " dono=" + cv.dono);
        return cv;
    }

    public static Convite conviteSalvo(Context ctx) {
        Convite cv = new Convite();
        cv.pastaId = prefs(ctx).getString("convite_pasta", "");
        cv.indexId = prefs(ctx).getString("convite_index", "");
        cv.presenceId = prefs(ctx).getString("convite_presence", "");
        cv.dono = prefs(ctx).getString("convite_dono", "");
        cv.casa = prefs(ctx).getString("convite_casa", "");
        return (cv.pastaId.isEmpty() && cv.indexId.isEmpty()) ? null : cv;
    }

    public static void esquecerConvite(Context ctx) {
        prefs(ctx).edit()
                .remove("convite_pasta").remove("convite_index")
                .remove("convite_presence").remove("convite_dono")
                .remove("convite_casa")
                .remove("convite_detectado_pasta")
                .remove("convite_detectado_conta").apply();
    }

    // Convite detectado pelo ACESSO real (15/12/2026): conta
    // convidada le index/presence da pasta compartilhada via
    // API (drive.readonly) mesmo sem codigo colado NESTE
    // aparelho e sem pasta SAF escolhida aqui (tablet: codigo
    // aceito no celular, seletor sem Drive). O estado honesto
    // e "convidado com acesso", nao "falta aceitar".
    private static void registrarConviteDetectado(Context ctx,
                                                  String pastaId) {
        if (pastaId == null || pastaId.isEmpty()) return;
        prefs(ctx).edit()
                .putString("convite_detectado_pasta", pastaId)
                .putString("convite_detectado_conta",
                        accountEmail(ctx)).apply();
    }

    public static boolean conviteDetectado(Context ctx) {
        if (!loggedIn(ctx)) return false;
        String pasta = prefs(ctx)
                .getString("convite_detectado_pasta", "");
        if (pasta.isEmpty()) return false;
        String conta = prefs(ctx)
                .getString("convite_detectado_conta", "");
        String atual = accountEmail(ctx);
        return conta.isEmpty() || atual.isEmpty()
                || conta.equalsIgnoreCase(atual);
    }

    // Pastas NV-CAT compartilhadas com esta conta (convites).
    // Cache curto por token (21/12/2026): a busca sharedWithMe
    // se repetia a cada arquivo da sincronizacao (manifesto,
    // cada dia, presenca). 10 min, igual a pasta propria;
    // trocar de conta troca o token e nao reaproveita.
    private static String compartilhadasCacheToken;
    private static List<String> compartilhadasCache;
    private static long compartilhadasCacheEm;
    private static List<String> pastasCompartilhadas(String token)
            throws Exception {
        long agora = System.currentTimeMillis();
        if (token != null && token.equals(compartilhadasCacheToken)
                && compartilhadasCache != null
                && agora - compartilhadasCacheEm < 600_000)
            return compartilhadasCache;
        List<String> out = new ArrayList<String>();
        String q = "sharedWithMe=true and name='NV-CAT' and mimeType="
                + "'application/vnd.google-apps.folder' and trashed=false";
        JSONObject r = getJson(API + "/files?q=" + enc(q)
                + "&fields=files(id,name,owners(emailAddress),"
                + "sharingUser(emailAddress))&pageSize=20", token);
        JSONArray files = r == null ? null : r.optJSONArray("files");
        DiagLog.log("Viewer sharedWithMe pastas NV-CAT: "
                + (files == null ? "sem resposta" : files.length()));
        if (files != null) for (int i = 0; i < files.length(); i++)
            out.add(files.getJSONObject(i).optString("id", ""));
        if (files != null) {
            compartilhadasCacheToken = token;
            compartilhadasCache = out;
            compartilhadasCacheEm = agora;
        }
        return out;
    }

    // ---------- Leitura do indice/presenca ----------
    // v0.56: indice dividido por dia. Tenta o manifesto
    // index-dias.json (mesmos caminhos casa propria/convite/
    // compartilhada do lerJsonNome); baixa so o dia cujo
    // atualizadoEm/segmentos mudaram vs cache em disco
    // (filesDir/index-dias-cache/<casa>/<dia>.json + .meta).
    // Dia fechado nao rebaixa a cada refresh de 1 min; o dia
    // atual muda a cada minuto e rebaixa inteiro (parecido
    // com o index.json de antes). Sem manifesto (gravador
    // antigo): comportamento anterior identico. Manifesto
    // ilegivel/vazio, todos os dias falhando ou mescla vazia:
    // cai p/ index.json (nunca tela vazia se ele existe);
    // dia que falhou sem cache tambem puxa o index.json como
    // complemento da janela recente.
    public static Indice lerIndice(Context ctx) throws Exception {
        String manTxt = null;
        try { manTxt = lerJsonNome(ctx, "index-dias.json"); }
        catch (Exception e) {
            DiagLog.log("Viewer indexDias: ler manifesto "
                    + "falhou: " + e);
        }
        if (manTxt == null) {
            DiagLog.log("Viewer indexDias: sem manifesto "
                    + "(gravador antigo?); usando index.json.");
            String txt = lerJsonNome(ctx, "index.json");
            if (txt == null) return null;
            return parseIndice(txt);
        }
        try {
            Indice idx = lerIndiceDias(ctx, manTxt);
            if (idx != null && !idx.segmentos.isEmpty())
                return idx;
            DiagLog.log("Viewer indexDias: manifesto sem "
                    + "segmentos aproveitaveis; complementando "
                    + "com index.json.");
            Indice doIndex = null;
            String txt = lerJsonNome(ctx, "index.json");
            if (txt != null) doIndex = parseIndice(txt);
            if (idx == null) return doIndex;
            if (doIndex != null) mesclarIndice(idx, doIndex);
            return idx.segmentos.isEmpty() && doIndex != null
                    ? doIndex : idx;
        } catch (Exception e) {
            DiagLog.log("Viewer indexDias: manifesto ilegivel ("
                    + e + "); usando index.json.");
            String txt = lerJsonNome(ctx, "index.json");
            if (txt == null) return null;
            return parseIndice(txt);
        }
    }

    // Mescla segmentos de outra fonte sem duplicar
    // canal@segundo; canais novos entram. Retorna quantos
    // segmentos novos entraram.
    static int mesclarIndice(Indice destino, Indice fonte) {
        java.util.Set<String> vistos =
                new java.util.HashSet<String>();
        for (Segmento sg : destino.segmentos)
            vistos.add(sg.canal + "@" + (sg.inicioMs / 1000));
        int novos = 0;
        for (Segmento sg : fonte.segmentos)
            if (vistos.add(sg.canal + "@" + (sg.inicioMs / 1000))) {
                destino.segmentos.add(sg);
                novos++;
            }
        java.util.Set<Integer> canaisVistos =
                new java.util.HashSet<Integer>();
        for (Canal c : destino.canais) canaisVistos.add(c.canal);
        for (Canal c : fonte.canais)
            if (canaisVistos.add(c.canal)) destino.canais.add(c);
        if (destino.fuso.isEmpty()) destino.fuso = fonte.fuso;
        Collections.sort(destino.segmentos,
                new Comparator<Segmento>() {
                    @Override public int compare(Segmento a,
                            Segmento b) {
                        return Long.compare(a.inicioMs, b.inicioMs);
                    }
                });
        return novos;
    }

    // Pasta de cache separada por casa/conta: trocar de conta
    // ou de convite nao mistura dias de outra casa com mesmo
    // atualizadoEm/segmentos.
    private static File cacheDiasDir(Context ctx) {
        Convite cv = conviteSalvo(ctx);
        String chave = accountEmail(ctx) + "|"
                + (cv == null ? "" : cv.pastaId + "|" + cv.dono);
        String sub;
        try {
            byte[] h = MessageDigest.getInstance("SHA-1")
                    .digest(chave.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8; i++)
                sb.append(String.format("%02x", h[i]));
            sub = sb.toString();
        } catch (Exception e) { sub = "casa"; }
        return new File(new File(ctx.getFilesDir(),
                "index-dias-cache"), sub);
    }

    private static String lerArquivoTexto(File f) {
        try {
            BufferedReader r = new BufferedReader(
                    new InputStreamReader(
                            new FileInputStream(f),
                            StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[8192];
            int n;
            while ((n = r.read(buf)) > 0) sb.append(buf, 0, n);
            r.close();
            return sb.toString();
        } catch (Exception e) { return null; }
    }

    private static void gravarArquivoTexto(File f, String txt) {
        try {
            File dir = f.getParentFile();
            if (!dir.exists()) dir.mkdirs();
            File tmp = new File(dir, f.getName() + ".tmp");
            OutputStream out = new FileOutputStream(tmp);
            out.write(txt.getBytes(StandardCharsets.UTF_8));
            out.close();
            if (!tmp.renameTo(f)) {
                if (f.exists()) f.delete();
                tmp.renameTo(f);
            }
        } catch (Exception e) {
            DiagLog.log("Viewer indexDias: gravar cache "
                    + f.getName() + " falhou: " + e);
        }
    }

    private static Indice lerIndiceDias(Context ctx, String manTxt)
            throws Exception {
        JSONObject man = new JSONObject(manTxt);
        JSONArray dias = man.optJSONArray("dias");
        if (dias == null || dias.length() == 0) return null;
        Indice idx = new Indice();
        idx.fuso = man.optString("fuso",
                man.optString("timezone", ""));
        JSONArray canais = man.optJSONArray("canais");
        if (canais == null) canais = man.optJSONArray("channels");
        if (canais != null) for (int i = 0; i < canais.length(); i++) {
            JSONObject c = canais.optJSONObject(i);
            if (c == null) continue;
            Canal canal = new Canal();
            canal.canal = c.optInt("canal", c.optInt("channel", 0));
            canal.nome = c.optString("nome",
                    c.optString("name", ""));
            if (canal.canal > 0) idx.canais.add(canal);
        }
        File dir = cacheDiasDir(ctx);
        java.util.Set<String> diasManifesto =
                new java.util.HashSet<String>();
        int hits = 0, misses = 0, falhas = 0, doCacheVelho = 0;
        for (int i = 0; i < dias.length(); i++) {
            JSONObject d = dias.optJSONObject(i);
            if (d == null) continue;
            String dia = d.optString("dia", "");
            if (!dia.matches("\\d{4}-\\d{2}-\\d{2}")) continue;
            String arquivo = d.optString("arquivo",
                    "index-" + dia + ".json");
            if (!arquivo.matches(
                    "index-\\d{4}-\\d{2}-\\d{2}\\.json"))
                arquivo = "index-" + dia + ".json";
            long atualizado = d.optLong("atualizadoEmEpochMs", 0);
            long segmentos = d.optLong("segmentos", -1);
            diasManifesto.add(dia);
            File cacheJson = new File(dir, dia + ".json");
            File cacheMeta = new File(dir, dia + ".meta");
            String metaEsperada = atualizado + "\n" + segmentos
                    + "\n" + arquivo;
            Indice doDia = null;
            String cacheTxt = lerArquivoTexto(cacheJson);
            if (cacheTxt != null
                    && metaEsperada.equals(
                            lerArquivoTexto(cacheMeta))) {
                try {
                    doDia = parseIndice(cacheTxt);
                    hits++;
                } catch (Exception e) {
                    DiagLog.log("Viewer indexDias: cache do dia "
                            + dia + " corrompido (" + e
                            + "); baixando de novo.");
                    doDia = null;
                }
            }
            if (doDia == null) {
                misses++;
                String txt = null;
                try { txt = lerJsonNome(ctx, arquivo); }
                catch (Exception e) {
                    DiagLog.log("Viewer indexDias: baixar "
                            + arquivo + " falhou: " + e);
                }
                if (txt != null) {
                    try {
                        doDia = parseIndice(txt);
                        gravarArquivoTexto(cacheJson, txt);
                        gravarArquivoTexto(cacheMeta, metaEsperada);
                    } catch (Exception e) {
                        DiagLog.log("Viewer indexDias: "
                                + arquivo + " ilegivel: " + e);
                        doDia = null;
                    }
                }
                if (doDia == null && cacheTxt != null) {
                    // Cache velho e melhor que perder o dia;
                    // meta nao atualiza, proximo refresh tenta
                    // baixar de novo.
                    try {
                        doDia = parseIndice(cacheTxt);
                        doCacheVelho++;
                    } catch (Exception ignored) { doDia = null; }
                }
                if (doDia == null) falhas++;
            }
            if (doDia != null) mesclarIndice(idx, doDia);
        }
        // Poda cache de dia que saiu do manifesto (teto
        // apagou o dia inteiro): nao volta p/ timeline e nao
        // acumula arquivo morto no aparelho.
        int podados = 0;
        File[] arquivosCache = dir.listFiles();
        if (arquivosCache != null)
            for (File f : arquivosCache) {
                String nome = f.getName();
                String dia = nome.replace(".json", "")
                        .replace(".meta", "");
                if ((nome.endsWith(".json")
                        || nome.endsWith(".meta"))
                        && dia.matches("\\d{4}-\\d{2}-\\d{2}")
                        && !diasManifesto.contains(dia)) {
                    if (f.delete()) podados++;
                }
            }
        DiagLog.log("Viewer indexDias: manifesto com "
                + diasManifesto.size() + " dia(s), segmentos="
                + idx.segmentos.size() + ", cache hit=" + hits
                + " miss=" + misses + " falha=" + falhas
                + " cacheVelho=" + doCacheVelho
                + " podados=" + podados + ".");
        if (falhas > 0 && !idx.segmentos.isEmpty()) {
            // Dia inacessivel sem cache (ex.: permissao do
            // convidado ainda na fila): janela recente do
            // index.json complementa p/ nao sumir gravacao.
            try {
                String txt = lerJsonNome(ctx, "index.json");
                if (txt != null) {
                    int novos = mesclarIndice(idx,
                            parseIndice(txt));
                    DiagLog.log("Viewer indexDias: complemento "
                            + "index.json: +" + novos
                            + " segmento(s).");
                }
            } catch (Exception e) {
                DiagLog.log("Viewer indexDias: complemento "
                        + "index.json falhou: " + e);
            }
        }
        return idx;
    }

    public static Indice parseIndice(String txt) throws Exception {
        JSONObject o = new JSONObject(txt);
        Indice idx = new Indice();
        idx.fuso = o.optString("fuso", o.optString("timezone", ""));
        JSONArray canais = o.optJSONArray("canais");
        if (canais == null) canais = o.optJSONArray("channels");
        if (canais != null) for (int i = 0; i < canais.length(); i++) {
            JSONObject c = canais.getJSONObject(i);
            Canal canal = new Canal();
            canal.canal = c.optInt("canal", c.optInt("channel", 0));
            canal.nome = c.optString("nome", c.optString("name", ""));
            if (canal.canal > 0) idx.canais.add(canal);
        }
        JSONArray segs = o.optJSONArray("segmentos");
        if (segs == null) segs = o.optJSONArray("segments");
        if (segs != null) for (int i = 0; i < segs.length(); i++) {
            JSONObject s = segs.getJSONObject(i);
            Segmento seg = new Segmento();
            seg.canal = s.optInt("canal", s.optInt("channel", 0));
            seg.inicioMs = s.optLong("inicioEpochMs", 0);
            seg.fimMs = s.optLong("fimEpochMs", 0);
            seg.duracaoMs = s.optLong("duracaoMs",
                    seg.fimMs - seg.inicioMs);
            seg.fileId = s.optString("fileId", "");
            seg.bytes = s.optLong("bytes", 0);
            seg.codec = s.optString("codec", "");
            seg.nome = s.optString("nome", s.optString("name", ""));
            if (seg.canal > 0 && seg.inicioMs > 0
                    && seg.fimMs > seg.inicioMs
                    && !seg.fileId.isEmpty())
                idx.segmentos.add(seg);
        }
        Collections.sort(idx.segmentos, new Comparator<Segmento>() {
            @Override public int compare(Segmento a, Segmento b) {
                return Long.compare(a.inicioMs, b.inicioMs);
            }
        });
        return idx;
    }

    public static Presenca lerPresenca(Context ctx) throws Exception {
        String txt = lerJsonNome(ctx, "presence.json");
        if (txt == null) return null;
        return parsePresenca(txt);
    }

    public static Presenca parsePresenca(String txt) throws Exception {
        JSONObject o = new JSONObject(txt);
        Presenca p = new Presenca();
        p.online = o.optBoolean("online", false);
        p.needsPassword = o.optBoolean("needsPassword", false);
        p.remoteEnabled = o.optBoolean("remoteActivationEnabled", false);
        p.localUrl = o.optString("localUrl", "");
        p.aparelho = o.optString("aparelho", "");
        p.timezone = o.optString("timezone", "");
        p.expiresAtMs = o.optLong("expiresAtEpochMs", 0);
        p.updatedAtMs = o.optLong("updatedAtEpochMs", 0);
        p.liveEnabled = o.optBoolean("liveEnabled", false);
        p.liveOnline = o.optBoolean("liveOnline", false);
        p.liveViewers = o.optInt("liveViewers", 0);
        p.livePort = o.optInt("livePort", 0);
        p.liveIp = o.optString("liveIp", o.optString("ip", ""));
        p.vpnIp = o.optString("vpnIp", "");
        p.vpnPort = o.optInt("vpnPort", 0);
        p.vpnHost = o.optString("vpnHost", "");
        p.appVersion = o.optString("appVersion", "");
        p.gravacoesRemotas = o.optBoolean(
                "gravacoesRemotas", false);
        p.bateriaPct = o.optInt("bateriaPct", -1);
        p.bateriaTomada = o.optBoolean("bateriaTomada", false);
        p.bateriaCarregando = o.optBoolean(
                "bateriaCarregando", false);
        p.bateriaAtualizadaMs = o.optLong(
                "bateriaAtualizadaEpochMs", p.updatedAtMs);
        JSONArray canais = o.optJSONArray("channels");
        if (canais == null) canais = o.optJSONArray("canais");
        if (canais != null) for (int i = 0; i < canais.length(); i++) {
            JSONObject c = canais.getJSONObject(i);
            Canal canal = new Canal();
            canal.canal = c.optInt("canal", c.optInt("channel", 0));
            canal.nome = c.optString("nome", c.optString("name", ""));
            if (canal.canal > 0) p.canais.add(canal);
        }
        return p;
    }

    // Arquivo de cache de um segmento (mesmo nome p/ Drive e
    // SAF: canal+inicio identifica o segmento, o conteudo e
    // imutavel). Compartilhado p/ pre-carregamento e
    // reproducao enxergarem o mesmo arquivo.
    public static File arquivoCache(Context ctx, Segmento seg) {
        // Subpasta por conta: segmento baixado de uma conta
        // nunca e servido logado em outra.
        Convite cv = conviteSalvo(ctx);
        String chave = accountEmail(ctx) + "|"
                + (cv == null ? "" : cv.pastaId + "|" + cv.dono);
        String sub;
        try {
            byte[] h = MessageDigest.getInstance("SHA-1")
                    .digest(chave.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8; i++)
                sb.append(String.format("%02x", h[i]));
            sub = sb.toString();
        } catch (Exception e) { sub = "conta"; }
        return new File(new File(new File(ctx.getCacheDir(),
                "segmentos"), sub),
                "canal" + seg.canal + "_" + seg.inicioMs + ".mp4");
    }

    // Arquivo serve p/ tocar sem baixar/copiar de novo?
    public static boolean arquivoValido(Segmento seg, File f) {
        return f != null && f.isFile() && f.length() > 1024
                && (seg.bytes <= 0 || f.length() == seg.bytes);
    }

    // Poda do cache: mantem os 12 .mp4 mais recentes. Arquivos
    // .part (download/copia em andamento, inclusive do
    // pre-carregamento) nunca sao apagados aqui.
    static void podarCache(File dir, File manter) {
        File[] todos = dir.listFiles();
        if (todos == null) return;
        List<File> mp4 = new ArrayList<File>();
        for (File f : todos)
            if (f.getName().endsWith(".mp4")) mp4.add(f);
        if (mp4.size() <= 12) return;
        Collections.sort(mp4, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return Long.compare(a.lastModified(),
                        b.lastModified());
            }
        });
        for (int i = 0; i < mp4.size() - 12; i++)
            if (!mp4.get(i).equals(manter)) mp4.get(i).delete();
    }

    // Baixa um segmento para o cache (reusa se ja baixado).
    public static File baixarSegmento(Context ctx, Segmento seg)
            throws Exception {
        File out = arquivoCache(ctx, seg);
        File dir = out.getParentFile();
        if (!dir.exists()) dir.mkdirs();
        String nome = out.getName();
        if (arquivoValido(seg, out)) {
            // Toca o mtime: segmento em uso (atual/preload)
            // nao pode ser podado por um download seguinte.
            out.setLastModified(System.currentTimeMillis());
            return out;
        }
        String token = accessToken(ctx);
        HttpURLConnection c = open(API + "/files/" + enc(seg.fileId)
                + "?alt=media", token);
        int code = c.getResponseCode();
        if (code == 401) {
            // Token velho/revogado: renova e tenta uma vez.
            DiagLog.log("Viewer baixar segmento 401, "
                    + "renovando token e tentando de novo");
            c.disconnect();
            token = accessToken(ctx, true);
            c = open(API + "/files/" + enc(seg.fileId)
                    + "?alt=media", token);
            code = c.getResponseCode();
        }
        DiagLog.log("Viewer baixar segmento fileId HTTP " + code
                + " canal=" + seg.canal + " inicio=" + seg.inicioMs);
        if (code < 200 || code >= 300) {
            String dica = code == 401 || code == 403
                    ? "sessao Google expirada/sem permissao: "
                            + "toque em Google conectado e "
                            + "entre de novo"
                    : code == 404
                    ? "segmento ainda nao visivel para esta "
                            + "conta no Drive (provedor atrasado); "
                            + "abra o app Drive ou tente em "
                            + "alguns minutos"
                    : "Drive respondeu HTTP " + code;
            throw new Exception(dica);
        }
        // .part unico por thread: pre-carregamento, reproducao
        // e trecho podem baixar em paralelo sem se pisarem
        // (o dedupe na Activity evita o caso comum).
        File tmp = new File(dir, nome + ".part."
                + Thread.currentThread().getId() + "."
                + System.nanoTime());
        try {
            InputStream in = c.getInputStream();
            OutputStream os = new FileOutputStream(tmp);
            try {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
            } finally {
                os.close();
                in.close();
            }
            if (!tmp.renameTo(out)) {
                if (out.exists()) out.delete();
                if (!tmp.renameTo(out))
                    throw new Exception("nao consegui guardar "
                            + "o segmento no cache");
            }
        } finally {
            if (tmp.exists()) tmp.delete();
        }
        podarCache(dir, out);
        return out;
    }

    // Prototipo ao vivo: tenta gravar pedido-ao-vivo.json no
    // Drive. Com o escopo atual (drive.readonly) o Google
    // RECUSA escrita -- retorna false e o chamador pede direto
    // na rede local (IP do presence.json). Fica pronto p/
    // quando houver escopo de escrita (fase 2/tunel).
    public static boolean pedirAoVivoDrive(Context ctx,
            String viewerId) {
        try {
            String token = accessToken(ctx);
            if (token == null || token.isEmpty()) return false;
            String pasta = pastaNvCat(token);
            if (pasta.isEmpty()) return false;
            JSONObject req = new JSONObject();
            req.put("requestedAtEpochMs",
                    System.currentTimeMillis());
            byte[] raw = new byte[12];
            new SecureRandom().nextBytes(raw);
            req.put("nonce", b64url(raw));
            req.put("viewerId", viewerId == null ? "" : viewerId);
            String id = acharArquivo(token, pasta,
                    "pedido-ao-vivo.json");
            if (id.isEmpty()) {
                JSONObject meta = new JSONObject();
                meta.put("name", "pedido-ao-vivo.json");
                meta.put("mimeType", "application/json");
                JSONArray parents = new JSONArray();
                parents.put(pasta);
                meta.put("parents", parents);
                HttpURLConnection c = open(
                        API + "/files?fields=id", token);
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type",
                        "application/json");
                OutputStream os = c.getOutputStream();
                os.write(meta.toString()
                        .getBytes(StandardCharsets.UTF_8));
                os.close();
                int code = c.getResponseCode();
                DiagLog.log("Ao vivo: criar pedido no Drive HTTP "
                        + code + (code >= 400
                        ? " (esperado com drive.readonly)" : ""));
                if (code < 200 || code >= 300) return false;
                id = new JSONObject(readAll(c.getInputStream()))
                        .optString("id", "");
                if (id.isEmpty()) return false;
            }
            HttpURLConnection c = open(UPLOAD + "/files/"
                    + enc(id) + "?uploadType=media", token);
            try {
                c.setRequestMethod("PATCH");
            } catch (Exception e) {
                c = open(UPLOAD + "/files/" + enc(id)
                        + "?uploadType=media", token);
                c.setRequestMethod("POST");
                c.setRequestProperty("X-HTTP-Method-Override",
                        "PATCH");
            }
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            OutputStream os = c.getOutputStream();
            os.write(req.toString()
                    .getBytes(StandardCharsets.UTF_8));
            os.close();
            int code = c.getResponseCode();
            DiagLog.log("Ao vivo: pedido no Drive HTTP " + code);
            return code >= 200 && code < 300;
        } catch (Exception e) {
            DiagLog.log("Ao vivo: pedido no Drive falhou: "
                    + e.getClass().getSimpleName());
            return false;
        }
    }

    // Pede ativacao do site local (mesmo request-local.json do site).
    public static boolean pedirSiteLocal(Context ctx) throws Exception {
        String token = accessToken(ctx);
        if (token == null || token.isEmpty()) return false;
        String pasta = pastaNvCat(token);
        if (pasta.isEmpty()) return false;
        JSONObject req = new JSONObject();
        req.put("requestedAtEpochMs", System.currentTimeMillis());
        byte[] raw = new byte[12];
        new SecureRandom().nextBytes(raw);
        req.put("nonce", b64url(raw));
        String json = req.toString();
        String id = acharArquivo(token, pasta, "request-local.json");
        if (id.isEmpty()) {
            JSONObject meta = new JSONObject();
            meta.put("name", "request-local.json");
            meta.put("mimeType", "application/json");
            JSONArray parents = new JSONArray();
            parents.put(pasta);
            meta.put("parents", parents);
            HttpURLConnection c = open(API + "/files?fields=id", token);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            OutputStream os = c.getOutputStream();
            os.write(meta.toString().getBytes(StandardCharsets.UTF_8));
            os.close();
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) return false;
            JSONObject created = new JSONObject(
                    readAll(c.getInputStream()));
            id = created.optString("id", "");
            if (id.isEmpty()) return false;
        }
        HttpURLConnection c = open(UPLOAD + "/files/" + enc(id)
                + "?uploadType=media", token);
        try {
            c.setRequestMethod("PATCH");
        } catch (Exception e) {
            c = open(UPLOAD + "/files/" + enc(id)
                    + "?uploadType=media", token);
            c.setRequestMethod("POST");
            c.setRequestProperty("X-HTTP-Method-Override", "PATCH");
        }
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        OutputStream os = c.getOutputStream();
        os.write(json.getBytes(StandardCharsets.UTF_8));
        os.close();
        int code = c.getResponseCode();
        return code >= 200 && code < 300;
    }
}
