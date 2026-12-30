package com.ce2apk.ui;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.ce2apk.Boot;
import com.ce2apk.core.HexCodec;
import com.ce2apk.core.Native;
import com.ce2apk.core.StructLayout;
import com.ce2apk.core.ValueFormat;

import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.ExecutorService;

/**
 * Pure-code Structure View (M8):
 * - Reads stride * count bytes via Native.readBytes on a background ioExecutor
 * - Detects varying field offsets via StructLayout.guessFieldOffsets
 * - Formats per-record fields via StructLayout.describeRecord
 * - Renders a scrollable, pageable table (rows = records, cols = field offsets) + line mode toggle
 * - Zero XML resources, zero AndroidX, zero system IME (driven by shared embedded Keypad)
 */
final class StructView extends LinearLayout {

    static final int DEFAULT_STRIDE = 16;
    static final int DEFAULT_COUNT = 8;
    static final int MIN_STRIDE = 1;
    static final int MAX_STRIDE = 1024;
    static final int MIN_COUNT = 1;
    static final int MAX_COUNT = 64;
    private static final int MAX_BLOCK_BYTES = 65536;
    private static final int MAX_TABLE_COLS = 16;
    private static final int MAX_CONST_FALLBACK_COLS = 8;

    private static final int[] FIELD_TYPES = {
            Native.T_I8, Native.T_I16, Native.T_I32,
            Native.T_I64, Native.T_F32, Native.T_F64
    };

    enum FocusField {
        NONE,
        ADDR,
        STRIDE,
        COUNT
    }

    interface Host {
        void onBackToHex(long currentBaseAddr);
        void onRequestBaseAddrInput(long currentBaseAddr);
        void onRequestStrideInput(int currentStride);
        void onRequestCountInput(int currentCount);
        void onJumpRecordToHex(long recordAddr);
        void onFeedback(String message);
    }

    private volatile ExecutorService ioExecutor;
    private final Handler mainHandler;
    private final Host host;

    private final Drawable addrBgNormal;
    private final Drawable addrBgFocused;
    private final Drawable strideBgNormal;
    private final Drawable strideBgFocused;
    private final Drawable countBgNormal;
    private final Drawable countBgFocused;

    private final LinearLayout topBar;
    private final LinearLayout cfgBar;
    private final TextView backBtn;
    private final TextView addrBox;
    private final TextView readBtn;
    private final TextView strideBox;
    private final TextView countBox;
    private final TextView typeBtn;
    private final TextView modeToggleBtn;
    private final TextView summaryView;
    private final TextView prevPageBtn;
    private final TextView nextPageBtn;
    private final ScrollView resultScroll;
    private final HorizontalScrollView tableHScroll;
    private final LinearLayout tableContainer;
    private final LinearLayout linesContainer;
    private final TextView emptyView;

    private boolean landscapeCompact = false;
    private boolean singleRowToolbar = false;

    private boolean hasBaseAddr = false;
    private long baseAddr = 0L;
    private int stride = DEFAULT_STRIDE;
    private boolean strideInferred = false;
    private int count = DEFAULT_COUNT;
    private int fieldType = Native.T_I32;
    private boolean hexMode = false;
    private boolean tableMode = true;
    private boolean loading = false;
    private int viewGeneration = 0;

    private FocusField focusField = FocusField.NONE;
    private String inputDraft = "";

    // Last read & analyzed block
    private byte[] lastBlock = null;
    private long lastBaseAddr = 0L;
    private int lastStride = 0;
    private int lastCount = 0;
    private int[] detectedOffsets = new int[0];
    private String[] recordDescs = new String[0];
    private String lastError = null;

