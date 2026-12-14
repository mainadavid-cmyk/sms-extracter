package com.mells.smsexporter;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Required by Android 4.4+ for Default SMS App eligibility.
 */
public class MmsWapPushReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        // MMS import/handling is not implemented in this migration utility.
    }
}
