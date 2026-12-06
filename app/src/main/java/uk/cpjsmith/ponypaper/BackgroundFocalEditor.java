package uk.cpjsmith.ponypaper;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Point;
import android.graphics.Rect;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Display;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import java.io.File;

/**
 * Cover-crop preview for one album image. The frame matches this display.
 * A drag pans the picture under the crosshair, or the other-orientation crop
 * when this screen has no slack on that axis. A lighter outline is the same
 * crop in the other orientation, and dimmed bands fall outside that crop.
 * The stored point is the source location the dream keeps centred when that
 * image is cropped.
 */
final class BackgroundFocalEditor extends View {

    private Bitmap bitmap;
    private float focalX = BackgroundFit.FOCAL_CENTER;
    private float focalY = BackgroundFit.FOCAL_CENTER;
    private float lastTouchX;
    private float lastTouchY;
    private final int maxHeightPx;
    private final Point displaySize = new Point();
    private int screenW = 1;
    private int screenH = 1;
    private final BackgroundFit.Dest frame = new BackgroundFit.Dest();
    private final BackgroundFit.Dest dest = new BackgroundFit.Dest();
    private final BackgroundFit.Dest other = new BackgroundFit.Dest();
    private final BackgroundFit.Dest scratch = new BackgroundFit.Dest();
    private final Rect src = new Rect();
    private final Rect dst = new Rect();
    private final float[] panOut = new float[2];
    private final Paint shade = new Paint();
    private final Paint dim = new Paint();
    private final Paint frameDark = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint frameLight = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint otherDark = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint otherLight = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint markDark = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint markLight = new Paint(Paint.ANTI_ALIAS_FLAG);

    BackgroundFocalEditor(Context context) {
        super(context);
        float density = context.getResources().getDisplayMetrics().density;
        int windowH = context.getResources().getDisplayMetrics().heightPixels;
        maxHeightPx = Math.max(1, Math.round(windowH * 0.62f));
        shade.setColor(0xff1a1a1a);
        dim.setColor(0x59000000);
        frameDark.setStyle(Paint.Style.STROKE);
        frameDark.setStrokeWidth(2f * density);
        frameDark.setColor(0xcc000000);
        frameLight.setStyle(Paint.Style.STROKE);
        frameLight.setStrokeWidth(1f * density);
        frameLight.setColor(0xffffffff);
        otherDark.setStyle(Paint.Style.STROKE);
        otherDark.setStrokeWidth(2f * density);
        otherDark.setColor(0x99000000);
        otherLight.setStyle(Paint.Style.STROKE);
        otherLight.setStrokeWidth(1f * density);
        otherLight.setColor(0x99ffffff);
        markDark.setStyle(Paint.Style.STROKE);
        markDark.setStrokeWidth(3f * density);
        markDark.setColor(0xff000000);
        markLight.setStyle(Paint.Style.STROKE);
        markLight.setStrokeWidth(1.5f * density);
        markLight.setColor(0xffffffff);
        readScreenSize();
        setClickable(true);
    }

