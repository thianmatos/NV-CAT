package com.christian.nvcat;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;

// Bateria do aparelho gravador (21/12/2026, pedido do
// Christian): porcentagem + na tomada/fora da tomada, para o
// Viewer acompanhar de casa ou de fora (presence.json e
// /live/status). Leitura local, sem permissao nova.
public final class BatteryState {
    private BatteryState() {}

    public static final class Info {
        public int pct = -1;
        public boolean plugged;
        public boolean charging;
        public long atMs;
    }

    public static Info read(Context ctx) {
        Info i = new Info();
        i.atMs = System.currentTimeMillis();
        try {
            Intent b = ctx.registerReceiver(null,
                    new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (b == null) return i;
            int level = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = b.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
            if (level >= 0 && scale > 0)
                i.pct = Math.round(level * 100f / scale);
            int plugged = b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
            i.plugged = plugged != 0;
            int status = b.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            i.charging = status == BatteryManager.BATTERY_STATUS_CHARGING
                    || status == BatteryManager.BATTERY_STATUS_FULL;
        } catch (Exception ignored) {}
        return i;
    }
}
