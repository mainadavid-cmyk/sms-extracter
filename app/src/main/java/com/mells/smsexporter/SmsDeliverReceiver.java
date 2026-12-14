package com.mells.smsexporter;

import android.content.BroadcastReceiver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.provider.Telephony;
import android.telephony.SmsMessage;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Handles incoming SMS_DELIVER broadcasts while this app is temporarily the default SMS app,
 * persisting them into Telephony.Sms.Inbox.CONTENT_URI so no incoming messages are lost.
 */
public class SmsDeliverReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !Telephony.Sms.Intents.SMS_DELIVER_ACTION.equals(intent.getAction())) {
            return;
        }
        SmsMessage[] parts = Telephony.Sms.Intents.getMessagesFromIntent(intent);
        if (parts == null || parts.length == 0) {
            return;
        }

        // Combine multipart SMS PDUs per sender address.
        Map<String, StringBuilder> bodiesBySender = new LinkedHashMap<String, StringBuilder>();
        Map<String, SmsMessage> firstPartBySender = new LinkedHashMap<String, SmsMessage>();

        for (SmsMessage part : parts) {
            if (part == null) {
                continue;
            }
            String sender = part.getDisplayOriginatingAddress();
            if (sender == null) {
                sender = "";
            }
            StringBuilder sb = bodiesBySender.get(sender);
            if (sb == null) {
                sb = new StringBuilder();
                bodiesBySender.put(sender, sb);
                firstPartBySender.put(sender, part);
            }
            String msgBody = part.getDisplayMessageBody();
            if (msgBody != null) {
                sb.append(msgBody);
            }
        }

        for (Map.Entry<String, StringBuilder> entry : bodiesBySender.entrySet()) {
            SmsMessage first = firstPartBySender.get(entry.getKey());
            if (first == null) {
                continue;
            }
            ContentValues values = new ContentValues();
            values.put(Telephony.Sms.ADDRESS, entry.getKey());
            values.put(Telephony.Sms.BODY, entry.getValue().toString());
            long timestamp = first.getTimestampMillis();
            if (timestamp <= 0) {
                timestamp = System.currentTimeMillis();
            }
            values.put(Telephony.Sms.DATE, timestamp);
            values.put(Telephony.Sms.DATE_SENT, timestamp);
            values.put(Telephony.Sms.PROTOCOL, first.getProtocolIdentifier());
            values.put(Telephony.Sms.READ, 0);
            values.put("seen", 0);
            values.put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX);
            if (first.getServiceCenterAddress() != null) {
                values.put(Telephony.Sms.SERVICE_CENTER, first.getServiceCenterAddress());
            }
            if (first.getPseudoSubject() != null && !first.getPseudoSubject().isEmpty()) {
                values.put(Telephony.Sms.SUBJECT, first.getPseudoSubject());
            }
            context.getContentResolver().insert(Telephony.Sms.Inbox.CONTENT_URI, values);
        }
    }
}
