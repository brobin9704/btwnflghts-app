package com.btwnflghts.app;

import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.biometric.BiometricManager;
import androidx.biometric.BiometricPrompt;
import androidx.core.content.ContextCompat;

import com.getcapacitor.BridgeActivity;
import com.getcapacitor.WebViewListener;

import android.content.SharedPreferences;
import android.webkit.WebView;

import java.util.concurrent.Executor;

/**
 * BridgeActivity plus a biometric app lock.
 *
 * The site session lasts 30 days, so this lock guards it: on a cold start,
 * and after the app has spent a minute in the background, the member unlocks
 * with fingerprint/face (or the device PIN/pattern/password) before the
 * pages underneath can be seen or touched. Devices with no biometrics and
 * no screen lock enrolled are never locked — there would be no way back in.
 * "Use password instead" ends the site session and drops the member at the
 * normal login form.
 */
public class MainActivity extends BridgeActivity {

    private static final long RELOCK_AFTER_MS = 60_000L;

    private LinearLayout lockOverlay;
    private long backgroundedAt = 0L;
    private boolean firstResume = true;
    private boolean promptShowing = false;
    // True while a real lock is in force: the overlay may then be lifted
    // only by a successful authentication or by "Use password instead".
    // Showing the system biometric prompt pauses and resumes this
    // activity, and that round trip looks exactly like a short trip
    // away — without this flag, onResume's short-trip branch hid the
    // overlay and let a cancelled prompt straight into the app (the
    // cancel bypass Bobby hit on 2026-12-17).
    private boolean lockEngaged = false;

    // Whether the member is signed in, as last seen in the WebView. The
    // lock only applies to signed-in members: a first-ever open, and any
    // open while signed out, goes straight to the site with no prompt.
    private static final String PREFS_NAME = "btwnflghts_lock";
    private static final String PREF_HAS_SESSION = "hasSession";

    private boolean hasSession() {
        return getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getBoolean(PREF_HAS_SESSION, false);
    }

    private void setHasSession(boolean value) {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit().putBoolean(PREF_HAS_SESSION, value).apply();
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildLockOverlay();
        // Let the site's Web Audio chimes play without a first tap on the
        // current screen: by default the WebView gesture-locks audio per
        // page load, so a foreground push's chime stayed silent until the
        // member happened to tap (diagnosed 2026-12-21).
        if (getBridge() != null && getBridge().getWebView() != null) {
            getBridge().getWebView().getSettings().setMediaPlaybackRequiresUserGesture(false);
        }
        // Every finished page load is a chance to re-check whether the
        // member is signed in (a login or a logout both load a new page).
        if (getBridge() != null) {
            getBridge().addWebViewListener(new WebViewListener() {
                @Override
                public void onPageLoaded(WebView webView) {
                    refreshSessionFlag();
                }
            });
        }
    }

    // Signed-in pages carry the Menu button; the login form carries the
    // Log in button. Anything else (public pages) leaves the flag as is.
    private void refreshSessionFlag() {
        if (getBridge() == null || getBridge().getWebView() == null) {
            return;
        }
        getBridge().getWebView().evaluateJavascript(
                "(function(){ if (document.querySelector('#menu_btn')) return 'in'; "
                        + "if (document.querySelector('#login_btn')) return 'out'; return ''; })()",
                value -> {
                    if ("\"in\"".equals(value)) {
                        setHasSession(true);
                    } else if ("\"out\"".equals(value)) {
                        setHasSession(false);
                    }
                });
    }

    private boolean authenticationAvailable() {
        int result = BiometricManager.from(this).canAuthenticate(
                BiometricManager.Authenticators.BIOMETRIC_STRONG
                        | BiometricManager.Authenticators.DEVICE_CREDENTIAL);
        return result == BiometricManager.BIOMETRIC_SUCCESS;
    }

