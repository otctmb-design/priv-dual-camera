package com.tct.bothcam;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.Toast;
import android.widget.CompoundButton;
import android.content.res.ColorStateList;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import java.util.List;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

/** A simple settings screen: switches and a few choices. */
public class SettingsActivity extends Activity {

    private CompoundButton.OnCheckedChangeListener fpListener;

    @Override
    protected void onStop() {
        super.onStop();
        // With the fingerprint lock on, leaving this screen locks it again.
        if (Prefs.fingerprint(this) && !isChangingConfigurations()) finish();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);
        if (Prefs.hide(this)) getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);

        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(20), dp(28), dp(20), dp(20));
        list.setBackgroundColor(Color.BLACK);

        TextView title = new TextView(this);
        title.setText("Settings");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(0, 0, 0, dp(20));
        list.addView(title);

        addRow(list, "Pop-up messages",
                "Short messages at the bottom of the screen, like \"Saved 2 videos\".",
                Prefs.POPUPS, Prefs.popups(this));
        addRow(list, "Use on the lock screen",
                "Open Priv and start or stop recording without unlocking your phone. "
                        + "Your photos, other apps and these settings stay locked.",
                Prefs.LOCK_SCREEN, Prefs.lockScreen(this));

        addHeader(list, "Privacy");
        addRow(list, "Private vault",
                "New videos and photos stay inside Priv and don't show in your Gallery. "
                        + "Open them with the vault button. Warning: uninstalling Priv deletes "
                        + "the vault, so move anything you want to keep to the Gallery first.",
                Prefs.VAULT, Prefs.vault(this));
        final Switch fp = addRow(list, "Fingerprint lock",
                "Asks for your fingerprint (or face) before opening the vault or these settings. "
                        + "Priv never asks for your phone's PIN or password.",
                Prefs.FINGERPRINT, Prefs.fingerprint(this));
        fpListener = new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(final CompoundButton b, boolean checked) {
                if (!checked) {
                    Prefs.set(SettingsActivity.this, Prefs.FINGERPRINT, false);
                    return;
                }
                if (!Auth.available(SettingsActivity.this)) {
                    b.setChecked(false);
                    Toast.makeText(SettingsActivity.this,
                            "Add a fingerprint in your phone's settings first.", Toast.LENGTH_LONG).show();
                    return;
                }
                // Only turns on after one fingerprint check works.
                b.setChecked(false);
                Auth.ask(SettingsActivity.this, "Turn on the fingerprint lock", new Runnable() {
                    public void run() {
                        Prefs.set(SettingsActivity.this, Prefs.FINGERPRINT, true);
                        b.setOnCheckedChangeListener(null);
                        b.setChecked(true);
                        b.setOnCheckedChangeListener(fpListener);
                    }
                });
            }
        };
        fp.setOnCheckedChangeListener(fpListener);
        addRow(list, "Hide from recent apps and screenshots",
                "Priv's screens show blank in the recent-apps list and can't be captured "
                        + "in screenshots or screen recordings.",
                Prefs.HIDE, Prefs.hide(this));

        addHeader(list, "Auto-stop");
        addChoice(list, "Stop recording after",
                "Saves and stops on its own after this long. Off records until you stop it.",
                Prefs.AUTO_STOP_MIN, Prefs.autoStopMin(this),
                new int[]{0, 10, 30, 60}, new String[]{"Off", "10 min", "30 min", "60 min"});
        addRow(list, "Stop when battery or space is low",
                "Saves and stops when the battery reaches 5% or less than 300 MB of space is left.",
                Prefs.LOW_STOP, Prefs.lowStop(this));

        addHeader(list, "Video");
        addRow(list, "Record sound",
                "Turn off to save videos with no sound.",
                Prefs.SOUND, Prefs.sound(this));
        List<Integer> heights = CamService.supportedHeights(this);
        int[] resValues = new int[heights.size()];
        String[] resNames = new String[heights.size()];
        for (int k = 0; k < heights.size(); k++) {
            // Smallest first, left to right.
            int h = heights.get(heights.size() - 1 - k);
            resValues[k] = h;
            resNames[k] = CamService.sizeName(h);
        }
        addChoice(list, "Resolution",
                "Higher is sharper and makes bigger files. Only sizes both of your cameras can "
                        + "record are shown. If your phone can't do your pick with both cameras at "
                        + "once, Priv uses the next size down for that video and keeps your setting.",
                Prefs.RESOLUTION, Prefs.resolution(this), resValues, resNames);
        addChoice(list, "Frame rate",
                "Frames per second. 60 is smoother, but many phones can't do it with both "
                        + "cameras at once. If yours can't, Priv uses 30 and tells you.",
                Prefs.FPS, Prefs.fps(this),
                new int[]{24, 30, 60}, new String[]{"24", "30", "60"});
        addChoice(list, "Bitrate",
                "How much detail each second keeps, in megabits per second. Auto picks a high "
                        + "rate for your resolution and frame rate (20 for 1080p, 50 for 4K). "
                        + "Higher looks better and makes bigger files.",
                Prefs.MBPS, Prefs.mbps(this),
                new int[]{0, 10, 20, 40, 80}, new String[]{"Auto", "10", "20", "40", "80"});
        addRow(list, "Steady video",
                "Smooths out shaky hands, if your phone supports it. The picture is cropped a little.",
                Prefs.STABILIZE, Prefs.stabilize(this));
        addRow(list, "Smaller files (H.265)",
                "About half the size at the same quality. Some older computers and editors "
                        + "can't open these files.",
                Prefs.HEVC, Prefs.hevc(this));

        TextView note = new TextView(this);
        note.setText("Recording keeps going when you leave the app or lock the screen. "
                + "Android shows a notification and a green camera dot while it records. "
                + "Tap Stop in the notification, or the red button in the app, to save.\n\n"
                + "The flash button on the record screen turns the back light on or off, "
                + "even while recording.\n\n"
                + "Your settings are saved on the phone and stay the same every time you open Priv. "
                + "New video settings apply the next time you start recording. While recording, "
                + "the size and frame rate in use show next to the timer.\n\n"
                + "Pinch the back camera's picture to zoom. Tap the zoom number to go back to 1x.\n\n"
                + "Videos and photos are saved only on this phone: in the vault, or in "
                + "Movies/Priv and Pictures/Priv when the vault is off. The date and time are "
                + "saved in each file's details.\n\n"
                + "Swipe down from the top of the screen, tap the pencil, and drag the Priv button "
                + "into your quick settings to start recording in one tap.");
        note.setTextColor(Color.rgb(170, 170, 170));
        note.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        note.setPadding(0, dp(24), 0, 0);
        list.addView(note);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.BLACK);
        scroll.addView(list);
        setContentView(scroll);
    }

    private Switch addRow(LinearLayout list, String label, String help, final String key, boolean on) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(0, dp(12), 0, dp(12));

        Switch sw = new Switch(this);
        sw.setText(label);
        sw.setTextColor(Color.WHITE);
        sw.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        sw.setChecked(on);
        sw.setGravity(Gravity.CENTER_VERTICAL);
        sw.setMinHeight(dp(48));
        sw.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton b, boolean checked) {
                Prefs.set(SettingsActivity.this, key, checked);
            }
        });
        row.addView(sw, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView h = new TextView(this);
        h.setText(help);
        h.setTextColor(Color.rgb(170, 170, 170));
        h.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        row.addView(h);

        list.addView(row);
        return sw;
    }

    private void addHeader(LinearLayout list, String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Color.rgb(120, 190, 255));
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, dp(24), 0, dp(4));
        list.addView(t);
    }

    /** A label, a short help line and a row of round buttons to pick one value. */
    private void addChoice(LinearLayout list, String label, String help, final String key,
                           int current, final int[] values, String[] names) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(0, dp(12), 0, dp(12));

        TextView l = new TextView(this);
        l.setText(label);
        l.setTextColor(Color.WHITE);
        l.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        row.addView(l);

        // Pill buttons that share the row evenly, so every option fits on one line.
        RadioGroup group = new RadioGroup(this);
        group.setOrientation(RadioGroup.HORIZONTAL);
        group.setPadding(0, dp(8), 0, dp(4));
        ColorStateList text = new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{Color.BLACK, Color.WHITE});
        for (int i = 0; i < values.length; i++) {
            RadioButton b = new RadioButton(this);
            b.setId(1000 + i);
            b.setText(names[i]);
            b.setTextColor(text);
            b.setButtonDrawable(new ColorDrawable(Color.TRANSPARENT));
            b.setBackground(pill());
            b.setGravity(Gravity.CENTER);
            b.setSingleLine(true);
            b.setPadding(dp(2), 0, dp(2), 0);
            b.setAutoSizeTextTypeUniformWithConfiguration(10, 16, 1, TypedValue.COMPLEX_UNIT_SP);
            RadioGroup.LayoutParams lp = new RadioGroup.LayoutParams(0, dp(44), 1f);
            lp.setMargins(dp(3), 0, dp(3), 0);
            group.addView(b, lp);
            if (values[i] == current) b.setChecked(true);
        }
        group.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            public void onCheckedChanged(RadioGroup g, int id) {
                int i = id - 1000;
                if (i >= 0 && i < values.length) Prefs.setInt(SettingsActivity.this, key, values[i]);
            }
        });
        row.addView(group);

        TextView h = new TextView(this);
        h.setText(help);
        h.setTextColor(Color.rgb(170, 170, 170));
        h.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        row.addView(h);

        list.addView(row);
    }

    private StateListDrawable pill() {
        GradientDrawable on = new GradientDrawable();
        on.setCornerRadius(dp(22));
        on.setColor(Color.rgb(120, 190, 255));
        GradientDrawable off = new GradientDrawable();
        off.setCornerRadius(dp(22));
        off.setColor(Color.rgb(34, 34, 34));
        off.setStroke(dp(1), Color.rgb(80, 80, 80));
        StateListDrawable d = new StateListDrawable();
        d.addState(new int[]{android.R.attr.state_checked}, on);
        d.addState(new int[]{}, off);
        return d;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
