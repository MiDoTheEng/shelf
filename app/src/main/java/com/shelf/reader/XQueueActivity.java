package com.shelf.reader;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.TimePickerDialog;
import android.content.DialogInterface;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.TimePicker;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

/** The X queue screen: quotes waiting to be posted (oldest first), then the ones already posted. */
public class XQueueActivity extends Activity {
    private final ArrayList<Object> rows = new ArrayList<>();
    private BaseAdapter adapter;
    private TextView empty;
    private TextView reminderButton;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF15151C, 0xFF09090C}));

        LinearLayout bar = Ui.bar(this);
        bar.addView(Ui.barButton(this, "‹", 26, new View.OnClickListener() {
            @Override public void onClick(View v) {
                finish();
            }
        }));
        TextView title = Ui.barTitle(this, "X queue");
        title.setTextSize(17);
        bar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        reminderButton = Ui.barButton(this, "", 13, new View.OnClickListener() {
            @Override public void onClick(View v) {
                reminderMenu();
            }
        });
        bar.addView(reminderButton);
        root.addView(bar);

        FrameLayout body = new FrameLayout(this);
        ListView list = new ListView(this);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setSelector(new ColorDrawable(0));
        list.setCacheColorHint(0);
        list.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 24));
        list.setClipToPadding(false);
        adapter = new Rows();
        list.setAdapter(adapter);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                Object o = rows.get(position);
                if (o instanceof XQueue.Item) itemMenu((XQueue.Item) o);
            }
        });
        body.addView(list, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        empty = new TextView(this);
        empty.setTextSize(14.5f);
        empty.setTextColor(0x99B8B2A6);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(Ui.dp(this, 40), 0, Ui.dp(this, 40), 0);
        empty.setText("No quotes yet.\n\nQuotes you save while reading line up here, oldest first. "
                + "Turn on the daily reminder and each day Shelf shows you the next one: "
                + "tap it, X opens with the quote typed in, and you press Post.");
        body.addView(empty, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        root.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
    }

    @Override protected void onResume() {
        super.onResume();
        reload();
    }

    private void reload() {
        rows.clear();
        List<XQueue.Item> all = XQueue.all(this);
        ArrayList<XQueue.Item> waiting = new ArrayList<>(), done = new ArrayList<>();
        for (XQueue.Item i : all) (i.posted > 0 ? done : waiting).add(i);
        if (!waiting.isEmpty()) {
            rows.add("Up next  ·  " + waiting.size() + (waiting.size() == 1 ? " quote" : " quotes"));
            rows.addAll(waiting);
        }
        if (!done.isEmpty()) {
            rows.add("Posted  ·  " + done.size());
            rows.addAll(done);
        }
        empty.setVisibility(all.isEmpty() ? View.VISIBLE : View.GONE);
        reminderButton.setText(XQueue.reminderOn(this) ? "⏰ " + timeText(XQueue.hour(this), XQueue.minute(this))
                : "Reminder");
        adapter.notifyDataSetChanged();
    }

    private String timeText(int h, int m) {
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, h);
        cal.set(Calendar.MINUTE, m);
        return DateFormat.getTimeFormat(this).format(cal.getTime());
    }

    private final class Rows extends BaseAdapter {
        @Override public int getCount() { return rows.size(); }
        @Override public Object getItem(int position) { return rows.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public boolean isEnabled(int position) { return rows.get(position) instanceof XQueue.Item; }
        @Override public boolean areAllItemsEnabled() { return false; }

        @Override public View getView(int position, View convertView, ViewGroup parent) {
            XQueueActivity c = XQueueActivity.this;
            int side = Math.max(Ui.dp(c, 14), (parent.getWidth() - Ui.dp(c, 720)) / 2);
            Object o = rows.get(position);
            if (o instanceof String) {
                TextView h = new TextView(c);
                h.setText((String) o);
                h.setTextSize(12.5f);
                h.setTypeface(Typeface.DEFAULT_BOLD);
                h.setTextColor(0xCCD4AF6A);
                h.setPadding(side + Ui.dp(c, 4), Ui.dp(c, 14), side, Ui.dp(c, 4));
                return h;
            }
            XQueue.Item i = (XQueue.Item) o;
            boolean first = position == 1 && i.posted == 0;
            FrameLayout outer = new FrameLayout(c);
            outer.setPadding(side, Ui.dp(c, 6), side, Ui.dp(c, 6));
            LinearLayout card = new LinearLayout(c);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(Ui.dp(c, 18), Ui.dp(c, 16), Ui.dp(c, 18), Ui.dp(c, 16));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xFF17171D);
            bg.setCornerRadius(Ui.dp(c, 14));
            bg.setStroke(Ui.dp(c, first ? 1.5f : 1), first ? 0xAAD4AF6A : 0x33D4AF6A);
            card.setBackground(bg);
            card.setAlpha(i.posted > 0 ? 0.6f : 1f);

            TextView main = new TextView(c);
            main.setTypeface(Typeface.SERIF);
            main.setTextColor(0xFFEFE8D8);
            main.setTextSize(16);
            main.setLineSpacing(Ui.dp(c, 4), 1f);
            main.setText(Quotes.quoted(i.text));
            card.addView(main);

            TextView small = new TextView(c);
            small.setTextSize(12);
            small.setTextColor(0xCCD4AF6A);
            small.setPadding(0, Ui.dp(c, 8), 0, 0);
            String credit = Quotes.credit(i.title, i.author);
            if (i.posted > 0) {
                credit += (credit.isEmpty() ? "" : "   ·   ") + "posted "
                        + DateFormat.getMediumDateFormat(c).format(new java.util.Date(i.posted));
            } else if (first) {
                credit += (credit.isEmpty() ? "" : "   ·   ") + "next";
            }
            small.setText(credit);
            card.addView(small);

            int len = i.length();
            if (len > XQueue.LIMIT && i.posted == 0) {
                TextView warn = new TextView(c);
                warn.setTextSize(12);
                warn.setTextColor(0xFFE08A7A);
                warn.setPadding(0, Ui.dp(c, 6), 0, 0);
                warn.setText("Too long for one post (" + len + " / " + XQueue.LIMIT + "). Shorten it in X before posting.");
                card.addView(warn);
            }
            outer.addView(card, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            return outer;
        }
    }

    private void itemMenu(final XQueue.Item i) {
        final boolean web = XQueue.useWeb(this);
        // On a device where the X app won't post (like a tablet without Google services), the
        // website can be chosen instead; the choice is kept on this device.
        final String other = web ? "Post with the X app" : "Post with the X website";
        String[] options = i.posted == 0
                ? new String[]{"Post to X now", "Skip to the end", "Mark as posted", other}
                : new String[]{"Post again", "Put back in the queue", other};
        new AlertDialog.Builder(this)
                .setItems(options, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        XQueueActivity c = XQueueActivity.this;
                        boolean switching = which == (i.posted == 0 ? 3 : 2);
                        if (switching) {
                            XQueue.setUseWeb(c, !web);
                            if (!web) Ui.toast(c, "This device will post with the X website from now on");
                        }
                        if (which == 0 || switching) {
                            if (XQueue.openX(c, i.post())) {
                                XQueue.markPosted(c, i.key(), true);
                                XQueue.cancelNote(c);
                            } else {
                                Ui.toast(c, "Could not open X");
                            }
                        } else if (i.posted == 0 && which == 1) {
                            XQueue.skip(c, i.key());
                        } else if (i.posted == 0) {
                            XQueue.markPosted(c, i.key(), true);
                        } else {
                            XQueue.markPosted(c, i.key(), false);
                        }
                        reload();
                    }
                })
                .show();
    }

    // -------------------------------------------------------------- daily reminder

    private void reminderMenu() {
        if (!XQueue.reminderOn(this)) {
            pickTime();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Daily reminder")
                .setMessage("Every day at " + timeText(XQueue.hour(this), XQueue.minute(this))
                        + " Shelf shows the next quote. Tap it and X opens with the quote typed in.")
                .setPositiveButton("Change time", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        pickTime();
                    }
                })
                .setNegativeButton("Turn off", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        XQueue.setReminder(XQueueActivity.this, false, XQueue.hour(XQueueActivity.this),
                                XQueue.minute(XQueueActivity.this));
                        XQueue.cancelNote(XQueueActivity.this);
                        reload();
                    }
                })
                .setNeutralButton("Show now", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        XQueue.notifyNext(XQueueActivity.this);
                    }
                })
                .show();
    }

    private void pickTime() {
        new TimePickerDialog(this, new TimePickerDialog.OnTimeSetListener() {
            @Override public void onTimeSet(TimePicker view, int hour, int minute) {
                XQueue.setReminder(XQueueActivity.this, true, hour, minute);
                askNotifications();
                Ui.toast(XQueueActivity.this, "Reminder set for " + timeText(hour, minute) + " every day");
                reload();
            }
        }, XQueue.hour(this), XQueue.minute(this), DateFormat.is24HourFormat(this)).show();
    }

    private void askNotifications() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 61);
        }
    }
}
