package com.christian.nvcat.viewer;

import android.app.ActivityManager;
import android.content.Context;

// Perfil de memoria p/ TV boxes e celulares com pouca RAM.
// Faixas concretas (tetos aplicados em grade/filas/jitter):
//  Grade ao vivo: max 10 decoders em TODAS as faixas
//  (ordem do Christian, v1.30); so a celula visivel toca
//  (ticker de visibilidade no ViewerActivity), entao o
//  teto nao liga decoder fora da tela.
//  BAIXA  (isLowRamDevice, RAM total <=1,5 GB ou memoryClass
//          <=96 MB): fila de quadros 24/decoder, jitter UDP
//          32 pacotes/150 ms, sem animacao/sombra, splash
//          sem animacao.
//  MEDIA  (RAM <=2,5 GB ou memoryClass <=160 MB): fila 45,
//          jitter 64 pacotes/250 ms.
//  ALTA   (resto, incl. celular): fila 90, jitter 96
//          pacotes/300 ms (comportamento anterior).
public final class MemProfile {
    public static final int LOW = 0, MID = 1, HIGH = 2;
    private static int tier = HIGH;
    private static boolean initialized = false;
    private static String describe = "nao inicializado";

    private MemProfile() {}

    public static synchronized void init(Context ctx) {
        if (initialized) return;
        initialized = true;
        try {
            ActivityManager am = (ActivityManager)
                    ctx.getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            long totalMb = mi.totalMem / (1024 * 1024);
            int memClass = am.getMemoryClass();
            boolean lowRam = am.isLowRamDevice();
            // v1.16: celular fraco tambem entra nas faixas (antes
            // so TV; um A01 de 1,8GB caia em ALTA). Aparelho forte
            // continua ALTA, sem mudanca.
            if (lowRam || totalMb <= 1536 || memClass <= 96) tier = LOW;
            else if (totalMb <= 2560 || memClass <= 160) tier = MID;
            else tier = HIGH;
            describe = "faixa=" + tierName() + " ramTotal=" + totalMb
                    + "MB memoryClass=" + memClass + "MB lowRamDevice="
                    + lowRam + " heapLivre=" + freeHeapMb() + "MB"
                    + " tetos: gradeDecoders=" + gridDecoders()
                    + " filaQuadros=" + frameQueue()
                    + " jitter=" + jitterPackets() + "pac/"
                    + jitterMs() + "ms";
        } catch (Exception e) {
            tier = HIGH;
            describe = "faixa=ALTA (falha ao medir: " + e + ")";
        }
        DiagLog.log("Memoria: " + describe);
    }

    public static int tier() { return tier; }
    public static boolean low() { return tier == LOW; }
    public static String tierName() {
        return tier == LOW ? "BAIXA" : tier == MID ? "MEDIA" : "ALTA";
    }
    public static String describe() { return describe; }
    public static int gridDecoders() {
        return 10;
    }
    public static int frameQueue() {
        return tier == LOW ? 24 : tier == MID ? 45 : 90;
    }
    public static int jitterPackets() {
        return tier == LOW ? 32 : tier == MID ? 64 : 96;
    }
    public static int jitterMs() {
        return tier == LOW ? 150 : tier == MID ? 250 : 300;
    }
    public static long freeHeapMb() {
        Runtime r = Runtime.getRuntime();
        return (r.maxMemory() - (r.totalMemory() - r.freeMemory()))
                / (1024 * 1024);
    }
    public static void logHeap(String onde) {
        DiagLog.log("Memoria " + onde + ": faixa=" + tierName()
                + " heapLivre=" + freeHeapMb() + "MB");
    }
}