    StructView(Context ctx, ExecutorService ioExecutor, Handler mainHandler, Host host) {
        super(ctx);
        this.ioExecutor = ioExecutor;
        this.mainHandler = mainHandler;
        this.host = host;

        setOrientation(VERTICAL);
        setFocusable(false);

        int gap4 = UiStyle.dpInt(ctx, 4f);
        int minH40 = UiStyle.dpInt(ctx, 40f);

        addrBgNormal = UiStyle.roundedRect(ctx, UiStyle.BG_INPUT, UiStyle.BORDER_SUBTLE, 1f, 6f);
        addrBgFocused = UiStyle.roundedRect(ctx, UiStyle.BG_INPUT, UiStyle.HEX_AMBER, 1.4f, 6f);
        strideBgNormal = UiStyle.roundedRect(ctx, UiStyle.BG_INPUT, UiStyle.BORDER_SUBTLE, 1f, 6f);
        strideBgFocused = UiStyle.roundedRect(ctx, UiStyle.BG_INPUT, UiStyle.ACCENT, 1.4f, 6f);
        countBgNormal = UiStyle.roundedRect(ctx, UiStyle.BG_INPUT, UiStyle.BORDER_SUBTLE, 1f, 6f);
        countBgFocused = UiStyle.roundedRect(ctx, UiStyle.BG_INPUT, UiStyle.ACCENT, 1.4f, 6f);

        // Row 1: [← Hex] [Start Address Box] [读取]
        topBar = new LinearLayout(ctx);
        topBar.setOrientation(HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams topLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        topLp.bottomMargin = gap4;
        addView(topBar, topLp);

        backBtn = UiStyle.makeButton(
                ctx, "← Hex", UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED,
                UiStyle.BORDER_SUBTLE, UiStyle.TEXT_PRIMARY, 11f, 5f
        );
        backBtn.setMinHeight(minH40);
        backBtn.setPadding(UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 6f));
        backBtn.setOnClickListener(v -> {
            if (host != null) {
                host.onBackToHex(hasBaseAddr ? baseAddr : 0L);
            }
        });
        topBar.addView(backBtn, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        addrBox = new TextView(ctx);
        addrBox.setBackground(addrBgNormal);
        addrBox.setTextColor(UiStyle.TEXT_MUTED);
        addrBox.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        addrBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        addrBox.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        addrBox.setSingleLine(true);
        addrBox.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        addrBox.setClickable(true);
        addrBox.setFocusable(false);
        addrBox.setMinHeight(minH40);
        addrBox.setPadding(UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 6f));
        addrBox.setOnClickListener(v -> {
            if (host != null) {
                host.onRequestBaseAddrInput(baseAddr);
            }
        });
        LayoutParams addrLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        addrLp.leftMargin = gap4;
        topBar.addView(addrBox, addrLp);

        readBtn = UiStyle.makeButton(
                ctx, "读取", UiStyle.ACCENT_BG, UiStyle.ACCENT_BG_PRESSED,
                UiStyle.ACCENT, UiStyle.TEXT_PRIMARY, 11.5f, 5f
        );
        readBtn.setTypeface(null, Typeface.BOLD);
        readBtn.setMinHeight(minH40);
        readBtn.setPadding(UiStyle.dpInt(ctx, 10f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 10f), UiStyle.dpInt(ctx, 6f));
        readBtn.setOnClickListener(v -> {
            if (!hasBaseAddr) {
                if (host != null) {
                    host.onRequestBaseAddrInput(0L);
                }
                return;
            }
            readAndAnalyze();
        });
        LayoutParams readLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        readLp.leftMargin = gap4;
        topBar.addView(readBtn, readLp);

        // Row 2: [步长] [条数] [类型] [表格/明细]
        cfgBar = new LinearLayout(ctx);
        cfgBar.setOrientation(HORIZONTAL);
        cfgBar.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams cfgLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        cfgLp.bottomMargin = gap4;
        addView(cfgBar, cfgLp);

        strideBox = makeInputChip(ctx, minH40, strideBgNormal);
        strideBox.setOnClickListener(v -> {
            if (host != null) {
                host.onRequestStrideInput(stride);
            }
        });
        cfgBar.addView(strideBox, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.15f));

