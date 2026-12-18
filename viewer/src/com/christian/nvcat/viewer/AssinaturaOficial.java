package com.christian.nvcat.viewer;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;

import java.security.MessageDigest;

// Verificacao de assinatura oficial (18/12/2026, sugestao
// aprovada pelo Christian): copia reassinada por terceiros nao
// se apresenta como oficial na checagem de atualizacao e o
// usuario ve um aviso honesto. Nunca quebra nada: erro na
// verificacao = trata como oficial (nunca acusar copia honesta
// por falha nossa), e o app continua funcionando igual.
public class AssinaturaOficial {
    // SHA-256 do certificado oficial (CN=Servidor do Tablet,
    // O=Christian, C=BR), conferido nos APKs oficiais.
    private static final String SHA256_OFICIAL =
            "acdcf6b3c1da2ff085949b3cd83be3b05cde94a1e4cf2a4cf81a84df044a1290";
    static final String TITULO_AVISO = "Cópia não oficial";
    static final String AVISO =
            "Esta cópia do NV-CAT não tem a assinatura oficial do "
            + "desenvolvedor, Christian Matos (@thianmatos). Ela pode "
            + "ter sido alterada ou redistribuída por terceiros.\n\n"
            + "O aplicativo continua funcionando, mas esta cópia não "
            + "se apresenta como oficial na verificação de "
            + "atualização. Pra sua segurança, baixe o NV-CAT só "
            + "pelo link oficial do desenvolvedor.";
    private static Boolean cache;

    public static synchronized boolean oficial(Context ctx) {
        if (cache != null) return cache;
        boolean resultado = true;
        try {
            Signature[] assinaturas;
            if (Build.VERSION.SDK_INT >= 28) {
                PackageInfo info = ctx.getPackageManager().getPackageInfo(
                        ctx.getPackageName(),
                        PackageManager.GET_SIGNING_CERTIFICATES);
                if (info.signingInfo == null) {
                    cache = true;
                    return true;
                }
                assinaturas = info.signingInfo.hasMultipleSigners()
                        ? info.signingInfo.getApkContentsSigners()
                        : info.signingInfo.getSigningCertificateHistory();
            } else {
                @SuppressWarnings("deprecation")
                PackageInfo info = ctx.getPackageManager().getPackageInfo(
                        ctx.getPackageName(),
                        PackageManager.GET_SIGNATURES);
                assinaturas = info.signatures;
            }
            if (assinaturas == null || assinaturas.length == 0) {
                cache = true;
                return true;
            }
            resultado = false;
            for (Signature s : assinaturas) {
                if (SHA256_OFICIAL.equals(sha256Hex(s.toByteArray()))) {
                    resultado = true;
                    break;
                }
            }
        } catch (Exception e) {
            // Falha nossa nunca vira acusacao: trata como oficial.
            resultado = true;
        }
        cache = resultado;
        return resultado;
    }

    private static String sha256Hex(byte[] dados) throws Exception {
        byte[] out = MessageDigest.getInstance("SHA-256").digest(dados);
        StringBuilder sb = new StringBuilder();
        for (byte b : out) sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }
}
