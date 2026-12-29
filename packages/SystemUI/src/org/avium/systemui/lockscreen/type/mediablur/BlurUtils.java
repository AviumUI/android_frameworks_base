/*
 * Copyright (C) 2025-2026 The AviumUI Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.avium.systemui.lockscreen.type.mediablur;

import android.app.WallpaperManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.HardwareRenderer;
import android.graphics.PixelFormat;
import android.graphics.RecordingCanvas;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.Shader;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.hardware.HardwareBuffer;
import android.media.Image;
import android.media.ImageReader;
import android.os.ParcelFileDescriptor;

import java.io.FileDescriptor;

public class BlurUtils {

    private static final String TAG = "BlurUtils";

    public static Bitmap blur(Context context, Bitmap image, float blurRadius) {
        if (image == null || image.isRecycled()) {
            return null;
        }

        float scale = 0.25f;
        int width = Math.max(1, Math.round(image.getWidth() * scale));
        int height = Math.max(1, Math.round(image.getHeight() * scale));

        Bitmap scaled = Bitmap.createScaledBitmap(image, width, height, true);
        int radius = Math.max(1, Math.min(25, Math.round(blurRadius)));
        Bitmap blurred = stackBlur(scaled, radius);
        if (scaled != image && scaled != blurred && !scaled.isRecycled()) {
            scaled.recycle();
        }
        return blurred;
    }

    /**
     * Fast O(W*H) separable StackBlur replacing deprecated RenderScript ScriptIntrinsicBlur.
     * Avoids RenderScript context creation/teardown overhead and GPU stalls on background threads.
     */
    public static Bitmap stackBlur(Bitmap source, int radius) {
        if (source == null || source.isRecycled()) {
            return null;
        }
        if (radius >= 1 && source.getWidth() > 0 && source.getHeight() > 0) {
            Bitmap hw = hardwareBlur(source, radius);
            if (hw != null) {
                return hw;
            }
        }
        return stackBlurCpu(source, radius);
    }

    /**
     * Hardware-accelerated offscreen GPU Gaussian blur via HardwareRenderer + RenderEffect,
     * eliminating CPU StackBlur stalls in MediaBlurClockController & GlassClockManager.
     */
    private static Bitmap hardwareBlur(Bitmap source, int radius) {
        final int w = source.getWidth();
        final int h = source.getHeight();
        ImageReader imageReader = null;
        HardwareRenderer renderer = null;
        Image image = null;
        try {
            imageReader = ImageReader.newInstance(
                    w, h, PixelFormat.RGBA_8888, 1,
                    HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE | HardwareBuffer.USAGE_GPU_COLOR_OUTPUT);
            renderer = new HardwareRenderer();
            renderer.setSurface(imageReader.getSurface());
            renderer.setOpaque(false);

            RenderNode node = new RenderNode("AviumLockscreenHwBlur");
            node.setPosition(0, 0, w, h);
            float r = Math.max(1f, radius * 1.25f);
            node.setRenderEffect(RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP));
            RecordingCanvas canvas = node.beginRecording(w, h);
            canvas.drawBitmap(source, 0f, 0f, null);
            node.endRecording();

            renderer.setContentRoot(node);
            renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw();

            image = imageReader.acquireNextImage();
            if (image == null) {
                return null;
            }
            HardwareBuffer hwBuffer = image.getHardwareBuffer();
            if (hwBuffer == null) {
                return null;
            }
            try {
                Bitmap hwBitmap = Bitmap.wrapHardwareBuffer(hwBuffer, source.getColorSpace());
                if (hwBitmap == null) {
                    return null;
                }
                Bitmap result = hwBitmap.copy(Bitmap.Config.ARGB_8888, true);
                hwBitmap.recycle();
                return result;
            } finally {
                hwBuffer.close();
            }
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (image != null) {
                image.close();
            }
            if (renderer != null) {
                renderer.destroy();
            }
            if (imageReader != null) {
                imageReader.close();
            }
        }
    }

    private static Bitmap stackBlurCpu(Bitmap source, int radius) {
        Bitmap bitmap = source.getConfig() == Bitmap.Config.ARGB_8888 && source.isMutable()
                ? source.copy(Bitmap.Config.ARGB_8888, true)
                : source.copy(Bitmap.Config.ARGB_8888, true);
        if (bitmap == null) {
            return null;
        }
        if (radius < 1) {
            return bitmap;
        }

        final int w = bitmap.getWidth();
        final int h = bitmap.getHeight();
        final int[] pix = new int[w * h];
        bitmap.getPixels(pix, 0, w, 0, 0, w, h);

        final int wm = w - 1;
        final int hm = h - 1;
        final int wh = w * h;
        final int div = radius + radius + 1;

        final int[] r = new int[wh];
        final int[] g = new int[wh];
        final int[] b = new int[wh];
        final int[] vmin = new int[Math.max(w, h)];

        int divsum = (div + 1) >> 1;
        divsum *= divsum;
        final int[] dv = new int[256 * divsum];
        for (int i = 0; i < 256 * divsum; i++) {
            dv[i] = i / divsum;
        }

        int yw = 0;
        int yi = 0;
        final int[][] stack = new int[div][3];
        final int r1 = radius + 1;

        for (int y = 0; y < h; y++) {
            int rinsum = 0, ginsum = 0, binsum = 0;
            int routsum = 0, goutsum = 0, boutsum = 0;
            int rsum = 0, gsum = 0, bsum = 0;

            for (int i = -radius; i <= radius; i++) {
                int p = pix[yi + Math.min(wm, Math.max(i, 0))];
                int[] sir = stack[i + radius];
                sir[0] = (p & 0xff0000) >> 16;
                sir[1] = (p & 0x00ff00) >> 8;
                sir[2] = (p & 0x0000ff);
                int rbs = r1 - Math.abs(i);
                rsum += sir[0] * rbs;
                gsum += sir[1] * rbs;
                bsum += sir[2] * rbs;
                if (i > 0) {
                    rinsum += sir[0];
                    ginsum += sir[1];
                    binsum += sir[2];
                } else {
                    routsum += sir[0];
                    goutsum += sir[1];
                    boutsum += sir[2];
                }
            }
            int stackpointer = radius;

            for (int x = 0; x < w; x++) {
                r[yi] = dv[rsum];
                g[yi] = dv[gsum];
                b[yi] = dv[bsum];

                rsum -= routsum;
                gsum -= goutsum;
                bsum -= boutsum;

                int stackstart = stackpointer - radius + div;
                int[] sir = stack[stackstart % div];

                routsum -= sir[0];
                goutsum -= sir[1];
                boutsum -= sir[2];

                if (y == 0) {
                    vmin[x] = Math.min(x + radius + 1, wm);
                }
                int p = pix[yw + vmin[x]];

                sir[0] = (p & 0xff0000) >> 16;
                sir[1] = (p & 0x00ff00) >> 8;
                sir[2] = (p & 0x0000ff);

                rinsum += sir[0];
                ginsum += sir[1];
                binsum += sir[2];

                rsum += rinsum;
                gsum += ginsum;
                bsum += binsum;

                stackpointer = (stackpointer + 1) % div;
                sir = stack[stackpointer % div];

                routsum += sir[0];
                goutsum += sir[1];
                boutsum += sir[2];

                rinsum -= sir[0];
                ginsum -= sir[1];
                binsum -= sir[2];

                yi++;
            }
            yw += w;
        }

        for (int x = 0; x < w; x++) {
            int rinsum = 0, ginsum = 0, binsum = 0;
            int routsum = 0, goutsum = 0, boutsum = 0;
            int rsum = 0, gsum = 0, bsum = 0;
            int yp = -radius * w;
            for (int i = -radius; i <= radius; i++) {
                yi = Math.max(0, yp) + x;
                int[] sir = stack[i + radius];
                sir[0] = r[yi];
                sir[1] = g[yi];
                sir[2] = b[yi];

                int rbs = r1 - Math.abs(i);
                rsum += r[yi] * rbs;
                gsum += g[yi] * rbs;
                bsum += b[yi] * rbs;

                if (i > 0) {
                    rinsum += sir[0];
                    ginsum += sir[1];
                    binsum += sir[2];
                } else {
                    routsum += sir[0];
                    goutsum += sir[1];
                    boutsum += sir[2];
                }

                if (i < hm) {
                    yp += w;
                }
            }
            yi = x;
            int stackpointer = radius;
            for (int y = 0; y < h; y++) {
                pix[yi] = 0xff000000 | (dv[rsum] << 16) | (dv[gsum] << 8) | dv[bsum];

                rsum -= routsum;
                gsum -= goutsum;
                bsum -= boutsum;

                int stackstart = stackpointer - radius + div;
                int[] sir = stack[stackstart % div];

                routsum -= sir[0];
                goutsum -= sir[1];
                boutsum -= sir[2];

                if (x == 0) {
                    vmin[y] = Math.min(y + r1, hm) * w;
                }
                int p = x + vmin[y];

                sir[0] = r[p];
                sir[1] = g[p];
                sir[2] = b[p];

                rinsum += sir[0];
                ginsum += sir[1];
                binsum += sir[2];

                rsum += rinsum;
                gsum += ginsum;
                bsum += binsum;

                stackpointer = (stackpointer + 1) % div;
                sir = stack[stackpointer];

                routsum += sir[0];
                goutsum += sir[1];
                boutsum += sir[2];

                rinsum -= sir[0];
                ginsum -= sir[1];
                binsum -= sir[2];

                yi += w;
            }
        }

        bitmap.setPixels(pix, 0, w, 0, 0, w, h);
        return bitmap;
    }

    public static Bitmap getLockscreenWallpaper(Context context) {
        WallpaperManager wallpaperManager = WallpaperManager.getInstance(context);
        try (ParcelFileDescriptor pfd = wallpaperManager.getWallpaperFile(WallpaperManager.FLAG_LOCK)) {
            if (pfd != null) {
                FileDescriptor fd = pfd.getFileDescriptor();
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inSampleSize = 2;
                return BitmapFactory.decodeFileDescriptor(fd, null, options);
            }
        } catch (Exception e) {
            //ntd
        }

        try {
            Drawable wallpaperDrawable = wallpaperManager.getDrawable();
            if (wallpaperDrawable instanceof BitmapDrawable) {
                return ((BitmapDrawable) wallpaperDrawable).getBitmap();
            } else if (wallpaperDrawable != null) {
                int width = wallpaperDrawable.getIntrinsicWidth();
                int height = wallpaperDrawable.getIntrinsicHeight();
                Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                Canvas canvas = new Canvas(bitmap);
                wallpaperDrawable.setBounds(0, 0, canvas.getWidth(), canvas.getHeight());
                wallpaperDrawable.draw(canvas);
                return bitmap;
            }
        } catch (Exception e) {
            //ntd
        }

        return null;
    }
}
