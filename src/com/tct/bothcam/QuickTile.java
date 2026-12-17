package com.tct.bothcam;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * The Priv button in the pull-down menu. Tap to open Priv and start recording,
 * tap again to stop and save.
 */
public class QuickTile extends TileService {

    static void refresh(Context c) {
        try {
            TileService.requestListeningState(c, new ComponentName(c, QuickTile.class));
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onStartListening() {
        Tile t = getQsTile();
        if (t == null) return;
        t.setState(CamService.sRecording ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        t.setLabel("Priv");
        if (Build.VERSION.SDK_INT >= 29) t.setSubtitle(CamService.sRecording ? "Tap to stop" : "Tap to start");
        t.updateTile();
    }

    @Override
    public void onClick() {
        if (CamService.sRecording) {
            // Priv is already running in the foreground, so it may take this.
            try {
                startService(new Intent(this, CamService.class).setAction(CamService.ACTION_STOP));
            } catch (Exception ignored) {
            }
            return;
        }
        final Intent open = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(MainActivity.EXTRA_START, true);
        Runnable go = new Runnable() {
            public void run() {
                if (Build.VERSION.SDK_INT >= 34) {
                    PendingIntent pi = PendingIntent.getActivity(QuickTile.this, 2, open,
                            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
                    startActivityAndCollapse(pi);
                } else {
                    startActivityAndCollapse(open);
                }
            }
        };
        if (isLocked() && !Prefs.lockScreen(this)) {
            unlockAndRun(go);
        } else {
            go.run();
        }
    }
}
