package com.mells.smsexporter;

import android.app.Activity;
import android.os.Bundle;
import android.widget.Toast;

/**
 * Required by Android 4.4+ for Default SMS App eligibility.
 */
public class ComposeSmsActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Toast.makeText(
                this,
                "SMS Exporter is a migration utility. Restore your normal messaging app to send SMS.",
                Toast.LENGTH_LONG
        ).show();
        finish();
    }
}
