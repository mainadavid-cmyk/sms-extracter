package com.mells.smsexporter;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

/**
 * Required by Android 4.4+ for Default SMS App eligibility.
 */
public class HeadlessSmsSendService extends Service {
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
