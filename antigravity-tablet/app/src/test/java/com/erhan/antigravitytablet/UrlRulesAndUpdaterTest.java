package com.erhan.antigravitytablet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;
import org.junit.Test;

public class UrlRulesAndUpdaterTest {

    @Test
    public void normalizeUserUrl_handlesEmptyBareAndFullUrls() {
        assertEquals(UrlRules.DEFAULT_HOME_URL, UrlRules.normalizeUserUrl(null));
        assertEquals(UrlRules.DEFAULT_HOME_URL, UrlRules.normalizeUserUrl("   "));
        assertEquals("https://antigravity.google.com/remote", UrlRules.normalizeUserUrl("antigravity.google.com/remote"));
        assertEquals(
            UrlRules.DEFAULT_PROJECT_URL,
            UrlRules.normalizeUserUrl(UrlRules.DEFAULT_PROJECT_URL)
        );
        assertEquals(UrlRules.DEFAULT_HOME_URL, UrlRules.normalizeUserUrl("not a url"));
    }

    @Test
    public void isAntigravityContentUrl_onlyMatchesAntigravityHost() {
        assertTrue(UrlRules.isAntigravityContentUrl("https://antigravity.google.com/remote?pli=1&project=abc"));
        assertFalse(UrlRules.isAntigravityContentUrl("https://accounts.google.com/v3/signin"));
        assertFalse(UrlRules.isAntigravityContentUrl("https://evilantigravity.google.com.example.com/"));
    }

    @Test
    public void isExternalScheme_detectsSupportedExternalLinks() {
        assertTrue(UrlRules.isExternalScheme("mailto:test@example.com"));
        assertTrue(UrlRules.isExternalScheme("tel:+905551112233"));
        assertTrue(UrlRules.isExternalScheme("intent://example#Intent;end"));
        assertFalse(UrlRules.isExternalScheme("https://antigravity.google.com/remote"));
    }

    @Test
    public void formatCompactLabel_formatsGoogleAuthAndAntigravityCleanly() {
        assertEquals("Google Oturum Açma", UrlRules.formatCompactLabel("https://accounts.google.com/signin", "Sign in"));
        assertEquals("Antigravity — apk-fabrika", UrlRules.formatCompactLabel(UrlRules.DEFAULT_PROJECT_URL, "Antigravity — apk-fabrika"));
        assertEquals("antigravity.google.com/remote", UrlRules.formatCompactLabel(UrlRules.DEFAULT_HOME_URL, ""));
    }

    @Test
    public void appUpdater_semverAndAllowedDownloadUrlWork() {
        assertEquals("1.2.3", AppUpdater.extractSemver("antigravity-tablet-v1.2.3.apk"));
        assertTrue(AppUpdater.compareSemver("1.1.0", "1.0.9") > 0);
        assertEquals(0, AppUpdater.compareSemver("1.0.0", "v1.0.0"));
        assertTrue(AppUpdater.compareSemver("1.0.0", "2.0.0") < 0);

        assertTrue(AppUpdater.isAllowedDownloadUrl("https://github.com/eymc1380/apk-fabrika/releases/download/antigravity-tablet-latest/antigravity-tablet-v1.1.0.apk"));
        assertTrue(AppUpdater.isAllowedDownloadUrl("https://objects.githubusercontent.com/github-production-release-asset/foo.apk"));
        assertFalse(AppUpdater.isAllowedDownloadUrl("http://github.com/insecure.apk"));
        assertFalse(AppUpdater.isAllowedDownloadUrl("https://evil.example.com/github.com/fake.apk"));
    }

    @Test
    public void appPrefs_defaultBookmarksAndTemplatesParseCleanly() {
        List<AppPrefs.BookmarkItem> defaults = AppPrefs.parseBookmarksJson(null);
        assertEquals(5, defaults.size());
        assertEquals(UrlRules.DEFAULT_HOME_URL, defaults.get(0).url);
        assertEquals(AppPrefs.DRIVE_APK_FOLDER_URL, defaults.get(2).url);

        List<String> templates = AppPrefs.parseTemplatesJson("");
        assertTrue(templates.contains("/plan"));
        assertTrue(templates.contains("/goal"));
    }

    @Test
    public void isGoogleDriveFileUrl_matchesOnlyDriveFileLinks() {
        assertTrue(UrlRules.isGoogleDriveFileUrl("https://drive.google.com/file/d/18SOMvmBK61nbj_e_mMWIkdsskWRqWQeY/view?usp=drivesdk"));
        assertFalse(UrlRules.isGoogleDriveFileUrl("https://drive.google.com/drive/folders/1Ix3Wd_MHo_xtSo2T_IbRivrPCEOW3xz-"));
        assertFalse(UrlRules.isGoogleDriveFileUrl("https://github.com/eymc1380/apk-fabrika/releases/tag/antigravity-tablet-latest"));
    }
}
