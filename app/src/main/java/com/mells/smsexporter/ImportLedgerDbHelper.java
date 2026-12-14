package com.mells.smsexporter;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

/**
 * Application-private SQLite ledger that tracks imported backup archives and individual
 * source message keys to prevent duplicate imports across retries or interruptions.
 */
public final class ImportLedgerDbHelper extends SQLiteOpenHelper {

    private static final String DB_NAME = "sms_import_ledger.db";
    private static final int DB_VERSION = 1;

    private static final String TABLE_BATCHES = "import_batches";
    private static final String TABLE_MESSAGES = "imported_messages";

    public ImportLedgerDbHelper(Context context) {
        super(context.getApplicationContext(), DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL(
                "CREATE TABLE " + TABLE_BATCHES + " ("
                        + "archive_id TEXT PRIMARY KEY, "
                        + "source_device TEXT, "
                        + "exported_at TEXT, "
                        + "total_count INTEGER NOT NULL DEFAULT 0, "
                        + "imported_count INTEGER NOT NULL DEFAULT 0, "
                        + "skipped_count INTEGER NOT NULL DEFAULT 0, "
                        + "failed_count INTEGER NOT NULL DEFAULT 0, "
                        + "status TEXT NOT NULL, "
                        + "updated_at INTEGER NOT NULL"
                        + ")"
        );

        db.execSQL(
                "CREATE TABLE " + TABLE_MESSAGES + " ("
                        + "archive_id TEXT NOT NULL, "
                        + "source_msg_key TEXT NOT NULL, "
                        + "source_thread_id INTEGER, "
                        + "dest_msg_uri TEXT, "
                        + "imported_at INTEGER NOT NULL, "
                        + "PRIMARY KEY (archive_id, source_msg_key)"
                        + ")"
        );
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // Initial schema version 1.
    }

    public void upsertBatch(
            String archiveId,
            String sourceDevice,
            String exportedAt,
            int totalCount,
            int importedCount,
            int skippedCount,
            int failedCount,
            String status
    ) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("archive_id", archiveId);
        cv.put("source_device", sourceDevice);
        cv.put("exported_at", exportedAt);
        cv.put("total_count", totalCount);
        cv.put("imported_count", importedCount);
        cv.put("skipped_count", skippedCount);
        cv.put("failed_count", failedCount);
        cv.put("status", status);
        cv.put("updated_at", System.currentTimeMillis());
        db.insertWithOnConflict(TABLE_BATCHES, null, cv, SQLiteDatabase.CONFLICT_REPLACE);
    }

    public boolean isMessageImported(String archiveId, String sourceMsgKey) {
        SQLiteDatabase db = getReadableDatabase();
        Cursor cursor = null;
        try {
            cursor = db.rawQuery(
                    "SELECT 1 FROM " + TABLE_MESSAGES
                            + " WHERE archive_id = ? AND source_msg_key = ? LIMIT 1",
                    new String[]{archiveId, sourceMsgKey}
            );
            return cursor.moveToFirst();
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
    }

    public void recordImportedMessage(
            String archiveId,
            String sourceMsgKey,
            Long sourceThreadId,
            String destMsgUri
    ) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues cv = new ContentValues();
        cv.put("archive_id", archiveId);
        cv.put("source_msg_key", sourceMsgKey);
        if (sourceThreadId != null) {
            cv.put("source_thread_id", sourceThreadId);
        } else {
            cv.putNull("source_thread_id");
        }
        cv.put("dest_msg_uri", destMsgUri);
        cv.put("imported_at", System.currentTimeMillis());
        db.insertWithOnConflict(TABLE_MESSAGES, null, cv, SQLiteDatabase.CONFLICT_IGNORE);
    }

    public int getImportedCountForArchive(String archiveId) {
        SQLiteDatabase db = getReadableDatabase();
        Cursor cursor = null;
        try {
            cursor = db.rawQuery(
                    "SELECT COUNT(*) FROM " + TABLE_MESSAGES + " WHERE archive_id = ?",
                    new String[]{archiveId}
            );
            if (cursor.moveToFirst()) {
                return cursor.getInt(0);
            }
            return 0;
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
    }
}
