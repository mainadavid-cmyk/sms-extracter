package com.mells.smsexporter;

import android.app.role.RoleManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.provider.Telephony;
import android.util.JsonReader;
import android.util.JsonToken;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;

/**
 * Streaming UTF-8 JSON SMS importer for Android 4.4.2 (API 19+).
 * Inserts messages via Telephony.Sms ContentProvider URIs while tracking
 * imported records in ImportLedgerDbHelper for duplicate prevention.
 */
public final class SmsImporter {

    public interface ProgressListener {
        void onProgress(int processed, int total, int imported, int skipped, int failed);
    }

    public static final class ImportPreview {
        public final String archiveId;
        public final String sourceDevice;
        public final String exportedAt;
        public final int totalMessages;
        public final int incomingCount;
        public final int outgoingCount;
        public final int draftCount;
        public final int otherValidCount;
        public final int invalidCount;
        public final int previouslyImportedCount;

        public ImportPreview(
                String archiveId,
                String sourceDevice,
                String exportedAt,
                int totalMessages,
                int incomingCount,
                int outgoingCount,
                int draftCount,
                int otherValidCount,
                int invalidCount,
                int previouslyImportedCount
        ) {
            this.archiveId = archiveId;
            this.sourceDevice = sourceDevice;
            this.exportedAt = exportedAt;
            this.totalMessages = totalMessages;
            this.incomingCount = incomingCount;
            this.outgoingCount = outgoingCount;
            this.draftCount = draftCount;
            this.otherValidCount = otherValidCount;
            this.invalidCount = invalidCount;
            this.previouslyImportedCount = previouslyImportedCount;
        }
    }

    public static final class ImportResult {
        public final int totalRecords;
        public final int importedCount;
        public final int skippedCount;
        public final int failedCount;
        public final List<String> failureSamples;

        public ImportResult(
                int totalRecords,
                int importedCount,
                int skippedCount,
                int failedCount,
                List<String> failureSamples
        ) {
            this.totalRecords = totalRecords;
            this.importedCount = importedCount;
            this.skippedCount = skippedCount;
            this.failedCount = failedCount;
            this.failureSamples = failureSamples;
        }
    }

    private static final class ParsedMessage {
        Long id;
        Long threadId;
        String address;
        Long person;
        Long date;
        Long dateSent;
        Integer protocol;
        Integer read;
        Integer seen;
        Integer status;
        Integer type;
        Integer replyPathPresent;
        String subject;
        String body;
        String serviceCenter;
        Integer locked;
        Integer errorCode;
    }

