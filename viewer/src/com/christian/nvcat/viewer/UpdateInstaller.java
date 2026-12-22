package com.christian.nvcat.viewer;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.widget.Toast;
import java.io.File;
import java.io.FileInputStream;
import java.io.OutputStream;
import java.util.concurrent.atomic.AtomicBoolean;

// Instalacao direta pelo PackageInstaller. O caminho antigo
// (ACTION_VIEW num content:// do provider proprio) podia abrir e
// fechar em silencio no Android/Samsung, sem erro nenhum na tela:
// a atualizacao "carregava e nada acontecia". Aqui o sistema
// devolve o resultado: confirmacao, cancelamento ou o motivo da
// falha, e o APK baixado continua guardado para tentar de novo.
public final class UpdateInstaller {
    private UpdateInstaller() {}

    // Travas anti-loop (22/12/2026, download/instalacao repetidos
    // lotaram o celular): uma instalacao por vez, minimo 60s entre
    // tentativas (guardado, sobrevive a fechar), sessoes velhas
    // abandonadas, APK grande demais recusado antes de copiar.
    private static final AtomicBoolean installing = new AtomicBoolean(false);
    private static final long MIN_INTERVAL_MS = 60_000L;
    private static final long STALE_MS = 5 * 60_000L;
    private static final long MAX_APK_BYTES = 64L * 1024 * 1024;
    static final String PREF_LAST_ATTEMPT = "update_install_last_attempt";

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("nvcat_viewer", Context.MODE_PRIVATE);
    }

    static void abandonOwnSessions(Context ctx) {
        try {
            PackageInstaller pi = ctx.getApplicationContext()
                    .getPackageManager().getPackageInstaller();
            for (PackageInstaller.SessionInfo si : pi.getMySessions()) {
                try { pi.abandonSession(si.getSessionId()); }
                catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
    }

    static void clearInstalling() { installing.set(false); }

    private static void toast(final Context app, final String msg) {
        new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
            @Override public void run() {
                Toast.makeText(app, msg, Toast.LENGTH_LONG).show();
            }
        });
    }

    public static void install(final Context ctx, final File apk) {
        final Context app = ctx.getApplicationContext();
        long now = System.currentTimeMillis();
        long last = prefs(app).getLong(PREF_LAST_ATTEMPT, 0);
        if (installing.get() && now - last > STALE_MS) installing.set(false);
        if (now - last < MIN_INTERVAL_MS) {
            toast(app, "A instalação já foi tentada agora há pouco. "
                    + "Aguarde um minuto e toque de novo se precisar.");
            return;
        }
        if (!installing.compareAndSet(false, true)) {
            toast(app, "A instalação já está em andamento. Aguarde a confirmação do Android.");
            return;
        }
        prefs(app).edit().putLong(PREF_LAST_ATTEMPT, now).apply();
        new Thread(new Runnable() {
            @Override public void run() {
                PackageInstaller.Session session = null;
                try {
                    if (apk == null || !apk.exists() || apk.length() == 0)
                        throw new Exception("arquivo da atualização não encontrado");
                    if (apk.length() > MAX_APK_BYTES)
                        throw new Exception("arquivo da atualização grande demais ("
                                + apk.length() + " bytes)");
                    PackageInstaller pi = app.getPackageManager().getPackageInstaller();
                    abandonOwnSessions(app);
                    PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                            PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                    params.setAppPackageName(app.getPackageName());
                    params.setSize(apk.length());
                    int id = pi.createSession(params);
                    session = pi.openSession(id);
                    OutputStream out = session.openWrite("update.apk", 0, apk.length());
                    FileInputStream in = new FileInputStream(apk);
                    byte[] buf = new byte[65536]; int n;
                    long written = 0;
                    while ((n = in.read(buf)) > 0) {
                        written += n;
                        if (written > apk.length())
                            throw new Exception("arquivo cresceu durante a instalação");
                        out.write(buf, 0, n);
                    }
                    in.close();
                    session.fsync(out);
                    out.close();
                    Intent intent = new Intent(app, UpdateInstallReceiver.class);
                    intent.setAction(app.getPackageName() + ".UPDATE_INSTALL_RESULT");
                    int flags = PendingIntent.FLAG_UPDATE_CURRENT;
                    if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
                    PendingIntent pending = PendingIntent.getBroadcast(app, id, intent, flags);
                    session.commit(pending.getIntentSender());
                } catch (final Exception e) {
                    try { if (session != null) session.abandon(); } catch (Exception ignored) {}
                    abandonOwnSessions(app);
                    clearInstalling();
                    fail(app, "Não foi possível iniciar a instalação (" + e.getMessage()
                            + "). A atualização continua baixada: toque em Instalar atualização pra tentar de novo.");
                }
            }
        }, "update-install").start();
    }

    static void fail(Context ctx, String msg) {
        try {
            prefs(ctx).edit().putString("update_install_error", msg).apply();
        } catch (Exception ignored) {}
        toast(ctx.getApplicationContext(), msg);
    }
}

class UpdateInstallReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context ctx, Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS,
                PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = (Intent) intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try { ctx.startActivity(confirm); return; }
                catch (Exception ignored) {}
            }
            UpdateInstaller.clearInstalling();
            UpdateInstaller.abandonOwnSessions(ctx);
            UpdateInstaller.fail(ctx, "O Android não abriu a confirmação de instalação. "
                    + "A atualização continua baixada: toque em Instalar atualização pra tentar de novo.");
            return;
        }
        UpdateInstaller.clearInstalling();
        if (status == PackageInstaller.STATUS_SUCCESS) {
            ctx.getSharedPreferences("nvcat_viewer", Context.MODE_PRIVATE).edit()
                    .remove("update_pending_version").remove("update_pending_name")
                    .remove("update_pending_url").remove("update_install_error").apply();
            return;
        }
        UpdateInstaller.abandonOwnSessions(ctx);
        String detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        String msg = status == PackageInstaller.STATUS_FAILURE_ABORTED
                ? "Instalação cancelada. A atualização continua baixada: toque em Instalar atualização quando quiser."
                : "Não foi possível instalar a atualização"
                        + (detail == null || detail.isEmpty() ? "" : " (" + detail + ")")
                        + ". Ela continua baixada: toque em Instalar atualização pra tentar de novo.";
        UpdateInstaller.fail(ctx, msg);
    }
}
