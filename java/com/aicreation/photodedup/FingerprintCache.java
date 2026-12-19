package com.aicreation.photodedup;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.HashMap;
import java.util.Map;

/**
 * 指纹缓存：图片没修改过（MediaStore 的 date_modified 与 size 不变）时，
 * 第二次扫描直接复用哈希，几百上千张照片也能很快完成。
 */
public class FingerprintCache extends SQLiteOpenHelper {
    private static final String DB_NAME = "photo_fingerprints.db";
    private static final int DB_VERSION = 1;

    public FingerprintCache(Context context) {
        super(context.getApplicationContext(), DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE fp ("
                + "id INTEGER PRIMARY KEY,"
                + "modified INTEGER,"
                + "size INTEGER,"
                + "width INTEGER,"
                + "height INTEGER,"
                + "phash INTEGER,"
                + "dhash INTEGER,"
                + "ahash INTEGER,"
                + "sharpness REAL,"
                + "hist BLOB)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        db.execSQL("DROP TABLE IF EXISTS fp");
        onCreate(db);
    }

    public Map<Long, Fingerprint> loadAll() {
        Map<Long, Fingerprint> result = new HashMap<>();
        Cursor cursor = null;
        try {
            cursor = getReadableDatabase().query("fp",
                    new String[]{"id", "modified", "size", "width", "height", "phash", "dhash", "ahash", "sharpness", "hist"},
                    null, null, null, null, null);
            while (cursor.moveToNext()) {
                byte[] blob = cursor.getBlob(9);
                if (blob == null || blob.length != 64) {
                    continue;
                }
                Fingerprint fp = new Fingerprint();
                fp.id = cursor.getLong(0);
                fp.dateModified = cursor.getLong(1);
                fp.sizeBytes = cursor.getLong(2);
                fp.width = cursor.getInt(3);
                fp.height = cursor.getInt(4);
                fp.pHash = cursor.getLong(5);
                fp.dHash = cursor.getLong(6);
                fp.aHash = cursor.getLong(7);
                fp.sharpness = cursor.getDouble(8);
                fp.hist = new int[64];
                for (int i = 0; i < 64; i++) {
                    fp.hist[i] = blob[i] & 0xFF;
                }
                result.put(fp.id, fp);
            }
        } catch (Exception ignored) {
            // 缓存损坏时直接忽略，最多重新计算一遍
            result.clear();
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
        return result;
    }

    public void save(Fingerprint fp) {
        try {
            byte[] blob = new byte[64];
            for (int i = 0; i < 64; i++) {
                blob[i] = (byte) Math.max(0, Math.min(255, fp.hist[i]));
            }
            ContentValues values = new ContentValues();
            values.put("id", fp.id);
            values.put("modified", fp.dateModified);
            values.put("size", fp.sizeBytes);
            values.put("width", fp.width);
            values.put("height", fp.height);
            values.put("phash", fp.pHash);
            values.put("dhash", fp.dHash);
            values.put("ahash", fp.aHash);
            values.put("sharpness", fp.sharpness);
            values.put("hist", blob);
            getWritableDatabase().insertWithOnConflict("fp", null, values, SQLiteDatabase.CONFLICT_REPLACE);
        } catch (Exception ignored) {
            // 写缓存失败不影响主流程
        }
    }
}