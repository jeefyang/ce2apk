package com.ce2apk.ui;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.util.Log;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import com.ce2apk.Boot;
import com.ce2apk.core.HexCodec;
import com.ce2apk.core.Native;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;

/**
 * Virtualized Hex Memory Viewer (pure code, zero XML / AndroidX / system IME).
 * - Displays 8 bytes per row: Offset (HexCodec.formatAddr) | 8 Hex bytes (HexCodec.hexByte) | ASCII (HexCodec.ascii)
 * - Centers on target address showing at least +-64 bytes on screen, with +-16KB virtualized scrolling
 * - Lazy-reads 256-byte aligned blocks via Native.readBytes on a background thread; null renders "—" safely
 * - Single-byte edit via shared embedded Keypad (2 hex digits -> HexCodec.parseHex -> Native.writeBytes)
 * - Address jump via shared embedded Keypad + quick relative offset buttons (-64 / -8 / center / +8 / +64)
 */
final class HexView extends LinearLayout {

    static final int MAX_BYTES_PER_ROW = 8;
    private static final int NARROW_BYTES_PER_ROW = 4;
    private static final int CHUNK_SIZE = 256;
    private static final int MAX_CACHED_CHUNKS = 64;
    private static final int WINDOW_HALF_BYTES = 16 * 1024;
    private static final int DEFAULT_ROWS_ABOVE_CENTER = 8; // 8 rows above target row
    private static final int DIFF_TEXT_COLOR = 0xFFFF6B6B;
    private static final int DIFF_BG_COLOR = 0x33FF5252;
    private static final int DIFF_STROKE_COLOR = 0xAAFF5252;

    interface Host {
        void onRequestJumpAddressInput(long currentTargetAddr);
        void onRequestByteEdit(long byteAddr, int currentByteVal);
        void onCancelHexEdit();
        void onFeedback(String message);
        void onByteWritten(long byteAddr, byte newValue);
        void onOpenStructView(long targetAddr, boolean hasTarget);
    }

    private static final class ByteChunk {
        final byte[] data; // null means unmapped / unreadable

        ByteChunk(byte[] data) {
            this.data = data;
        }
    }

    private volatile ExecutorService ioExecutor;
    private final Handler mainHandler;
    private final Host host;

    private final LinearLayout topBar;
    private final HorizontalScrollView navScroll;
    private final LinearLayout navBar;
    private final TextView jumpAddrBox;
    private final TextView jumpBtn;
    private final TextView refreshBtn;
    private final TextView structBtn;
    private final TextView[] stepBtns = new TextView[5];
    private final Drawable jumpBoxBgNormal;
    private final Drawable jumpBoxBgFocused;
    private boolean jumpBoxBgIsFocused = false;
    private final TextView targetSummaryView;
    private final TextView headerAddrTv;
    private final TextView headerBytesTv;
    private final TextView headerAsciiTv;
    private final LinearLayout editBannerRow;
    private final TextView editBannerText;
    private final ListView hexListView;
    private final TextView emptyView;
    private final HexRowAdapter adapter;
    private final HorizontalScrollView inspectorScroll;
    private final LinearLayout inspectorBox;
    private final TextView inspectorLine1;
    private final TextView inspectorLine2;

    private final LruCache<Long, ByteChunk> chunkCache = new LruCache<>(MAX_CACHED_CHUNKS);
    private final LruCache<Long, byte[]> prevChunkCache = new LruCache<>(MAX_CACHED_CHUNKS);
    private final Set<Long> changedByteAddrs = new HashSet<>();
    private final Set<Long> loadingChunks = new HashSet<>();

    private boolean bigEndian = false;
    private boolean narrowMode = false;
    private boolean wideToolbarMode = false;
    private boolean landscapeCompact = false;
    private int bytesPerRow = MAX_BYTES_PER_ROW;
    private boolean hasTarget = false;
    private long targetAddr = 0L;
    private boolean hasInspectAddr = false;
    private long inspectAddr = 0L;
    private long windowStartAddr = 0L;
    private int totalRows = 0;
    private int viewGeneration = 0;
    private int pendingScrollRow = -1;

    private boolean jumpInputFocused = false;
    private String jumpInputDraft = "";

    private boolean editingByte = false;
    private long editingByteAddr = 0L;
    private int editingOldByte = 0;
    private String byteEditDraft = "";