        countBox = makeInputChip(ctx, minH40, countBgNormal);
        countBox.setOnClickListener(v -> {
            if (host != null) {
                host.onRequestCountInput(count);
            }
        });
        LayoutParams cntLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.9f);
        cntLp.leftMargin = gap4;
        cfgBar.addView(countBox, cntLp);

        typeBtn = UiStyle.makeButton(
                ctx, "i32", UiStyle.STEP_HINT_BG, UiStyle.ACCENT_BG_PRESSED,
                UiStyle.STEP_HINT_CYAN, UiStyle.STEP_HINT_CYAN, 11.5f, 5f
        );
        typeBtn.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        typeBtn.setMinHeight(minH40);
        typeBtn.setPadding(UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 6f));
        typeBtn.setOnClickListener(v -> cycleFieldType());
        LayoutParams typeLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.72f);
        typeLp.leftMargin = gap4;
        cfgBar.addView(typeBtn, typeLp);

        modeToggleBtn = UiStyle.makeButton(
                ctx, "表格", UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED,
                UiStyle.BORDER_SUBTLE, UiStyle.TEXT_SECONDARY, 11f, 5f
        );
        modeToggleBtn.setMinHeight(minH40);
        modeToggleBtn.setPadding(UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 6f));
        modeToggleBtn.setOnClickListener(v -> {
            tableMode = !tableMode;
            modeToggleBtn.setText(tableMode ? "表格" : "明细");
            renderResults();
        });
        LayoutParams mLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.68f);
        mLp.leftMargin = gap4;
        cfgBar.addView(modeToggleBtn, mLp);

        // Row 3: Summary + Pagination (◀上页 / 下页▶)
        LinearLayout navBar = new LinearLayout(ctx);
        navBar.setOrientation(HORIZONTAL);
        navBar.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams navLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        navLp.bottomMargin = gap4;
        addView(navBar, navLp);

        summaryView = new TextView(ctx);
        summaryView.setText("结构体视图 · 输入起始地址后点「读取」");
        summaryView.setTextColor(UiStyle.STEP_HINT_CYAN);
        summaryView.setTypeface(Typeface.MONOSPACE);
        summaryView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        summaryView.setMaxLines(2);
        summaryView.setEllipsize(TextUtils.TruncateAt.END);
        navBar.addView(summaryView, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        prevPageBtn = UiStyle.makeButton(
                ctx, "◀上页", UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED,
                UiStyle.BORDER_SUBTLE, UiStyle.TEXT_SECONDARY, 10.5f, 4f
        );
        prevPageBtn.setMinHeight(minH40);
        prevPageBtn.setPadding(UiStyle.dpInt(ctx, 7f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 7f), UiStyle.dpInt(ctx, 6f));
        prevPageBtn.setOnClickListener(v -> shiftPage(-1));
        LayoutParams pLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        pLp.leftMargin = gap4;
        navBar.addView(prevPageBtn, pLp);

        nextPageBtn = UiStyle.makeButton(
                ctx, "下页▶", UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED,
                UiStyle.BORDER_SUBTLE, UiStyle.TEXT_SECONDARY, 10.5f, 4f
        );
        nextPageBtn.setMinHeight(minH40);
        nextPageBtn.setPadding(UiStyle.dpInt(ctx, 7f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 7f), UiStyle.dpInt(ctx, 6f));
        nextPageBtn.setOnClickListener(v -> shiftPage(1));
        LayoutParams nLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        nLp.leftMargin = gap4;
        navBar.addView(nextPageBtn, nLp);

        // Row 4: Scrollable result host
        FrameLayout resultHost = new FrameLayout(ctx);
        resultHost.setBackground(UiStyle.roundedRect(ctx, UiStyle.BG_INPUT, UiStyle.BORDER_SUBTLE, 1f, 6f));
        int rPad = UiStyle.dpInt(ctx, 4f);
        resultHost.setPadding(rPad, rPad, rPad, rPad);

        resultScroll = new ScrollView(ctx);
        resultScroll.setFocusable(false);
        resultScroll.setFillViewport(false);

        FrameLayout modeContent = new FrameLayout(ctx);
        resultScroll.addView(modeContent, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        tableHScroll = new HorizontalScrollView(ctx);
        tableHScroll.setFocusable(false);
        tableHScroll.setFillViewport(true);
        tableContainer = new LinearLayout(ctx);
        tableContainer.setOrientation(VERTICAL);
        tableHScroll.addView(tableContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        modeContent.addView(tableHScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        linesContainer = new LinearLayout(ctx);
        linesContainer.setOrientation(VERTICAL);
        linesContainer.setVisibility(GONE);
        modeContent.addView(linesContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        resultHost.addView(resultScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

        emptyView = new TextView(ctx);
        emptyView.setText("设定起始地址、步长与条数后点击「读取」，将自动分析结构体字段偏移并展示各条记录");
        emptyView.setTextColor(UiStyle.TEXT_MUTED);
        emptyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setPadding(UiStyle.dpInt(ctx, 14f), UiStyle.dpInt(ctx, 18f),
                UiStyle.dpInt(ctx, 14f), UiStyle.dpInt(ctx, 18f));
        resultHost.addView(emptyView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

        addView(resultHost, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));
        refreshHeaderBoxes();
    }

    private TextView makeInputChip(Context ctx, int minH, Drawable bg) {
        TextView tv = new TextView(ctx);
        tv.setBackground(bg);
        tv.setTextColor(UiStyle.TEXT_PRIMARY);
        tv.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setClickable(true);
        tv.setFocusable(false);
        tv.setMinHeight(minH);
        tv.setPadding(UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 6f));
        return tv;
    }

    void setLandscapeCompact(boolean compact) {
        if (this.landscapeCompact == compact) {
            return;
        }
        this.landscapeCompact = compact;
        applyDensity();
        boolean wantSingle = compact && (getWidth() <= 0 || getWidth() >= UiStyle.dpInt(getContext(), 540f));
        applyToolbarLayout(wantSingle);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0) {
            boolean wantSingle = landscapeCompact && w >= UiStyle.dpInt(getContext(), 540f);
            if (wantSingle != singleRowToolbar) {
                post(() -> applyToolbarLayout(wantSingle));
            }
        }
    }

    private void applyDensity() {
        Context ctx = getContext();
        int btnH = UiStyle.dpInt(ctx, landscapeCompact ? 34f : 40f);
        int pageH = UiStyle.dpInt(ctx, landscapeCompact ? 30f : 40f);
        int vPad = UiStyle.dpInt(ctx, landscapeCompact ? 3f : 6f);
        int hPad = UiStyle.dpInt(ctx, landscapeCompact ? 7f : 8f);

        backBtn.setMinHeight(btnH);
        backBtn.setPadding(hPad, vPad, hPad, vPad);
        addrBox.setMinHeight(btnH);
        addrBox.setPadding(hPad, vPad, hPad, vPad);
        readBtn.setMinHeight(btnH);
        readBtn.setPadding(UiStyle.dpInt(ctx, landscapeCompact ? 8f : 10f), vPad,
                UiStyle.dpInt(ctx, landscapeCompact ? 8f : 10f), vPad);
        strideBox.setMinHeight(btnH);
        strideBox.setPadding(UiStyle.dpInt(ctx, 6f), vPad, UiStyle.dpInt(ctx, 6f), vPad);
        countBox.setMinHeight(btnH);
        countBox.setPadding(UiStyle.dpInt(ctx, 6f), vPad, UiStyle.dpInt(ctx, 6f), vPad);
        typeBtn.setMinHeight(btnH);
        typeBtn.setPadding(hPad, vPad, hPad, vPad);
        modeToggleBtn.setMinHeight(btnH);
        modeToggleBtn.setPadding(hPad, vPad, hPad, vPad);
        prevPageBtn.setMinHeight(pageH);
        prevPageBtn.setPadding(UiStyle.dpInt(ctx, 6f), vPad, UiStyle.dpInt(ctx, 6f), vPad);
        nextPageBtn.setMinHeight(pageH);
        nextPageBtn.setPadding(UiStyle.dpInt(ctx, 6f), vPad, UiStyle.dpInt(ctx, 6f), vPad);
    }

    private void applyToolbarLayout(boolean singleRow) {
        if (this.singleRowToolbar == singleRow) {
            return;
        }
        this.singleRowToolbar = singleRow;
        Context ctx = getContext();
        int gap4 = UiStyle.dpInt(ctx, 4f);

        View[] cfgItems = new View[]{strideBox, countBox, typeBtn, modeToggleBtn};
        for (View v : cfgItems) {
            if (v.getParent() instanceof ViewGroup) {
                ((ViewGroup) v.getParent()).removeView(v);
            }
        }
        if (readBtn.getParent() instanceof ViewGroup) {
            ((ViewGroup) readBtn.getParent()).removeView(readBtn);
        }

        if (singleRow) {
            cfgBar.setVisibility(GONE);
            LayoutParams sLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            sLp.leftMargin = gap4;
            topBar.addView(strideBox, sLp);

            LayoutParams cLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            cLp.leftMargin = gap4;
            topBar.addView(countBox, cLp);

            LayoutParams tLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            tLp.leftMargin = gap4;
            topBar.addView(typeBtn, tLp);

            LayoutParams mLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            mLp.leftMargin = gap4;
            topBar.addView(modeToggleBtn, mLp);

            LayoutParams rLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            rLp.leftMargin = gap4;
            topBar.addView(readBtn, rLp);
        } else {
            cfgBar.setVisibility(VISIBLE);
            LayoutParams rLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            rLp.leftMargin = gap4;
            topBar.addView(readBtn, rLp);

            cfgBar.addView(strideBox, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.15f));
            LayoutParams cntLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.9f);
            cntLp.leftMargin = gap4;
            cfgBar.addView(countBox, cntLp);
            LayoutParams typeLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.72f);
            typeLp.leftMargin = gap4;
            cfgBar.addView(typeBtn, typeLp);
            LayoutParams mLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.68f);
            mLp.leftMargin = gap4;
            cfgBar.addView(modeToggleBtn, mLp);
        }
    }

    void setIoExecutor(ExecutorService executor) {
        if (executor != null) {
            this.ioExecutor = executor;
        }
    }

    void setHexMode(boolean hexMode) {
        if (this.hexMode != hexMode) {
            this.hexMode = hexMode;
            if (lastBlock != null) {
                renderResults();
            }
        }
    }

    long getBaseAddr() {
        return baseAddr;
    }

    boolean hasBaseAddr() {
        return hasBaseAddr;
    }

    int getStride() {
        return stride;
    }

    int getCount() {
        return count;
    }

    int getFieldType() {
        return fieldType;
    }

    void openWith(long addr, boolean hasAddr, int initialStride, boolean inferred, int initialType) {
        this.hasBaseAddr = hasAddr;
        this.baseAddr = hasAddr ? addr : 0L;
        if (initialStride >= MIN_STRIDE && initialStride <= MAX_STRIDE) {
            this.stride = initialStride;
            this.strideInferred = inferred;
        } else {
            this.stride = DEFAULT_STRIDE;
            this.strideInferred = false;
        }
        if (isValidFieldType(initialType)) {
            this.fieldType = initialType;
        }
        this.focusField = FocusField.NONE;
        this.inputDraft = "";
        refreshHeaderBoxes();
        if (this.hasBaseAddr) {
            readAndAnalyze();
        } else {
            lastBlock = null;
            lastError = null;
            renderResults();
        }
    }

    void setFocusState(FocusField field, String draft) {
        this.focusField = field != null ? field : FocusField.NONE;
        this.inputDraft = draft != null ? draft : "";
        refreshHeaderBoxes();
    }

    void setBaseAddr(long addr, boolean autoRead) {
        this.hasBaseAddr = true;
        this.baseAddr = addr;
        this.focusField = FocusField.NONE;
        this.inputDraft = "";
        refreshHeaderBoxes();
        if (autoRead) {
            readAndAnalyze();
        }
    }

    void setStride(int newStride, boolean inferred, boolean autoRead) {
        this.stride = clamp(newStride, MIN_STRIDE, MAX_STRIDE);
        this.strideInferred = inferred;
        this.focusField = FocusField.NONE;
        this.inputDraft = "";
        refreshHeaderBoxes();
        if (autoRead && hasBaseAddr) {
            readAndAnalyze();
        }
    }

    void setCount(int newCount, boolean autoRead) {
        this.count = clamp(newCount, MIN_COUNT, MAX_COUNT);
        this.focusField = FocusField.NONE;
        this.inputDraft = "";
        refreshHeaderBoxes();
        if (autoRead && hasBaseAddr) {
            readAndAnalyze();
        }
    }

    private void cycleFieldType() {
        int idx = 0;
        for (int i = 0; i < FIELD_TYPES.length; i++) {
            if (FIELD_TYPES[i] == fieldType) {
                idx = i;
                break;
            }
        }
        fieldType = FIELD_TYPES[(idx + 1) % FIELD_TYPES.length];
        refreshHeaderBoxes();
        if (lastBlock != null && lastStride > 0 && lastCount > 0) {
            reanalyzeCachedBlock();
        } else if (hasBaseAddr) {
            readAndAnalyze();
        }
    }

    private void shiftPage(int dir) {
        if (!hasBaseAddr) {
            if (host != null) {
                host.onRequestBaseAddrInput(0L);
            }
            return;
        }
        long pageBytes = (long) stride * (long) count;
        long nextAddr = dir < 0 ? (baseAddr - pageBytes) : (baseAddr + pageBytes);
        if (dir < 0 && baseAddr >= 0L && nextAddr < 0L) {
            nextAddr = 0L;
        }
        baseAddr = nextAddr;
        refreshHeaderBoxes();
        readAndAnalyze();
    }

    void readAndAnalyze() {
        if (!hasBaseAddr) {
            if (host != null) {
                host.onFeedback("请先输入起始地址");
            }
            return;
        }
        long totalBytesLong = (long) stride * (long) count;
        if (totalBytesLong <= 0L || totalBytesLong > MAX_BLOCK_BYTES) {
            int maxSafeCount = Math.max(1, MAX_BLOCK_BYTES / Math.max(1, stride));
            if (host != null) {
                host.onFeedback("单次读取上限 64KB（当前步长最多 " + maxSafeCount + " 条）");
            }
            return;
        }

        final long reqAddr = baseAddr;
        final int reqStride = stride;
        final int reqCount = count;
        final int reqType = fieldType;
        final int totalBytes = (int) totalBytesLong;
        final int gen = ++viewGeneration;

        loading = true;
        lastError = null;
        summaryView.setText("正在读取 " + reqCount + "×" + reqStride + "B (" + totalBytes + "B)...");
        summaryView.setTextColor(UiStyle.ACCENT);

        boolean submitted = executeIoSafe(() -> {
            byte[] block = null;
            int[] offsets = new int[0];
            String[] descs = new String[0];
            String err = null;
            try {
                block = Native.readBytes(reqAddr, totalBytes);
                if (block == null || block.length < totalBytes) {
                    err = "读取失败：地址不可读或跨出已映射区域 (" + HexCodec.formatAddr(reqAddr) + ")";
                } else {
                    offsets = safeGuessFieldOffsets(block, reqStride, reqCount, reqType);
                    descs = buildRecordDescriptions(block, reqStride, reqCount, reqType);
                }
            } catch (UnsatisfiedLinkError ule) {
                err = "读取失败：Native 缺少 readBytes";
            } catch (Throwable t) {
                err = "解析异常: " + t.getMessage();
            }

            final byte[] finalBlock = block;
            final int[] finalOffsets = offsets;
            final String[] finalDescs = descs;
            final String finalErr = err;
            mainHandler.post(() -> {
                if (gen != viewGeneration) {
                    return;
                }
                loading = false;
                if (finalErr != null) {
                    lastBlock = null;
                    lastError = finalErr;
                    detectedOffsets = new int[0];
                    recordDescs = new String[0];
                    Log.w(Boot.TAG, "[ui] struct_read_fail addr=" + HexCodec.formatAddr(reqAddr)
                            + " stride=" + reqStride + " count=" + reqCount + " err=" + finalErr);
                    renderResults();
                    if (host != null) {
                        host.onFeedback(finalErr);
                    }
                    return;
                }

                lastBlock = finalBlock;
                lastBaseAddr = reqAddr;
                lastStride = reqStride;
                lastCount = reqCount;
                detectedOffsets = finalOffsets;
                recordDescs = finalDescs;
                lastError = null;
                Log.i(Boot.TAG, "[ui] struct_read addr=" + HexCodec.formatAddr(reqAddr)
                        + " stride=" + reqStride + " count=" + reqCount
                        + " type=" + safeTypeName(reqType)
                        + " fields=" + detectedOffsets.length);
                renderResults();
            });
        });

        if (!submitted) {
            loading = false;
            lastError = "读取任务提交失败，请重试";
            renderResults();
        }
    }

    private void reanalyzeCachedBlock() {
        if (lastBlock == null || lastStride <= 0 || lastCount <= 0) {
            return;
        }
        detectedOffsets = safeGuessFieldOffsets(lastBlock, lastStride, lastCount, fieldType);
        recordDescs = buildRecordDescriptions(lastBlock, lastStride, lastCount, fieldType);
        renderResults();
    }

    private static int[] safeGuessFieldOffsets(byte[] block, int stride, int count, int type) {
        try {
            int[] res = StructLayout.guessFieldOffsets(block, stride, count, type);
            return res != null ? res : new int[0];
        } catch (UnsupportedOperationException uoe) {
            Log.w(Boot.TAG, "[ui] StructLayout.guessFieldOffsets unsupported, using local fallback");
            return fallbackGuessFieldOffsets(block, stride, count, type);
        }
    }

    private static String[] buildRecordDescriptions(byte[] block, int stride, int count, int type) {
        String[] descs = new String[count];
        byte[] rec = new byte[stride];
        boolean warnedFallback = false;
        for (int r = 0; r < count; r++) {
            System.arraycopy(block, r * stride, rec, 0, stride);
            try {
                String d = StructLayout.describeRecord(rec, type);
                descs[r] = d != null ? d : "";
            } catch (UnsupportedOperationException uoe) {
                if (!warnedFallback) {
                    Log.w(Boot.TAG, "[ui] StructLayout.describeRecord unsupported, using local fallback");
                    warnedFallback = true;
                }
                descs[r] = fallbackDescribeRecord(rec, type);
            }
        }
        return descs;
    }

    private static int[] fallbackGuessFieldOffsets(byte[] block, int stride, int count, int type) {
        int size = typeSize(type);
        if (block == null || stride <= 0 || count <= 0 || size == 0) {
            return new int[0];
        }
        long total = (long) stride * (long) count;
        if (total > block.length) {
            return new int[0];
        }
        int maxCand = stride / size;
        int[] out = new int[maxCand];
        int n = 0;
        for (int k = 0; k < maxCand; k++) {
            int off = k * size;
            long first = readLE(block, off, size);
            for (int r = 1; r < count; r++) {
                if (readLE(block, r * stride + off, size) != first) {
                    out[n++] = off;
                    break;
                }
            }
        }
        return Arrays.copyOf(out, n);
    }

    private static String fallbackDescribeRecord(byte[] record, int type) {
        int size = typeSize(type);
        if (record == null || size == 0 || record.length < size) {
            return "";
        }
        int fields = record.length / size;
        StringBuilder sb = new StringBuilder(fields * 12);
        for (int i = 0; i < fields; i++) {
            int off = i * size;
            if (i > 0) {
                sb.append(' ');
            }
            sb.append(formatOffsetHex(off)).append('=').append(ValueFormat.format(readLE(record, off, size), type, false));
        }
        return sb.toString();
    }

    private void refreshHeaderBoxes() {
        // Address box
        if (focusField == FocusField.ADDR) {
            addrBox.setBackground(addrBgFocused);
            addrBox.setText("0x" + inputDraft + "▎");
            addrBox.setTextColor(UiStyle.HEX_AMBER);
        } else if (hasBaseAddr) {
            addrBox.setBackground(addrBgNormal);
            addrBox.setText(HexCodec.formatAddr(baseAddr));
            addrBox.setTextColor(UiStyle.ACCENT);
        } else {
            addrBox.setBackground(addrBgNormal);
            addrBox.setText("点击输入起始地址 (0x...)");
            addrBox.setTextColor(UiStyle.TEXT_MUTED);
        }

        // Stride box
        if (focusField == FocusField.STRIDE) {
            strideBox.setBackground(strideBgFocused);
            strideBox.setText("步长:" + inputDraft + "▎");
            strideBox.setTextColor(UiStyle.ACCENT);
        } else {
            strideBox.setBackground(strideBgNormal);
            strideBox.setText("步长:" + stride + "B" + (strideInferred ? "*" : ""));
            strideBox.setTextColor(strideInferred ? UiStyle.STEP_HINT_CYAN : UiStyle.TEXT_PRIMARY);
        }

        // Count box
        if (focusField == FocusField.COUNT) {
            countBox.setBackground(countBgFocused);
            countBox.setText("条数:" + inputDraft + "▎");
            countBox.setTextColor(UiStyle.ACCENT);
        } else {
            countBox.setBackground(countBgNormal);
            countBox.setText("条数:" + count);
            countBox.setTextColor(UiStyle.TEXT_PRIMARY);
        }

        typeBtn.setText(safeTypeName(fieldType));
        modeToggleBtn.setText(tableMode ? "表格" : "明细");
    }

    private void renderResults() {
        tableContainer.removeAllViews();
        linesContainer.removeAllViews();

        if (lastError != null) {
            summaryView.setText(lastError);
            summaryView.setTextColor(UiStyle.DANGER);
            emptyView.setText(lastError + "\n可修改起始地址或步长后点「读取」");
            emptyView.setVisibility(VISIBLE);
            resultScroll.setVisibility(GONE);
            return;
        }

        if (lastBlock == null || lastStride <= 0 || lastCount <= 0) {
            summaryView.setText("结构体视图 · 输入起始地址后点「读取」");
            summaryView.setTextColor(UiStyle.TEXT_MUTED);
            emptyView.setText("设定起始地址、步长与条数后点击「读取」，将自动分析结构体字段偏移并展示各条记录");
            emptyView.setVisibility(VISIBLE);
            resultScroll.setVisibility(GONE);
            return;
        }

        emptyView.setVisibility(GONE);
        resultScroll.setVisibility(VISIBLE);

        // Build summary text
        String typeLabel = safeTypeName(fieldType);
        StringBuilder sum = new StringBuilder();
        sum.append(lastCount).append("×").append(lastStride).append("B ").append(typeLabel);
        if (detectedOffsets.length > 0) {
            sum.append(" · 变化(").append(detectedOffsets.length).append("): ");
            int shown = Math.min(detectedOffsets.length, 6);
            for (int i = 0; i < shown; i++) {
                if (i > 0) {
                    sum.append(',');
                }
                sum.append(formatOffsetHex(detectedOffsets[i]));
            }
            if (detectedOffsets.length > shown) {
                sum.append("…");
            }
            summaryView.setTextColor(UiStyle.STEP_HINT_CYAN);
        } else {
            sum.append(" · 全部字段常量（无变化偏移）");
            summaryView.setTextColor(UiStyle.TEXT_SECONDARY);
        }
        summaryView.setText(sum.toString());

        if (tableMode) {
            tableHScroll.setVisibility(VISIBLE);
            linesContainer.setVisibility(GONE);
            renderTableView();
        } else {
            tableHScroll.setVisibility(GONE);
            linesContainer.setVisibility(VISIBLE);
            renderLinesView();
        }
        resultScroll.scrollTo(0, 0);
    }

    private void renderTableView() {
        Context ctx = getContext();
        int size = typeSize(fieldType);
        if (size <= 0) {
            return;
        }

        // Choose columns: varying offsets from StructLayout.guessFieldOffsets, or fallback constant offsets
        final boolean usingDetected = detectedOffsets.length > 0;
        final int[] cols;
        if (usingDetected) {
            int colCount = Math.min(detectedOffsets.length, MAX_TABLE_COLS);
            cols = Arrays.copyOf(detectedOffsets, colCount);
        } else {
            int avail = Math.min(lastStride / size, MAX_CONST_FALLBACK_COLS);
            cols = new int[avail];
            for (int i = 0; i < avail; i++) {
                cols[i] = i * size;
            }
        }

        int idxColW = UiStyle.dpInt(ctx, 28f);
        int addrColW = UiStyle.dpInt(ctx, 98f);
        int valColW = UiStyle.dpInt(ctx, (fieldType == Native.T_I64 || fieldType == Native.T_F64) ? 104f : 82f);
        int descMinW = UiStyle.dpInt(ctx, 180f);
        int padH = UiStyle.dpInt(ctx, 4f);
        int padV = UiStyle.dpInt(ctx, 5f);

        // Header row
        LinearLayout headerRow = new LinearLayout(ctx);
        headerRow.setOrientation(HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        headerRow.setBackgroundColor(UiStyle.BG_HEADER);
        headerRow.setPadding(padH, padV, padH, padV);

        headerRow.addView(makeCell(ctx, "#", UiStyle.TEXT_MUTED, 9.5f, true, Gravity.CENTER),
                new LayoutParams(idxColW, LayoutParams.WRAP_CONTENT));
        headerRow.addView(makeCell(ctx, "地址 (跳Hex)", UiStyle.TEXT_MUTED, 9.5f, true, Gravity.START),
                new LayoutParams(addrColW, LayoutParams.WRAP_CONTENT));
        for (int off : cols) {
            String colTitle = "+" + formatOffsetHex(off) + (usingDetected ? "" : "(常)");
            TextView tv = makeCell(
                    ctx,
                    colTitle,
                    usingDetected ? UiStyle.STEP_HINT_CYAN : UiStyle.TEXT_MUTED,
                    9.5f,
                    true,
                    Gravity.END
            );
            headerRow.addView(tv, new LayoutParams(valColW, LayoutParams.WRAP_CONTENT));
        }
        TextView descHeader = makeCell(ctx, "字段明细", UiStyle.TEXT_MUTED, 9.5f, true, Gravity.START);
        descHeader.setMinWidth(descMinW);
        LayoutParams dhLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        dhLp.leftMargin = UiStyle.dpInt(ctx, 8f);
        headerRow.addView(descHeader, dhLp);

        tableContainer.addView(headerRow, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        // Data rows
        boolean showHex = hexMode && fieldType != Native.T_F32 && fieldType != Native.T_F64;
        for (int r = 0; r < lastCount; r++) {
            final long recAddr = lastBaseAddr + ((long) r * (long) lastStride);
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackgroundColor((r % 2 == 0) ? 0xFF131924 : 0xFF0E131C);
            row.setPadding(padH, padV, padH, padV);

            TextView idxTv = makeCell(ctx, "#" + r, UiStyle.TEXT_MUTED, 10f, true, Gravity.CENTER);
            row.addView(idxTv, new LayoutParams(idxColW, LayoutParams.WRAP_CONTENT));

            TextView addrTv = makeCell(ctx, formatCompactAddr(recAddr), UiStyle.ACCENT, 10f, false, Gravity.START);
            addrTv.setMinHeight(UiStyle.dpInt(ctx, 34f));
            addrTv.setClickable(true);
            addrTv.setFocusable(false);
            addrTv.setOnClickListener(v -> {
                if (host != null) {
                    host.onJumpRecordToHex(recAddr);
                }
            });
            row.addView(addrTv, new LayoutParams(addrColW, LayoutParams.WRAP_CONTENT));

            int recBase = r * lastStride;
            for (int off : cols) {
                long raw = readLE(lastBlock, recBase + off, size);
                String formatted = ValueFormat.format(raw, fieldType, showHex);
                int color;
                if (!usingDetected) {
                    color = UiStyle.TEXT_MUTED;
                } else if (isSmallPositiveInt(raw, fieldType)) {
                    color = UiStyle.SMALL_INT_HIGHLIGHT;
                } else if (raw == 0L) {
                    color = UiStyle.TEXT_SECONDARY;
                } else {
                    color = UiStyle.TEXT_PRIMARY;
                }
                TextView valTv = makeCell(ctx, formatted, color, 10.5f, usingDetected, Gravity.END);
                row.addView(valTv, new LayoutParams(valColW, LayoutParams.WRAP_CONTENT));
            }

            String desc = (r < recordDescs.length && recordDescs[r] != null && !recordDescs[r].isEmpty())
                    ? recordDescs[r]
                    : "—";
            TextView descTv = makeCell(ctx, desc, UiStyle.TEXT_SECONDARY, 9.5f, false, Gravity.START);
            descTv.setEllipsize(null);
            descTv.setMinWidth(descMinW);
            LayoutParams dLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            dLp.leftMargin = UiStyle.dpInt(ctx, 8f);
            row.addView(descTv, dLp);

            tableContainer.addView(row, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        }
    }

    private void renderLinesView() {
        Context ctx = getContext();
        int padH = UiStyle.dpInt(ctx, 7f);
        int padV = UiStyle.dpInt(ctx, 6f);
        int gap4 = UiStyle.dpInt(ctx, 4f);

        for (int r = 0; r < lastCount; r++) {
            final long recAddr = lastBaseAddr + ((long) r * (long) lastStride);
            LinearLayout card = new LinearLayout(ctx);
            card.setOrientation(VERTICAL);
            card.setBackground(UiStyle.roundedRect(
                    ctx,
                    (r % 2 == 0) ? UiStyle.BG_SURFACE : 0xFF151C28,
                    UiStyle.BORDER_SUBTLE,
                    0.8f,
                    5f
            ));
            card.setPadding(padH, padV, padH, padV);

            LinearLayout head = new LinearLayout(ctx);
            head.setOrientation(HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);

            TextView titleTv = new TextView(ctx);
            titleTv.setText("#" + r + "  " + HexCodec.formatAddr(recAddr) + "  (+" + formatOffsetHex(r * lastStride) + ")");
            titleTv.setTextColor(UiStyle.ACCENT);
            titleTv.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
            titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            titleTv.setSingleLine(true);
            titleTv.setClickable(true);
            titleTv.setFocusable(false);
            titleTv.setOnClickListener(v -> {
                if (host != null) {
                    host.onJumpRecordToHex(recAddr);
                }
            });
            head.addView(titleTv, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

            TextView hexLink = new TextView(ctx);
            hexLink.setText("HEX→");
            hexLink.setTextColor(UiStyle.STEP_HINT_CYAN);
            hexLink.setTypeface(Typeface.MONOSPACE);
            hexLink.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
            hexLink.setClickable(true);
            hexLink.setFocusable(false);
            hexLink.setOnClickListener(v -> {
                if (host != null) {
                    host.onJumpRecordToHex(recAddr);
                }
            });
            head.addView(hexLink, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
            card.addView(head, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

            String desc = (r < recordDescs.length && recordDescs[r] != null && !recordDescs[r].isEmpty())
                    ? recordDescs[r]
                    : "（记录字节不足以解析该类型）";
            TextView bodyTv = new TextView(ctx);
            bodyTv.setText(desc);
            bodyTv.setTextColor(UiStyle.TEXT_PRIMARY);
            bodyTv.setTypeface(Typeface.MONOSPACE);
            bodyTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            LayoutParams bLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            bLp.topMargin = UiStyle.dpInt(ctx, 3f);
            card.addView(bodyTv, bLp);

            LayoutParams cLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            if (r > 0) {
                cLp.topMargin = gap4;
            }
            linesContainer.addView(card, cLp);
        }
    }

    private TextView makeCell(Context ctx, String text, int color, float sp, boolean bold, int gravity) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(color);
        tv.setTypeface(Typeface.create(Typeface.MONOSPACE, bold ? Typeface.BOLD : Typeface.NORMAL));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setGravity(gravity | Gravity.CENTER_VERTICAL);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        int hPad = UiStyle.dpInt(ctx, 3f);
        tv.setPadding(hPad, 0, hPad, 0);
        return tv;
    }

    private boolean executeIoSafe(Runnable task) {
        ExecutorService exec = this.ioExecutor;
        if (exec == null || exec.isShutdown() || task == null) {
            Log.w(Boot.TAG, "[ui] struct executeIoSafe skipped: executor unavailable");
            return false;
        }
        try {
            exec.execute(task);
            return true;
        } catch (Throwable t) {
            Log.w(Boot.TAG, "[ui] struct executeIoSafe rejected: " + t.getMessage());
            return false;
        }
    }

    private static boolean isSmallPositiveInt(long raw, int type) {
        if (type == Native.T_I16) {
            short v = (short) (raw & 0xFFFFL);
            return v >= 1 && v <= 0x200;
        }
        if (type == Native.T_I32) {
            int v = (int) (raw & 0xFFFFFFFFL);
            return v >= 1 && v <= 0x200;
        }
        return false;
    }

    private static String formatCompactAddr(long addr) {
        if ((addr >>> 32) == 0L) {
            return String.format(Locale.US, "0x%08X", addr & 0xFFFFFFFFL);
        }
        String full = HexCodec.formatAddr(addr);
        return full.length() > 14 ? ("0x.." + full.substring(full.length() - 10)) : full;
    }

    private static String formatOffsetHex(int off) {
        String h = Integer.toHexString(off).toUpperCase(Locale.ROOT);
        return h.length() < 2 ? ("0x0" + h) : ("0x" + h);
    }

    private static int typeSize(int type) {
        switch (type) {
            case Native.T_I8:  return 1;
            case Native.T_I16: return 2;
            case Native.T_I32: return 4;
            case Native.T_I64: return 8;
            case Native.T_F32: return 4;
            case Native.T_F64: return 8;
            default:           return 0;
        }
    }

    private static boolean isValidFieldType(int type) {
        return typeSize(type) > 0;
    }

    private static long readLE(byte[] buf, int at, int size) {
        long v = 0L;
        for (int i = size - 1; i >= 0; i--) {
            v = (v << 8) | (buf[at + i] & 0xFFL);
        }
        return v;
    }

    private static String safeTypeName(int type) {
        try {
            return ValueFormat.typeName(type);
        } catch (Throwable t) {
            return "i32";
        }
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }
}
