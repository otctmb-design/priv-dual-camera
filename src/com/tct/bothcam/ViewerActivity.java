package com.tct.bothcam;

import android.app.Activity;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.MediaController;
import android.widget.VideoView;

import java.io.File;

/** Plays a vault video or shows a vault photo inside Priv, so no other app sees it. */
public class ViewerActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (Prefs.hide(this)) getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        setContentView(root);

        String name = getIntent().getStringExtra("name");
        if (name == null || name.contains("/") || name.contains("..")) {
            finish();
            return;
        }
        File f = new File(Store.vaultDir(this), name);
        if (!f.isFile()) {
            finish();
            return;
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER);
        if (name.endsWith(".jpg")) {
            ImageView img = new ImageView(this);
            img.setAdjustViewBounds(true);
            img.setImageBitmap(BitmapFactory.decodeFile(f.getPath()));
            root.addView(img, lp);
        } else {
            VideoView v = new VideoView(this);
            MediaController mc = new MediaController(this);
            mc.setAnchorView(v);
            v.setMediaController(mc);
            v.setVideoURI(Uri.fromFile(f));
            root.addView(v, lp);
            v.start();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (Prefs.fingerprint(this) && !isChangingConfigurations()) finish();
    }
}