    HexView(Context ctx, ExecutorService ioExecutor, Handler mainHandler, Host host) {
        super(ctx);
        this.ioExecutor = ioExecutor;
        this.mainHandler = mainHandler;
        this.host = host;

        setOrientation(VERTICAL);
        setFocusable(false);

        int gap4 = UiStyle.dpInt(ctx, 4f);
        int gap5 = UiStyle.dpInt(ctx, 5f);

        // Row 1: Jump address input box + Jump + Refresh (and inline navBar when wide landscape)
        topBar = new LinearLayout(ctx);
        topBar.setOrientation(HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams topLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        topLp.bottomMargin = gap4;
        addView(topBar, topLp);

        jumpBoxBgNormal = UiStyle.roundedRect(ctx, UiStyle.BG_INPUT, UiStyle.BORDER_SUBTLE, 1f, 6f);
        jumpBoxBgFocused = UiStyle.roundedRect(ctx, UiStyle.BG_INPUT, UiStyle.HEX_AMBER, 1.4f, 6f);

        jumpAddrBox = new TextView(ctx);
        jumpAddrBox.setBackground(jumpBoxBgNormal);
        jumpAddrBox.setTextColor(UiStyle.TEXT_MUTED);
        jumpAddrBox.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        jumpAddrBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        jumpAddrBox.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        jumpAddrBox.setSingleLine(true);
        jumpAddrBox.setClickable(true);
        jumpAddrBox.setFocusable(false);
        jumpAddrBox.setMinHeight(UiStyle.dpInt(ctx, 44f));
        jumpAddrBox.setPadding(UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 6f));
        jumpAddrBox.setOnClickListener(v -> {
            if (host != null) {
                host.onRequestJumpAddressInput(targetAddr);
            }
        });
        topBar.addView(jumpAddrBox, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        jumpBtn = UiStyle.makeButton(
                ctx, "跳转", UiStyle.ACCENT_BG, UiStyle.ACCENT_BG_PRESSED,
                UiStyle.ACCENT, UiStyle.TEXT_PRIMARY, 11.5f, 5f
        );
        jumpBtn.setMinHeight(UiStyle.dpInt(ctx, 44f));
        jumpBtn.setOnClickListener(v -> {
            if (host != null) {
                host.onRequestJumpAddressInput(targetAddr);
            }
        });
        LayoutParams jLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        jLp.leftMargin = gap4;
        topBar.addView(jumpBtn, jLp);

        refreshBtn = UiStyle.makeButton(
                ctx, "刷新", UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED,
                UiStyle.BORDER_SUBTLE, UiStyle.TEXT_SECONDARY, 11.5f, 5f
        );
        refreshBtn.setMinHeight(UiStyle.dpInt(ctx, 44f));
        refreshBtn.setOnClickListener(v -> refreshVisible());
        LayoutParams rLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        rLp.leftMargin = gap4;
        topBar.addView(refreshBtn, rLp);

        // Row 2: Quick step controls (-64 / -8 / 居中 / +8 / +64) + summary inside horizontal scroll
        navScroll = new HorizontalScrollView(ctx);
        navScroll.setHorizontalScrollBarEnabled(false);
        navScroll.setFillViewport(true);
        navScroll.setFocusable(false);

        navBar = new LinearLayout(ctx);
        navBar.setOrientation(HORIZONTAL);
        navBar.setGravity(Gravity.CENTER_VERTICAL);
        navScroll.addView(navBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        LayoutParams navLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        navLp.bottomMargin = gap4;
        addView(navScroll, navLp);

        structBtn = UiStyle.makeButton(
                ctx, "结构体", UiStyle.STEP_HINT_BG, UiStyle.ACCENT_BG_PRESSED,
                UiStyle.STEP_HINT_CYAN, UiStyle.STEP_HINT_CYAN, 10.5f, 4f
        );
        structBtn.setTypeface(null, Typeface.BOLD);
        structBtn.setMinHeight(UiStyle.dpInt(ctx, 40f));
        structBtn.setPadding(UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 6f));
        structBtn.setOnClickListener(v -> {
            if (host != null) {
                host.onOpenStructView(hasTarget ? targetAddr : 0L, hasTarget);
            }
        });
        navBar.addView(structBtn, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        stepBtns[0] = addStepButton(ctx, navBar, "-64", -64L, true);
        stepBtns[1] = addStepButton(ctx, navBar, "-8", -8L, true);
        stepBtns[2] = addStepButton(ctx, navBar, "居中", 0L, true);
        stepBtns[3] = addStepButton(ctx, navBar, "+8", 8L, true);
        stepBtns[4] = addStepButton(ctx, navBar, "+64", 64L, true);

        targetSummaryView = new TextView(ctx);
        targetSummaryView.setText("±64B · 8B/行");
        targetSummaryView.setTextColor(UiStyle.TEXT_MUTED);
        targetSummaryView.setTypeface(Typeface.MONOSPACE);
        targetSummaryView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        targetSummaryView.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        targetSummaryView.setSingleLine(true);
        LayoutParams sumLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        sumLp.leftMargin = UiStyle.dpInt(ctx, 8f);
        navBar.addView(targetSummaryView, sumLp);

        // Row 3: Inline single-byte edit banner
        editBannerRow = new LinearLayout(ctx);
        editBannerRow.setOrientation(HORIZONTAL);
        editBannerRow.setGravity(Gravity.CENTER_VERTICAL);
        editBannerRow.setBackground(UiStyle.roundedRect(ctx, UiStyle.BG_INPUT, UiStyle.HEX_AMBER, 1f, 6f));
        editBannerRow.setPadding(UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 4f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 4f));
        editBannerRow.setVisibility(GONE);

        editBannerText = new TextView(ctx);
        editBannerText.setTextColor(UiStyle.HEX_AMBER);
        editBannerText.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        editBannerText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        editBannerText.setSingleLine(true);
        editBannerRow.addView(editBannerText, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView cancelBtn = UiStyle.makeButton(
                ctx, "取消", UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED,
                UiStyle.BORDER_SUBTLE, UiStyle.TEXT_SECONDARY, 10.5f, 4f
        );
        cancelBtn.setMinHeight(UiStyle.dpInt(ctx, 40f));
        cancelBtn.setPadding(UiStyle.dpInt(ctx, 10f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 10f), UiStyle.dpInt(ctx, 6f));
        cancelBtn.setOnClickListener(v -> {
            clearByteEditState();
            if (host != null) {
                host.onCancelHexEdit();
            }
        });
        LayoutParams cLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        cLp.leftMargin = gap4;
        editBannerRow.addView(cancelBtn, cLp);

        LayoutParams ebLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        ebLp.bottomMargin = gap4;
        addView(editBannerRow, ebLp);

        // Row 4: Column headers
        LinearLayout colHead = new LinearLayout(ctx);
        colHead.setOrientation(HORIZONTAL);
        colHead.setGravity(Gravity.CENTER_VERTICAL);
        colHead.setPadding(UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 2f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 3f));

        headerAddrTv = makeHeaderLabel(ctx, "地址 (64-bit)", Gravity.START);
        colHead.addView(headerAddrTv, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.85f));

        headerBytesTv = makeHeaderLabel(ctx, "00 01 02 03 04 05 06 07", Gravity.CENTER);
        colHead.addView(headerBytesTv, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 2.75f));

