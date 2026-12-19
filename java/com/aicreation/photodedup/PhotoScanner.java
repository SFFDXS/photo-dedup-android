package com.aicreation.photodedup;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.net.Uri;
import android.provider.MediaStore;
import android.util.Size;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 读取系统 MediaStore 里的全部图片并生成指纹。
 * 只读取图片、不修改原图；解码在后台线程执行。
 */
public final class PhotoScanner {
    private PhotoScanner() {
    }

    public interface ProgressCallback {
        void onProgress(int done, int total, String currentName);
        boolean isCancelled();
    }

    public static class Result {
        public final List<Fingerprint> items = new ArrayList<>();
        public int skipped;
        public boolean cancelled;
        public String error;
    }

    private static class PhotoRecord {
        long id;
        Uri uri;
        String name;
        String bucket;
        String relativePath;
        long size;
        int width;
        int height;
        long modified;
    }

    public static Result scan(Context context, FingerprintCache cache, ProgressCallback callback) {
        Result result = new Result();
        ContentResolver resolver = context.getContentResolver();
        List<PhotoRecord> records;
        try {
            records = queryRecords(resolver);
        } catch (SecurityException e) {
            result.error = "没有读取照片的权限，请在系统设置中允许访问照片";
            return result;
        } catch (Exception e) {
            result.error = "读取相册失败：" + safeMessage(e);
            return result;
        }

        Map<Long, Fingerprint> cacheMap = cache != null ? cache.loadAll() : new java.util.HashMap<Long, Fingerprint>();
        int total = records.size();
        if (callback != null) {
            callback.onProgress(0, total, "");
        }
        for (int index = 0; index < total; index++) {
            if (callback != null && callback.isCancelled()) {
                result.cancelled = true;
                return result;
            }
            PhotoRecord rec = records.get(index);
            if (callback != null) {
                callback.onProgress(index, total, rec.name);
            }
            Fingerprint cached = cacheMap.get(rec.id);
            if (cached != null && cached.hist != null
                    && cached.dateModified == rec.modified
                    && cached.sizeBytes == rec.size) {
                cached.uri = rec.uri;
                cached.name = rec.name;
                cached.bucket = rec.bucket;
                cached.relativePath = rec.relativePath;
                if (rec.width > 0 && rec.height > 0) {
                    cached.width = rec.width;
                    cached.height = rec.height;
                }
                cached.qualityScore = Fingerprint.computeQuality(cached);
                result.items.add(cached);
                continue;
            }
            Fingerprint fp = analyzeRecord(resolver, rec);
            if (fp != null) {
                result.items.add(fp);
                if (cache != null) {
                    cache.save(fp);
                }
            } else {
                result.skipped++;
            }
        }
        if (callback != null) {
            callback.onProgress(total, total, "");
        }
        return result;
    }

