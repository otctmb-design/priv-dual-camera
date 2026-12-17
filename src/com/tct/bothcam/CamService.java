package com.tct.bothcam;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.os.BatteryManager;
import java.io.File;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.Icon;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.HardwareBuffer;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.Range;
import android.util.Size;
import android.view.Surface;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Owns both cameras and both recorders, so a recording keeps going after the
 * app leaves the screen or the phone locks. While recording it runs as a
 * foreground service, which makes Android show its notification and the green
 * camera dot. The screen (MainActivity) only lends it the two preview surfaces.
 */
public class CamService extends Service {

    static final String ACTION_STOP = "com.tct.bothcam.STOP";
    static final String FOLDER = Store.VIDEO_FOLDER;
    /** Read by the pull-down button to show whether Priv is recording. */
    static volatile boolean sRecording;
    private static final String CHANNEL = "recording";
    private static final int NOTIF_ID = 1;
    private static final Size SIZE_1080 = new Size(1920, 1080);
    private static final Size SIZE_720 = new Size(1280, 720);
    private static final Size SIZE_1440 = new Size(2560, 1440);
    private static final Size SIZE_2160 = new Size(3840, 2160);
    /** Video sizes Priv can record, biggest first. */
    static final Size[] SIZES = {SIZE_2160, SIZE_1440, SIZE_1080, SIZE_720};
    private static final long MAX_FILE_BYTES = 3900L * 1000 * 1000; // under the 4 GB file limit

    /** What the screen shows. All calls arrive on the main thread. */
    interface Listener {
        void onStatus(String text);

        void onButtons(boolean enabled, boolean recording, long startedAt);

        void onTorch(boolean available, boolean on);

        void onStorage(String text);

        void onZoom(boolean available, float zoom);
    }

    class LocalBinder extends Binder {
        CamService get() {
            return CamService.this;
        }
    }

    /** One camera and everything that belongs to it. */
    private static class Cam {
        final String name;
        final boolean front;
        String id;
        int sensorOrientation;
        SurfaceTexture st;           // lent by the screen; null when the app isn't showing
        Surface previewSurface;
        Size previewSize = SIZE_720;
        CameraDevice device;
        CameraCaptureSession session;
        MediaRecorder recorder;
        ParcelFileDescriptor pfd;
        Uri uri;
        boolean withAudio;
        int cfg;                     // newest session switch; older callbacks are ignored
        ImageReader drain;           // stands in for the preview while the app is hidden
        boolean skipDrain;           // the phone refused the stand-in, so record without it
        final List<Surface> targets = new ArrayList<Surface>();
        int template = CameraDevice.TEMPLATE_PREVIEW;
        boolean hasFlash;
        boolean canStabilize;
        Range<Integer>[] fpsRanges;
        Range<Integer> recRange;     // frame rate range used while recording
        File file;                   // vault file, when saving to the vault
        boolean afVideo;             // can keep focusing on its own while recording
        Range<Float> zoomRange;      // Android 11+ zoom
        float maxDigitalZoom = 1f;   // older zoom
        Rect activeArray;

        Cam(String name, boolean front) {
            this.name = name;
            this.front = front;
        }
    }

    private final IBinder binder = new LocalBinder();
    private final Cam back = new Cam("back", false);
    private final Cam front = new Cam("front", true);
    private final Handler ui = new Handler(Looper.getMainLooper());

    private CameraManager manager;
    private HandlerThread bgThread;
    private Handler bg;
    private PowerManager.WakeLock wakeLock;

    // Camera state, touched on the background thread (the two volatiles are also read on the main thread)
    private boolean opening;
    private volatile boolean recording;
    private volatile boolean busy;   // starting or stopping a recording
    private int configuredCount;
    private int gen;                 // ignores late callbacks from an old start attempt
    private Size recordSize;
    private int sizeStep;            // how many sizes down from the chosen one, after a failed start
    private final java.util.ArrayList<Size> sizeLadder = new java.util.ArrayList<Size>();
    private long startedAt;
    private CountDownLatch switchLatch;
    private int switchLeft;
    private boolean torch;           // back light on
    private int recFps;
    private boolean triedLowerFps;
    private boolean useHevc;
    private float zoom = 1f;         // remembered between uses (Prefs.ZOOM)
    private boolean saveToVault;
    private String stopReason;
    private String fallbackNote;

    // Main thread only
    private Listener listener;
    private String lastStatus = "";
    private boolean lastEnabled;
    private boolean lastRecording;
    private long lastStartedAt;
    private boolean lastTorchAvail;
    private boolean lastTorchOn;
    private String lastStorage = "";
    private boolean lastZoomAvail;
    private float lastZoom = 1f;
    private boolean inForeground;

    // ---------------------------------------------------------------- service lifecycle

    @Override
    public void onCreate() {
        super.onCreate();
        zoom = Prefs.zoom(this);
        manager = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
        bgThread = new HandlerThread("cameras");
        bgThread.start();
        bg = new Handler(bgThread.getLooper());
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Priv:recording");
        wakeLock.setReferenceCounted(false);
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Recording",
                NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("Shows while Priv is recording, with a Stop button.");
        ch.setShowBadge(false);
        ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        getSystemService(NotificationManager.class).createNotificationChannel(ch);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            bg.post(new Runnable() {
                public void run() {
                    if (recording && !busy) stopRecordingNow();
                    else if (!recording && !busy) ui.post(leaveForeground);
                }
            });
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        bg.post(new Runnable() {
            public void run() {
                if (recording) stopRecordingNow();
                gen++;
                cleanUpRecorders(false);
                closeCameras();
            }
        });
        bgThread.quitSafely();
        try {
            bgThread.join(4000);
        } catch (InterruptedException ignored) {
        }
        if (wakeLock.isHeld()) wakeLock.release();
        super.onDestroy();
    }

