package com.shelf.reader;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.pdf.PdfRenderer;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.text.InputType;
import android.util.LruCache;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** PDF reader: page by page with a swipe, or continuous scroll; zoom, night mode, bookmarks, quotes. */
public class PdfActivity extends Activity {
    static final ColorMatrixColorFilter INVERT = new ColorMatrixColorFilter(new ColorMatrix(new float[]{
            -1, 0, 0, 0, 255,
            0, -1, 0, 0, 255,
            0, 0, -1, 0, 255,
            0, 0, 0, 1, 0}));

    /** A frame whose width is dictated by the zoom level so it can scroll sideways. */
    private static final class FixedWidthFrame extends FrameLayout {
        int fixedWidth = 1;

        FixedWidthFrame(Context c) {
            super(c);
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            super.onMeasure(MeasureSpec.makeMeasureSpec(fixedWidth, MeasureSpec.EXACTLY), heightSpec);
        }
    }

    private Library lib;
    private Book book;
    private SharedPreferences prefs;
    private PdfRenderer renderer;
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private float[] aspect = new float[0];
    private int pageCount;
    private int baseWidth;
    private int maxRenderWidth;
    private volatile boolean closed;
    private boolean night;
    private View topBar;
    private TextView pill;
    private TextView star;

    // Continuous scroll.
    private LruCache<Integer, Bitmap> cache;
    private final HashSet<Integer> pending = new HashSet<>();
    private float zoom = 1f;
    private volatile int generation;
    private volatile int firstVisible;
    private volatile int lastVisible;
    private int lastKnown;
    private ListView list;
    private FixedWidthFrame frame;
    private HorizontalScrollView sideways;
    private PageAdapter adapter;
    private ScaleGestureDetector scaler;
    private boolean pinching;
    private float pinch = 1f;

    // Page by page.
    private boolean paged;
    /** The page being worked on: the only one, or in two-page view the one last touched. */
    private PdfPageView pageView;
    /** Two-page view: pages[0] shows pagedPage, pages[1] the page after it. */
    private final PdfPageView[] pages = new PdfPageView[2];
    private LinearLayout pagesBox;
    private boolean spread;
    private int active;
    /** Two pages: the side still waiting for a turning page to land on it (-1 when none). */
    private int holding = -1;
    private SpreadIcon spreadButton;
    /** The first page on screen: in two-page view, the earlier of the two. */
    private volatile int pagedPage;
    private volatile int pagedGen;
    private final HashMap<Integer, Bitmap> near = new HashMap<>();
    private final HashSet<String> pagedPending = new HashSet<>();

    // Text selected on the page.
    private PdfSelect.Result selection;
    private View quoteBar;
    private boolean selBusy;
    private Object[] selNext;
    private int selGen;
    private boolean selWarned;
    /** The page this reading session started on, to tell whether the reader actually moved. */
    private int startPage = -1;
    private boolean askingPending;
    /** The app's own reader of page text, for when Android can't read it (before Android 15). */
    private PdfText pdfText;

    // Drawing and highlighting.
    private Ink ink;
    private View drawBar;
    /** The bar's parts: the tools row, the thickness group, and the second row it moves to. */
    private LinearLayout barRow, barRow2, thickGroup;
    private View thickDivider;
    private int[][] barBase;
    private int barFitWidth = -1;
    private View penButton;
    /** The big tool circle, and the two small ones under it holding the other tools. */
    private ToolButton bigTool;
    private final ToolButton[] smallTools = new ToolButton[2];
    /** Drawing with a finger is on (with or without the colours menu open). */
    private boolean drawing;
    /** Round undo and redo buttons beside the pen, shown while drawing (redo left, undo right). */
    private View undoButton, redoButton;
    /** What undo took away on this page, so redo can bring it back. */
    private final java.util.ArrayList<Snap> redoStack = new java.util.ArrayList<>();
    /** The page's drawings before each change on it: strokes, erasing and highlights alike. */
    private final java.util.ArrayList<Snap> undoStack = new java.util.ArrayList<>();
    /** Taken when a stroke or erase begins; kept only if the page really changed. */
    private Snap startOfChange;

    /** The strokes and highlights on a page at one moment (strokes never change once drawn). */
    private static final class Snap {
        final int page;
        final java.util.ArrayList<Ink.Stroke> strokes;
        final java.util.ArrayList<Ink.Mark> marks;

        Snap(Ink.Page p, int page) {
            this.page = page;
            strokes = new java.util.ArrayList<>(p.strokes);
            marks = new java.util.ArrayList<>(p.marks);
        }
    }

    /** The page being drawn on, highlighted or selected in. */
    private int curPage() {
        return pagedPage + (spread ? active : 0);
    }
    private ToolButton[] toolIcons;
    private View[] colorDots;
    private android.widget.SeekBar thickBar;
    private View thickPreview;
    private boolean settingThick;
    private CurvedArrow barUndo, barRedo;
    private TextView handButton;
    /**
     * Line thickness from the slider (0–100), in page widths: from a hairline to bold for the
     * pen, from narrow to broad for the highlighter. The slider moves evenly to the eye.
     */
    private static float penWidthFor(int p) {
        return 0.0012f * (float) Math.pow(12, p / 100.0);
    }

    private static float markerWidthFor(int p) {
        return 0.010f * (float) Math.pow(6, p / 100.0);
    }

    private int thick(boolean marker) {
        return prefs.getInt(marker ? "markerThick" : "penThick", marker ? 61 : 43);
    }
    private static final int[] COLORS = {0xFF1A1A1A, 0xFFE53935, 0xFF1E6FE0, 0xFF2E9E4F, 0xFFFFD54A, 0xFFFF7EB6};

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        lib = Library.get(this);
        prefs = getSharedPreferences("shelf", MODE_PRIVATE);
        night = prefs.getBoolean("pdfNight", false);
        String id = getIntent().getStringExtra("id");
        book = id == null ? null : lib.find(id);
        if (book == null) {
            finish();
            return;
        }

        ink = Ink.load(this, book.id);
        pdfText = new PdfText(this, new File(book.file));

        ParcelFileDescriptor pfd = null;
        try {
            pfd = ParcelFileDescriptor.open(new File(book.file), ParcelFileDescriptor.MODE_READ_ONLY);
            renderer = new PdfRenderer(pfd);
            pageCount = renderer.getPageCount();
            if (pageCount <= 0) throw new IllegalStateException("empty");
            PdfRenderer.Page first = renderer.openPage(0);
            float a = first.getHeight() / (float) Math.max(1, first.getWidth());
            first.close();
            aspect = new float[pageCount];
            Arrays.fill(aspect, a);
        } catch (Exception e) {
            try {
                if (renderer != null) renderer.close();
                else if (pfd != null) pfd.close();
            } catch (Exception ignored) {
            }
            renderer = null;
            Ui.toast(this, "This PDF can't be opened (it may be password-protected or damaged)");
            finish();
            return;
        }

