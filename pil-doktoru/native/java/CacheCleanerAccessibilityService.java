package com.erhan.pildoktoru;

import android.accessibilityservice.AccessibilityService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Pil Doktoru Pro — Seçmeli %100 Güvenli Tek-Tık Uygulama Önbellek Asistanı (v1.4.0).
 *
 * - Varsayılan olarak tamamen boştadır (running == false iken sıfır CPU / sıfır pil tüketir).
 * - Yalnızca kullanıcı "Tüm Önbellekleri Tek Tuşla Temizle" butonuna bastığında aktifleşir.
 * - Kesin güvenlik filtresi: Yalnızca Android'in resmi "Önbelleği temizle / Clear cache" düğmesine
 *   basar; "Veriyi sil / Clear data / Depolamayı yönet / Kaldır / Durdur" düğmelerini kesinlikle reddeder.
 * - Kişisel dosya yollarına (Documents, Download, OtoSMS vb.) erişmez ve dokunmaz.
 */
public class CacheCleanerAccessibilityService extends AccessibilityService {
    private static volatile CacheCleanerAccessibilityService instance = null;

    private static final int STAGE_IDLE = 0;
    private static final int STAGE_WAIT_APP_INFO = 1;
    private static final int STAGE_WAIT_STORAGE = 2;
    private static final int STAGE_WAIT_NEXT = 3;

    private static final long APP_STEP_TIMEOUT_MS = 4500L;
    private static final Locale TR_LOCALE = new Locale("tr", "TR");

    public static class CacheTarget {
        public final String pkg;
        public final String name;
        public final long cacheBytes;

        public CacheTarget(String pkg, String name, long cacheBytes) {
            this.pkg = pkg;
            this.name = name;
            this.cacheBytes = cacheBytes;
        }
    }

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static volatile boolean running = false;
    private static volatile boolean aborted = false;
    private static final List<CacheTarget> queue = new ArrayList<CacheTarget>();
    private static int currentIndex = -1;
    private static int stage = STAGE_IDLE;
    private static boolean scrolledOnce = false;
    private static int cleanedCount = 0;
    private static int skippedCount = 0;
    private static long freedBytesEst = 0L;
    private static long lastActionTs = 0L;

