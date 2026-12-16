package com.christian.nvcat;

import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.media.MediaScannerConnection;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Locale;

// Pasta publica e facil de achar (v0.22): Download/Gravações NV-CAT via
// MediaStore (Android 10+). O Android esconde a pasta do app
// (Android/data/com.christian.nvcat/files) no gerenciador de
// arquivos; aqui o Christian abre Arquivos > Download > Gravações NV-CAT e
// ve canal/dia/segmentos com o mesmo protocolo da v0.21, sem
// permissao extra. A gravacao nasce numa area temporaria do app
// (.part) e so e publicada aqui ao fechar integra; a copia e
// conferida por tamanho antes de apagar a temporaria.
public class PublicStorage {
    // Nome pedido pelo Christian (v0.24): facil de reconhecer no
    // gerenciador. Acento/espaco no RELATIVE_PATH do MediaStore sao
    // aceitos (UTF-8); a consulta usa argumentos, sem montar SQL.
    public static final String ROOT_REL = "Download/Gravações NV-CAT";
    public static final String ROOT_PATH = "/storage/emulated/0/Download/Gravações NV-CAT";
    public static final String HUMAN_PATH = "Armazenamento interno > Download > Gravações NV-CAT";
    // Pasta publica antiga (v0.22/v0.23): continua sendo lida,
    // reproduzida, apagada junto e migrada sem perda.
    public static final String OLD_ROOT_REL = "Download/NV-CAT";
    public static final String OLD_ROOT_PATH = "/storage/emulated/0/Download/NV-CAT";

    public static boolean supported() {
        return Build.VERSION.SDK_INT >= 29;
    }

    // v0.32: os videos invadiram a galeria. Duas defesas juntas:
    // (1) arquivo .nomedia em todos os niveis da arvore (raiz,
    // canal, dia, segmentos/fotos/exportacoes/logs) para o
    // scanner de midia nunca indexar a pasta; (2) publicar
    // .mp4/.jpg na colecao Downloads com MIME generico
    // (application/octet-stream), porque inserir direto no
    // MediaStore com video/mp4 cria linha visivel na colecao de
    // videos/galeria mesmo dentro de pasta com .nomedia. O
    // arquivo mantem o nome/extensao, continua visivel no app
    // Arquivos e o app acha tudo por nome/caminho na colecao
    // Downloads; compartilhar define o tipo video/mp4 no intent.
    public static String safeMime(String name, String mime) {
        String n = name == null ? "" : name.toLowerCase(Locale.US);
        if (n.endsWith(".mp4") || n.endsWith(".jpg") || n.endsWith(".jpeg")
                || n.endsWith(".png"))
            return "application/octet-stream";
        return mime;
    }

    // v0.84: .nomedia pode existir no disco criado por OUTRO pacote
    // (oficial x teste): o MediaStore nao mostra a linha pra este
    // app e o insert morre com "Failed to build unique file".
    // Existir no disco = sucesso. Cache por processo: nunca tenta
    // de novo na mesma abertura (sem loop de erro no log).
    private static final java.util.Map<String, Boolean> noMediaDone =
            java.util.Collections.synchronizedMap(
                    new java.util.HashMap<String, Boolean>());

    public static boolean existsOnDisk(String relDir, String name) {
        try {
            return new File("/storage/emulated/0/" + relDir + "/" + name)
                    .exists();
        } catch (Exception e) { return false; }
    }

    public static boolean ensureNoMedia(Context ctx, String relDir) {
        if (!supported() || ctx == null || relDir == null) return false;
        String d = relDir.endsWith("/")
                ? relDir.substring(0, relDir.length() - 1) : relDir;
        Boolean cached = noMediaDone.get(d);
        if (cached != null) return cached.booleanValue();
        boolean ok = existsOnDisk(d, ".nomedia")
                || find(ctx, d, ".nomedia") != null
                || publishBytes(ctx, new byte[0], d, ".nomedia",
                        "application/octet-stream") != null
                || existsOnDisk(d, ".nomedia");
        // Marca mesmo em falha: uma tentativa por pasta por abertura.
        noMediaDone.put(d, Boolean.valueOf(ok));
        return ok;
    }

    // v0.84: teste de escrita real na pasta publica com arquivo
    // temporario de nome unico, apagado em seguida. Nao depende do
    // LEIA-ME/.nomedia ja existirem (colisao de nome unico do
    // MediaStore nao e falta de permissao).
    public static boolean probeWritablePublic(Context ctx) {
        if (!supported() || ctx == null) return false;
        String name = ".nvcat-probe-" + System.currentTimeMillis() + ".txt";
        Entry e = publishBytes(ctx, new byte[]{1}, ROOT_REL, name,
                "text/plain");
        if (e == null) {
            DiagLog.log("Armazenamento: teste de escrita na pasta "
                    + "publica falhou (" + name + ").");
            return false;
        }
        delete(ctx, e);
        DiagLog.log("Armazenamento: teste de escrita na pasta publica OK.");
        return true;
    }

