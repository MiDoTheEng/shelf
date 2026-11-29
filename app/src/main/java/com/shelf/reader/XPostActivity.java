package com.shelf.reader;

import android.app.Activity;
import android.os.Bundle;

/** Opened from the reminder: marks the quote as posted and opens X with it typed in. No screen of its own. */
public class XPostActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        XQueue.Item i = XQueue.find(this, getIntent().getStringExtra("key"));
        if (i == null) i = XQueue.next(this);
        if (i != null) {
            if (XQueue.openX(this, i.post())) {
                XQueue.markPosted(this, i.key(), true);
            } else {
                Ui.toast(this, "Could not open X");
            }
        }
        XQueue.cancelNote(this);
        finish();
    }
}
