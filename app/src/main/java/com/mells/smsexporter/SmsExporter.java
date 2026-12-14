package com.mells.smsexporter;

import android.content.ContentResolver;
import android.database.Cursor;
import android.os.Build;
import android.provider.Telephony;
import android.util.JsonWriter;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.UUID;

/**
 * Read-only SMS database extractor and streaming UTF-8 JSON exporter.
 * Designed for Android 4.4.2 (API 19) compatibility with O(1) memory overhead.
 */
public final class SmsExporter {

    public static final String SCHEMA_VERSION = "1.0";

    public interface ProgressListener {
        void onProgress(int exportedCount, int totalCount);
    }

    public static final class ExportResult {
        public final int providerCount;
        public final int exportedCount;

        public ExportResult(int providerCount, int exportedCount) {
            this.providerCount = providerCount;
            this.exportedCount = exportedCount;
        }
    }

    private SmsExporter() {
    }

    /**
     * Queries the native SMS ContentProvider for the total number of SMS records.
     * Does not modify, delete, or mark any messages.
     */
    public static int countMessages(ContentResolver resolver) throws IOException {
        Cursor cursor = null;
        try {
            cursor = resolver.query(
                    Telephony.Sms.CONTENT_URI,
                    new String[]{Telephony.Sms._ID},
                    null,
                    null,
                    null
            );
            if (cursor == null) {
                throw new IOException("SMS ContentProvider returned null cursor.");
            }
            return cursor.getCount();
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
    }

    /**
     * Streams all SMS records from Telephony.Sms.CONTENT_URI directly into a UTF-8 JSON file.
     *
     * @throws IOException if querying, reading, or writing fails, or if exported count mismatches provider count.
     */
    public static ExportResult exportToStream(
            ContentResolver resolver,
            OutputStream outputStream,
            ProgressListener listener
    ) throws IOException {
        Cursor cursor = null;
        JsonWriter writer = null;
        try {
            // Query with null projection so ROM-specific missing columns never throw SQLiteException.
            cursor = resolver.query(
                    Telephony.Sms.CONTENT_URI,
                    null,
                    null,
                    null,
                    Telephony.Sms.DATE + " ASC, " + Telephony.Sms._ID + " ASC"
            );
            if (cursor == null) {
                throw new IOException("SMS ContentProvider returned null cursor. Ensure SMS read permission is granted.");
            }

            final int providerCount = cursor.getCount();
            writer = new JsonWriter(new BufferedWriter(new OutputStreamWriter(outputStream, StandardCharsets.UTF_8)));
            writer.setIndent("  ");

            writer.beginObject();
            writer.name("schema_version").value(SCHEMA_VERSION);
            writer.name("archive_id").value(UUID.randomUUID().toString());
            writer.name("exported_at").value(formatIsoUtcNow());

            writer.name("source");
            writer.beginObject();
            writer.name("device").value(Build.MODEL);
            writer.name("manufacturer").value(Build.MANUFACTURER);
            writer.name("android_version").value(Build.VERSION.RELEASE);
            writer.name("sdk_int").value(Build.VERSION.SDK_INT);
            writer.endObject();

            writer.name("provider_count").value(providerCount);

            // Cache column indices once before iterating.
            final int idxId = cursor.getColumnIndex(Telephony.Sms._ID);
            final int idxThreadId = cursor.getColumnIndex(Telephony.Sms.THREAD_ID);
            final int idxAddress = cursor.getColumnIndex(Telephony.Sms.ADDRESS);
            final int idxPerson = cursor.getColumnIndex(Telephony.Sms.PERSON);
            final int idxDate = cursor.getColumnIndex(Telephony.Sms.DATE);
            final int idxDateSent = cursor.getColumnIndex(Telephony.Sms.DATE_SENT);
            final int idxProtocol = cursor.getColumnIndex(Telephony.Sms.PROTOCOL);
            final int idxRead = cursor.getColumnIndex(Telephony.Sms.READ);
            final int idxSeen = cursor.getColumnIndex("seen");
            final int idxStatus = cursor.getColumnIndex(Telephony.Sms.STATUS);
            final int idxType = cursor.getColumnIndex(Telephony.Sms.TYPE);
            final int idxReplyPath = cursor.getColumnIndex(Telephony.Sms.REPLY_PATH_PRESENT);
            final int idxSubject = cursor.getColumnIndex(Telephony.Sms.SUBJECT);
            final int idxBody = cursor.getColumnIndex(Telephony.Sms.BODY);
            final int idxServiceCenter = cursor.getColumnIndex(Telephony.Sms.SERVICE_CENTER);
            final int idxLocked = cursor.getColumnIndex(Telephony.Sms.LOCKED);
            final int idxErrorCode = cursor.getColumnIndex(Telephony.Sms.ERROR_CODE);
            final int idxCreator = cursor.getColumnIndex("creator");

            writer.name("messages");
            writer.beginArray();

            int exportedCount = 0;
            while (cursor.moveToNext()) {
                writer.beginObject();
                writeLongOrNull(writer, "id", cursor, idxId);
                writeLongOrNull(writer, "thread_id", cursor, idxThreadId);
                writeStringOrNull(writer, "address", cursor, idxAddress);
                writeLongOrNull(writer, "person", cursor, idxPerson);
                writeLongOrNull(writer, "date", cursor, idxDate);
                writeLongOrNull(writer, "date_sent", cursor, idxDateSent);
                writeIntOrNull(writer, "protocol", cursor, idxProtocol);
                writeIntOrNull(writer, "read", cursor, idxRead);
                writeIntOrNull(writer, "seen", cursor, idxSeen);
                writeIntOrNull(writer, "status", cursor, idxStatus);
                writeIntOrNull(writer, "type", cursor, idxType);
                writeIntOrNull(writer, "reply_path_present", cursor, idxReplyPath);
                writeStringOrNull(writer, "subject", cursor, idxSubject);
                writeStringOrNull(writer, "body", cursor, idxBody);
                writeStringOrNull(writer, "service_center", cursor, idxServiceCenter);
                writeIntOrNull(writer, "locked", cursor, idxLocked);
                writeIntOrNull(writer, "error_code", cursor, idxErrorCode);
                writeStringOrNull(writer, "creator", cursor, idxCreator);
                writer.endObject();

                exportedCount++;
                if (listener != null && (exportedCount % 50 == 0 || exportedCount == providerCount)) {
                    listener.onProgress(exportedCount, providerCount);
                }
            }

            writer.endArray();
            writer.name("exported_count").value(exportedCount);
            writer.endObject();
            writer.flush();

            if (exportedCount != providerCount) {
                throw new IOException(
                        "Record count mismatch: provider reported " + providerCount
                                + " records, but exported " + exportedCount + "."
                );
            }

            return new ExportResult(providerCount, exportedCount);
        } finally {
            if (cursor != null) {
                cursor.close();
            }
            if (writer != null) {
                try {
                    writer.close();
                } catch (IOException ignored) {
                    // Preserve primary exception if already throwing.
                }
            }
        }
    }

    private static void writeLongOrNull(JsonWriter writer, String name, Cursor cursor, int colIndex)
            throws IOException {
        writer.name(name);
        if (colIndex < 0 || cursor.isNull(colIndex)) {
            writer.nullValue();
        } else {
            writer.value(cursor.getLong(colIndex));
        }
    }

    private static void writeIntOrNull(JsonWriter writer, String name, Cursor cursor, int colIndex)
            throws IOException {
        writer.name(name);
        if (colIndex < 0 || cursor.isNull(colIndex)) {
            writer.nullValue();
        } else {
            writer.value(cursor.getInt(colIndex));
        }
    }

    private static void writeStringOrNull(JsonWriter writer, String name, Cursor cursor, int colIndex)
            throws IOException {
        writer.name(name);
        if (colIndex < 0 || cursor.isNull(colIndex)) {
            writer.nullValue();
        } else {
            writer.value(cursor.getString(colIndex));
        }
    }

    static String formatIsoUtcNow() {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
        return sdf.format(new Date());
    }
}