    // .nomedia no diretorio e em todos os pais ate a raiz NV-CAT.
    public static void ensureNoMediaChain(Context ctx, String relDir) {
        if (!supported() || ctx == null || relDir == null) return;
        String d = relDir.endsWith("/")
                ? relDir.substring(0, relDir.length() - 1) : relDir;
        while (d != null && (d.equals(ROOT_REL) || d.equals(OLD_ROOT_REL)
                || d.startsWith(ROOT_REL + "/")
                || d.startsWith(OLD_ROOT_REL + "/"))) {
            ensureNoMedia(ctx, d);
            int slash = d.lastIndexOf('/');
            if (slash < 0) break;
            String parent = d.substring(0, slash);
            if (parent.equals("Download")) break;
            d = parent;
        }
    }

    // Limpeza dos ja publicados (v0.32): .nomedia em todas as
    // pastas existentes (nova e antiga) + troca do MIME das
    // linhas .mp4/.jpg ja indexadas para generico, o que as tira
    // da colecao de videos/imagens da galeria SEM apagar arquivo
    // nem a linha da colecao Downloads (o app continua achando,
    // tocando e apagando normalmente). Roda em thread de fundo.
    private static final java.util.concurrent.atomic.AtomicBoolean
            hideFromGalleryRan =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    public static void hideFromGallery(Context ctx) {
        if (!supported() || ctx == null) return;
        // v0.84: uma vez por abertura do app, sem repetir em loop.
        if (!hideFromGalleryRan.compareAndSet(false, true)) return;
        try {
            Set<String> dirs = new HashSet<String>();
            dirs.add(ROOT_REL);
            dirs.add(OLD_ROOT_REL);
            List<Entry> all = queryAll(ctx);
            for (Entry e : all) {
                String rel = e.relPath.endsWith("/")
                        ? e.relPath.substring(0, e.relPath.length() - 1)
                        : e.relPath;
                // diretorio do arquivo e todos os pais
                String d = rel;
                while (d != null && d.length() > "Download".length()) {
                    dirs.add(d);
                    int slash = d.lastIndexOf('/');
                    if (slash < 0) break;
                    d = d.substring(0, slash);
                }
            }
            int nomedia = 0;
            for (String d : dirs) if (ensureNoMedia(ctx, d)) nomedia++;
            int fixed = 0, failed = 0;
            for (Entry e : all) {
                String n = e.name.toLowerCase(Locale.US);
                if (!(n.endsWith(".mp4") || n.endsWith(".jpg")
                        || n.endsWith(".jpeg") || n.endsWith(".png")))
                    continue;
                try {
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.Downloads.MIME_TYPE,
                            "application/octet-stream");
                    if (ctx.getContentResolver().update(e.uri, v, null, null) > 0)
                        fixed++;
                    else failed++;
                } catch (Exception ex) { failed++; }
            }
            DiagLog.log("Galeria: .nomedia em " + nomedia + "/" + dirs.size()
                    + " pastas; " + fixed + " arquivos tirados do indice "
                    + "da galeria (MIME generico, arquivos intactos)"
                    + (failed > 0 ? "; " + failed + " nao atualizados" : "")
                    + ". Pasta continua visivel no Arquivos.");
        } catch (Exception e) {
            DiagLog.log("Galeria: erro ao ocultar da galeria: " + e);
        }
    }

    // v1.18: copia publica do registro .txt, p/ anexar manualmente
    // no Arquivos se algum app de compartilhamento engolir o anexo.
    public static String salvarRegistro(Context ctx, String nome,
                                        byte[] conteudo) {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.Downloads.DISPLAY_NAME, nome);
                v.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
                v.put(MediaStore.Downloads.RELATIVE_PATH,
                        ROOT_REL + "/logs");
                Uri uri = ctx.getContentResolver().insert(
                        MediaStore.Downloads.getContentUri(
                                MediaStore.VOLUME_EXTERNAL_PRIMARY), v);
                if (uri != null) {
                    java.io.OutputStream os = ctx.getContentResolver()
                            .openOutputStream(uri);
                    if (os != null) {
                        os.write(conteudo); os.close();
                        return HUMAN_PATH + "/logs/" + nome;
                    }
                }
            }
            File dir = new File(ROOT_PATH, "logs");
            if (!dir.exists()) dir.mkdirs();
            File f = new File(dir, nome);
            java.io.FileOutputStream fos = new java.io.FileOutputStream(f);
            fos.write(conteudo); fos.close();
            return HUMAN_PATH + "/logs/" + nome;
        } catch (Exception e) {
            return "";
        }
    }

    public static class Entry {
        public Uri uri;
        public String name = "";
        public String relPath = ""; // ex.: Download/Gravações NV-CAT/canal01.../segmentos/
        public long size = 0;
        public long modifiedMs = 0;
        public File file() {
            String rel = relPath.endsWith("/") ? relPath : relPath + "/";
            return new File("/storage/emulated/0/" + rel + name);
        }
        public String displayPath() { return file().getAbsolutePath(); }
    }

    // Pasta relativa publica correspondente a um arquivo gravado na
    // area do app, preservando canal/dia/segmentos|fotos. Legado
    // MeuAndroidCam/canal1_... vira Download/Gravações NV-CAT/canal1_... .
    public static String relativeDirFor(File staged) {
        String path = staged.getAbsolutePath().replace('\\', '/');
        int i = path.lastIndexOf("/NV-CAT/");
        if (i >= 0) {
            String tail = path.substring(i + "/NV-CAT/".length());
            int slash = tail.lastIndexOf('/');
            return ROOT_REL + (slash > 0 ? "/" + tail.substring(0, slash) : "");
        }
        i = path.lastIndexOf("/MeuAndroidCam/");
        if (i >= 0) {
            String tail = path.substring(i + "/MeuAndroidCam/".length());
            int slash = tail.lastIndexOf('/');
            return ROOT_REL + (slash > 0 ? "/" + tail.substring(0, slash) : "");
        }
        return ROOT_REL + "/exportacoes";
    }

    private static Uri collection() {
        return MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
    }

    public static List<Entry> queryAll(Context ctx) {
        List<Entry> out = new ArrayList<Entry>();
        if (!supported() || ctx == null) return out;
        Cursor c = null;
        try {
            String[] proj = new String[]{
                    MediaStore.Downloads._ID,
                    MediaStore.Downloads.DISPLAY_NAME,
                    MediaStore.Downloads.RELATIVE_PATH,
                    MediaStore.Downloads.SIZE,
                    MediaStore.Downloads.DATE_MODIFIED};
            c = ctx.getContentResolver().query(collection(), proj,
                    MediaStore.Downloads.RELATIVE_PATH + " LIKE ? OR "
                            + MediaStore.Downloads.RELATIVE_PATH + " = ? OR "
                            + MediaStore.Downloads.RELATIVE_PATH + " LIKE ? OR "
                            + MediaStore.Downloads.RELATIVE_PATH + " = ?",
                    new String[]{ROOT_REL + "/%", ROOT_REL + "/",
                            OLD_ROOT_REL + "/%", OLD_ROOT_REL + "/"},
                    MediaStore.Downloads.DATE_MODIFIED + " DESC");
            if (c == null) return out;
            while (c.moveToNext()) {
                Entry e = new Entry();
                e.uri = ContentUris.withAppendedId(collection(), c.getLong(0));
                e.name = c.isNull(1) ? "" : c.getString(1);
                e.relPath = c.isNull(2) ? "" : c.getString(2);
                e.size = c.isNull(3) ? 0 : c.getLong(3);
                e.modifiedMs = (c.isNull(4) ? 0 : c.getLong(4)) * 1000L;
                if (!e.name.isEmpty()) out.add(e);
            }
        } catch (Exception e) {
            DiagLog.log("Pasta publica: erro ao listar Download/Gravações NV-CAT: " + e);
        } finally {
            if (c != null) c.close();
        }
        return out;
    }

    public static List<Entry> querySegments(Context ctx) {
        List<Entry> out = new ArrayList<Entry>();
        for (Entry e : queryAll(ctx)) {
            if (e.name.toLowerCase(Locale.US).endsWith(".mp4") && e.size >= 1024)
                out.add(e);
        }
        return out;
    }

    public static Entry find(Context ctx, String relDir, String name) {
        String want = relDir.endsWith("/") ? relDir : relDir + "/";
        for (Entry e : queryAll(ctx)) {
            String rel = e.relPath.endsWith("/") ? e.relPath : e.relPath + "/";
            if (rel.equals(want) && e.name.equals(name)) return e;
        }
        return null;
    }

    public static Entry findByPath(Context ctx, String absolutePath) {
        if (absolutePath == null
                || !(absolutePath.startsWith(ROOT_PATH + "/")
                        || absolutePath.startsWith(OLD_ROOT_PATH + "/")))
            return null;
        for (Entry e : queryAll(ctx))
            if (e.displayPath().equals(absolutePath)) return e;
        return null;
    }

    // Publica uma copia verificada. Retorna a entrada publica ou
    // null; nunca apaga a origem (quem chama decide apos conferir).
    public static Entry publish(Context ctx, File src, String relDir, String mime) {
        if (!supported() || ctx == null || src == null || !src.isFile()) return null;
        ensureNoMediaChain(ctx, relDir);
        mime = safeMime(src.getName(), mime);
        try {
            Entry existing = find(ctx, relDir, src.getName());
            if (existing != null && existing.size == src.length()) return existing;
            if (existing != null) {
                // Mesmo nome/tamanho diferente: substitui a copia
                // publica; a origem continua intacta se algo falhar.
                try { ctx.getContentResolver().delete(existing.uri, null, null); }
                catch (Exception ignored) {}
            }
            ContentValues v = new ContentValues();
            v.put(MediaStore.Downloads.DISPLAY_NAME, src.getName());
            v.put(MediaStore.Downloads.MIME_TYPE, mime);
            v.put(MediaStore.Downloads.RELATIVE_PATH, relDir);
            v.put(MediaStore.Downloads.IS_PENDING, 1);
            Uri uri = ctx.getContentResolver().insert(collection(), v);
            if (uri == null) return null;
            InputStream in = new FileInputStream(src);
            OutputStream out = ctx.getContentResolver().openOutputStream(uri, "w");
            if (out == null) { in.close(); return null; }
            byte[] buf = new byte[65536];
            int n;
            long copied = 0;
            while ((n = in.read(buf)) > 0) { out.write(buf, 0, n); copied += n; }
            out.flush();
            out.close();
            in.close();
            ContentValues done = new ContentValues();
            done.put(MediaStore.Downloads.IS_PENDING, 0);
            ctx.getContentResolver().update(uri, done, null, null);
            if (copied != src.length()) {
                DiagLog.log("Pasta publica: copia incompleta de " + src.getName()
                        + " (" + copied + "/" + src.length() + " bytes)");
                return null;
            }
            Entry e = find(ctx, relDir, src.getName());
            if (e == null || e.size != src.length()) {
                DiagLog.log("Pasta publica: nao confirmei " + src.getName()
                        + " em " + relDir);
                return null;
            }
            return e;
        } catch (Exception e) {
            DiagLog.log("Pasta publica: erro ao publicar " + src.getName() + ": " + e);
            return null;
        }
    }

    public static Entry publishBytes(Context ctx, byte[] data, String relDir,
                                     String name, String mime) {
        if (!supported() || ctx == null) return null;
        mime = safeMime(name, mime);
        try {
            Entry existing = find(ctx, relDir, name);
            if (existing != null && existing.size == data.length) return existing;
            if (existing != null) {
                try { ctx.getContentResolver().delete(existing.uri, null, null); }
                catch (Exception ignored) {}
            }
            ContentValues v = new ContentValues();
            v.put(MediaStore.Downloads.DISPLAY_NAME, name);
            v.put(MediaStore.Downloads.MIME_TYPE, mime);
            v.put(MediaStore.Downloads.RELATIVE_PATH, relDir);
            v.put(MediaStore.Downloads.IS_PENDING, 1);
            Uri uri = ctx.getContentResolver().insert(collection(), v);
            if (uri == null) return null;
            OutputStream out = ctx.getContentResolver().openOutputStream(uri, "w");
            if (out == null) return null;
            out.write(data);
            out.flush();
            out.close();
            ContentValues done = new ContentValues();
            done.put(MediaStore.Downloads.IS_PENDING, 0);
            ctx.getContentResolver().update(uri, done, null, null);
            return find(ctx, relDir, name);
        } catch (Exception e) {
            // v0.84: arquivo ja existe no disco (criado por outro
            // pacote/versao) e o MediaStore recusa nome duplicado:
            // para marcadores/LEIA-ME isso e sucesso, nao erro, e
            // nao pode repetir em loop nem reprovar o armazenamento.
            if (existsOnDisk(relDir, name)
                    && (".nomedia".equals(name)
                            || "LEIA-ME.txt".equals(name))) {
                Entry e2 = new Entry();
                e2.name = name;
                e2.relPath = relDir + "/";
                e2.size = new File("/storage/emulated/0/" + relDir
                        + "/" + name).length();
                return e2;
            }
            DiagLog.log("Pasta publica: erro ao gravar " + name + ": " + e);
            return null;
        }
    }

    // Copia uma entrada da pasta publica antiga para a nova,
    // preservando canal/dia/segmentos|fotos. Original mantido.
    public static boolean copyOldEntryToNew(Context ctx, Entry old) {
        if (!supported() || ctx == null || old == null) return false;
        String rel = old.relPath.endsWith("/") ? old.relPath
                : old.relPath + "/";
        if (!rel.startsWith(OLD_ROOT_REL + "/")) return false;
        String newRel = ROOT_REL + rel.substring(OLD_ROOT_REL.length());
        newRel = newRel.endsWith("/") ? newRel.substring(0, newRel.length() - 1)
                : newRel;
        Entry existing = find(ctx, newRel, old.name);
        if (existing != null && existing.size == old.size) return true;
        try {
            ensureNoMediaChain(ctx, newRel);
            String mime = safeMime(old.name, "video/mp4");
            ContentValues v = new ContentValues();
            v.put(MediaStore.Downloads.DISPLAY_NAME, old.name);
            v.put(MediaStore.Downloads.MIME_TYPE, mime);
            v.put(MediaStore.Downloads.RELATIVE_PATH, newRel);
            v.put(MediaStore.Downloads.IS_PENDING, 1);
            Uri uri = ctx.getContentResolver().insert(collection(), v);
            if (uri == null) return false;
            InputStream in = ctx.getContentResolver().openInputStream(old.uri);
            OutputStream out = ctx.getContentResolver().openOutputStream(uri, "w");
            if (in == null || out == null) return false;
            byte[] buf = new byte[65536];
            int n; long copied = 0;
            while ((n = in.read(buf)) > 0) { out.write(buf, 0, n); copied += n; }
            out.flush(); out.close(); in.close();
            ContentValues done = new ContentValues();
            done.put(MediaStore.Downloads.IS_PENDING, 0);
            ctx.getContentResolver().update(uri, done, null, null);
            Entry e = find(ctx, newRel, old.name);
            return copied == old.size && e != null && e.size == old.size;
        } catch (Exception e) {
            DiagLog.log("Pasta publica: erro ao migrar " + old.displayPath()
                    + ": " + e);
            return false;
        }
    }

    // Cria a arvore exata em Download/Gravações NV-CAT ja no inicio
    // da gravacao (v0.25). MediaStore nao cria pasta vazia: cada
    // folha ganha um LEIA-ME.txt pequeno, entao o Christian ve
    // canal/dia/segmentos|fotos|exportacoes e logs no Arquivos
    // antes mesmo do primeiro segmento fechar.
    public static String ensureTree(Context ctx, int channel, String name,
                                    String mac) {
        if (!supported() || ctx == null) return "pasta publica nao suportada";
        String chan = StorageProtocol.channelDirName(channel, name, mac);
        String day = StorageProtocol.dayName(System.currentTimeMillis());
        String[] dirs = new String[]{
                ROOT_REL,
                ROOT_REL + "/" + chan,
                ROOT_REL + "/" + chan + "/" + day,
                ROOT_REL + "/" + chan + "/" + day + "/segmentos",
                ROOT_REL + "/" + chan + "/" + day + "/fotos",
                ROOT_REL + "/" + chan + "/" + day + "/exportacoes",
                ROOT_REL + "/" + chan + "/logs"};
        int okCount = 0;
        StringBuilder fail = new StringBuilder();
        for (String d : dirs) {
            boolean ok;
            if (d.equals(ROOT_REL)) {
                ok = ensureReadme(ctx);
            } else {
                try {
                    ok = publishBytes(ctx,
                            ("NV-CAT\nPasta criada pelo app para as gravacoes "
                                    + "desta camera.\n").getBytes("UTF-8"),
                            d, "LEIA-ME.txt", "text/plain") != null;
                } catch (Exception e) { ok = false; }
            }
            // .nomedia em cada nivel: fora da galeria (v0.32)
            ensureNoMedia(ctx, d);
            if (ok) okCount++;
            else fail.append(" ").append(d);
        }
        String result = ROOT_PATH + "/" + chan + "/" + day
                + "/segmentos (pastas criadas " + okCount + "/" + dirs.length
                + (fail.length() == 0 ? ")" : "; falhou:" + fail + ")");
        DiagLog.log("Pastas publicas: " + result);
        return result;
    }

    public static boolean ensureReadme(Context ctx) {
        try {
            return publishBytes(ctx, StorageProtocol.PROTOCOL_TEXT.getBytes("UTF-8"),
                    ROOT_REL, "LEIA-ME.txt", "text/plain") != null;
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean delete(Context ctx, Entry e) {
        if (ctx == null || e == null || e.uri == null) return false;
        try {
            return ctx.getContentResolver().delete(e.uri, null, null) > 0;
        } catch (Exception ex) {
            return false;
        }
    }

    public static boolean deleteByPath(Context ctx, String absolutePath) {
        Entry e = findByPath(ctx, absolutePath);
        return e != null && delete(ctx, e);
    }

    // ---------- Galeria NV-CAT (v0.58-teste) ----------
    // Fotos tiradas ao vivo e trechos exportados ("gravacao da
    // gravacao") ganham pastas proprias, unicas para todas as
    // cameras, VISIVEIS na galeria do aparelho: Pictures/NV-CAT
    // (fotos) e Movies/NV-CAT (trechos), publicadas nas colecoes
    // de imagens/videos do MediaStore com MIME real e SEM
    // .nomedia -- o contrario dos segmentos, que continuam
    // escondidos em Download/Gravações NV-CAT. A Galeria NV-CAT
    // dentro do app lista so estas pastas (+ fotos/exportacoes
    // antigas das pastas por canal, para nada sumir).
    public static final String GALLERY_PHOTOS_REL = "Pictures/NV-CAT";
    public static final String GALLERY_CLIPS_REL = "Movies/NV-CAT";
    public static final String GALLERY_PHOTOS_HUMAN =
            "Imagens > NV-CAT (galeria do aparelho)";
    public static final String GALLERY_CLIPS_HUMAN =
            "Filmes > NV-CAT (galeria do aparelho)";

    public static class GalleryItem {
        public Uri uri;
        public String name = "";
        public boolean video = false;
        public boolean legacy = false; // pasta antiga por canal
        public long size = 0;
        public long modifiedMs = 0;
        public String filePath = ""; // so no caminho antigo (SDK<29)
    }

    private static Uri galleryCollection(boolean video) {
        return video
                ? MediaStore.Video.Media.getContentUri(
                        MediaStore.VOLUME_EXTERNAL_PRIMARY)
                : MediaStore.Images.Media.getContentUri(
                        MediaStore.VOLUME_EXTERNAL_PRIMARY);
    }

    // Publica foto/trecho na pasta da galeria. Retorna o item ou
    // null; nunca apaga a origem (quem chama decide).
    public static GalleryItem publishToGallery(Context ctx, File src,
                                               boolean video) {
        if (ctx == null || src == null || !src.isFile()) return null;
        String rel = video ? GALLERY_CLIPS_REL : GALLERY_PHOTOS_REL;
        String mime = video ? "video/mp4" : "image/jpeg";
        if (!supported()) return publishToGalleryLegacy(ctx, src, video);
        try {
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, src.getName());
            v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, rel);
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = ctx.getContentResolver().insert(
                    galleryCollection(video), v);
            if (uri == null) return null;
            InputStream in = new FileInputStream(src);
            OutputStream out = ctx.getContentResolver()
                    .openOutputStream(uri, "w");
            if (out == null) { in.close(); return null; }
            byte[] buf = new byte[65536];
            int n;
            long copied = 0;
            while ((n = in.read(buf)) > 0) { out.write(buf, 0, n); copied += n; }
            out.flush();
            out.close();
            in.close();
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            ctx.getContentResolver().update(uri, done, null, null);
            if (copied != src.length()) {
                DiagLog.log("Galeria NV-CAT: copia incompleta de "
                        + src.getName() + " (" + copied + "/"
                        + src.length() + " bytes)");
                try { ctx.getContentResolver().delete(uri, null, null); }
                catch (Exception ignored) {}
                return null;
            }
            GalleryItem item = queryGalleryItem(ctx, uri, video);
            if (item == null) {
                item = new GalleryItem();
                item.uri = uri;
                item.name = src.getName();
                item.video = video;
                item.size = src.length();
                item.modifiedMs = System.currentTimeMillis();
            }
            DiagLog.log("Galeria NV-CAT: " + item.name + " publicado em "
                    + rel + " (" + item.size + " bytes, visivel na "
                    + "galeria do aparelho).");
            return item;
        } catch (Exception e) {
            DiagLog.log("Galeria NV-CAT: erro ao publicar "
                    + src.getName() + ": " + e);
            return null;
        }
    }

    // Android 6-9: copia para a pasta publica de imagens/filmes e
    // pede varredura de midia (aparece na galeria do aparelho).
    private static GalleryItem publishToGalleryLegacy(Context ctx, File src,
                                                      boolean video) {
        try {
            File dir = new File(Environment.getExternalStoragePublicDirectory(
                    video ? Environment.DIRECTORY_MOVIES
                            : Environment.DIRECTORY_PICTURES), "NV-CAT");
            if (!dir.exists()) dir.mkdirs();
            File dst = new File(dir, src.getName());
            int suffix = 1;
            while (dst.exists() && dst.length() != src.length()) {
                String n = src.getName();
                int dot = n.lastIndexOf('.');
                dst = new File(dir, n.substring(0, dot) + " (" + suffix++
                        + ")" + n.substring(dot));
            }
            if (!dst.exists()) {
                InputStream in = new FileInputStream(src);
                OutputStream out = new FileOutputStream(dst);
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                out.flush();
                out.close();
                in.close();
            }
            MediaScannerConnection.scanFile(ctx,
                    new String[]{dst.getAbsolutePath()},
                    new String[]{video ? "video/mp4" : "image/jpeg"}, null);
            GalleryItem item = new GalleryItem();
            item.uri = Uri.fromFile(dst);
            item.name = dst.getName();
            item.video = video;
            item.size = dst.length();
            item.modifiedMs = dst.lastModified();
            item.filePath = dst.getAbsolutePath();
            return item;
        } catch (Exception e) {
            DiagLog.log("Galeria NV-CAT (legado): erro ao publicar "
                    + src.getName() + ": " + e);
            return null;
        }
    }

    private static GalleryItem queryGalleryItem(Context ctx, Uri uri,
                                                boolean video) {
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(uri, new String[]{
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.DATE_MODIFIED},
                    null, null, null);
            if (c == null || !c.moveToFirst()) return null;
            GalleryItem item = new GalleryItem();
            item.uri = uri;
            item.name = c.isNull(0) ? "" : c.getString(0);
            item.video = video;
            item.size = c.isNull(1) ? 0 : c.getLong(1);
            item.modifiedMs = (c.isNull(2) ? 0 : c.getLong(2)) * 1000L;
            return item;
        } catch (Exception e) {
            return null;
        } finally {
            if (c != null) c.close();
        }
    }

    // Tudo que a Galeria NV-CAT mostra: fotos de Pictures/NV-CAT,
    // trechos de Movies/NV-CAT e, para nao sumir nada antigo, as
    // fotos/exportacoes das pastas por canal (escondidas da
    // galeria do aparelho). Mais recentes primeiro. Sem permissao
    // extra: o MediaStore devolve a midia do proprio app.
    public static List<GalleryItem> queryGallery(Context ctx) {
        List<GalleryItem> out = new ArrayList<GalleryItem>();
        if (ctx == null) return out;
        if (supported()) {
            queryGalleryDir(ctx, false, out);
            queryGalleryDir(ctx, true, out);
        } else {
            listGalleryDirLegacy(false, out);
            listGalleryDirLegacy(true, out);
        }
        java.util.Set<String> seen = new HashSet<String>();
        for (GalleryItem item : out)
            seen.add(item.name + "|" + item.size + "|" + item.video);
        for (Entry e : queryAll(ctx)) {
            String rel = e.relPath.endsWith("/") ? e.relPath
                    : e.relPath + "/";
            String n = e.name.toLowerCase(Locale.US);
            boolean photo = rel.contains("/fotos/")
                    && (n.endsWith(".jpg") || n.endsWith(".jpeg")
                            || n.endsWith(".png"));
            boolean clip = rel.contains("/exportacoes/")
                    && n.endsWith(".mp4") && e.size >= 1024;
            if (!photo && !clip) continue;
            if (!seen.add(e.name + "|" + e.size + "|" + clip)) continue;
            GalleryItem item = new GalleryItem();
            item.uri = e.uri;
            item.name = e.name;
            item.video = clip;
            item.legacy = true;
            item.size = e.size;
            item.modifiedMs = e.modifiedMs;
            out.add(item);
        }
        Collections.sort(out, new Comparator<GalleryItem>() {
            @Override public int compare(GalleryItem a, GalleryItem b) {
                return Long.compare(b.modifiedMs, a.modifiedMs);
            }
        });
        return out;
    }

    private static void queryGalleryDir(Context ctx, boolean video,
                                        List<GalleryItem> out) {
        String rel = video ? GALLERY_CLIPS_REL : GALLERY_PHOTOS_REL;
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(galleryCollection(video),
                    new String[]{MediaStore.MediaColumns._ID,
                            MediaStore.MediaColumns.DISPLAY_NAME,
                            MediaStore.MediaColumns.SIZE,
                            MediaStore.MediaColumns.DATE_MODIFIED},
                    MediaStore.MediaColumns.RELATIVE_PATH + " = ? OR "
                            + MediaStore.MediaColumns.RELATIVE_PATH + " = ?",
                    new String[]{rel + "/", rel},
                    MediaStore.MediaColumns.DATE_MODIFIED + " DESC");
            if (c == null) return;
            while (c.moveToNext()) {
                GalleryItem item = new GalleryItem();
                item.uri = ContentUris.withAppendedId(
                        galleryCollection(video), c.getLong(0));
                item.name = c.isNull(1) ? "" : c.getString(1);
                item.video = video;
                item.size = c.isNull(2) ? 0 : c.getLong(2);
                item.modifiedMs = (c.isNull(3) ? 0 : c.getLong(3)) * 1000L;
                if (!item.name.isEmpty()) out.add(item);
            }
        } catch (Exception e) {
            DiagLog.log("Galeria NV-CAT: erro ao listar " + rel + ": " + e);
        } finally {
            if (c != null) c.close();
        }
    }

    private static void listGalleryDirLegacy(boolean video,
                                             List<GalleryItem> out) {
        try {
            File dir = new File(Environment.getExternalStoragePublicDirectory(
                    video ? Environment.DIRECTORY_MOVIES
                            : Environment.DIRECTORY_PICTURES), "NV-CAT");
            File[] kids = dir.listFiles();
            if (kids == null) return;
            for (File f : kids) {
                if (!f.isFile()) continue;
                GalleryItem item = new GalleryItem();
                item.uri = Uri.fromFile(f);
                item.name = f.getName();
                item.video = video;
                item.size = f.length();
                item.modifiedMs = f.lastModified();
                item.filePath = f.getAbsolutePath();
                out.add(item);
            }
        } catch (Exception ignored) {}
    }

    public static boolean deleteGalleryItem(Context ctx, GalleryItem item) {
        if (ctx == null || item == null) return false;
        try {
            if (item.filePath != null && !item.filePath.isEmpty())
                return new File(item.filePath).delete();
            return item.uri != null
                    && ctx.getContentResolver().delete(item.uri, null, null) > 0;
        } catch (Exception e) {
            return false;
        }
    }

    // Retencao na pasta publica (16/12/2026): manter pelo menos
    // 5 GB livres no aparelho apagando as copias mais antigas de
    // todos os canais (data da gravacao, nao modifiedMs) ate
    // liberar, + teto ~10 GB por canal. Mesmas protecoes da poda
    // do gravador: nunca o mais novo do canal, recente (<10 min),
    // foto/exportacao/log, nem copia na fila do Drive / que ainda
    // nao subiu quando o Drive esta ativo fora do modo publico
    // (no modo publico o fechamento nao enfileira; sobrescrita
    // NVR normal). Serializada contra overshoot entre canais.
    private static final Object PRUNE_LOCK = new Object();
    private static long pruneUltimoAvisoMs = 0;

    public static void pruneChannel(Context ctx, int channel) {
        synchronized (PRUNE_LOCK) {
            try {
                android.os.StatFs stat =
                        new android.os.StatFs(ROOT_PATH);
                long free = stat.getAvailableBytes();
                long reserva = StorageProtocol.reservaLivreBytes(
                        stat.getTotalBytes());
                List<Entry> segs = new ArrayList<Entry>();
                long totalCanal = 0;
                for (Entry e : querySegments(ctx)) {
                    String path = e.displayPath().replace('\\', '/');
                    if (path.contains("/exportacoes/")
                            || path.contains("/fotos/")
                            || path.contains("/logs/")) continue;
                    int ch = StorageProtocol.channelOf(e.file());
                    if (ch < 0) continue;
                    segs.add(e);
                    if (ch == channel) totalCanal += e.size;
                }
                long maxCanal = 10L * 1024 * 1024 * 1024;
                if (segs.size() <= 1
                        || (free >= reserva && totalCanal <= maxCanal))
                    return;
                Collections.sort(segs, new Comparator<Entry>() {
                    @Override public int compare(Entry a, Entry b) {
                        int c = Long.compare(
                                StorageProtocol.segmentStartMs(
                                        a.file(), a.modifiedMs),
                                StorageProtocol.segmentStartMs(
                                        b.file(), b.modifiedMs));
                        return c != 0 ? c : a.displayPath()
                                .compareTo(b.displayPath());
                    }
                });
                Set<String> maisNovos = new HashSet<String>();
                for (int i = segs.size() - 1; i >= 0; i--) {
                    Entry e = segs.get(i);
                    if (maisNovos.add("ch"
                            + StorageProtocol.channelOf(e.file())))
                        maisNovos.add(e.displayPath());
                }
                DriveStorage.RetencaoLocal ret =
                        DriveStorage.retencaoLocal(ctx);
                boolean exigirDrive = ctx == null
                        || !NvrService.publicMode(ctx);
                long agora = System.currentTimeMillis();
                int apagados = 0, protegidos = 0, falhas = 0;
                long liberado = 0;
                String primeiro = "", ultimo = "";
                for (Entry e : segs) {
                    if (free >= reserva && totalCanal <= maxCanal)
                        break;
                    int ch = StorageProtocol.channelOf(e.file());
                    if (free >= reserva && ch != channel) continue;
                    long start = StorageProtocol.segmentStartMs(
                            e.file(), e.modifiedMs);
                    if (maisNovos.contains(e.displayPath())
                            || agora - start
                                    < StorageProtocol.RECENTE_PROTEGIDO_MS
                            || !ret.podeApagar(ch, start, exigirDrive)) {
                        protegidos++;
                        continue;
                    }
                    if (!delete(ctx, e)) { falhas++; continue; }
                    apagados++;
                    liberado += e.size;
                    free += e.size;
                    if (ch == channel) totalCanal -= e.size;
                    if (primeiro.isEmpty()) primeiro = e.name;
                    ultimo = e.name;
                }
                if (apagados > 0) {
                    DiagLog.log("Pasta publica: retencao apagou "
                            + apagados + " copia(s) antiga(s) ("
                            + primeiro + " .. " + ultimo
                            + "), liberados "
                            + NvrService.formatBytes(liberado)
                            + "; livre agora ~"
                            + NvrService.formatBytes(free)
                            + " (reserva "
                            + NvrService.formatBytes(reserva) + ")"
                            + (protegidos > 0
                                    ? "; " + protegidos
                                            + " protegido(s) pulado(s)"
                                    : "")
                            + (falhas > 0
                                    ? "; " + falhas + " falha(s)"
                                    : "") + ".");
                } else if (free < reserva
                        && agora - pruneUltimoAvisoMs
                                > 30 * 60 * 1000) {
                    pruneUltimoAvisoMs = agora;
                    DiagLog.log("Pasta publica: livre "
                            + NvrService.formatBytes(free)
                            + " abaixo da reserva "
                            + NvrService.formatBytes(reserva)
                            + ", mas nada apagavel (" + protegidos
                            + " protegido(s): nao subiu pro Drive, "
                            + "na fila ou recente).");
                }
            } catch (Exception ignored) {}
        }
    }
}