    // ---------------------------------------------------------------- calls from the screen (main thread)

    void setListener(Listener l) {
        listener = l;
        if (l != null) {
            l.onStatus(lastStatus);
            l.onButtons(lastEnabled, lastRecording, lastStartedAt);
            l.onTorch(lastTorchAvail, lastTorchOn);
            l.onStorage(lastStorage);
            l.onZoom(lastZoomAvail, lastZoom);
        }
    }

    /** Zooms the back camera. 1 is no zoom. */
    void setZoom(final float z) {
        bg.post(new Runnable() {
            public void run() {
                if (back.device == null) return;
                float clamped = Math.max(1f, Math.min(z, maxZoom()));
                if (Math.abs(clamped - zoom) < 0.01f) return;
                zoom = clamped;
                Prefs.setFloat(CamService.this, Prefs.ZOOM, clamped);
                if (back.session != null) {
                    try {
                        applyRepeating(back);
                    } catch (Exception ignored) {
                    }
                }
                pushZoom();
            }
        });
    }

    float currentZoom() {
        return lastZoom;
    }

    /** Turns the back camera's light on or off, also while recording. */
    void toggleTorch() {
        bg.post(new Runnable() {
            public void run() {
                if (back.device == null || !back.hasFlash) return;
                torch = !torch;
                if (back.session != null) {
                    try {
                        applyRepeating(back);
                    } catch (Exception ignored) {
                    }
                }
                pushTorch();
            }
        });
    }

    /** The screen is showing and both previews are ready. */
    void attachPreview(final SurfaceTexture b, final SurfaceTexture f) {
        bg.post(new Runnable() {
            public void run() {
                back.st = b;
                front.st = f;
                if (recording) {
                    reconfigure(back);
                    reconfigure(front);
                } else if (busy || opening) {
                    // the running step picks up the previews when it finishes
                } else if (back.device != null && front.device != null) {
                    startPreview(back);
                    startPreview(front);
                    setButton(true, false);
                } else {
                    closeCameras();
                    openCameras();
                }
            }
        });
    }