    private static final Runnable timeoutRunnable = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            CacheCleanerAccessibilityService svc = instance;
            if (svc == null) {
                finishSweep(null, true, "Erişilebilirlik servisi kesildi.");
                return;
            }
            skippedCount++;
            emitProgress("Atlandı (ekran yanıt vermedi)", "warn");
            advanceToNext(svc);
        }
    };

    private static final Runnable nextAppRunnable = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            CacheCleanerAccessibilityService svc = instance;
            if (svc != null) {
                advanceToNext(svc);
            }
        }
    };

    public static boolean isEnabled(Context ctx) {
        if (instance != null) return true;
        try {
            String enabled = Settings.Secure.getString(
                ctx.getApplicationContext().getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            );
            if (TextUtils.isEmpty(enabled)) return false;
            ComponentName expected = new ComponentName(ctx.getPackageName(), CacheCleanerAccessibilityService.class.getName());
            String flat = expected.flattenToString();
            String shortFlat = expected.flattenToShortString();
            for (String part : enabled.split(":")) {
                if (part.equalsIgnoreCase(flat) || part.equalsIgnoreCase(shortFlat)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    public static boolean isRunning() {
        return running;
    }

    public static String getStatusJson(Context ctx) {
        JSONObject o = new JSONObject();
        try {
            o.put("enabled", isEnabled(ctx));
            o.put("running", running);
            o.put("currentIndex", Math.max(0, currentIndex + 1));
            o.put("total", queue.size());
            o.put("cleanedCount", cleanedCount);
            o.put("skippedCount", skippedCount);
            o.put("freedBytesEst", freedBytesEst);
        } catch (Throwable ignored) {}
        return o.toString();
    }

    public static JSONObject startSweep(Context ctx, String targetsJson) {
        JSONObject res = new JSONObject();
        try {
            if (running) {
                res.put("ok", false);
                res.put("error", "Önbellek temizleme turu zaten devam ediyor.");
                return res;
            }
            final CacheCleanerAccessibilityService svc = instance;
            if (svc == null || !isEnabled(ctx)) {
                res.put("ok", false);
                res.put("needsAccessibility", true);
                res.put("error", "Önce Erişilebilirlik ayarlarından 'Pil Doktoru Pro — Güvenli Önbellek Asistanı'nı açın.");
                return res;
            }

            List<CacheTarget> parsed = new ArrayList<CacheTarget>();
            JSONArray arr = new JSONArray(targetsJson);
            String selfPkg = ctx.getPackageName();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) continue;
                String pkg = item.optString("pkg", "").trim();
                if (pkg.isEmpty() || pkg.equals(selfPkg)) continue;
                String name = item.optString("name", pkg);
                long bytes = Math.max(0L, item.optLong("cacheBytes", 0L));
                parsed.add(new CacheTarget(pkg, name, bytes));
            }
            if (parsed.isEmpty()) {
                res.put("ok", false);
                res.put("error", "Temizlenecek önbelleği olan uygulama bulunamadı.");
                return res;
            }

            synchronized (queue) {
                queue.clear();
                queue.addAll(parsed);
            }
            running = true;
            aborted = false;
            currentIndex = -1;
            stage = STAGE_IDLE;
            scrolledOnce = false;
            cleanedCount = 0;
            skippedCount = 0;
            freedBytesEst = 0L;
            lastActionTs = 0L;

            MAIN_HANDLER.post(new Runnable() {
                @Override
                public void run() {
                    advanceToNext(svc);
                }
            });

            res.put("ok", true);
            res.put("total", parsed.size());
        } catch (Throwable t) {
            running = false;
            try {
                res.put("ok", false);
                res.put("error", "Başlatılamadı: " + (t.getMessage() != null ? t.getMessage() : "Hata"));
            } catch (Throwable ignored) {}
        }
        return res;
    }

    public static void stopSweep(Context ctx) {
        if (!running) return;
        aborted = true;
        finishSweep(ctx != null ? ctx : instance, true, "Kullanıcı tarafından durduruldu.");
    }

    private static void advanceToNext(CacheCleanerAccessibilityService svc) {
        MAIN_HANDLER.removeCallbacks(timeoutRunnable);
        MAIN_HANDLER.removeCallbacks(nextAppRunnable);
        if (!running) return;

        currentIndex++;
        CacheTarget nextTarget;
        synchronized (queue) {
            if (currentIndex >= queue.size()) {
                finishSweep(svc, false, "Tamamlandı");
                return;
            }
            nextTarget = queue.get(currentIndex);
        }

        stage = STAGE_WAIT_APP_INFO;
        scrolledOnce = false;
        lastActionTs = System.currentTimeMillis();
        emitProgress("Açılıyor: " + nextTarget.name, "accent");

        try {
            Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + nextTarget.pkg));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NO_HISTORY);
            svc.startActivity(intent);
            MAIN_HANDLER.postDelayed(timeoutRunnable, APP_STEP_TIMEOUT_MS);
        } catch (Throwable ignored) {
            skippedCount++;
            MAIN_HANDLER.postDelayed(nextAppRunnable, 200L);
        }
    }

    private static void finishSweep(Context ctx, boolean wasAborted, String reason) {
        MAIN_HANDLER.removeCallbacks(timeoutRunnable);
        MAIN_HANDLER.removeCallbacks(nextAppRunnable);
        boolean wasRunning = running;
        running = false;
        stage = STAGE_IDLE;

        int total;
        synchronized (queue) {
            total = queue.size();
        }

        JSONObject summary = new JSONObject();
        try {
            summary.put("ok", !wasAborted);
            summary.put("aborted", wasAborted);
            summary.put("reason", reason != null ? reason : "");
            summary.put("total", total);
            summary.put("cleanedCount", cleanedCount);
            summary.put("skippedCount", skippedCount);
            summary.put("freedBytesEst", freedBytesEst);
        } catch (Throwable ignored) {}

        if (wasRunning && ctx != null) {
            try {
                Intent back = new Intent(ctx.getApplicationContext(), MainActivity.class);
                back.putExtra("open_tab", "cache");
                back.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                ctx.getApplicationContext().startActivity(back);
            } catch (Throwable ignored) {}
        }

        MainActivity.pushCacheSweepDone(summary.toString());
    }

    private static void emitProgress(String msg, String tone) {
        try {
            JSONObject ev = new JSONObject();
            int total;
            String appName = "";
            synchronized (queue) {
                total = queue.size();
                if (currentIndex >= 0 && currentIndex < queue.size()) {
                    appName = queue.get(currentIndex).name;
                }
            }
            ev.put("index", Math.max(1, currentIndex + 1));
            ev.put("total", total);
            ev.put("appName", appName);
            ev.put("cleanedCount", cleanedCount);
            ev.put("skippedCount", skippedCount);
            ev.put("freedBytesEst", freedBytesEst);
            ev.put("message", msg);
            ev.put("tone", tone);
            MainActivity.pushCacheSweepProgress(ev.toString());
        } catch (Throwable ignored) {}
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
    }

    @Override
    public void onDestroy() {
        if (running) {
            finishSweep(this, true, "Servis kapatıldı.");
        }
        if (instance == this) instance = null;
        super.onDestroy();
    }

    @Override
    public void onInterrupt() {
        if (running) {
            finishSweep(this, true, "Servis kesildi.");
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (!running || stage == STAGE_IDLE || stage == STAGE_WAIT_NEXT) return;
        if (event == null) return;

        long now = System.currentTimeMillis();
        if (now - lastActionTs < 240L) return;

        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return;

        try {
            // 1. Önce doğrudan "Önbelleği temizle / Clear cache" düğmesi ekranda mı kontrol et
            AccessibilityNodeInfo cacheBtn = findSafeClearCacheButton(root);
            if (cacheBtn != null) {
                if (cacheBtn.isEnabled()) {
                    boolean clicked = cacheBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                    if (clicked) {
                        lastActionTs = now;
                        stage = STAGE_WAIT_NEXT;
                        MAIN_HANDLER.removeCallbacks(timeoutRunnable);
                        cleanedCount++;
                        CacheTarget cur = getCurrentTarget();
                        if (cur != null) freedBytesEst += cur.cacheBytes;
                        emitProgress("Temizlendi: " + (cur != null ? cur.name : ""), "good");
                        MAIN_HANDLER.postDelayed(nextAppRunnable, 420L);
                        return;
                    }
                } else {
                    // Düğme zaten pasif (önbellek 0 B)
                    lastActionTs = now;
                    stage = STAGE_WAIT_NEXT;
                    MAIN_HANDLER.removeCallbacks(timeoutRunnable);
                    skippedCount++;
                    CacheTarget cur = getCurrentTarget();
                    emitProgress("Zaten boş: " + (cur != null ? cur.name : ""), "muted");
                    MAIN_HANDLER.postDelayed(nextAppRunnable, 220L);
                    return;
                }
            }

            // 2. Henüz Uygulama Bilgisi ekranındaysak "Depolama / Storage" satırına gir
            if (stage == STAGE_WAIT_APP_INFO) {
                AccessibilityNodeInfo storageRow = findStorageEntryNode(root);
                if (storageRow != null) {
                    if (storageRow.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                        lastActionTs = now;
                        stage = STAGE_WAIT_STORAGE;
                        MAIN_HANDLER.removeCallbacks(timeoutRunnable);
                        MAIN_HANDLER.postDelayed(timeoutRunnable, APP_STEP_TIMEOUT_MS);
                        return;
                    }
                } else if (!scrolledOnce) {
                    AccessibilityNodeInfo scrollable = findScrollableContainer(root);
                    if (scrollable != null) {
                        scrolledOnce = true;
                        lastActionTs = now;
                        scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
                    }
                }
            }
        } catch (Throwable ignored) {
        } finally {
            try { root.recycle(); } catch (Throwable ignored) {}
        }
    }

    private static CacheTarget getCurrentTarget() {
        synchronized (queue) {
            if (currentIndex >= 0 && currentIndex < queue.size()) {
                return queue.get(currentIndex);
            }
        }
        return null;
    }

    /**
     * YALNIZCA resmi "Önbelleği temizle / Clear cache" düğmesini bulur.
     * "Veriyi sil / Clear data / Depolamayı yönet / Kaldır / Durdur" içeren hiçbir düğmeye ASLA eşleşmez.
     */
    private AccessibilityNodeInfo findSafeClearCacheButton(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> stack = new ArrayList<AccessibilityNodeInfo>();
        stack.add(root);
        while (!stack.isEmpty()) {
            AccessibilityNodeInfo node = stack.remove(stack.size() - 1);
            if (node == null) continue;

            String lbl = extractNormalizedLabel(node);
            if (!lbl.isEmpty() && isExactSafeClearCacheLabel(lbl)) {
                AccessibilityNodeInfo clickable = findSafeClickableTarget(node);
                if (clickable != null) {
                    return clickable;
                }
            }
            int count = node.getChildCount();
            for (int i = 0; i < count; i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child != null) stack.add(child);
            }
        }
        return null;
    }

    private AccessibilityNodeInfo findStorageEntryNode(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> stack = new ArrayList<AccessibilityNodeInfo>();
        stack.add(root);
        while (!stack.isEmpty()) {
            AccessibilityNodeInfo node = stack.remove(stack.size() - 1);
            if (node == null) continue;

            String lbl = extractNormalizedLabel(node);
            if (!lbl.isEmpty() && isStorageRowLabel(lbl)) {
                AccessibilityNodeInfo clickable = findClickableAncestor(node, 4);
                if (clickable != null && clickable.isEnabled()) {
                    return clickable;
                }
            }
            int count = node.getChildCount();
            for (int i = 0; i < count; i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child != null) stack.add(child);
            }
        }
        return null;
    }

    private AccessibilityNodeInfo findScrollableContainer(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> stack = new ArrayList<AccessibilityNodeInfo>();
        stack.add(root);
        while (!stack.isEmpty()) {
            AccessibilityNodeInfo node = stack.remove(stack.size() - 1);
            if (node == null) continue;
            if (node.isScrollable()) return node;
            int count = node.getChildCount();
            for (int i = 0; i < count; i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child != null) stack.add(child);
            }
        }
        return null;
    }

    /**
     * Tıklanabilir düğmeyi bulurken üst kapsayıcının içinde "veriyi sil / clear data" gibi
     * tehlikeli başka bir metin bulunmadığını doğrular!
     */
    private AccessibilityNodeInfo findSafeClickableTarget(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo cur = node;
        for (int depth = 0; depth <= 3 && cur != null; depth++) {
            if (cur.isClickable()) {
                if (!subtreeContainsForbiddenWord(cur)) {
                    return cur;
                }
                return null;
            }
            cur = cur.getParent();
        }
        return null;
    }

    private AccessibilityNodeInfo findClickableAncestor(AccessibilityNodeInfo node, int maxDepth) {
        AccessibilityNodeInfo cur = node;
        for (int depth = 0; depth <= maxDepth && cur != null; depth++) {
            if (cur.isClickable()) return cur;
            cur = cur.getParent();
        }
        return null;
    }

    private boolean subtreeContainsForbiddenWord(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> stack = new ArrayList<AccessibilityNodeInfo>();
        stack.add(root);
        int checked = 0;
        while (!stack.isEmpty() && checked < 16) {
            AccessibilityNodeInfo n = stack.remove(stack.size() - 1);
            if (n == null) continue;
            checked++;
            String lbl = extractNormalizedLabel(n);
            if (containsForbiddenWord(lbl)) return true;
            int count = n.getChildCount();
            for (int i = 0; i < count; i++) {
                AccessibilityNodeInfo c = n.getChild(i);
                if (c != null) stack.add(c);
            }
        }
        return false;
    }

    private static String extractNormalizedLabel(AccessibilityNodeInfo node) {
        StringBuilder sb = new StringBuilder();
        CharSequence t = node.getText();
        CharSequence d = node.getContentDescription();
        if (t != null && t.length() > 0) sb.append(t).append(' ');
        if (d != null && d.length() > 0) sb.append(d);
        return sb.toString().trim().toLowerCase(TR_LOCALE).replace('\n', ' ').replaceAll("\\s+", " ");
    }

    private static boolean containsForbiddenWord(String s) {
        if (s == null || s.isEmpty()) return false;
        String ascii = s.toLowerCase(Locale.US);
        return s.contains("veri") || ascii.contains("data")
            || s.contains("tüm") || ascii.contains("all ")
            || s.contains("kaldır") || ascii.contains("uninstall")
            || s.contains("durdur") || ascii.contains("force stop")
            || s.contains("sıfırla") || ascii.contains("reset")
            || s.contains("yönet") || ascii.contains("manage")
            || s.contains("depolamayı temizle") || ascii.contains("clear storage")
            || s.contains("alanı boşalt");
    }

    private static boolean isExactSafeClearCacheLabel(String s) {
        if (s == null || s.isEmpty() || s.length() > 42) return false;
        if (containsForbiddenWord(s)) return false;
        String ascii = s.toLowerCase(Locale.US);
        return s.equals("önbelleği temizle")
            || s.equals("ön belleği temizle")
            || s.equals("önbellek temizle")
            || s.equals("önbelleği sil")
            || s.equals("ön belleği sil")
            || ascii.equals("clear cache")
            || ((s.contains("önbelleğ") || s.contains("ön belleğ") || s.contains("önbellek") || ascii.contains("cache"))
                && (s.contains("temizle") || s.contains("sil") || ascii.contains("clear")));
    }

    private static boolean isStorageRowLabel(String s) {
        if (s == null || s.isEmpty() || s.length() > 48) return false;
        if (s.contains("izin") || s.contains("permission") || s.contains("temizle") || s.contains("clear") || s.contains("yönet") || s.contains("manage")) {
            return false;
        }
        String ascii = s.toLowerCase(Locale.US);
        return s.equals("depolama")
            || s.equals("depolama alanı")
            || s.equals("depolama ve önbellek")
            || s.equals("depolama ve ön bellek")
            || ascii.equals("storage")
            || ascii.equals("storage & cache")
            || ascii.equals("storage and cache")
            || s.startsWith("depolama ve önbellek")
            || ascii.startsWith("storage & cache");
    }
}
