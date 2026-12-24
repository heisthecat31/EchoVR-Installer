package com.echovr.installer.core;

import com.android.apksig.ApkSigner;
import com.android.apksig.ApkVerifier;

import java.io.File;
import java.io.IOException;
import java.util.Collections;

/** Signs the patched APK (v2 + v3) and reads the result back before anybody installs it. */
public final class ApkSigning {
    private ApkSigning() {}

    public static void sign(File unsigned, File signed, SigningKey key) throws IOException {
        boolean ok = false;
        signed.delete();
        try {
            ApkSigner.SignerConfig signer = new ApkSigner.SignerConfig.Builder(
                    "evr", key.privateKey, Collections.singletonList(key.certificate)).build();
            // The oldest Quest system is Android 10, which reads v3: the v1 (jar) signature has no reader left.
            new ApkSigner.Builder(Collections.singletonList(signer))
                    .setInputApk(unsigned)
                    .setOutputApk(signed)
                    .setV1SigningEnabled(false)
                    .setV2SigningEnabled(true)
                    .setV3SigningEnabled(true)
                    .setV4SigningEnabled(false)
                    .setAlignmentPreserved(true)
                    .build()
                    .sign();

            ApkVerifier.Result result = new ApkVerifier.Builder(signed).build().verify();
            if (!result.isVerified() || !result.isVerifiedUsingV3Scheme() || result.getSignerCertificates().size() != 1
                    || !result.getSignerCertificates().get(0).equals(key.certificate)) {
                throw new InstallException("The patched game didn't pass its signature check. Nothing was installed.");
            }
            checkAlignment(signed);
            ok = true;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            // The library's message may describe the key: only its type goes on
            throw new InstallException("The patched game couldn't be signed (" + e.getClass().getSimpleName() + "). Nothing was installed.");
        } finally {
            if (!ok) signed.delete();
        }
    }

    static void checkAlignment(File apk) throws IOException {
        try (ApkZip.Reader in = new ApkZip.Reader(apk)) {
            for (ApkZip.Entry e : in.entries) {
                if (e.dataOffset() % ApkZip.alignment(e) != 0) {
                    throw new InstallException("The patched game isn't aligned. Nothing was installed.");
                }
            }
        }
    }
}
