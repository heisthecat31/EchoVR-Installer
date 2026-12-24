package com.echovr.installer;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;

import com.echovr.installer.core.Hashes;
import com.echovr.installer.core.PatchKit;

/** What Android knows about the Echo VR on this headset, or in an APK file. */
public final class InstalledGame {
    public static final String PACKAGE = PatchKit.PACKAGE;

    private InstalledGame() {}

    /** When it was last installed or updated, or -1 if this account doesn't have it. */
    public static long lastUpdateTime(Context context) {
        try {
            return context.getPackageManager().getPackageInfo(PACKAGE, 0).lastUpdateTime;
        } catch (PackageManager.NameNotFoundException e) {
            return -1;
        }
    }

    /**
     * SHA-256 of the installed game's signing certificate (lowercase hex), or null if it isn't on the headset. Also finds
     * a copy that's only installed for another account, which blocks installing a differently signed one just the same.
     * "unknown" if it is there but has no single signer.
     */
    public static String signerSha256(Context context) {
        PackageInfo info;
        try {
            info = context.getPackageManager().getPackageInfo(PACKAGE, signatureFlag() | PackageManager.MATCH_UNINSTALLED_PACKAGES);
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
        String signer = signer(info);
        return signer == null ? "unknown" : signer;
    }

    /** Whether the APK file is this game, signed with this certificate. */
    public static boolean isGame(Context context, String apkPath, String signerSha256) {
        PackageInfo info = context.getPackageManager().getPackageArchiveInfo(apkPath, signatureFlag());
        return info != null && PACKAGE.equals(info.packageName) && signerSha256.equals(signer(info));
    }

    @SuppressWarnings("deprecation")
    private static int signatureFlag() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
    }

    @SuppressWarnings("deprecation")
    private static String signer(PackageInfo info) {
        Signature[] signatures = info.signatures;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            signatures = info.signingInfo == null ? null : info.signingInfo.getApkContentsSigners();
        }
        return signatures == null || signatures.length != 1 ? null : Hashes.sha256(signatures[0].toByteArray());
    }
}