    private void buildLockOverlay() {
        lockOverlay = new LinearLayout(this);
        lockOverlay.setOrientation(LinearLayout.VERTICAL);
        lockOverlay.setGravity(android.view.Gravity.CENTER);
        lockOverlay.setBackgroundColor(Color.rgb(4, 24, 46)); // the app's dark blue
        lockOverlay.setVisibility(View.GONE);
        int pad = (int) (32 * getResources().getDisplayMetrics().density);
        lockOverlay.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("BtwnFlghts");
        title.setTextColor(Color.WHITE);
        title.setTextSize(28);
        title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
        title.setGravity(android.view.Gravity.CENTER);
        lockOverlay.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText("Locked");
        subtitle.setTextColor(Color.argb(179, 255, 255, 255));
        subtitle.setTextSize(16);
        subtitle.setGravity(android.view.Gravity.CENTER);
        lockOverlay.addView(subtitle);

        Button unlock = new Button(this);
        unlock.setText("Unlock");
        unlock.setTextColor(Color.WHITE);
        unlock.setBackgroundColor(Color.rgb(2, 132, 199));
        unlock.setOnClickListener(v -> authenticate());
        LinearLayout.LayoutParams unlockParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        unlockParams.topMargin = (int) (30 * getResources().getDisplayMetrics().density);
        unlock.setLayoutParams(unlockParams);
        lockOverlay.addView(unlock);

        Button password = new Button(this);
        password.setText("Use password instead");
        password.setTextColor(Color.rgb(125, 211, 252));
        password.setBackgroundColor(Color.TRANSPARENT);
        password.setOnClickListener(v -> usePasswordInstead());
        lockOverlay.addView(password);

        addContentView(lockOverlay, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void showOverlay() {
        if (lockOverlay != null) {
            lockOverlay.setVisibility(View.VISIBLE);
            lockOverlay.bringToFront();
        }
    }

    private void hideOverlay() {
        if (lockOverlay != null) {
            lockOverlay.setVisibility(View.GONE);
        }
    }

    @Override
    public void onPause() {
        super.onPause();
        backgroundedAt = System.currentTimeMillis();
        // Cover the content right away so the recents snapshot and the
        // screen behind the unlock prompt never show the member's pages.
        if (hasSession() && authenticationAvailable()) {
            showOverlay();
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        boolean coldStart = firstResume;
        firstResume = false;
        long awayMs = backgroundedAt == 0L ? 0L : System.currentTimeMillis() - backgroundedAt;
        backgroundedAt = 0L;
        if (!hasSession() || !authenticationAvailable()) {
            lockEngaged = false;
            hideOverlay();
            return;
        }
        if (lockEngaged) {
            // A lock is in force — most likely the biometric prompt was
            // just dismissed without success: its pause/resume round
            // trip must not count as a short trip away. The lock screen
            // stays up; its Unlock button tries again.
            showOverlay();
            return;
        }
        if (coldStart || awayMs >= RELOCK_AFTER_MS) {
            lockEngaged = true;
            showOverlay();
            authenticate();
        } else {
            // Short trip away: the cover was only for privacy.
            hideOverlay();
        }
    }

    private void authenticate() {
        if (promptShowing) {
            return;
        }
        Executor executor = ContextCompat.getMainExecutor(this);
        BiometricPrompt prompt = new BiometricPrompt(this, executor,
                new BiometricPrompt.AuthenticationCallback() {
                    @Override
                    public void onAuthenticationSucceeded(@NonNull BiometricPrompt.AuthenticationResult result) {
                        super.onAuthenticationSucceeded(result);
                        promptShowing = false;
                        lockEngaged = false;
                        hideOverlay();
                    }

                    @Override
                    public void onAuthenticationError(int errorCode, @NonNull CharSequence errString) {
                        super.onAuthenticationError(errorCode, errString);
                        promptShowing = false;
                        if (errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON) {
                            usePasswordInstead();
                        }
                        // Any other error (cancel, lockout): the lock screen
                        // stays up; its Unlock button tries again.
                    }

                    @Override
                    public void onAuthenticationFailed() {
                        super.onAuthenticationFailed();
                        // A single failed attempt: the system prompt stays
                        // open and keeps listening.
                    }
                });

        BiometricPrompt.PromptInfo.Builder info = new BiometricPrompt.PromptInfo.Builder()
                .setTitle("Unlock BtwnFlghts")
                .setSubtitle("Use biometrics or your device lock to continue");
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            info.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG
                    | BiometricManager.Authenticators.DEVICE_CREDENTIAL);
        } else {
            // Before API 30 the combined authenticators flag is not allowed;
            // biometrics with a negative button that falls back to the site
            // password instead.
            info.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG);
            info.setNegativeButtonText("Use password instead");
        }
        promptShowing = true;
        prompt.authenticate(info.build());
    }

    private void usePasswordInstead() {
        lockEngaged = false;
        setHasSession(false);
        hideOverlay();
        // End the site session so the member lands on the login form.
        if (getBridge() != null && getBridge().getWebView() != null) {
            getBridge().getWebView().loadUrl("https://btwnflghts.com/logout");
        }
    }
}
