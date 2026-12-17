package com.tct.bothcam;

import android.app.Activity;
import android.content.DialogInterface;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Build;
import android.os.CancellationSignal;
import android.widget.Toast;

/**
 * The fingerprint (or face) lock for Priv's videos and settings. It uses only
 * Android's own fingerprint or face check, never the phone's lock code.
 */
final class Auth {
    private Auth() {
    }

    /** True when this phone has a fingerprint or face set up. */
    static boolean available(Activity a) {
        BiometricManager bm = a.getSystemService(BiometricManager.class);
        if (bm == null) return false;
        if (Build.VERSION.SDK_INT >= 30) {
            return bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK)
                    == BiometricManager.BIOMETRIC_SUCCESS;
        }
        return bm.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS;
    }

    /** Runs onOk right away when the lock is off; otherwise after a fingerprint or face check. */
    static void check(Activity a, String why, Runnable onOk) {
        if (!Prefs.fingerprint(a)) {
            onOk.run();
            return;
        }
        ask(a, why, onOk);
    }

    /** Always asks for a fingerprint or face. */
    static void ask(final Activity a, String why, final Runnable onOk) {
        if (!available(a)) {
            Toast.makeText(a, "Set up a fingerprint or face in your phone's Settings first.",
                    Toast.LENGTH_LONG).show();
            return;
        }
        BiometricPrompt.Builder b = new BiometricPrompt.Builder(a)
                .setTitle("Priv")
                .setSubtitle(why)
                .setNegativeButton("Cancel", a.getMainExecutor(), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                    }
                });
        if (Build.VERSION.SDK_INT >= 30) {
            b.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK);
        }
        b.build().authenticate(new CancellationSignal(), a.getMainExecutor(),
                new BiometricPrompt.AuthenticationCallback() {
                    @Override
                    public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult r) {
                        onOk.run();
                    }
                });
    }
}
