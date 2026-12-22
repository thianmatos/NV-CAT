package com.christian.nvcat.viewer;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;

// Aviso de fim de atualizacao (22/12/2026, pedido do Christian):
// "Atualizacao concluida" quando a versao nova entra,
// "Atualizacao mal sucedida" quando o download ou a instalacao
// falham, ou o usuario cancela. O instalador dentro do app nao
// mostra a tela Concluir/Abrir do instalador manual; sem isto o
// app so fechava e a pessoa ficava sem saber se deu certo.
//
// O processo pode morrer e ser substituido durante a instalacao,
// entao nada aqui depende de memoria: o estado fica nas
// SharedPreferences e tres caminhos conferem o resultado, sempre
// uma vez so (quem avisa limpa as marcas com commit):
//  1. UpdateInstallReceiver recebe STATUS_SUCCESS do
//     PackageInstaller (ja rodando o codigo da versao nova);
//  2. UpdateCheckReceiver recebe MY_PACKAGE_REPLACED;
//  3. primeira abertura da versao nova (onCreate).
// Na transicao de uma versao antiga (sem estas marcas) para esta,
// a deteccao usa o que a versao antiga ja gravava:
// update_pending_version igual a versao instalada, ou
// aviso_oficial_visto sem last_seen_version_code. Instalacao nova
// do zero nao avisa nada: so grava a versao vista.
// Nao toca gravacao, Drive, Ao vivo, tunel, alarme nem audio.
final class UpdateNotify {
    private UpdateNotify() {}

