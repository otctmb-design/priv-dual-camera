package com.tct.bothcam;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityManager;
import android.graphics.Bitmap;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.widget.Toast;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.TextureView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Priv: records the back and front cameras at the same time.
 * This screen shows the two previews and the buttons; CamService does the
 * camera work, so a recording keeps going after you leave the app or lock the
 * phone. Videos are saved only on this phone, in Movies/Priv. The app has
 * no internet permission, no accounts and no analytics, and it never asks for
 * or stores the phone's lock code.
 */
public class MainActivity extends Activity implements CamService.Listener {

    private static final int REQ_PERMS = 7;
    /** Set by the pull-down button: start recording as soon as the cameras are ready. */
    static final String EXTRA_START = "start";
    private static final String NOTIF_PERM = "android.permission.POST_NOTIFICATIONS";

    private CamService svc;
    private boolean bound;
    private boolean started;
    private boolean askedPerms;
    private final Handler ui = new Handler(Looper.getMainLooper());

    // Views
    private FrameLayout root;
    private TextureView backView;
    private TextureView frontView;
    private TextView statusText;
    private TextView timerText;
    private TextView gear;
    private TextView flash;
    private TextView vaultBtn;
    private TextView photoBtn;
    private TextView zoomText;
    private TextView storageText;
    private boolean startWhenReady;
    private boolean zoomAvail;
    private float zoomNow = 1f;
    private boolean scaling;
    private LinearLayout bottomBar;
    private RecordButton recordButton;
    private boolean frontIsBig;
    private int screenW;
    private long startedAt;
    private boolean showTimer;

    private final ServiceConnection conn = new ServiceConnection() {
        public void onServiceConnected(ComponentName name, IBinder binder) {
            svc = ((CamService.LocalBinder) binder).get();
            svc.setListener(MainActivity.this);
            tryAttach();
        }

        public void onServiceDisconnected(ComponentName name) {
            svc = null;
        }
    };

