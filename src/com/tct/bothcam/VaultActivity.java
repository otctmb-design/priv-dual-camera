package com.tct.bothcam;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.format.DateFormat;
import android.util.TypedValue;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.Locale;

/** Lists the videos and photos kept in Priv's private vault. */
public class VaultActivity extends Activity {
    private LinearLayout list;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (Prefs.hide(this)) getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(20), dp(28), dp(20), dp(20));
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.BLACK);
        scroll.addView(list);
        setContentView(scroll);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    @Override
    protected void onStop() {
        super.onStop();
        // Leaving the vault locks it again.
        if (Prefs.fingerprint(this) && !isChangingConfigurations()) finish();
    }

    private void refresh() {
        list.removeAllViews();
        TextView title = text("Vault", 26, Color.WHITE);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        list.addView(title);
        list.addView(text("Only Priv can see these. Uninstalling Priv deletes them, so move "
                + "anything you want to keep to the Gallery first.", 14, Color.rgb(170, 170, 170)));

        File[] files = Store.vaultDir(this).listFiles();
        if (files == null || files.length == 0) {
            TextView empty = text("Nothing here yet.", 16, Color.WHITE);
            empty.setPadding(0, dp(24), 0, 0);
            list.addView(empty);
            return;
        }
        Arrays.sort(files, new Comparator<File>() {
            public int compare(File a, File b) {
                return Long.compare(b.lastModified(), a.lastModified());
            }
        });
        for (File f : files) addRow(f);
    }

    private void addRow(final File f) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(0, dp(18), 0, dp(6));
        boolean video = f.getName().endsWith(".mp4");
        String which = f.getName().contains("_front") ? "front" : f.getName().contains("_back") ? "back" : "";
        String when = DateFormat.getMediumDateFormat(this).format(new Date(f.lastModified())) + " "
                + DateFormat.getTimeFormat(this).format(new Date(f.lastModified()));
        row.addView(text((video ? "Video" : "Photo") + (which.isEmpty() ? "" : ", " + which)
                + " \u00B7 " + when, 16, Color.WHITE));
        row.addView(text(String.format(Locale.US, "%.1f MB", f.length() / 1e6), 13,
                Color.rgb(170, 170, 170)));

        LinearLayout buttons = new LinearLayout(this);
        buttons.addView(button("Open", new View.OnClickListener() {
            public void onClick(View v) {
                startActivity(new Intent(VaultActivity.this, ViewerActivity.class)
                        .putExtra("name", f.getName()));
            }
        }));
        buttons.addView(button("Share", new View.OnClickListener() {
            public void onClick(View v) {
                Intent send = new Intent(Intent.ACTION_SEND)
                        .setType(f.getName().endsWith(".jpg") ? "image/jpeg" : "video/mp4")
                        .putExtra(Intent.EXTRA_STREAM, VaultProvider.uriFor(f))
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivity(Intent.createChooser(send, "Share with"));
            }
        }));
        buttons.addView(button("To Gallery", new View.OnClickListener() {
            public void onClick(View v) {
                boolean ok = Store.moveToGallery(VaultActivity.this, f);
                Toast.makeText(VaultActivity.this, ok ? "Moved to the Gallery." : "Couldn't move it.",
                        Toast.LENGTH_SHORT).show();
                refresh();
            }
        }));
        buttons.addView(button("Delete", new View.OnClickListener() {
            public void onClick(View v) {
                new AlertDialog.Builder(VaultActivity.this)
                        .setMessage("Delete this for good? It can't be brought back.")
                        .setPositiveButton("Delete", new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int w) {
                                f.delete();
                                refresh();
                            }
                        })
                        .setNegativeButton("Cancel", null)
                        .show();
            }
        }));
        row.addView(buttons);
        list.addView(row);
    }

    private Button button(String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        b.setLayoutParams(lp);
        return b;
    }

    private TextView text(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        return t;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
