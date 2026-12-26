package com.erhan.antigravitytablet;

import java.net.URI;
import java.util.Locale;

/**
 * Antigravity Tablet — URL normalleştirme ve güvenlik kuralları (birim test edilebilir saf Java).
 */
public final class UrlRules {
    public static final String DEFAULT_HOME_URL = "https://antigravity.google.com/remote";
    public static final String DEFAULT_PROJECT_URL =
        "https://antigravity.google.com/remote?pli=1&project=13e98036-6e58-4d0c-bae4-30cd0093e60d";

    private UrlRules() {}

    /**
     * Kullanıcının girdiği adresi güvenli https URL'sine dönüştürür.
     */
    public static String normalizeUserUrl(String raw) {
        if (raw == null) return DEFAULT_HOME_URL;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return DEFAULT_HOME_URL;

        String lower = trimmed.toLowerCase(Locale.US);
        if (lower.startsWith("https://") || lower.startsWith("http://")) {
            return trimmed;
        }
        if (trimmed.contains(" ") || !trimmed.contains(".")) {
            return DEFAULT_HOME_URL;
        }
        return "https://" + trimmed;
    }

    /**
     * Harici uygulama gerektiren URI şemalarını ayırt eder (mailto:, tel:, intent:, market:).
     */
    public static boolean isExternalScheme(String url) {
        if (url == null || url.isEmpty()) return false;
        String lower = url.trim().toLowerCase(Locale.US);
        return lower.startsWith("mailto:")
            || lower.startsWith("tel:")
            || lower.startsWith("sms:")
            || lower.startsWith("intent:")
            || lower.startsWith("market:");
    }

    /**
     * Sayfanın Antigravity Remote alanında olup olmadığını kontrol eder.
     * Yalnızca Antigravity sayfaları "son kalınan sayfa" olarak kaydedilir (login ara sayfaları kaydedilmez).
     */
    public static boolean isAntigravityContentUrl(String url) {
        if (url == null || url.isEmpty()) return false;
        try {
            URI uri = new URI(url);
            String host = uri.getHost();
            if (host == null) return false;
            String h = host.toLowerCase(Locale.US);
            return h.equals("antigravity.google.com") || h.endsWith(".antigravity.google.com");
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Google Drive dosya bağlantısı (örn. APK indirme linki) olup olmadığını kontrol eder.
     */
    public static boolean isGoogleDriveFileUrl(String url) {
        if (url == null || url.isEmpty()) return false;
        try {
            URI uri = new URI(url.trim());
            String host = uri.getHost();
            String path = uri.getPath();
            if (host == null || path == null) return false;
            return host.toLowerCase(Locale.US).equals("drive.google.com")
                && path.toLowerCase(Locale.US).startsWith("/file/");
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Üst çubuktaki kompakt adres etiketini üretir.
     */
    public static String formatCompactLabel(String url, String title) {
        if (url == null || url.trim().isEmpty()) {
            return (title != null && !title.trim().isEmpty()) ? title.trim() : "antigravity.google.com/remote";
        }
        try {
            URI uri = new URI(url.trim());
            String host = uri.getHost();
            String path = uri.getPath();
            if (host != null && !host.isEmpty()) {
                String cleanHost = host.toLowerCase(Locale.US);
                if (cleanHost.equals("accounts.google.com")) {
                    return "Google Oturum Açma";
                }
                if (cleanHost.equals("antigravity.google.com")) {
                    if (title != null && !title.trim().isEmpty()
                            && !title.trim().startsWith("http")) {
                        return title.trim();
                    }
                    return (path != null && !path.isEmpty() && !path.equals("/"))
                        ? cleanHost + path
                        : cleanHost + "/remote";
                }
                if (path != null && path.length() > 1) {
                    String shortPath = path.length() > 28 ? path.substring(0, 28) + "…" : path;
                    return cleanHost + shortPath;
                }
                return cleanHost;
            }
        } catch (Throwable ignored) {}
        return url.length() > 42 ? url.substring(0, 42) + "…" : url;
    }
}