    // ---------------------------------------------------------------- lifecycle

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);
        setShowWhenLocked(Prefs.lockScreen(this));
        buildUi();
        startWhenReady = getIntent() != null && getIntent().getBooleanExtra(EXTRA_START, false);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent != null && intent.getBooleanExtra(EXTRA_START, false)) {
            startWhenReady = true;
            if (recordButton.isEnabled() && svc != null && !CamService.sRecording) {
                startWhenReady = false;
                recordButton.setEnabled(false);
                svc.toggleRecording();
            }
        }
    }

    /** Blocks screenshots and blanks the recent-apps picture, when that setting is on. */
    private void applyPrivacy() {
        if (Prefs.hide(this)) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
        }
        try {
            ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            for (ActivityManager.AppTask t : am.getAppTasks()) {
                t.setExcludeFromRecents(Prefs.hide(this));
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        // Picks up a change made on the settings screen.
        setShowWhenLocked(Prefs.lockScreen(this));
        applyPrivacy();
        List<String> missing = missingPerms();
        if (!missing.isEmpty() && !askedPerms) {
            askedPerms = true;
            if (missing.contains(NOTIF_PERM)) {
                Prefs.get(this).edit().putBoolean("asked_notif", true).apply();
            }
            requestPermissions(missing.toArray(new String[0]), REQ_PERMS);
            if (!hasPerm(Manifest.permission.CAMERA)) {
                statusText.setText("Tap Allow so the app can use the cameras.");
            }
        }
        if (hasPerm(Manifest.permission.CAMERA)) bindToService();
    }

    @Override
    protected void onStop() {
        started = false;
        showTimer = false;
        if (svc != null) {
            // A recording carries on in the background; otherwise the cameras close.
            svc.detachPreview();
            svc.setListener(null);
        }
        if (bound) {
            unbindService(conn);
            bound = false;
        }
        svc = null;
        super.onStop();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        if (requestCode != REQ_PERMS) return;
        if (hasPerm(Manifest.permission.CAMERA)) {
            if (started) bindToService();
        } else {
            statusText.setText("The camera permission is off. Open your phone's Settings, then Apps, "
                    + "then Priv, then Permissions, and turn on Camera.");
        }
    }

    private List<String> missingPerms() {
        List<String> out = new ArrayList<String>();
        if (!hasPerm(Manifest.permission.CAMERA)) out.add(Manifest.permission.CAMERA);
        if (!hasPerm(Manifest.permission.RECORD_AUDIO)) out.add(Manifest.permission.RECORD_AUDIO);
        // Lets Android show the "recording" notification with its Stop button. Asked once.
        if (Build.VERSION.SDK_INT >= 33 && !hasPerm(NOTIF_PERM)
                && (!out.isEmpty() || !Prefs.get(this).getBoolean("asked_notif", false))) {
            out.add(NOTIF_PERM);
        }
        return out;
    }

    private boolean hasPerm(String p) {
        return checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED;
    }

    private void bindToService() {
        if (bound) return;
        bound = bindService(new Intent(this, CamService.class), conn, Context.BIND_AUTO_CREATE);
    }

    private void tryAttach() {
        if (svc == null || !started) return;
        if (!backView.isAvailable() || !frontView.isAvailable()) return;
        svc.attachPreview(backView.getSurfaceTexture(), frontView.getSurfaceTexture());
    }

    // ---------------------------------------------------------------- what the service tells us

    public void onStatus(String text) {
        statusText.setText(text);
    }

    public void onTorch(boolean available, boolean on) {
        flash.setVisibility(available ? View.VISIBLE : View.INVISIBLE);
        flash.setTextColor(on ? Color.rgb(255, 214, 0) : Color.WHITE);
        flash.setAlpha(on ? 1f : 0.6f);
        flash.setContentDescription(on ? "Turn flash off" : "Turn flash on");
    }

    public void onStorage(String text) {
        storageText.setText(text == null ? "" : text);
    }

    public void onZoom(boolean available, float zoom) {
        zoomAvail = available;
        zoomNow = zoom;
        zoomText.setVisibility(available ? View.VISIBLE : View.INVISIBLE);
        zoomText.setText(String.format(Locale.US, "%.1fx", zoom));
    }

    public void onButtons(boolean enabled, boolean recording, long since) {
        if (enabled && !recording && startWhenReady && svc != null) {
            // Opened from the pull-down button: start right away.
            startWhenReady = false;
            recordButton.setEnabled(false);
            svc.toggleRecording();
            return;
        }
        photoBtn.setEnabled(enabled || recording);
        photoBtn.setAlpha(enabled || recording ? 1f : 0.4f);
        recordButton.setEnabled(enabled);
        recordButton.setRecording(recording);
        startedAt = since;
        boolean wasShowing = showTimer;
        showTimer = recording;
        if (recording && !wasShowing) {
            ui.post(tick);
        } else if (!recording) {
            timerText.setText(" ");
        }
    }

    // ---------------------------------------------------------------- UI

    private void buildUi() {
        frontIsBig = Prefs.frontBig(this);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        screenW = dm.widthPixels;

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        backView = new TextureView(this);
        frontView = new TextureView(this);
        root.addView(backView);
        root.addView(frontView);

        View.OnClickListener swap = new View.OnClickListener() {
            public void onClick(View v) {
                if ((v == frontView && !frontIsBig) || (v == backView && frontIsBig)) {
                    frontIsBig = !frontIsBig;
                    Prefs.set(MainActivity.this, Prefs.FRONT_BIG, frontIsBig);
                    applyLayout();
                }
            }
        };
        backView.setOnClickListener(swap);
        frontView.setOnClickListener(swap);

        // Pinch the back camera's picture to zoom. A plain tap still swaps the pictures.
        final ScaleGestureDetector pinch = new ScaleGestureDetector(this,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    public boolean onScaleBegin(ScaleGestureDetector d) {
                        scaling = true;
                        return zoomAvail;
                    }

                    public boolean onScale(ScaleGestureDetector d) {
                        if (svc == null || !zoomAvail) return false;
                        zoomNow = Math.max(1f, zoomNow * d.getScaleFactor());
                        svc.setZoom(zoomNow);
                        return true;
                    }
                });
        backView.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, MotionEvent e) {
                pinch.onTouchEvent(e);
                if (e.getActionMasked() == MotionEvent.ACTION_DOWN) scaling = false;
                if (e.getPointerCount() > 1) scaling = true;
                if (e.getActionMasked() == MotionEvent.ACTION_UP && !scaling) v.performClick();
                return true;
            }
        });

        TextureView.SurfaceTextureListener listener = new TextureView.SurfaceTextureListener() {
            public void onSurfaceTextureAvailable(SurfaceTexture s, int w, int h) {
                tryAttach();
            }

            public void onSurfaceTextureSizeChanged(SurfaceTexture s, int w, int h) {
            }

            public boolean onSurfaceTextureDestroyed(SurfaceTexture s) {
                if (svc != null) svc.detachPreview();
                return true;
            }

            public void onSurfaceTextureUpdated(SurfaceTexture s) {
            }
        };
        backView.setSurfaceTextureListener(listener);
        frontView.setSurfaceTextureListener(listener);

        statusText = new TextView(this);
        statusText.setTextColor(Color.WHITE);
        statusText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        statusText.setShadowLayer(6, 0, 0, Color.BLACK);
        statusText.setPadding(dp(16), dp(16), dp(16), dp(16));
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(
                screenW * 2 / 3, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        sp.topMargin = dp(24);
        root.addView(statusText, sp);

        LinearLayout bottom = new LinearLayout(this);
        bottomBar = bottom;
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setGravity(Gravity.CENTER_HORIZONTAL);

        timerText = new TextView(this);
        timerText.setTextColor(Color.WHITE);
        timerText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        timerText.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        timerText.setShadowLayer(6, 0, 0, Color.BLACK);
        timerText.setGravity(Gravity.CENTER);
        timerText.setText(" ");
        bottom.addView(timerText);

        storageText = new TextView(this);
        storageText.setTextColor(Color.WHITE);
        storageText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        storageText.setShadowLayer(6, 0, 0, Color.BLACK);
        storageText.setGravity(Gravity.CENTER);
        bottom.addView(storageText);

        recordButton = new RecordButton(this);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(84), dp(84));
        bp.topMargin = dp(8);
        bottom.addView(recordButton, bp);
        recordButton.setEnabled(false);
        recordButton.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (svc == null) return;
                recordButton.setEnabled(false);
                svc.toggleRecording();
            }
        });

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin = dp(36);
        root.addView(bottom, lp);

        // Settings button in the bottom left corner.
        gear = new TextView(this);
        gear.setText("\u2699");
        gear.setTextColor(Color.WHITE);
        gear.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30);
        gear.setShadowLayer(6, 0, 0, Color.BLACK);
        gear.setGravity(Gravity.CENTER);
        gear.setContentDescription("Settings");
        gear.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Auth.check(MainActivity.this, "Open Priv settings", new Runnable() {
                    public void run() {
                        startActivity(new Intent(MainActivity.this, SettingsActivity.class));
                    }
                });
            }
        });
        FrameLayout.LayoutParams gp = new FrameLayout.LayoutParams(dp(64), dp(64),
                Gravity.BOTTOM | Gravity.START);
        gp.leftMargin = dp(20);
        gp.bottomMargin = dp(46);
        root.addView(gear, gp);

        // Flash (back light) button in the bottom right corner. Hidden until the
        // back camera is open, and on phones without a light.
        flash = new TextView(this);
        flash.setText("\u26A1\uFE0E");
        flash.setTextColor(Color.WHITE);
        flash.setAlpha(0.6f);
        flash.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30);
        flash.setShadowLayer(6, 0, 0, Color.BLACK);
        flash.setGravity(Gravity.CENTER);
        flash.setContentDescription("Turn flash on");
        flash.setVisibility(View.INVISIBLE);
        flash.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (svc != null) svc.toggleTorch();
            }
        });
        FrameLayout.LayoutParams fp = new FrameLayout.LayoutParams(dp(64), dp(64),
                Gravity.BOTTOM | Gravity.END);
        fp.rightMargin = dp(20);
        fp.bottomMargin = dp(46);
        root.addView(flash, fp);

        // Vault button above the settings button.
        vaultBtn = makeCornerButton("\u25A4", "Open your saved videos and photos");
        vaultBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Auth.check(MainActivity.this, "Open your Priv videos", new Runnable() {
                    public void run() {
                        startActivity(new Intent(MainActivity.this, VaultActivity.class));
                    }
                });
            }
        });
        FrameLayout.LayoutParams vp = new FrameLayout.LayoutParams(dp(64), dp(64),
                Gravity.BOTTOM | Gravity.START);
        vp.leftMargin = dp(20);
        vp.bottomMargin = dp(118);
        root.addView(vaultBtn, vp);

        // Photo button above the flash button: one picture from each camera.
        photoBtn = makeCornerButton("\u25C9", "Take a photo with both cameras");
        photoBtn.setEnabled(false);
        photoBtn.setAlpha(0.4f);
        photoBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                takePhotos();
            }
        });
        FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(dp(64), dp(64),
                Gravity.BOTTOM | Gravity.END);
        pp.rightMargin = dp(20);
        pp.bottomMargin = dp(118);
        root.addView(photoBtn, pp);

        // Zoom level, shown on the back camera's side.
        zoomText = new TextView(this);
        zoomText.setTextColor(Color.WHITE);
        zoomText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        zoomText.setShadowLayer(6, 0, 0, Color.BLACK);
        zoomText.setText("1.0x");
        zoomText.setVisibility(View.INVISIBLE);
        zoomText.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                zoomNow = 1f;
                if (svc != null) svc.setZoom(1f);
            }
        });
        FrameLayout.LayoutParams zp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        zp.bottomMargin = dp(200);
        root.addView(zoomText, zp);

        applyLayout();
        setContentView(root);
    }

    /** Big preview fills the width (9:16), small preview sits in the top right corner. */
    private void applyLayout() {
        int bigW = screenW;
        int bigH = screenW * 16 / 9;
        FrameLayout.LayoutParams big = new FrameLayout.LayoutParams(bigW, bigH, Gravity.CENTER);
        int smallW = screenW / 3;
        int smallH = smallW * 16 / 9;
        FrameLayout.LayoutParams small = new FrameLayout.LayoutParams(smallW, smallH,
                Gravity.TOP | Gravity.END);
        small.topMargin = dp(24);
        small.rightMargin = dp(12);
        TextureView bigView = frontIsBig ? frontView : backView;
        TextureView smallView = frontIsBig ? backView : frontView;
        bigView.setLayoutParams(big);
        smallView.setLayoutParams(small);
        // Keep the small preview above the big one, and the controls above both.
        // (bringToFront reorders without detaching, so the previews keep running.)
        smallView.bringToFront();
        if (statusText != null) statusText.bringToFront();
        if (bottomBar != null) bottomBar.bringToFront();
        if (gear != null) gear.bringToFront();
        if (flash != null) flash.bringToFront();
        if (vaultBtn != null) vaultBtn.bringToFront();
        if (photoBtn != null) photoBtn.bringToFront();
        if (zoomText != null) zoomText.bringToFront();
        root.requestLayout();
        root.invalidate();
    }

    private TextView makeCornerButton(String symbol, String description) {
        TextView t = new TextView(this);
        t.setText(symbol);
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30);
        t.setShadowLayer(6, 0, 0, Color.BLACK);
        t.setGravity(Gravity.CENTER);
        t.setContentDescription(description);
        return t;
    }

    /** Saves a picture from each live camera view, with the date and time in the file details. */
    private void takePhotos() {
        if (!backView.isAvailable() || !frontView.isAvailable()) return;
        final Bitmap b = backView.getBitmap(720, 1280);
        final Bitmap f = frontView.getBitmap(720, 1280);
        final long when = System.currentTimeMillis();
        final String stamp = Store.stamp(when);
        final android.content.Context app = getApplicationContext();
        photoBtn.animate().alpha(0.2f).setDuration(80).withEndAction(new Runnable() {
            public void run() {
                photoBtn.animate().alpha(1f).setDuration(120);
            }
        });
        new Thread(new Runnable() {
            public void run() {
                int saved = 0;
                if (b != null && Store.savePhoto(app, b, "Priv_" + stamp + "_back.jpg", when)) saved++;
                if (f != null && Store.savePhoto(app, f, "Priv_" + stamp + "_front.jpg", when)) saved++;
                final int n = saved;
                ui.post(new Runnable() {
                    public void run() {
                        String where = Prefs.vault(app) ? "the vault" : Store.PHOTO_FOLDER;
                        if (Prefs.popups(app)) {
                            Toast.makeText(app, n == 0 ? "The photos didn't save."
                                    : "Saved " + n + " photo" + (n == 1 ? "" : "s") + " in " + where + ".",
                                    Toast.LENGTH_SHORT).show();
                        }
                    }
                });
            }
        }).start();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private final Runnable tick = new Runnable() {
        public void run() {
            if (!showTimer) {
                timerText.setText(" ");
                return;
            }
            long s = (SystemClock.elapsedRealtime() - startedAt) / 1000;
            String info = svc == null ? "" : svc.recordingInfo();
            timerText.setText(String.format(Locale.US, "\u25CF REC  %02d:%02d", s / 60, s % 60)
                    + (info.length() > 0 ? "  " + info : ""));
            ui.postDelayed(this, 500);
        }
    };

    // ---------------------------------------------------------------- record button

    /** A round record button: red dot to start, red square to stop. */
    private static class RecordButton extends View {
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box = new RectF();
        private boolean rec;

        RecordButton(Context c) {
            super(c);
            ring.setStyle(Paint.Style.STROKE);
            ring.setColor(Color.WHITE);
            fill.setColor(Color.rgb(230, 40, 50));
            setClickable(true);
            setContentDescription("Record");
        }

        void setRecording(boolean r) {
            rec = r;
            setContentDescription(r ? "Stop recording" : "Record");
            invalidate();
        }

        @Override
        public void setEnabled(boolean e) {
            super.setEnabled(e);
            setAlpha(e ? 1f : 0.4f);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            float r = Math.min(w, h) / 2f;
            float stroke = r * 0.12f;
            ring.setStrokeWidth(stroke);
            canvas.drawCircle(w / 2f, h / 2f, r - stroke / 2f, ring);
            if (rec) {
                float s = r * 0.42f;
                box.set(w / 2f - s, h / 2f - s, w / 2f + s, h / 2f + s);
                canvas.drawRoundRect(box, s * 0.25f, s * 0.25f, fill);
            } else {
                canvas.drawCircle(w / 2f, h / 2f, r * 0.72f, fill);
            }
        }
    }
}
