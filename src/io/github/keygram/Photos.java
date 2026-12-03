package io.github.keygram;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.media.ExifInterface;

import java.io.File;
import java.io.FileOutputStream;

/** Подготовка фото к отправке: поворот по EXIF, не больше 1280 px по большей стороне, JPEG. */
final class Photos {
    static final int MAX_SIDE = 1280;

    static final class Prepared {
        String path;
        int w, h;
    }

    private Photos() {
    }

    static int exifRotation(String path) {
        try {
            int o = new ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            switch (o) {
                case ExifInterface.ORIENTATION_ROTATE_90: return 90;
                case ExifInterface.ORIENTATION_ROTATE_180: return 180;
                case ExifInterface.ORIENTATION_ROTATE_270: return 270;
            }
        } catch (Exception ignored) {
        }
        return 0;
    }

    static Bitmap oriented(Bitmap b, String path) {
        int rot = exifRotation(path);
        if (rot == 0 || b == null) return b;
        Matrix m = new Matrix();
        m.postRotate(rot);
        Bitmap r = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
        if (r != b) b.recycle();
        return r;
    }

    /** В фоновом потоке. null — не картинка или не хватило памяти. */
    static Prepared prepare(Context c, String src) {
        Bitmap b = Images.load(src, MAX_SIDE, MAX_SIDE, false);
        if (b == null) return null;
        try {
            b = oriented(b, src);
            File out = new File(CaptureActivity.sendDir(c), "photo" + System.currentTimeMillis() + ".jpg");
            FileOutputStream o = new FileOutputStream(out);
            b.compress(Bitmap.CompressFormat.JPEG, 87, o);
            o.close();
            Prepared p = new Prepared();
            p.path = out.getAbsolutePath();
            p.w = b.getWidth();
            p.h = b.getHeight();
            b.recycle();
            return p;
        } catch (Exception | OutOfMemoryError e) {
            return null;
        }
    }

    /** Старые подготовленные файлы (отправка давно закончилась или отменена). */
    static void cleanup(Context c) {
        File[] l = CaptureActivity.sendDir(c).listFiles();
        if (l == null) return;
        long old = System.currentTimeMillis() - 2 * 24 * 3600 * 1000L;
        for (File f : l) if (f.lastModified() < old) f.delete();
    }
}
