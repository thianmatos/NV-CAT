package com.christian.nvcat.viewer;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.DocumentsContract;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Plano B3 do convite de familia (15/12/2026): o escopo
// drive.file esconde do convidado a pasta compartilhada por
// outra conta. Saida sem escopo restrito: o convidado escolhe
// UMA vez, no seletor do Android (ACTION_OPEN_DOCUMENT_TREE),
// a pasta NV-CAT compartilhada no provedor do Google Drive.
// A permissao de leitura da arvore e persistente
// (takePersistableUriPermission) e vale para toda a subarvore:
// cada "Atualizar gravacoes" revarre a arvore, entao segmentos
// novos que o gravador subir aparecem sem reselecionar a pasta
// (sujeito ao provedor do Drive refletir os arquivos novos).
//
// Estrutura no Drive do dono:
//   NV-CAT/index.json, presence.json
//   NV-CAT/canalNN_nome/AAAA-MM-DD/AAAA-MM-DD_HH-mm-ss.mp4
// Lemos index.json (canais/duracoes) e varremos os .mp4; o
// segmento e tocado copiando o stream SAF para o cache (o
// player precisa de arquivo local p/ seek/reparo).
public class ViewerSaf {

    private static final String PREF_TREE = "saf_tree_uri";
    // Caminho de sincronizacao aprendido (21/12/2026, campo:
    // sync de ~19s -- provedor SAF falhava Cello error 11 em
    // manifesto/dias/index, segundos por arquivo, e so depois
    // a API compartilhada entregava tudo). Se a API ja provou
    // que entrega o indice completo nesta pasta, ela vai
    // primeiro e as leituras JSON do SAF sao puladas (a
    // varredura dos .mp4 continua, p/ uriLocal). Se a API
    // falhar, volta pro SAF na mesma sincronizacao e reaprende.
    // Vale 24h por pasta; depois retesta uma vez.
    private static final String PREF_CAMINHO = "sync_caminho";
    private static final String PREF_CAMINHO_EM = "sync_caminho_em";
    private static final String PREF_CAMINHO_TREE =
            "sync_caminho_tree";

    private static void gravarCaminho(Context ctx, Uri tree,
                                      String caminho) {
        prefs(ctx).edit()
                .putString(PREF_CAMINHO, caminho)
                .putLong(PREF_CAMINHO_EM,
                        System.currentTimeMillis())
                .putString(PREF_CAMINHO_TREE, tree.toString())
                .apply();
    }
    private static final Pattern CANAL_PAT =
            Pattern.compile("canal0*(\\d+)");
    private static final int MAX_ENTRADAS = 30000;
    private static final Pattern DIA_PAT = Pattern.compile(
            "^index-(\\d{4}-\\d{2}-\\d{2})\\.json$");
    // Cache estatico dos indices por dia ja parseados
    // (v0.56): chave arvore|nome, vale enquanto o tamanho
    // nao mudar -- refresh de 1 min nao reler/reparseia dia
    // fechado inteiro. Segmentos sao clonados ao mesclar
    // (a Activity muta uriLocal/arquivoLocal do objeto).
    private static final Map<String, Object[]> CACHE_DIAS =
            new HashMap<String, Object[]>(); // -> {tamanho, Indice}

