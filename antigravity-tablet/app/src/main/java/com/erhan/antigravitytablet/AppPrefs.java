package com.erhan.antigravitytablet;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Kullanıcı tercihlerini, sabitlenen projeleri, hızlı komut şablonlarını ve çevrimdışı taslakları saklar.
 */
public final class AppPrefs {
    private static final String PREFS_NAME = "antigravity_tablet_prefs";

    public static final String STARTUP_HOME = "home";
    public static final String STARTUP_PROJECT = "project";
    public static final String STARTUP_LAST = "last";

    public static final String DRIVE_APK_FOLDER_URL =
        "https://drive.google.com/drive/folders/1Ix3Wd_MHo_xtSo2T_IbRivrPCEOW3xz-";
    public static final String GITHUB_ACTIONS_URL =
        "https://github.com/eymc1380/apk-fabrika/actions";
    public static final String GITHUB_REPO_URL =
        "https://github.com/eymc1380/apk-fabrika";

    private static final String KEY_STARTUP_MODE = "startup_mode";
    private static final String KEY_PROJECT_URL = "project_url";
    private static final String KEY_LAST_URL = "last_url";
    private static final String KEY_DESKTOP_MODE = "desktop_mode";
    private static final String KEY_FONT_SCALE_PCT = "font_scale_pct";
    private static final String KEY_KEEP_SCREEN_ON = "keep_screen_on";
    private static final String KEY_DRAFT_TEXT = "draft_text";
    private static final String KEY_BOOKMARKS_JSON = "bookmarks_json";
    private static final String KEY_TEMPLATES_JSON = "templates_json";
    private static final String KEY_DOCK_OFFSET_Y = "dock_offset_y";

    public static final class BookmarkItem {
        public final String icon;
        public final String title;
        public final String url;
        public final boolean builtin;

        public BookmarkItem(String icon, String title, String url, boolean builtin) {
            this.icon = icon;
            this.title = title;
            this.url = url;
            this.builtin = builtin;
        }
    }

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

    public boolean isKeepScreenOn() {
        return prefs.getBoolean(KEY_KEEP_SCREEN_ON, false);
    }

    public void setKeepScreenOn(boolean keepOn) {
        prefs.edit().putBoolean(KEY_KEEP_SCREEN_ON, keepOn).apply();
    }

    public String getDraftText() {
        return prefs.getString(KEY_DRAFT_TEXT, "");
    }

    public void setDraftText(String text) {
        prefs.edit().putString(KEY_DRAFT_TEXT, text != null ? text : "").apply();
    }

    public float getDockOffsetY() {
        return prefs.getFloat(KEY_DOCK_OFFSET_Y, 0f);
    }

    public void setDockOffsetY(float offsetY) {
        prefs.edit().putFloat(KEY_DOCK_OFFSET_Y, offsetY).apply();
    }

    public List<BookmarkItem> getBookmarks() {
        String raw = prefs.getString(KEY_BOOKMARKS_JSON, null);
        return parseBookmarksJson(raw);
    }

    public void addBookmark(String title, String url) {
        List<BookmarkItem> list = getBookmarks();
        String safeTitle = (title != null && !title.trim().isEmpty()) ? title.trim() : "Kayıtlı Sayfa";
        String safeUrl = UrlRules.normalizeUserUrl(url);
        list.add(new BookmarkItem("📌", safeTitle, safeUrl, false));
        prefs.edit().putString(KEY_BOOKMARKS_JSON, serializeBookmarks(list)).apply();
    }

    public void removeBookmarkAt(int index) {
        List<BookmarkItem> list = getBookmarks();
        if (index < 0 || index >= list.size()) return;
        if (list.get(index).builtin) return;
        list.remove(index);
        prefs.edit().putString(KEY_BOOKMARKS_JSON, serializeBookmarks(list)).apply();
    }

    public List<String> getTemplates() {
        String raw = prefs.getString(KEY_TEMPLATES_JSON, null);
        return parseTemplatesJson(raw);
    }

    public void addTemplate(String text) {
        if (text == null || text.trim().isEmpty()) return;
        List<String> list = getTemplates();
        String clean = text.trim();
        if (!list.contains(clean)) {
            list.add(clean);
            prefs.edit().putString(KEY_TEMPLATES_JSON, serializeTemplates(list)).apply();
        }
    }

    public void removeTemplateAt(int index) {
        List<String> list = getTemplates();
        if (index < 0 || index >= list.size()) return;
        list.remove(index);
        prefs.edit().putString(KEY_TEMPLATES_JSON, serializeTemplates(list)).apply();
    }

    public static List<BookmarkItem> defaultBookmarks() {
        List<BookmarkItem> list = new ArrayList<>();
        list.add(new BookmarkItem("🚀", "Antigravity Ana Sayfa", UrlRules.DEFAULT_HOME_URL, true));
        list.add(new BookmarkItem("📦", "apk-fabrika Projesi", UrlRules.DEFAULT_PROJECT_URL, true));
        list.add(new BookmarkItem("☁️", "Google Drive — APK Klasörü", DRIVE_APK_FOLDER_URL, true));
        list.add(new BookmarkItem("⚙️", "GitHub Actions (Derlemeler)", GITHUB_ACTIONS_URL, true));
        list.add(new BookmarkItem("📂", "GitHub Depo (apk-fabrika)", GITHUB_REPO_URL, true));
        return list;
    }

    public static List<String> defaultTemplates() {
        return new ArrayList<>(Arrays.asList(
            "/plan",
            "/goal",
            "/grill-me",
            "APK derle, CI imzala ve Google Drive APK klasörüne yükle.",
            "Değişiklikleri kısa ve anlaşılır şekilde özetle.",
            "Hataları ayıkla, birim testleri çalıştır ve sonucu paylaş."
        ));
    }

    public static List<BookmarkItem> parseBookmarksJson(String raw) {
        if (raw == null || raw.trim().isEmpty()) return defaultBookmarks();
        try {
            JSONArray arr = new JSONArray(raw);
            List<BookmarkItem> out = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String title = o.optString("title", "").trim();
                String url = o.optString("url", "").trim();
                if (title.isEmpty() || url.isEmpty()) continue;
                out.add(new BookmarkItem(
                    o.optString("icon", "📌"),
                    title,
                    url,
                    o.optBoolean("builtin", false)
                ));
            }
            return out.isEmpty() ? defaultBookmarks() : out;
        } catch (Throwable ignored) {
            return defaultBookmarks();
        }
    }

    public static String serializeBookmarks(List<BookmarkItem> list) {
        JSONArray arr = new JSONArray();
        for (BookmarkItem b : list) {
            try {
                JSONObject o = new JSONObject();
                o.put("icon", b.icon);
                o.put("title", b.title);
                o.put("url", b.url);
                o.put("builtin", b.builtin);
                arr.put(o);
            } catch (Throwable ignored) {}
        }
        return arr.toString();
    }

    public static List<String> parseTemplatesJson(String raw) {
        if (raw == null || raw.trim().isEmpty()) return defaultTemplates();
        try {
            JSONArray arr = new JSONArray(raw);
            List<String> out = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                String s = arr.optString(i, "").trim();
                if (!s.isEmpty()) out.add(s);
            }
            return out.isEmpty() ? defaultTemplates() : out;
        } catch (Throwable ignored) {
            return defaultTemplates();
        }
    }

    public static String serializeTemplates(List<String> list) {
        JSONArray arr = new JSONArray();
        for (String s : list) {
            if (s != null && !s.trim().isEmpty()) arr.put(s.trim());
        }
        return arr.toString();
    }
}
