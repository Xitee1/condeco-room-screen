package org.roomscreen.led;

import android.app.WallpaperManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Point;
import android.graphics.Rect;
import android.view.WindowManager;


/**
 * Sets or resets the wallpaper (home and lock screen) on request of the Condeco
 * Toolbox. The shell has no SET_WALLPAPER permission, a normal app gets it at
 * install time.
 *
 *   am broadcast -n org.roomscreen.led/.WallpaperReceiver --es path /sdcard/Pictures/x.png
 *   am broadcast -n org.roomscreen.led/.WallpaperReceiver --ez reset true
 *
 * Result code 1 = done, 2 = failed; the result data carries the message.
 * Reading from /sdcard needs READ_EXTERNAL_STORAGE (granted by the toolbox).
 *
 * Scaling: Android scales the wallpaper to the "desired size" and shows it 1:1,
 * centred. The launcher asks for 1920x1280 (room to scroll), and Android never
 * goes below a square of the longer screen side (1280x1280), so a plain image
 * ended up zoomed in. The receiver therefore asks for the smallest size and
 * builds the bitmap itself: the image scaled to cover the screen (1280x800),
 * centred on a black canvas of the desired size.
 * Only senders with the DUMP permission (shell, system) may call it, so other
 * apps cannot change the wallpaper through it.
 */
public class WallpaperReceiver extends BroadcastReceiver {
    private static final int RESULT_DONE = 1;
    private static final int RESULT_FAILED = 2;

    @Override
    public void onReceive(Context context, Intent intent) {
        WallpaperManager wm = WallpaperManager.getInstance(context);
        int which = WallpaperManager.FLAG_SYSTEM | WallpaperManager.FLAG_LOCK;
        try {
            if (intent.getBooleanExtra("reset", false)) {
                wm.clear(which);
                setResult(RESULT_DONE, "wallpaper reset to default", null);
                return;
            }
            String path = intent.getStringExtra("path");
            if (path == null || path.isEmpty()) {
                setResult(RESULT_FAILED, "no path given", null);
                return;
            }
            Bitmap src = BitmapFactory.decodeFile(path);
            if (src == null) {
                setResult(RESULT_FAILED, "not an image: " + path, null);
                return;
            }
            Point screen = new Point();
            ((WindowManager) context.getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay().getRealSize(screen);
            wm.suggestDesiredDimensions(screen.x, screen.y);
            int w = Math.max(wm.getDesiredMinimumWidth(), screen.x);
            int h = Math.max(wm.getDesiredMinimumHeight(), screen.y);
            Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            c.drawColor(Color.BLACK);
            // scale to cover the screen, crop what sticks out, centre on the canvas
            float scale = Math.max(screen.x / (float) src.getWidth(), screen.y / (float) src.getHeight());
            int cw = Math.round(screen.x / scale);
            int ch = Math.round(screen.y / scale);
            int cx = (src.getWidth() - cw) / 2;
            int cy = (src.getHeight() - ch) / 2;
            int left = (w - screen.x) / 2;
            int top = (h - screen.y) / 2;
            c.drawBitmap(src, new Rect(cx, cy, cx + cw, cy + ch),
                    new Rect(left, top, left + screen.x, top + screen.y), new Paint(Paint.FILTER_BITMAP_FLAG));
            wm.setBitmap(out, null, true, which);
            src.recycle();
            out.recycle();
            setResult(RESULT_DONE, "wallpaper set from " + path, null);
        } catch (Exception e) {
            setResult(RESULT_FAILED, e.getClass().getSimpleName() + ": " + e.getMessage(), null);
        }
    }
}