    /**
     * The screen is going away. A recording carries on without previews;
     * otherwise the cameras are closed. Waits briefly so the previews are no
     * longer in use when the screen releases them.
     */
    void detachPreview() {
        final CountDownLatch latch = new CountDownLatch(1);
        bg.post(new Runnable() {
            public void run() {
                back.st = null;
                front.st = null;
                if (recording && inForegroundSafe()) {
                    switchLatch = latch;
                    switchLeft = 2;
                    reconfigure(back);
                    reconfigure(front);
                    return;
                }
                if (recording) {
                    // Background recording wasn't allowed, so save what we have.
                    stopRecordingNow();
                } else if (busy) {
                    gen++;
                    cleanUpRecorders(false);
                    busy = false;
                    ui.post(leaveForeground);
                }
                closeCameras();
                latch.countDown();
            }
        });
        try {
            latch.await(2500, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
        }
    }

    private volatile boolean fgFlag;

    private boolean inForegroundSafe() {
        return fgFlag;
    }

    void toggleRecording() {
        if (busy) return;
        if (recording) {
            bg.post(new Runnable() {
                public void run() {
                    if (recording && !busy) stopRecordingNow();
                }
            });
            return;
        }
        enterForeground();
        bg.post(new Runnable() {
            public void run() {
                if (recording || busy) return;
                sizeStep = 0;
                triedLowerFps = false;
                back.skipDrain = false;
                front.skipDrain = false;
                recordSize = null;
                startRecording();
            }
        });
    }

    // ---------------------------------------------------------------- foreground + notification

    private void enterForeground() {
        startService(new Intent(this, CamService.class));
        int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA;
        if (Prefs.sound(this) && hasPerm(Manifest.permission.RECORD_AUDIO)) {
            type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
        }
        try {
            startForeground(NOTIF_ID, buildNotification(System.currentTimeMillis()), type);
            inForeground = true;
            fgFlag = true;
        } catch (Exception e) {
            inForeground = false;
            fgFlag = false;
            setStatus("Recording will stop if you leave the app this time.");
        }
    }

    private final Runnable leaveForeground = new Runnable() {
        public void run() {
            if (inForeground) {
                stopForeground(STOP_FOREGROUND_REMOVE);
                inForeground = false;
            }
            fgFlag = false;
            stopSelf();
        }
    };

    private Notification buildNotification(long since) {
        Intent open = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent openPi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Intent stop = new Intent(this, CamService.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stop,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_rec)
                .setContentTitle("Priv is recording")
                .setContentText("Front and back cameras. Tap Stop to save.")
                .setOngoing(true)
                .setShowWhen(true)
                .setWhen(since)
                .setUsesChronometer(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setContentIntent(openPi)
                .addAction(new Notification.Action.Builder(
                        Icon.createWithResource(this, R.drawable.ic_stop), "Stop", stopPi).build());
        if (Build.VERSION.SDK_INT >= 31) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return b.build();
    }

    // ---------------------------------------------------------------- helpers

    private boolean hasPerm(String p) {
        return checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean previewWanted() {
        return back.st != null && front.st != null;
    }

    private void setStatus(final String s) {
        ui.post(new Runnable() {
            public void run() {
                lastStatus = s;
                if (listener != null) listener.onStatus(s);
            }
        });
    }

    private void setButton(final boolean enabled, final boolean isRecording) {
        final long since = startedAt;
        ui.post(new Runnable() {
            public void run() {
                lastEnabled = enabled;
                lastRecording = isRecording;
                lastStartedAt = since;
                if (listener != null) listener.onButtons(enabled, isRecording, since);
            }
        });
    }

    private float maxZoom() {
        if (back.zoomRange != null) return Math.min(back.zoomRange.getUpper(), 10f);
        return Math.min(back.maxDigitalZoom, 10f);
    }

    private void pushZoom() {
        final boolean avail = back.device != null && maxZoom() > 1.01f;
        final float z = zoom;
        ui.post(new Runnable() {
            public void run() {
                lastZoomAvail = avail;
                lastZoom = z;
                if (listener != null) listener.onZoom(avail, z);
            }
        });
    }

    /** Bytes written per second with the current settings (both videos plus sound). */
    private long bytesPerSecond() {
        long bits = 2L * effectiveMbps() * 1000000L + (Prefs.sound(this) ? 128000 : 0);
        return bits / 8;
    }

    private void pushStorage() {
        long free = Store.freeBytes(this);
        final String text;
        if (free < 0) {
            text = "";
        } else {
            long secs = free / Math.max(1, bytesPerSecond());
            long h = secs / 3600;
            long m = (secs % 3600) / 60;
            text = (h > 0 ? h + " h " + m + " min" : m + " min") + " of space left";
        }
        ui.post(new Runnable() {
            public void run() {
                lastStorage = text;
                if (listener != null) listener.onStorage(text);
            }
        });
    }

    private int batteryPercent() {
        try {
            BatteryManager bm = (BatteryManager) getSystemService(Context.BATTERY_SERVICE);
            if (bm.isCharging()) return 100;
            return bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        } catch (Exception e) {
            return 100;
        }
    }

    /** Runs every few seconds while recording: updates space left and checks the auto-stop rules. */
    private final Runnable watch = new Runnable() {
        public void run() {
            if (!recording) return;
            pushStorage();
            if (!busy && Prefs.lowStop(CamService.this)) {
                long free = Store.freeBytes(CamService.this);
                if (free >= 0 && free < 300L * 1000 * 1000) {
                    stopReason = "Stopped and saved because the phone is almost out of space.";
                } else if (batteryPercent() <= 5) {
                    stopReason = "Stopped and saved because the battery is almost empty.";
                }
                if (stopReason != null) {
                    stopRecordingNow();
                    return;
                }
            }
            bg.postDelayed(this, 5000);
        }
    };

    private final Runnable timeUp = new Runnable() {
        public void run() {
            if (recording && !busy) {
                stopReason = "Stopped and saved because the auto-stop timer ran out.";
                stopRecordingNow();
            }
        }
    };

    private void pushTorch() {
        final boolean avail = back.device != null && back.hasFlash;
        final boolean on = avail && torch;
        ui.post(new Runnable() {
            public void run() {
                lastTorchAvail = avail;
                lastTorchOn = on;
                if (listener != null) listener.onTorch(avail, on);
            }
        });
    }

    /**
     * Sends the camera's ongoing request: its current outputs, plus the light,
     * frame rate and steadying settings. Every session change goes through here.
     */
    private void applyRepeating(Cam cam) throws CameraAccessException {
        if (cam.device == null || cam.session == null || cam.targets.isEmpty()) return;
        CaptureRequest.Builder b = cam.device.createCaptureRequest(cam.template);
        for (Surface s : cam.targets) b.addTarget(s);
        b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);
        b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
        if (cam.hasFlash) {
            b.set(CaptureRequest.FLASH_MODE, torch && cam == back
                    ? CaptureRequest.FLASH_MODE_TORCH : CaptureRequest.FLASH_MODE_OFF);
        }
        if (cam.afVideo) {
            // Keeps focusing on its own the whole time, no tapping needed.
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
        }
        if (cam == back && zoom > maxZoom()) zoom = Math.max(1f, maxZoom());
        if (cam == back && zoom > 1.001f) {
            if (Build.VERSION.SDK_INT >= 30 && cam.zoomRange != null) {
                b.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom);
            } else if (cam.activeArray != null) {
                Rect a = cam.activeArray;
                int w = Math.round(a.width() / zoom);
                int h = Math.round(a.height() / zoom);
                int l = a.left + (a.width() - w) / 2;
                int t = a.top + (a.height() - h) / 2;
                b.set(CaptureRequest.SCALER_CROP_REGION, new Rect(l, t, l + w, t + h));
            }
        }
        if (cam.template == CameraDevice.TEMPLATE_RECORD) {
            if (cam.recRange != null) b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, cam.recRange);
            if (cam.canStabilize && Prefs.stabilize(this)) {
                b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                        CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON);
            }
        }
        cam.session.setRepeatingRequest(b.build(), null, bg);
    }

    private void toast(final String s) {
        ui.post(new Runnable() {
            public void run() {
                if (Prefs.popups(CamService.this)) {
                    Toast.makeText(getApplicationContext(), s, Toast.LENGTH_LONG).show();
                }
            }
        });
    }

    // ---------------------------------------------------------------- opening cameras

    private void openCameras() {
        try {
            if (!pickCameras()) return;
        } catch (CameraAccessException e) {
            setStatus("Couldn't reach the cameras. Close other camera apps and try again.");
            return;
        }
        opening = true;
        setStatus("Starting cameras\u2026");
        openOne(back);
    }

    /** Finds one back and one front camera, preferring a pair the phone says can run together. */
    private boolean pickCameras() throws CameraAccessException {
        back.id = null;
        front.id = null;
        boolean promised = false;

        if (Build.VERSION.SDK_INT >= 30) {
            try {
                Set<Set<String>> combos = manager.getConcurrentCameraIds();
                for (Set<String> combo : combos) {
                    String b = null;
                    String f = null;
                    for (String id : combo) {
                        Integer facing = manager.getCameraCharacteristics(id)
                                .get(CameraCharacteristics.LENS_FACING);
                        if (facing == null) continue;
                        if (facing == CameraCharacteristics.LENS_FACING_BACK && b == null) b = id;
                        if (facing == CameraCharacteristics.LENS_FACING_FRONT && f == null) f = id;
                    }
                    if (b != null && f != null) {
                        back.id = b;
                        front.id = f;
                        promised = true;
                        break;
                    }
                }
            } catch (Exception ignored) {
                // Fall back to the plain camera list below.
            }
        }

        if (back.id == null || front.id == null) {
            for (String id : manager.getCameraIdList()) {
                Integer facing = manager.getCameraCharacteristics(id)
                        .get(CameraCharacteristics.LENS_FACING);
                if (facing == null) continue;
                if (facing == CameraCharacteristics.LENS_FACING_BACK && back.id == null) back.id = id;
                if (facing == CameraCharacteristics.LENS_FACING_FRONT && front.id == null) front.id = id;
            }
        }

        if (back.id == null || front.id == null) {
            setStatus("This phone doesn't have both a front and a back camera this app can use.");
            return false;
        }

        for (Cam c : new Cam[]{back, front}) {
            CameraCharacteristics ch = manager.getCameraCharacteristics(c.id);
            Integer so = ch.get(CameraCharacteristics.SENSOR_ORIENTATION);
            c.sensorOrientation = so == null ? (c.front ? 270 : 90) : so;
            StreamConfigurationMap map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            c.previewSize = pickSize(map == null ? null : map.getOutputSizes(SurfaceTexture.class), SIZE_720);
            Boolean flash = ch.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
            c.hasFlash = flash != null && flash;
            c.fpsRanges = ch.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
            c.afVideo = false;
            int[] af = ch.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
            if (af != null) {
                for (int m : af) {
                    if (m == CameraCharacteristics.CONTROL_AF_MODE_CONTINUOUS_VIDEO) c.afVideo = true;
                }
            }
            c.zoomRange = Build.VERSION.SDK_INT >= 30
                    ? ch.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) : null;
            Float md = ch.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
            c.maxDigitalZoom = md == null ? 1f : md;
            c.activeArray = ch.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
            c.canStabilize = false;
            int[] stab = ch.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES);
            if (stab != null) {
                for (int m : stab) {
                    if (m == CameraCharacteristics.CONTROL_VIDEO_STABILIZATION_MODE_ON) c.canStabilize = true;
                }
            }
        }
        if (!promised) {
            toast("Your phone doesn't say it can run both cameras together. Trying anyway.");
        }
        return true;
    }

    /** The wanted size if offered, otherwise the largest 16:9 size not bigger than it. */
    private static Size pickSize(Size[] sizes, Size want) {
        if (sizes == null) return want;
        Size best = null;
        for (Size s : sizes) {
            if (s.getWidth() == want.getWidth() && s.getHeight() == want.getHeight()) return s;
            boolean wide = s.getWidth() * 9 == s.getHeight() * 16;
            boolean fits = s.getWidth() <= want.getWidth() && s.getHeight() <= want.getHeight();
            if (wide && fits && (best == null || s.getWidth() > best.getWidth())) best = s;
        }
        return best != null ? best : want;
    }

    private static boolean offers(Size[] sizes, Size want) {
        if (sizes == null) return false;
        for (Size s : sizes) {
            if (s.getWidth() == want.getWidth() && s.getHeight() == want.getHeight()) return true;
        }
        return false;
    }

    private void openOne(final Cam cam) {
        try {
            manager.openCamera(cam.id, new CameraDevice.StateCallback() {
                public void onOpened(CameraDevice d) {
                    cam.device = d;
                    if (!previewWanted()) {
                        // The app left the screen while the cameras were starting.
                        opening = false;
                        closeCameras();
                        return;
                    }
                    if (cam == back) {
                        openOne(front);
                    } else {
                        opening = false;
                        startPreview(back);
                        startPreview(front);
                        setStatus("");
                        setButton(true, false);
                        pushTorch();
                        pushZoom();
                        pushStorage();
                    }
                }

                public void onDisconnected(CameraDevice d) {
                    d.close();
                    cam.device = null;
                    if (recording) stopRecordingNow();
                    opening = false;
                    closeCameras();
                    setStatus("Another app took the camera. Close it, then reopen Priv.");
                }

                public void onError(CameraDevice d, int error) {
                    d.close();
                    cam.device = null;
                    if (recording) stopRecordingNow();
                    opening = false;
                    closeCameras();
                    if (cam == front && (error == ERROR_MAX_CAMERAS_IN_USE
                            || error == ERROR_CAMERA_IN_USE)) {
                        setStatus("Sorry, this phone won't let an app use the front and back "
                                + "cameras at the same time.");
                    } else if (error == ERROR_CAMERA_IN_USE || error == ERROR_MAX_CAMERAS_IN_USE) {
                        setStatus("A camera is busy. Close other camera apps, then reopen Priv.");
                    } else {
                        setStatus("The " + cam.name + " camera stopped working (code " + error
                                + "). Reopen Priv to try again.");
                    }
                }
            }, bg);
        } catch (Exception e) {
            opening = false;
            closeCameras();
            setStatus("Couldn't open the " + cam.name + " camera. Close other camera apps and try again.");
        }
    }

    private void closeCameras() {
        for (Cam c : new Cam[]{back, front}) {
            if (c.session != null) {
                try {
                    c.session.close();
                } catch (Exception ignored) {
                }
                c.session = null;
            }
            if (c.device != null) {
                c.device.close();
                c.device = null;
            }
            if (c.previewSurface != null) {
                c.previewSurface.release();
                c.previewSurface = null;
            }
            if (c.drain != null) {
                c.drain.close();
                c.drain = null;
            }
            c.targets.clear();
        }
        torch = false;
        zoom = Prefs.zoom(this);
        pushTorch();
        pushZoom();
        setButton(false, false);
    }

    // ---------------------------------------------------------------- preview

    private Surface previewSurface(Cam cam) {
        if (cam.previewSurface == null) {
            if (cam.st == null) return null;
            cam.st.setDefaultBufferSize(cam.previewSize.getWidth(), cam.previewSize.getHeight());
            cam.previewSurface = new Surface(cam.st);
        }
        return cam.previewSurface;
    }

    private void startPreview(final Cam cam) {
        if (cam.device == null) return;
        final Surface s = previewSurface(cam);
        if (s == null) return;
        try {
            cam.device.createCaptureSession(Arrays.asList(s), new CameraCaptureSession.StateCallback() {
                public void onConfigured(CameraCaptureSession session) {
                    if (cam.device == null || recording || busy) {
                        session.close();
                        return;
                    }
                    cam.session = session;
                    cam.template = CameraDevice.TEMPLATE_PREVIEW;
                    cam.targets.clear();
                    cam.targets.add(s);
                    try {
                        applyRepeating(cam);
                    } catch (Exception ignored) {
                    }
                }

                public void onConfigureFailed(CameraCaptureSession session) {
                    setStatus("The " + cam.name + " camera preview couldn't start.");
                }
            }, bg);
        } catch (Exception e) {
            setStatus("The " + cam.name + " camera preview couldn't start.");
        }
    }

    // ---------------------------------------------------------------- recording

    /** Video sizes (heights) that both cameras can record, biggest first. 720 is always there. */
    static java.util.List<Integer> supportedHeights(Context c) {
        java.util.List<Integer> out = new java.util.ArrayList<Integer>();
        try {
            CameraManager m = (CameraManager) c.getSystemService(Context.CAMERA_SERVICE);
            String backId = null, frontId = null;
            for (String id : m.getCameraIdList()) {
                Integer f = m.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING);
                if (f == null) continue;
                if (f == CameraCharacteristics.LENS_FACING_BACK && backId == null) backId = id;
                if (f == CameraCharacteristics.LENS_FACING_FRONT && frontId == null) frontId = id;
            }
            if (backId != null && frontId != null) {
                StreamConfigurationMap bm = m.getCameraCharacteristics(backId)
                        .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                StreamConfigurationMap fm = m.getCameraCharacteristics(frontId)
                        .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                for (Size z : SIZES) {
                    if (z == SIZE_720) continue;
                    if (bm != null && fm != null && offers(bm.getOutputSizes(MediaRecorder.class), z)
                            && offers(fm.getOutputSizes(MediaRecorder.class), z)) {
                        out.add(z.getHeight());
                    }
                }
            }
        } catch (Exception ignored) {
        }
        out.add(720);
        return out;
    }

    /** The chosen size, or the next smaller one both cameras offer after a failed start. */
    private Size chooseRecordSize() {
        sizeLadder.clear();
        int want = Prefs.resolution(this);
        java.util.List<Integer> ok = supportedHeights(this);
        for (Size z : SIZES) {
            if (z.getHeight() <= want && ok.contains(z.getHeight())) sizeLadder.add(z);
        }
        if (sizeLadder.isEmpty()) sizeLadder.add(SIZE_720);
        return sizeLadder.get(Math.min(sizeStep, sizeLadder.size() - 1));
    }

    static String sizeName(int height) {
        return height == 2160 ? "4K" : height + "p";
    }

    /** Bitrate in megabits per second. Auto picks a high-quality rate for the size and frame rate. */
    private int effectiveMbps() {
        int set = Prefs.mbps(this);
        if (set > 0) return set;
        int h = recordSize == null ? Prefs.resolution(this) : recordSize.getHeight();
        int fps = recFps > 0 ? recFps : Prefs.fps(this);
        int base = h >= 2160 ? 50 : h >= 1440 ? 30 : h >= 1080 ? 20 : 10;
        return fps > 30 ? base * 3 / 2 : base;
    }

    /** What is being recorded right now, like "1080p 30fps", for the record screen. */
    String recordingInfo() {
        if (!recording || recordSize == null) return "";
        return sizeName(recordSize.getHeight()) + " " + recFps + "fps";
    }

    /** A frame rate range that holds exactly this rate, or ends at it; null if none. */
    private static Range<Integer> pickRange(Range<Integer>[] ranges, int fps) {
        if (ranges == null) return null;
        Range<Integer> best = null;
        for (Range<Integer> r : ranges) {
            if (r.getUpper() != fps) continue;
            if (best == null || r.getLower() > best.getLower()) best = r;
        }
        return best;
    }

    /** Picks the frame rate both cameras can do, falling back to 30. */
    private void chooseFps() {
        int want = triedLowerFps ? 30 : Prefs.fps(this);
        Range<Integer> b = pickRange(back.fpsRanges, want);
        Range<Integer> f = pickRange(front.fpsRanges, want);
        if ((b == null || f == null) && want != 30) {
            fallbackNote = "Your phone can't record both cameras at " + want
                    + " frames per second, so Priv is using 30 this time. Your setting stays saved.";
            want = 30;
            b = pickRange(back.fpsRanges, 30);
            f = pickRange(front.fpsRanges, 30);
        }
        recFps = want;
        back.recRange = b;
        front.recRange = f;
    }

    private static boolean hasHevcEncoder() {
        try {
            for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
                if (!info.isEncoder()) continue;
                for (String t : info.getSupportedTypes()) {
                    if (t.equalsIgnoreCase(MediaFormat.MIMETYPE_VIDEO_HEVC)) return true;
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private void startRecording() {
        if (back.device == null || front.device == null) {
            setButton(false, false);
            ui.post(leaveForeground);
            return;
        }
        busy = true;
        setStatus("");
        recordSize = chooseRecordSize();
        fallbackNote = null;
        chooseFps();
        if (triedLowerFps && Prefs.fps(this) > 30) {
            fallbackNote = "Your phone couldn't record both cameras at " + Prefs.fps(this)
                    + " frames per second, so Priv is using 30 this time. Your setting stays saved.";
        }
        if (recordSize.getHeight() < Prefs.resolution(this)) {
            fallbackNote = (fallbackNote == null ? "" : fallbackNote + " ")
                    + "Your phone couldn't record both cameras at " + sizeName(Prefs.resolution(this))
                    + ", so Priv is using " + sizeName(recordSize.getHeight()) + " this time. "
                    + "Your setting stays saved.";
        }
        useHevc = Prefs.hevc(this) && hasHevcEncoder();
        long when = System.currentTimeMillis();
        String stamp = Store.stamp(when);
        saveToVault = Prefs.vault(this);
        back.withAudio = Prefs.sound(this) && hasPerm(Manifest.permission.RECORD_AUDIO);
        front.withAudio = false; // one microphone track is enough; it goes with the back video

        try {
            for (Cam c : new Cam[]{back, front}) {
                if (c.session != null) {
                    c.session.close();
                    c.session = null;
                }
                prepareRecorder(c, stamp, when);
            }
        } catch (Exception e) {
            retryOrAbort("Couldn't get the recorders ready. Try a lower frame rate, "
                    + "resolution or bitrate in Settings.");
            return;
        }

        configuredCount = 0;
        final int myGen = ++gen;
        for (Cam c : new Cam[]{back, front}) {
            if (!createRecordSession(c, myGen)) {
                abortStart("Couldn't start the " + c.name + " camera for recording.");
                return;
            }
        }
    }

    private void prepareRecorder(Cam cam, String stamp, long when) throws Exception {
        String name = "Priv_" + stamp + "_" + cam.name + ".mp4";
        if (saveToVault) {
            cam.file = new File(Store.vaultDir(this), name);
            cam.pfd = ParcelFileDescriptor.open(cam.file, ParcelFileDescriptor.MODE_READ_WRITE
                    | ParcelFileDescriptor.MODE_CREATE | ParcelFileDescriptor.MODE_TRUNCATE);
        } else {
            // The date and time also go into the Gallery's details for the file.
            cam.uri = Store.newGalleryVideo(this, name, when);
            if (cam.uri == null) throw new IllegalStateException("no file");
            cam.pfd = getContentResolver().openFileDescriptor(cam.uri, "rw");
        }

        MediaRecorder r = new MediaRecorder();
        cam.recorder = r;
        if (cam.withAudio) r.setAudioSource(MediaRecorder.AudioSource.CAMCORDER);
        r.setVideoSource(MediaRecorder.VideoSource.SURFACE);
        r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
        r.setOutputFile(cam.pfd.getFileDescriptor());
        r.setMaxFileSize(MAX_FILE_BYTES);
        r.setVideoEncodingBitRate(effectiveMbps() * 1000000);
        r.setVideoFrameRate(recFps);
        r.setVideoSize(recordSize.getWidth(), recordSize.getHeight());
        r.setVideoEncoder(useHevc ? MediaRecorder.VideoEncoder.HEVC : MediaRecorder.VideoEncoder.H264);
        if (cam.withAudio) {
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            r.setAudioEncodingBitRate(128000);
            r.setAudioSamplingRate(44100);
        }
        // The app is held upright (portrait), so the sensor angle is the right turn for the video.
        r.setOrientationHint(cam.sensorOrientation);
        r.setOnInfoListener(new MediaRecorder.OnInfoListener() {
            public void onInfo(MediaRecorder mr, int what, int extra) {
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED
                        || what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) {
                    if (recording && !busy) {
                        stopRecordingNow();
                        setStatus("The videos got very large, so Priv saved them. "
                                + "Tap record to keep going.");
                    }
                }
            }
        });
        r.setOnErrorListener(new MediaRecorder.OnErrorListener() {
            public void onError(MediaRecorder mr, int what, int extra) {
                if (recording && !busy) {
                    stopRecordingNow();
                    setStatus("A recorder had a problem, so Priv stopped and saved what it could.");
                }
            }
        });
        r.prepare();
    }

    private boolean createRecordSession(final Cam cam, final int myGen) {
        final Surface preview = previewSurface(cam);
        final Surface rec = cam.recorder.getSurface();
        List<Surface> outs = new ArrayList<Surface>();
        if (preview != null) outs.add(preview);
        outs.add(rec);
        try {
            cam.device.createCaptureSession(outs, new CameraCaptureSession.StateCallback() {
                public void onConfigured(CameraCaptureSession session) {
                    if (myGen != gen || !busy || cam.device == null) {
                        session.close();
                        return;
                    }
                    cam.session = session;
                    cam.template = CameraDevice.TEMPLATE_RECORD;
                    cam.targets.clear();
                    if (preview != null) cam.targets.add(preview);
                    cam.targets.add(rec);
                    try {
                        applyRepeating(cam);
                    } catch (Exception e) {
                        abortStart("Couldn't start the " + cam.name + " camera for recording.");
                        return;
                    }
                    configuredCount++;
                    if (configuredCount == 2) beginBoth();
                }

                public void onConfigureFailed(CameraCaptureSession session) {
                    if (myGen != gen || !busy) return;
                    retryOrAbort("This phone couldn't record from both cameras at once.");
                }
            }, bg);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Tries again with a lower frame rate, then a lower resolution, before giving up. */
    private void retryOrAbort(String message) {
        if (recFps > 30 && !triedLowerFps) {
            // Many phones can't run both cameras at 60 fps. Try 30.
            gen++;
            cleanUpRecorders(false);
            triedLowerFps = true;
            startRecording();
        } else if (sizeStep + 1 < sizeLadder.size()) {
            // Some phones can't record two big videos at once. Try the next size down.
            gen++;
            cleanUpRecorders(false);
            sizeStep++;
            startRecording();
        } else {
            abortStart(message);
        }
    }

    /** Both cameras are streaming into their recorders: start both files together. */
    private void beginBoth() {
        try {
            back.recorder.start();
            front.recorder.start();
        } catch (Exception e) {
            abortStart("Recording couldn't start.");
            return;
        }
        startedAt = SystemClock.elapsedRealtime();
        recording = true;
        busy = false;
        wakeLock.acquire();
        sRecording = true;
        QuickTile.refresh(this);
        stopReason = null;
        bg.removeCallbacks(watch);
        bg.removeCallbacks(timeUp);
        bg.post(watch);
        int mins = Prefs.autoStopMin(this);
        if (mins > 0) bg.postDelayed(timeUp, mins * 60000L);
        final long wallStart = System.currentTimeMillis();
        ui.post(new Runnable() {
            public void run() {
                if (inForeground) {
                    getSystemService(NotificationManager.class)
                            .notify(NOTIF_ID, buildNotification(wallStart));
                }
            }
        });
        setButton(true, true);
        String note = fallbackNote == null ? "" : fallbackNote;
        if (Prefs.sound(this) && !back.withAudio) {
            note = (note + " Recording without sound (microphone permission is off).").trim();
        }
        if (Prefs.hevc(this) && !useHevc) {
            note = (note + " Your phone can't make H.265 videos, so Priv is using H.264.").trim();
        }
        if (note.length() > 0) setStatus(note);
        if (!previewWanted()) {
            // The app left the screen while recording was starting.
            if (fgFlag) {
                reconfigure(back);
                reconfigure(front);
            } else {
                stopRecordingNow();
            }
        }
    }

    /**
     * Rebuilds a camera's session while recording: with the preview when the app
     * is showing, recorder only when it isn't. The recording itself keeps going.
     */
    private void reconfigure(final Cam cam) {
        if (cam.device == null || cam.recorder == null) {
            switchDone();
            return;
        }
        final Surface preview = cam.st != null ? previewSurface(cam) : null;
        final Surface old = preview == null ? cam.previewSurface : null;
        if (preview == null) cam.previewSurface = null;
        // With no screen to show, a hidden stand-in takes the preview's place, so the
        // camera keeps the same setup it records well with. Without it, some phones
        // send the recorder garbled (green) frames once the screen turns off.
        ImageReader drain = null;
        if (preview == null && !cam.skipDrain) {
            if (cam.drain == null) cam.drain = newDrain(cam.previewSize);
            drain = cam.drain;
        }
        final ImageReader oldDrain = drain == null ? cam.drain : null;
        if (drain == null) cam.drain = null;
        final Surface stand = drain == null ? null : drain.getSurface();
        final Surface rec = cam.recorder.getSurface();
        final List<Surface> outs = new ArrayList<Surface>();
        if (preview != null) outs.add(preview);
        if (stand != null) outs.add(stand);
        outs.add(rec);
        if (cam.session != null) {
            try {
                cam.session.stopRepeating();
            } catch (Exception ignored) {
            }
        }
        final int myCfg = ++cam.cfg;
        try {
            cam.device.createCaptureSession(outs, new CameraCaptureSession.StateCallback() {
                public void onConfigured(CameraCaptureSession session) {
                    if (myCfg != cam.cfg || cam.device == null || !recording) {
                        session.close();
                        releaseOld(old, oldDrain);
                        switchDone();
                        return;
                    }
                    cam.session = session;
                    cam.template = CameraDevice.TEMPLATE_RECORD;
                    cam.targets.clear();
                    cam.targets.addAll(outs);
                    try {
                        applyRepeating(cam);
                    } catch (Exception e) {
                        releaseOld(null, oldDrain);
                        switchFailed(old);
                        return;
                    }
                    releaseOld(old, oldDrain);
                    switchDone();
                }

                public void onConfigureFailed(CameraCaptureSession session) {
                    if (myCfg != cam.cfg) {
                        releaseOld(old, oldDrain);
                        switchDone();
                        return;
                    }
                    if (stand != null && recording) {
                        // The phone refused the stand-in. Record without it instead.
                        cam.skipDrain = true;
                        if (cam.drain != null) {
                            cam.drain.close();
                            cam.drain = null;
                        }
                        releaseOld(old, oldDrain);
                        reconfigure(cam);
                        return;
                    }
                    releaseOld(null, oldDrain);
                    switchFailed(old);
                }
            }, bg);
        } catch (Exception e) {
            releaseOld(null, oldDrain);
            switchFailed(old);
        }
    }

    private void releaseOld(Surface old, ImageReader oldDrain) {
        if (old != null) old.release();
        if (oldDrain != null) oldDrain.close();
    }

    /** A hidden image catcher the size of the preview that throws every frame away. */
    private ImageReader newDrain(Size size) {
        ImageReader r;
        try {
            r = ImageReader.newInstance(size.getWidth(), size.getHeight(), ImageFormat.PRIVATE, 4,
                    HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE);
        } catch (Exception e) {
            r = ImageReader.newInstance(size.getWidth(), size.getHeight(), ImageFormat.YUV_420_888, 4);
        }
        r.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
            public void onImageAvailable(ImageReader reader) {
                try {
                    Image img = reader.acquireLatestImage();
                    if (img != null) img.close();
                } catch (Exception ignored) {
                }
            }
        }, bg);
        return r;
    }

    private void switchFailed(Surface old) {
        if (old != null) old.release();
        if (recording && !busy) {
            stopRecordingNow();
            setStatus("Priv couldn't keep recording in the background, so it saved the videos.");
        }
        switchDone();
    }

    private void switchDone() {
        if (switchLatch != null && --switchLeft <= 0) {
            switchLatch.countDown();
            switchLatch = null;
        }
    }

    private void abortStart(String message) {
        gen++;
        cleanUpRecorders(false);
        busy = false;
        recording = false;
        sRecording = false;
        QuickTile.refresh(this);
        bg.removeCallbacks(watch);
        bg.removeCallbacks(timeUp);
        setStatus(message);
        ui.post(leaveForeground);
        if (previewWanted()) {
            startPreview(back);
            startPreview(front);
            setButton(back.device != null && front.device != null, false);
        } else {
            closeCameras();
        }
    }

    /** Stops both recorders and saves the files. Runs on the background thread. */
    private void stopRecordingNow() {
        busy = true;
        recording = false;
        for (Cam c : new Cam[]{back, front}) {
            if (c.session != null) {
                try {
                    c.session.stopRepeating();
                } catch (Exception ignored) {
                }
            }
        }
        int saved = cleanUpRecorders(true);
        for (Cam c : new Cam[]{back, front}) {
            if (c.session != null) {
                try {
                    c.session.close();
                } catch (Exception ignored) {
                }
                c.session = null;
            }
            if (c.drain != null) {
                c.drain.close();
                c.drain = null;
            }
        }
        busy = false;
        sRecording = false;
        QuickTile.refresh(this);
        bg.removeCallbacks(watch);
        bg.removeCallbacks(timeUp);
        if (wakeLock.isHeld()) wakeLock.release();
        ui.post(leaveForeground);
        String where = saveToVault ? "the vault" : FOLDER;
        if (stopReason != null) {
            setStatus(stopReason);
            toast(stopReason);
            stopReason = null;
        } else if (saved == 2) {
            toast("Saved 2 videos in " + where + ".");
        } else if (saved == 1) {
            toast("Saved 1 video in " + where + ". The other one was too short or failed.");
        } else {
            toast("Nothing was saved. Record for at least a second.");
        }
        if (previewWanted() && back.device != null && front.device != null) {
            startPreview(back);
            startPreview(front);
            setButton(true, false);
        } else {
            closeCameras();
        }
    }

    /**
     * Stops and releases both recorders. When keep is true, finished files are
     * published to the gallery; failed or unwanted files are deleted.
     * Returns how many files were kept.
     */
    private int cleanUpRecorders(boolean keep) {
        int kept = 0;
        ContentResolver cr = getContentResolver();
        for (Cam c : new Cam[]{back, front}) {
            boolean ok = false;
            if (c.recorder != null) {
                if (keep) {
                    try {
                        c.recorder.stop();
                        ok = true;
                    } catch (Exception ignored) {
                        // stop() fails when almost nothing was recorded
                    }
                }
                try {
                    c.recorder.reset();
                    c.recorder.release();
                } catch (Exception ignored) {
                }
                c.recorder = null;
            }
            if (c.pfd != null) {
                try {
                    c.pfd.close();
                } catch (Exception ignored) {
                }
                c.pfd = null;
            }
            if (c.uri != null) {
                try {
                    if (ok) {
                        ContentValues v = new ContentValues();
                        v.put(MediaStore.MediaColumns.IS_PENDING, 0);
                        cr.update(c.uri, v, null, null);
                        kept++;
                    } else {
                        cr.delete(c.uri, null, null);
                    }
                } catch (Exception ignored) {
                }
                c.uri = null;
            }
            if (c.file != null) {
                if (ok) kept++;
                else c.file.delete();
                c.file = null;
            }
        }
        return kept;
    }
}
