package com.mells.smsexporter;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final int REQ_READ_SMS = 1001;
    private static final int REQ_CREATE_DOCUMENT = 1002;

    private TextView tvPermissionStatus;
    private Button btnGrantPermission;
    private TextView tvMessageCount;
    private Button btnRefreshCount;
    private Button btnExport;
    private ProgressBar progressBar;
    private TextView tvStatus;
    private TextView tvExportLocation;
    private TextView tvError;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private boolean isBusy = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        tvPermissionStatus = findViewById(R.id.tv_permission_status);
        btnGrantPermission = findViewById(R.id.btn_grant_permission);
        tvMessageCount = findViewById(R.id.tv_message_count);
        btnRefreshCount = findViewById(R.id.btn_refresh_count);
        btnExport = findViewById(R.id.btn_export);
        progressBar = findViewById(R.id.progress_bar);
        tvStatus = findViewById(R.id.tv_status);
        tvExportLocation = findViewById(R.id.tv_export_location);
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

        updatePermissionUi();
        if (hasSmsPermission()) {
            loadMessageCount();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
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
            // Fallback for stripped Android 4.4 ROMs lacking DocumentsUI.
            exportToFallbackFile(defaultFileName);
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
                    if (out != null) {
                        try {
                            out.close();
                        } catch (IOException ignored) {
                        }
                    }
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
                    if (out != null) {
                        try {
                            out.close();
                        } catch (IOException ignored) {
                        }
                    }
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
}