    private static ViewerDrive.Segmento clonar(
            ViewerDrive.Segmento o) {
        ViewerDrive.Segmento c = new ViewerDrive.Segmento();
        c.canal = o.canal;
        c.inicioMs = o.inicioMs;
        c.fimMs = o.fimMs;
        c.duracaoMs = o.duracaoMs;
        c.bytes = o.bytes;
        c.fileId = o.fileId;
        c.codec = o.codec;
        c.nome = o.nome;
        return c;
    }
    private static final int MAX_PROFUNDIDADE = 6;
    static int ultimasEntradas, ultimosArquivos;

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("nvcat_viewer",
                Context.MODE_PRIVATE);
    }

    public static Uri pastaSalva(Context ctx) {
        String s = prefs(ctx).getString(PREF_TREE, "");
        if (s.isEmpty()) return null;
        Uri uri = Uri.parse(s);
        // Permissao ainda vale? (revogada/desinstalou Drive etc.)
        for (UriPermission p : ctx.getContentResolver()
                .getPersistedUriPermissions())
            if (p.getUri().equals(uri) && p.isReadPermission())
                return uri;
        return null;
    }

    public static boolean temPasta(Context ctx) {
        return pastaSalva(ctx) != null;
    }

    public static void guardarPasta(Context ctx, Uri treeUri) {
        ctx.getContentResolver().takePersistableUriPermission(
                treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        prefs(ctx).edit().putString(PREF_TREE, treeUri.toString())
                .apply();
        DiagLog.log("Viewer SAF pasta da familia guardada: "
                + treeUri.getAuthority());
    }

    public static void esquecerPasta(Context ctx) {
        Uri uri = pastaSalva(ctx);
        if (uri != null) {
            try {
                ctx.getContentResolver()
                        .releasePersistableUriPermission(uri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {}
        }
        prefs(ctx).edit().remove(PREF_TREE).apply();
    }

    private static class Entrada {
        String docId, nome, mime;
        long tamanho;
        int canal; // canal herdado da pasta ancestral, 0 = nenhum
    }

    // Varre a arvore inteira (BFS). Retorna entradas de arquivo;
    // pastas so sao seguidas. Erros de uma subpasta nao derrubam
    // a varredura toda.
    // Cache curto da varredura (18/12/2026): trocar de aba
    // nao varre os milhares de arquivos de novo; o refresh
    // de 1 min continua fresco (cache de 45s).
    private static List<Entrada> varreduraCache;
    private static String varreduraCacheTree;
    private static long varreduraCacheEm;
    private static List<Entrada> varrer(Context ctx, Uri tree)
            throws Exception {
        long agora = System.currentTimeMillis();
        if (varreduraCache != null
                && tree.toString().equals(varreduraCacheTree)
                && agora - varreduraCacheEm < 45_000) {
            DiagLog.log("Viewer SAF varredura: cache de "
                    + ((agora - varreduraCacheEm) / 1000)
                    + "s reaproveitado (" + varreduraCache.size()
                    + " arquivos)");
            return varreduraCache;
        }
        List<Entrada> arquivos = new ArrayList<Entrada>();
        String raizId = DocumentsContract.getTreeDocumentId(tree);
        ArrayDeque<Object[]> fila = new ArrayDeque<Object[]>();
        fila.add(new Object[]{raizId, 0, 0});
        String[] cols = new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE};
        int total = 0;
        while (!fila.isEmpty() && total < MAX_ENTRADAS) {
            Object[] atual = fila.poll();
            String paiId = (String) atual[0];
            int profundidade = (Integer) atual[1];
            int canalPai = (Integer) atual[2];
            Uri filhos = DocumentsContract
                    .buildChildDocumentsUriUsingTree(tree, paiId);
            Cursor c = null;
            try {
                // API 26+: query com Bundle chama
                // queryChildDocuments(queryArgs) do provedor,
                // caminho novo que tende a buscar fresco em
                // vez de servir listagem cacheada (Drive).
                if (Build.VERSION.SDK_INT >= 26)
                    c = ctx.getContentResolver().query(filhos,
                            cols, new Bundle(), null);
                else
                    c = ctx.getContentResolver()
                            .query(filhos, cols, null, null, null);
                if (c == null) continue;
                while (c.moveToNext() && total < MAX_ENTRADAS) {
                    total++;
                    Entrada e = new Entrada();
                    e.docId = c.getString(0);
                    e.nome = c.getString(1) == null
                            ? "" : c.getString(1);
                    e.mime = c.getString(2) == null
                            ? "" : c.getString(2);
                    e.tamanho = c.isNull(3) ? 0 : c.getLong(3);
                    e.canal = canalPai;
                    // Provedor do Drive pode expor pasta com
                    // mime vnd.google-apps.folder em vez de
                    // MIME_TYPE_DIR: sem isto a varredura parava
                    // na raiz (index/presence sim, .mp4 nao) --
                    // sintoma de campo 15/12 05:35.
                    boolean pasta = DocumentsContract.Document
                            .MIME_TYPE_DIR.equals(e.mime)
                            || e.mime.contains("folder");
                    if (pasta) {
                        Matcher m = CANAL_PAT.matcher(e.nome);
                        int canal = m.find()
                                ? Integer.parseInt(m.group(1))
                                : canalPai;
                        if (profundidade < MAX_PROFUNDIDADE)
                            fila.add(new Object[]{e.docId,
                                    profundidade + 1, canal});
                    } else {
                        arquivos.add(e);
                    }
                }
            } catch (Exception ex) {
                DiagLog.log("Viewer SAF varredura parcial: " + ex);
            } finally {
                if (c != null) c.close();
            }
        }
        ultimasEntradas = total;
        ultimosArquivos = arquivos.size();
        DiagLog.log("Viewer SAF varredura: " + total
                + " entradas, " + arquivos.size() + " arquivos");
        varreduraCache = arquivos;
        varreduraCacheTree = tree.toString();
        varreduraCacheEm = System.currentTimeMillis();
        return arquivos;
    }

    private static Uri docUri(Uri tree, String docId) {
        return DocumentsContract.buildDocumentUriUsingTree(tree, docId);
    }

    private static String lerTexto(Context ctx, Uri uri)
            throws Exception {
        InputStream in = ctx.getContentResolver()
                .openInputStream(uri);
        if (in == null) return null;
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        in.close();
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    public static class Resultado {
        public ViewerDrive.Indice indice;
        public ViewerDrive.Presenca presenca;
        public boolean achouIndex;
        public int entradas, arquivos, mp4, indexSegmentos;
        public int mesclados;
        public long maisRecenteMs, mp4MaisRecenteMs,
                indexMaisRecenteMs;
    }

    // Le a casa da familia pela pasta escolhida. Null se nao ha
    // pasta guardada; indice vazio se a pasta nao tem gravacoes.
    public static Resultado lerCasa(Context ctx) throws Exception {
        long tInicio = System.currentTimeMillis();
        Uri tree = pastaSalva(ctx);
        if (tree == null) return null;
        // Cutuca o provedor antes de varrer: alguns
        // provedores (Drive) so refrescam a listagem
        // quando notificados / ao sincronizar.
        try {
            // NOTIFY_SYNC_TO_NETWORK pede ao provedor (Drive)
            // sincronizar com a rede em vez de servir cache:
            // sintoma 15/12 06:16, index+listagem parados nas
            // 05:03 com uploads ok (mesclados=0, tudo velho).
            int flags = Build.VERSION.SDK_INT >= 24
                    ? android.content.ContentResolver
                            .NOTIFY_SYNC_TO_NETWORK : 0;
            ctx.getContentResolver().notifyChange(tree, null, flags);
            ctx.getContentResolver().notifyChange(
                    DocumentsContract
                            .buildChildDocumentsUriUsingTree(tree,
                                    DocumentsContract
                                            .getTreeDocumentId(tree)),
                    null, flags);
        } catch (Exception ignored) {}
        List<Entrada> arquivos = varrer(ctx, tree);
        long tVarredura = System.currentTimeMillis();
        // API primeiro quando ela ja provou nesta pasta, ou
        // quando o convite ja foi detectado pela API (prova
        // de campo de que a pasta compartilhada le pela API).
        // Convidado so-SAF (sem login/sem acesso API) mantem
        // o caminho SAF primeiro, sem espera nova.
        String caminho = prefs(ctx).getString(PREF_CAMINHO, "");
        long caminhoEm = prefs(ctx).getLong(PREF_CAMINHO_EM, 0);
        boolean caminhoFresco = tree.toString().equals(
                prefs(ctx).getString(PREF_CAMINHO_TREE, ""))
                && tVarredura - caminhoEm < 86_400_000L;
        boolean apiPrimeiro = ViewerDrive.loggedIn(ctx)
                && ((caminhoFresco && "api".equals(caminho))
                        || (!caminhoFresco
                                && ViewerDrive.conviteDetectado(ctx)));
        ViewerDrive.Indice viaApi = null;
        boolean pularSafJson = false;
        long apiMs = -1;
        if (apiPrimeiro) {
            long tApi = System.currentTimeMillis();
            try {
                viaApi = ViewerDrive.lerIndice(ctx);
            } catch (Exception ex) {
                DiagLog.log("Viewer SAF index via API "
                        + "(primeiro): " + ex);
            }
            apiMs = System.currentTimeMillis() - tApi;
            if (viaApi != null && !viaApi.segmentos.isEmpty()) {
                pularSafJson = true;
                gravarCaminho(ctx, tree, "api");
                DiagLog.log("Viewer sync: API primeiro entregou "
                        + viaApi.segmentos.size() + " segmento(s) em "
                        + apiMs + "ms; pulando JSON do SAF.");
            } else {
                viaApi = null;
                gravarCaminho(ctx, tree, "saf");
                DiagLog.log("Viewer sync: API primeiro nao "
                        + "entregou (" + apiMs + "ms); voltando "
                        + "pro SAF nesta sincronizacao.");
            }
        }
        boolean safJsonFalhou = false;
        long tInicioSafJson = System.currentTimeMillis();
        Resultado r = new Resultado();
        r.indice = new ViewerDrive.Indice();

        Entrada indexE = null, presenceE = null, manifestoE = null;
        Map<String, Entrada> diasE =
                new java.util.TreeMap<String, Entrada>();
        for (Entrada e : arquivos) {
            if ("index.json".equals(e.nome) && indexE == null)
                indexE = e;
            if ("presence.json".equals(e.nome) && presenceE == null)
                presenceE = e;
            if ("index-dias.json".equals(e.nome)
                    && manifestoE == null)
                manifestoE = e;
            Matcher dm = DIA_PAT.matcher(e.nome);
            if (dm.matches() && !diasE.containsKey(dm.group(1)))
                diasE.put(dm.group(1), e);
        }
        // Manifesto presente e legivel = lista autoritativa
        // de dias (dia esvaziado pelo teto sai dele, mesmo se
        // o provedor ainda servir o arquivo velho). Sem
        // manifesto: mescla os index-AAAA-MM-DD.json achados.
        // Index.json e API continuam complementando depois.
        java.util.Set<String> diasManifesto = null;
        ViewerDrive.Indice doManifesto = null;
        if (!pularSafJson && manifestoE != null) {
            try {
                String txt = lerTexto(ctx,
                        docUri(tree, manifestoE.docId));
                if (txt != null) {
                    org.json.JSONObject man =
                            new org.json.JSONObject(txt);
                    org.json.JSONArray dias =
                            man.optJSONArray("dias");
                    if (dias != null) {
                        diasManifesto =
                                new java.util.HashSet<String>();
                        for (int i = 0; i < dias.length(); i++) {
                            org.json.JSONObject d =
                                    dias.optJSONObject(i);
                            if (d == null) continue;
                            String dia = d.optString("dia", "");
                            if (dia.matches(
                                    "\\d{4}-\\d{2}-\\d{2}"))
                                diasManifesto.add(dia);
                        }
                        doManifesto = new ViewerDrive.Indice();
                        doManifesto.fuso = man.optString("fuso",
                                man.optString("timezone", ""));
                        org.json.JSONArray canais =
                                man.optJSONArray("canais");
                        if (canais != null)
                            for (int i = 0; i < canais.length();
                                    i++) {
                                org.json.JSONObject c =
                                        canais.optJSONObject(i);
                                if (c == null) continue;
                                ViewerDrive.Canal canal =
                                        new ViewerDrive.Canal();
                                canal.canal = c.optInt("canal",
                                        c.optInt("channel", 0));
                                canal.nome = c.optString("nome",
                                        c.optString("name", ""));
                                if (canal.canal > 0)
                                    doManifesto.canais.add(canal);
                            }
                    }
                }
            } catch (Exception ex) {
                safJsonFalhou = true;
                DiagLog.log("Viewer indexDias: SAF manifesto "
                        + "ilegivel: " + ex);
                diasManifesto = null;
            }
        }
        // Parseia os dias (cache estatico por nome+tamanho).
        ViewerDrive.Indice dosDias = new ViewerDrive.Indice();
        int diasHit = 0, diasMiss = 0, diasFalha = 0;
        if (!pularSafJson) synchronized (CACHE_DIAS) {
            for (Map.Entry<String, Entrada> en
                    : diasE.entrySet()) {
                if (diasManifesto != null
                        && !diasManifesto.contains(en.getKey()))
                    continue;
                Entrada e = en.getValue();
                String chave = tree.toString() + "|" + e.nome;
                Object[] cache = CACHE_DIAS.get(chave);
                ViewerDrive.Indice doDia = null;
                if (cache != null
                        && ((Long) cache[0]).longValue()
                                == e.tamanho
                        && e.tamanho > 0) {
                    doDia = (ViewerDrive.Indice) cache[1];
                    diasHit++;
                } else {
                    diasMiss++;
                    try {
                        String txt = lerTexto(ctx,
                                docUri(tree, e.docId));
                        if (txt != null) {
                            doDia = ViewerDrive.parseIndice(txt);
                            CACHE_DIAS.put(chave, new Object[]{
                                    Long.valueOf(e.tamanho),
                                    doDia});
                        }
                    } catch (Exception ex) {
                        diasFalha++;
                        DiagLog.log("Viewer indexDias: SAF "
                                + e.nome + ": " + ex);
                    }
                }
                if (doDia != null) {
                    if (dosDias.fuso.isEmpty())
                        dosDias.fuso = doDia.fuso;
                    for (ViewerDrive.Segmento sg
                            : doDia.segmentos)
                        dosDias.segmentos.add(clonar(sg));
                    for (ViewerDrive.Canal c : doDia.canais) {
                        boolean existe = false;
                        for (ViewerDrive.Canal x : dosDias.canais)
                            if (x.canal == c.canal) existe = true;
                        if (!existe) {
                            ViewerDrive.Canal nc =
                                    new ViewerDrive.Canal();
                            nc.canal = c.canal;
                            nc.nome = c.nome;
                            dosDias.canais.add(nc);
                        }
                    }
                }
            }
        }
        if (diasFalha > 0) safJsonFalhou = true;
        if (!pularSafJson && (!diasE.isEmpty() || manifestoE != null))
            DiagLog.log("Viewer indexDias: SAF dias na pasta="
                    + diasE.size() + " manifesto="
                    + (diasManifesto == null ? "ausente"
                            : String.valueOf(diasManifesto.size()))
                    + " segmentosDias=" + dosDias.segmentos.size()
                    + " cache hit=" + diasHit + " miss=" + diasMiss
                    + " falha=" + diasFalha + ".");
        ViewerDrive.Indice doIndex = null;
        if (!pularSafJson && indexE != null) {
            try {
                String txt = lerTexto(ctx, docUri(tree, indexE.docId));
                if (txt != null) {
                    doIndex = ViewerDrive.parseIndice(txt);
                    r.achouIndex = true;
                }
            } catch (Exception ex) {
                safJsonFalhou = true;
                DiagLog.log("Viewer SAF index.json: " + ex);
            }
        }
        long tSafJson = System.currentTimeMillis();
        if (presenceE != null) {
            try {
                String txt = lerTexto(ctx,
                        docUri(tree, presenceE.docId));
                if (txt != null)
                    r.presenca = ViewerDrive.parsePresenca(txt);
            } catch (Exception ex) {
                DiagLog.log("Viewer SAF presence.json: " + ex);
            }
        }
        if (doIndex != null) {
            r.indice.fuso = doIndex.fuso;
            r.indice.canais.addAll(doIndex.canais);
        }
        if (r.indice.canais.isEmpty() && doManifesto != null)
            r.indice.canais.addAll(doManifesto.canais);
        if (r.indice.canais.isEmpty())
            r.indice.canais.addAll(dosDias.canais);
        if (r.indice.fuso.isEmpty() && doManifesto != null)
            r.indice.fuso = doManifesto.fuso;
        if (r.indice.fuso.isEmpty()) r.indice.fuso = dosDias.fuso;
        if (viaApi != null) {
            if (r.indice.canais.isEmpty())
                r.indice.canais.addAll(viaApi.canais);
            if (r.indice.fuso.isEmpty()) r.indice.fuso = viaApi.fuso;
        }
        // Duracoes reais do index, casadas por canal+inicio.
        Map<String, ViewerDrive.Segmento> porChave =
                new HashMap<String, ViewerDrive.Segmento>();
        if (doIndex != null)
            for (ViewerDrive.Segmento s : doIndex.segmentos)
                porChave.put(s.canal + "@" + (s.inicioMs / 1000), s);
        for (ViewerDrive.Segmento s : dosDias.segmentos)
            if (!porChave.containsKey(
                    s.canal + "@" + (s.inicioMs / 1000)))
                porChave.put(s.canal + "@" + (s.inicioMs / 1000), s);
        if (viaApi != null)
            for (ViewerDrive.Segmento s : viaApi.segmentos)
                if (!porChave.containsKey(
                        s.canal + "@" + (s.inicioMs / 1000)))
                    porChave.put(s.canal + "@"
                            + (s.inicioMs / 1000), s);

        SimpleDateFormat fmt = new SimpleDateFormat(
                "yyyy-MM-dd_HH-mm-ss", Locale.US);
        Pattern tsPat = Pattern.compile(
                "(\\d{4}-\\d{2}-\\d{2})[_ ](\\d{2})[-:](\\d{2})[-:](\\d{2})");
        int mp4 = 0;
        for (Entrada e : arquivos) {
            if (!e.nome.toLowerCase(Locale.US).endsWith(".mp4"))
                continue;
            mp4++;
            Matcher tm = tsPat.matcher(e.nome);
            if (!tm.find()) continue;
            long inicio;
            try {
                inicio = fmt.parse(tm.group(1) + "_" + tm.group(2)
                        + "-" + tm.group(3) + "-" + tm.group(4))
                        .getTime();
            } catch (Exception ex) {
                continue;
            }
            ViewerDrive.Segmento s = new ViewerDrive.Segmento();
            s.canal = e.canal > 0 ? e.canal : 1;
            s.inicioMs = inicio;
            s.duracaoMs = 60000;
            s.fimMs = inicio + 60000;
            s.bytes = e.tamanho;
            s.nome = e.nome;
            s.uriLocal = docUri(tree, e.docId);
            ViewerDrive.Segmento ref = porChave.get(
                    s.canal + "@" + (inicio / 1000));
            if (ref != null) {
                s.fimMs = ref.fimMs;
                s.duracaoMs = ref.duracaoMs;
                s.codec = ref.codec;
                if (s.bytes <= 0) s.bytes = ref.bytes;
                if (s.fileId == null || s.fileId.isEmpty())
                    s.fileId = ref.fileId;
            }
            r.indice.segmentos.add(s);
        }
        r.entradas = ultimasEntradas;
        r.arquivos = ultimosArquivos;
        r.mp4 = mp4;
        r.indexSegmentos = doIndex == null ? 0
                : doIndex.segmentos.size();
        // Mescla segmentos do index que a varredura ainda
        // nao enxerga: o provedor do Drive pode servir a
        // listagem de filhos cacheada (sintoma 15/12 06:06:
        // timeline parada nas 05:03 com uploads ok e
        // index com 1999 segmentos). O index.json tende a
        // refletir antes; segmentos mesclados entram na
        // timeline e, ao tocar, procuramos o .mp4 de novo
        // na arvore (procurarSegmento) antes do fileId.
        java.util.Set<String> vistos =
                new java.util.HashSet<String>();
        for (ViewerDrive.Segmento sg : r.indice.segmentos) {
            vistos.add(sg.canal + "@" + (sg.inicioMs / 1000));
            if (sg.inicioMs > r.mp4MaisRecenteMs)
                r.mp4MaisRecenteMs = sg.inicioMs;
        }
        if (doIndex != null) {
            for (ViewerDrive.Segmento sg : doIndex.segmentos) {
                if (sg.inicioMs > r.indexMaisRecenteMs)
                    r.indexMaisRecenteMs = sg.inicioMs;
                if (vistos.add(sg.canal + "@"
                        + (sg.inicioMs / 1000))) {
                    r.indice.segmentos.add(sg);
                    r.mesclados++;
                }
            }
        }
        // Indices por dia: historico alem da janela recente
        // do index.json (dedupe canal@segundo ja feito acima
        // p/ mp4 da varredura e index.json).
        int novosDias = 0;
        for (ViewerDrive.Segmento sg : dosDias.segmentos) {
            if (sg.inicioMs > r.indexMaisRecenteMs)
                r.indexMaisRecenteMs = sg.inicioMs;
            if (vistos.add(sg.canal + "@" + (sg.inicioMs / 1000))) {
                r.indice.segmentos.add(sg);
                r.mesclados++;
                novosDias++;
            }
        }
        if (novosDias > 0)
            DiagLog.log("Viewer indexDias: SAF +" + novosDias
                    + " segmento(s) dos indices por dia.");
        // Segunda fonte do indice: API do Drive (codigo do
        // convite / casa propria). Se o provedor SAF estiver
        // com cache velho inteiro (index.json incluido), a
        // API pode trazer o index fresco e a timeline anda;
        // tocar no segmento revarre a arvore antes do fileId.
        try {
            if (viaApi == null) {
                long tApi = System.currentTimeMillis();
                viaApi = ViewerDrive.lerIndice(ctx);
                apiMs = System.currentTimeMillis() - tApi;
            }
            if (viaApi != null) {
                int novos = 0; long apiRecente = 0;
                for (ViewerDrive.Segmento sg : viaApi.segmentos) {
                    if (sg.inicioMs > apiRecente)
                        apiRecente = sg.inicioMs;
                    if (vistos.add(sg.canal + "@"
                            + (sg.inicioMs / 1000))) {
                        r.indice.segmentos.add(sg);
                        r.mesclados++; novos++;
                    }
                }
                if (r.indice.canais.isEmpty())
                    r.indice.canais.addAll(viaApi.canais);
                DiagLog.log("Viewer SAF index via API: segmentos="
                        + viaApi.segmentos.size() + " novos=" + novos
                        + " maisRecente=" + apiRecente);
            } else {
                DiagLog.log("Viewer SAF index via API: sem "
                        + "resposta (drive.file/login)");
            }
        } catch (Exception ex) {
            DiagLog.log("Viewer SAF index via API: " + ex);
        }
        for (ViewerDrive.Segmento sg : r.indice.segmentos)
            if (sg.inicioMs > r.maisRecenteMs)
                r.maisRecenteMs = sg.inicioMs;
        Collections.sort(r.indice.segmentos,
                new Comparator<ViewerDrive.Segmento>() {
                    @Override public int compare(
                            ViewerDrive.Segmento a,
                            ViewerDrive.Segmento b) {
                        return Long.compare(a.inicioMs, b.inicioMs);
                    }
                });
        // Aprende o caminho p/ proxima sincronizacao: SAF
        // JSON falhou e API entregou = API primeiro; SAF
        // inteiro ok = SAF primeiro (retesta em 24h).
        if (!pularSafJson && ViewerDrive.loggedIn(ctx)) {
            if (safJsonFalhou && viaApi != null
                    && !viaApi.segmentos.isEmpty())
                gravarCaminho(ctx, tree, "api");
            else if (!safJsonFalhou)
                gravarCaminho(ctx, tree, "saf");
        }
        DiagLog.log("Viewer sync tempos: varredura="
                + (tVarredura - tInicio) + "ms safJson="
                + (pularSafJson ? "pulado"
                        : (tSafJson - tInicioSafJson) + "ms")
                + " api=" + apiMs + "ms total="
                + (System.currentTimeMillis() - tInicio) + "ms.");
        DiagLog.log("Viewer SAF casa: index=" + r.achouIndex
                + " indexSegmentos=" + r.indexSegmentos
                + " entradas=" + r.entradas + " arquivos="
                + r.arquivos + " mp4=" + r.mp4
                + " segmentos=" + r.indice.segmentos.size()
                + " mescladosIndex=" + r.mesclados
                + " mp4MaisRecente=" + r.mp4MaisRecenteMs
                + " indexMaisRecente=" + r.indexMaisRecenteMs
                + " canais=" + r.indice.canais.size());
        return r;
    }

    // Revarre a arvore procurando o .mp4 de um segmento
    // vindo so do index (provedor atrasado). Retorna a
    // URI SAF se agora ele aparece; null se ainda nao.
    public static Uri procurarSegmento(Context ctx,
            ViewerDrive.Segmento seg) throws Exception {
        Uri tree = pastaSalva(ctx);
        if (tree == null) return null;
        try {
            ctx.getContentResolver().notifyChange(tree, null);
        } catch (Exception ignored) {}
        SimpleDateFormat fmt = new SimpleDateFormat(
                "yyyy-MM-dd_HH-mm-ss", Locale.US);
        Pattern tsPat = Pattern.compile(
                "(\\d{4}-\\d{2}-\\d{2})[_ ](\\d{2})[-:](\\d{2})[-:](\\d{2})");
        for (Entrada e : varrer(ctx, tree)) {
            if (!e.nome.toLowerCase(Locale.US).endsWith(".mp4"))
                continue;
            Matcher tm = tsPat.matcher(e.nome);
            if (!tm.find()) continue;
            long inicio;
            try {
                inicio = fmt.parse(tm.group(1) + "_" + tm.group(2)
                        + "-" + tm.group(3) + "-" + tm.group(4))
                        .getTime();
            } catch (Exception ex) { continue; }
            int canal = e.canal > 0 ? e.canal : 1;
            if (canal == seg.canal
                    && inicio / 1000 == seg.inicioMs / 1000) {
                DiagLog.log("Viewer SAF segmento achado na "
                        + "revarredura: " + e.nome);
                return docUri(tree, e.docId);
            }
        }
        DiagLog.log("Viewer SAF segmento ainda invisivel "
                + "no provedor canal=" + seg.canal
                + " inicio=" + seg.inicioMs);
        return null;
    }

    // Copia o segmento SAF para o cache (reusa se ja copiado;
    // mesmo arquivo/nome do download Drive, ver arquivoCache).
    public static File copiarSegmento(Context ctx,
                                      ViewerDrive.Segmento seg)
            throws Exception {
        File out = ViewerDrive.arquivoCache(ctx, seg);
        File dir = out.getParentFile();
        if (!dir.exists()) dir.mkdirs();
        String nome = out.getName();
        if (ViewerDrive.arquivoValido(seg, out)) {
            // Toca o mtime: segmento em uso (atual/preload)
            // nao pode ser podado por uma copia seguinte.
            out.setLastModified(System.currentTimeMillis());
            return out;
        }
        InputStream in = ctx.getContentResolver()
                .openInputStream(seg.uriLocal);
        if (in == null)
            throw new Exception("nao consegui abrir o segmento "
                    + "na pasta da familia");
        // .part unico por thread: pre-carregamento, reproducao
        // e trecho podem copiar em paralelo sem se pisarem
        // (o dedupe na Activity evita o caso comum).
        File tmp = new File(dir, nome + ".part."
                + Thread.currentThread().getId() + "."
                + System.nanoTime());
        try {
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
        ViewerDrive.podarCache(dir, out);
        return out;
    }
}
