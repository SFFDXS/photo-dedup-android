package com.aicreation.photodedup;

import android.net.Uri;

/**
 * 单张图片的元数据 + 感知哈希指纹。
 * 所有字段都是内存/缓存友好的基础类型，方便在手机上快速比对。
 */
public class Fingerprint {
    public static final float W_PHASH = 0.62f;
    public static final float W_DHASH = 0.22f;
    public static final float W_AHASH = 0.10f;
    public static final float W_HIST = 0.06f;

    public long id;
    public Uri uri;
    public String name;
    public String bucket;
    public String relativePath;
    public long sizeBytes;
    public int width;
    public int height;
    public long dateModified;

    public long pHash;
    public long dHash;
    public long aHash;
    /** 64 个颜色分桶，取值 0..255（已按图像大小归一化并量化）。 */
    public int[] hist;
    public double sharpness;
    public double qualityScore;

    public float similarityTo(Fingerprint other) {
        int dp = Long.bitCount(pHash ^ other.pHash);
        int dd = Long.bitCount(dHash ^ other.dHash);
        int da = Long.bitCount(aHash ^ other.aHash);
        int minSum = 0;
        int[] a = hist;
        int[] b = other.hist;
        for (int i = 0; i < 64; i++) {
            int x = a[i];
            int y = b[i];
            minSum += x < y ? x : y;
        }
        float histSim = Math.min(1f, minSum / 255f);
        return W_PHASH * (1f - dp / 64f)
                + W_DHASH * (1f - dd / 64f)
                + W_AHASH * (1f - da / 64f)
                + W_HIST * histSim;
    }

    public static double computeQuality(Fingerprint f) {
        double pixels = (double) f.width * (double) f.height;
        double resolutionFactor = 0.55 + 0.45 * Math.min(1.0, pixels / (1600.0 * 1200.0));
        return f.sharpness * resolutionFactor;
    }
}