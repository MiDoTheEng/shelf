package com.shelf.reader;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** The once-a-day reminder, the Skip button on it, and setting the alarm again after a restart. */
public class XReminder extends BroadcastReceiver {
    static final String FIRE = "com.shelf.reader.X_FIRE";
    static final String SKIP = "com.shelf.reader.X_SKIP";

    @Override public void onReceive(Context c, Intent intent) {
        String a = intent.getAction();
        if (FIRE.equals(a)) {
            XQueue.notifyNext(c);
            XQueue.schedule(c);
        } else if (SKIP.equals(a)) {
            String key = intent.getStringExtra("key");
            if (key != null) XQueue.skip(c, key);
            XQueue.cancelNote(c);
        } else {
            // Phone restarted, app updated, or the clock changed.
            XQueue.schedule(c);
        }
    }
}