        headerAsciiTv = makeHeaderLabel(ctx, "ASCII", Gravity.END);
        colHead.addView(headerAsciiTv, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.95f));

        addView(colHead, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        // Row 5: Virtualized ListView (256B lazy chunk reading)
        FrameLayout listHost = new FrameLayout(ctx);
        listHost.setBackground(UiStyle.roundedRect(ctx, UiStyle.BG_INPUT, UiStyle.BORDER_SUBTLE, 1f, 6f));
        int lPad = UiStyle.dpInt(ctx, 4f);
        listHost.setPadding(lPad, lPad, lPad, lPad);

        hexListView = new ListView(ctx);
        hexListView.setDivider(new ColorDrawable(0xFF1A2230));
        hexListView.setDividerHeight(1);
        hexListView.setSelector(new ColorDrawable(0));
        hexListView.setCacheColorHint(0);
        hexListView.setScrollingCacheEnabled(false);
        hexListView.setFocusable(false);
        hexListView.setFocusableInTouchMode(false);
        adapter = new HexRowAdapter();
        hexListView.setAdapter(adapter);
        hexListView.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (pendingScrollRow >= 0 && (b - t) > 0) {
                final int rowToScroll = pendingScrollRow;
                pendingScrollRow = -1;
                hexListView.post(() -> hexListView.setSelectionFromTop(rowToScroll, 0));
            }
        });
        listHost.addView(hexListView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

        emptyView = new TextView(ctx);
        emptyView.setText("点击地址表中的地址、长按搜索结果，或点击上方地址框输入 hex 地址查看内存");
        emptyView.setTextColor(UiStyle.TEXT_MUTED);
        emptyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setPadding(UiStyle.dpInt(ctx, 14f), UiStyle.dpInt(ctx, 18f), UiStyle.dpInt(ctx, 14f), UiStyle.dpInt(ctx, 18f));
        listHost.addView(emptyView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

        addView(listHost, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        // Row 6: Bottom compact Data Inspector bar (reads directly from chunkCache, zero JNI calls)
        inspectorScroll = new HorizontalScrollView(ctx);
        inspectorScroll.setHorizontalScrollBarEnabled(false);
        inspectorScroll.setFillViewport(true);
        inspectorScroll.setFocusable(false);
        inspectorScroll.setBackground(UiStyle.roundedRect(ctx, UiStyle.INSPECTOR_BG, UiStyle.BORDER_SUBTLE, 1f, 5f));

        inspectorBox = new LinearLayout(ctx);
        inspectorBox.setOrientation(VERTICAL);
        inspectorBox.setPadding(UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 3f),
                UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 3f));

        inspectorLine1 = new TextView(ctx);
        inspectorLine1.setTypeface(Typeface.MONOSPACE);
        inspectorLine1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.8f);
        inspectorLine1.setTextColor(UiStyle.TEXT_MUTED);
        inspectorLine1.setSingleLine(true);
        inspectorBox.addView(inspectorLine1, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        inspectorLine2 = new TextView(ctx);
        inspectorLine2.setTypeface(Typeface.MONOSPACE);
        inspectorLine2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.8f);
        inspectorLine2.setTextColor(UiStyle.TEXT_PRIMARY);
        inspectorLine2.setSingleLine(true);
        LayoutParams il2Lp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        il2Lp.topMargin = UiStyle.dpInt(ctx, 1f);
        inspectorBox.addView(inspectorLine2, il2Lp);

        inspectorScroll.addView(inspectorBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        LayoutParams inspLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        inspLp.topMargin = gap4;
        addView(inspectorScroll, inspLp);

        refreshHeaderBoxes();
        updateInspectorBar();
    }

    void setLandscapeCompact(boolean compact) {
        if (this.landscapeCompact == compact) {
            return;
        }
        this.landscapeCompact = compact;
        applyToolbarDensity();
        if (getWidth() > 0) {
            applyToolbarLayout(compact && getWidth() >= UiStyle.dpInt(getContext(), 540f));
        } else {
            applyToolbarLayout(compact);
        }
        updateInspectorBar();
        adapter.notifyDataSetChanged();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0) {
            boolean wantNarrow = w < UiStyle.dpInt(getContext(), 370f);
            if (wantNarrow != narrowMode) {
                applyRowWidthMode(wantNarrow);
            }
            boolean wantWideToolbar = landscapeCompact && w >= UiStyle.dpInt(getContext(), 540f);
            if (wantWideToolbar != wideToolbarMode) {
                post(() -> applyToolbarLayout(wantWideToolbar));
            }
        }
    }

    private void applyToolbarLayout(boolean singleRow) {
        if (this.wideToolbarMode == singleRow) {
            return;
        }
        this.wideToolbarMode = singleRow;
        Context ctx = getContext();
        if (navBar.getParent() instanceof ViewGroup) {
            ((ViewGroup) navBar.getParent()).removeView(navBar);
        }
        if (singleRow) {
            LayoutParams nbLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            nbLp.leftMargin = UiStyle.dpInt(ctx, 6f);
            topBar.addView(navBar, nbLp);
            navScroll.setVisibility(GONE);
            targetSummaryView.setVisibility(GONE);
        } else {
            navScroll.addView(navBar, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
            ));
            navScroll.setVisibility(VISIBLE);
            targetSummaryView.setVisibility(VISIBLE);
        }
    }

    private void applyToolbarDensity() {
        Context ctx = getContext();
        int topH = UiStyle.dpInt(ctx, landscapeCompact ? 34f : 44f);
        int navH = UiStyle.dpInt(ctx, landscapeCompact ? 34f : 40f);
        int vPad = UiStyle.dpInt(ctx, landscapeCompact ? 3f : 6f);
        int hPad = UiStyle.dpInt(ctx, landscapeCompact ? 7f : 10f);
        int stepHPad = UiStyle.dpInt(ctx, landscapeCompact ? 6f : 7f);

        jumpAddrBox.setMinHeight(topH);
        jumpAddrBox.setPadding(UiStyle.dpInt(ctx, 7f), vPad, UiStyle.dpInt(ctx, 7f), vPad);
        jumpAddrBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, landscapeCompact ? 11f : 12f);

        jumpBtn.setMinHeight(topH);
        jumpBtn.setPadding(hPad, vPad, hPad, vPad);
        jumpBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, landscapeCompact ? 10.5f : 11.5f);

        refreshBtn.setMinHeight(topH);
        refreshBtn.setPadding(hPad, vPad, hPad, vPad);
        refreshBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, landscapeCompact ? 10.5f : 11.5f);

        structBtn.setMinHeight(navH);
        structBtn.setPadding(UiStyle.dpInt(ctx, 7f), vPad, UiStyle.dpInt(ctx, 7f), vPad);

        for (TextView btn : stepBtns) {
            if (btn != null) {
                btn.setMinHeight(navH);
                btn.setPadding(stepHPad, vPad, stepHPad, vPad);
            }
        }
    }

    private void applyRowWidthMode(boolean narrow) {
        this.narrowMode = narrow;
        this.bytesPerRow = narrow ? NARROW_BYTES_PER_ROW : MAX_BYTES_PER_ROW;
        headerAddrTv.setText(narrow ? "地址" : "地址 (64-bit)");
        headerBytesTv.setText(narrow ? "00 01 02 03" : "00 01 02 03 04 05 06 07");
        headerAsciiTv.setText(narrow ? "ASC" : "ASCII");
        setLinearWeight(headerAddrTv, narrow ? 1.35f : 1.85f);
        setLinearWeight(headerBytesTv, narrow ? 2.35f : 2.75f);
        setLinearWeight(headerAsciiTv, narrow ? 0.80f : 0.95f);

        if (hasTarget) {
            recomputeWindowBounds();
            refreshHeaderBoxes();
            adapter.notifyDataSetChanged();
            centerOnTargetRow();
        } else {
            refreshHeaderBoxes();
        }
    }

    private static void setLinearWeight(View view, float weight) {
        ViewGroup.LayoutParams lp = view.getLayoutParams();
        if (lp instanceof LinearLayout.LayoutParams) {
            LinearLayout.LayoutParams llp = (LinearLayout.LayoutParams) lp;
            if (llp.weight != weight) {
                llp.weight = weight;
                view.setLayoutParams(llp);
            }
        }
    }

    private String formatRowAddr(long rowAddr) {
        if (!narrowMode) {
            return HexCodec.formatAddr(rowAddr);
        }
        if ((rowAddr >>> 32) == 0L) {
            return String.format(Locale.US, "0x%08X", rowAddr & 0xFFFFFFFFL);
        }
        String full = HexCodec.formatAddr(rowAddr);
        return full.length() > 10 ? (".." + full.substring(full.length() - 10)) : full;
    }

    void setIoExecutor(ExecutorService executor) {
        if (executor != null) {
            this.ioExecutor = executor;
        }
    }

    private boolean executeIoSafe(Runnable task) {
        ExecutorService exec = this.ioExecutor;
        if (exec == null || exec.isShutdown() || task == null) {
            Log.w(Boot.TAG, "[ui] hex executeIoSafe skipped: executor unavailable");
            return false;
        }
        try {
            exec.execute(task);
            return true;
        } catch (Throwable t) {
            Log.w(Boot.TAG, "[ui] hex executeIoSafe rejected: " + t.getMessage());
            return false;
        }
    }

    private TextView addStepButton(Context ctx, LinearLayout parent, String label, long delta, boolean withLeftMargin) {
        TextView btn = UiStyle.makeButton(
                ctx, label, UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED,
                UiStyle.BORDER_SUBTLE, UiStyle.TEXT_SECONDARY, 10.5f, 4f
        );
        btn.setMinHeight(UiStyle.dpInt(ctx, 40f));
        btn.setPadding(UiStyle.dpInt(ctx, 7f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 7f), UiStyle.dpInt(ctx, 6f));
        btn.setOnClickListener(v -> {
            if (!hasTarget) {
                if (host != null) {
                    host.onRequestJumpAddressInput(0L);
                }
                return;
            }
            if (delta == 0L) {
                centerOnTargetRow();
            } else {
                jumpTo(targetAddr + delta);
            }
        });
        LayoutParams lp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        if (withLeftMargin) {
            lp.leftMargin = UiStyle.dpInt(ctx, 3f);
        }
        parent.addView(btn, lp);
        return btn;
    }

    private TextView makeHeaderLabel(Context ctx, String text, int gravity) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(UiStyle.TEXT_MUTED);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
        tv.setGravity(gravity | Gravity.CENTER_VERTICAL);
        tv.setSingleLine(true);
        return tv;
    }

    boolean hasTarget() {
        return hasTarget;
    }

    long getTargetAddr() {
        return targetAddr;
    }

    void setBigEndian(boolean enabled) {
        if (this.bigEndian == enabled) {
            return;
        }
        this.bigEndian = enabled;
        updateInspectorBar();
    }

    boolean isBigEndian() {
        return bigEndian;
    }

    void setJumpInputState(boolean focused, String draft) {
        this.jumpInputFocused = focused;
        this.jumpInputDraft = draft != null ? draft : "";
        refreshHeaderBoxes();
    }

    void setByteEditDraft(String draft) {
        this.byteEditDraft = draft != null ? draft : "";
        refreshHeaderBoxes();
    }

    void clearByteEditState() {
        this.editingByte = false;
        this.editingByteAddr = 0L;
        this.editingOldByte = 0;
        this.byteEditDraft = "";
        refreshHeaderBoxes();
        updateInspectorBar();
        adapter.notifyDataSetChanged();
    }

    private void recomputeWindowBounds() {
        long alignMask = ~((long) (bytesPerRow - 1));
        long alignedCenter = targetAddr & alignMask;
        long start;
        if (alignedCenter >= 0L && alignedCenter < WINDOW_HALF_BYTES) {
            start = 0L;
        } else {
            start = (alignedCenter - WINDOW_HALF_BYTES) & alignMask;
        }
        this.windowStartAddr = start;
        this.totalRows = (WINDOW_HALF_BYTES * 2) / bytesPerRow;
    }

    private boolean isAddrInCurrentWindow(long addr) {
        if (!hasTarget || totalRows <= 0) {
            return false;
        }
        long windowBytes = ((long) totalRows) * bytesPerRow;
        long offset = addr - windowStartAddr;
        return offset >= 0L && offset < windowBytes;
    }

    private void snapshotChunksToPrev(boolean overwriteExisting) {
        Map<Long, ByteChunk> snapshot = chunkCache.snapshot();
        for (Map.Entry<Long, ByteChunk> entry : snapshot.entrySet()) {
            Long base = entry.getKey();
            ByteChunk chunk = entry.getValue();
            if (base == null) {
                continue;
            }
            if (!overwriteExisting && prevChunkCache.get(base) != null) {
                continue;
            }
            if (chunk != null && chunk.data != null) {
                prevChunkCache.put(base, Arrays.copyOf(chunk.data, chunk.data.length));
            } else if (overwriteExisting) {
                prevChunkCache.remove(base);
            }
        }
    }

    private void putChunkAndDiff(long chunkBase, byte[] newData) {
        ByteChunk oldChunk = chunkCache.get(chunkBase);
        if (oldChunk != null) {
            if (oldChunk.data != null) {
                prevChunkCache.put(chunkBase, Arrays.copyOf(oldChunk.data, oldChunk.data.length));
            } else {
                prevChunkCache.remove(chunkBase);
            }
        }
        byte[] prevData = prevChunkCache.get(chunkBase);
        chunkCache.put(chunkBase, new ByteChunk(newData));
        diffChunk(chunkBase, prevData, newData);
    }

    private void diffChunk(long chunkBase, byte[] prevData, byte[] newData) {
        if (newData == null || prevData == null) {
            if (!changedByteAddrs.isEmpty()) {
                for (int i = 0; i < CHUNK_SIZE; i++) {
                    changedByteAddrs.remove(chunkBase + i);
                }
            }
            return;
        }
        int cmpLen = Math.min(prevData.length, newData.length);
        for (int i = 0; i < cmpLen; i++) {
            long addr = chunkBase + i;
            if (newData[i] != prevData[i]) {
                changedByteAddrs.add(addr);
            } else if (!changedByteAddrs.isEmpty()) {
                changedByteAddrs.remove(addr);
            }
        }
        if (!changedByteAddrs.isEmpty()) {
            int maxLen = Math.max(CHUNK_SIZE, Math.max(prevData.length, newData.length));
            for (int i = cmpLen; i < maxLen; i++) {
                changedByteAddrs.remove(chunkBase + i);
            }
        }
    }

    void jumpTo(long addr) {
        boolean leavingOldWindow = !isAddrInCurrentWindow(addr);
        if (leavingOldWindow) {
            this.prevChunkCache.evictAll();
            this.changedByteAddrs.clear();
        } else {
            snapshotChunksToPrev(false);
        }
        this.hasTarget = true;
        this.targetAddr = addr;
        this.hasInspectAddr = true;
        this.inspectAddr = addr;
        recomputeWindowBounds();
        this.viewGeneration++;
        this.chunkCache.evictAll();
        this.loadingChunks.clear();
        clearByteEditState();

        emptyView.setVisibility(GONE);
        refreshHeaderBoxes();
        updateInspectorBar();
        adapter.notifyDataSetChanged();
        centerOnTargetRow();

        // Eagerly fetch the chunks spanning targetAddr +- 64 bytes so initial render is instant
        long firstChunk = alignChunk(addr - 64L);
        long lastChunk = alignChunk(addr + 64L);
        requestChunkAsync(firstChunk);
        if (lastChunk != firstChunk) {
            requestChunkAsync(lastChunk);
        }

        Log.i(Boot.TAG, "[ui] hex_jump addr=" + HexCodec.formatAddr(addr));
    }

    void refreshVisible() {
        if (!hasTarget) {
            return;
        }
        snapshotChunksToPrev(true);
        this.viewGeneration++;
        this.chunkCache.evictAll();
        this.loadingChunks.clear();
        updateInspectorBar();
        adapter.notifyDataSetChanged();
        long firstChunk = alignChunk(targetAddr - 64L);
        long lastChunk = alignChunk(targetAddr + 64L);
        requestChunkAsync(firstChunk);
        if (lastChunk != firstChunk) {
            requestChunkAsync(lastChunk);
        }
        if (host != null) {
            host.onFeedback("已刷新 Hex 视图");
        }
    }

    private void centerOnTargetRow() {
        if (!hasTarget || totalRows <= 0) {
            return;
        }
        long alignedCenter = targetAddr & ~((long) (bytesPerRow - 1));
        int targetRow = (int) ((alignedCenter - windowStartAddr) / bytesPerRow);
        if (targetRow < 0) {
            targetRow = 0;
        } else if (targetRow >= totalRows) {
            targetRow = totalRows - 1;
        }
        final int topRow = Math.max(0, targetRow - DEFAULT_ROWS_ABOVE_CENTER);
        pendingScrollRow = topRow;
        hexListView.setSelectionFromTop(topRow, 0);
        hexListView.post(() -> hexListView.setSelectionFromTop(topRow, 0));
    }

    /**
     * Submits a 1-byte hex edit using HexCodec.parseHex + Native.writeBytes.
     * @return true if accepted for async write, false if validation failed (keep keypad open)
     */
    boolean submitByteEdit(String rawHex) {
        if (!editingByte) {
            return true;
        }
        String trimmed = rawHex != null ? rawHex.trim() : "";
        byte[] parsed = HexCodec.parseHex(trimmed);
        if (parsed == null || parsed.length != 1) {
            if (host != null) {
                host.onFeedback("请输入 2 位十六进制字节 (00~FF)");
            }
            return false;
        }

        final long addr = editingByteAddr;
        final byte newByte = parsed[0];
        final long chunkBase = alignChunk(addr);
        final int gen = viewGeneration;
        final String formattedAddr = HexCodec.formatAddr(addr);
        final String formattedByte = HexCodec.hexByte(newByte);

        boolean submitted = executeIoSafe(() -> {
            int rc = 0;
            byte[] refreshedChunk = null;
            String err = null;
            try {
                rc = Native.writeBytes(addr, parsed);
                if (rc == 1) {
                    refreshedChunk = Native.readBytes(chunkBase, CHUNK_SIZE);
                }
            } catch (UnsatisfiedLinkError ule) {
                err = "写入失败：Native 库缺少 writeBytes";
            } catch (Throwable t) {
                err = "写入异常: " + t.getMessage();
            }

            final int finalRc = rc;
            final byte[] finalChunk = refreshedChunk;
            final String finalErr = err;
            mainHandler.post(() -> {
                if (finalErr != null) {
                    Log.w(Boot.TAG, "[ui] hex_write_err addr=" + formattedAddr + " err=" + finalErr);
                    if (host != null) {
                        host.onFeedback(finalErr);
                    }
                    return;
                }
                if (finalRc == 1) {
                    if (gen == viewGeneration) {
                        putChunkAndDiff(chunkBase, finalChunk);
                    }
                    clearByteEditState();
                    Log.i(Boot.TAG, "[ui] hex_write addr=" + formattedAddr + " val=" + formattedByte + " rc=1");
                    if (host != null) {
                        host.onByteWritten(addr, newByte);
                        host.onFeedback("已写入 " + formattedAddr + " = " + formattedByte);
                    }
                } else {
                    Log.w(Boot.TAG, "[ui] hex_write_rejected addr=" + formattedAddr + " val=" + formattedByte);
                    if (host != null) {
                        host.onFeedback("写入失败（地址不可写或被拒）");
                    }
                }
            });
        });
        if (!submitted) {
            if (host != null) {
                host.onFeedback("写入任务提交失败，请重试");
            }
            return false;
        }
        return true;
    }

    private void beginByteEdit(long byteAddr, int currentByteVal) {
        this.hasInspectAddr = true;
        this.inspectAddr = byteAddr;
        this.editingByte = true;
        this.editingByteAddr = byteAddr;
        this.editingOldByte = currentByteVal & 0xFF;
        this.byteEditDraft = "";
        refreshHeaderBoxes();
        updateInspectorBar();
        adapter.notifyDataSetChanged();
        if (host != null) {
            host.onRequestByteEdit(byteAddr, this.editingOldByte);
        }
    }

    private void requestChunkAsync(final long chunkBase) {
        if (chunkCache.get(chunkBase) != null || loadingChunks.contains(chunkBase)) {
            return;
        }
        loadingChunks.add(chunkBase);
        final int gen = viewGeneration;

        boolean submitted = executeIoSafe(() -> {
            byte[] data = null;
            try {
                data = Native.readBytes(chunkBase, CHUNK_SIZE);
            } catch (UnsatisfiedLinkError ule) {
                Log.w(Boot.TAG, "[ui] hex readBytes unavailable: " + ule.getMessage());
            } catch (Throwable t) {
                Log.w(Boot.TAG, "[ui] hex readBytes failed at " + HexCodec.formatAddr(chunkBase) + ": " + t.getMessage());
            } finally {
                final byte[] finalData = data;
                mainHandler.post(() -> {
                    loadingChunks.remove(chunkBase);
                    if (gen != viewGeneration) {
                        return;
                    }
                    putChunkAndDiff(chunkBase, finalData);
                    updateInspectorBar();
                    adapter.notifyDataSetChanged();
                });
            }
        });
        if (!submitted) {
            loadingChunks.remove(chunkBase);
        }
    }

    private void refreshHeaderBoxes() {
        if (jumpBoxBgIsFocused != jumpInputFocused) {
            jumpBoxBgIsFocused = jumpInputFocused;
            jumpAddrBox.setBackground(jumpInputFocused ? jumpBoxBgFocused : jumpBoxBgNormal);
        }
        if (jumpInputFocused) {
            jumpAddrBox.setText("0x" + jumpInputDraft + "▎");
            jumpAddrBox.setTextColor(UiStyle.HEX_AMBER);
        } else if (hasTarget) {
            jumpAddrBox.setText(HexCodec.formatAddr(targetAddr));
            jumpAddrBox.setTextColor(UiStyle.ACCENT);
        } else {
            jumpAddrBox.setText("点击输入跳转地址 (0x...)");
            jumpAddrBox.setTextColor(UiStyle.TEXT_MUTED);
        }

        if (hasTarget) {
            targetSummaryView.setText("±64B · " + bytesPerRow + "B/行 · +" + (targetAddr & (bytesPerRow - 1)));
        } else {
            targetSummaryView.setText("±64B · " + bytesPerRow + "B/行");
        }

        if (editingByte) {
            editBannerRow.setVisibility(VISIBLE);
            editBannerText.setText(
                    "改字节 " + HexCodec.formatAddr(editingByteAddr)
                            + " (原 " + HexCodec.hexByte(editingOldByte) + ") -> "
                            + (byteEditDraft.isEmpty() ? "??" : byteEditDraft) + "▎"
            );
        } else {
            editBannerRow.setVisibility(GONE);
        }
    }

    private int readCachedBytes(long addr, byte[] out, int maxLen) {
        int count = 0;
        for (int i = 0; i < maxLen; i++) {
            long curAddr = addr + i;
            if (i > 0 && curAddr == 0L) {
                break;
            }
            long base = alignChunk(curAddr);
            int off = (int) (curAddr - base);
            ByteChunk chunk = chunkCache.get(base);
            if (chunk == null || chunk.data == null || off < 0 || off >= chunk.data.length) {
                break;
            }
            out[i] = chunk.data[off];
            count++;
        }
        return count;
    }

    private void updateInspectorBar() {
        if (inspectorLine1 == null || inspectorLine2 == null || inspectorBox == null) {
            return;
        }
        Context ctx = getContext();
        int padH = UiStyle.dpInt(ctx, 6f);
        int padV = UiStyle.dpInt(ctx, landscapeCompact ? 2f : 3f);
        inspectorBox.setPadding(padH, padV, padH, padV);
        float textSp = landscapeCompact ? 9.3f : 9.8f;
        inspectorLine1.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp);
        inspectorLine2.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp);

        if (!hasTarget || !hasInspectAddr) {
            inspectorLine1.setText((bigEndian ? "解码栏 [BE]" : "解码栏")
                    + " | 跳转或点击任意字节实时解码 u8 / i16 / u16 / i32 / f32");
            inspectorLine1.setTextColor(UiStyle.TEXT_MUTED);
            inspectorLine2.setVisibility(GONE);
            return;
        }

        byte[] buf = new byte[4];
        int n = readCachedBytes(inspectAddr, buf, 4);

        String u8Str = "—";
        String i16Str = "—";
        String u16Str = "—";
        String i32Str = "—";
        String f32Str = "—";

        if (n >= 1) {
            int u8 = buf[0] & 0xFF;
            u8Str = Integer.toString(u8);
        }
        if (n >= 2) {
            int u16 = bigEndian
                    ? (((buf[0] & 0xFF) << 8) | (buf[1] & 0xFF))
                    : ((buf[0] & 0xFF) | ((buf[1] & 0xFF) << 8));
            short i16 = (short) u16;
            i16Str = Short.toString(i16);
            u16Str = Integer.toString(u16);
        }
        if (n >= 4) {
            int i32 = bigEndian
                    ? (((buf[0] & 0xFF) << 24)
                            | ((buf[1] & 0xFF) << 16)
                            | ((buf[2] & 0xFF) << 8)
                            | (buf[3] & 0xFF))
                    : ((buf[0] & 0xFF)
                            | ((buf[1] & 0xFF) << 8)
                            | ((buf[2] & 0xFF) << 16)
                            | ((buf[3] & 0xFF) << 24));
            i32Str = Integer.toString(i32);
            f32Str = formatCompactFloat(Float.intBitsToFloat(i32));
        }

        String addrText = HexCodec.formatAddr(inspectAddr) + (bigEndian ? " [BE]" : "");
        int addrColor = editingByte ? UiStyle.HEX_AMBER : UiStyle.ACCENT;

        if (landscapeCompact) {
            inspectorLine1.setText(
                    addrText
                            + " | u8:" + u8Str
                            + "  i16:" + i16Str
                            + "  u16:" + u16Str
                            + "  i32:" + i32Str
                            + "  f32:" + f32Str
            );
            inspectorLine1.setTextColor(n > 0 ? UiStyle.TEXT_PRIMARY : UiStyle.TEXT_MUTED);
            inspectorLine2.setVisibility(GONE);
        } else {
            inspectorLine1.setText(addrText + " | u8:" + u8Str + "  i16:" + i16Str + "  u16:" + u16Str);
            inspectorLine1.setTextColor(addrColor);
            inspectorLine2.setText("i32:" + i32Str + "  f32:" + f32Str);
            inspectorLine2.setTextColor(n >= 4 ? UiStyle.TEXT_PRIMARY : UiStyle.TEXT_MUTED);
            inspectorLine2.setVisibility(VISIBLE);
        }
    }

    private static String formatCompactFloat(float f) {
        if (Float.isNaN(f)) {
            return "NaN";
        }
        if (Float.isInfinite(f)) {
            return f > 0f ? "+Inf" : "-Inf";
        }
        if (f == 0f) {
            return "0";
        }
        float abs = Math.abs(f);
        if (abs >= 1e6f || abs < 1e-3f) {
            return String.format(Locale.US, "%.3e", f);
        }
        String s = String.format(Locale.US, "%.4f", f);
        if (s.indexOf('.') >= 0) {
            int end = s.length();
            while (end > 0 && s.charAt(end - 1) == '0') {
                end--;
            }
            if (end > 0 && s.charAt(end - 1) == '.') {
                end--;
            }
            s = s.substring(0, end);
        }
        return s;
    }

    private static long alignChunk(long addr) {
        return addr & ~((long) (CHUNK_SIZE - 1));
    }

    private final class HexRowAdapter extends BaseAdapter {

        private static final int CELL_STATE_NONE = 0;
        private static final int CELL_STATE_TARGET = 1;
        private static final int CELL_STATE_EDITING = 2;
        private static final int CELL_STATE_CHANGED = 3;
        private static final int CELL_STATE_TARGET_CHANGED = 4;

        private final class RowHolder {
            final LinearLayout row;
            final TextView addrTv;
            final LinearLayout bytesBox;
            final TextView[] byteTvs = new TextView[MAX_BYTES_PER_ROW];
            final Drawable[] targetBgs = new Drawable[MAX_BYTES_PER_ROW];
            final Drawable[] editingBgs = new Drawable[MAX_BYTES_PER_ROW];
            final Drawable[] changedBgs = new Drawable[MAX_BYTES_PER_ROW];
            final Drawable[] targetChangedBgs = new Drawable[MAX_BYTES_PER_ROW];
            final int[] cellBgState = new int[MAX_BYTES_PER_ROW];
            final long[] boundByteAddrs = new long[MAX_BYTES_PER_ROW];
            final int[] boundByteVals = new int[MAX_BYTES_PER_ROW];
            final boolean[] boundReadable = new boolean[MAX_BYTES_PER_ROW];
            final TextView asciiTv;
            int boundCols = -1;

            RowHolder(Context ctx, LinearLayout row, TextView addrTv, LinearLayout bytesBox, TextView[] byteTvs, TextView asciiTv) {
                this.row = row;
                this.addrTv = addrTv;
                this.bytesBox = bytesBox;
                System.arraycopy(byteTvs, 0, this.byteTvs, 0, MAX_BYTES_PER_ROW);
                this.asciiTv = asciiTv;
                for (int i = 0; i < MAX_BYTES_PER_ROW; i++) {
                    final int idx = i;
                    targetBgs[i] = UiStyle.roundedRect(ctx, UiStyle.ACCENT_BG, UiStyle.ACCENT, 1.1f, 3f);
                    editingBgs[i] = UiStyle.roundedRect(ctx, UiStyle.HEX_AMBER_BG, UiStyle.HEX_AMBER, 1.2f, 3f);
                    changedBgs[i] = UiStyle.roundedRect(ctx, DIFF_BG_COLOR, DIFF_STROKE_COLOR, 1.0f, 3f);
                    targetChangedBgs[i] = UiStyle.roundedRect(ctx, DIFF_BG_COLOR, UiStyle.ACCENT, 1.2f, 3f);
                    cellBgState[i] = CELL_STATE_NONE;
                    this.byteTvs[i].setOnClickListener(v -> {
                        if (boundReadable[idx]) {
                            beginByteEdit(boundByteAddrs[idx], boundByteVals[idx]);
                        }
                    });
                }
            }

            void applyColumnCount(int cols) {
                if (boundCols == cols) {
                    return;
                }
                boundCols = cols;
                boolean isNarrow = (cols == NARROW_BYTES_PER_ROW);
                setLinearWeight(addrTv, isNarrow ? 1.35f : 1.85f);
                setLinearWeight(bytesBox, isNarrow ? 2.35f : 2.75f);
                setLinearWeight(asciiTv, isNarrow ? 0.80f : 0.95f);
                for (int i = 0; i < MAX_BYTES_PER_ROW; i++) {
                    byteTvs[i].setVisibility(i < cols ? VISIBLE : GONE);
                }
            }

            void setCellBgState(int i, int state) {
                if (cellBgState[i] == state) {
                    return;
                }
                cellBgState[i] = state;
                if (state == CELL_STATE_EDITING) {
                    byteTvs[i].setBackground(editingBgs[i]);
                } else if (state == CELL_STATE_TARGET_CHANGED) {
                    byteTvs[i].setBackground(targetChangedBgs[i]);
                } else if (state == CELL_STATE_CHANGED) {
                    byteTvs[i].setBackground(changedBgs[i]);
                } else if (state == CELL_STATE_TARGET) {
                    byteTvs[i].setBackground(targetBgs[i]);
                } else {
                    byteTvs[i].setBackground(null);
                }
            }
        }

        @Override
        public int getCount() {
            return hasTarget ? totalRows : 0;
        }

        @Override
        public Object getItem(int position) {
            return position;
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Context ctx = getContext();
            RowHolder holder;
            if (convertView == null) {
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                int hPad = UiStyle.dpInt(ctx, 3f);
                int vPad = UiStyle.dpInt(ctx, 2f);
                row.setPadding(hPad, vPad, hPad, vPad);

                TextView addrTv = new TextView(ctx);
                addrTv.setTypeface(Typeface.MONOSPACE);
                addrTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.8f);
                addrTv.setSingleLine(true);
                addrTv.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
                row.addView(addrTv, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.85f));

                LinearLayout bytesBox = new LinearLayout(ctx);
                bytesBox.setOrientation(HORIZONTAL);
                bytesBox.setGravity(Gravity.CENTER_VERTICAL);
                TextView[] byteTvs = new TextView[MAX_BYTES_PER_ROW];
                int cellMinH = UiStyle.dpInt(ctx, 40f);
                int cellGap = UiStyle.dpInt(ctx, 1.5f);
                for (int i = 0; i < MAX_BYTES_PER_ROW; i++) {
                    TextView cell = new TextView(ctx);
                    cell.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
                    cell.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
                    cell.setGravity(Gravity.CENTER);
                    cell.setSingleLine(true);
                    cell.setMinHeight(cellMinH);
                    cell.setClickable(true);
                    cell.setFocusable(false);
                    LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
                    if (i > 0) {
                        bLp.leftMargin = cellGap;
                    }
                    bytesBox.addView(cell, bLp);
                    byteTvs[i] = cell;
                }
                LinearLayout.LayoutParams bytesBoxLp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 2.75f);
                bytesBoxLp.leftMargin = UiStyle.dpInt(ctx, 3f);
                bytesBoxLp.rightMargin = UiStyle.dpInt(ctx, 3f);
                row.addView(bytesBox, bytesBoxLp);

                TextView asciiTv = new TextView(ctx);
                asciiTv.setTypeface(Typeface.MONOSPACE);
                asciiTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
                asciiTv.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
                asciiTv.setSingleLine(true);
                row.addView(asciiTv, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.95f));

                holder = new RowHolder(ctx, row, addrTv, bytesBox, byteTvs, asciiTv);
                row.setTag(holder);
                convertView = row;
            } else {
                holder = (RowHolder) convertView.getTag();
            }

            final int cols = bytesPerRow;
            holder.applyColumnCount(cols);
            int targetCellH = UiStyle.dpInt(ctx, landscapeCompact ? 34f : 40f);
            if (holder.byteTvs[0].getMinHeight() != targetCellH) {
                for (int i = 0; i < MAX_BYTES_PER_ROW; i++) {
                    holder.byteTvs[i].setMinHeight(targetCellH);
                }
            }

            long rowAddr = windowStartAddr + ((long) position) * cols;
            boolean isTargetRow = hasTarget && ((targetAddr & ~((long) (cols - 1))) == rowAddr);

            holder.row.setBackgroundColor(isTargetRow ? 0xFF172638 : 0x00000000);
            holder.addrTv.setText(formatRowAddr(rowAddr));
            holder.addrTv.setTextColor(isTargetRow ? UiStyle.ACCENT : UiStyle.TEXT_SECONDARY);

            long chunkBase = alignChunk(rowAddr);
            int offsetInChunk = (int) (rowAddr - chunkBase);
            ByteChunk chunk = chunkCache.get(chunkBase);

            if (chunk == null) {
                for (int i = 0; i < cols; i++) {
                    TextView cell = holder.byteTvs[i];
                    cell.setText("··");
                    cell.setTextColor(UiStyle.TEXT_MUTED);
                    holder.setCellBgState(i, CELL_STATE_NONE);
                    holder.boundReadable[i] = false;
                }
                holder.asciiTv.setText(cols == NARROW_BYTES_PER_ROW ? "····" : "········");
                holder.asciiTv.setTextColor(UiStyle.TEXT_MUTED);
                requestChunkAsync(chunkBase);
            } else if (chunk.data == null || offsetInChunk < 0 || offsetInChunk + cols > chunk.data.length) {
                // Unmapped / unreadable region: render "—" safely without crashing
                for (int i = 0; i < cols; i++) {
                    TextView cell = holder.byteTvs[i];
                    cell.setText("—");
                    cell.setTextColor(UiStyle.TEXT_DISABLED);
                    holder.setCellBgState(i, CELL_STATE_NONE);
                    holder.boundReadable[i] = false;
                }
                holder.asciiTv.setText("—");
                holder.asciiTv.setTextColor(UiStyle.TEXT_DISABLED);
            } else {
                byte[] data = chunk.data;
                for (int i = 0; i < cols; i++) {
                    final long byteAddr = rowAddr + i;
                    final int bVal = data[offsetInChunk + i] & 0xFF;
                    TextView cell = holder.byteTvs[i];
                    cell.setText(HexCodec.hexByte(bVal));

                    boolean isEditingCell = editingByte && byteAddr == editingByteAddr;
                    boolean isTargetCell = hasTarget && byteAddr == targetAddr;
                    boolean isChangedCell = !changedByteAddrs.isEmpty() && changedByteAddrs.contains(byteAddr);

                    if (isEditingCell) {
                        cell.setTextColor(UiStyle.HEX_AMBER);
                        holder.setCellBgState(i, CELL_STATE_EDITING);
                    } else if (isChangedCell) {
                        cell.setTextColor(DIFF_TEXT_COLOR);
                        holder.setCellBgState(i, isTargetCell ? CELL_STATE_TARGET_CHANGED : CELL_STATE_CHANGED);
                    } else if (isTargetCell) {
                        cell.setTextColor(UiStyle.TEXT_PRIMARY);
                        holder.setCellBgState(i, CELL_STATE_TARGET);
                    } else {
                        cell.setTextColor(bVal == 0 ? UiStyle.TEXT_MUTED : UiStyle.TEXT_PRIMARY);
                        holder.setCellBgState(i, CELL_STATE_NONE);
                    }

                    holder.boundByteAddrs[i] = byteAddr;
                    holder.boundByteVals[i] = bVal;
                    holder.boundReadable[i] = true;
                }

                holder.asciiTv.setText(HexCodec.ascii(data, offsetInChunk, cols));
                holder.asciiTv.setTextColor(isTargetRow ? UiStyle.TEXT_PRIMARY : UiStyle.TEXT_SECONDARY);
            }

            return convertView;
        }
    }
}