        long maxKb = Runtime.getRuntime().maxMemory() / 1024;
        maxRenderWidth = maxKb < 200 * 1024 ? 1500 : 2200;
        cache = new LruCache<Integer, Bitmap>((int) Math.min(Integer.MAX_VALUE, maxKb / 4)) {
            @Override protected int sizeOf(Integer key, Bitmap value) {
                return Math.max(1, value.getByteCount() / 1024);
            }
        };
        baseWidth = getResources().getDisplayMetrics().widthPixels / (spread ? 2 : 1);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF0A0A0D);

        list = new ListView(this);
        list.setDivider(new ColorDrawable(0xFF0A0A0D));
        list.setDividerHeight(Ui.dp(this, 6));
        list.setSelector(new ColorDrawable(0));
        list.setCacheColorHint(0);
        list.setOverScrollMode(View.OVER_SCROLL_NEVER);
        adapter = new PageAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> parent, View view, int position, long rowId) {
                toggleBar();
            }
        });
        list.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long rowId) {
                Ui.toast(PdfActivity.this, "To select text on the page, switch to page by page: "
                        + "\u22EE \u2192 Page turning");
                return true;
            }
        });
        list.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView view, int scrollState) {
                if (scrollState != SCROLL_STATE_IDLE) return;
                for (int i = 0; i < view.getChildCount(); i++) {
                    View child = view.getChildAt(i);
                    if (child instanceof ImageView && ((ImageView) child).getDrawable() == null
                            && child.getTag() instanceof Integer) {
                        request((Integer) child.getTag());
                    }
                }
            }

            @Override public void onScroll(AbsListView view, int first, int visible, int total) {
                firstVisible = first;
                lastVisible = first + Math.max(1, visible) - 1;
                if (!paged) updatePill();
            }
        });

        frame = new FixedWidthFrame(this);
        frame.fixedWidth = pageWidth();
        frame.addView(list, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        sideways = new HorizontalScrollView(this);
        sideways.setHorizontalScrollBarEnabled(false);
        sideways.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sideways.addView(frame, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(sideways, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        spread = prefs.getBoolean("spread", false);
        if (spread) setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        baseWidth = getResources().getDisplayMetrics().widthPixels / (spread ? 2 : 1);
        pagesBox = new LinearLayout(this);
        pagesBox.setOrientation(LinearLayout.HORIZONTAL);
        // A page turning over the spine draws across onto its neighbour.
        pagesBox.setClipChildren(false);
        for (int k = 0; k < 2; k++) {
            pages[k] = new PdfPageView(this);
            pages[k].setNight(night);
            pages[k].listener = listenerFor(k);
        }
        pageView = pages[0];
        // The colours chosen last time.
        for (PdfPageView v : pages) {
            v.penColor = prefs.getInt("penColor", 0xFFE53935);
            v.markerColor = prefs.getInt("markerColor", 0xFFFFD54A);
        }
        root.addView(pagesBox, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout bar = Ui.bar(this);
        bar.addView(Ui.barButton(this, "‹", 26, new View.OnClickListener() {
            @Override public void onClick(View v) {
                finish();
            }
        }));
        bar.addView(Ui.barTitle(this, book.title), new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        star = Ui.barButton(this, "☆", 21, new View.OnClickListener() {
            @Override public void onClick(View v) {
                toggleBookmark();
            }
        });
        star.setTextColor(BookView.GOLD);
        star.setContentDescription("Bookmark");
        spreadButton = new SpreadIcon(this);
        spreadButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                setSpread(!spread);
            }
        });
        refreshSpreadButton();
        // Reading music: play, pause or skip without leaving the book.
        TextView musicButton = Ui.barButton(this, "\u266A", 19, new View.OnClickListener() {
            @Override public void onClick(View v) {
                MusicActivity.showPanel(PdfActivity.this);
            }
        });
        musicButton.setTextColor(BookView.GOLD);
        musicButton.setContentDescription("Reading music");
        bar.addView(musicButton);
        bar.addView(spreadButton);
        bar.addView(star);
        TextView more = Ui.barButton(this, "⋮", 22, new View.OnClickListener() {
            @Override public void onClick(View v) {
                showMenu();
            }
        });
        more.setContentDescription("More");
        bar.addView(more);
        topBar = bar;
        // Whenever the reader's bar shows, hides or changes size, the drawing bar follows it.
        bar.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                if (b - t != ob - ot && drawBar != null && drawBar.getVisibility() == View.VISIBLE) {
                    drawBar.post(new Runnable() {
                        @Override public void run() {
                            placeDrawBar();
                        }
                    });
                }
            }
        });
        root.addView(bar, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        pill = new TextView(this);
        pill.setTextSize(12.5f);
        pill.setTextColor(Ui.INK);
        pill.setPadding(Ui.dp(this, 14), Ui.dp(this, 7), Ui.dp(this, 14), Ui.dp(this, 7));
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(0xD9101014);
        pillBg.setCornerRadius(Ui.dp(this, 18));
        pillBg.setStroke(Ui.dp(this, 1), 0x55D4AF6A);
        pill.setBackground(pillBg);
        pill.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                askPage();
            }
        });
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        plp.bottomMargin = Ui.dp(this, 18);
        root.addView(pill, plp);

        // The small menu that appears while text is selected on the page.
        LinearLayout quote = Ui.selectionMenu(this, new Runnable() {
            @Override public void run() {
                useSelection(0);
            }
        }, new Runnable() {
            @Override public void run() {
                useSelection(2);
            }
        }, new Runnable() {
            @Override public void run() {
                highlightSelection();
            }
        }, new Runnable() {
            @Override public void run() {
                useSelection(1);
            }
        }, new Runnable() {
            @Override public void run() {
                useSelection(3);
            }
        });
        quote.setVisibility(View.GONE);
        quoteBar = quote;
        root.addView(quote, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.LEFT));

        // The pen tools open in a small panel beside the floating pen button.
        drawBar = buildDrawBar();
        drawBar.setVisibility(View.GONE);
        // When the status bar hides or comes back, move the bar to match.
        drawBar.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override public android.view.WindowInsets onApplyWindowInsets(View v, android.view.WindowInsets insets) {
                if (drawBar.getVisibility() == View.VISIBLE) {
                    drawBar.post(new Runnable() {
                        @Override public void run() {
                            if (drawBar.getVisibility() == View.VISIBLE) placeDrawBar();
                        }
                    });
                }
                return insets;
            }
        });
        root.addView(drawBar, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL));

        // A round pen button floating over the page: tap to open the tools, drag to move it.
        final ToolButton pen = new ToolButton(this, true);
        pen.setElevation(Ui.dp(this, 8));
        bigTool = pen;
        pen.setOnTouchListener(new View.OnTouchListener() {
            private float startX, startY, offX, offY;
            private boolean moved;

            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startX = e.getRawX();
                        startY = e.getRawY();
                        offX = v.getX() - startX;
                        offY = v.getY() - startY;
                        moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (!moved && Math.hypot(e.getRawX() - startX, e.getRawY() - startY) > Ui.dp(PdfActivity.this, 8)) {
                            moved = true;
                        }
                        if (moved) {
                            View parent = (View) v.getParent();
                            v.setX(Math.max(0, Math.min(parent.getWidth() - v.getWidth(), e.getRawX() + offX)));
                            v.setY(Math.max(0, Math.min(parent.getHeight() - v.getHeight(), e.getRawY() + offY)));
                            placeUndo();
                            if (drawBar.getVisibility() == View.VISIBLE) placeDrawBar();
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (moved) {
                            View parent = (View) v.getParent();
                            prefs.edit()
                                    .putFloat("penX", v.getX() / Math.max(1, parent.getWidth() - v.getWidth()))
                                    .putFloat("penY", v.getY() / Math.max(1, parent.getHeight() - v.getHeight()))
                                    .apply();
                        } else {
                            bigTap();
                        }
                        return true;
                    default:
                        return true;
                }
            }
        });
        penButton = pen;
        redoButton = arrowButton(false, "Redo");
        undoButton = arrowButton(true, "Undo");
        redoButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                redo();
            }
        });
        undoButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                undo();
            }
        });
        int small = Ui.dp(this, 52);
        root.addView(redoButton, new FrameLayout.LayoutParams(small, small, Gravity.TOP | Gravity.LEFT));
        root.addView(undoButton, new FrameLayout.LayoutParams(small, small, Gravity.TOP | Gravity.LEFT));
        int mini = Ui.dp(this, 46);
        for (int i = 0; i < 2; i++) {
            final ToolButton t = new ToolButton(this, false);
            t.setElevation(Ui.dp(this, 6));
            t.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    chooseTool(t.tool);
                }
            });
            smallTools[i] = t;
            root.addView(t, new FrameLayout.LayoutParams(mini, mini, Gravity.TOP | Gravity.LEFT));
        }
        int size = Ui.dp(this, 56);
        root.addView(pen, new FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.LEFT));
        // Drawing lives in the bar along the top now: the floating pen, its small circles and
        // the floating undo/redo stay out of sight.
        pen.setVisibility(View.GONE);
        undoButton.setVisibility(View.GONE);
        redoButton.setVisibility(View.GONE);
        for (View t : smallTools) t.setVisibility(View.GONE);
        root.post(new Runnable() {
            @Override public void run() {
                placePen();
            }
        });

        scaler = new ScaleGestureDetector(this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScaleBegin(ScaleGestureDetector detector) {
                pinching = true;
                pinch = 1f;
                long now = SystemClock.uptimeMillis();
                MotionEvent cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0, 0, 0);
                PdfActivity.super.dispatchTouchEvent(cancel);
                cancel.recycle();
                frame.setPivotX(detector.getFocusX() + sideways.getScrollX());
                frame.setPivotY(detector.getFocusY());
                return true;
            }

            @Override public boolean onScale(ScaleGestureDetector detector) {
                pinch *= detector.getScaleFactor();
                float target = Math.max(1f, Math.min(4f, zoom * pinch));
                frame.setScaleX(target / zoom);
                frame.setScaleY(target / zoom);
                return true;
            }
        });

        setContentView(root);
        int start = Math.max(0, Math.min(pageCount - 1, book.chapter));
        firstVisible = start;
        lastVisible = start;
        lastKnown = start;
        list.setSelection(start);
        applyMode(start);
        startPage = start;
        ReaderActivity.autoHide(root, topBar);
    }

    // ------------------------------------------------------------ palm rejection

    /** When the stylus last touched or hovered over the screen. */
    private long lastStylus;
    /** The stylus is hovering just above the screen: the hand is surely resting on it. */
    private boolean stylusNear;
    /** A touch judged to be the hand: ignored until it lifts. */
    private boolean rejecting;
    /** During an ignored hand touch, the stylus came down: its own touches are passed on alone. */
    private boolean relaying;
    private long relayDown;
    /**
     * How long after the stylus was last near the screen a hand touch is still ignored. The
     * stylus keeps reporting while it hovers close, so this only covers the moment it leaves:
     * short, so panning and zooming with a finger work almost at once after writing.
     */
    private static final long HAND_GRACE = 400;
    /**
     * For a few seconds after writing, a finger touch is held back until it shows what it is:
     * if it moves (a pan or a page swipe) or a second finger joins (a zoom), it's let through
     * at once from its start; if it just sits there or lifts without moving, it's a resting
     * hand and is dropped. So the hand can't tap, long-press or open anything.
     */
    private static final long HAND_WATCH = 1500;
    private static final long HAND_REST = 450;
    private boolean handHeld;
    private final java.util.ArrayList<MotionEvent> held = new java.util.ArrayList<>();
    private float heldX, heldY;
    /** A finger gesture already passed on, and whether it has moved. */
    private boolean fingerLive, fingerMoved;
    private float liveX, liveY;

    private void dropHeld() {
        for (MotionEvent m : held) m.recycle();
        held.clear();
        handHeld = false;
    }

    private boolean onBars(MotionEvent e) {
        return inside(drawBar, e) || (topBar != null && topBar.getVisibility() == View.VISIBLE && inside(topBar, e));
    }

    private static boolean inside(View v, MotionEvent e) {
        if (v == null || v.getVisibility() != View.VISIBLE || v.getWidth() == 0) return false;
        int[] at = new int[2];
        v.getLocationOnScreen(at);
        float x = e.getRawX(), y = e.getRawY();
        return x >= at[0] && x < at[0] + v.getWidth() && y >= at[1] && y < at[1] + v.getHeight();
    }

    /** Stops a finger gesture already passed on (the hand turned out to be resting). */
    private void cancelLive(MotionEvent ev) {
        if (!fingerLive) return;
        MotionEvent cancel = MotionEvent.obtain(ev);
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        route(cancel);
        cancel.recycle();
        fingerLive = false;
    }

    private static boolean isPen(MotionEvent e, int i) {
        int t = e.getToolType(i);
        return t == MotionEvent.TOOL_TYPE_STYLUS || t == MotionEvent.TOOL_TYPE_ERASER;
    }

    private static int penIndex(MotionEvent e) {
        for (int i = 0; i < e.getPointerCount(); i++) if (isPen(e, i)) return i;
        return -1;
    }

    /**
     * A contact much wider than a fingertip (about 1.4 cm or more, on any finger in the
     * touch) is a palm or the side of the hand, pen or no pen.
     */
    private boolean palmSized(MotionEvent e) {
        float perMm = getResources().getDisplayMetrics().xdpi / 25.4f;
        for (int i = 0; i < e.getPointerCount(); i++) {
            if (isPen(e, i)) continue;
            if (e.getTouchMajor(i) / perMm >= 14f) return true;
        }
        return false;
    }

    /** The hover of the stylus, which comes before it touches: the hand is already down by then. */
    @Override public boolean dispatchGenericMotionEvent(MotionEvent e) {
        if (e.getPointerCount() > 0 && isPen(e, 0)) {
            int a = e.getActionMasked();
            stylusNear = a != MotionEvent.ACTION_HOVER_EXIT;
            lastStylus = SystemClock.uptimeMillis();
            // The pen came near while a finger touch sat still on the page: that was the hand.
            if (stylusNear && fingerLive && !fingerMoved) {
                cancelLive(e);
                rejecting = true;
            }
            if (stylusNear && handHeld) {
                dropHeld();
                rejecting = true;
            }
        }
        return super.dispatchGenericMotionEvent(e);
    }

    /**
     * Palm rejection. While writing with a stylus, the hand resting on the screen mustn't press
     * anything: not the page, the page counter, the toolbars or the pen button. A finger touch
     * that starts while the stylus is near the screen, or within a moment of it lifting, is
     * ignored until it lifts, as is any touch the size of a palm. The stylus itself always gets
     * through, even while the hand is down.
     */
    @Override public boolean dispatchTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        int pen = penIndex(ev);
        if (pen >= 0) lastStylus = SystemClock.uptimeMillis();
        if (action == MotionEvent.ACTION_DOWN) {
            relaying = false;
            dropHeld();
            fingerLive = false;
            // Near means it reported in just now (hovering sends a steady stream), so a pen that
            // left without saying so doesn't keep fingers locked out.
            long since = SystemClock.uptimeMillis() - lastStylus;
            boolean penAround = lastStylus > 0 && since < HAND_GRACE;
            rejecting = pen < 0 && (penAround || palmSized(ev));
            // Soon after writing, hold the touch back until it shows it's a real gesture.
            if (!rejecting && pen < 0 && lastStylus > 0 && since < HAND_WATCH && !onBars(ev)) {
                handHeld = true;
                heldX = ev.getRawX();
                heldY = ev.getRawY();
            }
        }
        if (handHeld) {
            boolean end = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL;
            float slop = Ui.dp(this, 12);
            boolean moved = Math.hypot(ev.getRawX() - heldX, ev.getRawY() - heldY) > slop;
            if (pen >= 0 || palmSized(ev)) {
                dropHeld();
                rejecting = true;
            } else if (end) {
                dropHeld();          // lifted without moving: a resting hand, or a tap — ignored
                return true;
            } else if (moved || ev.getPointerCount() > 1) {
                // A real pan, swipe or pinch: pass it on from its very start.
                java.util.ArrayList<MotionEvent> list = new java.util.ArrayList<>(held);
                held.clear();
                handHeld = false;
                for (MotionEvent m : list) {
                    route(m);
                    m.recycle();
                }
                fingerLive = true;
                fingerMoved = true;
                return route(ev);
            } else if (ev.getEventTime() - ev.getDownTime() > HAND_REST) {
                dropHeld();          // sitting still: the hand resting on the page
                rejecting = true;
            } else {
                held.add(MotionEvent.obtain(ev));
                return true;
            }
        }
        // A finger touch already let through that grows to palm size is the hand: stop it.
        if (!rejecting && fingerLive && pen < 0 && palmSized(ev)) {
            cancelLive(ev);
            rejecting = true;
        }
        // The hand was already down (and taken for a finger) when the stylus touched: drop the
        // hand's touch and follow only the stylus from here.
        if (!rejecting && pen >= 0 && ev.getPointerCount() > 1
                && action == MotionEvent.ACTION_POINTER_DOWN && ev.getActionIndex() == pen) {
            MotionEvent cancel = MotionEvent.obtain(ev);
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            route(cancel);
            cancel.recycle();
            rejecting = true;
            relaying = false;
        }
        if (!rejecting) {
            if (pen < 0) {
                if (action == MotionEvent.ACTION_DOWN) {
                    fingerLive = true;
                    fingerMoved = false;
                    liveX = ev.getRawX();
                    liveY = ev.getRawY();
                } else if (Math.hypot(ev.getRawX() - liveX, ev.getRawY() - liveY) > Ui.dp(this, 12)) {
                    fingerMoved = true;
                }
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) fingerLive = false;
            }
            return route(ev);
        }

        // The hand is down and ignored. If the stylus touches meanwhile, pass on just the stylus.
        boolean end = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL;
        if (pen >= 0) {
            boolean penLifts = end || (action == MotionEvent.ACTION_POINTER_UP && ev.getActionIndex() == pen);
            int as = !relaying ? MotionEvent.ACTION_DOWN : penLifts
                    ? (action == MotionEvent.ACTION_CANCEL ? MotionEvent.ACTION_CANCEL : MotionEvent.ACTION_UP)
                    : MotionEvent.ACTION_MOVE;
            if (as == MotionEvent.ACTION_DOWN) relayDown = ev.getEventTime();
            MotionEvent alone = penOnly(ev, pen, as, relayDown);
            route(alone);
            alone.recycle();
            relaying = !penLifts;
        } else if (relaying && end) {
            relaying = false;
        }
        if (end) rejecting = false;
        return true;
    }

    /** The same moment, with only the stylus in it. */
    private static MotionEvent penOnly(MotionEvent e, int index, int action, long downTime) {
        MotionEvent.PointerProperties[] props = {new MotionEvent.PointerProperties()};
        MotionEvent.PointerCoords[] coords = {new MotionEvent.PointerCoords()};
        e.getPointerProperties(index, props[0]);
        e.getPointerCoords(index, coords[0]);
        props[0].id = 0;
        return MotionEvent.obtain(downTime, e.getEventTime(), action, 1, props, coords,
                e.getMetaState(), e.getButtonState(), e.getXPrecision(), e.getYPrecision(),
                e.getDeviceId(), e.getEdgeFlags(), e.getSource(), e.getFlags());
    }

    private boolean route(MotionEvent ev) {
        if (paged || scaler == null) return super.dispatchTouchEvent(ev);
        scaler.onTouchEvent(ev);
        if (pinching) {
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                pinching = false;
                frame.setScaleX(1f);
                frame.setScaleY(1f);
                setZoom(zoom * pinch);
            }
            return true;
        }
        return super.dispatchTouchEvent(ev);
    }

    @Override public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (renderer == null) return;
        baseWidth = getResources().getDisplayMetrics().widthPixels / (spread ? 2 : 1);
        if (penButton != null) {
            penButton.post(new Runnable() {
                @Override public void run() {
                    placePen();
                }
            });
        }
        if (paged) {
            pagedGen++;
            near.clear();
            pagedPending.clear();
            showPage(pagedPage, 0);
        } else {
            relayoutPages(1f);
        }
    }

    private void toggleBar() {
        topBar.setVisibility(topBar.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
        // The drawing bar moves down under the reader's bar, and back up when it hides.
        if (drawBar != null && drawBar.getVisibility() == View.VISIBLE) {
            topBar.post(new Runnable() {
                @Override public void run() {
                    placeDrawBar();
                }
            });
        }
    }

    // ------------------------------------------------------------- where we are

    private int currentPage() {
        if (paged) return pagedPage;
        if (list.getChildCount() == 0) return lastKnown;
        int p = list.pointToPosition(list.getWidth() / 2, list.getHeight() / 2);
        if (p < 0) p = list.getFirstVisiblePosition();
        lastKnown = Math.max(0, Math.min(pageCount - 1, p));
        return lastKnown;
    }

    private void goTo(int page) {
        page = Math.max(0, Math.min(pageCount - 1, page));
        if (paged) {
            showPage(page, 0);
        } else {
            lastKnown = page;
            list.setSelection(page);
        }
    }

    private void updatePill() {
        if (pill == null) return;
        int p = currentPage();
        boolean two = paged && spread && p + 1 < pageCount;
        pill.setText((two ? (p + 1) + "\u2013" + (p + 2) : String.valueOf(p + 1)) + " / " + pageCount);
        star.setText(markOn(p) != null ? "★" : "☆");
    }

    /** Switches between continuous scroll and page-by-page, staying on the given page. */
    private void applyMode(int page) {
        clearSelection();
        if (Ui.mode(prefs).equals("scroll") && drawBar != null && drawing) {
            stopDrawing();
        }
        String mode = Ui.mode(prefs);
        // Two pages side by side are always page by page.
        paged = spread || !mode.equals("scroll");
        layoutPages();
        sideways.setVisibility(paged ? View.GONE : View.VISIBLE);
        pagesBox.setVisibility(paged ? View.VISIBLE : View.GONE);
        // The drawing bar is always there page by page (drawing doesn't work while scrolling).
        if (drawBar != null) {
            if (paged) {
                refreshDrawBar();
                drawBar.post(new Runnable() {
                    @Override public void run() {
                        placeDrawBar();
                    }
                });
            } else {
                drawBar.setVisibility(View.GONE);
            }
        }
        if (paged) {
            showPage(page, 0);
        } else {
            lastKnown = page;
            list.setSelection(page);
            updatePill();
        }
    }


    /**
     * A keyboard: the right arrow (or Page Down) goes to the next page, the left arrow (or
     * Page Up) to the one before. Left alone while typing in a box.
     */
    @Override public boolean dispatchKeyEvent(android.view.KeyEvent e) {
        int code = e.getKeyCode();
        int delta = code == android.view.KeyEvent.KEYCODE_DPAD_RIGHT || code == android.view.KeyEvent.KEYCODE_PAGE_DOWN ? 1
                : code == android.view.KeyEvent.KEYCODE_DPAD_LEFT || code == android.view.KeyEvent.KEYCODE_PAGE_UP ? -1 : 0;
        if (delta != 0 && !(getCurrentFocus() instanceof android.widget.EditText)) {
            if (e.getAction() == android.view.KeyEvent.ACTION_DOWN) keyTurn(delta);
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    private void keyTurn(int delta) {
        if (closed || renderer == null) return;
        if (paged) {
            pages[0].listener.onTurn(delta);
        } else if (list != null) {
            int to = Math.max(0, Math.min(pageCount - 1, currentPage() + delta));
            list.smoothScrollToPositionFromTop(to, 0, 220);
        }
    }

    // ------------------------------------------------------------ page by page

    /** What a page view tells the reader. {@code k} is 0 for the first page on screen, 1 for the second. */
    private PdfPageView.Listener listenerFor(final int k) {
        return new PdfPageView.Listener() {
            /** In two-page view the right-hand page turns forward and the left-hand one back. */
            private int target(int delta) {
                if (!spread) return pagedPage + delta;
                if ((k == 0 && delta > 0) || (k == 1 && delta < 0)) return -1;
                return pagedPage + k + 2 * delta;
            }

            @Override public Bitmap peek(int delta) {
                int t = target(delta);
                if (t < 0 || t >= pageCount) return null;
                return near.get(t);
            }

            @Override public Ink.Page peekInk(int delta) {
                int t = target(delta);
                return ink.page(Math.max(0, t));
            }

            /** The page that lands on the other side of the spine when this one turns. */
            private int other(int delta) {
                if (!spread || target(delta) < 0) return -1;
                return pagedPage + 2 * delta + (1 - k);
            }

            @Override public Bitmap peekOther(int delta) {
                int t = other(delta);
                if (t < 0 || t >= pageCount) return null;
                return near.get(t);
            }

            @Override public Ink.Page peekOtherInk(int delta) {
                int t = other(delta);
                return t < 0 || t >= pageCount ? null : ink.page(t);
            }

            @Override public void onTurn(int delta) {
                int t = pagedPage + (spread ? 2 * delta : delta);
                if (t < 0) {
                    Ui.toast(PdfActivity.this, "This is the first page");
                } else if (t >= pageCount) {
                    Ui.toast(PdfActivity.this, "This is the last page");
                } else {
                    showPage(t, delta);
                }
            }

            @Override public void onTap() {
                toggleBar();
            }

            @Override public void onZoomSettled(float z) {
                if (z > 1.3f) renderPaged(pagedPage + k, Math.min(z, 3f));
            }

            @Override public void onSelect(PdfSelect.Bound a, PdfSelect.Bound b, boolean word) {
                activate(k);
                requestSelect(a, b, word);
            }

            @Override public void onSelectClear() {
                clearSelection();
            }

            @Override public void onInkStart() {
                activate(k);
                startOfChange = new Snap(ink.page(curPage()), curPage());
            }

            @Override public void onInkChanged() {
                ink.dirty = true;
                if (startOfChange != null) remember(startOfChange);
                startOfChange = null;
                refreshUndo();
                // Saved (and sent to the other devices) once the pen rests for a moment.
                pagesBox.removeCallbacks(saveInk);
                pagesBox.postDelayed(saveInk, 15000);
            }
        };
    }

    /** The page you touch becomes the one tools and selection work on. */
    private void activate(int k) {
        if (!spread) k = 0;
        if (active == k) return;
        clearSelection();
        active = k;
        pageView = pages[k];
    }

    /** Lays out one page, or two side by side like an open book. */
    private void layoutPages() {
        pagesBox.removeAllViews();
        String mode = Ui.mode(prefs);
        // Two pages always turn sideways; right-to-left books have the earlier page on the right.
        boolean rtl = mode.equals("right");
        for (PdfPageView v : pages) {
            v.mode = spread ? (rtl ? "right" : "left") : mode;
            v.hug = 0;
        }
        if (!spread) {
            pagesBox.addView(pages[0], new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            pages[1].blank();
            active = 0;
            pageView = pages[0];
            return;
        }
        PdfPageView first = rtl ? pages[1] : pages[0], second = rtl ? pages[0] : pages[1];
        // The two pages lean against each other at the spine, like an open book.
        first.hug = -1;
        second.hug = 1;
        pagesBox.addView(first, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        pagesBox.addView(second, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
    }

    /** Switches between one page and two side by side, staying where you are. */
    private void setSpread(boolean on) {
        if (on == spread) return;
        int at = currentPage() + (spread ? active : 0);
        if (drawing) stopDrawing();
        clearSelection();
        spread = on;
        prefs.edit().putBoolean("spread", on).apply();
        // Two pages read best sideways; one page goes back to however the device is held.
        setRequestedOrientation(on ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        refreshSpreadButton();
        baseWidth = getResources().getDisplayMetrics().widthPixels / (spread ? 2 : 1);
        pagedGen++;
        near.clear();
        pagedPending.clear();
        applyMode(at);
    }

    private void refreshSpreadButton() {
        if (spreadButton == null) return;
        spreadButton.showOpenBook(!spread);
    }

    /** Hands a freshly drawn page to whichever view shows it. */
    private void deliver(int pos, Bitmap result, float scale) {
        for (int k = 0; k < (spread ? 2 : 1); k++) {
            if (pos != pagedPage + k || k == holding) continue;
            PdfPageView v = pages[k];
            if (scale == 1f) {
                if (v.isWaiting()) v.arrived(result);
                else if (v.zoom() <= 1.3f) v.setBitmap(result, false);
            } else if (v.zoom() > 1.3f) {
                v.setBitmap(result, false);
            }
        }
    }

    /** How many pages either side of the current one stay drawn and ready. */
    private int window() {
        return spread ? 4 : 2;
    }

    private void showPage(int page, int direction) {
        clearSelection();
        pagedPage = Math.max(0, Math.min(pageCount - 1, page));
        // Two pages go in pairs, like a book: first and second, third and fourth, …
        if (spread) pagedPage -= pagedPage % 2;
        Iterator<Integer> it = near.keySet().iterator();
        while (it.hasNext()) if (Math.abs(it.next() - pagedPage) > window()) it.remove();
        Bitmap ready = near.get(pagedPage);
        if (ink.dirty) ink.saveSoon();
        // The current page stays on screen until the new one is drawn, then turns over to it
        // like paper: no black flash in between. With two pages, the right-hand page turns
        // going forward and the left-hand one going back, the other simply changes.
        if (!spread) {
            pages[0].turnTo(ready, ink.page(pagedPage), direction);
        } else {
            // Like a real book: forward, the right-hand page lifts, comes over the spine with
            // the next left-hand page printed on its back, and lands on the left. Only then
            // does the left side change underneath it. Back is the mirror of that.
            final boolean hasSecond = pagedPage + 1 < pageCount;
            final Bitmap second = hasSecond ? near.get(pagedPage + 1) : null;
            if (hasSecond && second == null) renderPaged(pagedPage + 1, 1f);
            final int turner = direction > 0 ? 1 : direction < 0 ? 0 : -1;
            final Bitmap[] shown = {ready, second};
            final int first = pagedPage;
            if (turner < 0) {
                pages[0].turnTo(ready, ink.page(first), 0);
                if (hasSecond) pages[1].turnTo(second, ink.page(first + 1), 0);
                else pages[1].blank();
            } else {
                final PdfPageView turning = pages[turner], still = pages[1 - turner];
                final int stillPage = first + (1 - turner);
                final boolean stillExists = stillPage < pageCount;
                holding = 1 - turner;
                Runnable land = new Runnable() {
                    @Override public void run() {
                        holding = -1;
                        if (closed || pagedPage != first) return;
                        if (!stillExists) {
                            still.blank();
                            return;
                        }
                        // Covered by the page that just landed: swap with no animation.
                        still.showNow(near.get(stillPage) != null ? near.get(stillPage) : shown[1 - turner],
                                ink.page(stillPage));
                    }
                };
                if (turning.handTurned()) {
                    turning.turnTo(shown[turner], ink.page(first + turner), direction);
                    land.run();
                } else {
                    turning.prepareFlip(stillExists ? shown[1 - turner] : null,
                            stillExists ? ink.page(stillPage) : null, land);
                    int turnPage = first + turner;
                    if (turnPage < pageCount) turning.turnTo(shown[turner], ink.page(turnPage), direction);
                    else {
                        turning.blank();
                        land.run();
                    }
                }
            }
        }
        // Each page keeps its own undo history while you're on it.
        redoStack.clear();
        undoStack.clear();
        startOfChange = null;
        refreshUndo();
        if (ready == null) renderPaged(pagedPage, 1f);
        // Get the next two pages ready in the reading direction, and one behind.
        int step = direction < 0 ? -1 : 1;
        int[] soon = spread ? new int[]{pagedPage + 2 * step, pagedPage + 2 * step + 1, pagedPage - 2 * step,
                pagedPage - 2 * step + 1} : new int[]{pagedPage + step, pagedPage + 2 * step, pagedPage - step};
        for (int p : soon) {
            if (p >= 0 && p < pageCount && !near.containsKey(p)) renderPaged(p, 1f);
        }
        updatePill();
    }

    private void renderPaged(final int pos, final float scale) {
        final int gen = pagedGen;
        final String key = pos + "@" + scale;
        if (!pagedPending.add(key)) return;
        exec.execute(new Runnable() {
            @Override public void run() {
                Bitmap bmp = null;
                try {
                    if (!closed && gen == pagedGen && Math.abs(pos - pagedPage) <= window()) {
                        PdfRenderer.Page page = renderer.openPage(pos);
                        try {
                            float a = page.getHeight() / (float) Math.max(1, page.getWidth());
                            int w = Math.max(1, Math.min(Math.round(baseWidth * scale), maxRenderWidth));
                            int h = Math.max(1, Math.round(w * a));
                            if (h > 2 * maxRenderWidth) {
                                w = Math.max(1, Math.round(w * (2f * maxRenderWidth / h)));
                                h = 2 * maxRenderWidth;
                            }
                            bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                            bmp.eraseColor(Color.WHITE);
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                        } finally {
                            page.close();
                        }
                    }
                } catch (Throwable t) {
                    bmp = null;
                }
                final Bitmap result = bmp;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (gen == pagedGen) pagedPending.remove(key);
                        if (closed || gen != pagedGen || result == null) return;
                        if (scale == 1f && Math.abs(pos - pagedPage) <= window()) near.put(pos, result);
                        deliver(pos, result, scale);
                    }
                });
            }
        });
    }

    // ------------------------------------------------- selecting text on a page

    private void clearSelection() {
        selGen++;
        selNext = null;
        selection = null;
        for (PdfPageView v : pages) if (v != null) v.setSelection(null, false);
        if (quoteBar != null) quoteBar.setVisibility(View.GONE);
    }

    /** Looks up the text between two points; only the newest request waits while one is running. */
    private void requestSelect(final PdfSelect.Bound a, final PdfSelect.Bound b, final boolean word) {
        if (selBusy) {
            selNext = new Object[]{a, b, word};
            return;
        }
        selBusy = true;
        if (word) selGen++;
        final int gen = selGen;
        final int page = curPage();
        exec.execute(new Runnable() {
            @Override public void run() {
                PdfSelect.Result found = null;
                try {
                    if (!closed) {
                        PdfRenderer.Page p = renderer.openPage(page);
                        try {
                            found = PdfSelect.select(p, a, b);
                        } finally {
                            p.close();
                        }
                        if (found == null || found.unsupported) found = pdfText.select(page, a, b);
                    }
                } catch (Throwable ignored) {
                }
                final PdfSelect.Result result = found;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        selBusy = false;
                        if (closed || isDestroyed()) return;
                        if (gen == selGen && page == curPage() && paged) showSelection(result, word);
                        Object[] next = selNext;
                        selNext = null;
                        if (next != null) {
                            requestSelect((PdfSelect.Bound) next[0], (PdfSelect.Bound) next[1], (Boolean) next[2]);
                        }
                    }
                });
            }
        });
    }

    private void showSelection(PdfSelect.Result r, boolean word) {
        if (r == null || r.text.isEmpty() || r.rects.isEmpty()) {
            // Nothing under the finger: keep what is already selected while dragging.
            if (word) {
                selection = null;
                pageView.setSelection(null, false);
                quoteBar.setVisibility(View.GONE);
                Ui.toast(this, "No text here to select (scanned pages are pictures)");
            } else if (r != null && r.error != null && !selWarned) {
                selWarned = true;
                Ui.toast(this, "The selection could not be extended: " + r.error);
            }
            return;
        }
        selection = r;
        pageView.setSelection(r, word);
        float[] at = pageView.selectionBounds();
        if (at != null) {
            // The gap below leaves room for the two gold handles under the text.
            Ui.placeNear(quoteBar, pageView, at[0], at[1], at[2], at[3], Ui.dp(this, 34));
        }
    }

    /** 0 saves the selection as a quote, 1 shares it, 2 translates it. */
    private void useSelection(int action) {
        String text = selection == null ? "" : Quotes.clean(selection.text);
        int page = curPage();
        if (text.isEmpty()) {
            Ui.toast(this, "Select some text first");
        } else if (action == 2) {
            Translate.show(this, text, book.title);
        } else if (action == 1) {
            Quotes.share(this, Quotes.shareText(book.title, book.author, text));
        } else if (action == 3) {
            // Straight to X, with the book's name, even where X isn't in the share list.
            if (!XQueue.openX(this, Quotes.shareText(book.title, book.author, text))) {
                Ui.toast(this, "Could not open X");
            }
        } else if (Quotes.add(this, book, text, "Page " + (page + 1))) {
            Ui.toast(this, "Quote saved");
        } else {
            Ui.toast(this, "This quote is already saved");
        }
        // The text stays selected, so it can be translated and then saved, or the other way
        // round. A tap anywhere on the page lets it go.
    }

    // --------------------------------------------------- drawing and highlighting

    /**
     * The drawing bar along the top of the screen: the tools, the colours, three thicknesses,
     * undo and redo, and close, all one tap away. It stays open while you read and turn pages,
     * until it's closed. On a narrow phone it slides sideways.
     */
    private View buildDrawBar() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(this, 10), Ui.dp(this, 6), Ui.dp(this, 10), Ui.dp(this, 6));

        final int[] tools = {PdfPageView.PEN, PdfPageView.MARKER, PdfPageView.ERASER};
        toolIcons = new ToolButton[tools.length];
        for (int i = 0; i < tools.length; i++) {
            final int tool = tools[i];
            ToolButton t = new ToolButton(this, false);
            t.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    pageView.tool = tool;
                    if (!drawing) startDrawing(false);
                    refreshDrawBar();
                }
            });
            toolIcons[i] = t;
            row.addView(t, square(40, 2));
        }
        row.addView(divider());

        colorDots = new View[COLORS.length];
        for (int i = 0; i < COLORS.length; i++) {
            final int color = COLORS[i];
            View dot = new View(this);
            dot.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (pageView.tool == PdfPageView.ERASER) pageView.tool = PdfPageView.PEN;
                    if (pageView.tool == PdfPageView.MARKER) pageView.markerColor = color;
                    else pageView.penColor = color;
                    prefs.edit().putInt("penColor", pageView.penColor).putInt("markerColor", pageView.markerColor).apply();
                    if (!drawing) startDrawing(false);
                    refreshDrawBar();
                }
            });
            colorDots[i] = dot;
            row.addView(dot, square(28, 4));
        }
        row.addView(divider());

        // Thickness: a slider, with a dot beside it showing the line it will draw.
        thickPreview = new View(this) {
            private final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);

            @Override protected void onDraw(android.graphics.Canvas c) {
                boolean marker = pageView.tool == PdfPageView.MARKER;
                float w = marker ? markerWidthFor(thick(true)) : penWidthFor(thick(false));
                // As wide as the line would look on the page on screen.
                float page = Math.max(1, pageView.getWidth());
                float r = Math.max(1.5f * getResources().getDisplayMetrics().density,
                        Math.min(getWidth() / 2f - 1, w * page / 2f));
                p.setColor(pageView.tool == PdfPageView.ERASER ? 0x55DDDDDD
                        : marker ? (pageView.markerColor & 0x00FFFFFF) | 0xAA000000 : pageView.penColor);
                c.drawCircle(getWidth() / 2f, getHeight() / 2f, r, p);
                p.setStyle(android.graphics.Paint.Style.STROKE);
                p.setStrokeWidth(getResources().getDisplayMetrics().density);
                p.setColor(0x44FFFFFF);
                c.drawCircle(getWidth() / 2f, getHeight() / 2f, Math.min(getWidth(), getHeight()) / 2f - 1, p);
                p.setStyle(android.graphics.Paint.Style.FILL);
            }
        };
        thickGroup = new LinearLayout(this);
        thickGroup.setOrientation(LinearLayout.HORIZONTAL);
        thickGroup.setGravity(Gravity.CENTER_VERTICAL);
        thickGroup.addView(thickPreview, square(34, 2));
        thickBar = new android.widget.SeekBar(this);
        thickBar.setMax(100);
        thickBar.setContentDescription("Line thickness");
        android.content.res.ColorStateList gold = android.content.res.ColorStateList.valueOf(BookView.GOLD);
        thickBar.setProgressTintList(gold);
        thickBar.setThumbTintList(gold);
        thickBar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0x55FFFFFF));
        thickBar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar bar, int value, boolean fromUser) {
                if (settingThick || !fromUser) return;
                if (pageView.tool == PdfPageView.ERASER) return;
                prefs.edit().putInt(pageView.tool == PdfPageView.MARKER ? "markerThick" : "penThick", value).apply();
                refreshTools();
                thickPreview.invalidate();
            }

            @Override public void onStartTrackingTouch(android.widget.SeekBar bar) {
                if (pageView.tool == PdfPageView.ERASER) {
                    pageView.tool = PdfPageView.PEN;
                    refreshDrawBar();
                }
                if (!drawing) startDrawing(false);
            }

            @Override public void onStopTrackingTouch(android.widget.SeekBar bar) {
                refreshDrawBar();
            }
        });
        // The slider takes all the room left over, so the bar fills the screen's width.
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        thickGroup.addView(thickBar, tlp);
        row.addView(thickGroup, new LinearLayout.LayoutParams(Ui.dp(this, 178), ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        thickDivider = divider();
        row.addView(thickDivider);

        barRedo = new CurvedArrow(this, false);
        barUndo = new CurvedArrow(this, true);
        barUndo.setContentDescription("Undo");
        barRedo.setContentDescription("Redo");
        barUndo.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                undo();
            }
        });
        barRedo.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                redo();
            }
        });
        row.addView(barUndo, square(38, 1));
        row.addView(barRedo, square(38, 1));

        // The hand: back to reading, so a finger turns pages again (the stylus always draws).
        handButton = new TextView(this);
        handButton.setText("\u270B");
        handButton.setTextSize(19);
        handButton.setGravity(Gravity.CENTER);
        handButton.setContentDescription("Switch between reading and drawing");
        handButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                // A toggle: reading (a finger turns pages) or drawing with the last tool used.
                if (drawing) stopDrawing();
                else startDrawing(false);
            }
        });
        row.addView(handButton, square(40, 2));

        // No sideways scrolling: everything fits. On a narrow screen the thickness slider moves to
        // a second line and the buttons shrink just enough to fit across (see fitDrawBar).
        barRow = row;
        barBase = new int[row.getChildCount()][];
        for (int i = 0; i < row.getChildCount(); i++) {
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) row.getChildAt(i).getLayoutParams();
            barBase[i] = new int[] {lp.width, lp.height, lp.leftMargin, lp.rightMargin};
        }
        barRow2 = new LinearLayout(this);
        barRow2.setOrientation(LinearLayout.HORIZONTAL);
        barRow2.setGravity(Gravity.CENTER_VERTICAL);
        barRow2.setPadding(Ui.dp(this, 10), 0, Ui.dp(this, 10), Ui.dp(this, 6));
        barRow2.setVisibility(View.GONE);
        LinearLayout slide = new LinearLayout(this);
        slide.setOrientation(LinearLayout.VERTICAL);
        slide.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        slide.addView(barRow2, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF2101014);
        bg.setCornerRadius(Ui.dp(this, 30));
        bg.setStroke(Ui.dp(this, 1), 0x55D4AF6A);
        slide.setBackground(bg);
        slide.setElevation(Ui.dp(this, 8));
        slide.setClickable(true);
        return slide;
    }

    private LinearLayout.LayoutParams square(int sizeDp, int marginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(this, sizeDp), Ui.dp(this, sizeDp));
        lp.setMargins(Ui.dp(this, marginDp), 0, Ui.dp(this, marginDp), 0);
        return lp;
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(0x2EFFFFFF);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Math.max(1, Ui.dp(this, 1)), Ui.dp(this, 26));
        lp.setMargins(Ui.dp(this, 6), 0, Ui.dp(this, 6), 0);
        v.setLayoutParams(lp);
        return v;
    }

    private void refreshDrawBar() {
        int[] tools = {PdfPageView.PEN, PdfPageView.MARKER, PdfPageView.ERASER};
        for (int i = 0; i < toolIcons.length; i++) {
            // The tool in use turns red with a white icon; the others stay white.
            toolIcons[i].chosen = drawing && pageView.tool == tools[i];
            toolIcons[i].setBackground(null);
            toolIcons[i].set(tools[i], colorOf(tools[i]), false);
        }
        GradientDrawable hand = new GradientDrawable();
        hand.setShape(GradientDrawable.OVAL);
        hand.setColor(drawing ? 0x00000000 : 0x40D4AF6A);
        if (!drawing) hand.setStroke(Ui.dp(this, 2), BookView.GOLD);
        handButton.setBackground(hand);
        handButton.setTextColor(drawing ? 0x99FFFFFF : 0xFFFFFFFF);
        boolean eraser = pageView.tool == PdfPageView.ERASER;
        int current = pageView.tool == PdfPageView.MARKER ? pageView.markerColor : pageView.penColor;
        for (int i = 0; i < colorDots.length; i++) {
            GradientDrawable dot = new GradientDrawable();
            dot.setShape(GradientDrawable.OVAL);
            dot.setColor(COLORS[i]);
            boolean on = COLORS[i] == current && !eraser;
            dot.setStroke(Ui.dp(this, on ? 3 : 1), on ? 0xFFFFFFFF : 0x66FFFFFF);
            colorDots[i].setBackground(dot);
        }
        settingThick = true;
        thickBar.setProgress(thick(pageView.tool == PdfPageView.MARKER));
        settingThick = false;
        thickBar.setAlpha(eraser ? 0.45f : 1f);
        thickPreview.invalidate();
        refreshTools();
        refreshUndo();
    }

    /** Opens or closes the drawing tools; while they are open a finger draws too. */
    /** Puts the pen button where it was last dragged to (bottom-right the first time). */
    private void placePen() {
        View parent = (View) penButton.getParent();
        if (parent == null || parent.getWidth() == 0) return;
        float fx = prefs.getFloat("penX", 0.5f), fy = prefs.getFloat("penY", 0.86f);
        penButton.setX(Math.max(0, Math.min(1, fx)) * (parent.getWidth() - penButton.getWidth()));
        penButton.setY(Math.max(0, Math.min(1, fy)) * (parent.getHeight() - penButton.getHeight()));
        placeUndo();
        refreshUndo();
        refreshTools();
        if (drawBar.getVisibility() == View.VISIBLE) placeDrawBar();
    }

    /** Undo or redo, drawn as a curved arrow (no button shape around it). */
    private View arrowButton(boolean towardsLeft, String name) {
        CurvedArrow a = new CurvedArrow(this, towardsLeft);
        a.setContentDescription(name);
        a.setClickable(true);
        return a;
    }

    /**
     * Redo on the left of the pen, undo on the right, level with it. Near a screen edge both go
     * on the side that has room, still redo-then-undo from left to right.
     */
    private void placeUndo() {
        View parent = (View) penButton.getParent();
        if (parent == null) return;
        float gap = Ui.dp(this, 2), w = undoButton.getLayoutParams().width;
        float px = penButton.getX(), pw = penButton.getWidth() > 0 ? penButton.getWidth() : Ui.dp(this, 56);
        float y = penButton.getY() + (pw - w) / 2f;
        float redoX = px - gap - w, undoX = px + pw + gap;
        if (redoX < 0) {
            redoX = undoX;
            undoX = redoX + w + gap;
        } else if (undoX + w > parent.getWidth()) {
            undoX = redoX;
            redoX = undoX - gap - w;
        }
        redoButton.setX(redoX);
        undoButton.setX(undoX);
        redoButton.setY(y);
        undoButton.setY(y);

        // The two small tool circles sit side by side just under the big one (above it near the bottom).
        float m = smallTools[0].getLayoutParams().width, g = Ui.dp(this, 6);
        float under = penButton.getY() + pw + g;
        float ty = under + m <= parent.getHeight() ? under : penButton.getY() - g - m;
        float left = px + pw / 2f - m - g / 2f;
        left = Math.max(0, Math.min(parent.getWidth() - 2 * m - g, left));
        smallTools[0].setX(left);
        smallTools[1].setX(left + m + g);
        smallTools[0].setY(ty);
        smallTools[1].setY(ty);
    }

    /** Big circle shows the tool in use; the small ones the other two, ready to swap in. */
    private void refreshTools() {
        // Both pages of a spread draw with the same tool and colours.
        float penW = penWidthFor(thick(false));
        float markerW = markerWidthFor(thick(true));
        for (PdfPageView v : pages) {
            if (v == null) continue;
            v.penWidth = penW;
            v.markerWidth = markerW;
            if (v == pageView) continue;
            v.tool = pageView.tool;
            v.penColor = pageView.penColor;
            v.markerColor = pageView.markerColor;
        }
        if (bigTool == null) return;
        int t = pageView.tool;
        bigTool.set(t, colorOf(t), drawing);
        bigTool.close = drawBar.getVisibility() == View.VISIBLE;
        int k = 0;
        for (int other : new int[]{PdfPageView.PEN, PdfPageView.MARKER, PdfPageView.ERASER}) {
            if (other == t) continue;
            smallTools[k++].set(other, colorOf(other), false);
        }
    }

    private int colorOf(int tool) {
        return tool == PdfPageView.MARKER ? pageView.markerColor : pageView.penColor;
    }

    private void bigTap() {
        if (drawing) {
            stopDrawing();
        } else {
            // As before: opening the tools starts with the red pen.
            pageView.tool = PdfPageView.PEN;
            startDrawing(true);
        }
    }

    /** A small circle tapped: that tool goes into the big circle and drawing starts, no menu needed. */
    private void chooseTool(int tool) {
        pageView.tool = tool;
        if (!drawing) startDrawing(false);
        if (drawBar.getVisibility() == View.VISIBLE) refreshDrawBar();
        refreshTools();
    }

    private void startDrawing(boolean withMenu) {
        if (!paged) {
            Ui.toast(this, "Drawing works page by page. Switch in \u22EE \u2192 Page turning.");
            return;
        }
        clearSelection();
        if (!drawing) {
            drawing = true;
            for (PdfPageView v : pages) {
                v.setDrawing(true);
                v.updateExclusion();
            }
        }
        if (withMenu) {
            refreshDrawBar();
            placeDrawBar();
        }
        if (drawBar.getVisibility() == View.VISIBLE) refreshDrawBar();
        refreshTools();
        bigTool.invalidate();
    }

    private void stopDrawing() {
        drawing = false;
        for (PdfPageView v : pages) {
            v.setDrawing(false);
            v.updateExclusion();
        }
        if (ink.dirty) ink.saveSoon();
        refreshTools();
        if (drawBar.getVisibility() == View.VISIBLE) refreshDrawBar();
    }

    /** Records the page as it was before a change, so undo can go back to it. */
    private void remember(Snap before) {
        undoStack.add(before);
        if (undoStack.size() > 100) undoStack.remove(0);
        redoStack.clear();
    }

    private void refreshUndo() {
        if (undoButton == null) return;
        undoButton.setAlpha(undoStack.isEmpty() ? 0.4f : 1f);
        redoButton.setAlpha(redoStack.isEmpty() ? 0.4f : 1f);
        if (barUndo != null) {
            barUndo.setAlpha(undoStack.isEmpty() ? 0.4f : 1f);
            barRedo.setAlpha(redoStack.isEmpty() ? 0.4f : 1f);
        }
    }

    private void restore(Snap snap) {
        Ink.Page p = ink.page(snap.page);
        p.strokes.clear();
        p.strokes.addAll(snap.strokes);
        p.marks.clear();
        p.marks.addAll(snap.marks);
        ink.dirty = true;
        for (PdfPageView v : pages) v.invalidate();
        refreshUndo();
    }

    /** Takes back the last change on this page, whether drawing, erasing or highlighting. */
    private void undo() {
        if (undoStack.isEmpty()) return;
        Snap back = undoStack.remove(undoStack.size() - 1);
        redoStack.add(new Snap(ink.page(back.page), back.page));
        restore(back);
    }

    private void redo() {
        if (redoStack.isEmpty()) return;
        Snap again = redoStack.remove(redoStack.size() - 1);
        undoStack.add(new Snap(ink.page(again.page), again.page));
        restore(again);
    }

    /** Puts the pen tools right beside the pen button. */
    /** The drawing bar sits at the top, just under the reader's own bar when that shows. */
    /**
     * Makes everything in the bar fit across the given width with no scrolling: one line when
     * there's room, otherwise the thickness slider gets its own line underneath and the
     * buttons shrink just as much as needed.
     */
    private void fitDrawBar(int width) {
        if (width <= 0 || width == barFitWidth || barRow == null) return;
        barFitWidth = width;
        // Always one line. The slider takes whatever room is left, down to a short minimum;
        // only if even that doesn't fit do the buttons shrink a little too.
        int slot = thickSlot();
        int pad = barRow.getPaddingLeft() + barRow.getPaddingRight();
        int minThick = Ui.dp(this, 34 + 4 + 56);
        int rest = 0;
        for (int i = 0; i < barBase.length; i++) {
            if (i != slot) rest += barBase[i][0] + barBase[i][2] + barBase[i][3];
        }
        float k = Math.min(1f, (width - pad - minThick) / (float) Math.max(1, rest));
        k = Math.max(0.6f, k);
        for (int i = 0; i < barBase.length; i++) {
            View v = barRow.getChildAt(i);
            if (v == null) break;
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) v.getLayoutParams();
            if (i == slot) {
                lp.width = minThick;
                lp.weight = 1f;
                v.setLayoutParams(lp);
                continue;
            }
            int[] b = barBase[i];
            lp.width = b[0] > 0 ? Math.round(b[0] * k) : b[0];
            lp.height = b[1] > 0 && b[1] == b[0] ? Math.round(b[1] * k) : b[1];
            lp.leftMargin = Math.round(b[2] * k);
            lp.rightMargin = Math.round(b[3] * k);
            v.setLayoutParams(lp);
        }
        handButton.setTextSize(19 * k);
        barRow.requestLayout();
    }

    /** Where the thickness group sits in the one-line bar. */
    private int thickSlot() {
        return 3 + 1 + COLORS.length + 1;
    }

    private void placeDrawBar() {
        View parent = (View) drawBar.getParent();
        int inset = 0;
        if (parent != null && parent.getRootWindowInsets() != null) {
            android.view.WindowInsets wi = parent.getRootWindowInsets();
            if (Build.VERSION.SDK_INT >= 30) {
                // Only what's on screen right now: while drawing the status bar is hidden,
                // so this is 0 and the bar goes right to the top.
                inset = wi.getInsets(android.view.WindowInsets.Type.statusBars()
                        | android.view.WindowInsets.Type.displayCutout()).top;
            } else if (Build.VERSION.SDK_INT >= 23) {
                inset = wi.getSystemWindowInsetTop();
            }
        }
        // The page area may already start below the status bar; only make up the part that
        // still lies under it, so the bar sits right at the top of the screen.
        int parentTop = 0;
        if (parent != null) {
            int[] at = new int[2];
            parent.getLocationOnScreen(at);
            parentTop = at[1] + parent.getPaddingTop();
        }
        int under = Math.max(0, inset - parentTop);
        int barH = 0;
        if (topBar != null && topBar.getVisibility() == View.VISIBLE) {
            barH = topBar.getHeight();
            if (barH == 0) {
                // Just shown and not laid out yet: measure it now so the bar moves at once.
                int w = parent != null ? parent.getWidth() : getResources().getDisplayMetrics().widthPixels;
                topBar.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                barH = topBar.getMeasuredHeight();
            }
        }
        int below = Math.max(under, barH);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) drawBar.getLayoutParams();
        int top = below + Ui.dp(this, 4);
        // Slide smoothly to the new place rather than jumping.
        if (drawBar.getVisibility() == View.VISIBLE && drawBar.isLaidOut() && lp.topMargin != top) {
            drawBar.animate().cancel();
            drawBar.setTranslationY(drawBar.getTranslationY() + lp.topMargin - top);
            drawBar.animate().translationY(0).setDuration(180)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
        }
        lp.topMargin = top;
        int side = Ui.dp(this, 8);
        lp.leftMargin = side;
        lp.rightMargin = side;
        if (parent != null) fitDrawBar(parent.getWidth() - 2 * side);
        drawBar.setLayoutParams(lp);
        drawBar.setVisibility(View.VISIBLE);
        drawBar.bringToFront();
    }


    /**
     * While the drawing tools are open the system bars are hidden. In that state Android
     * no longer goes "back" on a swipe from the screen edge (the first swipe only brings
     * the bars back for a moment), so strokes can start right at the page border.
     */
    private void hideSystemBars(boolean on) {
        if (Build.VERSION.SDK_INT < 30) return;
        WindowInsetsController controller = getWindow().getInsetsController();
        if (controller == null) return;
        if (on) {
            controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            controller.hide(WindowInsets.Type.systemBars());
        } else {
            controller.show(WindowInsets.Type.systemBars());
        }
    }

    /** Turns the selected text into a lasting highlight on the page. */
    private void highlightSelection() {
        float aspect = pageView.aspect();
        if (selection == null || selection.rects.isEmpty() || aspect <= 0) {
            clearSelection();
            return;
        }
        Ink.Mark m = new Ink.Mark();
        m.color = pageView.markerColor;
        m.rects = new float[selection.rects.size() * 4];
        int k = 0;
        for (android.graphics.RectF r : selection.rects) {
            m.rects[k++] = r.left;
            m.rects[k++] = r.top * aspect;
            m.rects[k++] = r.right;
            m.rects[k++] = r.bottom * aspect;
        }
        remember(new Snap(ink.page(curPage()), curPage()));
        ink.page(curPage()).marks.add(m);
        ink.dirty = true;
        refreshUndo();
        ink.saveSoon();
        clearSelection();
        pageView.invalidate();
    }

    // -------------------------------------------------------- continuous scroll

    private int pageWidth() {
        return Math.max(1, Math.round(baseWidth * zoom));
    }

    private void setZoom(float z) {
        z = Math.max(1f, Math.min(4f, z));
        if (Math.abs(z - zoom) < 0.02f) return;
        float ratio = z / zoom;
        zoom = z;
        relayoutPages(ratio);
    }

    private void relayoutPages(float ratio) {
        int pos = list.getFirstVisiblePosition();
        View top = list.getChildAt(0);
        int offset = top == null ? 0 : Math.round(top.getTop() * ratio);
        generation++;
        cache.evictAll();
        pending.clear();
        frame.fixedWidth = pageWidth();
        frame.requestLayout();
        adapter.notifyDataSetChanged();
        list.setSelectionFromTop(pos, offset);
    }

    private final class PageAdapter extends BaseAdapter {
        @Override public int getCount() { return pageCount; }
        @Override public Object getItem(int position) { return position; }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View convertView, ViewGroup parent) {
            ImageView iv = convertView instanceof ImageView ? (ImageView) convertView : new ImageView(PdfActivity.this);
            int w = pageWidth();
            int h = Math.max(1, Math.round(w * aspect[position]));
            ViewGroup.LayoutParams lp = iv.getLayoutParams();
            if (lp == null) {
                lp = new AbsListView.LayoutParams(w, h);
            } else {
                lp.width = w;
                lp.height = h;
            }
            iv.setLayoutParams(lp);
            iv.setScaleType(ImageView.ScaleType.FIT_XY);
            iv.setBackgroundColor(night ? 0xFF16161A : 0xFFF4F4F4);
            iv.setColorFilter(night ? INVERT : null);
            iv.setTag(position);
            Bitmap bmp = cache.get(position);
            iv.setImageBitmap(bmp);
            if (bmp == null) request(position);
            return iv;
        }
    }

    private void request(final int pos) {
        if (pos < firstVisible) firstVisible = pos;
        if (pos > lastVisible) lastVisible = pos;
        if (!pending.add(pos)) return;
        final int gen = generation;
        final int w = Math.min(pageWidth(), maxRenderWidth);
        exec.execute(new Runnable() {
            @Override public void run() {
                Bitmap bmp = null;
                float a = 0f;
                try {
                    if (!closed && gen == generation && pos >= firstVisible - 2 && pos <= lastVisible + 2) {
                        PdfRenderer.Page page = renderer.openPage(pos);
                        try {
                            a = page.getHeight() / (float) Math.max(1, page.getWidth());
                            int h = Math.max(1, Math.round(w * a));
                            bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                            bmp.eraseColor(Color.WHITE);
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                        } finally {
                            page.close();
                        }
                    }
                } catch (Throwable t) {
                    bmp = null;
                }
                final Bitmap result = bmp;
                final float pageAspect = a;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (gen == generation) pending.remove(pos);
                        if (closed || gen != generation || result == null) return;
                        cache.put(pos, result);
                        if (Math.abs(aspect[pos] - pageAspect) > 0.01f) {
                            aspect[pos] = pageAspect;
                            adapter.notifyDataSetChanged();
                            return;
                        }
                        for (int i = 0; i < list.getChildCount(); i++) {
                            View child = list.getChildAt(i);
                            if (child instanceof ImageView && Integer.valueOf(pos).equals(child.getTag())) {
                                ((ImageView) child).setImageBitmap(result);
                            }
                        }
                    }
                });
            }
        });
    }

    // --------------------------------------------------------------------- menu

    private void showMenu() {
        final boolean onGoodreads = Goodreads.matched(this, book);
        java.util.List<String> list = new java.util.ArrayList<>(java.util.Arrays.asList("Page turning…", "Bookmarks",
                "Save a quote from this page", "Quotes from this book", night ? "Day mode" : "Night mode",
                "Use this page as cover", "Update Goodreads"));
        if (onGoodreads) list.add("Goodreads: pick another edition");
        String[] items = list.toArray(new String[0]);
        new AlertDialog.Builder(this)
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) {
                            final int page = currentPage();
                            Ui.pickMode(PdfActivity.this, prefs, new Runnable() {
                                @Override public void run() {
                                    applyMode(page);
                                }
                            });
                        } else if (which == 1) {
                            Ui.showMarks(PdfActivity.this, lib, book, new Ui.MarkPick() {
                                @Override public void open(Book.Mark m) {
                                    goTo(m.chapter);
                                }
                            }, new Runnable() {
                                @Override public void run() {
                                    updatePill();
                                }
                            });
                        } else if (which == 2) {
                            quoteFromPage();
                        } else if (which == 3) {
                            Intent i = new Intent(PdfActivity.this, QuotesActivity.class);
                            i.putExtra("book", book.id);
                            startActivity(i);
                        } else if (which == 4) {
                            night = !night;
                            prefs.edit().putBoolean("pdfNight", night).apply();
                            for (PdfPageView v : pages) v.setNight(night);
                            adapter.notifyDataSetChanged();
                        } else if (which == 5) {
                            CoverPicker.usePage(PdfActivity.this, book, currentPage(), new Runnable() {
                                @Override public void run() {
                                }
                            });
                        } else {
                            // Your progress, ready to paste on Goodreads.
                            int p = currentPage() + (spread && paged && currentPage() + 1 < pageCount ? 2 : 1);
                            float f = pageCount > 0 ? p / (float) pageCount : book.progress;
                            if (which == 6) Goodreads.update(PdfActivity.this, book, f, p, pageCount);
                            else Goodreads.rematch(PdfActivity.this, book, f, p, pageCount);
                        }
                    }
                })
                .show();
    }

    private void askPage() {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setHint("1 – " + pageCount);
        FrameLayout wrap = new FrameLayout(this);
        wrap.setPadding(Ui.dp(this, 22), Ui.dp(this, 8), Ui.dp(this, 22), 0);
        wrap.addView(input);
        new AlertDialog.Builder(this)
                .setTitle("Go to page")
                .setView(wrap)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Go", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        try {
                            goTo(Integer.parseInt(input.getText().toString().trim()) - 1);
                        } catch (NumberFormatException ignored) {
                        }
                    }
                })
                .show();
    }

    // ---------------------------------------------------------------- bookmarks

    private Book.Mark markOn(int page) {
        for (Book.Mark m : book.marks) if (m.chapter == page) return m;
        return null;
    }

    private void toggleBookmark() {
        int page = currentPage();
        Book.Mark here = markOn(page);
        if (here != null) {
            book.marks.remove(here);
            Ui.toast(this, "Bookmark removed");
        } else {
            Book.Mark m = new Book.Mark();
            m.chapter = page;
            m.label = "Page " + (page + 1);
            m.time = System.currentTimeMillis();
            book.marks.add(m);
            book.sortMarks();
            Ui.toast(this, "Page " + (page + 1) + " bookmarked");
        }
        book.marksTime = System.currentTimeMillis();
        lib.save();
        updatePill();
    }

    // ------------------------------------------------------------------- quotes

    /**
     * Reads the words on a page. Android can only do this from version 15 on, so the
     * call is looked up at run time and older phones simply get no text.
     */
    private static String pageText(PdfRenderer.Page page) {
        try {
            Object contents = page.getClass().getMethod("getTextContents").invoke(page);
            StringBuilder sb = new StringBuilder();
            if (contents instanceof List) {
                for (Object c : (List<?>) contents) {
                    Object text = c.getClass().getMethod("getText").invoke(c);
                    if (text != null) sb.append(text).append('\n');
                }
            }
            return sb.toString().trim();
        } catch (Throwable t) {
            return "";
        }
    }

    private void quoteFromPage() {
        final int page = currentPage();
        exec.execute(new Runnable() {
            @Override public void run() {
                String text = "";
                try {
                    if (!closed) {
                        PdfRenderer.Page p = renderer.openPage(page);
                        try {
                            text = pageText(p);
                        } finally {
                            p.close();
                        }
                        if (text.isEmpty()) text = pdfText.pageText(page);
                    }
                } catch (Throwable ignored) {
                }
                final String found = text;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (!closed && !isDestroyed()) showQuoteEditor(page, found);
                    }
                });
            }
        });
    }

    private void showQuoteEditor(final int page, String text) {
        final boolean typing = text.isEmpty();
        final TextView field;
        View body;
        if (typing) {
            // Nothing to pick from, so the quote is typed; kept short so it fits above the keyboard.
            EditText edit = new EditText(this);
            edit.setHint("Type or paste the quote here");
            edit.setMaxLines(5);
            field = edit;
            body = edit;
        } else {
            // Text that can be selected but not typed into, so the keyboard never opens.
            field = new TextView(this);
            field.setText(text);
            field.setTextColor(Ui.INK);
            field.setLineSpacing(Ui.dp(this, 3), 1f);
            field.setTextIsSelectable(true);
            final int maxHeight = Math.round(getResources().getDisplayMetrics().heightPixels * 0.5f);
            ScrollView scroll = new ScrollView(this) {
                @Override protected void onMeasure(int widthSpec, int heightSpec) {
                    super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST));
                }
            };
            scroll.addView(field);
            body = scroll;
        }
        field.setTextSize(15);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(this, 20), Ui.dp(this, 12), Ui.dp(this, 20), Ui.dp(this, 18));

        // The buttons sit at the top so neither a long page nor the keyboard can hide them.
        LinearLayout buttons = new LinearLayout(this);
        buttons.setGravity(Gravity.CENTER_VERTICAL);
        TextView save = Ui.pill(this, "Save quote", true);
        TextView share = Ui.pill(this, "Share", false);
        TextView cancel = Ui.barButton(this, "Cancel", 13.5f, null);
        buttons.addView(save);
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        gap.leftMargin = Ui.dp(this, 10);
        buttons.addView(share, gap);
        buttons.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        buttons.addView(cancel);
        box.addView(buttons);

        TextView hint = new TextView(this);
        hint.setTextSize(12.5f);
        hint.setTextColor(0x99B8B2A6);
        hint.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 10));
        hint.setText(typing
                ? "This page has no readable text (it is probably a scanned picture). "
                + "You can type the quote instead."
                : "Hold a word and drag to select the part you want, then tap Save quote. "
                + "With nothing selected, the whole page is saved.");
        box.addView(hint);
        box.addView(body);

        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Quote from page " + (page + 1))
                .setView(box)
                .create();
        View.OnClickListener done = new View.OnClickListener() {
            @Override public void onClick(View v) {
                String all = field.getText().toString();
                int a = Math.max(0, Math.min(field.getSelectionStart(), field.getSelectionEnd()));
                int b = Math.min(all.length(), Math.max(field.getSelectionStart(), field.getSelectionEnd()));
                String chosen = Quotes.clean(b > a ? all.substring(a, b) : all);
                if (chosen.isEmpty()) {
                    Ui.toast(PdfActivity.this, "There is no text to save");
                    return;
                }
                if (v == share) {
                    Quotes.share(PdfActivity.this, Quotes.shareText(book.title, book.author, chosen));
                } else if (Quotes.add(PdfActivity.this, book, chosen, "Page " + (page + 1))) {
                    Ui.toast(PdfActivity.this, "Quote saved");
                } else {
                    Ui.toast(PdfActivity.this, "This quote is already saved");
                }
                dialog.dismiss();
            }
        };
        save.setOnClickListener(done);
        share.setOnClickListener(done);
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dialog.dismiss();
            }
        });
        // When the keyboard does open (typing), the dialog shrinks to stay above it.
        if (dialog.getWindow() != null) {
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        dialog.show();
    }

    // ---------------------------------------------------------------- lifecycle

    @Override protected void onPause() {
        super.onPause();
        if (ink != null && ink.dirty) ink.save();
        if (book != null && renderer != null && list != null) {
            int page = currentPage();
            book.chapter = page;
            book.progress = pageCount <= 1 ? 1f : Math.min(1f, (page + 1) / (float) pageCount);
            if (!paged && list.getChildCount() > 0 && list.getLastVisiblePosition() >= pageCount - 1) {
                book.progress = 1f;
            }
            if (startPage >= 0 && page != startPage) {
                book.posTime = System.currentTimeMillis();
                startPage = page;
            }
            lib.save();
            History.record(this, book, "Page " + (page + 1) + " of " + pageCount);
        }
        stopSyncWatch();
    }

    // ------------------------------------------------------------ other devices

    private final Runnable synced = new Runnable() {
        @Override public void run() {
            checkPending();
            freshInk();
        }
    };

    private final Runnable saveInk = new Runnable() {
        @Override public void run() {
            if (ink == null || !ink.dirty || closed) return;
            // Never while writing: wait until the pen has rested.
            if (Ink.penBusy()) {
                pagesBox.postDelayed(this, 5000);
                return;
            }
            ink.saveSoon();
        }
    };

    /** Shows drawings that arrived from another device, if nothing is being drawn here. */
    private void freshInk() {
        if (ink == null || closed || !ink.stale()) return;
        ink = Ink.load(this, book.id);
        Ink.open = ink;
        if (paged) {
            if (pageView != null) showPage(pagedPage, 0);
        } else if (adapter != null) {
            adapter.notifyDataSetChanged();
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (book == null) return;
        Sync.openBookId = book.id;
        Ink.open = ink;
        Sync.listen(synced);
        freshInk();
        Sync.request(this);
        checkPending();
    }

    private void stopSyncWatch() {
        if (book == null) return;
        if (book.id.equals(Sync.openBookId)) Sync.openBookId = null;
        if (Ink.open == ink) Ink.open = null;
        Sync.unlisten(synced);
        Sync.request(this);
    }

    /** Offers the page reached on another device, or simply continues there if nothing was read here yet. */
    private void checkPending() {
        if (renderer == null || closed || askingPending || book.pendingTime <= book.posTime) return;
        final int target = Math.max(0, Math.min(pageCount - 1, book.pendingChapter));
        int here = currentPage();
        if (target == here) {
            book.pendingTime = 0;
            lib.save();
            return;
        }
        String from = book.pendingDevice.isEmpty() ? "your other device" : "your " + book.pendingDevice;
        if (here == startPage && target > here) {
            acceptPending(target);
            Ui.toast(this, "Continued from " + from + " \u2014 page " + (target + 1));
            return;
        }
        askingPending = true;
        new AlertDialog.Builder(this)
                .setTitle("Continue where you left off?")
                .setMessage("On " + from + " you were on page " + (target + 1) + " of " + pageCount
                        + ". Here you're on page " + (here + 1) + ".")
                .setPositiveButton("Go there", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        acceptPending(target);
                    }
                })
                .setNegativeButton("Stay here", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        book.pendingTime = 0;
                        book.posTime = System.currentTimeMillis();
                        lib.save();
                        Sync.request(PdfActivity.this);
                    }
                })
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        askingPending = false;
                    }
                })
                .show();
    }

    private void acceptPending(int page) {
        book.chapter = page;
        book.progress = book.pendingProgress;
        book.posTime = book.pendingTime;
        book.pendingTime = 0;
        lib.save();
        startPage = page;
        goTo(page);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        closed = true;
        final PdfRenderer r = renderer;
        final PdfText text = pdfText;
        if (r != null) {
            exec.execute(new Runnable() {
                @Override public void run() {
                    try {
                        r.close();
                    } catch (Exception ignored) {
                    }
                    if (text != null) text.close();
                }
            });
        }
        exec.shutdown();
    }
}