    private static List<PhotoRecord> queryRecords(ContentResolver resolver) {
        Uri collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL);
        String[] projectionWithBucket = {
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.SIZE,
                MediaStore.Images.Media.WIDTH,
                MediaStore.Images.Media.HEIGHT,
                MediaStore.Images.Media.DATE_MODIFIED,
                MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
                MediaStore.Images.Media.RELATIVE_PATH
        };
        Cursor cursor = null;
        try {
            cursor = resolver.query(collection, projectionWithBucket, null, null,
                    MediaStore.Images.Media.DATE_MODIFIED + " DESC");
        } catch (IllegalArgumentException missingColumn) {
            String[] projection = {
                    MediaStore.Images.Media._ID,
                    MediaStore.Images.Media.DISPLAY_NAME,
                    MediaStore.Images.Media.SIZE,
                    MediaStore.Images.Media.WIDTH,
                    MediaStore.Images.Media.HEIGHT,
                    MediaStore.Images.Media.DATE_MODIFIED,
                    MediaStore.Images.Media.RELATIVE_PATH
            };
            cursor = resolver.query(collection, projection, null, null,
                    MediaStore.Images.Media.DATE_MODIFIED + " DESC");
        }
        List<PhotoRecord> records = new ArrayList<>();
        if (cursor == null) {
            return records;
        }
        try {
            int idxId = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID);
            int idxName = cursor.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME);
            int idxSize = cursor.getColumnIndex(MediaStore.Images.Media.SIZE);
            int idxWidth = cursor.getColumnIndex(MediaStore.Images.Media.WIDTH);
            int idxHeight = cursor.getColumnIndex(MediaStore.Images.Media.HEIGHT);
            int idxModified = cursor.getColumnIndex(MediaStore.Images.Media.DATE_MODIFIED);
            int idxBucket = cursor.getColumnIndex(MediaStore.Images.Media.BUCKET_DISPLAY_NAME);
            int idxRelativePath = cursor.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH);
            while (cursor.moveToNext()) {
                PhotoRecord rec = new PhotoRecord();
                rec.id = cursor.getLong(idxId);
                rec.uri = Uri.withAppendedPath(collection, String.valueOf(rec.id));
                String name = idxName >= 0 && !cursor.isNull(idxName) ? cursor.getString(idxName) : null;
                rec.name = (name == null || name.trim().isEmpty()) ? ("IMG_" + rec.id) : name;
                rec.size = idxSize >= 0 && !cursor.isNull(idxSize) ? cursor.getLong(idxSize) : 0L;
                rec.width = idxWidth >= 0 && !cursor.isNull(idxWidth) ? cursor.getInt(idxWidth) : 0;
                rec.height = idxHeight >= 0 && !cursor.isNull(idxHeight) ? cursor.getInt(idxHeight) : 0;
                rec.modified = idxModified >= 0 && !cursor.isNull(idxModified) ? cursor.getLong(idxModified) : 0L;
                rec.bucket = idxBucket >= 0 && !cursor.isNull(idxBucket) ? cursor.getString(idxBucket) : "";
                rec.relativePath = idxRelativePath >= 0 && !cursor.isNull(idxRelativePath) ? cursor.getString(idxRelativePath) : "";
                records.add(rec);
            }
        } finally {
            cursor.close();
        }
        return records;
    }

    private static Fingerprint analyzeRecord(ContentResolver resolver, PhotoRecord rec) {
        Bitmap bitmap = null;
        int[] originalSize = new int[]{0, 0};
        try {
            ImageDecoder.Source source = ImageDecoder.createSource(resolver, rec.uri);
            bitmap = ImageDecoder.decodeBitmap(source, (decoder, info, src) -> {
                Size size = info.getSize();
                originalSize[0] = size.getWidth();
                originalSize[1] = size.getHeight();
                int maxDim = Math.max(size.getWidth(), size.getHeight());
                if (maxDim > 1024) {
                    double scale = 1024.0 / maxDim;
                    int tw = Math.max(1, (int) Math.round(size.getWidth() * scale));
                    int th = Math.max(1, (int) Math.round(size.getHeight() * scale));
                    decoder.setTargetSize(tw, th);
                }
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            });
            if (bitmap == null) {
                return null;
            }
            Fingerprint fp = new Fingerprint();
            fp.id = rec.id;
            fp.uri = rec.uri;
            fp.name = rec.name;
            fp.bucket = rec.bucket;
            fp.relativePath = rec.relativePath;
            fp.sizeBytes = rec.size;
            fp.dateModified = rec.modified;
            int w = rec.width > 0 ? rec.width : originalSize[0];
            int h = rec.height > 0 ? rec.height : originalSize[1];
            if (w <= 0 || h <= 0) {
                w = bitmap.getWidth();
                h = bitmap.getHeight();
            }
            fp.width = w;
            fp.height = h;
            ImageAnalyzer.fill(bitmap, fp);
            fp.qualityScore = Fingerprint.computeQuality(fp);
            return fp;
        } catch (Exception | OutOfMemoryError e) {
            return null;
        } finally {
            if (bitmap != null && !bitmap.isRecycled()) {
                bitmap.recycle();
            }
        }
    }

    private static String safeMessage(Exception e) {
        String message = e.getMessage();
        return message == null || message.isEmpty() ? e.getClass().getSimpleName() : message;
    }
}