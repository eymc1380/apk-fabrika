package com.erhan.antigravitytablet;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Kullanıcı tercihlerini ve kayıtlı Antigravity adreslerini saklar.
 */
public final class AppPrefs {
    private static final String PREFS_NAME = "antigravity_tablet_prefs";

    public static final String STARTUP_HOME = "home";
    public static final String STARTUP_PROJECT = "project";
    public static final String STARTUP_LAST = "last";

    private static final String KEY_STARTUP_MODE = "startup_mode";
    private static final String KEY_PROJECT_URL = "project_url";
    private static final String KEY_LAST_URL = "last_url";
    private static final String KEY_DESKTOP_MODE = "desktop_mode";
    private static final String KEY_FONT_SCALE_PCT = "font_scale_pct";
    private static final String KEY_TOOLBAR_HIDDEN = "toolbar_hidden";

    private final SharedPreferences prefs;

    public AppPrefs(Context ctx) {
        this.prefs = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public String getStartupMode() {
        return prefs.getString(KEY_STARTUP_MODE, STARTUP_HOME);
    }

    public void setStartupMode(String mode) {
        prefs.edit().putString(KEY_STARTUP_MODE, mode).apply();
    }

    public String getSavedProjectUrl() {
        return prefs.getString(KEY_PROJECT_URL, UrlRules.DEFAULT_PROJECT_URL);
    }

    public void setSavedProjectUrl(String url) {
        prefs.edit().putString(KEY_PROJECT_URL, UrlRules.normalizeUserUrl(url)).apply();
    }

    public String getLastVisitedUrl() {
        return prefs.getString(KEY_LAST_URL, UrlRules.DEFAULT_HOME_URL);
    }

    public void setLastVisitedUrl(String url) {
        if (UrlRules.isAntigravityContentUrl(url)) {
            prefs.edit().putString(KEY_LAST_URL, url).apply();
        }
    }

    public String resolveInitialUrl() {
        String mode = getStartupMode();
        if (STARTUP_PROJECT.equals(mode)) {
            return getSavedProjectUrl();
        }
        if (STARTUP_LAST.equals(mode)) {
            String last = getLastVisitedUrl();
            return (last != null && !last.isEmpty()) ? last : UrlRules.DEFAULT_HOME_URL;
        }
        return UrlRules.DEFAULT_HOME_URL;
    }

    public boolean isDesktopMode() {
        return prefs.getBoolean(KEY_DESKTOP_MODE, false);
    }

    public void setDesktopMode(boolean enabled) {
        prefs.edit().putBoolean(KEY_DESKTOP_MODE, enabled).apply();
    }

    public int getFontScalePercent() {
        return prefs.getInt(KEY_FONT_SCALE_PCT, 100);
    }

    public void setFontScalePercent(int pct) {
        int clamped = Math.max(80, Math.min(140, pct));
        prefs.edit().putInt(KEY_FONT_SCALE_PCT, clamped).apply();
    }

    public boolean isToolbarHidden() {
        return prefs.getBoolean(KEY_TOOLBAR_HIDDEN, false);
    }

    public void setToolbarHidden(boolean hidden) {
        prefs.edit().putBoolean(KEY_TOOLBAR_HIDDEN, hidden).apply();
    }
}
