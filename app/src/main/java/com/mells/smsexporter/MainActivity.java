package com.mells.smsexporter;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.role.RoleManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.provider.Telephony;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final int REQ_READ_SMS = 1001;
    private static final int REQ_CREATE_DOCUMENT = 1002;
    private static final int REQ_OPEN_BACKUP = 1003;
    private static final int REQ_SET_DEFAULT_SMS = 1004;
    private static final int REQ_RESTORE_DEFAULT_SMS = 1005;

    private static final String PREFS_NAME = "sms_importer_prefs";
    private static final String KEY_PREV_DEFAULT_SMS = "previous_default_sms_pkg";

    private TextView tvPermissionStatus;
    private Button btnGrantPermission;
    private TextView tvMessageCount;
    private Button btnRefreshCount;
    private Button btnExport;
    private Button btnImport;
    private LinearLayout layoutImportPreview;
    private TextView tvImportPreview;
    private Button btnConfirmImport;
    private Button btnCancelImport;
    private ProgressBar progressBar;
    private TextView tvStatus;
    private TextView tvExportLocation;
    private TextView tvDefaultSmsWarning;
    private Button btnRestoreDefaultSms;
    private TextView tvError;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private ImportLedgerDbHelper ledgerDbHelper;

    private boolean isBusy = false;
    private Uri pendingImportUri;
    private SmsImporter.ImportPreview pendingImportPreview;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        ledgerDbHelper = new ImportLedgerDbHelper(this);

        tvPermissionStatus = findViewById(R.id.tv_permission_status);
        btnGrantPermission = findViewById(R.id.btn_grant_permission);
        tvMessageCount = findViewById(R.id.tv_message_count);
        btnRefreshCount = findViewById(R.id.btn_refresh_count);
        btnExport = findViewById(R.id.btn_export);
        btnImport = findViewById(R.id.btn_import);
        layoutImportPreview = findViewById(R.id.layout_import_preview);
        tvImportPreview = findViewById(R.id.tv_import_preview);
        btnConfirmImport = findViewById(R.id.btn_confirm_import);
        btnCancelImport = findViewById(R.id.btn_cancel_import);
        progressBar = findViewById(R.id.progress_bar);
        tvStatus = findViewById(R.id.tv_status);
        tvExportLocation = findViewById(R.id.tv_export_location);
        tvDefaultSmsWarning = findViewById(R.id.tv_default_sms_warning);
        btnRestoreDefaultSms = findViewById(R.id.btn_restore_default_sms);
        tvError = findViewById(R.id.tv_error);

        btnGrantPermission.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                requestSmsPermission();
            }
        });

        btnRefreshCount.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                loadMessageCount();
            }
        });

        btnExport.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startExportFlow();
            }
        });

        btnImport.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startImportFilePicker();
            }
        });

        btnConfirmImport.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmAndRequestDefaultSms();
            }
        });

        btnCancelImport.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                clearPendingImport();
                tvStatus.setText(R.string.status_idle);
            }
        });

        btnRestoreDefaultSms.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                requestRestoreDefaultSms();
            }
        });

        updatePermissionUi();
        if (hasSmsPermission()) {
            loadMessageCount();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!isBusy) {
            updateDefaultSmsWarningUi();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
        if (ledgerDbHelper != null) {
            ledgerDbHelper.close();
        }
    }

    private boolean hasSmsPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return checkCallingOrSelfPermission(Manifest.permission.READ_SMS)
                    == PackageManager.PERMISSION_GRANTED;
        }
        return checkSelfPermission(Manifest.permission.READ_SMS)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void requestSmsPermission() {
        clearError();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            requestPermissions(new String[]{Manifest.permission.READ_SMS}, REQ_READ_SMS);
        } else {
            updatePermissionUi();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_READ_SMS) {
            updatePermissionUi();
            if (hasSmsPermission()) {
                loadMessageCount();
            } else {
                showError("SMS read permission was denied. Grant permission to read and export messages.");
            }
        }
    }

    private void updatePermissionUi() {
        boolean granted = hasSmsPermission();
        if (granted) {
            tvPermissionStatus.setText(R.string.permission_granted);
            btnGrantPermission.setVisibility(View.GONE);
        } else {
            tvPermissionStatus.setText(R.string.permission_required);
            btnGrantPermission.setVisibility(View.VISIBLE);
        }
        btnRefreshCount.setEnabled(granted && !isBusy);
        btnExport.setEnabled(granted && !isBusy);
        btnImport.setEnabled(!isBusy);
        btnConfirmImport.setEnabled(!isBusy && pendingImportPreview != null);
        btnCancelImport.setEnabled(!isBusy);
    }

    private void loadMessageCount() {
        if (!hasSmsPermission() || isBusy) {
            return;
        }
        clearError();
        tvMessageCount.setText(R.string.messages_count_loading);

        executor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final int count = SmsExporter.countMessages(getContentResolver());
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing()) {
                                return;
                            }
                            tvMessageCount.setText(String.format(Locale.US, "Messages found: %,d", count));
                        }
                    });
                } catch (final Exception e) {
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing()) {
                                return;
                            }
                            tvMessageCount.setText(R.string.messages_count_unknown);
                            showError("Failed to count messages: " + safeMessage(e));
                        }
                    });
                }
            }
        });
    }

    // --- EXPORT FLOW ---

    private void startExportFlow() {
        if (!hasSmsPermission() || isBusy) {
            return;
        }
        clearError();
        tvExportLocation.setVisibility(View.GONE);

        String defaultFileName = buildDefaultFileName();
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/json");
        intent.putExtra(Intent.EXTRA_TITLE, defaultFileName);

        if (intent.resolveActivity(getPackageManager()) != null) {
            startActivityForResult(intent, REQ_CREATE_DOCUMENT);
        } else {
            exportToFallbackFile(defaultFileName);
        }
    }

    private void exportToUri(final Uri uri) {
        setBusy(true, getString(R.string.status_exporting));
        executor.execute(new Runnable() {
            @Override
            public void run() {
                OutputStream out = null;
                try {
                    out = getContentResolver().openOutputStream(uri, "w");
                    if (out == null) {
                        throw new IOException("Unable to open output stream for selected destination.");
                    }
                    final SmsExporter.ExportResult result = runExport(out);
                    postExportSuccess(result, uri.toString());
                } catch (final Exception e) {
                    postExportFailure(e);
                } finally {
                    closeQuietly(out);
                }
            }
        });
    }

    private void exportToFallbackFile(final String fileName) {
        File dir = getExternalFilesDir(null);
        if (dir == null) {
            dir = getFilesDir();
        }
        final File outFile = new File(dir, fileName);
        setBusy(true, getString(R.string.status_exporting));

        executor.execute(new Runnable() {
            @Override
            public void run() {
                OutputStream out = null;
                try {
                    out = new FileOutputStream(outFile);
                    final SmsExporter.ExportResult result = runExport(out);
                    postExportSuccess(result, outFile.getAbsolutePath());
                } catch (final Exception e) {
                    postExportFailure(e);
                } finally {
                    closeQuietly(out);
                }
            }
        });
    }

    private SmsExporter.ExportResult runExport(OutputStream out) throws IOException {
        return SmsExporter.exportToStream(getContentResolver(), out, new SmsExporter.ProgressListener() {
            @Override
            public void onProgress(final int exportedCount, final int totalCount) {
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing()) {
                            return;
                        }
                        if (totalCount > 0) {
                            progressBar.setIndeterminate(false);
                            progressBar.setMax(totalCount);
                            progressBar.setProgress(exportedCount);
                            tvStatus.setText(String.format(
                                    Locale.US,
                                    "Exporting %,d of %,d messages…",
                                    exportedCount,
                                    totalCount
                            ));
                        }
                    }
                });
            }
        });
    }

    private void postExportSuccess(final SmsExporter.ExportResult result, final String location) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (isFinishing()) {
                    return;
                }
                setBusy(false, String.format(
                        Locale.US,
                        "Export complete: %,d of %,d messages exported.",
                        result.exportedCount,
                        result.providerCount
                ));
                tvMessageCount.setText(String.format(Locale.US, "Messages found: %,d", result.providerCount));
                tvExportLocation.setText("Saved to:\n" + location);
                tvExportLocation.setVisibility(View.VISIBLE);
            }
        });
    }

    private void postExportFailure(final Exception e) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (isFinishing()) {
                    return;
                }
                setBusy(false, "Export failed.");
                showError("Export error: " + safeMessage(e));
            }
        });
    }

    // --- IMPORT FLOW ---

    private void startImportFilePicker() {
        if (isBusy) {
            return;
        }
        clearError();
        clearPendingImport();

        Intent openDoc = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        openDoc.addCategory(Intent.CATEGORY_OPENABLE);
        openDoc.setType("*/*");

        if (openDoc.resolveActivity(getPackageManager()) != null) {
            startActivityForResult(openDoc, REQ_OPEN_BACKUP);
        } else {
            Intent getContent = new Intent(Intent.ACTION_GET_CONTENT);
            getContent.addCategory(Intent.CATEGORY_OPENABLE);
            getContent.setType("*/*");
            startActivityForResult(Intent.createChooser(getContent, "Select SMS JSON Backup"), REQ_OPEN_BACKUP);
        }
    }

    private void validateBackupForPreview(final Uri uri) {
        setBusy(true, getString(R.string.status_validating_backup));
        executor.execute(new Runnable() {
            @Override
            public void run() {
                InputStream hashStream = null;
                InputStream parseStream = null;
                try {
                    hashStream = getContentResolver().openInputStream(uri);
                    if (hashStream == null) {
                        throw new IOException("Unable to open selected file.");
                    }
                    String sha256 = SmsImporter.computeSha256(hashStream);
                    closeQuietly(hashStream);
                    hashStream = null;

                    parseStream = getContentResolver().openInputStream(uri);
                    if (parseStream == null) {
                        throw new IOException("Unable to re-open selected file.");
                    }
                    final SmsImporter.ImportPreview preview =
                            SmsImporter.previewBackup(parseStream, sha256, ledgerDbHelper);

                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing()) {
                                return;
                            }
                            pendingImportUri = uri;
                            pendingImportPreview = preview;
                            setBusy(false, "Backup validated. Review preview and confirm import.");
                            showImportPreview(preview);
                        }
                    });
                } catch (final Exception e) {
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing()) {
                                return;
                            }
                            setBusy(false, "Backup validation failed.");
                            showError("Invalid backup file: " + safeMessage(e));
                        }
                    });
                } finally {
                    closeQuietly(hashStream);
                    closeQuietly(parseStream);
                }
            }
        });
    }

    private void showImportPreview(SmsImporter.ImportPreview p) {
        StringBuilder sb = new StringBuilder();
        sb.append("Source device: ").append(p.sourceDevice != null ? p.sourceDevice : "Unknown").append('\n');
        sb.append("Exported at: ").append(p.exportedAt != null ? p.exportedAt : "Unknown").append('\n');
        sb.append(String.format(Locale.US, "Total records: %,d\n", p.totalMessages));
        sb.append(String.format(Locale.US, "  Incoming: %,d | Outgoing: %,d | Drafts: %,d",
                p.incomingCount, p.outgoingCount, p.draftCount));
        if (p.otherValidCount > 0) {
            sb.append(String.format(Locale.US, " | Other: %,d", p.otherValidCount));
        }
        sb.append('\n');
        sb.append(String.format(Locale.US, "Invalid records: %,d\n", p.invalidCount));
        if (p.previouslyImportedCount > 0) {
            sb.append(String.format(Locale.US, "Already imported from this backup: %,d (will be skipped)",
                    p.previouslyImportedCount));
        }
        tvImportPreview.setText(sb.toString());
        layoutImportPreview.setVisibility(View.VISIBLE);
        updatePermissionUi();
    }

    private void clearPendingImport() {
        pendingImportUri = null;
        pendingImportPreview = null;
        layoutImportPreview.setVisibility(View.GONE);
        tvImportPreview.setText("");
        updatePermissionUi();
    }

    private void confirmAndRequestDefaultSms() {
        if (pendingImportUri == null || pendingImportPreview == null || isBusy) {
            return;
        }
        clearError();

        if (SmsImporter.isDefaultSmsApp(this)) {
            startImportExecution();
            return;
        }

        String currentDefault = Telephony.Sms.getDefaultSmsPackage(this);
        savePreviousDefaultSmsPackage(currentDefault);

        new AlertDialog.Builder(this)
                .setTitle("Temporary Default SMS App")
                .setMessage("Android only allows the default SMS app to insert messages into the SMS database.\n\n"
                        + "SMS Exporter will temporarily become your default SMS app, import the messages, and then prompt you to restore "
                        + (currentDefault != null ? currentDefault : "your previous messaging app") + ".")
                .setPositiveButton("Continue", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        requestBecomeDefaultSmsApp();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void requestBecomeDefaultSmsApp() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            RoleManager roleManager = (RoleManager) getSystemService(Context.ROLE_SERVICE);
            if (roleManager == null || !roleManager.isRoleAvailable(RoleManager.ROLE_SMS)) {
                showError("SMS role is not available on this device.");
                return;
            }
            if (roleManager.isRoleHeld(RoleManager.ROLE_SMS)) {
                startImportExecution();
                return;
            }
            Intent roleIntent = roleManager.createRequestRoleIntent(RoleManager.ROLE_SMS);
            startActivityForResult(roleIntent, REQ_SET_DEFAULT_SMS);
        } else {
            Intent intent = new Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT);
            intent.putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, getPackageName());
            startActivityForResult(intent, REQ_SET_DEFAULT_SMS);
        }
    }

    private void startImportExecution() {
        final Uri uri = pendingImportUri;
        final SmsImporter.ImportPreview preview = pendingImportPreview;
        if (uri == null || preview == null) {
            return;
        }

        setBusy(true, getString(R.string.status_importing));
        executor.execute(new Runnable() {
            @Override
            public void run() {
                InputStream in = null;
                try {
                    in = getContentResolver().openInputStream(uri);
                    if (in == null) {
                        throw new IOException("Unable to open backup file for import.");
                    }
                    final SmsImporter.ImportResult result = SmsImporter.importFromStream(
                            MainActivity.this,
                            in,
                            preview,
                            ledgerDbHelper,
                            new SmsImporter.ProgressListener() {
                                @Override
                                public void onProgress(
                                        final int processed,
                                        final int total,
                                        final int imported,
                                        final int skipped,
                                        final int failed
                                ) {
                                    mainHandler.post(new Runnable() {
                                        @Override
                                        public void run() {
                                            if (isFinishing()) {
                                                return;
                                            }
                                            if (total > 0) {
                                                progressBar.setIndeterminate(false);
                                                progressBar.setMax(total);
                                                progressBar.setProgress(processed);
                                            }
                                            tvStatus.setText(String.format(
                                                    Locale.US,
                                                    "Importing %,d / %,d (imported: %,d, skipped: %,d, failed: %,d)",
                                                    processed, total, imported, skipped, failed
                                            ));
                                        }
                                    });
                                }
                            }
                    );
                    postImportFinished(result);
                } catch (final Exception e) {
                    postImportFailure(e);
                } finally {
                    closeQuietly(in);
                }
            }
        });
    }

    private void postImportFinished(final SmsImporter.ImportResult result) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (isFinishing()) {
                    return;
                }
                clearPendingImport();
                setBusy(false, String.format(
                        Locale.US,
                        "Import finished. Total: %,d | Imported: %,d | Skipped: %,d | Failed: %,d",
                        result.totalRecords,
                        result.importedCount,
                        result.skippedCount,
                        result.failedCount
                ));
                if (result.failedCount > 0 && !result.failureSamples.isEmpty()) {
                    StringBuilder err = new StringBuilder("Some records failed to import:\n");
                    for (String s : result.failureSamples) {
                        err.append("• ").append(s).append('\n');
                    }
                    showError(err.toString().trim());
                }
                loadMessageCount();
                requestRestoreDefaultSms();
            }
        });
    }

    private void postImportFailure(final Exception e) {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (isFinishing()) {
                    return;
                }
                setBusy(false, "Import failed.");
                showError("Import error: " + safeMessage(e));
                // Always attempt to restore previous default SMS app even after failure.
                requestRestoreDefaultSms();
            }
        });
    }

    private void savePreviousDefaultSmsPackage(String pkg) {
        if (pkg == null || pkg.isEmpty() || pkg.equals(getPackageName())) {
            return;
        }
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        prefs.edit().putString(KEY_PREV_DEFAULT_SMS, pkg).apply();
    }

    private String getSavedPreviousDefaultSmsPackage() {
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        return prefs.getString(KEY_PREV_DEFAULT_SMS, null);
    }

    private void clearSavedPreviousDefaultSmsPackage() {
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        prefs.edit().remove(KEY_PREV_DEFAULT_SMS).apply();
    }

    private void requestRestoreDefaultSms() {
        if (!SmsImporter.isDefaultSmsApp(this)) {
            clearSavedPreviousDefaultSmsPackage();
            updateDefaultSmsWarningUi();
            return;
        }

        final String prevPkg = getSavedPreviousDefaultSmsPackage();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            new AlertDialog.Builder(this)
                    .setTitle("Restore Default SMS App")
                    .setMessage("Import is done. Android 10+ requires you to switch your default SMS app back in Default Apps settings.\n\n"
                            + "Please select "
                            + (prevPkg != null ? prevPkg : "your previous messaging app")
                            + " as the default SMS app.")
                    .setPositiveButton("Open Default Apps", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            Intent intent = new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS);
                            startActivityForResult(intent, REQ_RESTORE_DEFAULT_SMS);
                        }
                    })
                    .setNegativeButton("Later", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            updateDefaultSmsWarningUi();
                        }
                    })
                    .show();
        } else if (prevPkg != null && !prevPkg.isEmpty() && !prevPkg.equals(getPackageName())) {
            Intent intent = new Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT);
            intent.putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, prevPkg);
            startActivityForResult(intent, REQ_RESTORE_DEFAULT_SMS);
        } else {
            updateDefaultSmsWarningUi();
        }
    }

    private void updateDefaultSmsWarningUi() {
        if (SmsImporter.isDefaultSmsApp(this)) {
            String prevPkg = getSavedPreviousDefaultSmsPackage();
            String msg = "WARNING: SMS Exporter is still set as your default SMS app.\n"
                    + "Please restore your previous messaging app"
                    + (prevPkg != null ? " (" + prevPkg + ")" : "")
                    + " using the button below, or manually in:\n"
                    + (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                            ? "Settings -> Apps -> Default apps -> SMS app."
                            : "Settings -> More -> Default SMS app.");
            tvDefaultSmsWarning.setText(msg);
            tvDefaultSmsWarning.setVisibility(View.VISIBLE);
            btnRestoreDefaultSms.setVisibility(View.VISIBLE);
        } else {
            tvDefaultSmsWarning.setVisibility(View.GONE);
            btnRestoreDefaultSms.setVisibility(View.GONE);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_CREATE_DOCUMENT) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                exportToUri(data.getData());
            } else if (resultCode != RESULT_CANCELED) {
                showError("Document creation failed (result code " + resultCode + ").");
            }
        } else if (requestCode == REQ_OPEN_BACKUP) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                validateBackupForPreview(data.getData());
            } else if (resultCode != RESULT_CANCELED) {
                showError("File selection failed (result code " + resultCode + ").");
            }
        } else if (requestCode == REQ_SET_DEFAULT_SMS) {
            if (SmsImporter.isDefaultSmsApp(this)) {
                updateDefaultSmsWarningUi();
                startImportExecution();
            } else {
                showError("Default SMS app switch was declined. Import aborted; SMS database was not modified.");
                tvStatus.setText("Import cancelled.");
            }
        } else if (requestCode == REQ_RESTORE_DEFAULT_SMS) {
            if (!SmsImporter.isDefaultSmsApp(this)) {
                String nowDefault = Telephony.Sms.getDefaultSmsPackage(this);
                clearSavedPreviousDefaultSmsPackage();
                updateDefaultSmsWarningUi();
                tvStatus.setText(tvStatus.getText() + "\nPrevious default SMS app restored"
                        + (nowDefault != null ? ": " + nowDefault : "."));
            } else {
                updateDefaultSmsWarningUi();
            }
        }
    }

    private void setBusy(boolean busy, String statusText) {
        isBusy = busy;
        tvStatus.setText(statusText);
        progressBar.setVisibility(busy ? View.VISIBLE : View.GONE);
        if (busy) {
            progressBar.setIndeterminate(true);
        }
        updatePermissionUi();
    }

    private void showError(String message) {
        tvError.setText(message);
        tvError.setVisibility(View.VISIBLE);
    }

    private void clearError() {
        tvError.setText("");
        tvError.setVisibility(View.GONE);
    }

    private static String buildDefaultFileName() {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US);
        return "sms-export-" + sdf.format(new Date()) + ".json";
    }

    private static String safeMessage(Throwable t) {
        String msg = t.getMessage();
        return (msg == null || msg.trim().isEmpty()) ? t.getClass().getSimpleName() : msg;
    }

    private static void closeQuietly(InputStream is) {
        if (is != null) {
            try {
                is.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static void closeQuietly(OutputStream os) {
        if (os != null) {
            try {
                os.close();
            } catch (IOException ignored) {
            }
        }
    }
}
