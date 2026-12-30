package com.erhan.uygulamakilidi;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import androidx.core.content.ContextCompat;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * İsteğe Bağlı İzinsiz Giriş Selfie Yakalayıcı.
 * Yalnızca kullanıcı özelliği açtığında ve CAMERA izni verdiğinde çalışır.
 * Fotoğraflar yalnızca uygulamanın kendi dahili filesDir/intruders klasörüne kaydedilir (galeriye veya harici depolamaya yazmaz).
 */
public class IntruderCameraHelper {
    private static final AtomicBoolean BUSY = new AtomicBoolean(false);

    public interface Callback {
        void onCaptured(String fileName);
    }

    @SuppressLint("MissingPermission")
    public static void captureSilentSelfie(final Context ctx, final Callback callback) {
        if (ctx == null) return;
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        if (!BUSY.compareAndSet(false, true)) return;

        final Context appCtx = ctx.getApplicationContext();
        final HandlerThread thread = new HandlerThread("IntruderCam");
        thread.start();
        final Handler handler = new Handler(thread.getLooper());

        handler.post(new Runnable() {
            @Override
            public void run() {
                CameraManager cm = (CameraManager) appCtx.getSystemService(Context.CAMERA_SERVICE);
                if (cm == null) {
                    cleanup(null, null, thread);
                    return;
                }
                String frontId = findFrontCamera(cm);
                if (frontId == null) {
                    cleanup(null, null, thread);
                    return;
                }

                final ImageReader reader = ImageReader.newInstance(640, 480, ImageFormat.JPEG, 2);
                final AtomicBoolean saved = new AtomicBoolean(false);
                final CameraDevice[] devHolder = new CameraDevice[1];

                // Emniyet zaman aşımı: en fazla 4 saniye sonra kamerayı mutlaka kapat
                handler.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (saved.compareAndSet(false, true)) {
                            cleanup(devHolder[0], reader, thread);
                        }
                    }
                }, 4000L);

                reader.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
                    @Override
                    public void onImageAvailable(ImageReader r) {
                        if (!saved.compareAndSet(false, true)) return;
                        Image img = null;
                        String fileName = null;
                        try {
                            img = r.acquireLatestImage();
                            if (img != null && img.getPlanes().length > 0) {
                                ByteBuffer buf = img.getPlanes()[0].getBuffer();
                                byte[] bytes = new byte[buf.remaining()];
                                buf.get(bytes);
                                File dir = LockStorage.getIntruderDir(appCtx);
                                File out = new File(dir, "intruder_" + System.currentTimeMillis() + ".jpg");
                                FileOutputStream fos = new FileOutputStream(out);
                                try {
                                    fos.write(bytes);
                                    fos.flush();
                                    fileName = out.getName();
                                } finally {
                                    try { fos.close(); } catch (Throwable ignored) {}
                                }
                                LockStorage.pruneIntruderPhotos(appCtx, 20);
                            }
                        } catch (Throwable ignored) {
                        } finally {
                            if (img != null) try { img.close(); } catch (Throwable ignored) {}
                            cleanup(devHolder[0], reader, thread);
                            if (fileName != null && callback != null) {
                                try { callback.onCaptured(fileName); } catch (Throwable ignored) {}
                            }
                        }
                    }
                }, handler);

                try {
                    cm.openCamera(frontId, new CameraDevice.StateCallback() {
                        @Override
                        public void onOpened(final CameraDevice camera) {
                            devHolder[0] = camera;
                            try {
                                camera.createCaptureSession(
                                    Collections.singletonList(reader.getSurface()),
                                    new CameraCaptureSession.StateCallback() {
                                        @Override
                                        public void onConfigured(CameraCaptureSession session) {
                                            try {
                                                CaptureRequest.Builder req = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
                                                req.addTarget(reader.getSurface());
                                                req.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);
                                                req.set(CaptureRequest.JPEG_ORIENTATION, 270);
                                                session.capture(req.build(), null, handler);
                                            } catch (Throwable ignored) {
                                                if (saved.compareAndSet(false, true)) {
                                                    cleanup(camera, reader, thread);
                                                }
                                            }
                                        }

                                        @Override
                                        public void onConfigureFailed(CameraCaptureSession session) {
                                            if (saved.compareAndSet(false, true)) {
                                                cleanup(camera, reader, thread);
                                            }
                                        }
                                    },
                                    handler
                                );
                            } catch (Throwable ignored) {
                                if (saved.compareAndSet(false, true)) {
                                    cleanup(camera, reader, thread);
                                }
                            }
                        }

                        @Override
                        public void onDisconnected(CameraDevice camera) {
                            if (saved.compareAndSet(false, true)) {
                                cleanup(camera, reader, thread);
                            }
                        }

                        @Override
                        public void onError(CameraDevice camera, int error) {
                            if (saved.compareAndSet(false, true)) {
                                cleanup(camera, reader, thread);
                            }
                        }
                    }, handler);
                } catch (Throwable ignored) {
                    if (saved.compareAndSet(false, true)) {
                        cleanup(devHolder[0], reader, thread);
                    }
                }
            }
        });
    }

    private static String findFrontCamera(CameraManager cm) {
        try {
            for (String id : cm.getCameraIdList()) {
                CameraCharacteristics cc = cm.getCameraCharacteristics(id);
                Integer facing = cc.get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_FRONT) {
                    return id;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static void cleanup(CameraDevice cam, ImageReader reader, HandlerThread thread) {
        if (cam != null) try { cam.close(); } catch (Throwable ignored) {}
        if (reader != null) try { reader.close(); } catch (Throwable ignored) {}
        if (thread != null) try { thread.quitSafely(); } catch (Throwable ignored) {}
        BUSY.set(false);
    }
}
