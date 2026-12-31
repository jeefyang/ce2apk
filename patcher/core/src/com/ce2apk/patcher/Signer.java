package com.ce2apk.patcher;

import com.android.apksig.ApkSigner;
import com.android.apksig.ApkVerifier;

import java.io.*;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.*;

/**
 * 进程内纯 Java APK 签名与验签（基于 Android apksig，不依赖外部 java/apksigner 进程）。
 */
final class Signer {
    private static final String KEY_ALIAS = "ce2apk";
    private static final char[] KEY_PASS = "android".toCharArray();

    private Signer() {}

    static void sign(File input, File output) throws IOException {
        File ks = new File(System.getProperty("ce2apk.keystore", "tools/m0/ce2apk.jks"));
        sign(input, output, ks, 21);
    }

    static void sign(File input, File output, File keystoreFile, int minSdk) throws IOException {
        if (keystoreFile == null || !keystoreFile.isFile()) {
            throw new IOException("Keystore not found: " + keystoreFile);
        }
        try {
            KeyStore ks = KeyStore.getInstance("PKCS12");
            try (InputStream in = new FileInputStream(keystoreFile)) {
                ks.load(in, KEY_PASS);
            }
            PrivateKey privateKey = (PrivateKey) ks.getKey(KEY_ALIAS, KEY_PASS);
            Certificate[] chain = ks.getCertificateChain(KEY_ALIAS);
            if (privateKey == null || chain == null || chain.length == 0) {
                throw new IOException("Missing key or certificate chain for alias: " + KEY_ALIAS);
            }
            List<X509Certificate> certs = new ArrayList<>(chain.length);
            for (Certificate cert : chain) {
                if (!(cert instanceof X509Certificate)) {
                    throw new IOException("Non-X509 certificate in chain");
                }
                certs.add((X509Certificate) cert);
            }

            ApkSigner.SignerConfig signerConfig =
                    new ApkSigner.SignerConfig.Builder(KEY_ALIAS, privateKey, certs).build();

            new ApkSigner.Builder(Collections.singletonList(signerConfig))
                    .setInputApk(input)
                    .setOutputApk(output)
                    .setMinSdkVersion(Math.max(minSdk, 21))
                    .setV1SigningEnabled(true)
                    .setV2SigningEnabled(true)
                    .setV3SigningEnabled(true)
                    .setV4SigningEnabled(false)
                    .build()
                    .sign();
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("APK signing failed: " + e.getMessage(), e);
        }
    }

    static void verify(File apk) throws IOException {
        verify(apk, 21);
    }

    static void verify(File apk, int minSdk) throws IOException {
        int checkMinSdk = Math.max(minSdk, 21);
        try {
            ApkVerifier.Result result = new ApkVerifier.Builder(apk)
                    .setMinCheckedPlatformVersion(checkMinSdk)
                    .build()
                    .verify();
            boolean needV1 = checkMinSdk < 24;
            boolean needV2 = checkMinSdk < 28;
            if (!result.isVerified()
                    || (needV1 && !result.isVerifiedUsingV1Scheme())
                    || (needV2 && !result.isVerifiedUsingV2Scheme())
                    || !result.isVerifiedUsingV3Scheme()) {
                StringBuilder sb = new StringBuilder("APK verification failed");
                sb.append(" (minSdk=").append(checkMinSdk)
                  .append(", verified=").append(result.isVerified())
                  .append(", v1=").append(result.isVerifiedUsingV1Scheme())
                  .append(", v2=").append(result.isVerifiedUsingV2Scheme())
                  .append(", v3=").append(result.isVerifiedUsingV3Scheme()).append(')');
                for (ApkVerifier.IssueWithParams err : result.getAllErrors()) {
                    sb.append("; ").append(err);
                }
                throw new IOException(sb.toString());
            }
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("APK verification failed: " + e.getMessage(), e);
        }
    }
}
