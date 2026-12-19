package com.aicreation.photodedup;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;

import java.util.ArrayList;
import java.util.List;

/**
 * 查询通过系统 MediaStore 移入回收站（is_trashed=1）的图片。
 * 注意：部分手机自带相册（如 ColorOS 相册）的“最近删除”不展示第三方应用移入回收站的照片，
 * 所以应用内提供一个“回收站”入口，直接读取 MediaStore 的回收站记录，便于查看、恢复或彻底删除。
 */
public final class TrashScanner {
    private TrashScanner() {
    }

    public static List<Fingerprint> query(Context context) {
        List<Fingerprint> result = new ArrayList<>();
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return result;
        }
        ContentResolver resolver = context.getContentResolver();
        Uri collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL);
        String[] projection = {
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.SIZE,
                MediaStore.Images.Media.WIDTH,
                MediaStore.Images.Media.HEIGHT,
                MediaStore.Images.Media.DATE_MODIFIED,
                MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
                MediaStore.Images.Media.RELATIVE_PATH
        };
        Bundle queryArgs = new Bundle();
        // MediaStore.MATCH_ONLY = 3（@hide 常量）：只返回已移入回收站的项目
        queryArgs.putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, 3);
        queryArgs.putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER,
                MediaStore.Images.Media.DATE_MODIFIED + " DESC");
        Cursor cursor = null;
        try {
            cursor = resolver.query(collection, projection, queryArgs, null);
            if (cursor == null) {
                return result;
            }
            int idxId = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID);
            int idxName = cursor.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME);
            int idxSize = cursor.getColumnIndex(MediaStore.Images.Media.SIZE);
            int idxWidth = cursor.getColumnIndex(MediaStore.Images.Media.WIDTH);
            int idxHeight = cursor.getColumnIndex(MediaStore.Images.Media.HEIGHT);
            int idxModified = cursor.getColumnIndex(MediaStore.Images.Media.DATE_MODIFIED);
            int idxBucket = cursor.getColumnIndex(MediaStore.Images.Media.BUCKET_DISPLAY_NAME);
            int idxPath = cursor.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH);
            while (cursor.moveToNext()) {
                Fingerprint fp = new Fingerprint();
                fp.id = cursor.getLong(idxId);
                fp.uri = Uri.withAppendedPath(collection, String.valueOf(fp.id));
                String rawName = idxName >= 0 && !cursor.isNull(idxName) ? cursor.getString(idxName) : null;
                fp.name = cleanTrashName(rawName, fp.id);
                fp.sizeBytes = idxSize >= 0 && !cursor.isNull(idxSize) ? cursor.getLong(idxSize) : 0L;
                fp.width = idxWidth >= 0 && !cursor.isNull(idxWidth) ? cursor.getInt(idxWidth) : 0;
                fp.height = idxHeight >= 0 && !cursor.isNull(idxHeight) ? cursor.getInt(idxHeight) : 0;
                fp.dateModified = idxModified >= 0 && !cursor.isNull(idxModified) ? cursor.getLong(idxModified) : 0L;
                fp.bucket = idxBucket >= 0 && !cursor.isNull(idxBucket) ? cursor.getString(idxBucket) : "";
                fp.relativePath = idxPath >= 0 && !cursor.isNull(idxPath) ? cursor.getString(idxPath) : "";
                result.add(fp);
            }
        } catch (Exception ignored) {
            // 某些系统/厂商 ROM 不支持该查询参数时按空回收站处理
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
        return result;
    }

    private static String cleanTrashName(String rawName, long id) {
        if (rawName == null || rawName.trim().isEmpty()) {
            return "IMG_" + id;
        }
        String name = rawName;
        if (name.startsWith(".trashed-")) {
            int secondDash = name.indexOf('-', ".trashed-".length());
            if (secondDash > 0 && secondDash + 1 < name.length()) {
                name = name.substring(secondDash + 1);
            }
        }
        return name;
    }
}