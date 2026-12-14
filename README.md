# SMS Exporter (Android 4.4.2 / API 19)

Lightweight, offline native Android (Java + XML) application that reads all SMS records from `Telephony.Sms.CONTENT_URI` and streams them into a UTF-8 JSON file using `android.util.JsonWriter`.

## Project Configuration
- **Package**: `com.mells.smsexporter`
- **minSdk**: `19` (Android 4.4.2 KitKat)
- **compileSdk / targetSdk**: `35`
- **Java compatibility**: `1.8`
- **Dependencies**: None (Android SDK only)

## Building the Debug APK

### Option A: GitHub Actions
Push this repository to GitHub. The workflow in `.github/workflows/build.yml` builds `app-debug.apk` on JDK 17 and uploads it as the `sms-exporter-debug-apk` artifact.

### Option B: Local Build
Ensure JDK 17 is used (if system Java is 25, uncomment `org.gradle.java.home` in `gradle.properties` or pass `-Dorg.gradle.java.home=/home/maina/Android/jdk-17`):
```bash
./gradlew assembleDebug
```
Output APK: `app/build/outputs/apk/debug/app-debug.apk`

## Installing on Tecno Y2 via ADB
1. Enable **Developer options** -> **USB debugging** on the Tecno Y2.
2. Connect via USB and verify device detection:
   ```bash
   adb devices
   ```
3. Install the APK:
   ```bash
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```

## Exporting & Transferring the JSON File
1. Open **SMS Exporter** on the Tecno Y2.
2. Verify **SMS Read Permission: Granted** (automatically granted at install on Android 4.4.2) and check the **Messages found** count.
3. Tap **Export Messages** and choose a save location (e.g., `Downloads/sms-export-YYYYMMDD-HHmmss.json`).
   - If the device's ROM lacks `DocumentsUI`, the app automatically falls back to `/sdcard/Android/data/com.mells.smsexporter/files/sms-export-YYYYMMDD-HHmmss.json`.
4. Transfer the file to your computer:
   - Via USB MTP, or
   - Via ADB:
     ```bash
     adb pull /sdcard/Download/sms-export-YYYYMMDD-HHmmss.json ./
     ```

## Exported JSON Schema (`schema_version: "1.0"`)

```json
{
  "schema_version": "1.0",
  "exported_at": "2026-12-10T17:35:00Z",
  "source": {
    "device": "TECNO Y2",
    "manufacturer": "TECNO",
    "android_version": "4.4.2",
    "sdk_int": 19
  },
  "provider_count": 2,
  "messages": [
    {
      "id": 102,
      "thread_id": 12,
      "address": "+254712345678",
      "person": null,
      "date": 1796893200000,
      "date_sent": 1796893190000,
      "protocol": 0,
      "read": 1,
      "seen": 1,
      "status": -1,
      "type": 1,
      "reply_path_present": 0,
      "subject": null,
      "body": "Hello!\nHow are you? 😊",
      "service_center": "+254722000000",
      "locked": 0,
      "error_code": 0,
      "creator": null
    }
  ],
  "exported_count": 2
}
```

### Field Notes
- All timestamps (`date`, `date_sent`) are preserved in epoch milliseconds.
- `type`: `1` = inbox (received), `2` = sent, `3` = draft, `4` = outbox, `5` = failed, `6` = queued.
- Nullable or ROM-absent columns are serialized as `null`.
- `exported_count` is verified against `provider_count` before export completes.
- `archive_id` (UUID) is included in new exports for duplicate-safe re-imports (legacy exports without `archive_id` are fingerprinted via SHA-256).

## Importing SMS Backups (Android 4.4.2 / API 19)
1. Tap **Import Messages** and select an exported `.json` backup.
2. Review the **Import Preview** (source device, export date, incoming/outgoing/draft counts, invalid records, and any already-imported count).
3. Tap **Confirm & Import** and approve the system prompt to temporarily set **SMS Exporter** as the default SMS app.
   - While temporarily default, incoming SMS broadcasts are safely persisted to `Telephony.Sms.Inbox.CONTENT_URI` by `SmsDeliverReceiver`.
4. After import finishes, approve the system prompt to **restore your previous default SMS app**.
5. Duplicate prevention: `ImportLedgerDbHelper` (`sms_import_ledger.db`) records each imported `(archive_id, source_msg_key)` so re-importing the same file or resuming an interrupted import skips already-imported messages.

### Validation Checklist (Test with a Small Backup First)
- [ ] Import 1 incoming, 1 outgoing, and 1 draft message; verify direction & timestamps in stock Messaging app.
- [ ] Import multiple messages from the same phone number; verify they group into one conversation thread.
- [ ] Import Unicode/emoji and multiline message bodies.
- [ ] Re-import the same file twice; verify duplicates are skipped via the ledger.
- [ ] Decline the default SMS switch; verify import aborts without modifying the SMS database.
- [ ] Verify the previous default SMS app is restored after import (or after an error).

