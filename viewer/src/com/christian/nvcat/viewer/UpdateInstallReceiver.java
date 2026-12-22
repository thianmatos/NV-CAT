package com.christian.nvcat.viewer;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;

// Recebe o resultado da instalacao da atualizacao (confirmacao,
// cancelamento ou erro). TEM que ser classe publica em arquivo
// proprio e protegida no proguard-rules: o Android instancia
// receiver do manifesto por reflexao e nao consegue criar classe
// nao-publica nem renomeada pelo R8 (22/12/2026: instalador nunca
// aparecia e o app crashava em loop, "falhas continuas").
public class UpdateInstallReceiver extends BroadcastReceiver {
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
            // Ja roda o codigo da versao nova: avisa
            // "Atualizacao concluida" uma vez (MY_PACKAGE_REPLACED
            // e a primeira abertura conferem o mesmo estado e
            // nao repetem).
            ctx.getSharedPreferences("nvcat_viewer", Context.MODE_PRIVATE).edit()
                    .remove("update_pending_version").remove("update_pending_name")
                    .remove("update_pending_url").remove("update_install_error").apply();
            UpdateNotify.onInstallSuccess(ctx);
            return;
        }
        UpdateInstaller.abandonOwnSessions(ctx);
        String detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        String msg = status == PackageInstaller.STATUS_FAILURE_ABORTED
                ? "Instalação cancelada. A atualização continua baixada: toque em Instalar atualização quando quiser."
                : "Não foi possível instalar a atualização"
                        + (detail == null || detail.isEmpty() ? "" : " (" + detail + ")")
                        + ". Ela continua baixada: toque em Instalar atualização pra tentar de novo.";
        UpdateInstaller.fail(ctx, msg,
                status == PackageInstaller.STATUS_FAILURE_ABORTED);
    }
}