    private static final String PREFS = "nvcat_viewer";
    private static final String ROTULO = "NV-CAT Viewer";
    // Mesmo canal da notificacao de versao nova do
    // UpdateCheckReceiver; id proprio, sucesso e falha se
    // substituem (nunca os dois juntos).
    // v2 (22/12/2026, pedido do Christian): IMPORTANCE_HIGH
    // para o aviso flutuar na tela (heads-up), nao so ficar
    // na cortina. Importancia de canal ja criado e imutavel
    // no Android, por isso id novo versionado; o canal antigo
    // (IMPORTANCE_DEFAULT) e apagado ao postar. Sem
    // fullScreenIntent: heads-up basta, nao e alarme.
    private static final String CHANNEL_ID = "nvcat_atualizacao_v2";
    private static final String CHANNEL_ID_ANTIGO = "nvcat_atualizacao";
    private static final int NOTIF_ID = 18774;
    private static final long FAILURE_DEDUP_MS = 15000;

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String currentVersionName(Context ctx) {
        try {
            String v = ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(), 0).versionName;
            return v == null ? "" : v;
        } catch (Exception e) { return ""; }
    }

    private static long currentVersionCode(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28
                    ? pi.getLongVersionCode() : pi.versionCode;
        } catch (Exception e) { return -1; }
    }

    /** Nova tentativa de download: id proprio para o aviso de
     *  falha sair uma vez por tentativa. */
    static void markDownloadStarting(Context ctx, String targetVersion) {
        try {
            prefs(ctx).edit()
                    .putString("update_attempt_id",
                            java.util.UUID.randomUUID().toString())
                    .putString("update_attempt_version",
                            targetVersion == null ? "" : targetVersion)
                    .commit();
        } catch (Exception ignored) {}
    }

    /** Nova tentativa de instalacao (depois das travas anti-loop). */
    static void markInstallStarting(Context ctx, java.io.File apk) {
        try {
            SharedPreferences.Editor e = prefs(ctx).edit()
                    .putString("update_attempt_id",
                            java.util.UUID.randomUUID().toString());
            // Antes do commit da sessao: grava qual versao esta
            // entrando, com commit sincrono, para a versao nova
            // reconhecer a propria chegada mesmo se este processo
            // morrer na troca do pacote.
            try {
                PackageInfo cand = ctx.getPackageManager()
                        .getPackageArchiveInfo(apk.getAbsolutePath(), 0);
                if (cand != null) {
                    long code = Build.VERSION.SDK_INT >= 28
                            ? cand.getLongVersionCode() : cand.versionCode;
                    e.putString("update_done_pending_version",
                            cand.versionName == null ? "" : cand.versionName)
                     .putLong("update_done_pending_code", code)
                     .putString("update_attempt_version",
                            cand.versionName == null ? "" : cand.versionName);
                }
            } catch (Exception ignored) {}
            e.commit();
        } catch (Exception ignored) {}
    }

    static void onInstallSuccess(Context ctx) { reconcile(ctx); }
    static void onPackageReplaced(Context ctx) { reconcile(ctx); }
    static void checkOnLaunch(Context ctx) { reconcile(ctx); }

    /** Se o aviso de sucesso ficou esperando a permissao de
     *  notificacao, posta agora que ela foi concedida; se foi
     *  negada, desiste para nao avisar tarde demais. */
    static void onNotificationPermissionResult(Context ctx, boolean granted) {
        try {
            SharedPreferences p = prefs(ctx);
            String waiting = p.getString("update_done_unnotified_version", "");
            if (waiting.isEmpty()) return;
            p.edit().remove("update_done_unnotified_version").commit();
            if (granted && waiting.equals(currentVersionName(ctx)))
                post(ctx, "Atualização concluída",
                        ROTULO + " atualizado para a versão " + waiting
                                + ". Toque para abrir.");
        } catch (Exception ignored) {}
    }

    private static synchronized void reconcile(Context ctx) {
        try {
            Context app = ctx.getApplicationContext();
            SharedPreferences p = prefs(app);
            String curName = currentVersionName(app);
            long curCode = currentVersionCode(app);
            if (curName.isEmpty() || curCode <= 0) return;

            String donePending = p.getString("update_done_pending_version", "");
            long donePendingCode = p.getLong("update_done_pending_code", -1);
            String downloadedPending = p.getString("update_pending_version", "");
            String unnotified = p.getString("update_done_unnotified_version", "");
            long lastSeen = p.getLong("last_seen_version_code", -1);

            boolean doneMatches = curName.equals(donePending)
                    || donePendingCode == curCode;
            boolean downloadedMatches = curName.equals(downloadedPending);
            boolean unnotifiedMatches = curName.equals(unnotified);
            boolean versionIncreased = lastSeen > 0 && curCode > lastSeen;
            boolean legacyUpgrade = lastSeen <= 0
                    && p.getBoolean("aviso_oficial_visto", false);

            boolean updated = doneMatches || downloadedMatches
                    || unnotifiedMatches || versionIncreased || legacyUpgrade;

            SharedPreferences.Editor e = p.edit();
            e.putLong("last_seen_version_code", curCode);
            if (doneMatches) {
                e.remove("update_done_pending_version");
                e.remove("update_done_pending_code");
            }
            if (downloadedMatches) {
                e.remove("update_pending_version");
                e.remove("update_pending_name");
                e.remove("update_pending_url");
                e.remove("update_install_error");
            }
            if (!updated) {
                e.commit();
                return;
            }
            e.remove("update_attempt_id");
            if (canNotify(app)) {
                e.remove("update_done_unnotified_version");
                e.commit();
                post(app, "Atualização concluída",
                        ROTULO + " atualizado para a versão " + curName
                                + ". Toque para abrir.");
                DiagLog.log("Atualizacao: aviso de concluida v" + curName);
            } else {
                e.putString("update_done_unnotified_version", curName);
                e.commit();
            }
        } catch (Exception ignored) {}
    }

    /** Falha ou cancelamento: avisa uma vez por tentativa, limpa
     *  a marca de sucesso pendente (nunca avisar "concluida"
     *  depois de falhar) e mantem update_pending_* intacto para
     *  tentar de novo pelo botao, como ja era. */
    static synchronized void notifyFailure(Context ctx, boolean cancelled) {
        try {
            Context app = ctx.getApplicationContext();
            SharedPreferences p = prefs(app);
            String attempt = p.getString("update_attempt_id", "");
            String notifiedAttempt =
                    p.getString("update_failure_notified_attempt", "");
            long now = System.currentTimeMillis();
            long lastAt = p.getLong("update_failure_notified_at", 0);
            if (!attempt.isEmpty() && attempt.equals(notifiedAttempt)) return;
            if (attempt.isEmpty() && now - lastAt < FAILURE_DEDUP_MS) return;

            String target = p.getString("update_attempt_version", "");
            if (target.isEmpty())
                target = p.getString("update_done_pending_version", "");
            if (target.isEmpty())
                target = p.getString("update_pending_version", "");

            p.edit()
                    .remove("update_done_pending_version")
                    .remove("update_done_pending_code")
                    .putString("update_failure_notified_attempt", attempt)
                    .putLong("update_failure_notified_at", now)
                    .commit();

            String text;
            if (cancelled) {
                text = target.isEmpty()
                        ? "A instalação foi cancelada. Toque para abrir o "
                                + ROTULO + " e tentar de novo quando quiser."
                        : "A instalação da versão " + target
                                + " foi cancelada. Toque para abrir o "
                                + ROTULO + " e tentar de novo quando quiser.";
            } else {
                text = target.isEmpty()
                        ? "Não foi possível concluir a atualização. Toque para abrir o "
                                + ROTULO + " e tentar de novo."
                        : "Não foi possível concluir a atualização para a versão "
                                + target + ". Toque para abrir o " + ROTULO
                                + " e tentar de novo.";
            }
            if (canNotify(app)) {
                post(app, "Atualização mal sucedida", text);
                DiagLog.log("Atualizacao: aviso de mal sucedida"
                        + (cancelled ? " (cancelada)" : ""));
            }
        } catch (Exception ignored) {}
    }

    private static boolean canNotify(Context ctx) {
        try {
            if (Build.VERSION.SDK_INT >= 33
                    && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                            != PackageManager.PERMISSION_GRANTED)
                return false;
            NotificationManager nm = (NotificationManager)
                    ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            return nm != null && nm.areNotificationsEnabled();
        } catch (Exception e) { return false; }
    }

    private static void post(Context ctx, String title, String text) {
        NotificationManager nm = (NotificationManager)
                ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= 26
                && nm.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, "Atualização NV-CAT",
                    NotificationManager.IMPORTANCE_HIGH);
            channel.setDescription("Avisos de atualização do " + ROTULO);
            nm.createNotificationChannel(channel);
            // Canal antigo (importancia padrao, so cortina):
            // apaga para nao duplicar nos Ajustes.
            try { nm.deleteNotificationChannel(CHANNEL_ID_ANTIGO); }
            catch (Exception ignored) {}
        }
        Intent open = new Intent(ctx, ViewerActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pending = PendingIntent.getActivity(ctx, NOTIF_ID, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(ctx, CHANNEL_ID)
                : new Notification.Builder(ctx);
        Notification n = b
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(pending)
                .setAutoCancel(true)
                // Android < 8 nao tem canal: prioridade alta e
                // o que faz flutuar. Nos novos quem manda e a
                // importancia do canal. Visibilidade publica:
                // o texto do aviso aparece na tela bloqueada.
                .setPriority(Notification.PRIORITY_HIGH)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .build();
        nm.notify(NOTIF_ID, n);
    }
}
