package com.christian.nvcat;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

// v1.23: retoma a gravacao sozinho depois de atualizacao do app
// (MY_PACKAGE_REPLACED) ou reinicio do aparelho (BOOT_COMPLETED),
// se ela estava ligada. Campo 14/12 19:13: instalar atualizacao
// encerrou o processo e a gravacao nunca voltou.
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context ctx, Intent intent) {
        DiagLog.init(ctx);
        String acao = intent != null ? intent.getAction() : "?";
        SharedPreferences prefs =
                ctx.getSharedPreferences("nvcat", Context.MODE_PRIVATE);
        boolean algum = false;
        for (int ch = 0; ch < CamRecorder.MAX_CHANNELS; ch++)
            if (prefs.getBoolean("ch" + ch + "_record", false)) algum = true;
        boolean alarme = CameraAlarm.testBuild(ctx) && CameraAlarm.enabled(ctx)
                && CameraAlarm.hasConfigured(ctx);
        DiagLog.log("BootReceiver " + acao + ": gravacao estava "
                + (algum ? "LIGADA, religando servico." : "desligada.")
                + (alarme ? " Alarme de camera ativo." : ""));
        if (!algum && !alarme) return;
        try {
            NvrService.startAll(ctx);
        } catch (Exception e) {
            DiagLog.log("BootReceiver: nao consegui religar (" + e + ")");
        }
    }
}
