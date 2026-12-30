package com.erhan.uygulamakilidi;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Uygulama Kilidi Pro — Birleşik Kilit Karar Motoru.
 * Hem Erişilebilirlik Servisi (0 ms) hem Kullanım Erişimi (Uyumlu Motor) bu motoru çağırır.
 */
public class LockEngine {
    private static volatile long lastLaunchTs = 0L;
    private static volatile String lastLaunchedPkg = "";
    private static volatile long imeCacheTs = 0L;
    private static volatile Set<String> imePackages = new HashSet<>();

    private static final Set<String> IGNORED_TRANSIENT_PACKAGES = new HashSet<>();
    static {
        IGNORED_TRANSIENT_PACKAGES.add("com.android.systemui");
        IGNORED_TRANSIENT_PACKAGES.add("android");
        IGNORED_TRANSIENT_PACKAGES.add("com.google.android.permissioncontroller");
        IGNORED_TRANSIENT_PACKAGES.add("com.android.permissioncontroller");
        IGNORED_TRANSIENT_PACKAGES.add("com.samsung.android.biometrics.app.setting");
        IGNORED_TRANSIENT_PACKAGES.add("com.samsung.android.app.aodservice");
        IGNORED_TRANSIENT_PACKAGES.add("com.samsung.android.honeyboard");
        IGNORED_TRANSIENT_PACKAGES.add("com.google.android.inputmethod.latin");
    }

    public static boolean isIgnoredTransientPackage(Context ctx, String pkg) {
        if (pkg == null || pkg.isEmpty()) return true;
        if (pkg.equals(ctx.getPackageName())) return true;
        if (IGNORED_TRANSIENT_PACKAGES.contains(pkg)) return true;
        if (isKeyboardPackage(ctx, pkg)) return true;
        return false;
    }

    private static boolean isKeyboardPackage(Context ctx, String pkg) {
        long now = System.currentTimeMillis();
        if (now - imeCacheTs > 60_000L || imePackages.isEmpty()) {
            Set<String> next = new HashSet<>();
            try {
                InputMethodManager imm = (InputMethodManager) ctx.getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) {
                    List<InputMethodInfo> list = imm.getEnabledInputMethodList();
                    if (list != null) {
                        for (InputMethodInfo info : list) {
                            if (info != null && info.getPackageName() != null) {
                                next.add(info.getPackageName());
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {}
            imePackages = next;
            imeCacheTs = now;
        }
        return imePackages.contains(pkg);
    }

    public static void onForegroundPackageChanged(Context ctx, String pkg) {
        if (pkg == null || pkg.isEmpty()) return;
        if (isIgnoredTransientPackage(ctx, pkg)) return;

        String prevPkg = LockStorage.getActiveForegroundPkg();
        if (!pkg.equals(prevPkg)) {
            if (prevPkg != null && !prevPkg.isEmpty()) {
                LockStorage.onAppLeft(ctx, prevPkg);
            }
            LockStorage.setActiveForegroundPkg(pkg);
        }

        if (!LockStorage.shouldLockPackage(ctx, pkg)) return;

        // Kilit ekranı zaten bu paket için açıksa veya son 450 ms içinde açıldıysa tekrar fırlatma
        long now = System.currentTimeMillis();
        if (LockScreenActivity.isShowingFor(pkg)) return;
        if (pkg.equals(lastLaunchedPkg) && (now - lastLaunchTs) < 450L) return;

        lastLaunchedPkg = pkg;
        lastLaunchTs = now;

        launchLockScreen(ctx, pkg, LockScreenActivity.MODE_UNLOCK_APP);
    }

    public static void launchLockScreen(Context ctx, String targetPkg, String mode) {
        try {
            String appLabel = resolveAppLabel(ctx, targetPkg);
            // Kilitli uygulama tek kare bile görünmeden ekranı ~3-5ms içinde opak perdeyle kapat
            if (LockScreenActivity.MODE_UNLOCK_APP.equals(mode)) {
                InstantCurtainOverlay.show(ctx, appLabel);
            }
            Intent intent = new Intent(ctx.getApplicationContext(), LockScreenActivity.class);
            intent.putExtra(LockScreenActivity.EXTRA_TARGET_PACKAGE, targetPkg);
            intent.putExtra(LockScreenActivity.EXTRA_TARGET_NAME, appLabel);
            intent.putExtra(LockScreenActivity.EXTRA_MODE, mode);
            intent.addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_NO_ANIMATION
                | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                | Intent.FLAG_ACTIVITY_SINGLE_TOP
                | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            );
            ctx.getApplicationContext().startActivity(intent);
        } catch (Throwable ignored) {
            InstantCurtainOverlay.hide();
        }
    }

    public static String resolveAppLabel(Context ctx, String pkg) {
        if (pkg == null || pkg.isEmpty()) return "Uygulama";
        try {
            PackageManager pm = ctx.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence cs = pm.getApplicationLabel(ai);
            if (cs != null && cs.length() > 0) return cs.toString();
        } catch (Throwable ignored) {}
        return pkg;
    }
}
