package com.aicreation.photodedup;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;

import java.util.Arrays;

/**
 * 纯 Android 平台 API 实现的图片指纹计算：
 * pHash (DCT 低频 8x8) + dHash + aHash + 颜色直方图 + 拉普拉斯清晰度。
 * 不依赖 OpenCV / AndroidX，APK 体积很小，离线运行。
 */
public final class ImageAnalyzer {
    private static final double[][] DCT32 = buildDctMatrix(32);

    private ImageAnalyzer() {
    }

    private static double[][] buildDctMatrix(int n) {
        double[][] matrix = new double[n][n];
        for (int k = 0; k < n; k++) {
            double alpha = k == 0 ? Math.sqrt(1.0 / n) : Math.sqrt(2.0 / n);
            for (int i = 0; i < n; i++) {
                matrix[k][i] = alpha * Math.cos(Math.PI * (2 * i + 1) * k / (2.0 * n));
            }
        }
        return matrix;
    }

    public static void fill(Bitmap source, Fingerprint fp) {
        Bitmap rgb = source;
        boolean tempRgb = false;
        if (source.getConfig() != Bitmap.Config.ARGB_8888 || source.hasAlpha()) {
            rgb = Bitmap.createBitmap(source.getWidth(), source.getHeight(), Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(rgb);
            canvas.drawColor(Color.WHITE);
            Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
            canvas.drawBitmap(source, 0f, 0f, paint);
            tempRgb = true;
        }
        try {
            fp.pHash = computePHash(rgb);
            fp.dHash = computeDHash(rgb);
            fp.aHash = computeAHash(rgb);
            fp.hist = computeHistogram(rgb);
            fp.sharpness = computeSharpness(rgb);
        } finally {
            if (tempRgb && rgb != null && !rgb.isRecycled()) {
                rgb.recycle();
            }
        }
    }

    private static Bitmap scaledCopy(Bitmap src, int w, int h) {
        if (src.getWidth() == w && src.getHeight() == h) {
            return src.copy(Bitmap.Config.ARGB_8888, false);
        }
        return Bitmap.createScaledBitmap(src, w, h, true);
    }

    private static int[] grayScaled(Bitmap rgb, int w, int h) {
        Bitmap small = scaledCopy(rgb, w, h);
        int[] pixels = new int[w * h];
        small.getPixels(pixels, 0, w, 0, 0, w, h);
        small.recycle();
        int[] gray = new int[pixels.length];
        for (int i = 0; i < pixels.length; i++) {
            int c = pixels[i];
            int r = (c >> 16) & 0xFF;
            int g = (c >> 8) & 0xFF;
            int b = c & 0xFF;
            gray[i] = (r * 299 + g * 587 + b * 114) / 1000;
        }
        return gray;
    }

    private static long computePHash(Bitmap rgb) {
        int[] gray = grayScaled(rgb, 32, 32);
        double[][] rows = new double[32][8];
        for (int r = 0; r < 32; r++) {
            int base = r * 32;
            for (int u = 0; u < 8; u++) {
                double sum = 0;
                double[] dctRow = DCT32[u];
                for (int i = 0; i < 32; i++) {
                    sum += gray[base + i] * dctRow[i];
                }
                rows[r][u] = sum;
            }
        }
        double[] coeffs = new double[64];
        int idx = 0;
        for (int v = 0; v < 8; v++) {
            double[] dctRow = DCT32[v];
            for (int u = 0; u < 8; u++) {
                double sum = 0;
                for (int r = 0; r < 32; r++) {
                    sum += rows[r][u] * dctRow[r];
                }
                coeffs[idx++] = sum;
            }
        }
        double[] sorted = coeffs.clone();
        Arrays.sort(sorted);
        double median = (sorted[31] + sorted[32]) / 2.0;
        long bits = 0L;
        for (double value : coeffs) {
            bits = (bits << 1) | (value > median ? 1L : 0L);
        }
        return bits;
    }

    private static long computeDHash(Bitmap rgb) {
        int w = 9;
        int h = 8;
        int[] gray = grayScaled(rgb, w, h);
        long bits = 0L;
        for (int y = 0; y < 8; y++) {
            int base = y * w;
            for (int x = 0; x < 8; x++) {
                bits = (bits << 1) | (gray[base + x] > gray[base + x + 1] ? 1L : 0L);
            }
        }
        return bits;
    }

    private static long computeAHash(Bitmap rgb) {
        int[] gray = grayScaled(rgb, 8, 8);
        long sum = 0;
        for (int v : gray) {
            sum += v;
        }
        double avg = sum / 64.0;
        long bits = 0L;
        for (int v : gray) {
            bits = (bits << 1) | (v > avg ? 1L : 0L);
        }
        return bits;
    }

    private static int[] computeHistogram(Bitmap rgb) {
        int w = 48;
        int h = 48;
        Bitmap small = scaledCopy(rgb, w, h);
        int[] pixels = new int[w * h];
        small.getPixels(pixels, 0, w, 0, 0, w, h);
        small.recycle();
        int[] counts = new int[64];
        for (int c : pixels) {
            int r = ((c >> 16) & 0xFF) >> 6;
            int g = ((c >> 8) & 0xFF) >> 6;
            int b = (c & 0xFF) >> 6;
            counts[(r << 4) | (g << 2) | b]++;
        }
        int total = pixels.length;
        int[] hist = new int[64];
        for (int i = 0; i < 64; i++) {
            hist[i] = (int) Math.round(counts[i] * 255.0 / total);
        }
        return hist;
    }

    private static double computeSharpness(Bitmap rgb) {
        int w = rgb.getWidth();
        int h = rgb.getHeight();
        int longest = Math.max(w, h);
        if (longest > 512) {
            double scale = 512.0 / longest;
            int nw = Math.max(1, (int) Math.round(w * scale));
            int nh = Math.max(1, (int) Math.round(h * scale));
            int[] gray = grayScaled(rgb, nw, nh);
            return laplacianVariance(gray, nw, nh);
        }
        int[] gray = grayScaled(rgb, w, h);
        return laplacianVariance(gray, w, h);
    }

    private static double laplacianVariance(int[] gray, int w, int h) {
        if (w < 3 || h < 3) {
            return 0.0;
        }
        double sum = 0;
        double sumSq = 0;
        long count = 0;
        for (int y = 1; y < h - 1; y++) {
            int row = y * w;
            for (int x = 1; x < w - 1; x++) {
                int i = row + x;
                double lap = 4.0 * gray[i] - gray[i - 1] - gray[i + 1] - gray[i - w] - gray[i + w];
                sum += lap;
                sumSq += lap * lap;
                count++;
            }
        }
        if (count == 0) {
            return 0.0;
        }
        double mean = sum / count;
        return Math.max(0.0, sumSq / count - mean * mean);
    }
}