    public static boolean isDefaultSmsApp(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            RoleManager rm = (RoleManager) context.getSystemService(Context.ROLE_SERVICE);
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_SMS)) {
                return rm.isRoleHeld(RoleManager.ROLE_SMS);
            }
        }
        String currentDefault = Telephony.Sms.getDefaultSmsPackage(context);
        return context.getPackageName().equals(currentDefault);
    }

    private SmsImporter() {
    }

    public static String computeSha256(InputStream inputStream) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            BufferedInputStream bis = new BufferedInputStream(inputStream);
            byte[] buffer = new byte[8192];
            int read;
            while ((read = bis.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
            byte[] hash = digest.digest();
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                hex.append(String.format("%02x", b & 0xff));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 unavailable", e);
        }
    }

    public static ImportPreview previewBackup(
            InputStream inputStream,
            String fileSha256,
            ImportLedgerDbHelper ledger
    ) throws IOException {
        JsonReader reader = new JsonReader(new InputStreamReader(new BufferedInputStream(inputStream), StandardCharsets.UTF_8));
        String archiveId = null;
        String sourceDevice = null;
        String exportedAt = null;
        boolean hasMessagesArray = false;

        int total = 0;
        int incoming = 0;
        int outgoing = 0;
        int draft = 0;
        int otherValid = 0;
        int invalid = 0;

        try {
            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                throw new IOException("Invalid backup format: root must be a JSON object.");
            }
            reader.beginObject();
            while (reader.hasNext()) {
                String name = reader.nextName();
                if ("archive_id".equals(name)) {
                    archiveId = nextStringOrNull(reader);
                } else if ("exported_at".equals(name)) {
                    exportedAt = nextStringOrNull(reader);
                } else if ("source".equals(name)) {
                    sourceDevice = readSourceDevice(reader);
                } else if ("messages".equals(name)) {
                    hasMessagesArray = true;
                    if (reader.peek() != JsonToken.BEGIN_ARRAY) {
                        throw new IOException("Invalid backup format: 'messages' must be an array.");
                    }
                    reader.beginArray();
                    while (reader.hasNext()) {
                        total++;
                        try {
                            ParsedMessage msg = readMessageObject(reader);
                            if (!isValidMessage(msg)) {
                                invalid++;
                            } else {
                                int t = msg.type;
                                if (t == Telephony.Sms.MESSAGE_TYPE_INBOX) {
                                    incoming++;
                                } else if (t == Telephony.Sms.MESSAGE_TYPE_SENT) {
                                    outgoing++;
                                } else if (t == Telephony.Sms.MESSAGE_TYPE_DRAFT) {
                                    draft++;
                                } else if (isSupportedSmsType(t)) {
                                    otherValid++;
                                } else {
                                    invalid++;
                                }
                            }
                        } catch (Exception e) {
                            invalid++;
                        }
                    }
                    reader.endArray();
                } else {
                    reader.skipValue();
                }
            }
            reader.endObject();

            if (!hasMessagesArray) {
                throw new IOException("Invalid backup format: missing 'messages' array.");
            }

            String resolvedArchiveId = (archiveId != null && !archiveId.trim().isEmpty())
                    ? archiveId.trim()
                    : ("sha256:" + fileSha256);

            int previouslyImported = ledger != null ? ledger.getImportedCountForArchive(resolvedArchiveId) : 0;

            return new ImportPreview(
                    resolvedArchiveId,
                    sourceDevice,
                    exportedAt,
                    total,
                    incoming,
                    outgoing,
                    draft,
                    otherValid,
                    invalid,
                    previouslyImported
            );
        } finally {
            try {
                reader.close();
            } catch (IOException ignored) {
            }
        }
    }

    public static ImportResult importFromStream(
            Context context,
            InputStream inputStream,
            ImportPreview preview,
            ImportLedgerDbHelper ledger,
            ProgressListener listener
    ) throws IOException {
        if (!isDefaultSmsApp(context)) {
            String currentDefault = Telephony.Sms.getDefaultSmsPackage(context);
            throw new IOException("SMS Exporter is not the default SMS app (current: " + currentDefault + ").");
        }

        ContentResolver resolver = context.getContentResolver();
        JsonReader reader = new JsonReader(new InputStreamReader(new BufferedInputStream(inputStream), StandardCharsets.UTF_8));

        int total = preview.totalMessages;
        int processed = 0;
        int imported = 0;
        int skipped = 0;
        int failed = 0;
        List<String> failureSamples = new ArrayList<String>();

        ledger.upsertBatch(
                preview.archiveId,
                preview.sourceDevice,
                preview.exportedAt,
                total,
                0,
                0,
                0,
                "IN_PROGRESS"
        );

        try {
            reader.beginObject();
            while (reader.hasNext()) {
                String name = reader.nextName();
                if ("messages".equals(name)) {
                    reader.beginArray();
                    while (reader.hasNext()) {
                        processed++;
                        ParsedMessage msg;
                        try {
                            msg = readMessageObject(reader);
                        } catch (Exception e) {
                            failed++;
                            addFailureSample(failureSamples, "Record #" + processed + ": malformed JSON (" + e.getMessage() + ")");
                            notifyProgress(listener, processed, total, imported, skipped, failed);
                            continue;
                        }

                        if (!isValidMessage(msg) || !isSupportedSmsType(msg.type)) {
                            failed++;
                            addFailureSample(failureSamples, "Record #" + processed + " (id=" + msg.id + "): invalid or unsupported type (" + msg.type + ")");
                            notifyProgress(listener, processed, total, imported, skipped, failed);
                            continue;
                        }

                        String sourceKey = buildSourceMessageKey(msg, processed);
                        if (ledger.isMessageImported(preview.archiveId, sourceKey)) {
                            skipped++;
                            notifyProgress(listener, processed, total, imported, skipped, failed);
                            continue;
                        }

                        try {
                            Uri targetUri = uriForSmsType(msg.type);
                            ContentValues cv = buildContentValues(msg);
                            Uri inserted = resolver.insert(targetUri, cv);
                            if (inserted != null) {
                                ledger.recordImportedMessage(
                                        preview.archiveId,
                                        sourceKey,
                                        msg.threadId,
                                        inserted.toString()
                                );
                                imported++;
                            } else {
                                failed++;
                                addFailureSample(failureSamples, "Record #" + processed + " (id=" + msg.id + "): ContentProvider returned null URI.");
                            }
                        } catch (Exception e) {
                            failed++;
                            addFailureSample(failureSamples, "Record #" + processed + " (id=" + msg.id + "): " + e.getMessage());
                        }

                        if (processed % 25 == 0 || processed == total) {
                            notifyProgress(listener, processed, total, imported, skipped, failed);
                        }
                    }
                    reader.endArray();
                } else {
                    reader.skipValue();
                }
            }
            reader.endObject();

            String finalStatus = (failed == 0) ? "COMPLETED" : "COMPLETED_WITH_ERRORS";
            ledger.upsertBatch(
                    preview.archiveId,
                    preview.sourceDevice,
                    preview.exportedAt,
                    processed,
                    imported,
                    skipped,
                    failed,
                    finalStatus
            );

            notifyProgress(listener, processed, total, imported, skipped, failed);
            return new ImportResult(processed, imported, skipped, failed, failureSamples);
        } finally {
            try {
                reader.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static void notifyProgress(
            ProgressListener listener,
            int processed,
            int total,
            int imported,
            int skipped,
            int failed
    ) {
        if (listener != null) {
            listener.onProgress(processed, total, imported, skipped, failed);
        }
    }

    private static void addFailureSample(List<String> samples, String message) {
        if (samples.size() < 10) {
            samples.add(message);
        }
    }

    private static String buildSourceMessageKey(ParsedMessage msg, int recordIndex) {
        if (msg.id != null) {
            return "id:" + msg.id;
        }
        return "idx:" + recordIndex + ":" + (msg.address != null ? msg.address : "")
                + ":" + msg.date + ":" + msg.type;
    }

    private static boolean isValidMessage(ParsedMessage msg) {
        if (msg.date == null || msg.type == null) {
            return false;
        }
        // Drafts (type 3) may occasionally have an empty/null address.
        if (msg.type != Telephony.Sms.MESSAGE_TYPE_DRAFT
                && (msg.address == null || msg.address.trim().isEmpty())) {
            return false;
        }
        return true;
    }

    private static boolean isSupportedSmsType(int type) {
        return type == Telephony.Sms.MESSAGE_TYPE_INBOX
                || type == Telephony.Sms.MESSAGE_TYPE_SENT
                || type == Telephony.Sms.MESSAGE_TYPE_DRAFT
                || type == Telephony.Sms.MESSAGE_TYPE_OUTBOX
                || type == Telephony.Sms.MESSAGE_TYPE_FAILED
                || type == Telephony.Sms.MESSAGE_TYPE_QUEUED;
    }

    private static Uri uriForSmsType(int type) {
        switch (type) {
            case Telephony.Sms.MESSAGE_TYPE_INBOX:
                return Telephony.Sms.Inbox.CONTENT_URI;
            case Telephony.Sms.MESSAGE_TYPE_SENT:
                return Telephony.Sms.Sent.CONTENT_URI;
            case Telephony.Sms.MESSAGE_TYPE_DRAFT:
                return Telephony.Sms.Draft.CONTENT_URI;
            case Telephony.Sms.MESSAGE_TYPE_OUTBOX:
                return Telephony.Sms.Outbox.CONTENT_URI;
            case Telephony.Sms.MESSAGE_TYPE_FAILED:
            case Telephony.Sms.MESSAGE_TYPE_QUEUED:
            default:
                return Telephony.Sms.CONTENT_URI;
        }
    }

    private static ContentValues buildContentValues(ParsedMessage msg) {
        ContentValues cv = new ContentValues();
        if (msg.address != null) {
            cv.put(Telephony.Sms.ADDRESS, msg.address);
        }
        cv.put(Telephony.Sms.BODY, msg.body != null ? msg.body : "");
        cv.put(Telephony.Sms.DATE, msg.date);
        if (msg.dateSent != null) {
            cv.put(Telephony.Sms.DATE_SENT, msg.dateSent);
        }
        cv.put(Telephony.Sms.TYPE, msg.type);
        if (msg.read != null) {
            cv.put(Telephony.Sms.READ, msg.read);
        } else {
            cv.put(Telephony.Sms.READ, 1);
        }
        if (msg.seen != null) {
            cv.put("seen", msg.seen);
        } else {
            cv.put("seen", 1);
        }
        if (msg.status != null) {
            cv.put(Telephony.Sms.STATUS, msg.status);
        }
        if (msg.protocol != null) {
            cv.put(Telephony.Sms.PROTOCOL, msg.protocol);
        }
        if (msg.replyPathPresent != null) {
            cv.put(Telephony.Sms.REPLY_PATH_PRESENT, msg.replyPathPresent);
        }
        if (msg.serviceCenter != null) {
            cv.put(Telephony.Sms.SERVICE_CENTER, msg.serviceCenter);
        }
        if (msg.subject != null) {
            cv.put(Telephony.Sms.SUBJECT, msg.subject);
        }
        if (msg.errorCode != null) {
            cv.put(Telephony.Sms.ERROR_CODE, msg.errorCode);
        }
        if (msg.locked != null) {
            cv.put(Telephony.Sms.LOCKED, msg.locked);
        }
        if (msg.person != null && msg.person > 0) {
            cv.put(Telephony.Sms.PERSON, msg.person);
        }
        // Intentionally omit _id, thread_id, and creator so SmsProvider assigns local IDs and resolves thread_id from address.
        return cv;
    }

    private static String readSourceDevice(JsonReader reader) throws IOException {
        if (reader.peek() == JsonToken.NULL) {
            reader.nextNull();
            return null;
        }
        String device = null;
        String androidVer = null;
        reader.beginObject();
        while (reader.hasNext()) {
            String key = reader.nextName();
            if ("device".equals(key)) {
                device = nextStringOrNull(reader);
            } else if ("android_version".equals(key)) {
                androidVer = nextStringOrNull(reader);
            } else {
                reader.skipValue();
            }
        }
        reader.endObject();
        if (device != null && androidVer != null) {
            return device + " (Android " + androidVer + ")";
        }
        return device;
    }

    private static ParsedMessage readMessageObject(JsonReader reader) throws IOException {
        ParsedMessage msg = new ParsedMessage();
        reader.beginObject();
        while (reader.hasNext()) {
            String key = reader.nextName();
            if ("id".equals(key)) {
                msg.id = nextLongOrNull(reader);
            } else if ("thread_id".equals(key)) {
                msg.threadId = nextLongOrNull(reader);
            } else if ("address".equals(key)) {
                msg.address = nextStringOrNull(reader);
            } else if ("person".equals(key)) {
                msg.person = nextLongOrNull(reader);
            } else if ("date".equals(key)) {
                msg.date = nextLongOrNull(reader);
            } else if ("date_sent".equals(key)) {
                msg.dateSent = nextLongOrNull(reader);
            } else if ("protocol".equals(key)) {
                msg.protocol = nextIntOrNull(reader);
            } else if ("read".equals(key)) {
                msg.read = nextIntOrNull(reader);
            } else if ("seen".equals(key)) {
                msg.seen = nextIntOrNull(reader);
            } else if ("status".equals(key)) {
                msg.status = nextIntOrNull(reader);
            } else if ("type".equals(key)) {
                msg.type = nextIntOrNull(reader);
            } else if ("reply_path_present".equals(key)) {
                msg.replyPathPresent = nextIntOrNull(reader);
            } else if ("subject".equals(key)) {
                msg.subject = nextStringOrNull(reader);
            } else if ("body".equals(key)) {
                msg.body = nextStringOrNull(reader);
            } else if ("service_center".equals(key)) {
                msg.serviceCenter = nextStringOrNull(reader);
            } else if ("locked".equals(key)) {
                msg.locked = nextIntOrNull(reader);
            } else if ("error_code".equals(key)) {
                msg.errorCode = nextIntOrNull(reader);
            } else {
                reader.skipValue();
            }
        }
        reader.endObject();
        return msg;
    }

    private static String nextStringOrNull(JsonReader reader) throws IOException {
        if (reader.peek() == JsonToken.NULL) {
            reader.nextNull();
            return null;
        }
        return reader.nextString();
    }

    private static Long nextLongOrNull(JsonReader reader) throws IOException {
        if (reader.peek() == JsonToken.NULL) {
            reader.nextNull();
            return null;
        }
        return reader.nextLong();
    }

    private static Integer nextIntOrNull(JsonReader reader) throws IOException {
        if (reader.peek() == JsonToken.NULL) {
            reader.nextNull();
            return null;
        }
        return reader.nextInt();
    }
}