    /**
     * Downsampled preview. {@code maxEdge} is the longest decoded side.
     * Null when the file is not a decodable image.
     */
    static Bitmap decodePreview(File file, int maxEdge) {
        if (file == null || !file.isFile() || maxEdge < 1) return null;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        int sample = 1;
        int longest = Math.max(bounds.outWidth, bounds.outHeight);
        while (sample < 64 && longest / (sample * 2) >= maxEdge) {
            sample *= 2;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        try {
            return BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
        } catch (OutOfMemoryError e) {
            return null;
        }
    }

    void setBitmap(Bitmap bitmap) {
        this.bitmap = bitmap;
        invalidate();
    }

    void setFocal(float focalX, float focalY) {
        this.focalX = BackgroundFit.clampFocal(focalX);
        this.focalY = BackgroundFit.clampFocal(focalY);
        invalidate();
    }

    float getFocalX() {
        return focalX;
    }

    float getFocalY() {
        return focalY;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        readScreenSize();
        int widthMode = MeasureSpec.getMode(widthMeasureSpec);
        int width = MeasureSpec.getSize(widthMeasureSpec);
        if (widthMode == MeasureSpec.UNSPECIFIED || width <= 0) {
            width = Math.round(dp(320f));
        }
        int height = Math.round(width * (float) screenH / (float) screenW);
        if (height > maxHeightPx) height = maxHeightPx;
        if (height < 1) height = 1;
        setMeasuredDimension(width, height);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int viewW = getWidth();
        int viewH = getHeight();
        canvas.drawRect(0, 0, viewW, viewH, shade);
        if (bitmap == null || bitmap.isRecycled() || viewW <= 0 || viewH <= 0) return;
        readScreenSize();
        BackgroundFit.fitScreenFrame(viewW, viewH, screenW, screenH, frame);
        int frameW = frame.width();
        int frameH = frame.height();
        if (frameW <= 0 || frameH <= 0) return;
        BackgroundFit.layoutFocal(bitmap.getWidth(), bitmap.getHeight(),
                frameW, frameH, false, focalX, focalY, dest);
        dest.offsetTo(frame.left + dest.left, frame.top + dest.top);
        src.set(0, 0, bitmap.getWidth(), bitmap.getHeight());
        dst.set(dest.left, dest.top, dest.right, dest.bottom);
        canvas.save();
        canvas.clipRect(frame.left, frame.top, frame.right, frame.bottom);
        canvas.drawBitmap(bitmap, src, dst, null);
        BackgroundFit.otherOrientationWindow(bitmap.getWidth(), bitmap.getHeight(),
                screenW, screenH, focalX, focalY, dest, scratch, other);
        if (!sameWindow(frame, other)) {
            drawDimmedBands(canvas);
            canvas.drawRect(other.left, other.top, other.right, other.bottom, otherDark);
            canvas.drawRect(other.left, other.top, other.right, other.bottom, otherLight);
        }
        canvas.restore();
        float inset = frameLight.getStrokeWidth();
        canvas.drawRect(frame.left + inset, frame.top + inset,
                frame.right - inset, frame.bottom - inset, frameDark);
        canvas.drawRect(frame.left + inset, frame.top + inset,
                frame.right - inset, frame.bottom - inset, frameLight);
        float markX = dest.left + focalX * dest.width();
        float markY = dest.top + focalY * dest.height();
        drawMark(canvas, markX, markY);
    }

    /** Bands of {@code frame} that the other orientation does not show. */
    private void drawDimmedBands(Canvas canvas) {
        int innerLeft = Math.max(frame.left, other.left);
        int innerRight = Math.min(frame.right, other.right);
        if (other.left > frame.left) {
            canvas.drawRect(frame.left, frame.top, other.left, frame.bottom, dim);
        }
        if (other.right < frame.right) {
            canvas.drawRect(other.right, frame.top, frame.right, frame.bottom, dim);
        }
        if (innerRight <= innerLeft) return;
        if (other.top > frame.top) {
            canvas.drawRect(innerLeft, frame.top, innerRight, other.top, dim);
        }
        if (other.bottom < frame.bottom) {
            canvas.drawRect(innerLeft, other.bottom, innerRight, frame.bottom, dim);
        }
    }

    private static boolean sameWindow(BackgroundFit.Dest a, BackgroundFit.Dest b) {
        return Math.abs(a.left - b.left) <= 2
                && Math.abs(a.top - b.top) <= 2
                && Math.abs(a.right - b.right) <= 2
                && Math.abs(a.bottom - b.bottom) <= 2;
    }

    private void drawMark(Canvas canvas, float x, float y) {
        float arm = dp(18f);
        float radius = dp(10f);
        canvas.drawLine(x - arm, y, x + arm, y, markDark);
        canvas.drawLine(x, y - arm, x, y + arm, markDark);
        canvas.drawCircle(x, y, radius, markDark);
        canvas.drawLine(x - arm, y, x + arm, y, markLight);
        canvas.drawLine(x, y - arm, x, y + arm, markLight);
        canvas.drawCircle(x, y, radius, markLight);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (bitmap == null || bitmap.isRecycled()) return false;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                lastTouchX = event.getX();
                lastTouchY = event.getY();
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                return true;
            case MotionEvent.ACTION_MOVE:
                float x = event.getX();
                float y = event.getY();
                pan(x - lastTouchX, y - lastTouchY);
                lastTouchX = x;
                lastTouchY = y;
                return true;
            default:
                return true;
        }
    }

    private void pan(float dx, float dy) {
        int viewW = getWidth();
        int viewH = getHeight();
        if (viewW <= 0 || viewH <= 0 || bitmap == null || bitmap.isRecycled()) return;
        readScreenSize();
        BackgroundFit.fitScreenFrame(viewW, viewH, screenW, screenH, frame);
        if (frame.width() <= 0 || frame.height() <= 0) return;
        BackgroundFit.panFocalBothOrientations(bitmap.getWidth(), bitmap.getHeight(),
                frame.width(), frame.height(), focalX, focalY, dx, dy, panOut);
        focalX = panOut[0];
        focalY = panOut[1];
        invalidate();
    }

    /** Full display, including system bars. The dream surface uses that size. */
    @SuppressWarnings("deprecation")
    private void readScreenSize() {
        WindowManager wm = (WindowManager) getContext()
                .getSystemService(Context.WINDOW_SERVICE);
        if (wm != null) {
            Display display = wm.getDefaultDisplay();
            if (display != null) {
                display.getRealSize(displaySize);
                if (displaySize.x > 0 && displaySize.y > 0) {
                    screenW = displaySize.x;
                    screenH = displaySize.y;
                    return;
                }
            }
        }
        DisplayMetrics metrics = getResources().getDisplayMetrics();
        screenW = Math.max(1, metrics.widthPixels);
        screenH = Math.max(1, metrics.heightPixels);
    }

    private float dp(float value) {
        return TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
    }
}
