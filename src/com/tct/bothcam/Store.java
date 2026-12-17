package com.tct.bothcam;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Environment;
import android.os.StatFs;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Where Priv's videos and photos go: the private vault or the Gallery. */
final class Store {
    static final String VIDEO_FOLDER = "Movies/Priv";
    static final String PHOTO_FOLDER = "Pictures/Priv";

    private Store() {
    }

    /** The private vault: inside Priv's own space, which the Gallery and other apps don't see. */
    static File vaultDir(Context c) {
        File d = c.getExternalFilesDir("vault");
        if (d == null) d = new File(c.getFilesDir(), "vault");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    static String stamp(long when) {
        return new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date(when));
    }

    /** Free space where recordings go, in bytes. */
    static long freeBytes(Context c) {
        try {
            File d = c.getExternalFilesDir(null);
            if (d == null) d = Environment.getDataDirectory();
            return new StatFs(d.getPath()).getAvailableBytes();
        } catch (Exception e) {
            return -1;
        }
    }

    /** A new Gallery entry, hidden until it is finished. */
    static Uri newGalleryVideo(Context c, String name, long when) {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        v.put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, VIDEO_FOLDER);
        v.put(MediaStore.MediaColumns.DATE_TAKEN, when);
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        return c.getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v);
    }

    /**
     * Saves a photo as a JPEG with its date and time written into the file's
     * details (not drawn on the picture). Returns true when saved.
     */
    static boolean savePhoto(Context c, Bitmap bmp, String name, long when) {
        File tmp = new File(c.getCacheDir(), "photo_tmp.jpg");
        try {
            OutputStream o = new FileOutputStream(tmp);
            bmp.compress(Bitmap.CompressFormat.JPEG, 92, o);
            o.close();
            ExifInterface ex = new ExifInterface(tmp.getPath());
            String t = new SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(new Date(when));
            ex.setAttribute(ExifInterface.TAG_DATETIME, t);
            ex.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, t);
            ex.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, t);
            ex.setAttribute("OffsetTimeOriginal", offset(when));
            ex.setAttribute(ExifInterface.TAG_SOFTWARE, "Priv");
            ex.saveAttributes();
            if (Prefs.vault(c)) {
                File dest = new File(vaultDir(c), name);
                copy(new FileInputStream(tmp), new FileOutputStream(dest));
                dest.setLastModified(when);
            } else {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                v.put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg");
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, PHOTO_FOLDER);
                v.put(MediaStore.MediaColumns.DATE_TAKEN, when);
                ContentResolver cr = c.getContentResolver();
                Uri u = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
                if (u == null) return false;
                copy(new FileInputStream(tmp), cr.openOutputStream(u));
            }
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            tmp.delete();
        }
    }

    /** Moves a vault file into the Gallery. Returns true when it worked. */
    static boolean moveToGallery(Context c, File f) {
        boolean video = f.getName().endsWith(".mp4");
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, f.getName());
        v.put(MediaStore.MediaColumns.MIME_TYPE, video ? "video/mp4" : "image/jpeg");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, video ? VIDEO_FOLDER : PHOTO_FOLDER);
        v.put(MediaStore.MediaColumns.DATE_TAKEN, f.lastModified());
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        ContentResolver cr = c.getContentResolver();
        Uri u = cr.insert(video ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                : MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
        if (u == null) return false;
        try {
            copy(new FileInputStream(f), cr.openOutputStream(u));
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            cr.update(u, done, null, null);
            f.delete();
            return true;
        } catch (Exception e) {
            cr.delete(u, null, null);
            return false;
        }
    }

    private static String offset(long when) {
        int mins = java.util.TimeZone.getDefault().getOffset(when) / 60000;
        char sign = mins < 0 ? '-' : '+';
        mins = Math.abs(mins);
        return String.format(Locale.US, "%c%02d:%02d", sign, mins / 60, mins % 60);
    }

    static void copy(InputStream in, OutputStream out) throws java.io.IOException {
        try {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } finally {
            in.close();
            out.close();
        }
    }
}
