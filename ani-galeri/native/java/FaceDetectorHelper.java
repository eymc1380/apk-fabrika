package com.erhan.anigaleri;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.PointF;
import android.media.FaceDetector;
import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Çevrimdışı Android yerleşik FaceDetector ile fotoğraftaki yüz koordinatlarını bulur.
 * Dış ağ veya harici SDK gerektirmez; API 24+ tüm Android cihazlarda çalışır.
 */
public class FaceDetectorHelper {
    private static final int MAX_FACES = 14;
    private static final int MAX_ANALYSIS_DIM = 900;

    public static JSONObject detectFacesFromBase64(String dataUrlOrBase64) {
        JSONObject out = new JSONObject();
        Bitmap decoded = null;
        Bitmap work = null;
        try {
            if (dataUrlOrBase64 == null || dataUrlOrBase64.isEmpty()) {
                out.put("ok", false);
                out.put("error", "Boş görsel verisi.");
                return out;
            }
            String b64 = dataUrlOrBase64;
            int comma = b64.indexOf(',');
            if (comma >= 0) {
                b64 = b64.substring(comma + 1);
            }
            byte[] bytes = Base64.decode(b64, Base64.DEFAULT);

            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
            if (decoded == null) {
                out.put("ok", false);
                out.put("error", "Görsel çözümlenemedi.");
                return out;
            }

            int origW = decoded.getWidth();
            int origH = decoded.getHeight();
            float scale = 1.0f;
            if (Math.max(origW, origH) > MAX_ANALYSIS_DIM) {
                scale = (float) MAX_ANALYSIS_DIM / (float) Math.max(origW, origH);
            }
            int targetW = Math.max(2, Math.round(origW * scale));
            int targetH = Math.max(2, Math.round(origH * scale));
            // Android FaceDetector çift genişlik gerektirir
            if (targetW % 2 != 0) targetW -= 1;
            if (targetW < 2) targetW = 2;

            if (targetW != origW || targetH != origH || decoded.getConfig() != Bitmap.Config.RGB_565) {
                Bitmap scaled = Bitmap.createScaledBitmap(decoded, targetW, targetH, true);
                work = scaled.copy(Bitmap.Config.RGB_565, false);
                if (scaled != decoded && scaled != work) {
                    scaled.recycle();
                }
            } else {
                work = decoded;
            }

            FaceDetector detector = new FaceDetector(work.getWidth(), work.getHeight(), MAX_FACES);
            FaceDetector.Face[] faces = new FaceDetector.Face[MAX_FACES];
            int found = detector.findFaces(work, faces);

            JSONArray arr = new JSONArray();
            PointF mid = new PointF();
            for (int i = 0; i < found; i++) {
                FaceDetector.Face f = faces[i];
                if (f == null) continue;
                float conf = f.confidence();
                if (conf < 0.25f) continue;
                f.getMidPoint(mid);
                float eyeDist = f.eyesDistance();
                if (eyeDist <= 1f) continue;

                float nx = clamp01(mid.x / work.getWidth());
                float ny = clamp01(mid.y / work.getHeight());
                float boxW = clamp01((eyeDist * 2.6f) / work.getWidth());
                float boxH = clamp01((eyeDist * 3.1f) / work.getHeight());

                JSONObject item = new JSONObject();
                item.put("x", round4(nx));
                item.put("y", round4(ny));
                item.put("w", round4(Math.max(0.06f, boxW)));
                item.put("h", round4(Math.max(0.06f, boxH)));
                item.put("confidence", round4(conf));
                arr.put(item);
            }

            out.put("ok", true);
            out.put("count", arr.length());
            out.put("faces", arr);
        } catch (Throwable t) {
            try {
                out.put("ok", false);
                out.put("error", t.getMessage() != null ? t.getMessage() : "Yüz algılama hatası.");
            } catch (Throwable ignored) {}
        } finally {
            if (work != null && work != decoded && !work.isRecycled()) {
                try { work.recycle(); } catch (Throwable ignored) {}
            }
            if (decoded != null && !decoded.isRecycled()) {
                try { decoded.recycle(); } catch (Throwable ignored) {}
            }
        }
        return out;
    }

    private static float clamp01(float v) {
        if (v < 0f) return 0f;
        if (v > 1f) return 1f;
        return v;
    }

    private static double round4(float v) {
        return Math.round(v * 10000.0) / 10000.0;
    }
}
