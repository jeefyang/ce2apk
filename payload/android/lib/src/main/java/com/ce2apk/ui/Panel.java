package com.ce2apk.ui;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.ce2apk.Boot;
import com.ce2apk.core.BytesPattern;
import com.ce2apk.core.ChangelogData;
import com.ce2apk.core.HexCodec;
import com.ce2apk.core.Native;
import com.ce2apk.core.ProbeResult;
import com.ce2apk.core.StepInfer;
import com.ce2apk.core.ValueFormat;

import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Pure-code 3-tab panel (搜索 / 地址表 / 设置) with embedded self-drawn Keypad.
 * Search tab is wired directly to JNI (com.ce2apk.core.Native + ValueFormat):
 * - Horizontal type chips (i8 / i16 / i32 / i64 / f32 / f64)
 * - Read-only value display box(es) driving embedded self-drawn Keypad (zero system IME)
 * - Global 0x hex toggle (disabled and forced decimal for f32 / f64)
 * - First scan / Next scan across ENX + extended modes (EXACT/CHANGED/SAME/UP/DOWN + UNKNOWN/GT/LT/BETWEEN/INC_BY/DEC_BY)
 * - Virtualized ListView backed by chunked Native.resultAddrs + Native.readRaw calls on a background thread
 * - Authoritative hit count from Native.resultCount()
 * - Click result row -> embedded Keypad -> Native.write -> single-row refresh + Toast feedback
 * - Scanning lock disables interactive controls to prevent re-entrant / infinite scan loops
 * Zero XML resources, zero AndroidX dependencies.
 */
public class Panel extends LinearLayout {

    public static final int TAB_SEARCH = 0;
    public static final int TAB_ADDRESSES = 1;
    public static final int TAB_HEX = 2;
    public static final int TAB_SETTINGS = 3;
    private static final int TAB_COUNT = 4;

    private static final String PREFS_NAME = "ce2apk_panel";

    private static final int T_BYTES = 100;
    private static final int NUMERIC_TYPE_COUNT = 6;
    private static final int[] VALUE_TYPE_CODES = {
            Native.T_I8, Native.T_I16, Native.T_I32,
            Native.T_I64, Native.T_F32, Native.T_F64,
            T_BYTES
    };
    private static final int[] ALIGNMENTS = {1, 2, 4, 8};
    private static final int[] REFRESH_MS = {100, 250, 500, 1000};
    private static final int[] PROBE_DURATIONS_MS = {1000, 2000, 3000, 5000};
    private static final int[] DEFAULT_FIRST_SCAN_MODES = {
            Native.M_EXACT, Native.M_UNKNOWN, Native.M_GT, Native.M_LT, Native.M_BETWEEN
    };
    private static final String[] SCAN_SCOPES = {"可写匿名内存", "全进程可写区"};
    private static final int[] PANEL_ALPHAS = {95, 85, 72};
    private static final String[] QUICK_LABELS = {"金币", "HP", "MP", "数量", "坐标", "属性"};
    private static final long AUTO_COLLAPSE_IDLE_MS = 15_000L;
    private static final long PASSTHROUGH_DURATION_MS = 5_000L;

    private static final int[] PRIMARY_MODES = {
            Native.M_EXACT, Native.M_CHANGED, Native.M_SAME, Native.M_UP, Native.M_DOWN
    };
    private static final int[] SECONDARY_MODES = {
            Native.M_UNKNOWN, Native.M_GT, Native.M_LT,
            Native.M_BETWEEN, Native.M_INC_BY, Native.M_DEC_BY
    };

    private static final int PAGE_SIZE = 64;
    private static final int MAX_CACHED_PAGES = 16;
    private static final int MAX_BROWSABLE_ROWS = 100_000;
    private static final int MAX_BYTES_PREVIEW_LEN = 32;
    private static final int STEP_INFER_MIN_HITS = 8;
    private static final long SCAN_PROGRESS_POLL_MS = 150L;
    private static final int PROBE_DURATION_MS = 2000;
    private static final long PROBE_POLL_INTERVAL_MS = 200L;
    private static final long PROBE_POLL_TIMEOUT_MS = 10_000L;
    private static final long STEPPER_HOLD_DELAY_MS = 420L;
    private static final long STEPPER_REPEAT_INTERVAL_MS = 150L;
    private static final long STEP_INT_SHORT = 1L;
    private static final long STEP_INT_LONG = 10L;
    private static final BigDecimal STEP_FLOAT_SHORT = new BigDecimal("0.1");
    private static final BigDecimal STEP_FLOAT_LONG = new BigDecimal("1.0");

    public static final class SearchResult {
        public final long address;
        public final String value;
        public final String prevValue;
        public final String type;

        public SearchResult(long address, String value, String prevValue, String type) {
            this.address = address;
            this.value = value;
            this.prevValue = prevValue;
            this.type = type;
        }
    }

    public static final class AddressEntry {
        public String label;
        public final long address;
        public final String type;
        public String value;
        public boolean frozen;
        public long rawValue;
        public boolean hasRawValue;
        public double freezeValue;
        public long freezeLongValue;
        public boolean freezeIsInt;
        public boolean mapped = true;

        public AddressEntry(String label, long address, String type, String value, boolean frozen) {
            this.label = label;
            this.address = address;
            this.type = type;
            this.value = value;
            this.frozen = frozen;
        }
    }

    public interface Callbacks {
        void onMinimizeRequested();
        void onCloseRequested();
        void onFirstScan(String scanMode, String value, boolean isHex, String valueType, int align);
        void onNextScan(String scanMode, String value, boolean isHex, String valueType, int align);
        void onUndoScan();
        void onResetScan();
        void onWriteAddress(AddressEntry entry, String newValue, boolean isHex);
        void onFreezeToggled(AddressEntry entry, boolean frozen);
        void onAutoRetractSettingChanged(boolean enabled);
        void onPassthroughRequested(long durationMs);
    }

    private enum InputTarget {
        SEARCH_VALUE_1,
        SEARCH_VALUE_2,
        RESULT_VALUE,
        ADDRESS_VALUE,
        MANUAL_ADDRESS,
        HEX_JUMP_ADDRESS,
        HEX_EDIT_BYTE,
        STRUCT_ADDR,
        STRUCT_STRIDE,
        STRUCT_COUNT
    }

    private static final class StepTarget {
        final long addr;
        final int type;
        final int resultPosition;

        StepTarget(long addr, int type, int resultPosition) {
            this.addr = addr;
            this.type = type;
            this.resultPosition = resultPosition;
        }
    }

    private interface StepTargetResolver {
        StepTarget capture();
        boolean matches(StepTarget captured);
    }

    private static final class PendingStep {
        final long addr;
        final int type;
        final int resultPosition;
        final int sessionGen;
        long intDelta;
        BigDecimal floatDelta;

        PendingStep(long addr, int type, int resultPosition, int sessionGen, long intDelta, BigDecimal floatDelta) {
            this.addr = addr;
            this.type = type;
            this.resultPosition = resultPosition;
            this.sessionGen = sessionGen;
            this.intDelta = intDelta;
            this.floatDelta = floatDelta;
        }
    }

    private static final class ResultPage {
        final long[] addrs;
        final long[] raws;
        final String[] bytePreviews;

        ResultPage(long[] addrs, long[] raws) {
            this(addrs, raws, null);
        }

        ResultPage(long[] addrs, long[] raws, String[] bytePreviews) {
            this.addrs = addrs;
            this.raws = raws;
            this.bytePreviews = bytePreviews;
        }
    }

    private static final class MaxHeightScrollView extends ScrollView {
        private int maxHeightPx = 0;

        MaxHeightScrollView(Context context) {
            super(context);
            setFocusable(false);
            setVerticalScrollBarEnabled(true);
        }

        void setMaxHeightPx(int maxHeightPx) {
            if (this.maxHeightPx != maxHeightPx) {
                this.maxHeightPx = maxHeightPx;
                requestLayout();
            }
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            if (maxHeightPx > 0) {
                int mode = MeasureSpec.getMode(heightMeasureSpec);
                int size = MeasureSpec.getSize(heightMeasureSpec);
                int clamped = (mode == MeasureSpec.UNSPECIFIED) ? maxHeightPx : Math.min(size, maxHeightPx);
                heightMeasureSpec = MeasureSpec.makeMeasureSpec(clamped, MeasureSpec.AT_MOST);
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        }
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private ExecutorService scanExecutor;
    private ExecutorService ioExecutor;
    private ExecutorService scanProgressExecutor;
    private ExecutorService scanCancelExecutor;
    private ExecutorService probeExecutor;

    private final Keypad keypad;
    private final LinearLayout headerBar;
    private final TextView titleView;
    private final TextView minimizeBtn;
    private final TextView closeBtn;
    private final LinearLayout bodyContainer;
    private final LinearLayout mainPane;
    private final LinearLayout tabBar;
    private final LinearLayout keypadHost;
    private final LinearLayout landscapeKeypadBanner;
    private final TextView landscapeKeypadBannerText;
    private final TextView landscapeKeypadCancelBtn;
    private final MaxHeightScrollView keypadScroll;
    private final MaxHeightScrollView probeScrollHost;
    private final ProbePanel probePanel;
    private LinearLayout searchPageRoot;
    private MaxHeightScrollView searchControlsScroll;
    private LinearLayout searchResultsPane;
    private LinearLayout searchActionRow1;
    private LinearLayout searchActionRow2;
    private LinearLayout searchHitBar;

    private LinearLayout addressPageRoot;
    private MaxHeightScrollView addressControlsScroll;
    private LinearLayout addressListPane;
    private LinearLayout addressToolbarRow1;
    private LinearLayout addressToolbarRow2;
    private LinearLayout addressToolsRow1;
    private LinearLayout addressToolsRow2;
    private TextView addManualBtn;
    private TextView unfreezeAllBtn;
    private TextView clearAddrBtn;
    private TextView structEntryBtn;
    private TextView snapSaveBtn;
    private TextView snapLoadBtn;
    private LinearLayout quickLabelRow1;
    private LinearLayout quickLabelRow2;
    private final TextView[] quickLabelChips = new TextView[QUICK_LABELS.length];
    private TextView closeQuickLabelBtn;

    private LinearLayout settingsColumnsHost;
    private LinearLayout settingsColLeft;
    private LinearLayout settingsColRight;
    private TextView settingsRestoreAllBtn;
    private final List<LinearLayout> settingsRowViews = new ArrayList<>();

    private final Drawable valueBoxBgDisabled;
    private final Drawable valueBoxBgNormal;
    private final Drawable valueBoxBgFocusAccent;
    private final Drawable valueBoxBgFocusHex;

    private volatile int visibleFirstPage = 0;
    private volatile int visibleLastPage = 1;

    private final TextView[] tabButtons = new TextView[TAB_COUNT];
    private final View[] tabPages = new View[TAB_COUNT];
    private final TextView statusPill;
    private final TextView keypadToggleBtn;

    // Search page controls
    private final TextView[] typeChips = new TextView[VALUE_TYPE_CODES.length];
    private final TextView[] primaryModeChips = new TextView[PRIMARY_MODES.length];
    private final TextView[] secondaryModeChips = new TextView[SECONDARY_MODES.length];
    private TextView moreModesBtn;
    private LinearLayout secondaryModesRow;
    private TextView valueDisplayView;
    private TextView betweenSepView;
    private TextView value2DisplayView;
    private TextView hexToggleBtn;
    private TextView firstScanBtn;
    private TextView nextScanBtn;
    private TextView undoScanBtn;
    private TextView alignBtn;
    private TextView clearScanBtn;
    private LinearLayout scanProgressRow;
    private TextView scanProgressText;
    private TextView scanCancelBtn;
    private View scanProgressFillView;
    private View scanProgressRemainView;
    private TextView hitCountView;
    private TextView stepHintView;
    private TextView refreshVisibleBtn;
    private LinearLayout resultEditBannerRow;
    private TextView resultEditBannerText;
    private ListView resultsListView;
    private TextView resultsEmptyView;
    private SearchResultAdapter resultAdapter;

    // Address page controls
    private TextView addressStatusView;
    private TextView addressInputBanner;
    private LinearLayout quickLabelBar;
    private ListView addressListView;
    private TextView addressEmptyView;
    private AddressTableAdapter addressAdapter;

    // Hex / Struct page controls (Tab 2)
    private HexView hexView;
    private StructView structView;
    private boolean structViewActive = false;

    // Settings page controls
    private TextView settingDefaultHex;
    private TextView settingDefaultType;
    private TextView settingDefaultScanMode;
    private TextView settingDefaultAlign;
    private TextView settingProbeDuration;
    private TextView settingAutoCollapse;
    private TextView settingPassthrough;
    private TextView settingPassthroughHint;
    private TextView settingRefresh;
    private TextView settingScope;
    private TextView settingAutoRetract;
    private TextView settingOpacity;
    private TextView settingDiagnostics;

    // Backing state
    private final LruCache<Integer, ResultPage> pageCache = new LruCache<>(MAX_CACHED_PAGES);
    private final Set<Integer> loadingPages = new HashSet<>();
    private final List<AddressEntry> addressEntries = new ArrayList<>();

    private final StringBuilder searchBuf1 = new StringBuilder();
    private final StringBuilder searchBuf2 = new StringBuilder();
    private final StringBuilder bytesSearchBuf = new StringBuilder();
    private final StringBuilder editBuf = new StringBuilder();

    private Callbacks callbacks;
    private int activeTab = TAB_SEARCH;
    private boolean landscapeMode = false;
    private boolean orientationLayoutApplied = false;
    private boolean keypadVisible = false;
    private boolean secondaryModesExpanded = true;
    private InputTarget inputTarget = InputTarget.SEARCH_VALUE_1;

    private int selectedMode = Native.M_EXACT;
    private int defaultScanModeIdx = 0; // Native.M_EXACT
    private int valueTypeIdx = 2; // Native.T_I32
    private int alignIdx = 2;     // 4 bytes
    private boolean hexMode = false;
    private int probeDurationIdx = 1; // 2000ms default
    private boolean autoCollapseEnabled = true;
    private boolean passthroughActive = false;
    private String passthroughNotice = "穿透态设 FLAG_NOT_TOUCHABLE 不接收触摸，5 秒后自动恢复";

    private int refreshIdx = 2;   // 500ms default
    private int scopeIdx = 0;
    private int opacityIdx = 0;
    private boolean autoRetractSetting = true;
    private String mountModeLabel = "未挂载";
    private boolean nativeLoadedFlag = false;
    private String il2cppInfo = "";
    private boolean il2cppProbeDone = false;
    private boolean il2cppProbeInFlight = false;
    private boolean panelShown = false;
    private boolean addrRefreshScheduled = false;
    private boolean addrRefreshInFlight = false;
    private volatile int nativeFrozenCountCache = 0;
    private final ConcurrentHashMap<Long, Integer> liveFrozenTypeByAddr = new ConcurrentHashMap<>();
    private final Set<Long> freezeInFlightAddrs = new HashSet<>();
    private final Set<Long> stepInFlightAddrs = new HashSet<>();
    private final Map<Long, PendingStep> pendingSteps = new HashMap<>();
    private int stepSessionGen = 0;
    private Toast activeToast;
    private int nextAddrLabelSeq = 1;
    private int renamingAddressIndex = -1;
    private boolean hasPendingDelete = false;
    private long pendingDeleteAddress = 0L;
    private final Runnable clearPendingDeleteTick = () -> {
        if (hasPendingDelete) {
            hasPendingDelete = false;
            pendingDeleteAddress = 0L;
            renderAddressTable();
        }
    };

    private final Runnable autoCollapseTick = new Runnable() {
        @Override
        public void run() {
            if (!panelShown || !autoCollapseEnabled) {
                return;
            }
            if (scanning || probeInFlight) {
                resetAutoCollapseTimer();
                return;
            }
            Log.i(Boot.TAG, "[ui] auto_collapse idleMs=" + AUTO_COLLAPSE_IDLE_MS);
            if (callbacks != null) {
                callbacks.onMinimizeRequested();
            }
        }
    };

    private final Runnable addrRefreshTick = new Runnable() {
        @Override
        public void run() {
            addrRefreshScheduled = false;
            if (!shouldRunAddressRefresh()) {
                return;
            }
            pollAddressValuesAsync();
        }
    };

    // Active native scan session mirror
    private boolean scanning = false;
    private boolean hasActiveScan = false;
    private long totalHitCount = 0L;
    private int activeScanType = Native.T_I32;
    private boolean activeScanIsBytes = false;
    private int activeBytesPatternLen = 0;
    private int inferredStep = 0;
    private int scanGeneration = 0;

    // 1-level undo display metadata (matches Native.scanUndo 1-level history)
    private boolean hasUndoMeta = false;
    private int prevScanType = Native.T_I32;
    private boolean prevScanIsBytes = false;
    private int prevBytesPatternLen = 0;

    // Scan progress polling (150ms on scanProgressExecutor) & cancellation
    private boolean scanProgressActive = false;
    private boolean scanCancelRequested = false;
    private boolean scanProgressPollScheduled = false;
    private boolean scanProgressPollInFlight = false;
    private int lastScanProgressPct = 0;

    private final Runnable scanProgressPollTick = new Runnable() {
        @Override
        public void run() {
            scanProgressPollScheduled = false;
            if (!scanning) {
                return;
            }
            pollScanProgressAsync();
        }
    };

    // Active native probe state (polled every 200ms on background thread)
    private boolean probeInFlight = false;
    private boolean probePollScheduled = false;
    private boolean probePollInFlight = false;
    private boolean probeCancelRequested = false;
    private long probeAddr = 0L;
    private int probeType = Native.T_I32;
    private int probeActiveDurationMs = PROBE_DURATION_MS;
    private long probeStartedAtMs = 0L;
    private int probeGeneration = 0;
    private long lastProbePostRaw = 0L;
    private boolean lastProbeHasPostRaw = false;
    private boolean probePausedFreeze = false;
    private long probePausedFreezeAddr = 0L;
    private int probePausedFreezeType = Native.T_I32;
    private double probePausedFreezeVal = 0.0;
    private long probePausedFreezeLongVal = 0L;
    private boolean probePausedFreezeIsInt = false;

    private static volatile boolean freezeLongLookupDone = false;
    private static volatile Method freezeLongMethod = null;

    private final Runnable probePollTick = new Runnable() {
        @Override
        public void run() {
            probePollScheduled = false;
            if (!probeInFlight) {
                return;
            }
            pollProbeStatusAsync();
        }
    };

    // Editing state
    private int editingResultPosition = -1;
    private long editingResultAddress = 0L;
    private String editingResultOldDisplay = "";
    private int editingAddressIndex = -1;
    private Runnable activeStepperCancel;

    public Panel(Context context) {
        this(context, new Keypad(context));
    }

    public Panel(Context context, Keypad sharedKeypad) {
        super(context);
        this.keypad = sharedKeypad;

        setOrientation(VERTICAL);
        setClickable(true);
        setFocusable(false);
        setBackground(UiStyle.roundedRect(context, UiStyle.BG_PANEL, UiStyle.BORDER_SUBTLE, 1f, 10f));

        ensureExecutors();
        loadSettings(context);

        valueBoxBgDisabled = UiStyle.roundedRect(context, UiStyle.BG_KEY_DISABLED, UiStyle.BORDER_DISABLED, 1f, 6f);
        valueBoxBgNormal = UiStyle.roundedRect(context, UiStyle.BG_INPUT, UiStyle.BORDER_SUBTLE, 1f, 6f);
        valueBoxBgFocusAccent = UiStyle.roundedRect(context, UiStyle.BG_INPUT, UiStyle.ACCENT, 1.4f, 6f);
        valueBoxBgFocusHex = UiStyle.roundedRect(context, UiStyle.BG_INPUT, UiStyle.HEX_AMBER, 1.4f, 6f);

        // Header bar
        headerBar = new LinearLayout(context);
        LinearLayout header = headerBar;
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackground(UiStyle.roundedRect(context, UiStyle.BG_HEADER, 0, 0f, 10f));
        int hPad = UiStyle.dpInt(context, 10f);
        int vPad = UiStyle.dpInt(context, 7f);
        header.setPadding(hPad, vPad, hPad, vPad);

        titleView = new TextView(context);
        titleView.setText("CE2APK v" + ChangelogData.VERSION);
        titleView.setTextColor(UiStyle.ACCENT);
        titleView.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        titleView.setSingleLine(true);
        header.addView(titleView, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        statusPill = new TextView(context);
        statusPill.setText("就绪");
        statusPill.setTextColor(UiStyle.TEXT_SECONDARY);
        statusPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        statusPill.setSingleLine(true);
        statusPill.setEllipsize(TextUtils.TruncateAt.END);
        LayoutParams pillLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        pillLp.leftMargin = UiStyle.dpInt(context, 8f);
        header.addView(statusPill, pillLp);

        keypadToggleBtn = UiStyle.makeButton(
                context, "显键盘", UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED,
                UiStyle.BORDER_SUBTLE, UiStyle.TEXT_PRIMARY, 11f, 5f
        );
        keypadToggleBtn.setMinHeight(UiStyle.dpInt(context, 44f));
        keypadToggleBtn.setOnClickListener(v -> {
            keypadVisible = !keypadVisible;
            updateKeypadVisibility();
        });
        LayoutParams kbBtnLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        kbBtnLp.rightMargin = UiStyle.dpInt(context, 6f);
        header.addView(keypadToggleBtn, kbBtnLp);

        minimizeBtn = UiStyle.makeButton(
                context, "缩球", UiStyle.ACCENT_BG, UiStyle.ACCENT_BG_PRESSED,
                UiStyle.ACCENT, UiStyle.TEXT_PRIMARY, 11f, 5f
        );
        minimizeBtn.setMinHeight(UiStyle.dpInt(context, 44f));
        minimizeBtn.setOnClickListener(v -> {
            if (callbacks != null) {
                callbacks.onMinimizeRequested();
            }
        });
        LayoutParams minLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        minLp.rightMargin = UiStyle.dpInt(context, 6f);
        header.addView(minimizeBtn, minLp);

        closeBtn = UiStyle.makeButton(
                context, "×", UiStyle.DANGER_BG, UiStyle.DANGER_PRESSED,
                UiStyle.DANGER, UiStyle.TEXT_PRIMARY, 14f, 5f
        );
        closeBtn.setMinHeight(UiStyle.dpInt(context, 44f));
        closeBtn.setMinWidth(UiStyle.dpInt(context, 44f));
        closeBtn.setOnClickListener(v -> {
            if (callbacks != null) {
                callbacks.onCloseRequested();
            }
        });
        header.addView(closeBtn, new LayoutParams(UiStyle.dpInt(context, 44f), LayoutParams.WRAP_CONTENT));

        addView(header, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        // Body container switches between VERTICAL (portrait) and HORIZONTAL (landscape)
        bodyContainer = new LinearLayout(context);
        int bodyPad = UiStyle.dpInt(context, 8f);
        bodyContainer.setPadding(bodyPad, bodyPad, bodyPad, bodyPad);
        addView(bodyContainer, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        // Main pane: Tab bar + active tab content
        mainPane = new LinearLayout(context);
        mainPane.setOrientation(VERTICAL);
        bodyContainer.addView(mainPane);

        // 4-tab bar: 搜索 / 地址表 / 内存 / 设置
        tabBar = new LinearLayout(context);
        tabBar.setOrientation(HORIZONTAL);
        LayoutParams tabBarLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        tabBarLp.bottomMargin = UiStyle.dpInt(context, 6f);
        mainPane.addView(tabBar, tabBarLp);

        String[] tabNames = {"搜索", "地址表 (0)", "内存", "设置"};
        float[] tabWeights = {0.95f, 1.3f, 0.85f, 0.85f};
        for (int i = 0; i < TAB_COUNT; i++) {
            final int tabIdx = i;
            TextView tab = new TextView(context);
            tab.setText(tabNames[i]);
            tab.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            tab.setGravity(Gravity.CENTER);
            tab.setSingleLine(true);
            tab.setClickable(true);
            tab.setFocusable(false);
            tab.setMinHeight(UiStyle.dpInt(context, 44f));
            tab.setOnClickListener(v -> selectTab(tabIdx));

            LayoutParams tLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, tabWeights[i]);
            if (i > 0) {
                tLp.leftMargin = UiStyle.dpInt(context, 4f);
            }
            tabBar.addView(tab, tLp);
            tabButtons[i] = tab;
        }

        // Probe progress & result card inside a max-height ScrollView so it never crushes pageHost to 0dp
        probeScrollHost = new MaxHeightScrollView(context);
        probeScrollHost.setVisibility(GONE);
        probePanel = new ProbePanel(context, new ProbePanel.Host() {
            @Override
            public void onCancelProbeRequested() {
                cancelProbe();
            }

            @Override
            public void onProbeActionRequested(String actionId, long addr, int type, ProbeResult result) {
                handleProbeFollowUpAction(actionId, addr, type, result);
            }

            @Override
            public void onDismissProbePanel() {
                syncProbeScrollVisibility();
                setStatusText("就绪");
            }
        });
        probeScrollHost.addView(probePanel, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        LayoutParams probeLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        probeLp.bottomMargin = UiStyle.dpInt(context, 6f);
        mainPane.addView(probeScrollHost, probeLp);

        // Page host
        FrameLayout pageHost = new FrameLayout(context);
        mainPane.addView(pageHost, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        tabPages[TAB_SEARCH] = buildSearchPage(context);
        tabPages[TAB_ADDRESSES] = buildAddressPage(context);
        tabPages[TAB_HEX] = buildHexPage(context);
        tabPages[TAB_SETTINGS] = buildSettingsPage(context);

        for (View page : tabPages) {
            pageHost.addView(page, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
            ));
        }

        // Embedded keypad container: optional live preview banner (landscape) + MaxHeightScrollView(Keypad)
        keypadHost = new LinearLayout(context);
        keypadHost.setOrientation(VERTICAL);
        keypadHost.setFocusable(false);

        landscapeKeypadBanner = new LinearLayout(context);
        landscapeKeypadBanner.setOrientation(HORIZONTAL);
        landscapeKeypadBanner.setGravity(Gravity.CENTER_VERTICAL);
        landscapeKeypadBanner.setBackground(UiStyle.roundedRect(context, UiStyle.BG_INPUT, UiStyle.ACCENT, 1.1f, 6f));
        landscapeKeypadBanner.setPadding(UiStyle.dpInt(context, 7f), UiStyle.dpInt(context, 2f),
                UiStyle.dpInt(context, 4f), UiStyle.dpInt(context, 2f));
        landscapeKeypadBanner.setVisibility(GONE);

        landscapeKeypadBannerText = new TextView(context);
        landscapeKeypadBannerText.setTextColor(UiStyle.TEXT_PRIMARY);
        landscapeKeypadBannerText.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        landscapeKeypadBannerText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        landscapeKeypadBannerText.setSingleLine(true);
        landscapeKeypadBannerText.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        landscapeKeypadBannerText.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        landscapeKeypadBannerText.setMinHeight(UiStyle.dpInt(context, 26f));
        landscapeKeypadBannerText.setOnClickListener(v -> {
            if (activeTab == TAB_SEARCH && searchNeedsValue2()) {
                inputTarget = (inputTarget == InputTarget.SEARCH_VALUE_1)
                        ? InputTarget.SEARCH_VALUE_2
                        : InputTarget.SEARCH_VALUE_1;
                refreshInputDisplay();
            }
        });
        landscapeKeypadBanner.addView(landscapeKeypadBannerText, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        landscapeKeypadCancelBtn = UiStyle.makeButton(
                context, "收起", UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED,
                UiStyle.BORDER_SUBTLE, UiStyle.TEXT_SECONDARY, 10f, 4f
        );
        landscapeKeypadCancelBtn.setMinHeight(UiStyle.dpInt(context, 26f));
        landscapeKeypadCancelBtn.setPadding(UiStyle.dpInt(context, 7f), UiStyle.dpInt(context, 2f),
                UiStyle.dpInt(context, 7f), UiStyle.dpInt(context, 2f));
        landscapeKeypadCancelBtn.setOnClickListener(v -> {
            if (inputTarget == InputTarget.RESULT_VALUE) {
                cancelResultEdit(true);
            } else if (inputTarget == InputTarget.HEX_EDIT_BYTE && hexView != null) {
                hexView.clearByteEditState();
                inputTarget = InputTarget.SEARCH_VALUE_1;
                editBuf.setLength(0);
                keypadVisible = false;
                updateKeypadVisibility();
            } else if (inputTarget == InputTarget.STRUCT_ADDR
                    || inputTarget == InputTarget.STRUCT_STRIDE
                    || inputTarget == InputTarget.STRUCT_COUNT) {
                clearStructInputTarget(true);
            } else {
                keypadVisible = false;
                updateKeypadVisibility();
            }
        });
        LayoutParams lkcLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        lkcLp.leftMargin = UiStyle.dpInt(context, 4f);
        landscapeKeypadBanner.addView(landscapeKeypadCancelBtn, lkcLp);

        LayoutParams lkbLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        lkbLp.bottomMargin = UiStyle.dpInt(context, 3f);
        keypadHost.addView(landscapeKeypadBanner, lkbLp);

        keypadScroll = new MaxHeightScrollView(context);
        keypadScroll.setFocusable(false);
        keypadScroll.setFillViewport(false);
        keypadScroll.setVerticalScrollBarEnabled(true);
        if (keypad.getParent() instanceof ViewGroup) {
            ((ViewGroup) keypad.getParent()).removeView(keypad);
        }
        keypadScroll.addView(keypad, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        keypadHost.addView(keypadScroll, new LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT
        ));
        bodyContainer.addView(keypadHost);

        wireKeypad();
        applyOpacity();
        selectTab(TAB_SEARCH);
        updateOrientationLayout(isScreenLandscape(context));
        syncSearchControlsState();
        renderAddressTable();
        refreshSettingsViews();
        probeIl2cppAsync();
    }

    public Keypad getKeypad() {
        return keypad;
    }

    public void setCallbacks(Callbacks callbacks) {
        this.callbacks = callbacks;
    }

    public void setDiagnostics(boolean nativeLoaded, String mountMode) {
        boolean becameLoaded = nativeLoaded && !this.nativeLoadedFlag;
        this.nativeLoadedFlag = nativeLoaded;
        this.mountModeLabel = mountMode != null ? mountMode : "未知";
        if (becameLoaded && !il2cppProbeDone) {
            probeIl2cppAsync();
        }
        refreshSettingsViews();
    }

    private void probeIl2cppAsync() {
        if (il2cppProbeInFlight) {
            return;
        }
        il2cppProbeInFlight = true;
        boolean submitted = executeSafe(ioExecutor, () -> {
            String result = "";
            boolean ok = false;
            try {
                String raw = Native.il2cppProbe();
                result = raw != null ? raw.trim() : "";
                ok = true;
            } catch (UnsatisfiedLinkError ule) {
                Log.w(Boot.TAG, "[ui] il2cppProbe unavailable: " + ule.getMessage());
            } catch (Throwable t) {
                Log.w(Boot.TAG, "[ui] il2cppProbe error: " + t.getMessage());
            }
            final String finalResult = result;
            final boolean finalOk = ok;
            mainHandler.post(() -> {
                il2cppProbeInFlight = false;
                if (finalOk) {
                    il2cppProbeDone = true;
                    il2cppInfo = finalResult;
                    Log.i(Boot.TAG, "[ui] il2cpp_probe result=" + (finalResult.isEmpty() ? "<none>" : finalResult));
                    refreshSettingsViews();
                }
            });
        });
        if (!submitted) {
            il2cppProbeInFlight = false;
        }
    }

    public void setStatusText(String text) {
        statusPill.setText(text != null ? text : "");
    }

    /**
     * Kept for external callers/tests: overrides displayed hit summary without bypassing Native scans.
     */
    public void setSearchResults(List<SearchResult> results, String summary) {
        if (summary != null) {
            hitCountView.setText(summary);
        }
    }

    public synchronized void ensureExecutors() {
        if (scanExecutor == null || scanExecutor.isShutdown()) {
            scanExecutor = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "ce2apk-scan");
                t.setDaemon(true);
                return t;
            });
        }
        if (ioExecutor == null || ioExecutor.isShutdown()) {
            ioExecutor = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "ce2apk-io");
                t.setDaemon(true);
                return t;
            });
        }
        if (scanProgressExecutor == null || scanProgressExecutor.isShutdown()) {
            scanProgressExecutor = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "ce2apk-scan-prog");
                t.setDaemon(true);
                return t;
            });
        }
        if (scanCancelExecutor == null || scanCancelExecutor.isShutdown()) {
            scanCancelExecutor = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "ce2apk-scan-cancel");
                t.setDaemon(true);
                return t;
            });
        }
        if (probeExecutor == null || probeExecutor.isShutdown()) {
            probeExecutor = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "ce2apk-probe");
                t.setDaemon(true);
                return t;
            });
        }
        if (hexView != null) {
            hexView.setIoExecutor(ioExecutor);
        }
        if (structView != null) {
            structView.setIoExecutor(ioExecutor);
        }
    }

    private boolean executeSafe(ExecutorService executor, Runnable task) {
        if (executor == null || executor.isShutdown() || task == null) {
            Log.w(Boot.TAG, "[ui] executeSafe skipped: executor unavailable");
            return false;
        }
        try {
            executor.execute(task);
            return true;
        } catch (Throwable t) {
            Log.w(Boot.TAG, "[ui] executeSafe rejected: " + t.getMessage());
            return false;
        }
    }

    public void destroy() {
        panelShown = false;
        cancelActiveStepperRepeat();
        pendingSteps.clear();
        stepInFlightAddrs.clear();
        freezeInFlightAddrs.clear();
        cancelAutoCollapseTimer();
        stopAddressRefresh();
        stopScanProgressPolling();
        mainHandler.removeCallbacks(clearPendingDeleteTick);
        cancelProbeOnDetach(true);
        mainHandler.removeCallbacksAndMessages(null);
        shutdownExecutorQuietly(scanExecutor);
        shutdownExecutorQuietly(ioExecutor);
        shutdownExecutorQuietly(scanProgressExecutor);
        shutdownExecutorQuietly(scanCancelExecutor);
        shutdownExecutorQuietly(probeExecutor);
    }

    private static void shutdownExecutorQuietly(ExecutorService exec) {
        if (exec != null && !exec.isShutdown()) {
            try {
                exec.shutdownNow();
            } catch (Throwable ignored) {
            }
        }
    }

    private void cancelProbeOnDetach(boolean isDestroy) {
        stopProbePolling();
        if (!probeInFlight) {
            return;
        }
        probeGeneration++;
        probeInFlight = false;
        probePollInFlight = false;
        probeCancelRequested = false;
        final boolean needRestoreFreeze = probePausedFreeze;
        final long restoreAddr = probePausedFreezeAddr;
        probePausedFreeze = false;

        AddressEntry entry = needRestoreFreeze ? findAddressEntry(restoreAddr) : null;
        final boolean shouldRestore = needRestoreFreeze && entry != null && entry.frozen;
        final int restoreType = shouldRestore ? typeCodeFromName(entry.type) : probePausedFreezeType;
        final boolean restoreIsInt = shouldRestore && isIntType(restoreType);
        final long restoreLongVal = shouldRestore ? (entry.freezeIsInt ? entry.freezeLongValue : rawToSignedLong(entry.rawValue, restoreType)) : probePausedFreezeLongVal;
        final double restoreVal = shouldRestore ? entry.freezeValue : probePausedFreezeVal;

        if (probePanel != null) {
            probePanel.hide();
            syncProbeScrollVisibility();
        }
        Runnable cleanup = () -> {
            try {
                Native.probeCancel();
            } catch (Throwable t) {
                Log.w(Boot.TAG, "[ui] detach probeCancel error: " + t.getMessage());
            }
            if (shouldRestore) {
                try {
                    if (restoreIsInt) {
                        nativeFreezeInt(restoreAddr, restoreType, restoreLongVal);
                    } else {
                        Native.freeze(restoreAddr, restoreType, restoreVal);
                    }
                } catch (Throwable t) {
                    Log.w(Boot.TAG, "[ui] detach freeze restore error: " + t.getMessage());
                }
            }
        };
        if (!isDestroy && executeSafe(probeExecutor, cleanup)) {
            return;
        }
        // Never block the main thread synchronously on JNI probeCancel/freeze during destroy()
        Thread t = new Thread(cleanup, "ce2apk-probe-cleanup");
        t.setDaemon(true);
        t.start();
    }

    private void syncProbeScrollVisibility() {
        if (probeScrollHost != null && probePanel != null) {
            int vis = probePanel.getVisibility();
            if (probeScrollHost.getVisibility() != vis) {
                probeScrollHost.setVisibility(vis);
            }
            updateResponsiveLayoutMetrics();
        }
    }

    public void onPanelShown() {
        panelShown = true;
        resetAutoCollapseTimer();
        if (activeTab == TAB_ADDRESSES) {
            pollAddressValuesAsync();
            scheduleAddressRefresh();
        }
        post(this::updateResponsiveLayoutMetrics);
    }

    public void onPanelHidden() {
        panelShown = false;
        cancelActiveStepperRepeat();
        cancelAutoCollapseTimer();
        stopAddressRefresh();
        clearPendingDelete();
        clearTransientInputState(true);
    }

    private void clearTransientInputState(boolean hideKeypad) {
        cancelResultEdit(false);
        renamingAddressIndex = -1;
        editingAddressIndex = -1;
        if (quickLabelBar != null) {
            quickLabelBar.setVisibility(GONE);
        }
        if (addressInputBanner != null) {
            addressInputBanner.setVisibility(GONE);
        }
        if (hexView != null) {
            hexView.setJumpInputState(false, "");
            hexView.clearByteEditState();
        }
        if (structView != null) {
            structView.setFocusState(StructView.FocusField.NONE, "");
        }
        if (inputTarget == InputTarget.RESULT_VALUE
                || inputTarget == InputTarget.ADDRESS_VALUE
                || inputTarget == InputTarget.MANUAL_ADDRESS
                || inputTarget == InputTarget.HEX_JUMP_ADDRESS
                || inputTarget == InputTarget.HEX_EDIT_BYTE
                || inputTarget == InputTarget.STRUCT_ADDR
                || inputTarget == InputTarget.STRUCT_STRIDE
                || inputTarget == InputTarget.STRUCT_COUNT) {
            inputTarget = InputTarget.SEARCH_VALUE_1;
        }
        editBuf.setLength(0);
        if (hideKeypad) {
            keypadVisible = false;
        }
        syncKeypadForCurrentTarget();
        updateKeypadVisibility();
    }

    private void clearPendingDelete() {
        mainHandler.removeCallbacks(clearPendingDeleteTick);
        hasPendingDelete = false;
        pendingDeleteAddress = 0L;
    }

    public boolean isAutoRetractEnabled() {
        return autoRetractSetting;
    }

    public boolean isAutoCollapseEnabled() {
        return autoCollapseEnabled;
    }

    public int getProbeDurationMs() {
        return PROBE_DURATIONS_MS[probeDurationIdx];
    }

    public void onPassthroughStateChanged(boolean active, long durationMs) {
        this.passthroughActive = active;
        if (active) {
            long sec = Math.max(1L, durationMs / 1000L);
            this.passthroughNotice = "穿透模式运行中（" + sec + " 秒后自动恢复）";
            showFeedback("穿透模式已开启，" + sec + " 秒后自动恢复");
        }
        refreshSettingsViews();
    }

    public void onPassthroughAutoRecovered() {
        this.passthroughActive = false;
        this.passthroughNotice = "穿透模式已自动退出，悬浮球已恢复触摸";
        refreshSettingsViews();
        showFeedback("穿透模式已自动退出，悬浮球恢复触摸");
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (panelShown && autoCollapseEnabled) {
            resetAutoCollapseTimer();
        }
        return super.dispatchTouchEvent(ev);
    }

    private void resetAutoCollapseTimer() {
        mainHandler.removeCallbacks(autoCollapseTick);
        if (panelShown && autoCollapseEnabled) {
            mainHandler.postDelayed(autoCollapseTick, AUTO_COLLAPSE_IDLE_MS);
        }
    }

    private void cancelAutoCollapseTimer() {
        mainHandler.removeCallbacks(autoCollapseTick);
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        cancelActiveStepperRepeat();
        cancelAutoCollapseTimer();
        stopAddressRefresh();
        stopScanProgressPolling();
        clearPendingDelete();
        cancelProbeOnDetach(false);
    }

    public void openHexAt(long addr) {
        cancelResultEdit(false);
        renamingAddressIndex = -1;
        editingAddressIndex = -1;
        keypadVisible = false;
        setStructViewVisible(false);
        selectTabInternal(TAB_HEX, false);
        if (hexView != null) {
            hexView.jumpTo(addr);
        }
        setStatusText("Hex: " + formatAddr(addr));
    }

    public void openStructView(long addr, boolean hasAddr, int initialStride, boolean strideInferred, int initialType) {
        cancelResultEdit(false);
        renamingAddressIndex = -1;
        editingAddressIndex = -1;
        keypadVisible = false;
        if (hexView != null) {
            hexView.setJumpInputState(false, "");
            hexView.clearByteEditState();
        }
        setStructViewVisible(true);
        selectTabInternal(TAB_HEX, false);
        if (structView != null) {
            structView.setHexMode(hexMode);
            structView.openWith(addr, hasAddr, initialStride, strideInferred, initialType);
        }
        setStatusText(hasAddr ? ("结构体: " + formatAddr(addr)) : "结构体视图");
    }

    private void setStructViewVisible(boolean visible) {
        structViewActive = visible;
        if (hexView != null) {
            hexView.setVisibility(visible ? GONE : VISIBLE);
        }
        if (structView != null) {
            structView.setVisibility(visible ? VISIBLE : GONE);
            if (!visible) {
                structView.setFocusState(StructView.FocusField.NONE, "");
            }
        }
    }

    private int resolveDefaultStructStride(boolean[] outInferred) {
        if (inferredStep > 0) {
            if (outInferred != null && outInferred.length > 0) {
                outInferred[0] = true;
            }
            return inferredStep;
        }
        if (addressEntries.size() >= 3) {
            long[] addrs = new long[addressEntries.size()];
            for (int i = 0; i < addressEntries.size(); i++) {
                addrs[i] = addressEntries.get(i).address;
            }
            int step = StepInfer.infer(addrs);
            if (step > 0) {
                if (outInferred != null && outInferred.length > 0) {
                    outInferred[0] = true;
                }
                return step;
            }
        }
        if (outInferred != null && outInferred.length > 0) {
            outInferred[0] = false;
        }
        return StructView.DEFAULT_STRIDE;
    }

    private int resolveDefaultStructType() {
        if (hasActiveScan && !activeScanIsBytes) {
            return activeScanType;
        }
        int sel = currentSelectedType();
        return (sel == T_BYTES) ? Native.T_I32 : sel;
    }

    public void addAddressEntry(AddressEntry entry) {
        if (entry == null) {
            return;
        }
        for (AddressEntry existing : addressEntries) {
            if (existing.address == entry.address) {
                showFeedback("已在地址表中: " + formatAddr(entry.address));
                return;
            }
        }
        addressEntries.add(entry);
        renderAddressTable();
        if (activeTab == TAB_ADDRESSES && panelShown) {
            scheduleAddressRefresh();
        }
    }

    public List<AddressEntry> getAddressEntries() {
        return new ArrayList<>(addressEntries);
    }

    public void selectTab(int tabIndex) {
        selectTabInternal(tabIndex, true);
    }

    private void selectTabInternal(int tabIndex, boolean autoSeedHex) {
        if (tabIndex < 0 || tabIndex >= TAB_COUNT) {
            return;
        }
        boolean tabChanged = (tabIndex != activeTab);
        activeTab = tabIndex;
        Context ctx = getContext();
        for (int i = 0; i < TAB_COUNT; i++) {
            boolean selected = (i == activeTab);
            tabPages[i].setVisibility(selected ? VISIBLE : GONE);
            tabButtons[i].setTextColor(selected ? UiStyle.TEXT_PRIMARY : UiStyle.TEXT_SECONDARY);
            tabButtons[i].setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
            tabButtons[i].setBackground(UiStyle.roundedRect(
                    ctx,
                    selected ? UiStyle.ACCENT_BG : UiStyle.BG_SURFACE,
                    selected ? UiStyle.ACCENT : UiStyle.BORDER_SUBTLE,
                    1f,
                    6f
            ));
        }
        if (tabChanged) {
            cancelActiveStepperRepeat();
            clearPendingDelete();
            editBuf.setLength(0);
            keypadVisible = false;
            inputTarget = InputTarget.SEARCH_VALUE_1;
        }
        if (activeTab != TAB_SEARCH) {
            cancelResultEdit(false);
            if (inputTarget == InputTarget.SEARCH_VALUE_2 || inputTarget == InputTarget.RESULT_VALUE) {
                inputTarget = InputTarget.SEARCH_VALUE_1;
            }
        }
        if (activeTab != TAB_ADDRESSES) {
            renamingAddressIndex = -1;
            editingAddressIndex = -1;
            if (quickLabelBar != null) {
                quickLabelBar.setVisibility(GONE);
            }
            if (addressInputBanner != null) {
                addressInputBanner.setVisibility(GONE);
            }
            if (inputTarget == InputTarget.MANUAL_ADDRESS || inputTarget == InputTarget.ADDRESS_VALUE) {
                inputTarget = InputTarget.SEARCH_VALUE_1;
                editBuf.setLength(0);
            }
            stopAddressRefresh();
        } else {
            renderAddressTable();
            if (panelShown) {
                pollAddressValuesAsync();
                scheduleAddressRefresh();
            }
        }
        if (activeTab != TAB_HEX) {
            if (hexView != null) {
                hexView.setJumpInputState(false, "");
                hexView.clearByteEditState();
            }
            if (structView != null) {
                structView.setFocusState(StructView.FocusField.NONE, "");
            }
            if (inputTarget == InputTarget.HEX_JUMP_ADDRESS
                    || inputTarget == InputTarget.HEX_EDIT_BYTE
                    || inputTarget == InputTarget.STRUCT_ADDR
                    || inputTarget == InputTarget.STRUCT_STRIDE
                    || inputTarget == InputTarget.STRUCT_COUNT) {
                inputTarget = InputTarget.SEARCH_VALUE_1;
                editBuf.setLength(0);
            }
        }
        if (autoSeedHex && activeTab == TAB_HEX && !structViewActive && hexView != null && !hexView.hasTarget() && !addressEntries.isEmpty()) {
            hexView.jumpTo(addressEntries.get(0).address);
        }
        if (activeTab == TAB_SETTINGS) {
            keypadVisible = false;
        }
        syncKeypadForCurrentTarget();
        updateKeypadVisibility();
    }

    public boolean isLandscapeMode() {
        return landscapeMode;
    }

    public void updateOrientationLayout(boolean landscape) {
        if (orientationLayoutApplied && this.landscapeMode == landscape) {
            return;
        }
        this.orientationLayoutApplied = true;
        this.landscapeMode = landscape;
        Context ctx = getContext();

        applyOrientationHeaderAndTabs(ctx, landscape);
        applyOrientationBodyOrder(ctx, landscape);
        applyOrientationSearchLayout(ctx, landscape);
        applyOrientationAddressLayout(ctx, landscape);
        applyOrientationSettingsLayout(ctx, landscape);

        if (probePanel != null) {
            probePanel.setCompactLandscape(landscape);
        }
        if (hexView != null) {
            hexView.setLandscapeCompact(landscape);
        }
        if (structView != null) {
            structView.setLandscapeCompact(landscape);
        }

        if (landscape && !isSecondaryMode(selectedMode)) {
            secondaryModesExpanded = false;
        }

        syncSecondaryModesVisibility();
        updateKeypadVisibility();
        updateResponsiveLayoutMetrics();
        if (resultAdapter != null) {
            resultAdapter.notifyDataSetChanged();
        }
        if (addressAdapter != null) {
            addressAdapter.notifyDataSetChanged();
        }
        refreshSettingsViews();
    }

    private void applyOrientationHeaderAndTabs(Context ctx, boolean landscape) {
        if (tabBar.getParent() instanceof ViewGroup) {
            ((ViewGroup) tabBar.getParent()).removeView(tabBar);
        }

        if (landscape) {
            int hPad = UiStyle.dpInt(ctx, 8f);
            int vPad = UiStyle.dpInt(ctx, 2f);
            headerBar.setPadding(hPad, vPad, hPad, vPad);

            titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            LayoutParams titleLp = (LayoutParams) titleView.getLayoutParams();
            titleLp.rightMargin = UiStyle.dpInt(ctx, 6f);
            titleView.setLayoutParams(titleLp);

            // Inline compact tabs directly inside the 36dp header bar (saves ~70dp vertical height)
            LayoutParams tabBarLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            tabBarLp.bottomMargin = 0;
            tabBarLp.rightMargin = UiStyle.dpInt(ctx, 6f);
            headerBar.addView(tabBar, 1, tabBarLp);

            int tabH = UiStyle.dpInt(ctx, 32f);
            int tabPadH = UiStyle.dpInt(ctx, 10f);
            int tabPadV = UiStyle.dpInt(ctx, 2f);
            int tabGap = UiStyle.dpInt(ctx, 3f);
            for (int i = 0; i < TAB_COUNT; i++) {
                TextView tab = tabButtons[i];
                tab.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
                tab.setMinHeight(tabH);
                tab.setPadding(tabPadH, tabPadV, tabPadH, tabPadV);
                LayoutParams tLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
                if (i > 0) {
                    tLp.leftMargin = tabGap;
                }
                tab.setLayoutParams(tLp);
            }

            statusPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            LayoutParams pillLp = (LayoutParams) statusPill.getLayoutParams();
            pillLp.leftMargin = UiStyle.dpInt(ctx, 4f);
            pillLp.rightMargin = UiStyle.dpInt(ctx, 6f);
            statusPill.setLayoutParams(pillLp);

            int btnH = UiStyle.dpInt(ctx, 32f);
            int btnPadH = UiStyle.dpInt(ctx, 8f);
            int btnPadV = UiStyle.dpInt(ctx, 2f);
            int btnGap = UiStyle.dpInt(ctx, 4f);

            keypadToggleBtn.setMinHeight(btnH);
            keypadToggleBtn.setPadding(btnPadH, btnPadV, btnPadH, btnPadV);
            keypadToggleBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            LayoutParams kbLp = (LayoutParams) keypadToggleBtn.getLayoutParams();
            kbLp.rightMargin = btnGap;
            keypadToggleBtn.setLayoutParams(kbLp);

            minimizeBtn.setMinHeight(btnH);
            minimizeBtn.setPadding(btnPadH, btnPadV, btnPadH, btnPadV);
            minimizeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            LayoutParams minLp = (LayoutParams) minimizeBtn.getLayoutParams();
            minLp.rightMargin = btnGap;
            minimizeBtn.setLayoutParams(minLp);

            closeBtn.setMinHeight(btnH);
            closeBtn.setMinWidth(btnH);
            closeBtn.setPadding(UiStyle.dpInt(ctx, 4f), btnPadV, UiStyle.dpInt(ctx, 4f), btnPadV);
            closeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            closeBtn.setLayoutParams(new LayoutParams(btnH, LayoutParams.WRAP_CONTENT));
        } else {
            int hPad = UiStyle.dpInt(ctx, 10f);
            int vPad = UiStyle.dpInt(ctx, 7f);
            headerBar.setPadding(hPad, vPad, hPad, vPad);

            titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            LayoutParams titleLp = (LayoutParams) titleView.getLayoutParams();
            titleLp.rightMargin = 0;
            titleView.setLayoutParams(titleLp);

            LayoutParams tabBarLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            tabBarLp.bottomMargin = UiStyle.dpInt(ctx, 6f);
            mainPane.addView(tabBar, 0, tabBarLp);

            float[] tabWeights = {0.95f, 1.3f, 0.85f, 0.85f};
            int tabH = UiStyle.dpInt(ctx, 44f);
            int tabGap = UiStyle.dpInt(ctx, 4f);
            for (int i = 0; i < TAB_COUNT; i++) {
                TextView tab = tabButtons[i];
                tab.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                tab.setMinHeight(tabH);
                tab.setPadding(0, 0, 0, 0);
                LayoutParams tLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, tabWeights[i]);
                if (i > 0) {
                    tLp.leftMargin = tabGap;
                }
                tab.setLayoutParams(tLp);
            }

            statusPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            LayoutParams pillLp = (LayoutParams) statusPill.getLayoutParams();
            pillLp.leftMargin = UiStyle.dpInt(ctx, 8f);
            pillLp.rightMargin = 0;
            statusPill.setLayoutParams(pillLp);

            int btnH = UiStyle.dpInt(ctx, 44f);
            int btnPadH = UiStyle.dpInt(ctx, 10f);
            int btnPadV = UiStyle.dpInt(ctx, 6f);
            int btnGap = UiStyle.dpInt(ctx, 6f);

            keypadToggleBtn.setMinHeight(btnH);
            keypadToggleBtn.setPadding(btnPadH, btnPadV, btnPadH, btnPadV);
            keypadToggleBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            LayoutParams kbLp = (LayoutParams) keypadToggleBtn.getLayoutParams();
            kbLp.rightMargin = btnGap;
            keypadToggleBtn.setLayoutParams(kbLp);

            minimizeBtn.setMinHeight(btnH);
            minimizeBtn.setPadding(btnPadH, btnPadV, btnPadH, btnPadV);
            minimizeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            LayoutParams minLp = (LayoutParams) minimizeBtn.getLayoutParams();
            minLp.rightMargin = btnGap;
            minimizeBtn.setLayoutParams(minLp);

            closeBtn.setMinHeight(btnH);
            closeBtn.setMinWidth(btnH);
            closeBtn.setPadding(btnPadH, btnPadV, btnPadH, btnPadV);
            closeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            closeBtn.setLayoutParams(new LayoutParams(btnH, LayoutParams.WRAP_CONTENT));
        }
    }

    private void applyOrientationBodyOrder(Context ctx, boolean landscape) {
        if (landscape) {
            int padH = UiStyle.dpInt(ctx, 6f);
            int padV = UiStyle.dpInt(ctx, 4f);
            bodyContainer.setPadding(padH, padV, padH, padV);
            bodyContainer.setOrientation(HORIZONTAL);

            // In landscape: Left = keypadHost (when open), Right = mainPane (results/list stay visible!)
            if (bodyContainer.getChildAt(0) != keypadHost) {
                bodyContainer.removeView(keypadHost);
                bodyContainer.addView(keypadHost, 0);
            }
            int kbWidth = computeLandscapeKeypadWidthPx();
            LayoutParams kbLp = new LayoutParams(kbWidth, LayoutParams.MATCH_PARENT);
            kbLp.rightMargin = UiStyle.dpInt(ctx, 6f);
            kbLp.leftMargin = 0;
            kbLp.topMargin = 0;
            keypadHost.setLayoutParams(kbLp);

            LayoutParams mainLp = new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f);
            mainPane.setLayoutParams(mainLp);

            LayoutParams probeLp = (LayoutParams) probeScrollHost.getLayoutParams();
            if (probeLp != null) {
                probeLp.bottomMargin = UiStyle.dpInt(ctx, 4f);
                probeScrollHost.setLayoutParams(probeLp);
            }
        } else {
            int bodyPad = UiStyle.dpInt(ctx, 8f);
            bodyContainer.setPadding(bodyPad, bodyPad, bodyPad, bodyPad);
            bodyContainer.setOrientation(VERTICAL);

            // In portrait: Top = mainPane, Bottom = keypadHost
            if (bodyContainer.getChildAt(0) != mainPane) {
                bodyContainer.removeView(mainPane);
                bodyContainer.addView(mainPane, 0);
            }
            LayoutParams mainLp = new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f);
            mainPane.setLayoutParams(mainLp);

            LayoutParams kbLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            kbLp.leftMargin = 0;
            kbLp.rightMargin = 0;
            kbLp.topMargin = UiStyle.dpInt(ctx, 8f);
            keypadHost.setLayoutParams(kbLp);

            LayoutParams probeLp = (LayoutParams) probeScrollHost.getLayoutParams();
            if (probeLp != null) {
                probeLp.bottomMargin = UiStyle.dpInt(ctx, 6f);
                probeScrollHost.setLayoutParams(probeLp);
            }
        }
    }

    private void applyOrientationSearchLayout(Context ctx, boolean landscape) {
        if (searchPageRoot == null || searchControlsScroll == null || searchResultsPane == null) {
            return;
        }
        int gap4 = UiStyle.dpInt(ctx, 4f);
        if (landscape) {
            searchPageRoot.setOrientation(HORIZONTAL);
            int leftW = computeLandscapeLeftControlWidthPx();
            LayoutParams ctrlLp = new LayoutParams(leftW, LayoutParams.MATCH_PARENT);
            ctrlLp.rightMargin = UiStyle.dpInt(ctx, 6f);
            searchControlsScroll.setLayoutParams(ctrlLp);
            searchResultsPane.setLayoutParams(new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));

            // Compact left controls so everything fits inside ~310dp without scrolling/clipping
            int chipH = UiStyle.dpInt(ctx, 32f);
            int chipPadV = UiStyle.dpInt(ctx, 2f);
            for (TextView chip : typeChips) {
                if (chip != null) {
                    chip.setMinHeight(chipH);
                    chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
                    chip.setPadding(UiStyle.dpInt(ctx, 1f), chipPadV, UiStyle.dpInt(ctx, 1f), chipPadV);
                }
            }
            for (TextView chip : primaryModeChips) {
                if (chip != null) {
                    chip.setMinHeight(chipH);
                    chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
                    chip.setPadding(UiStyle.dpInt(ctx, 1f), chipPadV, UiStyle.dpInt(ctx, 1f), chipPadV);
                }
            }
            if (moreModesBtn != null) {
                moreModesBtn.setMinHeight(chipH);
                moreModesBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
                moreModesBtn.setPadding(UiStyle.dpInt(ctx, 1f), chipPadV, UiStyle.dpInt(ctx, 1f), chipPadV);
            }
            for (TextView chip : secondaryModeChips) {
                if (chip != null) {
                    chip.setMinHeight(chipH);
                    chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
                    chip.setPadding(UiStyle.dpInt(ctx, 1f), chipPadV, UiStyle.dpInt(ctx, 1f), chipPadV);
                }
            }

            int inH = UiStyle.dpInt(ctx, 38f);
            valueDisplayView.setMinHeight(inH);
            valueDisplayView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            value2DisplayView.setMinHeight(inH);
            value2DisplayView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            hexToggleBtn.setMinHeight(inH);
            hexToggleBtn.setMinWidth(UiStyle.dpInt(ctx, 40f));
            hexToggleBtn.setPadding(UiStyle.dpInt(ctx, 7f), UiStyle.dpInt(ctx, 3f),
                    UiStyle.dpInt(ctx, 7f), UiStyle.dpInt(ctx, 3f));

            // 2-row action button layout in left column so no button text ever wraps or clips
            reparentView(undoScanBtn, searchActionRow2, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
            LayoutParams alLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.1f);
            alLp.leftMargin = gap4;
            reparentView(alignBtn, searchActionRow2, alLp);
            LayoutParams clrLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.9f);
            clrLp.leftMargin = gap4;
            reparentView(clearScanBtn, searchActionRow2, clrLp);
            searchActionRow2.setVisibility(VISIBLE);

            firstScanBtn.setLayoutParams(new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
            LayoutParams nLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
            nLp.leftMargin = gap4;
            nextScanBtn.setLayoutParams(nLp);

            int actH1 = UiStyle.dpInt(ctx, 38f);
            int actH2 = UiStyle.dpInt(ctx, 34f);
            int actPadH = UiStyle.dpInt(ctx, 4f);
            int actPadV = UiStyle.dpInt(ctx, 3f);
            firstScanBtn.setMinHeight(actH1);
            firstScanBtn.setPadding(actPadH, actPadV, actPadH, actPadV);
            nextScanBtn.setMinHeight(actH1);
            nextScanBtn.setPadding(actPadH, actPadV, actPadH, actPadV);
            undoScanBtn.setMinHeight(actH2);
            undoScanBtn.setPadding(actPadH, actPadV, actPadH, actPadV);
            alignBtn.setMinHeight(actH2);
            alignBtn.setPadding(actPadH, actPadV, actPadH, actPadV);
            clearScanBtn.setMinHeight(actH2);
            clearScanBtn.setPadding(actPadH, actPadV, actPadH, actPadV);

            if (scanCancelBtn != null) {
                scanCancelBtn.setMinHeight(UiStyle.dpInt(ctx, 32f));
                scanCancelBtn.setPadding(UiStyle.dpInt(ctx, 10f), UiStyle.dpInt(ctx, 3f),
                        UiStyle.dpInt(ctx, 10f), UiStyle.dpInt(ctx, 3f));
            }
            if (refreshVisibleBtn != null) {
                refreshVisibleBtn.setMinHeight(UiStyle.dpInt(ctx, 30f));
                refreshVisibleBtn.setPadding(UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 2f),
                        UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 2f));
            }
        } else {
            searchPageRoot.setOrientation(VERTICAL);
            LayoutParams ctrlLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            ctrlLp.rightMargin = 0;
            searchControlsScroll.setLayoutParams(ctrlLp);
            searchResultsPane.setLayoutParams(new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

            int chipH = UiStyle.dpInt(ctx, 36f);
            int chipPadV = UiStyle.dpInt(ctx, 5f);
            for (TextView chip : typeChips) {
                if (chip != null) {
                    chip.setMinHeight(chipH);
                    chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
                    chip.setPadding(UiStyle.dpInt(ctx, 1f), chipPadV, UiStyle.dpInt(ctx, 1f), chipPadV);
                }
            }
            for (TextView chip : primaryModeChips) {
                if (chip != null) {
                    chip.setMinHeight(chipH);
                    chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
                    chip.setPadding(UiStyle.dpInt(ctx, 2f), chipPadV, UiStyle.dpInt(ctx, 2f), chipPadV);
                }
            }
            if (moreModesBtn != null) {
                moreModesBtn.setMinHeight(chipH);
                moreModesBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
                moreModesBtn.setPadding(UiStyle.dpInt(ctx, 2f), chipPadV, UiStyle.dpInt(ctx, 2f), chipPadV);
            }
            for (TextView chip : secondaryModeChips) {
                if (chip != null) {
                    chip.setMinHeight(chipH);
                    chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
                    chip.setPadding(UiStyle.dpInt(ctx, 2f), chipPadV, UiStyle.dpInt(ctx, 2f), chipPadV);
                }
            }

            int inH = UiStyle.dpInt(ctx, 44f);
            valueDisplayView.setMinHeight(inH);
            valueDisplayView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            value2DisplayView.setMinHeight(inH);
            value2DisplayView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            hexToggleBtn.setMinHeight(inH);
            hexToggleBtn.setMinWidth(inH);
            hexToggleBtn.setPadding(UiStyle.dpInt(ctx, 10f), UiStyle.dpInt(ctx, 6f),
                    UiStyle.dpInt(ctx, 10f), UiStyle.dpInt(ctx, 6f));

            // Portrait: single 5-button actionRow
            firstScanBtn.setLayoutParams(new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.25f));
            LayoutParams nLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.25f);
            nLp.leftMargin = gap4;
            nextScanBtn.setLayoutParams(nLp);

            LayoutParams undoLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.8f);
            undoLp.leftMargin = gap4;
            reparentView(undoScanBtn, searchActionRow1, undoLp);
            LayoutParams alLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.9f);
            alLp.leftMargin = gap4;
            reparentView(alignBtn, searchActionRow1, alLp);
            LayoutParams clrLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.75f);
            clrLp.leftMargin = gap4;
            reparentView(clearScanBtn, searchActionRow1, clrLp);
            searchActionRow2.setVisibility(GONE);

            int actH = UiStyle.dpInt(ctx, 44f);
            int actPadH = UiStyle.dpInt(ctx, 4f);
            int actPadV = UiStyle.dpInt(ctx, 6f);
            firstScanBtn.setMinHeight(actH);
            firstScanBtn.setPadding(actPadH, actPadV, actPadH, actPadV);
            nextScanBtn.setMinHeight(actH);
            nextScanBtn.setPadding(actPadH, actPadV, actPadH, actPadV);
            undoScanBtn.setMinHeight(actH);
            undoScanBtn.setPadding(actPadH, actPadV, actPadH, actPadV);
            alignBtn.setMinHeight(actH);
            alignBtn.setPadding(actPadH, actPadV, actPadH, actPadV);
            clearScanBtn.setMinHeight(actH);
            clearScanBtn.setPadding(actPadH, actPadV, actPadH, actPadV);

            if (scanCancelBtn != null) {
                scanCancelBtn.setMinHeight(actH);
                scanCancelBtn.setPadding(UiStyle.dpInt(ctx, 12f), UiStyle.dpInt(ctx, 6f),
                        UiStyle.dpInt(ctx, 12f), UiStyle.dpInt(ctx, 6f));
            }
            if (refreshVisibleBtn != null) {
                refreshVisibleBtn.setMinHeight(UiStyle.dpInt(ctx, 40f));
                refreshVisibleBtn.setPadding(UiStyle.dpInt(ctx, 10f), UiStyle.dpInt(ctx, 6f),
                        UiStyle.dpInt(ctx, 10f), UiStyle.dpInt(ctx, 6f));
            }
        }
    }

    private void applyOrientationAddressLayout(Context ctx, boolean landscape) {
        if (addressPageRoot == null || addressControlsScroll == null || addressListPane == null) {
            return;
        }
        int gap4 = UiStyle.dpInt(ctx, 4f);
        int gap5 = UiStyle.dpInt(ctx, 5f);
        if (landscape) {
            addressPageRoot.setOrientation(HORIZONTAL);
            int sideW = UiStyle.dpInt(ctx, 212f);
            LayoutParams ctrlLp = new LayoutParams(sideW, LayoutParams.MATCH_PARENT);
            ctrlLp.rightMargin = UiStyle.dpInt(ctx, 6f);
            addressControlsScroll.setLayoutParams(ctrlLp);
            addressListPane.setLayoutParams(new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));

            // Left sidebar stacked/paired rows: [+添加地址], [恢复全部|清空], [结构体], [存快照|读快照]
            int btnH1 = UiStyle.dpInt(ctx, 36f);
            int btnH2 = UiStyle.dpInt(ctx, 34f);
            int padH = UiStyle.dpInt(ctx, 6f);
            int padV = UiStyle.dpInt(ctx, 3f);

            addManualBtn.setMinHeight(btnH1);
            addManualBtn.setPadding(padH, padV, padH, padV);
            addManualBtn.setLayoutParams(new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

            unfreezeAllBtn.setMinHeight(btnH1);
            unfreezeAllBtn.setPadding(padH, padV, padH, padV);
            reparentView(unfreezeAllBtn, addressToolbarRow2, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.25f));
            clearAddrBtn.setMinHeight(btnH1);
            clearAddrBtn.setPadding(padH, padV, padH, padV);
            LayoutParams clLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.75f);
            clLp.leftMargin = gap4;
            reparentView(clearAddrBtn, addressToolbarRow2, clLp);
            addressToolbarRow2.setVisibility(VISIBLE);

            structEntryBtn.setMinHeight(btnH2);
            structEntryBtn.setPadding(padH, padV, padH, padV);
            structEntryBtn.setLayoutParams(new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

            snapSaveBtn.setMinHeight(btnH2);
            snapSaveBtn.setPadding(padH, padV, padH, padV);
            reparentView(snapSaveBtn, addressToolsRow2, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
            snapLoadBtn.setMinHeight(btnH2);
            snapLoadBtn.setPadding(padH, padV, padH, padV);
            LayoutParams slLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
            slLp.leftMargin = gap4;
            reparentView(snapLoadBtn, addressToolsRow2, slLp);
            addressToolsRow2.setVisibility(VISIBLE);

            addressStatusView.setSingleLine(false);
            addressStatusView.setMaxLines(2);

            // Split quick-label chips into 2 neat rows of 3 in the 212dp sidebar
            quickLabelBar.setOrientation(VERTICAL);
            for (int i = 0; i < QUICK_LABELS.length; i++) {
                LinearLayout targetRow = (i < 3) ? quickLabelRow1 : quickLabelRow2;
                LayoutParams cLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
                if (i % 3 > 0) {
                    cLp.leftMargin = gap4;
                }
                reparentView(quickLabelChips[i], targetRow, cLp);
            }
            LayoutParams xLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            xLp.leftMargin = gap4;
            reparentView(closeQuickLabelBtn, quickLabelRow2, xLp);
            quickLabelRow2.setVisibility(VISIBLE);
        } else {
            addressPageRoot.setOrientation(VERTICAL);
            LayoutParams ctrlLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            ctrlLp.rightMargin = 0;
            addressControlsScroll.setLayoutParams(ctrlLp);
            addressListPane.setLayoutParams(new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

            int btnH1 = UiStyle.dpInt(ctx, 44f);
            int btnH2 = UiStyle.dpInt(ctx, 40f);
            int padH = UiStyle.dpInt(ctx, 10f);
            int padV = UiStyle.dpInt(ctx, 6f);

            addManualBtn.setMinHeight(btnH1);
            addManualBtn.setPadding(padH, padV, padH, padV);
            addManualBtn.setLayoutParams(new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.2f));

            unfreezeAllBtn.setMinHeight(btnH1);
            unfreezeAllBtn.setPadding(padH, padV, padH, padV);
            LayoutParams ufLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
            ufLp.leftMargin = gap5;
            reparentView(unfreezeAllBtn, addressToolbarRow1, ufLp);

            clearAddrBtn.setMinHeight(btnH1);
            clearAddrBtn.setPadding(padH, padV, padH, padV);
            LayoutParams clLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.7f);
            clLp.leftMargin = gap5;
            reparentView(clearAddrBtn, addressToolbarRow1, clLp);
            addressToolbarRow2.setVisibility(GONE);

            structEntryBtn.setMinHeight(btnH2);
            structEntryBtn.setPadding(padH, padV, padH, padV);
            structEntryBtn.setLayoutParams(new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

            snapSaveBtn.setMinHeight(btnH2);
            snapSaveBtn.setPadding(padH, padV, padH, padV);
            LayoutParams ssLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
            ssLp.leftMargin = gap5;
            reparentView(snapSaveBtn, addressToolsRow1, ssLp);

            snapLoadBtn.setMinHeight(btnH2);
            snapLoadBtn.setPadding(padH, padV, padH, padV);
            LayoutParams slLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
            slLp.leftMargin = gap5;
            reparentView(snapLoadBtn, addressToolsRow1, slLp);
            addressToolsRow2.setVisibility(GONE);

            addressStatusView.setSingleLine(true);

            quickLabelBar.setOrientation(HORIZONTAL);
            for (int i = 0; i < QUICK_LABELS.length; i++) {
                LayoutParams cLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
                if (i > 0) {
                    cLp.leftMargin = gap4;
                }
                reparentView(quickLabelChips[i], quickLabelRow1, cLp);
            }
            LayoutParams xLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            xLp.leftMargin = gap4;
            reparentView(closeQuickLabelBtn, quickLabelRow1, xLp);
            quickLabelRow2.setVisibility(GONE);
        }
    }

    private void applyOrientationSettingsLayout(Context ctx, boolean landscape) {
        if (settingsColumnsHost == null || settingsColLeft == null || settingsColRight == null) {
            return;
        }
        if (landscape) {
            settingsColumnsHost.setOrientation(HORIZONTAL);
            settingsColLeft.setLayoutParams(new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
            LayoutParams rLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
            rLp.leftMargin = UiStyle.dpInt(ctx, 8f);
            settingsColRight.setLayoutParams(rLp);

            int rowMinH = UiStyle.dpInt(ctx, 36f);
            int padH = UiStyle.dpInt(ctx, 9f);
            int padV = UiStyle.dpInt(ctx, 4f);
            for (LinearLayout row : settingsRowViews) {
                row.setMinimumHeight(rowMinH);
                row.setPadding(padH, padV, padH, padV);
                LayoutParams lp = (LayoutParams) row.getLayoutParams();
                if (lp != null) {
                    lp.bottomMargin = UiStyle.dpInt(ctx, 4f);
                    row.setLayoutParams(lp);
                }
            }
            if (settingsRestoreAllBtn != null) {
                settingsRestoreAllBtn.setMinHeight(UiStyle.dpInt(ctx, 36f));
                settingsRestoreAllBtn.setPadding(padH, padV, padH, padV);
                LayoutParams raLp = (LayoutParams) settingsRestoreAllBtn.getLayoutParams();
                if (raLp != null) {
                    raLp.bottomMargin = UiStyle.dpInt(ctx, 5f);
                    settingsRestoreAllBtn.setLayoutParams(raLp);
                }
            }
        } else {
            settingsColumnsHost.setOrientation(VERTICAL);
            settingsColLeft.setLayoutParams(new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
            LayoutParams rLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            rLp.leftMargin = 0;
            settingsColRight.setLayoutParams(rLp);

            int rowMinH = UiStyle.dpInt(ctx, 44f);
            int padH = UiStyle.dpInt(ctx, 10f);
            int padV = UiStyle.dpInt(ctx, 6f);
            for (LinearLayout row : settingsRowViews) {
                row.setMinimumHeight(rowMinH);
                row.setPadding(padH, padV, padH, padV);
                LayoutParams lp = (LayoutParams) row.getLayoutParams();
                if (lp != null) {
                    lp.bottomMargin = UiStyle.dpInt(ctx, 5f);
                    row.setLayoutParams(lp);
                }
            }
            if (settingsRestoreAllBtn != null) {
                settingsRestoreAllBtn.setMinHeight(UiStyle.dpInt(ctx, 40f));
                settingsRestoreAllBtn.setPadding(padH, padV, padH, padV);
                LayoutParams raLp = (LayoutParams) settingsRestoreAllBtn.getLayoutParams();
                if (raLp != null) {
                    raLp.bottomMargin = UiStyle.dpInt(ctx, 8f);
                    settingsRestoreAllBtn.setLayoutParams(raLp);
                }
            }
        }
    }

    private static void reparentView(View child, ViewGroup targetParent, ViewGroup.LayoutParams lp) {
        if (child == null || targetParent == null) {
            return;
        }
        if (child.getParent() instanceof ViewGroup) {
            ((ViewGroup) child.getParent()).removeView(child);
        }
        targetParent.addView(child, lp);
    }

    private int computeLandscapeLeftControlWidthPx() {
        Context ctx = getContext();
        int panelW = getWidth();
        if (panelW <= 0) {
            panelW = ctx.getResources().getDisplayMetrics().widthPixels;
        }
        int minCtrlW = UiStyle.dpInt(ctx, 270f);
        int maxCtrlW = UiStyle.dpInt(ctx, 336f);
        int proportional = Math.round(panelW * 0.42f);
        int maxAllowByRight = Math.max(minCtrlW, panelW - UiStyle.dpInt(ctx, 330f));
        return Math.max(minCtrlW, Math.min(Math.min(maxCtrlW, maxAllowByRight), proportional));
    }

    private int computeLandscapeKeypadWidthPx() {
        Context ctx = getContext();
        int panelW = getWidth();
        if (panelW <= 0) {
            panelW = ctx.getResources().getDisplayMetrics().widthPixels;
        }
        int maxKbW = UiStyle.dpInt(ctx, 336f);
        int minKbW = UiStyle.dpInt(ctx, 240f);
        int proportional = Math.round(panelW * 0.42f);
        // Never leave right results/hex pane narrower than 300dp when possible
        int maxAllowByMain = Math.max(minKbW, panelW - UiStyle.dpInt(ctx, 300f));
        return Math.max(minKbW, Math.min(Math.min(maxKbW, maxAllowByMain), proportional));
    }

    private void syncLandscapeColumnsForKeypad() {
        boolean showLandKb = landscapeMode && keypadVisible && (activeTab != TAB_SETTINGS);
        landscapeKeypadBanner.setVisibility(showLandKb ? VISIBLE : GONE);
        if (searchControlsScroll != null) {
            searchControlsScroll.setVisibility((landscapeMode && showLandKb && activeTab == TAB_SEARCH) ? GONE : VISIBLE);
        }
        if (addressControlsScroll != null) {
            addressControlsScroll.setVisibility((landscapeMode && showLandKb && activeTab == TAB_ADDRESSES) ? GONE : VISIBLE);
        }
    }

    private void updateResponsiveLayoutMetrics() {
        Context ctx = getContext();
        int panelH = getHeight();
        if (panelH <= 0) {
            panelH = ctx.getResources().getDisplayMetrics().heightPixels;
        }
        int headerH = (headerBar != null && headerBar.getHeight() > 0)
                ? headerBar.getHeight()
                : UiStyle.dpInt(ctx, landscapeMode ? 36f : 58f);
        int tabH = landscapeMode
                ? 0
                : ((tabBar != null && tabBar.getHeight() > 0)
                    ? tabBar.getHeight() + UiStyle.dpInt(ctx, 6f)
                    : UiStyle.dpInt(ctx, 50f));
        int bodyPadV = UiStyle.dpInt(ctx, landscapeMode ? 8f : 16f);
        int availBodyH = Math.max(UiStyle.dpInt(ctx, 180f), panelH - headerH - bodyPadV);

        boolean probeShown = (probeScrollHost != null && probeScrollHost.getVisibility() == VISIBLE);
        int probeReservedH = 0;
        if (probeScrollHost != null) {
            if (probeShown) {
                float probeRatio = landscapeMode ? 0.32f : (keypadVisible ? 0.24f : 0.34f);
                int maxProbeH = Math.max(UiStyle.dpInt(ctx, 76f), Math.round(availBodyH * probeRatio));
                probeScrollHost.setMaxHeightPx(maxProbeH);
                int measuredProbe = probeScrollHost.getHeight();
                probeReservedH = (measuredProbe > 0 ? Math.min(measuredProbe, maxProbeH) : maxProbeH)
                        + UiStyle.dpInt(ctx, landscapeMode ? 4f : 6f);
            } else {
                probeScrollHost.setMaxHeightPx(0);
            }
        }

        int smallPortraitThreshold = UiStyle.dpInt(ctx, 640f);
        boolean isSmallPortrait = !landscapeMode && panelH < smallPortraitThreshold;
        int minListPx = UiStyle.dpInt(ctx, 96f);

        if (landscapeMode) {
            ViewGroup.LayoutParams rawKbLp = keypadHost.getLayoutParams();
            if (rawKbLp instanceof LayoutParams) {
                int targetW = computeLandscapeKeypadWidthPx();
                if (rawKbLp.width != targetW) {
                    rawKbLp.width = targetW;
                    keypadHost.setLayoutParams(rawKbLp);
                }
            }
            if (searchControlsScroll != null && searchControlsScroll.getLayoutParams() instanceof LayoutParams) {
                LayoutParams ctrlLp = (LayoutParams) searchControlsScroll.getLayoutParams();
                int targetCtrlW = computeLandscapeLeftControlWidthPx();
                if (ctrlLp.width != targetCtrlW) {
                    ctrlLp.width = targetCtrlW;
                    searchControlsScroll.setLayoutParams(ctrlLp);
                }
                // Left column owns full vertical height in two-column landscape mode
                searchControlsScroll.setMaxHeightPx(0);
            }
            if (addressControlsScroll != null) {
                addressControlsScroll.setMaxHeightPx(0);
            }
            int bannerH = (landscapeKeypadBanner.getVisibility() == VISIBLE)
                    ? ((landscapeKeypadBanner.getHeight() > 0 ? landscapeKeypadBanner.getHeight() : UiStyle.dpInt(ctx, 30f))
                        + UiStyle.dpInt(ctx, 3f))
                    : 0;
            int landKbH = Math.max(UiStyle.dpInt(ctx, 180f), availBodyH - bannerH);
            keypadScroll.setMaxHeightPx(landKbH);
            keypad.configureLandscapeLayout(landKbH);
            return;
        }

        if (keypadVisible && activeTab != TAB_SETTINGS) {
            if (secondaryModesExpanded && !isSecondaryMode(selectedMode)) {
                secondaryModesExpanded = false;
                syncSecondaryModesVisibility();
            }
            float kbRatio = isSmallPortrait ? 0.43f : 0.44f;
            int maxKbH = Math.max(UiStyle.dpInt(ctx, 204f), Math.round(availBodyH * kbRatio));
            keypadScroll.setMaxHeightPx(maxKbH);
            keypad.configureLayout(isSmallPortrait, maxKbH);
            if (searchControlsScroll != null) {
                int kbGap = UiStyle.dpInt(ctx, 8f);
                int maxCtrl = Math.max(UiStyle.dpInt(ctx, 92f),
                        availBodyH - tabH - probeReservedH - maxKbH - kbGap - minListPx);
                searchControlsScroll.setMaxHeightPx(maxCtrl);
            }
        } else {
            keypadScroll.setMaxHeightPx(0);
            keypad.configureLayout(isSmallPortrait, 0);
            if (searchControlsScroll != null) {
                int maxCtrl = Math.max(UiStyle.dpInt(ctx, 120f), availBodyH - tabH - probeReservedH - minListPx);
                searchControlsScroll.setMaxHeightPx(maxCtrl);
            }
        }
    }

    @Override
    protected void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        updateOrientationLayout(newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && h > 0) {
            boolean isLand = w > h;
            if (isLand != landscapeMode) {
                post(() -> updateOrientationLayout(isLand));
            } else {
                post(this::updateResponsiveLayoutMetrics);
            }
        }
    }

    /* =========================================================================
       Search Page (Tab 0) — Pure-code UI + JNI wiring
       ========================================================================= */

    private View buildSearchPage(Context ctx) {
        searchPageRoot = new LinearLayout(ctx);
        LinearLayout page = searchPageRoot;
        page.setOrientation(VERTICAL);

        int gap4 = UiStyle.dpInt(ctx, 4f);
        int gap5 = UiStyle.dpInt(ctx, 5f);

        // Scrollable controls wrapper: Top in portrait, Left column in landscape (hidden when keypad is open in landscape)
        searchControlsScroll = new MaxHeightScrollView(ctx);
        LinearLayout controlsBox = new LinearLayout(ctx);
        controlsBox.setOrientation(VERTICAL);
        searchControlsScroll.addView(controlsBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        page.addView(searchControlsScroll, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        // Row 1: Type selection chips (i8 / i16 / i32 / i64 / f32 / f64 / Bytes)
        LinearLayout typeRow = new LinearLayout(ctx);
        typeRow.setOrientation(HORIZONTAL);
        LayoutParams typeRowLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        typeRowLp.bottomMargin = gap5;
        controlsBox.addView(typeRow, typeRowLp);

        for (int i = 0; i < VALUE_TYPE_CODES.length; i++) {
            final int idx = i;
            final boolean isBytesChip = (VALUE_TYPE_CODES[i] == T_BYTES);
            TextView chip = new TextView(ctx);
            chip.setText(safeTypeName(VALUE_TYPE_CODES[i]));
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            chip.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
            chip.setGravity(Gravity.CENTER);
            chip.setSingleLine(true);
            chip.setClickable(true);
            chip.setFocusable(false);
            chip.setMinHeight(UiStyle.dpInt(ctx, 36f));
            chip.setPadding(UiStyle.dpInt(ctx, 1f), UiStyle.dpInt(ctx, 5f), UiStyle.dpInt(ctx, 1f), UiStyle.dpInt(ctx, 5f));
            chip.setOnClickListener(v -> {
                if (scanning) {
                    return;
                }
                onTypeSelected(idx);
            });

            LayoutParams cLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, isBytesChip ? 1.35f : 1f);
            if (i > 0) {
                cLp.leftMargin = gap4;
            }
            typeRow.addView(chip, cLp);
            typeChips[i] = chip;
        }

        // Row 2: Read-only Value display box(es) + Global 0x toggle (NEVER EditText / IME)
        LinearLayout inputRow = new LinearLayout(ctx);
        inputRow.setOrientation(HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams inRowLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        inRowLp.bottomMargin = gap5;
        controlsBox.addView(inputRow, inRowLp);

        valueDisplayView = createReadOnlyValueBox(ctx);
        valueDisplayView.setOnClickListener(v -> {
            if (scanning || !searchNeedsValue1()) {
                return;
            }
            cancelResultEdit(false);
            inputTarget = InputTarget.SEARCH_VALUE_1;
            keypadVisible = true;
            syncKeypadForCurrentTarget();
            refreshInputDisplay();
            updateKeypadVisibility();
        });
        inputRow.addView(valueDisplayView, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        betweenSepView = new TextView(ctx);
        betweenSepView.setText("~");
        betweenSepView.setTextColor(UiStyle.TEXT_SECONDARY);
        betweenSepView.setTypeface(Typeface.MONOSPACE);
        betweenSepView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        betweenSepView.setGravity(Gravity.CENTER);
        betweenSepView.setVisibility(GONE);
        LayoutParams sepLp = new LayoutParams(UiStyle.dpInt(ctx, 18f), LayoutParams.WRAP_CONTENT);
        inputRow.addView(betweenSepView, sepLp);

        value2DisplayView = createReadOnlyValueBox(ctx);
        value2DisplayView.setVisibility(GONE);
        value2DisplayView.setOnClickListener(v -> {
            if (scanning || !searchNeedsValue2()) {
                return;
            }
            cancelResultEdit(false);
            inputTarget = InputTarget.SEARCH_VALUE_2;
            keypadVisible = true;
            syncKeypadForCurrentTarget();
            refreshInputDisplay();
            updateKeypadVisibility();
        });
        inputRow.addView(value2DisplayView, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        hexToggleBtn = new TextView(ctx);
        hexToggleBtn.setText("0x");
        hexToggleBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        hexToggleBtn.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        hexToggleBtn.setGravity(Gravity.CENTER);
        hexToggleBtn.setSingleLine(true);
        hexToggleBtn.setClickable(true);
        hexToggleBtn.setFocusable(false);
        hexToggleBtn.setMinHeight(UiStyle.dpInt(ctx, 44f));
        hexToggleBtn.setMinWidth(UiStyle.dpInt(ctx, 44f));
        hexToggleBtn.setPadding(UiStyle.dpInt(ctx, 10f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 10f), UiStyle.dpInt(ctx, 6f));
        hexToggleBtn.setOnClickListener(v -> {
            if (scanning) {
                return;
            }
            if (isBytesSelected()) {
                showFeedback("Bytes 模式固定十六进制（支持 ?? 通配）");
                return;
            }
            if (isFloatType(currentSelectedType())) {
                showFeedback("浮点类型 (f32/f64) 强制十进制");
                return;
            }
            setGlobalHexMode(!hexMode);
        });
        LayoutParams hexLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        hexLp.leftMargin = gap5;
        inputRow.addView(hexToggleBtn, hexLp);

        // Row 3: Primary scan modes (EXACT / CHANGED / SAME / UP / DOWN) + "更多" toggle
        LinearLayout primaryModeRow = new LinearLayout(ctx);
        primaryModeRow.setOrientation(HORIZONTAL);
        LayoutParams pmLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        pmLp.bottomMargin = gap4;
        controlsBox.addView(primaryModeRow, pmLp);

        for (int i = 0; i < PRIMARY_MODES.length; i++) {
            final int mode = PRIMARY_MODES[i];
            TextView chip = makeModeChip(ctx, modeLabel(mode));
            chip.setOnClickListener(v -> {
                if (scanning) {
                    return;
                }
                onScanModeSelected(mode);
            });
            LayoutParams cLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) {
                cLp.leftMargin = gap4;
            }
            primaryModeRow.addView(chip, cLp);
            primaryModeChips[i] = chip;
        }

        moreModesBtn = makeModeChip(ctx, "更多▾");
        moreModesBtn.setOnClickListener(v -> {
            secondaryModesExpanded = !secondaryModesExpanded;
            syncSecondaryModesVisibility();
        });
        LayoutParams moreLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.05f);
        moreLp.leftMargin = gap4;
        primaryModeRow.addView(moreModesBtn, moreLp);

        // Row 4: Secondary scan modes (UNKNOWN / GT / LT / BETWEEN / INC_BY / DEC_BY)
        secondaryModesRow = new LinearLayout(ctx);
        secondaryModesRow.setOrientation(HORIZONTAL);
        LayoutParams smLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        smLp.bottomMargin = gap5;
        controlsBox.addView(secondaryModesRow, smLp);

        for (int i = 0; i < SECONDARY_MODES.length; i++) {
            final int mode = SECONDARY_MODES[i];
            TextView chip = makeModeChip(ctx, modeLabel(mode));
            chip.setOnClickListener(v -> {
                if (scanning) {
                    return;
                }
                onScanModeSelected(mode);
            });
            LayoutParams cLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) {
                cLp.leftMargin = gap4;
            }
            secondaryModesRow.addView(chip, cLp);
            secondaryModeChips[i] = chip;
        }

        // Row 5: Action buttons (Portrait: single 5-btn row; Landscape: 2 clean rows in left column)
        searchActionRow1 = new LinearLayout(ctx);
        LinearLayout actionRow = searchActionRow1;
        actionRow.setOrientation(HORIZONTAL);
        LayoutParams actLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        actLp.bottomMargin = gap4;
        controlsBox.addView(actionRow, actLp);

        int actHPad = UiStyle.dpInt(ctx, 4f);
        int actVPad = UiStyle.dpInt(ctx, 6f);

        firstScanBtn = UiStyle.makeButton(
                ctx, "首次扫描", UiStyle.ACCENT_BG, UiStyle.ACCENT_BG_PRESSED,
                UiStyle.ACCENT, UiStyle.TEXT_PRIMARY, 11.5f, 6f
        );
        firstScanBtn.setMinHeight(UiStyle.dpInt(ctx, 44f));
        firstScanBtn.setPadding(actHPad, actVPad, actHPad, actVPad);
        firstScanBtn.setOnClickListener(v -> triggerFirstScan());
        actionRow.addView(firstScanBtn, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.25f));

        nextScanBtn = UiStyle.makeButton(
                ctx, "再次扫描", UiStyle.SUCCESS_BG, UiStyle.SUCCESS_PRESSED,
                UiStyle.SUCCESS, UiStyle.TEXT_PRIMARY, 11.5f, 6f
        );
        nextScanBtn.setMinHeight(UiStyle.dpInt(ctx, 44f));
        nextScanBtn.setPadding(actHPad, actVPad, actHPad, actVPad);
        nextScanBtn.setOnClickListener(v -> triggerNextScan());
        LayoutParams nextLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.25f);
        nextLp.leftMargin = gap4;
        actionRow.addView(nextScanBtn, nextLp);

        undoScanBtn = UiStyle.makeButton(
                ctx, "撤销", UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED,
                UiStyle.BORDER_SUBTLE, UiStyle.TEXT_PRIMARY, 11f, 6f
        );
        undoScanBtn.setMinHeight(UiStyle.dpInt(ctx, 44f));
        undoScanBtn.setPadding(actHPad, actVPad, actHPad, actVPad);
        undoScanBtn.setOnClickListener(v -> triggerUndoScan());
        LayoutParams undoLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.8f);
        undoLp.leftMargin = gap4;
        actionRow.addView(undoScanBtn, undoLp);

        alignBtn = UiStyle.makeButton(
                ctx, "对齐:" + ALIGNMENTS[alignIdx], UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED,
                UiStyle.BORDER_SUBTLE, UiStyle.TEXT_SECONDARY, 10.5f, 6f
        );
        alignBtn.setMinHeight(UiStyle.dpInt(ctx, 44f));
        alignBtn.setPadding(actHPad, actVPad, actHPad, actVPad);
        alignBtn.setOnClickListener(v -> {
            if (scanning || isBytesSelected()) {
                return;
            }
            alignIdx = (alignIdx + 1) % ALIGNMENTS.length;
            alignBtn.setText("对齐:" + ALIGNMENTS[alignIdx]);
            saveSettings(ctx);
            refreshSettingsViews();
        });
        LayoutParams alLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.9f);
        alLp.leftMargin = gap4;
        actionRow.addView(alignBtn, alLp);

        clearScanBtn = UiStyle.makeButton(
                ctx, "清空", UiStyle.DANGER_BG, UiStyle.DANGER_PRESSED,
                UiStyle.DANGER, UiStyle.TEXT_PRIMARY, 11f, 6f
        );
        clearScanBtn.setMinHeight(UiStyle.dpInt(ctx, 44f));
        clearScanBtn.setPadding(actHPad, actVPad, actHPad, actVPad);
        clearScanBtn.setOnClickListener(v -> triggerClearScan());
        LayoutParams clrLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.75f);
        clrLp.leftMargin = gap4;
        actionRow.addView(clearScanBtn, clrLp);

        // Row 5b: Secondary action row (only visible in landscape left column)
        searchActionRow2 = new LinearLayout(ctx);
        searchActionRow2.setOrientation(HORIZONTAL);
        searchActionRow2.setVisibility(GONE);
        LayoutParams act2Lp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        act2Lp.bottomMargin = gap4;
        controlsBox.addView(searchActionRow2, act2Lp);

        // Row 5.5: Scan progress bar + cancel button (visible only while scanning)
        scanProgressRow = new LinearLayout(ctx);
        scanProgressRow.setOrientation(VERTICAL);
        scanProgressRow.setBackground(UiStyle.roundedRect(ctx, UiStyle.BG_SURFACE, UiStyle.ACCENT, 1.1f, 6f));
        int progPadH = UiStyle.dpInt(ctx, 8f);
        int progPadV = UiStyle.dpInt(ctx, 5f);
        scanProgressRow.setPadding(progPadH, progPadV, progPadH, progPadV);
        scanProgressRow.setVisibility(GONE);

        LinearLayout progTopRow = new LinearLayout(ctx);
        progTopRow.setOrientation(HORIZONTAL);
        progTopRow.setGravity(Gravity.CENTER_VERTICAL);
        scanProgressRow.addView(progTopRow, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        scanProgressText = new TextView(ctx);
        scanProgressText.setText("扫描中… 0%");
        scanProgressText.setTextColor(UiStyle.ACCENT);
        scanProgressText.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        scanProgressText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        scanProgressText.setSingleLine(true);
        progTopRow.addView(scanProgressText, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        scanCancelBtn = UiStyle.makeButton(
                ctx, "取消", UiStyle.DANGER_BG, UiStyle.DANGER_PRESSED,
                UiStyle.DANGER, UiStyle.TEXT_PRIMARY, 11f, 5f
        );
        scanCancelBtn.setMinHeight(UiStyle.dpInt(ctx, 44f));
        scanCancelBtn.setPadding(UiStyle.dpInt(ctx, 12f), UiStyle.dpInt(ctx, 6f),
                UiStyle.dpInt(ctx, 12f), UiStyle.dpInt(ctx, 6f));
        scanCancelBtn.setOnClickListener(v -> triggerCancelScan());
        LayoutParams scCancelLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        scCancelLp.leftMargin = UiStyle.dpInt(ctx, 8f);
        progTopRow.addView(scanCancelBtn, scCancelLp);

        LinearLayout scanBarTrack = new LinearLayout(ctx);
        scanBarTrack.setOrientation(HORIZONTAL);
        scanBarTrack.setBackground(UiStyle.roundedRect(ctx, UiStyle.BG_INPUT, UiStyle.BORDER_SUBTLE, 0.8f, 3f));
        int barPad = UiStyle.dpInt(ctx, 1f);
        scanBarTrack.setPadding(barPad, barPad, barPad, barPad);

        scanProgressFillView = new View(ctx);
        scanProgressFillView.setBackground(UiStyle.roundedRect(ctx, UiStyle.ACCENT, 0, 0f, 2f));
        scanBarTrack.addView(scanProgressFillView, new LayoutParams(0, LayoutParams.MATCH_PARENT, 0.02f));

        scanProgressRemainView = new View(ctx);
        scanBarTrack.addView(scanProgressRemainView, new LayoutParams(0, LayoutParams.MATCH_PARENT, 0.98f));

        LayoutParams sbTrackLp = new LayoutParams(LayoutParams.MATCH_PARENT, UiStyle.dpInt(ctx, 6f));
        sbTrackLp.topMargin = UiStyle.dpInt(ctx, 4f);
        scanProgressRow.addView(scanBarTrack, sbTrackLp);

        LayoutParams spRowLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        spRowLp.bottomMargin = gap4;
        controlsBox.addView(scanProgressRow, spRowLp);

        // Right / Bottom pane: Hit count strip + inline row-edit banner + virtualized results ListView
        searchResultsPane = new LinearLayout(ctx);
        searchResultsPane.setOrientation(VERTICAL);

        // Row 6: Hit count strip ("命中 N" + F-407 step hint) + refresh visible rows button
        searchHitBar = new LinearLayout(ctx);
        LinearLayout hitBar = searchHitBar;
        hitBar.setOrientation(HORIZONTAL);
        hitBar.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams hitBarLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        hitBarLp.bottomMargin = gap4;
        searchResultsPane.addView(hitBar, hitBarLp);

        LinearLayout hitInfoWrap = new LinearLayout(ctx);
        hitInfoWrap.setOrientation(HORIZONTAL);
        hitInfoWrap.setGravity(Gravity.CENTER_VERTICAL);
        hitBar.addView(hitInfoWrap, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        hitCountView = new TextView(ctx);
        hitCountView.setText("命中 0 · 尚未扫描");
        hitCountView.setTextColor(UiStyle.TEXT_PRIMARY);
        hitCountView.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        hitCountView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        hitCountView.setSingleLine(true);
        hitCountView.setEllipsize(TextUtils.TruncateAt.END);
        hitInfoWrap.addView(hitCountView, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        stepHintView = new TextView(ctx);
        stepHintView.setText("");
        stepHintView.setTextColor(UiStyle.STEP_HINT_CYAN);
        stepHintView.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        stepHintView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        stepHintView.setSingleLine(true);
        stepHintView.setBackground(UiStyle.roundedRect(ctx, UiStyle.STEP_HINT_BG, UiStyle.STEP_HINT_CYAN, 0.8f, 4f));
        stepHintView.setPadding(UiStyle.dpInt(ctx, 5f), UiStyle.dpInt(ctx, 1f), UiStyle.dpInt(ctx, 5f), UiStyle.dpInt(ctx, 1f));
        stepHintView.setClickable(true);
        stepHintView.setFocusable(false);
        stepHintView.setOnClickListener(v -> {
            if (inferredStep <= 0) {
                return;
            }
            ResultPage page0 = pageCache.get(0);
            boolean hasAddr = (page0 != null && page0.addrs != null && page0.addrs.length > 0);
            long firstAddr = hasAddr ? page0.addrs[0] : 0L;
            openStructView(firstAddr, hasAddr, inferredStep, true, resolveDefaultStructType());
        });
        stepHintView.setVisibility(GONE);
        LayoutParams shLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        shLp.leftMargin = UiStyle.dpInt(ctx, 6f);
        hitInfoWrap.addView(stepHintView, shLp);

        refreshVisibleBtn = UiStyle.makeButton(
                ctx, "刷新值", UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED,
                UiStyle.BORDER_SUBTLE, UiStyle.TEXT_SECONDARY, 10.5f, 5f
        );
        refreshVisibleBtn.setMinHeight(UiStyle.dpInt(ctx, 40f));
        refreshVisibleBtn.setPadding(UiStyle.dpInt(ctx, 10f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 10f), UiStyle.dpInt(ctx, 6f));
        refreshVisibleBtn.setOnClickListener(v -> refreshCachedResultValues());
        LayoutParams refLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        refLp.leftMargin = gap4;
        hitBar.addView(refreshVisibleBtn, refLp);

        // Row 7: Inline row-edit banner (shown when editing a result row via embedded Keypad)
        resultEditBannerRow = new LinearLayout(ctx);
        resultEditBannerRow.setOrientation(HORIZONTAL);
        resultEditBannerRow.setGravity(Gravity.CENTER_VERTICAL);
        resultEditBannerRow.setBackground(UiStyle.roundedRect(ctx, UiStyle.BG_INPUT, UiStyle.HEX_AMBER, 1f, 6f));
        int banPad = UiStyle.dpInt(ctx, 6f);
        resultEditBannerRow.setPadding(banPad, UiStyle.dpInt(ctx, 4f), banPad, UiStyle.dpInt(ctx, 4f));
        resultEditBannerRow.setVisibility(GONE);

        resultEditBannerText = new TextView(ctx);
        resultEditBannerText.setTextColor(UiStyle.HEX_AMBER);
        resultEditBannerText.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        resultEditBannerText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        resultEditBannerText.setSingleLine(true);
        resultEditBannerRow.addView(resultEditBannerText, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView cancelEditBtn = UiStyle.makeButton(
                ctx, "取消", UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED,
                UiStyle.BORDER_SUBTLE, UiStyle.TEXT_SECONDARY, 10.5f, 4f
        );
        cancelEditBtn.setMinHeight(UiStyle.dpInt(ctx, 40f));
        cancelEditBtn.setPadding(UiStyle.dpInt(ctx, 10f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 10f), UiStyle.dpInt(ctx, 6f));
        cancelEditBtn.setOnClickListener(v -> cancelResultEdit(true));
        LayoutParams ceLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        ceLp.leftMargin = gap4;
        resultEditBannerRow.addView(cancelEditBtn, ceLp);

        LayoutParams editBannerLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        editBannerLp.bottomMargin = gap4;
        searchResultsPane.addView(resultEditBannerRow, editBannerLp);

        // Row 8: Virtualized result ListView (zero AndroidX dependency, full ViewHolder recycling)
        FrameLayout listHost = new FrameLayout(ctx);
        listHost.setBackground(UiStyle.roundedRect(ctx, UiStyle.BG_INPUT, UiStyle.BORDER_SUBTLE, 1f, 6f));
        int lPad = UiStyle.dpInt(ctx, 5f);
        listHost.setPadding(lPad, lPad, lPad, lPad);
        listHost.setMinimumHeight(UiStyle.dpInt(ctx, 88f));

        resultsListView = new ListView(ctx);
        resultsListView.setDivider(new ColorDrawable(0));
        resultsListView.setDividerHeight(UiStyle.dpInt(ctx, 4f));
        resultsListView.setSelector(new ColorDrawable(0));
        resultsListView.setCacheColorHint(0);
        resultsListView.setScrollingCacheEnabled(false);
        resultsListView.setFocusable(false);
        resultsListView.setFocusableInTouchMode(false);
        resultAdapter = new SearchResultAdapter();
        resultsListView.setAdapter(resultAdapter);
        resultsListView.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(AbsListView view, int scrollState) {
            }

            @Override
            public void onScroll(AbsListView view, int firstVisibleItem, int visibleItemCount, int totalItemCount) {
                int firstP = Math.max(0, firstVisibleItem / PAGE_SIZE);
                int lastItem = Math.max(firstVisibleItem, firstVisibleItem + Math.max(0, visibleItemCount - 1));
                int lastP = Math.max(firstP, lastItem / PAGE_SIZE);
                visibleFirstPage = firstP;
                visibleLastPage = lastP;
            }
        });
        listHost.addView(resultsListView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

        resultsEmptyView = new TextView(ctx);
        resultsEmptyView.setText("点击上方输入框用自绘键盘输入数值，再点「首次扫描」");
        resultsEmptyView.setTextColor(UiStyle.TEXT_MUTED);
        resultsEmptyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        resultsEmptyView.setGravity(Gravity.CENTER);
        resultsEmptyView.setPadding(UiStyle.dpInt(ctx, 10f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 10f), UiStyle.dpInt(ctx, 6f));
        listHost.addView(resultsEmptyView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

        searchResultsPane.addView(listHost, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));
        page.addView(searchResultsPane, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));
        return page;
    }

    private TextView createReadOnlyValueBox(Context ctx) {
        TextView tv = new TextView(ctx);
        tv.setTextColor(UiStyle.TEXT_PRIMARY);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tv.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        tv.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        tv.setSingleLine(true);
        tv.setClickable(true);
        tv.setFocusable(false);
        tv.setMinHeight(UiStyle.dpInt(ctx, 44f));
        int inPad = UiStyle.dpInt(ctx, 9f);
        tv.setPadding(inPad, UiStyle.dpInt(ctx, 6f), inPad, UiStyle.dpInt(ctx, 6f));
        return tv;
    }

    private TextView makeModeChip(Context ctx, String label) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setClickable(true);
        tv.setFocusable(false);
        tv.setMinHeight(UiStyle.dpInt(ctx, 36f));
        tv.setPadding(UiStyle.dpInt(ctx, 2f), UiStyle.dpInt(ctx, 5f), UiStyle.dpInt(ctx, 2f), UiStyle.dpInt(ctx, 5f));
        return tv;
    }

    private void onTypeSelected(int newIdx) {
        if (newIdx < 0 || newIdx >= VALUE_TYPE_CODES.length) {
            return;
        }
        valueTypeIdx = newIdx;
        int type = currentSelectedType();
        if (type == T_BYTES) {
            if (inputTarget == InputTarget.SEARCH_VALUE_2) {
                inputTarget = InputTarget.SEARCH_VALUE_1;
            }
            setStatusText("已选 Bytes 模式（支持 0-9 A-F 与 ?? 通配，仅首次扫描）");
        } else {
            if (isFloatType(type) && hexMode) {
                hexMode = false;
                sanitizeBufferForRadix(searchBuf1, false, true);
                sanitizeBufferForRadix(searchBuf2, false, true);
            } else if (!isFloatType(type)) {
                stripDecimalPoint(searchBuf1);
                stripDecimalPoint(searchBuf2);
            }
            if (hasActiveScan && (activeScanIsBytes || activeScanType != type)) {
                setStatusText("已选 " + safeTypeName(type) + "（与当前结果类型不同，需重新首次扫描）");
            }
        }
        saveSettings(getContext());
        syncSearchControlsState();
        syncKeypadForCurrentTarget();
        refreshSettingsViews();
        resultAdapter.notifyDataSetChanged();
    }

    private void onScanModeSelected(int mode) {
        if (isBytesSelected()) {
            showFeedback("Bytes 模式固定执行字节序列首次扫描");
            return;
        }
        selectedMode = mode;
        if (isSecondaryMode(mode)) {
            secondaryModesExpanded = true;
        }
        if (!modeNeedsValue1(mode)) {
            if (inputTarget == InputTarget.SEARCH_VALUE_1 || inputTarget == InputTarget.SEARCH_VALUE_2) {
                keypadVisible = false;
                updateKeypadVisibility();
            }
        } else if (!modeNeedsValue2(mode) && inputTarget == InputTarget.SEARCH_VALUE_2) {
            inputTarget = InputTarget.SEARCH_VALUE_1;
        }
        syncSearchControlsState();
    }

    private void setGlobalHexMode(boolean enabled) {
        if (isBytesSelected()) {
            return;
        }
        boolean effective = !isFloatType(currentSelectedType()) && enabled;
        this.hexMode = effective;
        sanitizeBufferForRadix(searchBuf1, effective, isFloatType(currentSelectedType()));
        sanitizeBufferForRadix(searchBuf2, effective, isFloatType(currentSelectedType()));
        if (inputTarget == InputTarget.RESULT_VALUE) {
            sanitizeBufferForRadix(editBuf, effective && !isFloatType(activeScanType), isFloatType(activeScanType));
        }
        saveSettings(getContext());
        syncSearchControlsState();
        syncKeypadForCurrentTarget();
        refreshSettingsViews();
        if (structView != null) {
            structView.setHexMode(effective);
        }
        resultAdapter.notifyDataSetChanged();
        renderAddressTable();
    }

    private void syncSearchControlsState() {
        Context ctx = getContext();
        int selType = currentSelectedType();
        boolean isBytes = (selType == T_BYTES);
        boolean isFloat = isFloatType(selType);
        boolean effHex = effectiveHexMode(selType);

        // 1. Type chips
        for (int i = 0; i < typeChips.length; i++) {
            boolean selected = (i == valueTypeIdx);
            boolean bytesChip = (VALUE_TYPE_CODES[i] == T_BYTES);
            TextView chip = typeChips[i];
            chip.setEnabled(!scanning);
            chip.setAlpha(scanning ? 0.45f : 1f);
            int selBg = bytesChip ? UiStyle.HEX_AMBER_BG : UiStyle.ACCENT_BG;
            int selBorder = bytesChip ? UiStyle.HEX_AMBER : UiStyle.ACCENT;
            int selText = bytesChip ? UiStyle.HEX_AMBER : UiStyle.TEXT_PRIMARY;
            chip.setTextColor(selected ? selText : UiStyle.TEXT_SECONDARY);
            chip.setBackground(UiStyle.roundedRect(
                    ctx,
                    selected ? selBg : UiStyle.BG_SURFACE,
                    selected ? selBorder : UiStyle.BORDER_SUBTLE,
                    1f,
                    5f
            ));
        }

        // 2. Mode chips (Row 1 + Row 2) — dimmed in Bytes mode (Bytes is always first-scan pattern)
        for (int i = 0; i < PRIMARY_MODES.length; i++) {
            styleModeChip(primaryModeChips[i], !isBytes && PRIMARY_MODES[i] == selectedMode, isBytes);
        }
        for (int i = 0; i < SECONDARY_MODES.length; i++) {
            styleModeChip(secondaryModeChips[i], !isBytes && SECONDARY_MODES[i] == selectedMode, isBytes);
        }
        syncSecondaryModesVisibility();

        // 3. Global 0x toggle button
        if (isBytes) {
            hexToggleBtn.setEnabled(!scanning);
            hexToggleBtn.setAlpha(scanning ? 0.45f : 1f);
            hexToggleBtn.setText("HEX");
            hexToggleBtn.setTextColor(UiStyle.HEX_AMBER);
            hexToggleBtn.setBackground(UiStyle.roundedRect(
                    ctx, UiStyle.HEX_AMBER_BG, UiStyle.HEX_AMBER, 1f, 6f
            ));
        } else if (isFloat) {
            hexToggleBtn.setEnabled(false);
            hexToggleBtn.setAlpha(0.45f);
            hexToggleBtn.setText("0x 禁");
            hexToggleBtn.setTextColor(UiStyle.TEXT_DISABLED);
            hexToggleBtn.setBackground(UiStyle.roundedRect(
                    ctx, UiStyle.BG_KEY_DISABLED, UiStyle.BORDER_DISABLED, 1f, 6f
            ));
        } else if (effHex) {
            hexToggleBtn.setEnabled(!scanning);
            hexToggleBtn.setAlpha(scanning ? 0.45f : 1f);
            hexToggleBtn.setText("0x ✓");
            hexToggleBtn.setTextColor(UiStyle.HEX_AMBER);
            hexToggleBtn.setBackground(UiStyle.selectableRounded(
                    ctx, UiStyle.HEX_AMBER_BG, UiStyle.HEX_AMBER_PRESSED, UiStyle.HEX_AMBER, 1f, 6f
            ));
        } else {
            hexToggleBtn.setEnabled(!scanning);
            hexToggleBtn.setAlpha(scanning ? 0.45f : 1f);
            hexToggleBtn.setText("0x");
            hexToggleBtn.setTextColor(UiStyle.TEXT_SECONDARY);
            hexToggleBtn.setBackground(UiStyle.selectableRounded(
                    ctx, UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED, UiStyle.BORDER_SUBTLE, 1f, 6f
            ));
        }

        // 4. Value box visibility (single vs BETWEEN pair)
        boolean showV2 = searchNeedsValue2();
        betweenSepView.setVisibility(showV2 ? VISIBLE : GONE);
        value2DisplayView.setVisibility(showV2 ? VISIBLE : GONE);

        // 5. Action buttons & scanning lock (Next scan disabled/greyed under Bytes type or Bytes result)
        boolean canNext = !scanning && !isBytes && !activeScanIsBytes && hasActiveScan && totalHitCount > 0;
        firstScanBtn.setEnabled(!scanning);
        firstScanBtn.setAlpha(scanning ? 0.45f : 1f);
        firstScanBtn.setText(scanning ? "扫描中..." : "首次扫描");

        nextScanBtn.setEnabled(canNext);
        nextScanBtn.setAlpha(canNext ? 1f : 0.4f);

        undoScanBtn.setEnabled(!scanning);
        undoScanBtn.setAlpha(scanning ? 0.45f : 1f);

        alignBtn.setEnabled(!scanning && !isBytes);
        alignBtn.setAlpha((scanning || isBytes) ? 0.45f : 1f);
        alignBtn.setText(isBytes ? "对齐:1" : ("对齐:" + ALIGNMENTS[alignIdx]));

        clearScanBtn.setEnabled(!scanning);
        clearScanBtn.setAlpha(scanning ? 0.45f : 1f);

        // 5.5 Scan progress strip visibility
        if (scanProgressRow != null) {
            scanProgressRow.setVisibility(scanProgressActive ? VISIBLE : GONE);
            if (scanProgressActive) {
                scanCancelBtn.setEnabled(!scanCancelRequested);
                scanCancelBtn.setAlpha(scanCancelRequested ? 0.5f : 1f);
            }
        }

        boolean canRefresh = !scanning && hasActiveScan && totalHitCount > 0;
        refreshVisibleBtn.setEnabled(canRefresh);
        refreshVisibleBtn.setAlpha(canRefresh ? 1f : 0.4f);

        // 6. Hit count, step hint & empty view
        updateHitCountDisplay();
        refreshInputDisplay();
    }

    private void styleModeChip(TextView chip, boolean selected, boolean disabledByBytes) {
        Context ctx = getContext();
        boolean enabled = !scanning && !disabledByBytes;
        chip.setEnabled(enabled);
        chip.setAlpha(enabled ? 1f : 0.4f);
        chip.setTextColor(selected ? UiStyle.TEXT_PRIMARY : UiStyle.TEXT_SECONDARY);
        chip.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
        chip.setBackground(UiStyle.roundedRect(
                ctx,
                selected ? UiStyle.ACCENT_BG : UiStyle.BG_SURFACE,
                selected ? UiStyle.ACCENT : UiStyle.BORDER_SUBTLE,
                1f,
                5f
        ));
    }

    private void syncSecondaryModesVisibility() {
        if (secondaryModesRow == null || moreModesBtn == null) {
            return;
        }
        Context ctx = getContext();
        secondaryModesRow.setVisibility(secondaryModesExpanded ? VISIBLE : GONE);
        boolean secondaryActive = isSecondaryMode(selectedMode);
        moreModesBtn.setText(secondaryModesExpanded ? "收起▴" : (secondaryActive ? modeLabel(selectedMode) + "▾" : "更多▾"));
        moreModesBtn.setTextColor(secondaryActive ? UiStyle.HEX_AMBER : UiStyle.TEXT_SECONDARY);
        moreModesBtn.setBackground(UiStyle.roundedRect(
                ctx,
                secondaryActive ? UiStyle.HEX_AMBER_BG : UiStyle.BG_SURFACE,
                secondaryActive ? UiStyle.HEX_AMBER : UiStyle.BORDER_SUBTLE,
                1f,
                5f
        ));
    }

    private void updateHitCountDisplay() {
        if (scanning) {
            hitCountView.setText("扫描中，请稍候...");
            if (stepHintView != null) {
                stepHintView.setVisibility(GONE);
            }
            return;
        }
        if (!hasActiveScan) {
            hitCountView.setText("命中 0 · 尚未扫描");
            if (stepHintView != null) {
                stepHintView.setVisibility(GONE);
            }
            resultsEmptyView.setVisibility(VISIBLE);
            resultsEmptyView.setText(isBytesSelected()
                    ? "点击上方输入框输入字节序列（如 A1 ?? FF），再点「首次扫描」"
                    : "点击上方输入框用自绘键盘输入数值，再点「首次扫描」");
            return;
        }
        String suffix = activeScanIsBytes
                ? (" · Bytes(" + activeBytesPatternLen + "B)")
                : (" · " + safeTypeName(activeScanType));
        if (totalHitCount > MAX_BROWSABLE_ROWS) {
            suffix += " (前 " + MAX_BROWSABLE_ROWS + ")";
        }
        hitCountView.setText("命中 " + totalHitCount + suffix);
        if (stepHintView != null) {
            if (totalHitCount >= STEP_INFER_MIN_HITS && inferredStep > 0) {
                stepHintView.setText("疑似 " + inferredStep + "B 结构");
                stepHintView.setVisibility(VISIBLE);
            } else {
                stepHintView.setVisibility(GONE);
            }
        }
        if (totalHitCount == 0L) {
            resultsEmptyView.setVisibility(VISIBLE);
            resultsEmptyView.setText(activeScanIsBytes
                    ? "命中 0 条。可修改字节模式后重新「首次扫描」，或点「撤销」。"
                    : "命中 0 条。可修改数值/模式后重新「首次扫描」，或点「撤销」。");
        } else {
            resultsEmptyView.setVisibility(GONE);
        }
    }

    private void startScanProgressPolling() {
        stopScanProgressPolling();
        scanProgressActive = true;
        scanCancelRequested = false;
        lastScanProgressPct = 0;
        if (scanProgressRow != null) {
            scanProgressRow.setVisibility(VISIBLE);
        }
        if (scanCancelBtn != null) {
            scanCancelBtn.setEnabled(true);
            scanCancelBtn.setAlpha(1f);
        }
        updateScanProgressUi(0);
        scheduleScanProgressPoll();
    }

    private void scheduleScanProgressPoll() {
        if (!scanning || !scanProgressActive || scanProgressPollScheduled) {
            return;
        }
        scanProgressPollScheduled = true;
        mainHandler.postDelayed(scanProgressPollTick, SCAN_PROGRESS_POLL_MS);
    }

    private void stopScanProgressPolling() {
        scanProgressActive = false;
        scanProgressPollScheduled = false;
        scanProgressPollInFlight = false;
        mainHandler.removeCallbacks(scanProgressPollTick);
        if (scanProgressRow != null) {
            scanProgressRow.setVisibility(GONE);
        }
    }

    private void pollScanProgressAsync() {
        if (!scanning || scanProgressPollInFlight) {
            return;
        }
        scanProgressPollInFlight = true;
        final int gen = scanGeneration;
        boolean submitted = executeSafe(scanProgressExecutor, () -> {
            int pct = -1;
            try {
                pct = Native.scanProgress();
            } catch (UnsatisfiedLinkError ignored) {
                pct = -1;
            } catch (Throwable ignored) {
                pct = -1;
            } finally {
                final int finalPct = pct;
                mainHandler.post(() -> {
                    scanProgressPollInFlight = false;
                    if (!scanning || gen != scanGeneration) {
                        return;
                    }
                    if (finalPct >= 0) {
                        int clamped = Math.min(100, finalPct);
                        lastScanProgressPct = clamped;
                        updateScanProgressUi(clamped);
                    }
                    scheduleScanProgressPoll();
                });
            }
        });
        if (!submitted) {
            scanProgressPollInFlight = false;
        }
    }

    private void updateScanProgressUi(int pct) {
        if (scanProgressText == null || scanProgressFillView == null || scanProgressRemainView == null) {
            return;
        }
        int clamped = Math.max(0, Math.min(100, pct));
        if (scanCancelRequested) {
            scanProgressText.setText("取消中… " + clamped + "%");
        } else {
            scanProgressText.setText("扫描中… " + clamped + "%");
        }
        float fill = Math.max(0.02f, Math.min(1.0f, clamped / 100f));
        float rem = Math.max(0.001f, 1.0f - fill);
        LayoutParams fLp = (LayoutParams) scanProgressFillView.getLayoutParams();
        fLp.weight = fill;
        scanProgressFillView.setLayoutParams(fLp);
        LayoutParams rLp = (LayoutParams) scanProgressRemainView.getLayoutParams();
        rLp.weight = rem;
        scanProgressRemainView.setLayoutParams(rLp);
    }

    private void triggerCancelScan() {
        if (!scanning || scanCancelRequested) {
            return;
        }
        scanCancelRequested = true;
        if (scanCancelBtn != null) {
            scanCancelBtn.setEnabled(false);
            scanCancelBtn.setAlpha(0.5f);
        }
        if (scanProgressText != null) {
            scanProgressText.setText("正在取消…");
        }
        setStatusText("正在取消扫描…");
        boolean submitted = executeSafe(scanCancelExecutor, () -> {
            int rc = 0;
            String err = null;
            try {
                rc = Native.scanCancel();
            } catch (UnsatisfiedLinkError ule) {
                err = "Native 库缺少 scanCancel 接口";
            } catch (Throwable t) {
                err = "取消扫描异常: " + t.getMessage();
            }
            final int finalRc = rc;
            final String finalErr = err;
            mainHandler.post(() -> {
                Log.i(Boot.TAG, "[ui] scan_cancel rc=" + finalRc + (finalErr != null ? (" err=" + finalErr) : ""));
                if (finalErr != null) {
                    showFeedback(finalErr);
                }
            });
        });
        if (!submitted) {
            scanCancelRequested = false;
            syncSearchControlsState();
            showFeedback("取消扫描任务提交失败");
        }
    }

    private void saveUndoSnapshot() {
        hasUndoMeta = hasActiveScan;
        prevScanType = activeScanType;
        prevScanIsBytes = activeScanIsBytes;
        prevBytesPatternLen = activeBytesPatternLen;
    }

    private static int inferStepFromPage(long count, ResultPage page0) {
        if (count < STEP_INFER_MIN_HITS || page0 == null || page0.addrs == null || page0.addrs.length < 3) {
            return 0;
        }
        try {
            int step = StepInfer.infer(page0.addrs);
            return Math.max(0, step);
        } catch (Throwable t) {
            Log.w(Boot.TAG, "[ui] step_infer_err: " + t.getMessage());
            return 0;
        }
    }

    private void triggerFirstScan() {
        if (scanning) {
            return;
        }
        if (isBytesSelected()) {
            triggerFirstBytesScan();
            return;
        }
        int mode = selectedMode;
        if (!isFirstScanMode(mode)) {
            showFeedback("首次扫描仅支持：精确 / 大于 / 小于 / 介于 / 未知");
            return;
        }

        final int type = currentSelectedType();
        final int align = ALIGNMENTS[alignIdx];
        final boolean effHex = effectiveHexMode(type);

        boolean useLongApi = false;
        long lv1 = 0L;
        long lv2 = 0L;
        double v1 = 0.0;
        double v2 = 0.0;

        if (isIntType(type)) {
            Long parsedL1 = modeNeedsValue1(mode) ? parseIntLong(searchBuf1.toString(), type, effHex) : Long.valueOf(0L);
            Long parsedL2 = modeNeedsValue2(mode) ? parseIntLong(searchBuf2.toString(), type, effHex) : Long.valueOf(0L);
            if (parsedL1 != null && parsedL2 != null) {
                useLongApi = true;
                lv1 = parsedL1;
                lv2 = parsedL2;
                if (modeNeedsValue2(mode) && lv1 > lv2) {
                    long tmp = lv1;
                    lv1 = lv2;
                    lv2 = tmp;
                }
            }
        }

        if (!useLongApi) {
            if (modeNeedsValue1(mode)) {
                Double parsed1 = parseValueWithFeedback(searchBuf1.toString(), type, effHex);
                if (parsed1 == null) {
                    return;
                }
                v1 = parsed1;
            }
            if (modeNeedsValue2(mode)) {
                Double parsed2 = parseValueWithFeedback(searchBuf2.toString(), type, effHex);
                if (parsed2 == null) {
                    return;
                }
                v2 = parsed2;
                if (v1 > v2) {
                    double tmp = v1;
                    v1 = v2;
                    v2 = tmp;
                }
            }
        }

        cancelResultEdit(false);
        keypadVisible = false;
        updateKeypadVisibility();

        if (callbacks != null) {
            callbacks.onFirstScan(modeLabel(mode), searchBuf1.toString(), effHex, safeTypeName(type), align);
        }

        saveUndoSnapshot();
        final boolean fUseLong = useLongApi;
        final long flv1 = lv1;
        final long flv2 = lv2;
        final double fv1 = v1;
        final double fv2 = v2;
        final int gen = ++scanGeneration;
        scanning = true;
        inferredStep = 0;
        pageCache.evictAll();
        loadingPages.clear();
        resultAdapter.notifyDataSetChanged();
        setStatusText("首次扫描中 (" + safeTypeName(type) + " / " + modeLabel(mode) + ")...");
        syncSearchControlsState();
        startScanProgressPolling();

        boolean submitted = executeSafe(scanExecutor, () -> {
            long rc = -1L;
            long count = 0L;
            ResultPage page0 = null;
            int step = 0;
            String err = null;
            try {
                rc = fUseLong
                        ? nativeScanFirstInt(type, align, mode, flv1, flv2)
                        : Native.scanFirst(type, align, mode, fv1, fv2);
                count = Native.resultCount();
                if (rc < 0L) {
                    err = "首次扫描失败 (code=" + rc + ")";
                } else if (count > 0L) {
                    page0 = fetchPageSync(0, type, false, 0);
                    step = inferStepFromPage(count, page0);
                }
            } catch (UnsatisfiedLinkError ule) {
                err = "Native 库未加载: " + ule.getMessage();
            } catch (Throwable t) {
                err = "首次扫描异常: " + t.getMessage();
            } finally {
                final long finalCount = Math.max(0L, count);
                final ResultPage finalPage0 = page0;
                final int finalStep = step;
                final String finalErr = err;
                mainHandler.post(() -> {
                    if (gen != scanGeneration) {
                        return;
                    }
                    boolean wasCanceled = scanCancelRequested;
                    scanning = false;
                    stopScanProgressPolling();
                    scanCancelRequested = false;

                    if (wasCanceled) {
                        hasActiveScan = finalCount > 0L;
                        if (finalCount > 0L) {
                            activeScanType = type;
                            activeScanIsBytes = false;
                            activeBytesPatternLen = 0;
                        }
                        totalHitCount = finalCount;
                        inferredStep = finalStep;
                        pageCache.evictAll();
                        loadingPages.clear();
                        if (finalPage0 != null) {
                            pageCache.put(0, finalPage0);
                        }
                        showFeedback("已取消扫描 · 当前命中 " + totalHitCount);
                    } else if (finalErr != null) {
                        hasActiveScan = finalCount > 0L;
                        totalHitCount = finalCount;
                        inferredStep = 0;
                        showFeedback(finalErr);
                    } else {
                        hasActiveScan = true;
                        activeScanType = type;
                        activeScanIsBytes = false;
                        activeBytesPatternLen = 0;
                        totalHitCount = finalCount;
                        inferredStep = finalStep;
                        pageCache.evictAll();
                        loadingPages.clear();
                        if (finalPage0 != null) {
                            pageCache.put(0, finalPage0);
                        }
                        String stepMsg = finalStep > 0 ? (" · 疑似 " + finalStep + "B 结构") : "";
                        setStatusText("首次扫描完成 · 命中 " + totalHitCount + stepMsg);
                    }
                    syncSearchControlsState();
                    resultAdapter.notifyDataSetChanged();
                    resultsListView.setSelection(0);
                });
            }
        });
        if (!submitted) {
            scanning = false;
            stopScanProgressPolling();
            scanCancelRequested = false;
            syncSearchControlsState();
            showFeedback("首次扫描任务提交失败，请重试");
        }
    }

    private void triggerFirstBytesScan() {
        if (scanning) {
            return;
        }
        String rawGrouped = formatBytesPatternInput(bytesSearchBuf.toString());
        if (rawGrouped.isEmpty()) {
            showFeedback("请先输入字节序列（如 A1 ?? FF）");
            return;
        }
        BytesPattern parsed;
        try {
            parsed = BytesPattern.parse(rawGrouped);
        } catch (UnsupportedOperationException uoe) {
            showFeedback("BytesPattern.parse 尚未合并实现");
            return;
        } catch (Throwable t) {
            showFeedback("字节模式解析异常: " + t.getMessage());
            return;
        }
        if (parsed == null) {
            showFeedback("字节模式非法（需两位十六进制或 ??，如 A1 ?? FF）");
            return;
        }
        if (!parsed.hasFixedByte()) {
            showFeedback("字节模式不能全为 ??，至少需要一个精确字节");
            return;
        }

        cancelResultEdit(false);
        keypadVisible = false;
        updateKeypadVisibility();

        final BytesPattern bp = parsed;
        final String prettyPat = bp.format();
        if (callbacks != null) {
            callbacks.onFirstScan("Bytes", prettyPat, true, "Bytes", 1);
        }

        saveUndoSnapshot();
        final int gen = ++scanGeneration;
        scanning = true;
        inferredStep = 0;
        pageCache.evictAll();
        loadingPages.clear();
        resultAdapter.notifyDataSetChanged();
        setStatusText("Bytes 扫描中 (" + prettyPat + ")...");
        syncSearchControlsState();
        startScanProgressPolling();

        boolean submitted = executeSafe(scanExecutor, () -> {
            long rc = -1L;
            long count = 0L;
            ResultPage page0 = null;
            int step = 0;
            String err = null;
            try {
                rc = Native.scanFirstBytes(bp.pat, bp.mask);
                count = Native.resultCount();
                if (rc < 0L) {
                    err = "Bytes 扫描失败 (code=" + rc + ")";
                } else if (count > 0L) {
                    page0 = fetchPageSync(0, Native.T_I32, true, bp.pat.length);
                    step = inferStepFromPage(count, page0);
                }
            } catch (UnsatisfiedLinkError ule) {
                err = "Native 库缺少 scanFirstBytes 接口";
            } catch (Throwable t) {
                err = "Bytes 扫描异常: " + t.getMessage();
            } finally {
                final long finalCount = Math.max(0L, count);
                final ResultPage finalPage0 = page0;
                final int finalStep = step;
                final String finalErr = err;
                mainHandler.post(() -> {
                    if (gen != scanGeneration) {
                        return;
                    }
                    boolean wasCanceled = scanCancelRequested;
                    scanning = false;
                    stopScanProgressPolling();
                    scanCancelRequested = false;

                    if (wasCanceled) {
                        hasActiveScan = finalCount > 0L;
                        if (finalCount > 0L) {
                            activeScanIsBytes = true;
                            activeBytesPatternLen = bp.pat.length;
                        }
                        totalHitCount = finalCount;
                        inferredStep = finalStep;
                        pageCache.evictAll();
                        loadingPages.clear();
                        if (finalPage0 != null) {
                            pageCache.put(0, finalPage0);
                        }
                        showFeedback("已取消 Bytes 扫描 · 当前命中 " + totalHitCount);
                    } else if (finalErr != null) {
                        hasActiveScan = finalCount > 0L;
                        totalHitCount = finalCount;
                        inferredStep = 0;
                        showFeedback(finalErr);
                    } else {
                        hasActiveScan = true;
                        activeScanIsBytes = true;
                        activeBytesPatternLen = bp.pat.length;
                        totalHitCount = finalCount;
                        inferredStep = finalStep;
                        pageCache.evictAll();
                        loadingPages.clear();
                        if (finalPage0 != null) {
                            pageCache.put(0, finalPage0);
                        }
                        String stepMsg = finalStep > 0 ? (" · 疑似 " + finalStep + "B 结构") : "";
                        setStatusText("Bytes 扫描完成 · 命中 " + totalHitCount + stepMsg);
                        Log.i(Boot.TAG, "[ui] bytes_scan pat=" + prettyPat
                                + " len=" + bp.pat.length + " hits=" + totalHitCount + " step=" + finalStep);
                    }
                    syncSearchControlsState();
                    resultAdapter.notifyDataSetChanged();
                    resultsListView.setSelection(0);
                });
            }
        });
        if (!submitted) {
            scanning = false;
            stopScanProgressPolling();
            scanCancelRequested = false;
            syncSearchControlsState();
            showFeedback("Bytes 扫描任务提交失败，请重试");
        }
    }

    private void triggerNextScan() {
        if (scanning) {
            return;
        }
        if (isBytesSelected() || activeScanIsBytes) {
            showFeedback("Bytes 类型不支持再次扫描");
            return;
        }
        if (!hasActiveScan || totalHitCount <= 0L) {
            showFeedback("请先执行「首次扫描」获得候选集");
            return;
        }
        int mode = selectedMode;
        if (!isNextScanMode(mode)) {
            showFeedback("再次扫描仅支持：精确 / 变化 / 未变 / 变大 / 变小 / 增N / 减N");
            return;
        }
        if (currentSelectedType() != activeScanType) {
            showFeedback("类型已改为 " + safeTypeName(currentSelectedType()) + "，请重新「首次扫描」");
            return;
        }

        final int type = activeScanType;
        final boolean effHex = effectiveHexMode(type);
        boolean useLongApi = false;
        long lv1 = 0L;
        double v1 = 0.0;

        if (isIntType(type)) {
            Long parsedL1 = modeNeedsValue1(mode) ? parseIntLong(searchBuf1.toString(), type, effHex) : Long.valueOf(0L);
            if (parsedL1 != null) {
                useLongApi = true;
                lv1 = parsedL1;
            }
        }
        if (!useLongApi && modeNeedsValue1(mode)) {
            Double parsed1 = parseValueWithFeedback(searchBuf1.toString(), type, effHex);
            if (parsed1 == null) {
                return;
            }
            v1 = parsed1;
        }

        cancelResultEdit(false);
        keypadVisible = false;
        updateKeypadVisibility();

        if (callbacks != null) {
            callbacks.onNextScan(modeLabel(mode), searchBuf1.toString(), effHex, safeTypeName(type), ALIGNMENTS[alignIdx]);
        }

        saveUndoSnapshot();
        final boolean fUseLong = useLongApi;
        final long flv1 = lv1;
        final double fv1 = v1;
        final int gen = ++scanGeneration;
        scanning = true;
        inferredStep = 0;
        pageCache.evictAll();
        loadingPages.clear();
        resultAdapter.notifyDataSetChanged();
        setStatusText("再次扫描中 (" + modeLabel(mode) + ")...");
        syncSearchControlsState();
        startScanProgressPolling();

        boolean submitted = executeSafe(scanExecutor, () -> {
            long rc = -1L;
            long count = 0L;
            ResultPage page0 = null;
            int step = 0;
            String err = null;
            try {
                rc = fUseLong
                        ? nativeScanNextInt(mode, flv1)
                        : Native.scanNext(mode, fv1);
                count = Native.resultCount();
                if (rc < 0L) {
                    err = "再次扫描失败 (code=" + rc + ")";
                } else if (count > 0L) {
                    page0 = fetchPageSync(0, type, false, 0);
                    step = inferStepFromPage(count, page0);
                }
            } catch (UnsatisfiedLinkError ule) {
                err = "Native 库未加载: " + ule.getMessage();
            } catch (Throwable t) {
                err = "再次扫描异常: " + t.getMessage();
            } finally {
                final long finalCount = Math.max(0L, count);
                final ResultPage finalPage0 = page0;
                final int finalStep = step;
                final String finalErr = err;
                mainHandler.post(() -> {
                    if (gen != scanGeneration) {
                        return;
                    }
                    boolean wasCanceled = scanCancelRequested;
                    scanning = false;
                    stopScanProgressPolling();
                    scanCancelRequested = false;

                    if (wasCanceled) {
                        totalHitCount = finalCount;
                        hasActiveScan = finalCount > 0L;
                        inferredStep = finalStep;
                        pageCache.evictAll();
                        loadingPages.clear();
                        if (finalPage0 != null) {
                            pageCache.put(0, finalPage0);
                        }
                        showFeedback("已取消再次扫描 · 当前命中 " + totalHitCount);
                    } else if (finalErr != null) {
                        totalHitCount = finalCount;
                        inferredStep = 0;
                        showFeedback(finalErr);
                    } else {
                        hasActiveScan = true;
                        totalHitCount = finalCount;
                        inferredStep = finalStep;
                        pageCache.evictAll();
                        loadingPages.clear();
                        if (finalPage0 != null) {
                            pageCache.put(0, finalPage0);
                        }
                        String stepMsg = finalStep > 0 ? (" · 疑似 " + finalStep + "B 结构") : "";
                        setStatusText("再次扫描完成 · 命中 " + totalHitCount + stepMsg);
                    }
                    syncSearchControlsState();
                    resultAdapter.notifyDataSetChanged();
                    resultsListView.setSelection(0);
                });
            }
        });
        if (!submitted) {
            scanning = false;
            stopScanProgressPolling();
            scanCancelRequested = false;
            syncSearchControlsState();
            showFeedback("再次扫描任务提交失败，请重试");
        }
    }

    private void triggerUndoScan() {
        if (scanning) {
            return;
        }
        cancelResultEdit(false);
        keypadVisible = false;
        updateKeypadVisibility();

        if (callbacks != null) {
            callbacks.onUndoScan();
        }

        final int gen = ++scanGeneration;
        final boolean restoreBytes = hasUndoMeta ? prevScanIsBytes : activeScanIsBytes;
        final int restoreType = hasUndoMeta ? prevScanType : activeScanType;
        final int restoreBytesLen = hasUndoMeta ? prevBytesPatternLen : activeBytesPatternLen;
        scanning = true;
        setStatusText("正在撤销上一次扫描...");
        syncSearchControlsState();

        boolean submitted = executeSafe(scanExecutor, () -> {
            int rc = 0;
            long count = 0L;
            ResultPage page0 = null;
            int step = 0;
            String err = null;
            try {
                rc = Native.scanUndo();
                if (rc == 1) {
                    count = Native.resultCount();
                    if (count > 0L) {
                        page0 = fetchPageSync(0, restoreType, restoreBytes, restoreBytesLen);
                        step = inferStepFromPage(count, page0);
                    }
                }
            } catch (UnsatisfiedLinkError ule) {
                err = "Native 库缺少 scanUndo 接口";
            } catch (Throwable t) {
                err = "撤销异常: " + t.getMessage();
            } finally {
                final int finalRc = rc;
                final long finalCount = Math.max(0L, count);
                final ResultPage finalPage0 = page0;
                final int finalStep = step;
                final String finalErr = err;
                mainHandler.post(() -> {
                    if (gen != scanGeneration) {
                        return;
                    }
                    scanning = false;
                    if (finalErr != null) {
                        syncSearchControlsState();
                        showFeedback(finalErr);
                        return;
                    }
                    if (finalRc == 1) {
                        hasUndoMeta = false;
                        activeScanIsBytes = restoreBytes;
                        activeScanType = restoreType;
                        activeBytesPatternLen = restoreBytesLen;
                        totalHitCount = finalCount;
                        hasActiveScan = finalCount > 0L;
                        inferredStep = finalStep;
                        pageCache.evictAll();
                        loadingPages.clear();
                        if (finalPage0 != null) {
                            pageCache.put(0, finalPage0);
                        }
                        syncSearchControlsState();
                        resultAdapter.notifyDataSetChanged();
                        resultsListView.setSelection(0);
                        Log.i(Boot.TAG, "[ui] scan_undo rc=1 hits=" + totalHitCount + " step=" + finalStep);
                        showFeedback("已撤销上一次扫描 · 命中 " + totalHitCount);
                    } else {
                        syncSearchControlsState();
                        Log.i(Boot.TAG, "[ui] scan_undo rc=0");
                        showFeedback("没有可撤销的扫描");
                    }
                });
            }
        });
        if (!submitted) {
            scanning = false;
            syncSearchControlsState();
            showFeedback("撤销任务提交失败");
        }
    }

    private void triggerClearScan() {
        if (scanning) {
            return;
        }
        cancelResultEdit(false);
        searchBuf1.setLength(0);
        searchBuf2.setLength(0);
        bytesSearchBuf.setLength(0);
        final int gen = ++scanGeneration;
        scanning = true;
        pageCache.evictAll();
        loadingPages.clear();
        hasActiveScan = false;
        activeScanIsBytes = false;
        activeBytesPatternLen = 0;
        hasUndoMeta = false;
        inferredStep = 0;
        totalHitCount = 0L;
        resultAdapter.notifyDataSetChanged();
        syncSearchControlsState();

        if (callbacks != null) {
            callbacks.onResetScan();
        }

        boolean submitted = executeSafe(scanExecutor, () -> {
            long count = 0L;
            String err = null;
            try {
                Native.clear();
                count = Native.resultCount();
            } catch (UnsatisfiedLinkError ule) {
                err = "已清空界面（Native 未加载）";
            } catch (Throwable t) {
                err = "清空异常: " + t.getMessage();
            } finally {
                final long finalCount = Math.max(0L, count);
                final String finalErr = err;
                mainHandler.post(() -> {
                    if (gen != scanGeneration) {
                        return;
                    }
                    scanning = false;
                    hasActiveScan = false;
                    activeScanIsBytes = false;
                    activeBytesPatternLen = 0;
                    inferredStep = 0;
                    totalHitCount = finalCount;
                    pageCache.evictAll();
                    loadingPages.clear();
                    if (finalErr != null) {
                        setStatusText(finalErr);
                    } else {
                        setStatusText("已清空候选集");
                    }
                    syncSearchControlsState();
                    resultAdapter.notifyDataSetChanged();
                });
            }
        });
        if (!submitted) {
            scanning = false;
            syncSearchControlsState();
            showFeedback("清空扫描任务提交失败");
        }
    }

    private void refreshCachedResultValues() {
        if (scanning || !hasActiveScan || totalHitCount <= 0L) {
            return;
        }
        final int gen = scanGeneration;
        final int type = activeScanType;
        final boolean isBytes = activeScanIsBytes;
        final int bytesLen = activeBytesPatternLen;
        final int firstVisible = Math.max(0, resultsListView.getFirstVisiblePosition());
        final int pageIdx = firstVisible / PAGE_SIZE;

        pageCache.evictAll();
        loadingPages.clear();
        loadingPages.add(pageIdx);
        setStatusText("刷新当前页数值...");

        boolean submitted = executeSafe(ioExecutor, () -> {
            ResultPage page = null;
            String err = null;
            try {
                page = fetchPageSync(pageIdx, type, isBytes, bytesLen);
            } catch (Throwable t) {
                err = "刷新失败: " + t.getMessage();
            } finally {
                final ResultPage finalPage = page;
                final String finalErr = err;
                mainHandler.post(() -> {
                    loadingPages.remove(pageIdx);
                    if (gen != scanGeneration) {
                        return;
                    }
                    if (finalPage != null) {
                        pageCache.put(pageIdx, finalPage);
                        setStatusText("已刷新当前页");
                    } else if (finalErr != null) {
                        showFeedback(finalErr);
                    }
                    resultAdapter.notifyDataSetChanged();
                });
            }
        });
        if (!submitted) {
            loadingPages.remove(pageIdx);
            showFeedback("刷新任务提交失败");
        }
    }

    private ResultPage fetchPageSync(int pageIdx, int type, boolean isBytes, int bytesLen) {
        int from = pageIdx * PAGE_SIZE;
        long[] addrs = Native.resultAddrs(from, PAGE_SIZE);
        if (addrs == null) {
            addrs = new long[0];
        }
        if (isBytes) {
            int readLen = Math.max(1, Math.min(bytesLen > 0 ? bytesLen : 8, MAX_BYTES_PREVIEW_LEN));
            boolean truncated = bytesLen > MAX_BYTES_PREVIEW_LEN;
            String[] previews = new String[addrs.length];
            for (int i = 0; i < addrs.length; i++) {
                byte[] data = null;
                try {
                    data = Native.readBytes(addrs[i], readLen);
                } catch (Throwable ignored) {
                }
                if (data == null || data.length == 0) {
                    previews[i] = "—";
                } else {
                    String hex = HexCodec.toHex(data, 0, data.length);
                    previews[i] = truncated ? (hex + "…") : hex;
                }
            }
            return new ResultPage(addrs, new long[addrs.length], previews);
        }
        long[] raws = new long[addrs.length];
        for (int i = 0; i < addrs.length; i++) {
            raws[i] = Native.readRaw(addrs[i], type);
        }
        return new ResultPage(addrs, raws, null);
    }

    private void requestPageAsync(int pageIdx) {
        if (scanning || !hasActiveScan || pageIdx < 0) {
            return;
        }
        if (pageCache.get(pageIdx) != null || loadingPages.contains(pageIdx)) {
            return;
        }
        loadingPages.add(pageIdx);
        final int gen = scanGeneration;
        final int type = activeScanType;
        final boolean isBytes = activeScanIsBytes;
        final int bytesLen = activeBytesPatternLen;

        boolean submitted = executeSafe(ioExecutor, () -> {
            // Skip stale pages scrolled past before JNI read to avoid queue avalanche on 100k+ lists
            if (scanning || gen != scanGeneration
                    || pageIdx < visibleFirstPage - 1
                    || pageIdx > visibleLastPage + 1) {
                mainHandler.post(() -> loadingPages.remove(pageIdx));
                return;
            }
            ResultPage page = null;
            try {
                page = fetchPageSync(pageIdx, type, isBytes, bytesLen);
            } catch (Throwable t) {
                Log.w(Boot.TAG, "[search] load page " + pageIdx + " failed: " + t.getMessage());
            } finally {
                final ResultPage finalPage = page;
                mainHandler.post(() -> {
                    loadingPages.remove(pageIdx);
                    if (gen != scanGeneration) {
                        return;
                    }
                    if (finalPage != null) {
                        pageCache.put(pageIdx, finalPage);
                        resultAdapter.notifyDataSetChanged();
                    }
                });
            }
        });
        if (!submitted) {
            loadingPages.remove(pageIdx);
        }
    }

    private void beginEditResultRow(int position, long addr, String curDisplay) {
        if (scanning) {
            return;
        }
        if (isAddrProbing(addr)) {
            showFeedback("该地址正在探测，请先取消探针");
            return;
        }
        this.inputTarget = InputTarget.RESULT_VALUE;
        this.editingResultPosition = position;
        this.editingResultAddress = addr;
        this.editingResultOldDisplay = curDisplay != null ? curDisplay : "";
        this.editBuf.setLength(0);
        this.keypadVisible = true;
        syncKeypadForCurrentTarget();
        refreshInputDisplay();
        updateKeypadVisibility();
        resultAdapter.notifyDataSetChanged();
    }

    private void cancelResultEdit(boolean hideKeypad) {
        if (inputTarget == InputTarget.RESULT_VALUE) {
            inputTarget = InputTarget.SEARCH_VALUE_1;
        }
        editingResultPosition = -1;
        editingResultAddress = 0L;
        editingResultOldDisplay = "";
        editBuf.setLength(0);
        if (resultEditBannerRow != null) {
            resultEditBannerRow.setVisibility(GONE);
        }
        if (hideKeypad) {
            keypadVisible = false;
            updateKeypadVisibility();
        }
        syncKeypadForCurrentTarget();
        refreshInputDisplay();
        if (resultAdapter != null) {
            resultAdapter.notifyDataSetChanged();
        }
    }

    private void submitResultRowWrite() {
        if (scanning || editingResultPosition < 0) {
            return;
        }
        final int targetPos = editingResultPosition;
        final long addr = editingResultAddress;
        if (isAddrProbing(addr)) {
            showFeedback("该地址正在探测，请先取消探针");
            return;
        }
        final int type = activeScanType;
        final boolean effHex = effectiveHexMode(type);
        final String rawText = editBuf.toString();

        boolean useLongApi = false;
        long longVal = 0L;
        double doubleVal = 0.0;
        if (isIntType(type)) {
            Long parsedLong = parseIntLong(rawText, type, effHex);
            if (parsedLong != null) {
                useLongApi = true;
                longVal = parsedLong;
                doubleVal = (double) parsedLong;
            }
        }
        if (!useLongApi) {
            Double parsed = parseValueWithFeedback(rawText, type, effHex);
            if (parsed == null) {
                return;
            }
            doubleVal = parsed;
        }

        final boolean fUseLong = useLongApi;
        final long fLongVal = longVal;
        final double valueToWrite = doubleVal;
        final int gen = scanGeneration;
        setStatusText("写入 " + formatAddr(addr) + "...");

        boolean submitted = executeSafe(ioExecutor, () -> {
            int writeRc = 0;
            long freshRaw = 0L;
            boolean updatedFreeze = false;
            String err = null;
            try {
                Integer liveFrozenType = liveFrozenTypeByAddr.get(addr);
                boolean shouldFreeze = (liveFrozenType != null && liveFrozenType == type);
                if (shouldFreeze) {
                    writeRc = fUseLong
                            ? nativeFreezeInt(addr, type, fLongVal)
                            : Native.freeze(addr, type, valueToWrite);
                    updatedFreeze = (writeRc == 1);
                } else {
                    writeRc = fUseLong
                            ? nativeWriteInt(addr, type, fLongVal)
                            : Native.write(addr, type, valueToWrite);
                }
                if (writeRc == 1) {
                    freshRaw = Native.readRaw(addr, type);
                }
            } catch (UnsatisfiedLinkError ule) {
                err = "写入失败：Native 库未加载";
            } catch (Throwable t) {
                err = "写入异常: " + t.getMessage();
            }

            final int finalRc = writeRc;
            final long finalRaw = freshRaw;
            final boolean finalUpdatedFreeze = updatedFreeze;
            final String finalErr = err;
            mainHandler.post(() -> {
                if (finalErr != null) {
                    showFeedback(finalErr);
                    return;
                }
                if (finalRc == 1) {
                    if (gen == scanGeneration) {
                        int pageIdx = targetPos / PAGE_SIZE;
                        int offset = targetPos % PAGE_SIZE;
                        ResultPage page = pageCache.get(pageIdx);
                        if (page != null && offset >= 0 && offset < page.raws.length && page.addrs[offset] == addr) {
                            page.raws[offset] = finalRaw;
                        }
                    }
                    String formatted = formatRawForDisplay(finalRaw, type, effHex);
                    updateAddressRowInPlace(addr, type, finalRaw, formatted, finalUpdatedFreeze, valueToWrite, fLongVal, fUseLong);
                    cancelResultEdit(true);
                    resultAdapter.notifyDataSetChanged();
                    showFeedback("写入成功 " + formatAddr(addr) + " = " + formatted);
                } else {
                    showFeedback("写入失败（地址不可写或数值被拒）");
                }
            });
        });
        if (!submitted) {
            showFeedback("写入任务提交失败，请重试");
        }
    }

    /**
     * Virtualized ListView adapter for search hits with ViewHolder recycling,
     * zero per-getView Drawable / listener allocations, and >=44dp +/- steppers.
     */
    private final class SearchResultAdapter extends BaseAdapter {
        private final class ViewHolder {
            final LinearLayout row;
            final TextView addrTv;
            final TextView minusBtn;
            final TextView valTv;
            final TextView plusBtn;
            final TextView probeBtn;
            final TextView addBtn;

            final Drawable rowBgNormal;
            final Drawable rowBgEditing;
            final Drawable probeBgNormal;
            final Drawable probeBgActive;

            int rowBgState = -1;   // 0=normal, 1=editing
            int probeBgState = -1; // 0=normal, 1=active

            boolean boundValid = false;
            boolean boundIsBytes = false;
            int boundPosition = -1;
            long boundAddr = 0L;
            long boundRaw = 0L;
            String boundValStr = "";
            String boundHexFrag = "";

            ViewHolder(
                    Context ctx,
                    LinearLayout row,
                    TextView addrTv,
                    TextView minusBtn,
                    TextView valTv,
                    TextView plusBtn,
                    TextView probeBtn,
                    TextView addBtn
            ) {
                this.row = row;
                this.addrTv = addrTv;
                this.minusBtn = minusBtn;
                this.valTv = valTv;
                this.plusBtn = plusBtn;
                this.probeBtn = probeBtn;
                this.addBtn = addBtn;

                this.rowBgNormal = UiStyle.selectableRounded(
                        ctx, UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED, UiStyle.BORDER_SUBTLE, 0.8f, 5f
                );
                this.rowBgEditing = UiStyle.selectableRounded(
                        ctx, UiStyle.HEX_AMBER_BG, UiStyle.BG_SURFACE_PRESSED, UiStyle.HEX_AMBER, 1.2f, 5f
                );
                this.probeBgNormal = UiStyle.selectableRounded(
                        ctx, UiStyle.PROBE_BG, UiStyle.PROBE_PRESSED, UiStyle.PROBE_PURPLE, 1f, 4f
                );
                this.probeBgActive = UiStyle.selectableRounded(
                        ctx, UiStyle.DANGER_BG, UiStyle.DANGER_PRESSED, UiStyle.DANGER, 1f, 4f
                );

                OnClickListener openOrEdit = v -> {
                    if (!boundValid) {
                        return;
                    }
                    if (boundIsBytes) {
                        openHexAt(boundAddr);
                    } else {
                        beginEditResultRow(boundPosition, boundAddr, boundValStr);
                    }
                };
                OnLongClickListener openHex = v -> {
                    if (!boundValid) {
                        return false;
                    }
                    openHexAt(boundAddr);
                    return true;
                };
                // Attach edit click only to addrTv/valTv (not the row padding around +/- steppers)
                // so slight mis-taps near stepper buttons don't open the edit keypad accidentally.
                addrTv.setClickable(true);
                addrTv.setFocusable(false);
                addrTv.setOnClickListener(openOrEdit);
                addrTv.setOnLongClickListener(openHex);
                row.setOnLongClickListener(openHex);
                valTv.setOnClickListener(openOrEdit);
                valTv.setOnLongClickListener(openHex);

                StepTargetResolver resolver = new StepTargetResolver() {
                    @Override
                    public StepTarget capture() {
                        if (!boundValid || boundIsBytes) {
                            return null;
                        }
                        return new StepTarget(boundAddr, activeScanType, boundPosition);
                    }

                    @Override
                    public boolean matches(StepTarget captured) {
                        return captured != null
                                && boundValid
                                && !boundIsBytes
                                && boundAddr == captured.addr
                                && activeScanType == captured.type;
                    }
                };
                minusBtn.setOnTouchListener(new StepperTouchHelper(ctx, resolver,
                        (target, largeStep) -> stepAddressValue(target, false, largeStep)));
                plusBtn.setOnTouchListener(new StepperTouchHelper(ctx, resolver,
                        (target, largeStep) -> stepAddressValue(target, true, largeStep)));

                probeBtn.setOnClickListener(v -> {
                    if (!boundValid || boundIsBytes) {
                        return;
                    }
                    if (probeInFlight && probeAddr == boundAddr) {
                        cancelProbe();
                    } else {
                        startProbe(boundAddr, activeScanType);
                    }
                });
                addBtn.setOnClickListener(v -> {
                    if (!boundValid) {
                        return;
                    }
                    for (AddressEntry existing : addressEntries) {
                        if (existing.address == boundAddr) {
                            showFeedback("已在地址表中: " + formatAddr(boundAddr));
                            return;
                        }
                    }
                    if (boundIsBytes) {
                        String inferredType = (activeBytesPatternLen == 1) ? "i8"
                                : (activeBytesPatternLen == 2) ? "i16" : "i32";
                        AddressEntry entry = new AddressEntry(
                                "字节#" + (nextAddrLabelSeq++),
                                boundAddr,
                                inferredType,
                                boundHexFrag,
                                false
                        );
                        addressEntries.add(entry);
                        renderAddressTable();
                        Log.i(Boot.TAG, "[ui] addr_add_bytes addr=" + formatAddr(boundAddr)
                                + " type=" + entry.type + " hex=" + boundHexFrag);
                        showFeedback("已加入地址表: " + formatAddr(boundAddr));
                    } else {
                        AddressEntry entry = new AddressEntry(
                                "结果#" + (nextAddrLabelSeq++),
                                boundAddr,
                                safeTypeName(activeScanType),
                                boundValStr,
                                false
                        );
                        entry.rawValue = boundRaw;
                        entry.hasRawValue = true;
                        addressEntries.add(entry);
                        renderAddressTable();
                        Log.i(Boot.TAG, "[ui] addr_add addr=" + formatAddr(boundAddr)
                                + " type=" + entry.type + " val=" + boundValStr);
                        showFeedback("已加入地址表: " + formatAddr(boundAddr));
                    }
                });
            }

            void applyRowBackground(boolean editing) {
                int target = editing ? 1 : 0;
                if (rowBgState != target) {
                    rowBgState = target;
                    row.setBackground(editing ? rowBgEditing : rowBgNormal);
                }
            }

            void applyProbeBackground(boolean active) {
                int target = active ? 1 : 0;
                if (probeBgState != target) {
                    probeBgState = target;
                    probeBtn.setBackground(active ? probeBgActive : probeBgNormal);
                }
            }
        }

        @Override
        public int getViewTypeCount() {
            return 2;
        }

        @Override
        public int getItemViewType(int position) {
            return landscapeMode ? 1 : 0;
        }

        @Override
        public int getCount() {
            if (!hasActiveScan || totalHitCount <= 0L) {
                return 0;
            }
            return (int) Math.min(totalHitCount, MAX_BROWSABLE_ROWS);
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
            boolean isLandRow = (getItemViewType(position) == 1);
            ViewHolder holder;
            if (convertView == null) {
                if (isLandRow) {
                    // Landscape single-line dense row: [Address] [−] [Value] [+] [探] [+表]
                    LinearLayout row = new LinearLayout(ctx);
                    row.setOrientation(HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setClickable(true);
                    row.setFocusable(false);
                    int pH = UiStyle.dpInt(ctx, 6f);
                    int pV = UiStyle.dpInt(ctx, 3f);
                    row.setPadding(pH, pV, pH, pV);

                    int ctlH = UiStyle.dpInt(ctx, 38f);
                    int stepW = UiStyle.dpInt(ctx, 36f);
                    int probeW = UiStyle.dpInt(ctx, 38f);
                    int addW = UiStyle.dpInt(ctx, 42f);
                    int gap3 = UiStyle.dpInt(ctx, 3f);
                    int gap5 = UiStyle.dpInt(ctx, 5f);

                    TextView addrTv = new TextView(ctx);
                    addrTv.setTextColor(UiStyle.ACCENT);
                    addrTv.setTypeface(Typeface.MONOSPACE);
                    addrTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
                    addrTv.setSingleLine(true);
                    addrTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                    addrTv.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
                    addrTv.setMinHeight(ctlH);
                    LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.15f);
                    aLp.rightMargin = gap5;
                    row.addView(addrTv, aLp);

                    TextView minusBtn = makeStepperButton(ctx, "−", stepW);
                    minusBtn.setMinHeight(ctlH);
                    minusBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
                    LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(stepW, ctlH);
                    mLp.rightMargin = gap3;
                    row.addView(minusBtn, mLp);

                    TextView valTv = new TextView(ctx);
                    valTv.setTextColor(UiStyle.TEXT_PRIMARY);
                    valTv.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
                    valTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                    valTv.setGravity(Gravity.CENTER);
                    valTv.setSingleLine(true);
                    valTv.setEllipsize(TextUtils.TruncateAt.END);
                    valTv.setClickable(true);
                    valTv.setFocusable(false);
                    valTv.setMinHeight(ctlH);
                    valTv.setBackground(UiStyle.selectableRounded(
                            ctx, UiStyle.BG_INPUT, UiStyle.BG_SURFACE_PRESSED, UiStyle.BORDER_SUBTLE, 0.9f, 5f
                    ));
                    valTv.setPadding(UiStyle.dpInt(ctx, 5f), UiStyle.dpInt(ctx, 2f),
                            UiStyle.dpInt(ctx, 5f), UiStyle.dpInt(ctx, 2f));
                    row.addView(valTv, new LinearLayout.LayoutParams(0, ctlH, 0.95f));

                    TextView plusBtn = makeStepperButton(ctx, "+", stepW);
                    plusBtn.setMinHeight(ctlH);
                    plusBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
                    LinearLayout.LayoutParams plLp = new LinearLayout.LayoutParams(stepW, ctlH);
                    plLp.leftMargin = gap3;
                    plLp.rightMargin = gap5;
                    row.addView(plusBtn, plLp);

                    TextView probeBtn = UiStyle.makeButton(
                            ctx, "探", UiStyle.PROBE_BG, UiStyle.PROBE_PRESSED,
                            UiStyle.PROBE_PURPLE, UiStyle.PROBE_PURPLE, 11.5f, 4f
                    );
                    probeBtn.setMinWidth(probeW);
                    probeBtn.setMinHeight(ctlH);
                    probeBtn.setPadding(UiStyle.dpInt(ctx, 2f), UiStyle.dpInt(ctx, 2f),
                            UiStyle.dpInt(ctx, 2f), UiStyle.dpInt(ctx, 2f));
                    LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(probeW, ctlH);
                    pLp.rightMargin = gap3;
                    row.addView(probeBtn, pLp);

                    TextView addBtn = UiStyle.makeButton(
                            ctx, "+表", UiStyle.ACCENT_BG, UiStyle.ACCENT_BG_PRESSED,
                            UiStyle.ACCENT, UiStyle.TEXT_PRIMARY, 11f, 4f
                    );
                    addBtn.setMinWidth(addW);
                    addBtn.setMinHeight(ctlH);
                    addBtn.setPadding(UiStyle.dpInt(ctx, 2f), UiStyle.dpInt(ctx, 2f),
                            UiStyle.dpInt(ctx, 2f), UiStyle.dpInt(ctx, 2f));
                    row.addView(addBtn, new LinearLayout.LayoutParams(addW, ctlH));

                    holder = new ViewHolder(ctx, row, addrTv, minusBtn, valTv, plusBtn, probeBtn, addBtn);
                    row.setTag(holder);
                    convertView = row;
                } else {
                    LinearLayout row = new LinearLayout(ctx);
                    row.setOrientation(VERTICAL);
                    row.setClickable(true);
                    row.setFocusable(false);
                    int p = UiStyle.dpInt(ctx, 6f);
                    row.setPadding(p, UiStyle.dpInt(ctx, 5f), p, UiStyle.dpInt(ctx, 5f));

                    int btnSize = UiStyle.dpInt(ctx, 44f);
                    int gap4 = UiStyle.dpInt(ctx, 4f);

                    // Line 1: [Address] [探 (44dp)] [+表 (44dp)]
                    LinearLayout line1 = new LinearLayout(ctx);
                    line1.setOrientation(HORIZONTAL);
                    line1.setGravity(Gravity.CENTER_VERTICAL);
                    row.addView(line1, new LinearLayout.LayoutParams(
                            LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

                    TextView addrTv = new TextView(ctx);
                    addrTv.setTextColor(UiStyle.ACCENT);
                    addrTv.setTypeface(Typeface.MONOSPACE);
                    addrTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                    addrTv.setSingleLine(true);
                    addrTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                    LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
                    aLp.rightMargin = gap4;
                    line1.addView(addrTv, aLp);

                    TextView probeBtn = UiStyle.makeButton(
                            ctx, "探", UiStyle.PROBE_BG, UiStyle.PROBE_PRESSED,
                            UiStyle.PROBE_PURPLE, UiStyle.PROBE_PURPLE, 12f, 5f
                    );
                    probeBtn.setMinWidth(btnSize);
                    probeBtn.setMinHeight(btnSize);
                    probeBtn.setPadding(UiStyle.dpInt(ctx, 4f), UiStyle.dpInt(ctx, 4f),
                            UiStyle.dpInt(ctx, 4f), UiStyle.dpInt(ctx, 4f));
                    LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(btnSize, btnSize);
                    pLp.rightMargin = gap4;
                    line1.addView(probeBtn, pLp);

                    TextView addBtn = UiStyle.makeButton(
                            ctx, "+表", UiStyle.ACCENT_BG, UiStyle.ACCENT_BG_PRESSED,
                            UiStyle.ACCENT, UiStyle.TEXT_PRIMARY, 11.5f, 5f
                    );
                    addBtn.setMinWidth(btnSize);
                    addBtn.setMinHeight(btnSize);
                    addBtn.setPadding(UiStyle.dpInt(ctx, 4f), UiStyle.dpInt(ctx, 4f),
                            UiStyle.dpInt(ctx, 4f), UiStyle.dpInt(ctx, 4f));
                    line1.addView(addBtn, new LinearLayout.LayoutParams(btnSize, btnSize));

                    // Line 2: [− (44dp)] [Value pill (minHeight 44dp, weight 1)] [+ (44dp)]
                    LinearLayout line2 = new LinearLayout(ctx);
                    line2.setOrientation(HORIZONTAL);
                    line2.setGravity(Gravity.CENTER_VERTICAL);
                    LinearLayout.LayoutParams l2Lp = new LinearLayout.LayoutParams(
                            LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
                    l2Lp.topMargin = gap4;
                    row.addView(line2, l2Lp);

                    TextView minusBtn = makeStepperButton(ctx, "−", btnSize);
                    LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(btnSize, btnSize);
                    mLp.rightMargin = UiStyle.dpInt(ctx, 6f);
                    line2.addView(minusBtn, mLp);

                    TextView valTv = new TextView(ctx);
                    valTv.setTextColor(UiStyle.TEXT_PRIMARY);
                    valTv.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
                    valTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
                    valTv.setGravity(Gravity.CENTER);
                    valTv.setSingleLine(true);
                    valTv.setEllipsize(TextUtils.TruncateAt.END);
                    valTv.setClickable(true);
                    valTv.setFocusable(false);
                    valTv.setMinHeight(btnSize);
                    valTv.setBackground(UiStyle.selectableRounded(
                            ctx, UiStyle.BG_INPUT, UiStyle.BG_SURFACE_PRESSED, UiStyle.BORDER_SUBTLE, 0.9f, 5f
                    ));
                    valTv.setPadding(UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 4f),
                            UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 4f));
                    line2.addView(valTv, new LinearLayout.LayoutParams(0, btnSize, 1f));

                    TextView plusBtn = makeStepperButton(ctx, "+", btnSize);
                    LinearLayout.LayoutParams plLp = new LinearLayout.LayoutParams(btnSize, btnSize);
                    plLp.leftMargin = UiStyle.dpInt(ctx, 6f);
                    line2.addView(plusBtn, plLp);

                    holder = new ViewHolder(ctx, row, addrTv, minusBtn, valTv, plusBtn, probeBtn, addBtn);
                    row.setTag(holder);
                    convertView = row;
                }
            } else {
                holder = (ViewHolder) convertView.getTag();
            }

            boolean isEditing = (inputTarget == InputTarget.RESULT_VALUE && position == editingResultPosition);
            holder.applyRowBackground(isEditing);

            int pageIdx = position / PAGE_SIZE;
            int offset = position % PAGE_SIZE;
            ResultPage page = pageCache.get(pageIdx);
            if (page == null) {
                holder.boundValid = false;
                holder.addrTv.setText("加载中 #" + position + "...");
                holder.valTv.setText("—");
                holder.valTv.setTextColor(UiStyle.TEXT_MUTED);
                holder.minusBtn.setVisibility(activeScanIsBytes ? GONE : VISIBLE);
                holder.plusBtn.setVisibility(activeScanIsBytes ? GONE : VISIBLE);
                holder.minusBtn.setEnabled(false);
                holder.minusBtn.setAlpha(0.35f);
                holder.plusBtn.setEnabled(false);
                holder.plusBtn.setAlpha(0.35f);
                holder.probeBtn.setEnabled(false);
                holder.probeBtn.setAlpha(0.4f);
                holder.applyProbeBackground(false);
                holder.addBtn.setEnabled(false);
                requestPageAsync(pageIdx);
            } else if (offset >= page.addrs.length) {
                holder.boundValid = false;
                holder.addrTv.setText("—");
                holder.valTv.setText("—");
                holder.valTv.setTextColor(UiStyle.TEXT_MUTED);
                holder.minusBtn.setVisibility(GONE);
                holder.plusBtn.setVisibility(GONE);
                holder.minusBtn.setEnabled(false);
                holder.plusBtn.setEnabled(false);
                holder.probeBtn.setEnabled(false);
                holder.probeBtn.setAlpha(0.4f);
                holder.applyProbeBackground(false);
                holder.addBtn.setEnabled(false);
            } else if (activeScanIsBytes) {
                long addr = page.addrs[offset];
                String hexFrag = (page.bytePreviews != null && offset < page.bytePreviews.length && page.bytePreviews[offset] != null)
                        ? page.bytePreviews[offset] : "—";

                holder.boundValid = true;
                holder.boundIsBytes = true;
                holder.boundPosition = position;
                holder.boundAddr = addr;
                holder.boundHexFrag = hexFrag;

                holder.addrTv.setText(isLandRow ? formatCompactAddr(addr) : formatAddr(addr));
                holder.valTv.setText(hexFrag);
                holder.valTv.setTextColor(UiStyle.HEX_AMBER);
                holder.minusBtn.setVisibility(GONE);
                holder.plusBtn.setVisibility(GONE);
                holder.minusBtn.setEnabled(false);
                holder.plusBtn.setEnabled(false);
                holder.probeBtn.setEnabled(false);
                holder.probeBtn.setAlpha(0.35f);
                holder.probeBtn.setText("探");
                holder.probeBtn.setTextColor(UiStyle.PROBE_PURPLE);
                holder.applyProbeBackground(false);
                holder.addBtn.setEnabled(true);
            } else {
                long addr = page.addrs[offset];
                long raw = page.raws[offset];
                String valStr = formatRawForDisplay(raw, activeScanType, effectiveHexMode(activeScanType));
                boolean isProbingThis = (probeInFlight && probeAddr == addr);
                boolean smallInt = isSmallIntHighlight(raw, activeScanType);

                holder.boundValid = true;
                holder.boundIsBytes = false;
                holder.boundPosition = position;
                holder.boundAddr = addr;
                holder.boundRaw = raw;
                holder.boundValStr = valStr;

                holder.addrTv.setText(isLandRow ? formatCompactAddr(addr) : formatAddr(addr));
                holder.valTv.setText(valStr);
                holder.valTv.setTextColor(smallInt ? UiStyle.SMALL_INT_HIGHLIGHT : UiStyle.TEXT_PRIMARY);
                holder.minusBtn.setVisibility(VISIBLE);
                holder.plusBtn.setVisibility(VISIBLE);
                boolean stepEnabled = !scanning && !isProbingThis;
                holder.minusBtn.setEnabled(stepEnabled);
                holder.minusBtn.setAlpha(stepEnabled ? 1f : 0.4f);
                holder.plusBtn.setEnabled(stepEnabled);
                holder.plusBtn.setAlpha(stepEnabled ? 1f : 0.4f);
                holder.probeBtn.setEnabled(true);
                holder.probeBtn.setAlpha(1f);
                holder.probeBtn.setText(isProbingThis ? "停" : "探");
                holder.probeBtn.setTextColor(isProbingThis ? UiStyle.TEXT_PRIMARY : UiStyle.PROBE_PURPLE);
                holder.applyProbeBackground(isProbingThis);
                holder.addBtn.setEnabled(true);
            }

            return convertView;
        }
    }

    /* =========================================================================
       Address Page (Tab 1) — Shared list, 500ms background poll, Native freeze
       ========================================================================= */

    private View buildAddressPage(Context ctx) {
        addressPageRoot = new LinearLayout(ctx);
        LinearLayout page = addressPageRoot;
        page.setOrientation(VERTICAL);

        int gap4 = UiStyle.dpInt(ctx, 4f);
        int gap5 = UiStyle.dpInt(ctx, 5f);

        // Controls wrapper: Top in portrait, Left 212dp sidebar in landscape (hidden when keypad is open in landscape)
        addressControlsScroll = new MaxHeightScrollView(ctx);
        LinearLayout ctrlBox = new LinearLayout(ctx);
        ctrlBox.setOrientation(VERTICAL);
        addressControlsScroll.addView(ctrlBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        page.addView(addressControlsScroll, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        addressToolbarRow1 = new LinearLayout(ctx);
        LinearLayout toolbar = addressToolbarRow1;
        toolbar.setOrientation(HORIZONTAL);
        LayoutParams tbLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        tbLp.bottomMargin = gap4;
        ctrlBox.addView(toolbar, tbLp);

        addManualBtn = UiStyle.makeButton(
                ctx, "+ 添加地址", UiStyle.ACCENT_BG, UiStyle.ACCENT_BG_PRESSED,
                UiStyle.ACCENT, UiStyle.TEXT_PRIMARY, 11.5f, 6f
        );
        addManualBtn.setMinHeight(UiStyle.dpInt(ctx, 44f));
        addManualBtn.setOnClickListener(v -> {
            renamingAddressIndex = -1;
            keypadVisible = true;
            focusAddressInputTarget(InputTarget.MANUAL_ADDRESS, -1);
            setStatusText("输入十六进制地址后按确定");
        });
        toolbar.addView(addManualBtn, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.2f));

        unfreezeAllBtn = UiStyle.makeButton(
                ctx, "恢复全部", UiStyle.HEX_AMBER_BG, UiStyle.HEX_AMBER_PRESSED,
                UiStyle.HEX_AMBER, UiStyle.HEX_AMBER, 11.5f, 6f
        );
        unfreezeAllBtn.setTypeface(null, Typeface.BOLD);
        unfreezeAllBtn.setMinHeight(UiStyle.dpInt(ctx, 44f));
        unfreezeAllBtn.setOnClickListener(v -> triggerUnfreezeAll());
        LayoutParams ufLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        ufLp.leftMargin = gap5;
        toolbar.addView(unfreezeAllBtn, ufLp);

        clearAddrBtn = UiStyle.makeButton(
                ctx, "清空", UiStyle.DANGER_BG, UiStyle.DANGER_PRESSED,
                UiStyle.DANGER, UiStyle.TEXT_PRIMARY, 11.5f, 6f
        );
        clearAddrBtn.setMinHeight(UiStyle.dpInt(ctx, 44f));
        clearAddrBtn.setOnClickListener(v -> triggerClearAddresses());
        LayoutParams clLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.7f);
        clLp.leftMargin = gap5;
        toolbar.addView(clearAddrBtn, clLp);

        // Landscape sidebar paired row 1b (hidden in portrait)
        addressToolbarRow2 = new LinearLayout(ctx);
        addressToolbarRow2.setOrientation(HORIZONTAL);
        addressToolbarRow2.setVisibility(GONE);
        LayoutParams tb2Lp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        tb2Lp.bottomMargin = gap4;
        ctrlBox.addView(addressToolbarRow2, tb2Lp);

        // Row 2: Structure view entry + Snapshot save/load buttons
        addressToolsRow1 = new LinearLayout(ctx);
        LinearLayout toolsRow = addressToolsRow1;
        toolsRow.setOrientation(HORIZONTAL);
        LayoutParams trLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        trLp.bottomMargin = gap4;
        ctrlBox.addView(toolsRow, trLp);

        structEntryBtn = UiStyle.makeButton(
                ctx, "结构体", UiStyle.STEP_HINT_BG, UiStyle.ACCENT_BG_PRESSED,
                UiStyle.STEP_HINT_CYAN, UiStyle.STEP_HINT_CYAN, 11f, 6f
        );
        structEntryBtn.setTypeface(null, Typeface.BOLD);
        structEntryBtn.setMinHeight(UiStyle.dpInt(ctx, 40f));
        structEntryBtn.setOnClickListener(v -> openStructFromAddressTable());
        toolsRow.addView(structEntryBtn, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        snapSaveBtn = UiStyle.makeButton(
                ctx, "存快照", UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED,
                UiStyle.BORDER_SUBTLE, UiStyle.TEXT_PRIMARY, 11f, 6f
        );
        snapSaveBtn.setMinHeight(UiStyle.dpInt(ctx, 40f));
        snapSaveBtn.setOnClickListener(v -> triggerSnapshotSave());
        LayoutParams ssLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        ssLp.leftMargin = gap5;
        toolsRow.addView(snapSaveBtn, ssLp);

        snapLoadBtn = UiStyle.makeButton(
                ctx, "读快照", UiStyle.SUCCESS_BG, UiStyle.SUCCESS_PRESSED,
                UiStyle.SUCCESS, UiStyle.TEXT_PRIMARY, 11f, 6f
        );
        snapLoadBtn.setMinHeight(UiStyle.dpInt(ctx, 40f));
        snapLoadBtn.setOnClickListener(v -> triggerSnapshotLoad());
        LayoutParams slLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        slLp.leftMargin = gap5;
        toolsRow.addView(snapLoadBtn, slLp);

        // Landscape sidebar paired row 2b (hidden in portrait)
        addressToolsRow2 = new LinearLayout(ctx);
        addressToolsRow2.setOrientation(HORIZONTAL);
        addressToolsRow2.setVisibility(GONE);
        LayoutParams tr2Lp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        tr2Lp.bottomMargin = gap4;
        ctrlBox.addView(addressToolsRow2, tr2Lp);

        // Live refresh / freeze status bar
        addressStatusView = new TextView(ctx);
        addressStatusView.setText("后台刷新 " + REFRESH_MS[refreshIdx] + "ms · 冻结中 0 条 · 点地址进 Hex");
        addressStatusView.setTextColor(UiStyle.TEXT_MUTED);
        addressStatusView.setTypeface(Typeface.MONOSPACE);
        addressStatusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        addressStatusView.setSingleLine(true);
        LayoutParams stLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        stLp.bottomMargin = gap4;
        ctrlBox.addView(addressStatusView, stLp);

        // Quick description selector bar (zero system IME; 1 row in portrait, 2 rows in landscape sidebar)
        quickLabelBar = new LinearLayout(ctx);
        quickLabelBar.setOrientation(HORIZONTAL);
        quickLabelBar.setGravity(Gravity.CENTER_VERTICAL);
        quickLabelBar.setBackground(UiStyle.roundedRect(ctx, UiStyle.BG_INPUT, UiStyle.ACCENT, 1f, 6f));
        quickLabelBar.setPadding(UiStyle.dpInt(ctx, 5f), UiStyle.dpInt(ctx, 4f), UiStyle.dpInt(ctx, 5f), UiStyle.dpInt(ctx, 4f));
        quickLabelBar.setVisibility(GONE);

        quickLabelRow1 = new LinearLayout(ctx);
        quickLabelRow1.setOrientation(HORIZONTAL);
        quickLabelRow1.setGravity(Gravity.CENTER_VERTICAL);
        quickLabelBar.addView(quickLabelRow1, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        quickLabelRow2 = new LinearLayout(ctx);
        quickLabelRow2.setOrientation(HORIZONTAL);
        quickLabelRow2.setGravity(Gravity.CENTER_VERTICAL);
        quickLabelRow2.setVisibility(GONE);
        LayoutParams ql2Lp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        ql2Lp.topMargin = gap4;
        quickLabelBar.addView(quickLabelRow2, ql2Lp);

        for (int i = 0; i < QUICK_LABELS.length; i++) {
            final String preset = QUICK_LABELS[i];
            TextView chip = UiStyle.makeButton(
                    ctx, preset, UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED,
                    UiStyle.BORDER_SUBTLE, UiStyle.TEXT_PRIMARY, 10.5f, 4f
            );
            chip.setPadding(UiStyle.dpInt(ctx, 4f), UiStyle.dpInt(ctx, 3f), UiStyle.dpInt(ctx, 4f), UiStyle.dpInt(ctx, 3f));
            chip.setOnClickListener(v -> applyQuickLabel(preset));
            LayoutParams cLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) {
                cLp.leftMargin = gap4;
            }
            quickLabelRow1.addView(chip, cLp);
            quickLabelChips[i] = chip;
        }
        closeQuickLabelBtn = UiStyle.makeButton(
                ctx, "×", UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED,
                UiStyle.BORDER_SUBTLE, UiStyle.TEXT_SECONDARY, 10.5f, 4f
        );
        closeQuickLabelBtn.setPadding(UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 3f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 3f));
        closeQuickLabelBtn.setOnClickListener(v -> {
            renamingAddressIndex = -1;
            quickLabelBar.setVisibility(GONE);
        });
        LayoutParams xLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        xLp.leftMargin = gap4;
        quickLabelRow1.addView(closeQuickLabelBtn, xLp);

        LayoutParams qlLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        qlLp.bottomMargin = gap4;
        ctrlBox.addView(quickLabelBar, qlLp);

        // Right / Bottom pane: input banner + virtualized address ListView
        addressListPane = new LinearLayout(ctx);
        addressListPane.setOrientation(VERTICAL);

        addressInputBanner = new TextView(ctx);
        addressInputBanner.setTextColor(UiStyle.HEX_AMBER);
        addressInputBanner.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        addressInputBanner.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        addressInputBanner.setPadding(UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 6f));
        addressInputBanner.setBackground(UiStyle.roundedRect(ctx, UiStyle.BG_INPUT, UiStyle.HEX_AMBER, 1f, 6f));
        addressInputBanner.setVisibility(GONE);
        LayoutParams banLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        banLp.bottomMargin = gap4;
        addressListPane.addView(addressInputBanner, banLp);

        FrameLayout listHost = new FrameLayout(ctx);
        listHost.setBackground(UiStyle.roundedRect(ctx, UiStyle.BG_INPUT, UiStyle.BORDER_SUBTLE, 1f, 6f));
        int lPad = UiStyle.dpInt(ctx, 5f);
        listHost.setPadding(lPad, lPad, lPad, lPad);

        addressListView = new ListView(ctx);
        addressListView.setDivider(new ColorDrawable(0));
        addressListView.setDividerHeight(UiStyle.dpInt(ctx, 5f));
        addressListView.setSelector(new ColorDrawable(0));
        addressListView.setCacheColorHint(0);
        addressListView.setScrollingCacheEnabled(false);
        addressListView.setFocusable(false);
        addressListView.setFocusableInTouchMode(false);
        addressAdapter = new AddressTableAdapter();
        addressListView.setAdapter(addressAdapter);
        listHost.addView(addressListView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

        addressEmptyView = new TextView(ctx);
        addressEmptyView.setText("地址表为空。可在搜索结果点「+」加入，或点上方「+ 添加地址」。");
        addressEmptyView.setTextColor(UiStyle.TEXT_MUTED);
        addressEmptyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        addressEmptyView.setGravity(Gravity.CENTER);
        addressEmptyView.setPadding(UiStyle.dpInt(ctx, 10f), UiStyle.dpInt(ctx, 18f),
                UiStyle.dpInt(ctx, 10f), UiStyle.dpInt(ctx, 18f));
        listHost.addView(addressEmptyView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

        addressListPane.addView(listHost, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));
        page.addView(addressListPane, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        return page;
    }

    /* =========================================================================
       Hex View & Structure View Page (Tab 2)
       ========================================================================= */

    private View buildHexPage(Context ctx) {
        FrameLayout memHost = new FrameLayout(ctx);

        hexView = new HexView(ctx, ioExecutor, mainHandler, new HexView.Host() {
            @Override
            public void onRequestJumpAddressInput(long currentTargetAddr) {
                inputTarget = InputTarget.HEX_JUMP_ADDRESS;
                editBuf.setLength(0);
                keypadVisible = true;
                syncKeypadForCurrentTarget();
                refreshInputDisplay();
                updateKeypadVisibility();
                setStatusText("输入十六进制地址后按确定跳转");
            }

            @Override
            public void onRequestByteEdit(long byteAddr, int currentByteVal) {
                inputTarget = InputTarget.HEX_EDIT_BYTE;
                editBuf.setLength(0);
                keypadVisible = true;
                syncKeypadForCurrentTarget();
                refreshInputDisplay();
                updateKeypadVisibility();
                setStatusText("输入 2 位 hex 修改字节 " + formatAddr(byteAddr));
            }

            @Override
            public void onCancelHexEdit() {
                if (inputTarget == InputTarget.HEX_EDIT_BYTE || inputTarget == InputTarget.HEX_JUMP_ADDRESS) {
                    inputTarget = InputTarget.SEARCH_VALUE_1;
                    editBuf.setLength(0);
                    keypadVisible = false;
                    updateKeypadVisibility();
                }
            }

            @Override
            public void onFeedback(String message) {
                showFeedback(message);
            }

            @Override
            public void onByteWritten(long byteAddr, byte newValue) {
                if (!addressEntries.isEmpty()) {
                    pollAddressValuesAsync();
                }
            }

            @Override
            public void onOpenStructView(long targetAddr, boolean hasTarget) {
                boolean[] inferred = new boolean[1];
                int defaultStride = resolveDefaultStructStride(inferred);
                openStructView(targetAddr, hasTarget, defaultStride, inferred[0], resolveDefaultStructType());
            }
        });
        memHost.addView(hexView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

        structView = new StructView(ctx, ioExecutor, mainHandler, new StructView.Host() {
            @Override
            public void onBackToHex(long currentBaseAddr) {
                clearStructInputTarget(true);
                setStructViewVisible(false);
                if (currentBaseAddr != 0L && hexView != null && !hexView.hasTarget()) {
                    hexView.jumpTo(currentBaseAddr);
                }
                setStatusText(hexView != null && hexView.hasTarget()
                        ? ("Hex: " + formatAddr(hexView.getTargetAddr()))
                        : "Hex 内存视图");
            }

            @Override
            public void onRequestBaseAddrInput(long currentBaseAddr) {
                inputTarget = InputTarget.STRUCT_ADDR;
                editBuf.setLength(0);
                keypadVisible = true;
                syncKeypadForCurrentTarget();
                refreshInputDisplay();
                updateKeypadVisibility();
                setStatusText("输入结构体起始十六进制地址后按确定");
            }

            @Override
            public void onRequestStrideInput(int currentStride) {
                inputTarget = InputTarget.STRUCT_STRIDE;
                editBuf.setLength(0);
                keypadVisible = true;
                syncKeypadForCurrentTarget();
                refreshInputDisplay();
                updateKeypadVisibility();
                setStatusText("输入结构体步长（字节，1~1024）后按确定");
            }

            @Override
            public void onRequestCountInput(int currentCount) {
                inputTarget = InputTarget.STRUCT_COUNT;
                editBuf.setLength(0);
                keypadVisible = true;
                syncKeypadForCurrentTarget();
                refreshInputDisplay();
                updateKeypadVisibility();
                setStatusText("输入结构体记录条数（1~64）后按确定");
            }

            @Override
            public void onJumpRecordToHex(long recordAddr) {
                clearStructInputTarget(true);
                openHexAt(recordAddr);
            }

            @Override
            public void onFeedback(String message) {
                showFeedback(message);
            }
        });
        structView.setVisibility(GONE);
        memHost.addView(structView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

        return memHost;
    }

    private void clearStructInputTarget(boolean hideKeypad) {
        if (structView != null) {
            structView.setFocusState(StructView.FocusField.NONE, "");
        }
        if (inputTarget == InputTarget.STRUCT_ADDR
                || inputTarget == InputTarget.STRUCT_STRIDE
                || inputTarget == InputTarget.STRUCT_COUNT) {
            inputTarget = InputTarget.SEARCH_VALUE_1;
            editBuf.setLength(0);
        }
        if (hideKeypad) {
            keypadVisible = false;
            updateKeypadVisibility();
        }
    }

    private void openStructFromAddressTable() {
        boolean[] inferred = new boolean[1];
        int defaultStride = resolveDefaultStructStride(inferred);
        boolean hasAddr = false;
        long seedAddr = 0L;
        int seedType = resolveDefaultStructType();
        if (!addressEntries.isEmpty()) {
            AddressEntry first = addressEntries.get(0);
            seedAddr = first.address;
            hasAddr = true;
            seedType = typeCodeFromName(first.type);
        } else if (hexView != null && hexView.hasTarget()) {
            seedAddr = hexView.getTargetAddr();
            hasAddr = true;
        }
        openStructView(seedAddr, hasAddr, defaultStride, inferred[0], seedType);
    }

    private String getSnapshotFilePath() {
        File dir = getContext().getCacheDir();
        if (dir == null) {
            dir = getContext().getFilesDir();
        }
        if (dir == null) {
            return null;
        }
        return new File(dir, "ce2apk_scan.snap").getAbsolutePath();
    }

    private void triggerSnapshotSave() {
        if (scanning) {
            showFeedback("当前正在扫描，请稍后再保存快照");
            return;
        }
        final String path = getSnapshotFilePath();
        if (path == null) {
            showFeedback("无法获取缓存目录，保存快照失败");
            return;
        }
        scanning = true;
        setStatusText("正在保存扫描快照...");
        syncSearchControlsState();

        boolean submitted = executeSafe(scanExecutor, () -> {
            long saved = -1L;
            String err = null;
            try {
                saved = Native.snapshotSave(path);
            } catch (UnsatisfiedLinkError ule) {
                err = "Native 库暂未包含 snapshotSave 接口";
            } catch (Throwable t) {
                err = "保存快照异常: " + t.getMessage();
            } finally {
                final long finalSaved = saved;
                final String finalErr = err;
                mainHandler.post(() -> {
                    scanning = false;
                    syncSearchControlsState();
                    if (finalErr != null) {
                        Log.w(Boot.TAG, "[ui] snapshot_save_err err=" + finalErr);
                        showFeedback(finalErr);
                        return;
                    }
                    if (finalSaved >= 0L) {
                        Log.i(Boot.TAG, "[ui] snapshot_save count=" + finalSaved + " path=" + path);
                        setStatusText("已保存快照 (" + finalSaved + " 条)");
                        showFeedback("已保存快照：" + finalSaved + " 条候选");
                    } else {
                        Log.w(Boot.TAG, "[ui] snapshot_save_failed rc=" + finalSaved + " path=" + path);
                        showFeedback("保存快照失败（当前无候选集或写入失败）");
                    }
                });
            }
        });
        if (!submitted) {
            scanning = false;
            syncSearchControlsState();
            showFeedback("保存快照任务提交失败");
        }
    }

    private void triggerSnapshotLoad() {
        if (scanning) {
            showFeedback("当前正在扫描，请稍后再载入快照");
            return;
        }
        final String path = getSnapshotFilePath();
        if (path == null) {
            showFeedback("无法获取缓存目录，载入快照失败");
            return;
        }
        File snapFile = new File(path);
        if (!snapFile.exists()) {
            showFeedback("暂无已保存的快照（请先点「存快照」）");
            return;
        }

        final int gen = ++scanGeneration;
        final int loadType = isBytesSelected() ? Native.T_I32 : currentSelectedType();
        scanning = true;
        setStatusText("正在载入扫描快照...");
        syncSearchControlsState();

        boolean submitted = executeSafe(scanExecutor, () -> {
            long loaded = -1L;
            ResultPage page0 = null;
            int step = 0;
            String err = null;
            try {
                loaded = Native.snapshotLoad(path);
                if (loaded > 0L) {
                    page0 = fetchPageSync(0, loadType, false, 0);
                    step = inferStepFromPage(loaded, page0);
                }
            } catch (UnsatisfiedLinkError ule) {
                err = "Native 库暂未包含 snapshotLoad 接口";
            } catch (Throwable t) {
                err = "载入快照异常: " + t.getMessage();
            } finally {
                final long finalLoaded = loaded;
                final ResultPage finalPage0 = page0;
                final int finalStep = step;
                final String finalErr = err;
                mainHandler.post(() -> {
                    if (gen != scanGeneration) {
                        return;
                    }
                    scanning = false;
                    if (finalErr != null) {
                        syncSearchControlsState();
                        Log.w(Boot.TAG, "[ui] snapshot_load_err err=" + finalErr);
                        showFeedback(finalErr);
                        return;
                    }
                    if (finalLoaded >= 0L) {
                        activeScanIsBytes = false;
                        activeBytesPatternLen = 0;
                        activeScanType = loadType;
                        totalHitCount = finalLoaded;
                        hasActiveScan = finalLoaded > 0L;
                        inferredStep = finalStep;
                        pageCache.evictAll();
                        loadingPages.clear();
                        if (finalPage0 != null) {
                            pageCache.put(0, finalPage0);
                        }
                        syncSearchControlsState();
                        resultAdapter.notifyDataSetChanged();
                        resultsListView.setSelection(0);
                        Log.i(Boot.TAG, "[ui] snapshot_load count=" + finalLoaded + " path=" + path);
                        setStatusText("已载入快照 (" + finalLoaded + " 条)");
                        showFeedback("已载入快照：" + finalLoaded + " 条候选（可去搜索页再次扫描）");
                    } else {
                        syncSearchControlsState();
                        Log.w(Boot.TAG, "[ui] snapshot_load_failed rc=" + finalLoaded + " path=" + path);
                        showFeedback("载入快照失败（文件损坏或格式不匹配）");
                    }
                });
            }
        });
        if (!submitted) {
            scanning = false;
            syncSearchControlsState();
            showFeedback("载入快照任务提交失败");
        }
    }

    /* =========================================================================
       Settings Page (Tab 3) — Persistent defaults, auto-collapse, passthrough, restore-all
       ========================================================================= */

    private View buildSettingsPage(Context ctx) {
        ScrollView scroll = new ScrollView(ctx);
        scroll.setBackground(UiStyle.roundedRect(ctx, UiStyle.BG_INPUT, UiStyle.BORDER_SUBTLE, 1f, 6f));

        LinearLayout settingsRoot = new LinearLayout(ctx);
        settingsRoot.setOrientation(VERTICAL);

        settingsColumnsHost = new LinearLayout(ctx);
        settingsColumnsHost.setOrientation(VERTICAL);
        int pad = UiStyle.dpInt(ctx, 8f);
        settingsColumnsHost.setPadding(pad, pad, pad, pad);
        settingsRoot.addView(settingsColumnsHost, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        settingsColLeft = new LinearLayout(ctx);
        settingsColLeft.setOrientation(VERTICAL);
        settingsColumnsHost.addView(settingsColLeft, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        settingsColRight = new LinearLayout(ctx);
        settingsColRight.setOrientation(VERTICAL);
        settingsColumnsHost.addView(settingsColRight, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        // Left column (portrait top half): Quick actions + core scan defaults
        settingsRestoreAllBtn = UiStyle.makeButton(
                ctx, "恢复全部（解除全部冻结）",
                UiStyle.HEX_AMBER_BG, UiStyle.HEX_AMBER_PRESSED,
                UiStyle.HEX_AMBER, UiStyle.HEX_AMBER, 12.5f, 6f
        );
        settingsRestoreAllBtn.setTypeface(null, Typeface.BOLD);
        settingsRestoreAllBtn.setMinHeight(UiStyle.dpInt(ctx, 40f));
        settingsRestoreAllBtn.setOnClickListener(v -> triggerUnfreezeAll());
        LayoutParams raLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        raLp.bottomMargin = UiStyle.dpInt(ctx, 8f);
        settingsColLeft.addView(settingsRestoreAllBtn, raLp);

        // Passthrough mode (F-701: FLAG_NOT_TOUCHABLE + 5s auto recover)
        settingPassthrough = addSettingRow(ctx, settingsColLeft, "穿透模式（悬浮球不接收触摸）", v -> {
            if (passthroughActive) {
                showFeedback("当前已处于穿透模式");
                return;
            }
            if (callbacks != null) {
                callbacks.onPassthroughRequested(PASSTHROUGH_DURATION_MS);
            } else {
                showFeedback("当前宿主未绑定穿透模式");
            }
        });

        settingPassthroughHint = new TextView(ctx);
        settingPassthroughHint.setText(passthroughNotice);
        settingPassthroughHint.setTextColor(UiStyle.PROBE_PURPLE);
        settingPassthroughHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        LayoutParams phLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        phLp.bottomMargin = UiStyle.dpInt(ctx, 6f);
        phLp.leftMargin = UiStyle.dpInt(ctx, 4f);
        settingsColLeft.addView(settingPassthroughHint, phLp);

        // Auto-collapse on idle (15s no touch -> shrink back to floating ball)
        settingAutoCollapse = addSettingRow(ctx, settingsColLeft, "无操作自动收球", v -> {
            autoCollapseEnabled = !autoCollapseEnabled;
            saveSettings(ctx);
            if (autoCollapseEnabled) {
                resetAutoCollapseTimer();
            } else {
                cancelAutoCollapseTimer();
            }
            refreshSettingsViews();
            showFeedback(autoCollapseEnabled ? "已开启无操作自动收球（15秒）" : "已关闭无操作自动收球");
        });

        settingDefaultHex = addSettingRow(ctx, settingsColLeft, "默认 0x 十六进制", v -> {
            if (scanning) {
                return;
            }
            if (isFloatType(currentSelectedType())) {
                showFeedback("浮点类型 (f32/f64) 强制十进制");
                return;
            }
            setGlobalHexMode(!hexMode);
        });

        settingDefaultType = addSettingRow(ctx, settingsColLeft, "默认扫描类型", v -> {
            if (scanning) {
                return;
            }
            onTypeSelected((valueTypeIdx + 1) % NUMERIC_TYPE_COUNT);
        });

        settingDefaultScanMode = addSettingRow(ctx, settingsColLeft, "默认扫描模式", v -> {
            if (scanning) {
                return;
            }
            defaultScanModeIdx = (defaultScanModeIdx + 1) % DEFAULT_FIRST_SCAN_MODES.length;
            selectedMode = DEFAULT_FIRST_SCAN_MODES[defaultScanModeIdx];
            if (isSecondaryMode(selectedMode)) {
                secondaryModesExpanded = true;
            }
            saveSettings(ctx);
            syncSearchControlsState();
            refreshSettingsViews();
        });

        // Right column (portrait bottom half): alignment, probe, refresh, display & diagnostics
        settingDefaultAlign = addSettingRow(ctx, settingsColRight, "默认内存对齐", v -> {
            if (scanning) {
                return;
            }
            alignIdx = (alignIdx + 1) % ALIGNMENTS.length;
            saveSettings(ctx);
            syncSearchControlsState();
            refreshSettingsViews();
        });

        settingProbeDuration = addSettingRow(ctx, settingsColRight, "探针采样时长", v -> {
            probeDurationIdx = (probeDurationIdx + 1) % PROBE_DURATIONS_MS.length;
            saveSettings(ctx);
            refreshSettingsViews();
        });

        settingRefresh = addSettingRow(ctx, settingsColRight, "地址表刷新间隔", v -> {
            refreshIdx = (refreshIdx + 1) % REFRESH_MS.length;
            saveSettings(ctx);
            refreshSettingsViews();
            updateAddressStatusHeader();
        });

        settingScope = addSettingRow(ctx, settingsColRight, "扫描范围（只读）", v ->
                showFeedback("当前引擎固定扫描所有可写映射区 (rw-p / rw-s)"));

        settingAutoRetract = addSettingRow(ctx, settingsColRight, "悬浮球贴边半缩进", v -> {
            autoRetractSetting = !autoRetractSetting;
            saveSettings(ctx);
            refreshSettingsViews();
            if (callbacks != null) {
                callbacks.onAutoRetractSettingChanged(autoRetractSetting);
            }
        });

        settingOpacity = addSettingRow(ctx, settingsColRight, "面板不透明度", v -> {
            opacityIdx = (opacityIdx + 1) % PANEL_ALPHAS.length;
            applyOpacity();
            saveSettings(ctx);
            refreshSettingsViews();
        });

        settingDiagnostics = new TextView(ctx);
        settingDiagnostics.setTextColor(UiStyle.TEXT_MUTED);
        settingDiagnostics.setTypeface(Typeface.MONOSPACE);
        settingDiagnostics.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        LayoutParams dLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        dLp.topMargin = UiStyle.dpInt(ctx, 4f);
        settingsColRight.addView(settingDiagnostics, dLp);

        // 版本记录（内置 ChangelogData：全部版本号 + 更新描述，从新到旧）
        LayoutParams vhLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        vhLp.leftMargin = pad;
        vhLp.rightMargin = pad;
        vhLp.bottomMargin = UiStyle.dpInt(ctx, 8f);
        settingsRoot.addView(buildVersionHistorySection(ctx), vhLp);

        scroll.addView(settingsRoot, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        return scroll;
    }

    /** 设置页底部：注入端内置版本记录（当前版本 + 全部版本号与更新描述，从新到旧）。 */
    private View buildVersionHistorySection(Context ctx) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(VERTICAL);

        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(ctx);
        title.setText("版本记录");
        title.setTextColor(UiStyle.TEXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        title.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        head.addView(title, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView badge = new TextView(ctx);
        badge.setText("v" + ChangelogData.VERSION + " · 当前");
        badge.setTextColor(UiStyle.SUCCESS);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        badge.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        badge.setSingleLine(true);
        badge.setPadding(UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 2f),
                UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 2f));
        badge.setBackground(UiStyle.roundedRect(ctx, UiStyle.SUCCESS_BG, UiStyle.SUCCESS, 1f, 8f));
        head.addView(badge, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        LayoutParams headLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        headLp.bottomMargin = UiStyle.dpInt(ctx, 3f);
        box.addView(head, headLp);

        TextView sub = new TextView(ctx);
        sub.setText("共 " + ChangelogData.COUNT + " 个版本 · 按版本号从新到旧排列");
        sub.setTextColor(UiStyle.TEXT_MUTED);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        LayoutParams subLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        subLp.bottomMargin = UiStyle.dpInt(ctx, 5f);
        box.addView(sub, subLp);

        int cardPad = UiStyle.dpInt(ctx, 7f);
        for (int i = 0; i < ChangelogData.COUNT; i++) {
            boolean current = ChangelogData.VERSIONS[i].equals(ChangelogData.VERSION);

            LinearLayout card = new LinearLayout(ctx);
            card.setOrientation(VERTICAL);
            card.setBackground(UiStyle.roundedRect(
                    ctx, UiStyle.BG_INPUT,
                    current ? UiStyle.ACCENT : UiStyle.BORDER_SUBTLE, 1f, 6f));
            card.setPadding(cardPad, cardPad, cardPad, cardPad);

            TextView verLine = new TextView(ctx);
            String date = ChangelogData.DATES[i] == null ? "" : ChangelogData.DATES[i];
            verLine.setText("v" + ChangelogData.VERSIONS[i] + (date.isEmpty() ? "" : "  ·  " + date));
            verLine.setTextColor(current ? UiStyle.SUCCESS : UiStyle.ACCENT);
            verLine.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            verLine.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
            verLine.setSingleLine(true);
            card.addView(verLine, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

            String relTitle = ChangelogData.TITLES[i];
            if (relTitle != null && !relTitle.isEmpty()) {
                TextView titleTv = new TextView(ctx);
                titleTv.setText(relTitle);
                titleTv.setTextColor(UiStyle.TEXT_PRIMARY);
                titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                titleTv.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
                LayoutParams tLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
                tLp.topMargin = UiStyle.dpInt(ctx, 3f);
                card.addView(titleTv, tLp);
            }

            String[] notes = ChangelogData.NOTES[i];
            if (notes != null) {
                for (String note : notes) {
                    if (note == null || note.isEmpty()) {
                        continue;
                    }
                    TextView noteTv = new TextView(ctx);
                    noteTv.setText("· " + note);
                    noteTv.setTextColor(UiStyle.TEXT_SECONDARY);
                    noteTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
                    noteTv.setLineSpacing(UiStyle.dp(ctx, 1.5f), 1f);
                    LayoutParams nLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
                    nLp.topMargin = UiStyle.dpInt(ctx, 2f);
                    card.addView(noteTv, nLp);
                }
            }

            LayoutParams cLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            cLp.bottomMargin = UiStyle.dpInt(ctx, 5f);
            box.addView(card, cLp);
        }
        return box;
    }

    private TextView addSettingRow(Context ctx, LinearLayout parent, String title, OnClickListener onClick) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setClickable(true);
        row.setFocusable(false);
        row.setMinimumHeight(UiStyle.dpInt(ctx, 44f));
        int hPad = UiStyle.dpInt(ctx, 10f);
        int vPad = UiStyle.dpInt(ctx, 6f);
        row.setPadding(hPad, vPad, hPad, vPad);
        row.setBackground(UiStyle.selectableRounded(
                ctx, UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED, UiStyle.BORDER_SUBTLE, 1f, 6f
        ));
        row.setOnClickListener(onClick);

        TextView label = new TextView(ctx);
        label.setText(title);
        label.setTextColor(UiStyle.TEXT_PRIMARY);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(label, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView value = new TextView(ctx);
        value.setTextColor(UiStyle.ACCENT);
        value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        value.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        value.setSingleLine(true);
        LayoutParams vLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        vLp.leftMargin = UiStyle.dpInt(ctx, 6f);
        row.addView(value, vLp);

        LayoutParams rLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        rLp.bottomMargin = UiStyle.dpInt(ctx, 5f);
        parent.addView(row, rLp);
        settingsRowViews.add(row);
        return value;
    }

    /* =========================================================================
       Embedded Self-Drawn Keypad Wiring
       ========================================================================= */

    private StringBuilder activeInputBuffer() {
        switch (inputTarget) {
            case SEARCH_VALUE_1:
                return isBytesSelected() ? bytesSearchBuf : searchBuf1;
            case SEARCH_VALUE_2:
                return searchBuf2;
            case RESULT_VALUE:
            case ADDRESS_VALUE:
            case MANUAL_ADDRESS:
            case HEX_JUMP_ADDRESS:
            case HEX_EDIT_BYTE:
            case STRUCT_ADDR:
            case STRUCT_STRIDE:
            case STRUCT_COUNT:
            default:
                return editBuf;
        }
    }

    private void syncKeypadForCurrentTarget() {
        if (inputTarget == InputTarget.SEARCH_VALUE_1 && isBytesSelected()) {
            keypad.setBytesMode(true);
            return;
        }
        keypad.setBytesMode(false);
        if (inputTarget == InputTarget.MANUAL_ADDRESS
                || inputTarget == InputTarget.HEX_JUMP_ADDRESS
                || inputTarget == InputTarget.HEX_EDIT_BYTE
                || inputTarget == InputTarget.STRUCT_ADDR) {
            keypad.setHexToggleEnabled(true);
            keypad.setDecimalPointEnabled(false);
            keypad.setHexMode(true);
            return;
        }
        if (inputTarget == InputTarget.STRUCT_STRIDE || inputTarget == InputTarget.STRUCT_COUNT) {
            keypad.setHexToggleEnabled(false);
            keypad.setDecimalPointEnabled(false);
            keypad.setHexMode(false);
            return;
        }
        int targetType;
        if (inputTarget == InputTarget.RESULT_VALUE) {
            targetType = activeScanType;
        } else if (inputTarget == InputTarget.ADDRESS_VALUE
                && editingAddressIndex >= 0 && editingAddressIndex < addressEntries.size()) {
            targetType = typeCodeFromName(addressEntries.get(editingAddressIndex).type);
        } else {
            targetType = currentSelectedType();
        }
        boolean isFloat = isFloatType(targetType);
        keypad.setHexToggleEnabled(!isFloat);
        keypad.setDecimalPointEnabled(isFloat);
        keypad.setHexMode(!isFloat && hexMode);
    }

    private void wireKeypad() {
        keypad.setListener(new Keypad.Listener() {
            @Override
            public void onCharInput(char ch) {
                StringBuilder buf = activeInputBuffer();
                if (inputTarget == InputTarget.SEARCH_VALUE_1 && isBytesSelected()) {
                    if (buf.length() >= 128) {
                        return;
                    }
                    char upper = Character.toUpperCase(ch);
                    if ((upper >= '0' && upper <= '9') || (upper >= 'A' && upper <= 'F') || upper == '?') {
                        buf.append(upper);
                        refreshInputDisplay();
                    }
                    return;
                }
                int maxLen = (inputTarget == InputTarget.HEX_EDIT_BYTE) ? 2
                        : (inputTarget == InputTarget.STRUCT_COUNT) ? 2
                        : (inputTarget == InputTarget.STRUCT_STRIDE) ? 4
                        : (inputTarget == InputTarget.HEX_JUMP_ADDRESS
                            || inputTarget == InputTarget.MANUAL_ADDRESS
                            || inputTarget == InputTarget.STRUCT_ADDR) ? 16
                        : 24;
                if (buf.length() >= maxLen) {
                    return;
                }
                if ((inputTarget == InputTarget.STRUCT_STRIDE || inputTarget == InputTarget.STRUCT_COUNT)
                        && (ch < '0' || ch > '9')) {
                    return;
                }
                if (ch == '.' && buf.indexOf(".") >= 0) {
                    return;
                }
                if (ch == '-') {
                    if (buf.length() > 0) {
                        if (buf.charAt(0) == '-') {
                            buf.deleteCharAt(0);
                        } else {
                            buf.insert(0, '-');
                        }
                        refreshInputDisplay();
                        return;
                    }
                }
                buf.append(ch);
                refreshInputDisplay();
            }

            @Override
            public void onBackspace() {
                StringBuilder buf = activeInputBuffer();
                if (buf.length() > 0) {
                    buf.deleteCharAt(buf.length() - 1);
                    refreshInputDisplay();
                }
            }

            @Override
            public void onClear() {
                activeInputBuffer().setLength(0);
                refreshInputDisplay();
            }

            @Override
            public void onConfirm() {
                handleKeypadConfirm();
            }

            @Override
            public void onHexModeChanged(boolean hexEnabled) {
                if (inputTarget == InputTarget.SEARCH_VALUE_1 && isBytesSelected()) {
                    keypad.setBytesMode(true);
                    return;
                }
                if (inputTarget == InputTarget.MANUAL_ADDRESS
                        || inputTarget == InputTarget.HEX_JUMP_ADDRESS
                        || inputTarget == InputTarget.HEX_EDIT_BYTE
                        || inputTarget == InputTarget.STRUCT_ADDR) {
                    keypad.setHexMode(true);
                    return;
                }
                if (inputTarget == InputTarget.STRUCT_STRIDE || inputTarget == InputTarget.STRUCT_COUNT) {
                    keypad.setHexMode(false);
                    return;
                }
                setGlobalHexMode(hexEnabled);
            }
        });
    }

    private void handleKeypadConfirm() {
        if (inputTarget == InputTarget.SEARCH_VALUE_1) {
            if (isBytesSelected()) {
                keypadVisible = false;
                updateKeypadVisibility();
                setStatusText("已输入字节串，点击首次扫描");
                return;
            }
            if (modeNeedsValue2(selectedMode) && searchBuf2.length() == 0) {
                inputTarget = InputTarget.SEARCH_VALUE_2;
                refreshInputDisplay();
                setStatusText("请输入范围上限");
                return;
            }
            keypadVisible = false;
            updateKeypadVisibility();
            setStatusText("已输入数值，点击首次/再次扫描");
        } else if (inputTarget == InputTarget.SEARCH_VALUE_2) {
            keypadVisible = false;
            updateKeypadVisibility();
            setStatusText("已输入范围，点击首次扫描");
        } else if (inputTarget == InputTarget.RESULT_VALUE) {
            submitResultRowWrite();
        } else if (inputTarget == InputTarget.ADDRESS_VALUE) {
            submitAddressEntryWrite();
        } else if (inputTarget == InputTarget.MANUAL_ADDRESS) {
            String raw = editBuf.toString().trim();
            if (!raw.isEmpty()) {
                Long parsedAddr = parseUnsignedHexLong(raw);
                if (parsedAddr != null) {
                    AddressEntry entry = new AddressEntry(
                            "地址#" + (nextAddrLabelSeq++),
                            parsedAddr,
                            isBytesSelected() ? "i32" : safeTypeName(currentSelectedType()),
                            "—",
                            false
                    );
                    editBuf.setLength(0);
                    addressInputBanner.setVisibility(GONE);
                    keypadVisible = false;
                    updateKeypadVisibility();
                    addAddressEntry(entry);
                    pollAddressValuesAsync();
                    setStatusText("已添加 " + formatAddr(parsedAddr));
                } else {
                    showFeedback("无效十六进制地址: " + raw);
                }
            }
        } else if (inputTarget == InputTarget.HEX_JUMP_ADDRESS) {
            String raw = editBuf.toString().trim();
            Long parsedAddr = parseUnsignedHexLong(raw);
            if (parsedAddr == null) {
                showFeedback("无效十六进制地址: " + raw);
                return;
            }
            editBuf.setLength(0);
            inputTarget = InputTarget.SEARCH_VALUE_1;
            keypadVisible = false;
            if (hexView != null) {
                hexView.setJumpInputState(false, "");
                hexView.jumpTo(parsedAddr);
            }
            updateKeypadVisibility();
            setStatusText("已跳转 " + formatAddr(parsedAddr));
        } else if (inputTarget == InputTarget.HEX_EDIT_BYTE) {
            if (hexView != null) {
                boolean accepted = hexView.submitByteEdit(editBuf.toString());
                if (accepted) {
                    editBuf.setLength(0);
                    inputTarget = InputTarget.SEARCH_VALUE_1;
                    keypadVisible = false;
                    updateKeypadVisibility();
                }
            }
        } else if (inputTarget == InputTarget.STRUCT_ADDR) {
            String raw = editBuf.toString().trim();
            Long parsedAddr = parseUnsignedHexLong(raw);
            if (parsedAddr == null) {
                showFeedback("无效十六进制地址: " + raw);
                return;
            }
            editBuf.setLength(0);
            inputTarget = InputTarget.SEARCH_VALUE_1;
            keypadVisible = false;
            if (structView != null) {
                structView.setBaseAddr(parsedAddr, true);
            }
            updateKeypadVisibility();
            setStatusText("结构体: " + formatAddr(parsedAddr));
        } else if (inputTarget == InputTarget.STRUCT_STRIDE) {
            String raw = editBuf.toString().trim();
            int val;
            try {
                val = Integer.parseInt(raw);
            } catch (NumberFormatException nfe) {
                showFeedback("请输入有效正整数步长 (1~1024)");
                return;
            }
            if (val < StructView.MIN_STRIDE || val > StructView.MAX_STRIDE) {
                showFeedback("步长范围需在 " + StructView.MIN_STRIDE + "~" + StructView.MAX_STRIDE + " 字节");
                return;
            }
            editBuf.setLength(0);
            inputTarget = InputTarget.SEARCH_VALUE_1;
            keypadVisible = false;
            if (structView != null) {
                structView.setStride(val, false, true);
            }
            updateKeypadVisibility();
            setStatusText("结构体步长: " + val + "B");
        } else if (inputTarget == InputTarget.STRUCT_COUNT) {
            String raw = editBuf.toString().trim();
            int val;
            try {
                val = Integer.parseInt(raw);
            } catch (NumberFormatException nfe) {
                showFeedback("请输入有效条数 (1~64)");
                return;
            }
            if (val < StructView.MIN_COUNT || val > StructView.MAX_COUNT) {
                showFeedback("条数范围需在 " + StructView.MIN_COUNT + "~" + StructView.MAX_COUNT);
                return;
            }
            editBuf.setLength(0);
            inputTarget = InputTarget.SEARCH_VALUE_1;
            keypadVisible = false;
            if (structView != null) {
                structView.setCount(val, true);
            }
            updateKeypadVisibility();
            setStatusText("结构体条数: " + val);
        }
    }

    private void submitAddressEntryWrite() {
        String raw = editBuf.toString().trim();
        if (editingAddressIndex < 0 || editingAddressIndex >= addressEntries.size() || raw.isEmpty()) {
            return;
        }
        final int idx = editingAddressIndex;
        final AddressEntry entry = addressEntries.get(idx);
        if (isAddrProbing(entry.address)) {
            showFeedback("该地址正在探测，请先取消探针");
            return;
        }
        final int type = typeCodeFromName(entry.type);
        final boolean effHex = effectiveHexMode(type);

        boolean useLongApi = false;
        long longVal = 0L;
        double doubleVal = 0.0;
        if (isIntType(type)) {
            Long parsedLong = parseIntLong(raw, type, effHex);
            if (parsedLong != null) {
                useLongApi = true;
                longVal = parsedLong;
                doubleVal = (double) parsedLong;
            }
        }
        if (!useLongApi) {
            Double parsed = parseValueWithFeedback(raw, type, effHex);
            if (parsed == null) {
                return;
            }
            doubleVal = parsed;
        }
        final boolean fUseLong = useLongApi;
        final long fLongVal = longVal;
        final double val = doubleVal;
        if (callbacks != null) {
            callbacks.onWriteAddress(entry, raw, effHex);
        }

        boolean submitted = executeSafe(ioExecutor, () -> {
            int rc = 0;
            long freshRaw = 0L;
            boolean updatedFreeze = false;
            String err = null;
            try {
                Integer liveFrozenType = liveFrozenTypeByAddr.get(entry.address);
                boolean shouldFreeze = (liveFrozenType != null && liveFrozenType == type);
                if (shouldFreeze) {
                    rc = fUseLong
                            ? nativeFreezeInt(entry.address, type, fLongVal)
                            : Native.freeze(entry.address, type, val);
                    updatedFreeze = (rc == 1);
                } else {
                    rc = fUseLong
                            ? nativeWriteInt(entry.address, type, fLongVal)
                            : Native.write(entry.address, type, val);
                }
                if (rc == 1) {
                    freshRaw = Native.readRaw(entry.address, type);
                }
            } catch (UnsatisfiedLinkError ule) {
                err = "写入失败：Native 库未加载";
            } catch (Throwable t) {
                err = "写入异常: " + t.getMessage();
            }

            final int finalRc = rc;
            final long finalRaw = freshRaw;
            final boolean finalUpdatedFreeze = updatedFreeze;
            final String finalErr = err;
            mainHandler.post(() -> {
                if (finalErr != null) {
                    showFeedback(finalErr);
                    return;
                }
                if (finalRc == 1) {
                    entry.rawValue = finalRaw;
                    entry.hasRawValue = true;
                    entry.value = formatRawForDisplay(finalRaw, type, effHex);
                    if (finalUpdatedFreeze && entry.frozen) {
                        entry.freezeValue = val;
                        entry.freezeLongValue = fLongVal;
                        entry.freezeIsInt = fUseLong;
                    }
                    updateSearchRowInPlace(entry.address, type, finalRaw, entry.value, -1);
                    editingAddressIndex = -1;
                    editBuf.setLength(0);
                    addressInputBanner.setVisibility(GONE);
                    keypadVisible = false;
                    updateKeypadVisibility();
                    renderAddressTable();
                    showFeedback("已写入 " + formatAddr(entry.address) + " = " + entry.value);
                } else {
                    showFeedback("写入失败（地址不可写或数值被拒）");
                }
            });
        });
        if (!submitted) {
            showFeedback("写入任务提交失败，请重试");
        }
    }

    private void focusAddressInputTarget(InputTarget target, int addressIndex) {
        this.inputTarget = target;
        this.editingAddressIndex = addressIndex;
        this.editBuf.setLength(0);
        syncKeypadForCurrentTarget();
        refreshInputDisplay();
        updateKeypadVisibility();
    }

    private void refreshInputDisplay() {
        int selType = currentSelectedType();
        boolean isBytes = (selType == T_BYTES);
        boolean effHex = effectiveHexMode(selType);

        if (isBytes) {
            boolean v1Focused = (activeTab == TAB_SEARCH && inputTarget == InputTarget.SEARCH_VALUE_1 && keypadVisible);
            styleValueBox(
                    valueDisplayView,
                    formatBytesPatternInput(bytesSearchBuf.toString()),
                    "",
                    true,
                    v1Focused,
                    true,
                    "点击输入字节串 (如 A1 ?? FF)"
            );
            styleValueBox(value2DisplayView, "", "", false, false, false, "");
        } else {
            String prefix = effHex ? "0x" : "";

            boolean needV1 = modeNeedsValue1(selectedMode);
            boolean v1Focused = (activeTab == TAB_SEARCH && inputTarget == InputTarget.SEARCH_VALUE_1 && keypadVisible && needV1);
            styleValueBox(
                    valueDisplayView,
                    searchBuf1.toString(),
                    prefix,
                    needV1,
                    v1Focused,
                    effHex,
                    modeNeedsValue2(selectedMode) ? "下限 v1" : (needV1 ? (effHex ? "0x..." : "点击输入数值") : "无需输入 (" + modeLabel(selectedMode) + ")")
            );

            boolean needV2 = modeNeedsValue2(selectedMode);
            boolean v2Focused = (activeTab == TAB_SEARCH && inputTarget == InputTarget.SEARCH_VALUE_2 && keypadVisible && needV2);
            styleValueBox(
                    value2DisplayView,
                    searchBuf2.toString(),
                    prefix,
                    needV2,
                    v2Focused,
                    effHex,
                    effHex ? "上限 0x..." : "上限 v2"
            );
        }

        if (activeTab == TAB_SEARCH && inputTarget == InputTarget.RESULT_VALUE && editingResultPosition >= 0) {
            String editPrefix = effectiveHexMode(activeScanType) ? "0x" : "";
            String typed = editBuf.toString();
            // In landscape keypad mode, landscapeKeypadBanner already renders the live edit target above the keys
            resultEditBannerRow.setVisibility((landscapeMode && keypadVisible) ? GONE : VISIBLE);
            resultEditBannerText.setText(
                    "改 " + formatAddr(editingResultAddress)
                            + " (" + safeTypeName(activeScanType) + ", 原 " + editingResultOldDisplay + ") -> "
                            + editPrefix + typed + "▎"
            );
        } else if (resultEditBannerRow != null) {
            resultEditBannerRow.setVisibility(GONE);
        }

        if (activeTab == TAB_ADDRESSES && inputTarget == InputTarget.MANUAL_ADDRESS) {
            addressInputBanner.setVisibility((landscapeMode && keypadVisible) ? GONE : VISIBLE);
            addressInputBanner.setText("新增地址: 0x" + editBuf + "▎ (按确定添加)");
        } else if (activeTab == TAB_ADDRESSES && inputTarget == InputTarget.ADDRESS_VALUE
                && editingAddressIndex >= 0 && editingAddressIndex < addressEntries.size()) {
            AddressEntry entry = addressEntries.get(editingAddressIndex);
            int entryType = typeCodeFromName(entry.type);
            String ePrefix = effectiveHexMode(entryType) ? "0x" : "";
            addressInputBanner.setVisibility((landscapeMode && keypadVisible) ? GONE : VISIBLE);
            addressInputBanner.setText("改值 " + formatAddr(entry.address) + " -> " + ePrefix + editBuf + "▎");
        } else if (addressInputBanner != null) {
            addressInputBanner.setVisibility(GONE);
        }

        refreshLandscapeKeypadBanner(selType, isBytes, effHex);

        if (hexView != null) {
            boolean hexJumpFocused = (activeTab == TAB_HEX && !structViewActive && inputTarget == InputTarget.HEX_JUMP_ADDRESS && keypadVisible);
            hexView.setJumpInputState(hexJumpFocused, hexJumpFocused ? editBuf.toString() : "");
            if (activeTab == TAB_HEX && !structViewActive && inputTarget == InputTarget.HEX_EDIT_BYTE) {
                hexView.setByteEditDraft(editBuf.toString());
            }
        }
        if (structView != null) {
            if (activeTab == TAB_HEX && structViewActive && keypadVisible) {
                if (inputTarget == InputTarget.STRUCT_ADDR) {
                    structView.setFocusState(StructView.FocusField.ADDR, editBuf.toString());
                } else if (inputTarget == InputTarget.STRUCT_STRIDE) {
                    structView.setFocusState(StructView.FocusField.STRIDE, editBuf.toString());
                } else if (inputTarget == InputTarget.STRUCT_COUNT) {
                    structView.setFocusState(StructView.FocusField.COUNT, editBuf.toString());
                } else {
                    structView.setFocusState(StructView.FocusField.NONE, "");
                }
            } else {
                structView.setFocusState(StructView.FocusField.NONE, "");
            }
        }
    }

    private void styleValueBox(
            TextView box,
            String content,
            String prefix,
            boolean enabled,
            boolean focused,
            boolean isHex,
            String placeholder
    ) {
        box.setEnabled(enabled && !scanning);
        box.setAlpha((enabled && !scanning) ? 1f : 0.45f);
        Drawable targetBg;
        if (!enabled) {
            targetBg = valueBoxBgDisabled;
        } else if (focused) {
            targetBg = isHex ? valueBoxBgFocusHex : valueBoxBgFocusAccent;
        } else {
            targetBg = valueBoxBgNormal;
        }
        if (box.getBackground() != targetBg) {
            box.setBackground(targetBg);
        }
        if (!enabled || content.isEmpty()) {
            box.setText(placeholder);
            box.setTextColor(UiStyle.TEXT_MUTED);
        } else {
            box.setText(prefix + content + (focused ? "▎" : ""));
            box.setTextColor(isHex ? UiStyle.HEX_AMBER : UiStyle.TEXT_PRIMARY);
        }
    }

    private void refreshLandscapeKeypadBanner(int selType, boolean isBytes, boolean effHex) {
        if (!landscapeMode || !keypadVisible || activeTab == TAB_SETTINGS) {
            return;
        }
        String text;
        int color = UiStyle.TEXT_PRIMARY;
        if (inputTarget == InputTarget.SEARCH_VALUE_1) {
            if (isBytes) {
                String pat = formatBytesPatternInput(bytesSearchBuf.toString());
                text = "Bytes: " + (pat.isEmpty() ? "…" : pat) + "▎";
                color = UiStyle.HEX_AMBER;
            } else if (modeNeedsValue2(selectedMode)) {
                String prefix = effHex ? "0x" : "";
                text = "下限: " + prefix + searchBuf1 + "▎  ~ " + prefix + (searchBuf2.length() > 0 ? searchBuf2 : "?");
                color = effHex ? UiStyle.HEX_AMBER : UiStyle.ACCENT;
            } else {
                String prefix = effHex ? "0x" : "";
                text = safeTypeName(selType) + " " + modeLabel(selectedMode) + ": " + prefix + searchBuf1 + "▎";
                color = effHex ? UiStyle.HEX_AMBER : UiStyle.TEXT_PRIMARY;
            }
        } else if (inputTarget == InputTarget.SEARCH_VALUE_2) {
            String prefix = effHex ? "0x" : "";
            text = "上限: " + prefix + searchBuf2 + "▎  (下限 " + prefix + searchBuf1 + ")";
            color = effHex ? UiStyle.HEX_AMBER : UiStyle.ACCENT;
        } else if (inputTarget == InputTarget.RESULT_VALUE) {
            String prefix = effectiveHexMode(activeScanType) ? "0x" : "";
            text = "改 " + formatCompactAddr(editingResultAddress) + " -> " + prefix + editBuf + "▎";
            color = UiStyle.HEX_AMBER;
        } else if (inputTarget == InputTarget.MANUAL_ADDRESS) {
            text = "新增地址: 0x" + editBuf + "▎";
            color = UiStyle.HEX_AMBER;
        } else if (inputTarget == InputTarget.ADDRESS_VALUE
                && editingAddressIndex >= 0 && editingAddressIndex < addressEntries.size()) {
            AddressEntry entry = addressEntries.get(editingAddressIndex);
            String prefix = effectiveHexMode(typeCodeFromName(entry.type)) ? "0x" : "";
            text = "改值 " + formatCompactAddr(entry.address) + " -> " + prefix + editBuf + "▎";
            color = UiStyle.HEX_AMBER;
        } else if (inputTarget == InputTarget.HEX_JUMP_ADDRESS) {
            text = "跳转 Hex: 0x" + editBuf + "▎";
            color = UiStyle.HEX_AMBER;
        } else if (inputTarget == InputTarget.HEX_EDIT_BYTE) {
            text = "改字节: " + (editBuf.length() == 0 ? "??" : editBuf) + "▎";
            color = UiStyle.HEX_AMBER;
        } else if (inputTarget == InputTarget.STRUCT_ADDR) {
            text = "结构体地址: 0x" + editBuf + "▎";
            color = UiStyle.HEX_AMBER;
        } else if (inputTarget == InputTarget.STRUCT_STRIDE) {
            text = "结构体步长(B): " + editBuf + "▎";
            color = UiStyle.ACCENT;
        } else if (inputTarget == InputTarget.STRUCT_COUNT) {
            text = "结构体条数: " + editBuf + "▎";
            color = UiStyle.ACCENT;
        } else {
            text = "输入: " + editBuf + "▎";
        }
        landscapeKeypadBannerText.setText(text);
        landscapeKeypadBannerText.setTextColor(color);
        landscapeKeypadCancelBtn.setText(
                (inputTarget == InputTarget.RESULT_VALUE || inputTarget == InputTarget.HEX_EDIT_BYTE)
                        ? "取消" : "收起"
        );
    }

    private void updateKeypadVisibility() {
        boolean show = keypadVisible && (activeTab != TAB_SETTINGS);
        keypadHost.setVisibility(show ? VISIBLE : GONE);
        keypadToggleBtn.setText(show ? "隐键盘" : (landscapeMode ? "键盘" : "显键盘"));
        syncLandscapeColumnsForKeypad();
        updateResponsiveLayoutMetrics();
        refreshInputDisplay();
    }

    private boolean shouldRunAddressRefresh() {
        return panelShown
                && activeTab == TAB_ADDRESSES
                && !addressEntries.isEmpty()
                && getVisibility() == VISIBLE;
    }

    private void scheduleAddressRefresh() {
        if (!shouldRunAddressRefresh() || addrRefreshScheduled) {
            return;
        }
        addrRefreshScheduled = true;
        mainHandler.postDelayed(addrRefreshTick, REFRESH_MS[refreshIdx]);
    }

    private void stopAddressRefresh() {
        addrRefreshScheduled = false;
        mainHandler.removeCallbacks(addrRefreshTick);
    }

    private void pollAddressValuesAsync() {
        if (addrRefreshInFlight || addressEntries.isEmpty()) {
            scheduleAddressRefresh();
            return;
        }
        final int n = addressEntries.size();
        final long[] addrs = new long[n];
        final int[] types = new int[n];
        for (int i = 0; i < n; i++) {
            AddressEntry e = addressEntries.get(i);
            addrs[i] = e.address;
            types[i] = typeCodeFromName(e.type);
        }
        addrRefreshInFlight = true;

        boolean submitted = executeSafe(ioExecutor, () -> {
            final long[] raws = new long[n];
            final boolean[] mapped = new boolean[n];
            int frozenCount = -1;
            try {
                for (int i = 0; i < n; i++) {
                    boolean isMap = true;
                    try {
                        isMap = Native.isMapped(addrs[i]);
                    } catch (UnsatisfiedLinkError ignored) {
                        isMap = true;
                    } catch (Throwable ignored) {
                        isMap = true;
                    }
                    mapped[i] = isMap;
                    if (isMap) {
                        try {
                            raws[i] = Native.readRaw(addrs[i], types[i]);
                        } catch (Throwable ignored) {
                            mapped[i] = false;
                        }
                    }
                }
                try {
                    frozenCount = Native.frozenCount();
                } catch (Throwable ignored) {
                }
            } finally {
                final int finalFrozenCount = frozenCount;
                mainHandler.post(() -> {
                    addrRefreshInFlight = false;
                    if (finalFrozenCount >= 0) {
                        nativeFrozenCountCache = finalFrozenCount;
                    }
                    Map<Long, AddressEntry> updatedMap = new HashMap<>(addressEntries.size() * 2);
                    Map<Long, Integer> addrToIdx = new HashMap<>(addressEntries.size() * 2);
                    for (int j = 0; j < addressEntries.size(); j++) {
                        addrToIdx.put(addressEntries.get(j).address, j);
                    }
                    for (int i = 0; i < n; i++) {
                        Integer jObj = addrToIdx.get(addrs[i]);
                        if (jObj != null) {
                            AddressEntry e = addressEntries.get(jObj);
                            e.mapped = mapped[i];
                            if (mapped[i]) {
                                e.rawValue = raws[i];
                                e.hasRawValue = true;
                                e.value = formatRawForDisplay(raws[i], types[i], effectiveHexMode(types[i]));
                            } else {
                                e.value = "—";
                            }
                            updatedMap.put(e.address, e);
                        }
                    }
                    refreshVisibleAddressValueViews(updatedMap);
                    updateAddressStatusHeader();
                    scheduleAddressRefresh();
                });
            }
        });
        if (!submitted) {
            addrRefreshInFlight = false;
        }
    }

    private void refreshVisibleAddressValueViews(Map<Long, AddressEntry> updatedByAddr) {
        if (addressListView == null || updatedByAddr == null || updatedByAddr.isEmpty()) {
            return;
        }
        int childCount = addressListView.getChildCount();
        for (int i = 0; i < childCount; i++) {
            View child = addressListView.getChildAt(i);
            Object tag = child != null ? child.getTag() : null;
            if (tag instanceof AddressTableAdapter.AddressViewHolder) {
                AddressTableAdapter.AddressViewHolder h = (AddressTableAdapter.AddressViewHolder) tag;
                if (h.boundValid) {
                    AddressEntry e = updatedByAddr.get(h.boundAddr);
                    if (e != null) {
                        h.valBtn.setText(e.value);
                    }
                }
            }
        }
    }

    private void applyQuickLabel(String preset) {
        if (renamingAddressIndex >= 0 && renamingAddressIndex < addressEntries.size()) {
            AddressEntry entry = addressEntries.get(renamingAddressIndex);
            entry.label = preset;
            Log.i(Boot.TAG, "[ui] addr_rename addr=" + formatAddr(entry.address) + " label=" + preset);
            renamingAddressIndex = -1;
            if (quickLabelBar != null) {
                quickLabelBar.setVisibility(GONE);
            }
            renderAddressTable();
        }
    }

    private void toggleFreezeEntry(final int idx) {
        if (idx < 0 || idx >= addressEntries.size()) {
            return;
        }
        final AddressEntry entry = addressEntries.get(idx);
        if (isAddrProbing(entry.address)) {
            showFeedback("该地址正在探测，请先取消探针");
            return;
        }
        if (freezeInFlightAddrs.contains(entry.address)) {
            return;
        }
        final int type = typeCodeFromName(entry.type);
        final boolean targetFreeze = !entry.frozen;
        final String addrStr = formatAddr(entry.address);
        freezeInFlightAddrs.add(entry.address);
        if (!targetFreeze) {
            liveFrozenTypeByAddr.remove(entry.address);
            if (probePausedFreeze && probePausedFreezeAddr == entry.address) {
                probePausedFreeze = false;
            }
        }

        boolean submitted = executeSafe(ioExecutor, () -> {
            int rc = 0;
            double frozenVal = 0.0;
            long frozenLongVal = 0L;
            boolean frozenIsInt = isIntType(type);
            long freshRaw = entry.rawValue;
            int countAfter = -1;
            String err = null;
            try {
                if (targetFreeze) {
                    freshRaw = Native.readRaw(entry.address, type);
                    if (frozenIsInt) {
                        frozenLongVal = rawToSignedLong(freshRaw, type);
                        frozenVal = (double) frozenLongVal;
                        rc = nativeFreezeInt(entry.address, type, frozenLongVal);
                    } else {
                        frozenVal = rawToDouble(freshRaw, type);
                        rc = Native.freeze(entry.address, type, frozenVal);
                    }
                } else {
                    rc = Native.unfreeze(entry.address);
                }
                try {
                    countAfter = Native.frozenCount();
                } catch (Throwable ignored) {
                }
            } catch (UnsatisfiedLinkError ule) {
                err = "Native 库缺少 freeze/unfreeze 接口";
            } catch (Throwable t) {
                err = "冻结操作异常: " + t.getMessage();
            } finally {
                final int finalRc = rc;
                final double finalVal = frozenVal;
                final long finalLongVal = frozenLongVal;
                final boolean finalIsInt = frozenIsInt;
                final long finalRaw = freshRaw;
                final int finalCount = countAfter;
                final String finalErr = err;
                mainHandler.post(() -> {
                    freezeInFlightAddrs.remove(entry.address);
                    if (finalCount >= 0) {
                        nativeFrozenCountCache = finalCount;
                    }
                    if (finalErr != null) {
                        if (!targetFreeze && entry.frozen) {
                            liveFrozenTypeByAddr.put(entry.address, type);
                        }
                        Log.w(Boot.TAG, "[ui] freeze_err addr=" + addrStr + " err=" + finalErr);
                        showFeedback(finalErr);
                        renderAddressTable();
                        return;
                    }
                    // If entry was deleted while freeze request was in flight, ensure native unfreeze!
                    if (findAddressEntry(entry.address) != entry) {
                        if (targetFreeze && finalRc == 1) {
                            liveFrozenTypeByAddr.remove(entry.address);
                            executeSafe(ioExecutor, () -> {
                                int cnt = -1;
                                try {
                                    Native.unfreeze(entry.address);
                                    cnt = Native.frozenCount();
                                } catch (Throwable ignored) {
                                }
                                final int fCnt = cnt;
                                mainHandler.post(() -> {
                                    if (fCnt >= 0) {
                                        nativeFrozenCountCache = fCnt;
                                    }
                                    updateAddressStatusHeader();
                                });
                            });
                        }
                        renderAddressTable();
                        return;
                    }
                    if (targetFreeze) {
                        if (finalRc == 1) {
                            entry.frozen = true;
                            entry.freezeValue = finalVal;
                            entry.freezeLongValue = finalLongVal;
                            entry.freezeIsInt = finalIsInt;
                            entry.rawValue = finalRaw;
                            entry.hasRawValue = true;
                            entry.value = formatRawForDisplay(finalRaw, type, effectiveHexMode(type));
                            liveFrozenTypeByAddr.put(entry.address, type);
                            Log.i(Boot.TAG, "[ui] freeze_on addr=" + addrStr + " type=" + entry.type + " val=" + entry.value + " rc=1");
                            if (callbacks != null) {
                                callbacks.onFreezeToggled(entry, true);
                            }
                            renderAddressTable();
                            showFeedback("❄ 已冻结 " + addrStr + " = " + entry.value);
                        } else {
                            Log.w(Boot.TAG, "[ui] freeze_rejected addr=" + addrStr + " type=" + entry.type);
                            renderAddressTable();
                            showFeedback("冻结被拒（地址不可写或类型非法）");
                        }
                    } else {
                        entry.frozen = false;
                        liveFrozenTypeByAddr.remove(entry.address);
                        Log.i(Boot.TAG, "[ui] freeze_off addr=" + addrStr + " rc=" + finalRc);
                        if (callbacks != null) {
                            callbacks.onFreezeToggled(entry, false);
                        }
                        renderAddressTable();
                        showFeedback("已取消冻结 " + addrStr);
                    }
                });
            }
        });
        if (!submitted) {
            freezeInFlightAddrs.remove(entry.address);
            if (!targetFreeze && entry.frozen) {
                liveFrozenTypeByAddr.put(entry.address, type);
            }
            showFeedback("冻结任务提交失败，请重试");
        }
    }

    private void triggerUnfreezeAll() {
        probePausedFreeze = false;
        liveFrozenTypeByAddr.clear();
        boolean submitted = executeSafe(ioExecutor, () -> {
            String err = null;
            try {
                Native.unfreezeAll();
            } catch (UnsatisfiedLinkError ule) {
                err = "Native 库缺少 unfreezeAll";
            } catch (Throwable t) {
                err = "全部解冻异常: " + t.getMessage();
            }
            final String finalErr = err;
            mainHandler.post(() -> {
                nativeFrozenCountCache = 0;
                for (AddressEntry e : addressEntries) {
                    if (e.frozen) {
                        e.frozen = false;
                        if (callbacks != null) {
                            callbacks.onFreezeToggled(e, false);
                        }
                    }
                }
                renderAddressTable();
                Log.i(Boot.TAG, "[ui] unfreeze_all");
                if (finalErr != null) {
                    showFeedback(finalErr);
                } else {
                    showFeedback("已恢复全部（解除全部冻结）");
                }
            });
        });
        if (!submitted) {
            showFeedback("全部解冻任务提交失败");
        }
    }

    private void triggerClearAddresses() {
        stopAddressRefresh();
        boolean hadFrozen = probePausedFreeze || !liveFrozenTypeByAddr.isEmpty() || !freezeInFlightAddrs.isEmpty();
        for (AddressEntry e : addressEntries) {
            if (e.frozen) {
                hadFrozen = true;
                break;
            }
        }
        probePausedFreeze = false;
        liveFrozenTypeByAddr.clear();
        addressEntries.clear();
        editingAddressIndex = -1;
        renamingAddressIndex = -1;
        if (quickLabelBar != null) {
            quickLabelBar.setVisibility(GONE);
        }
        renderAddressTable();
        if (hadFrozen) {
            executeSafe(ioExecutor, () -> {
                try {
                    Native.unfreezeAll();
                } catch (Throwable t) {
                    Log.w(Boot.TAG, "[ui] clear unfreezeAll error: " + t.getMessage());
                }
                mainHandler.post(() -> {
                    nativeFrozenCountCache = 0;
                    updateAddressStatusHeader();
                });
            });
        }
        setStatusText("已清空地址表");
    }

    private void requestDeleteAddressEntry(int idx) {
        if (idx < 0 || idx >= addressEntries.size()) {
            return;
        }
        AddressEntry entry = addressEntries.get(idx);
        if (hasPendingDelete && pendingDeleteAddress == entry.address) {
            clearPendingDelete();
            deleteAddressEntry(idx);
            return;
        }
        hasPendingDelete = true;
        pendingDeleteAddress = entry.address;
        mainHandler.removeCallbacks(clearPendingDeleteTick);
        mainHandler.postDelayed(clearPendingDeleteTick, 3000L);
        renderAddressTable();
        showFeedback("再点一次确认删除 " + formatAddr(entry.address));
    }

    private void deleteAddressEntry(int idx) {
        if (idx < 0 || idx >= addressEntries.size()) {
            return;
        }
        clearPendingDelete();
        final AddressEntry removed = addressEntries.remove(idx);
        if (editingAddressIndex == idx) {
            editingAddressIndex = -1;
        } else if (editingAddressIndex > idx) {
            editingAddressIndex--;
        }
        if (renamingAddressIndex == idx) {
            renamingAddressIndex = -1;
            if (quickLabelBar != null) {
                quickLabelBar.setVisibility(GONE);
            }
        } else if (renamingAddressIndex > idx) {
            renamingAddressIndex--;
        }
        boolean wasPausedProbe = probePausedFreeze && probePausedFreezeAddr == removed.address;
        if (wasPausedProbe) {
            probePausedFreeze = false;
        }
        boolean needNativeUnfreeze = removed.frozen
                || liveFrozenTypeByAddr.remove(removed.address) != null
                || freezeInFlightAddrs.contains(removed.address)
                || wasPausedProbe;
        if (needNativeUnfreeze) {
            executeSafe(ioExecutor, () -> {
                int cnt = -1;
                try {
                    Native.unfreeze(removed.address);
                    cnt = Native.frozenCount();
                } catch (Throwable t) {
                    Log.w(Boot.TAG, "[ui] delete unfreeze error: " + t.getMessage());
                }
                final int finalCnt = cnt;
                mainHandler.post(() -> {
                    if (finalCnt >= 0) {
                        nativeFrozenCountCache = finalCnt;
                    }
                    updateAddressStatusHeader();
                });
            });
        }
        if (addressEntries.isEmpty()) {
            stopAddressRefresh();
        }
        renderAddressTable();
        Log.i(Boot.TAG, "[ui] addr_delete addr=" + formatAddr(removed.address));
    }

    private int countLocalFrozen() {
        int c = 0;
        for (AddressEntry e : addressEntries) {
            if (e.frozen) {
                c++;
            }
        }
        return c;
    }

    private void updateAddressStatusHeader() {
        int localFrozen = countLocalFrozen();
        int shownFrozen = Math.max(localFrozen, nativeFrozenCountCache);
        if (tabButtons[TAB_ADDRESSES] != null) {
            tabButtons[TAB_ADDRESSES].setText(
                    shownFrozen > 0
                            ? "地址表 (" + addressEntries.size() + "❄" + shownFrozen + ")"
                            : "地址表 (" + addressEntries.size() + ")"
            );
        }
        if (addressStatusView != null) {
            addressStatusView.setText(
                    "后台刷新 " + REFRESH_MS[refreshIdx] + "ms · 冻结中 " + shownFrozen + " 条 · 点地址进 Hex"
            );
            addressStatusView.setTextColor(shownFrozen > 0 ? UiStyle.HEX_AMBER : UiStyle.TEXT_MUTED);
        }
    }

    private void renderAddressTable() {
        updateAddressStatusHeader();
        if (quickLabelBar != null && (renamingAddressIndex < 0 || renamingAddressIndex >= addressEntries.size())) {
            quickLabelBar.setVisibility(GONE);
        }
        for (AddressEntry entry : addressEntries) {
            int typeCode = typeCodeFromName(entry.type);
            if (entry.hasRawValue && entry.mapped) {
                entry.value = formatRawForDisplay(entry.rawValue, typeCode, effectiveHexMode(typeCode));
            }
        }
        if (addressEmptyView != null) {
            addressEmptyView.setVisibility(addressEntries.isEmpty() ? VISIBLE : GONE);
        }
        if (addressAdapter != null) {
            addressAdapter.notifyDataSetChanged();
        }
    }

    /**
     * Virtualized ListView adapter for Address Table with ViewHolder & Drawable caching
     * (replaces full removeAllViews rebuilds).
     */
    private final class AddressTableAdapter extends BaseAdapter {
        private static final int ROW_STATE_NORMAL = 0;
        private static final int ROW_STATE_FROZEN = 1;
        private static final int ROW_STATE_PROBING = 2;
        private static final int ROW_STATE_EDITING = 3;

        private final class AddressViewHolder {
            final LinearLayout row;
            final TextView labelTv;
            final TextView typeTv;
            final TextView frozenBadge;
            final TextView addrTv;
            final TextView minusBtn;
            final TextView valBtn;
            final TextView plusBtn;
            final TextView hexBtn;
            final TextView probeBtn;
            final TextView freezeBtn;
            final TextView delBtn;

            final Drawable rowBgNormal;
            final Drawable rowBgFrozen;
            final Drawable rowBgProbing;
            final Drawable rowBgEditing;
            final Drawable valBgNormal;
            final Drawable valBgFrozen;
            final Drawable probeBgNormal;
            final Drawable probeBgActive;
            final Drawable freezeBgNormal;
            final Drawable freezeBgFrozen;
            final Drawable freezeBgDisabled;
            final Drawable delBgNormal;
            final Drawable delBgConfirm;

            int rowState = -1;
            int valState = -1;
            int probeState = -1;
            int freezeState = -1;
            int delState = -1;

            boolean boundValid = false;
            int boundIndex = -1;
            long boundAddr = 0L;
            int boundTypeCode = Native.T_I32;

            AddressViewHolder(
                    Context ctx,
                    LinearLayout row,
                    TextView labelTv,
                    TextView typeTv,
                    TextView frozenBadge,
                    TextView addrTv,
                    TextView minusBtn,
                    TextView valBtn,
                    TextView plusBtn,
                    TextView hexBtn,
                    TextView probeBtn,
                    TextView freezeBtn,
                    TextView delBtn
            ) {
                this.row = row;
                this.labelTv = labelTv;
                this.typeTv = typeTv;
                this.frozenBadge = frozenBadge;
                this.addrTv = addrTv;
                this.minusBtn = minusBtn;
                this.valBtn = valBtn;
                this.plusBtn = plusBtn;
                this.hexBtn = hexBtn;
                this.probeBtn = probeBtn;
                this.freezeBtn = freezeBtn;
                this.delBtn = delBtn;

                this.rowBgNormal = UiStyle.roundedRect(ctx, UiStyle.BG_SURFACE, UiStyle.BORDER_SUBTLE, 1f, 6f);
                this.rowBgFrozen = UiStyle.roundedRect(ctx, UiStyle.BG_FROZEN_ROW, UiStyle.HEX_AMBER, 1.4f, 6f);
                this.rowBgProbing = UiStyle.roundedRect(ctx, UiStyle.BG_PROBE_ROW, UiStyle.PROBE_PURPLE, 1.4f, 6f);
                this.rowBgEditing = UiStyle.roundedRect(ctx, UiStyle.BG_SURFACE, UiStyle.ACCENT, 1.4f, 6f);

                this.valBgNormal = UiStyle.selectableRounded(ctx, UiStyle.BG_INPUT, UiStyle.BG_SURFACE_PRESSED, UiStyle.ACCENT, 1f, 5f);
                this.valBgFrozen = UiStyle.selectableRounded(ctx, UiStyle.BG_INPUT, UiStyle.BG_SURFACE_PRESSED, UiStyle.HEX_AMBER, 1f, 5f);

                this.probeBgNormal = UiStyle.selectableRounded(ctx, UiStyle.PROBE_BG, UiStyle.PROBE_PRESSED, UiStyle.PROBE_PURPLE, 1f, 4f);
                this.probeBgActive = UiStyle.selectableRounded(ctx, UiStyle.DANGER_BG, UiStyle.DANGER_PRESSED, UiStyle.DANGER, 1f, 4f);

                this.freezeBgNormal = UiStyle.selectableRounded(ctx, UiStyle.BG_INPUT, UiStyle.BG_SURFACE_PRESSED, UiStyle.BORDER_SUBTLE, 1f, 4f);
                this.freezeBgFrozen = UiStyle.selectableRounded(ctx, UiStyle.HEX_AMBER_BG, UiStyle.HEX_AMBER_PRESSED, UiStyle.HEX_AMBER, 1f, 4f);
                this.freezeBgDisabled = UiStyle.roundedRect(ctx, UiStyle.BG_KEY_DISABLED, UiStyle.BORDER_DISABLED, 1f, 4f);

                this.delBgNormal = UiStyle.selectableRounded(ctx, UiStyle.DANGER_BG, UiStyle.DANGER_PRESSED, UiStyle.DANGER, 1f, 4f);
                this.delBgConfirm = UiStyle.selectableRounded(ctx, UiStyle.DANGER, UiStyle.DANGER_PRESSED, UiStyle.DANGER, 1f, 4f);

                labelTv.setOnClickListener(v -> {
                    if (!boundValid) return;
                    renamingAddressIndex = (renamingAddressIndex == boundIndex) ? -1 : boundIndex;
                    if (quickLabelBar != null) {
                        quickLabelBar.setVisibility(renamingAddressIndex >= 0 ? VISIBLE : GONE);
                    }
                });
                addrTv.setOnClickListener(v -> {
                    if (boundValid) openHexAt(boundAddr);
                });
                hexBtn.setOnClickListener(v -> {
                    if (boundValid) openHexAt(boundAddr);
                });
                valBtn.setOnClickListener(v -> {
                    if (!boundValid) return;
                    if (isAddrProbing(boundAddr)) {
                        showFeedback("该地址正在探测，请先取消探针");
                        return;
                    }
                    renamingAddressIndex = -1;
                    if (quickLabelBar != null) {
                        quickLabelBar.setVisibility(GONE);
                    }
                    keypadVisible = true;
                    focusAddressInputTarget(InputTarget.ADDRESS_VALUE, boundIndex);
                    renderAddressTable();
                });

                StepTargetResolver resolver = new StepTargetResolver() {
                    @Override
                    public StepTarget capture() {
                        if (!boundValid) return null;
                        return new StepTarget(boundAddr, boundTypeCode, -1);
                    }

                    @Override
                    public boolean matches(StepTarget captured) {
                        return captured != null && boundValid && boundAddr == captured.addr && boundTypeCode == captured.type;
                    }
                };
                minusBtn.setOnTouchListener(new StepperTouchHelper(ctx, resolver,
                        (target, largeStep) -> stepAddressValue(target, false, largeStep)));
                plusBtn.setOnTouchListener(new StepperTouchHelper(ctx, resolver,
                        (target, largeStep) -> stepAddressValue(target, true, largeStep)));

                probeBtn.setOnClickListener(v -> {
                    if (!boundValid) return;
                    if (probeInFlight && probeAddr == boundAddr) {
                        cancelProbe();
                    } else {
                        startProbe(boundAddr, boundTypeCode);
                    }
                });
                freezeBtn.setOnClickListener(v -> {
                    if (boundValid) toggleFreezeEntry(boundIndex);
                });
                delBtn.setOnClickListener(v -> {
                    if (boundValid) requestDeleteAddressEntry(boundIndex);
                });
            }

            void applyRowBg(int state) {
                if (rowState == state) return;
                rowState = state;
                if (state == ROW_STATE_EDITING) row.setBackground(rowBgEditing);
                else if (state == ROW_STATE_PROBING) row.setBackground(rowBgProbing);
                else if (state == ROW_STATE_FROZEN) row.setBackground(rowBgFrozen);
                else row.setBackground(rowBgNormal);
            }

            void applyValBg(boolean frozen) {
                int s = frozen ? 1 : 0;
                if (valState == s) return;
                valState = s;
                valBtn.setBackground(frozen ? valBgFrozen : valBgNormal);
            }

            void applyProbeBg(boolean active) {
                int s = active ? 1 : 0;
                if (probeState == s) return;
                probeState = s;
                probeBtn.setBackground(active ? probeBgActive : probeBgNormal);
            }

            void applyFreezeBg(int s) {
                if (freezeState == s) return;
                freezeState = s;
                if (s == 2) freezeBtn.setBackground(freezeBgDisabled);
                else if (s == 1) freezeBtn.setBackground(freezeBgFrozen);
                else freezeBtn.setBackground(freezeBgNormal);
            }

            void applyDelBg(boolean confirm) {
                int s = confirm ? 1 : 0;
                if (delState == s) return;
                delState = s;
                delBtn.setBackground(confirm ? delBgConfirm : delBgNormal);
            }
        }

        @Override
        public int getViewTypeCount() {
            return 2;
        }

        @Override
        public int getItemViewType(int position) {
            return landscapeMode ? 1 : 0;
        }

        @Override
        public int getCount() {
            return addressEntries.size();
        }

        @Override
        public Object getItem(int position) {
            return addressEntries.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position < addressEntries.size() ? addressEntries.get(position).address : position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Context ctx = getContext();
            boolean isLandRow = (getItemViewType(position) == 1);
            AddressViewHolder holder;
            if (convertView == null) {
                if (isLandRow) {
                    // Landscape sleek 2-line card:
                    // Line 1: [Label] [Type] [Frozen badge]   [Address -> Hex]
                    // Line 2: [−] [Value] [+]  [HEX] [探针] [❄已冻] [×]
                    int gap3 = UiStyle.dpInt(ctx, 3f);
                    int gap4 = UiStyle.dpInt(ctx, 4f);
                    int ctlH = UiStyle.dpInt(ctx, 38f);
                    int stepW = UiStyle.dpInt(ctx, 34f);
                    int pH = UiStyle.dpInt(ctx, 6f);
                    int pV = UiStyle.dpInt(ctx, 4f);

                    LinearLayout row = new LinearLayout(ctx);
                    row.setOrientation(VERTICAL);
                    row.setPadding(pH, pV, pH, pV);

                    LinearLayout line1 = new LinearLayout(ctx);
                    line1.setOrientation(HORIZONTAL);
                    line1.setGravity(Gravity.CENTER_VERTICAL);
                    row.addView(line1, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

                    TextView labelTv = new TextView(ctx);
                    labelTv.setTypeface(null, Typeface.BOLD);
                    labelTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                    labelTv.setSingleLine(true);
                    labelTv.setClickable(true);
                    labelTv.setFocusable(false);
                    line1.addView(labelTv, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

                    TextView typeTv = new TextView(ctx);
                    typeTv.setTextColor(UiStyle.TEXT_SECONDARY);
                    typeTv.setTypeface(Typeface.MONOSPACE);
                    typeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
                    typeTv.setBackground(UiStyle.roundedRect(ctx, UiStyle.BG_INPUT, UiStyle.BORDER_SUBTLE, 0.8f, 4f));
                    typeTv.setPadding(UiStyle.dpInt(ctx, 4f), UiStyle.dpInt(ctx, 1f), UiStyle.dpInt(ctx, 4f), UiStyle.dpInt(ctx, 1f));
                    LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
                    tLp.leftMargin = gap4;
                    line1.addView(typeTv, tLp);

                    TextView frozenBadge = new TextView(ctx);
                    frozenBadge.setText("❄ 冻结中");
                    frozenBadge.setTextColor(UiStyle.HEX_AMBER);
                    frozenBadge.setTypeface(null, Typeface.BOLD);
                    frozenBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
                    frozenBadge.setBackground(UiStyle.roundedRect(ctx, UiStyle.HEX_AMBER_BG, UiStyle.HEX_AMBER, 0.8f, 4f));
                    frozenBadge.setPadding(UiStyle.dpInt(ctx, 4f), UiStyle.dpInt(ctx, 1f), UiStyle.dpInt(ctx, 4f), UiStyle.dpInt(ctx, 1f));
                    LinearLayout.LayoutParams fbLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
                    fbLp.leftMargin = gap4;
                    line1.addView(frozenBadge, fbLp);

                    TextView addrTv = new TextView(ctx);
                    addrTv.setTextColor(UiStyle.ACCENT);
                    addrTv.setTypeface(Typeface.MONOSPACE);
                    addrTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
                    addrTv.setSingleLine(true);
                    addrTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                    addrTv.setClickable(true);
                    addrTv.setFocusable(false);
                    addrTv.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
                    addrTv.setPadding(UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 2f), 0, UiStyle.dpInt(ctx, 2f));
                    line1.addView(addrTv, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

                    // Line 2: Stepper + Actions combined on one crisp row
                    LinearLayout line2 = new LinearLayout(ctx);
                    line2.setOrientation(HORIZONTAL);
                    line2.setGravity(Gravity.CENTER_VERTICAL);
                    LinearLayout.LayoutParams l2Lp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
                    l2Lp.topMargin = gap4;
                    row.addView(line2, l2Lp);

                    TextView minusBtn = makeStepperButton(ctx, "−", stepW);
                    minusBtn.setMinHeight(ctlH);
                    minusBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
                    LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(stepW, ctlH);
                    mLp.rightMargin = gap3;
                    line2.addView(minusBtn, mLp);

                    TextView valBtn = new TextView(ctx);
                    valBtn.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
                    valBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                    valBtn.setGravity(Gravity.CENTER);
                    valBtn.setSingleLine(true);
                    valBtn.setEllipsize(TextUtils.TruncateAt.END);
                    valBtn.setClickable(true);
                    valBtn.setFocusable(false);
                    valBtn.setMinHeight(ctlH);
                    valBtn.setPadding(UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 2f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 2f));
                    line2.addView(valBtn, new LinearLayout.LayoutParams(0, ctlH, 1.15f));

                    TextView plusBtn = makeStepperButton(ctx, "+", stepW);
                    plusBtn.setMinHeight(ctlH);
                    plusBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
                    LinearLayout.LayoutParams plLp = new LinearLayout.LayoutParams(stepW, ctlH);
                    plLp.leftMargin = gap3;
                    plLp.rightMargin = UiStyle.dpInt(ctx, 6f);
                    line2.addView(plusBtn, plLp);

                    TextView hexBtn = UiStyle.makeButton(
                            ctx, "HEX", UiStyle.ACCENT_BG, UiStyle.ACCENT_BG_PRESSED,
                            UiStyle.ACCENT, UiStyle.TEXT_PRIMARY, 10f, 4f
                    );
                    hexBtn.setMinHeight(ctlH);
                    hexBtn.setPadding(UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 2f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 2f));
                    line2.addView(hexBtn, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, ctlH));

                    TextView probeBtn = new TextView(ctx);
                    probeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
                    probeBtn.setGravity(Gravity.CENTER);
                    probeBtn.setSingleLine(true);
                    probeBtn.setClickable(true);
                    probeBtn.setFocusable(false);
                    probeBtn.setMinHeight(ctlH);
                    probeBtn.setPadding(UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 2f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 2f));
                    LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, ctlH);
                    pLp.leftMargin = gap3;
                    line2.addView(probeBtn, pLp);

                    TextView freezeBtn = new TextView(ctx);
                    freezeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
                    freezeBtn.setGravity(Gravity.CENTER);
                    freezeBtn.setSingleLine(true);
                    freezeBtn.setClickable(true);
                    freezeBtn.setFocusable(false);
                    freezeBtn.setMinHeight(ctlH);
                    freezeBtn.setPadding(UiStyle.dpInt(ctx, 7f), UiStyle.dpInt(ctx, 2f), UiStyle.dpInt(ctx, 7f), UiStyle.dpInt(ctx, 2f));
                    LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, ctlH);
                    fLp.leftMargin = gap3;
                    line2.addView(freezeBtn, fLp);

                    TextView delBtn = new TextView(ctx);
                    delBtn.setTypeface(null, Typeface.BOLD);
                    delBtn.setGravity(Gravity.CENTER);
                    delBtn.setSingleLine(true);
                    delBtn.setClickable(true);
                    delBtn.setFocusable(false);
                    delBtn.setTextColor(UiStyle.TEXT_PRIMARY);
                    delBtn.setMinHeight(ctlH);
                    delBtn.setMinWidth(UiStyle.dpInt(ctx, 36f));
                    delBtn.setPadding(UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 2f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 2f));
                    LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, ctlH);
                    dLp.leftMargin = UiStyle.dpInt(ctx, 6f);
                    line2.addView(delBtn, dLp);

                    holder = new AddressViewHolder(ctx, row, labelTv, typeTv, frozenBadge, addrTv,
                            minusBtn, valBtn, plusBtn, hexBtn, probeBtn, freezeBtn, delBtn);
                    row.setTag(holder);
                    convertView = row;
                } else {
                    int gap4 = UiStyle.dpInt(ctx, 4f);
                    int rowBtnMinH = UiStyle.dpInt(ctx, 44f);
                    int p = UiStyle.dpInt(ctx, 7f);

                    LinearLayout row = new LinearLayout(ctx);
                    row.setOrientation(VERTICAL);
                    row.setPadding(p, UiStyle.dpInt(ctx, 6f), p, UiStyle.dpInt(ctx, 6f));

                    // Line 1: [Label] [Type] [Frozen badge]   [Address -> Hex]
                    LinearLayout line1 = new LinearLayout(ctx);
                    line1.setOrientation(HORIZONTAL);
                    line1.setGravity(Gravity.CENTER_VERTICAL);
                    row.addView(line1, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

                    TextView labelTv = new TextView(ctx);
                    labelTv.setTypeface(null, Typeface.BOLD);
                    labelTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
                    labelTv.setSingleLine(true);
                    labelTv.setClickable(true);
                    labelTv.setFocusable(false);
                    line1.addView(labelTv, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

                    TextView typeTv = new TextView(ctx);
                    typeTv.setTextColor(UiStyle.TEXT_SECONDARY);
                    typeTv.setTypeface(Typeface.MONOSPACE);
                    typeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
                    typeTv.setBackground(UiStyle.roundedRect(ctx, UiStyle.BG_INPUT, UiStyle.BORDER_SUBTLE, 0.8f, 4f));
                    typeTv.setPadding(UiStyle.dpInt(ctx, 5f), UiStyle.dpInt(ctx, 1f), UiStyle.dpInt(ctx, 5f), UiStyle.dpInt(ctx, 1f));
                    LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
                    tLp.leftMargin = UiStyle.dpInt(ctx, 5f);
                    line1.addView(typeTv, tLp);

                    TextView frozenBadge = new TextView(ctx);
                    frozenBadge.setText("❄ 冻结中");
                    frozenBadge.setTextColor(UiStyle.HEX_AMBER);
                    frozenBadge.setTypeface(null, Typeface.BOLD);
                    frozenBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
                    frozenBadge.setBackground(UiStyle.roundedRect(ctx, UiStyle.HEX_AMBER_BG, UiStyle.HEX_AMBER, 0.8f, 4f));
                    frozenBadge.setPadding(UiStyle.dpInt(ctx, 5f), UiStyle.dpInt(ctx, 1f), UiStyle.dpInt(ctx, 5f), UiStyle.dpInt(ctx, 1f));
                    LinearLayout.LayoutParams fbLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
                    fbLp.leftMargin = UiStyle.dpInt(ctx, 5f);
                    line1.addView(frozenBadge, fbLp);

                    TextView addrTv = new TextView(ctx);
                    addrTv.setTextColor(UiStyle.ACCENT);
                    addrTv.setTypeface(Typeface.MONOSPACE);
                    addrTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
                    addrTv.setSingleLine(true);
                    addrTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                    addrTv.setClickable(true);
                    addrTv.setFocusable(false);
                    addrTv.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
                    addrTv.setPadding(UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 4f), 0, UiStyle.dpInt(ctx, 4f));
                    line1.addView(addrTv, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

                    // Line 2: Stepper bar [−] [Value] [+]
                    LinearLayout line2 = new LinearLayout(ctx);
                    line2.setOrientation(HORIZONTAL);
                    line2.setGravity(Gravity.CENTER_VERTICAL);
                    LinearLayout.LayoutParams l2Lp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
                    l2Lp.topMargin = UiStyle.dpInt(ctx, 5f);
                    row.addView(line2, l2Lp);

                    TextView minusBtn = makeStepperButton(ctx, "−", rowBtnMinH);
                    LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(rowBtnMinH, rowBtnMinH);
                    mLp.rightMargin = UiStyle.dpInt(ctx, 6f);
                    line2.addView(minusBtn, mLp);

                    TextView valBtn = new TextView(ctx);
                    valBtn.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
                    valBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
                    valBtn.setGravity(Gravity.CENTER);
                    valBtn.setSingleLine(true);
                    valBtn.setEllipsize(TextUtils.TruncateAt.END);
                    valBtn.setClickable(true);
                    valBtn.setFocusable(false);
                    valBtn.setMinHeight(rowBtnMinH);
                    valBtn.setPadding(UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 6f));
                    line2.addView(valBtn, new LinearLayout.LayoutParams(0, rowBtnMinH, 1f));

                    TextView plusBtn = makeStepperButton(ctx, "+", rowBtnMinH);
                    LinearLayout.LayoutParams plLp = new LinearLayout.LayoutParams(rowBtnMinH, rowBtnMinH);
                    plLp.leftMargin = UiStyle.dpInt(ctx, 6f);
                    line2.addView(plusBtn, plLp);

                    // Line 3: [HEX] [Probe] [Freeze] [×/确认?]
                    LinearLayout line3 = new LinearLayout(ctx);
                    line3.setOrientation(HORIZONTAL);
                    line3.setGravity(Gravity.CENTER_VERTICAL);
                    LinearLayout.LayoutParams l3Lp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
                    l3Lp.topMargin = UiStyle.dpInt(ctx, 5f);
                    row.addView(line3, l3Lp);

                    TextView hexBtn = UiStyle.makeButton(
                            ctx, "HEX", UiStyle.ACCENT_BG, UiStyle.ACCENT_BG_PRESSED,
                            UiStyle.ACCENT, UiStyle.TEXT_PRIMARY, 10.5f, 4f
                    );
                    hexBtn.setMinHeight(rowBtnMinH);
                    hexBtn.setPadding(UiStyle.dpInt(ctx, 7f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 7f), UiStyle.dpInt(ctx, 6f));
                    line3.addView(hexBtn, new LinearLayout.LayoutParams(0, rowBtnMinH, 1f));

                    TextView probeBtn = new TextView(ctx);
                    probeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
                    probeBtn.setGravity(Gravity.CENTER);
                    probeBtn.setSingleLine(true);
                    probeBtn.setClickable(true);
                    probeBtn.setFocusable(false);
                    probeBtn.setMinHeight(rowBtnMinH);
                    probeBtn.setPadding(UiStyle.dpInt(ctx, 7f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 7f), UiStyle.dpInt(ctx, 6f));
                    LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(0, rowBtnMinH, 1f);
                    pLp.leftMargin = gap4;
                    line3.addView(probeBtn, pLp);

                    TextView freezeBtn = new TextView(ctx);
                    freezeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
                    freezeBtn.setGravity(Gravity.CENTER);
                    freezeBtn.setSingleLine(true);
                    freezeBtn.setClickable(true);
                    freezeBtn.setFocusable(false);
                    freezeBtn.setMinHeight(rowBtnMinH);
                    freezeBtn.setPadding(UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 6f));
                    LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(0, rowBtnMinH, 1.1f);
                    fLp.leftMargin = gap4;
                    line3.addView(freezeBtn, fLp);

                    TextView delBtn = new TextView(ctx);
                    delBtn.setTypeface(null, Typeface.BOLD);
                    delBtn.setGravity(Gravity.CENTER);
                    delBtn.setSingleLine(true);
                    delBtn.setClickable(true);
                    delBtn.setFocusable(false);
                    delBtn.setTextColor(UiStyle.TEXT_PRIMARY);
                    delBtn.setMinHeight(rowBtnMinH);
                    delBtn.setMinWidth(rowBtnMinH);
                    delBtn.setPadding(UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 6f));
                    LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, rowBtnMinH);
                    dLp.leftMargin = UiStyle.dpInt(ctx, 10f);
                    line3.addView(delBtn, dLp);

                    holder = new AddressViewHolder(ctx, row, labelTv, typeTv, frozenBadge, addrTv,
                            minusBtn, valBtn, plusBtn, hexBtn, probeBtn, freezeBtn, delBtn);
                    row.setTag(holder);
                    convertView = row;
                }
            } else {
                holder = (AddressViewHolder) convertView.getTag();
            }

            if (position < 0 || position >= addressEntries.size()) {
                holder.boundValid = false;
                return convertView;
            }

            AddressEntry entry = addressEntries.get(position);
            int typeCode = typeCodeFromName(entry.type);
            boolean isEditing = (position == editingAddressIndex);
            boolean isFrozen = entry.frozen;
            boolean isProbing = (probeInFlight && entry.address == probeAddr);
            boolean isConfirmDel = (hasPendingDelete && pendingDeleteAddress == entry.address);

            holder.boundValid = true;
            holder.boundIndex = position;
            holder.boundAddr = entry.address;
            holder.boundTypeCode = typeCode;

            int rowBgState = isEditing ? ROW_STATE_EDITING
                    : (isProbing ? ROW_STATE_PROBING
                    : (isFrozen ? ROW_STATE_FROZEN : ROW_STATE_NORMAL));
            holder.applyRowBg(rowBgState);

            holder.labelTv.setText(entry.label);
            holder.labelTv.setTextColor(isFrozen ? UiStyle.HEX_AMBER : UiStyle.TEXT_PRIMARY);
            holder.typeTv.setText(entry.type);
            holder.frozenBadge.setVisibility(isFrozen ? VISIBLE : GONE);
            holder.frozenBadge.setText((isProbing && probePausedFreeze && probePausedFreezeAddr == entry.address)
                    ? "❄ 暂停中" : "❄ 冻结中");
            holder.addrTv.setText(formatAddr(entry.address));

            holder.valBtn.setText(entry.value);
            holder.valBtn.setTextColor(isFrozen ? UiStyle.HEX_AMBER : UiStyle.TEXT_PRIMARY);
            holder.applyValBg(isFrozen);

            boolean stepEnabled = !scanning && !isProbing;
            holder.minusBtn.setEnabled(stepEnabled);
            holder.minusBtn.setAlpha(stepEnabled ? 1f : 0.4f);
            holder.plusBtn.setEnabled(stepEnabled);
            holder.plusBtn.setAlpha(stepEnabled ? 1f : 0.4f);

            holder.probeBtn.setText(isProbing ? "停探" : "探针");
            holder.probeBtn.setTextColor(isProbing ? UiStyle.TEXT_PRIMARY : UiStyle.PROBE_PURPLE);
            holder.probeBtn.setTypeface(null, isProbing ? Typeface.BOLD : Typeface.NORMAL);
            holder.applyProbeBg(isProbing);

            boolean freezeDisabled = isProbing || freezeInFlightAddrs.contains(entry.address);
            holder.freezeBtn.setEnabled(!freezeDisabled);
            holder.freezeBtn.setAlpha(freezeDisabled ? 0.45f : 1f);
            if (isProbing) {
                holder.freezeBtn.setText(isFrozen ? "暂停冻" : "探测中");
                holder.freezeBtn.setTextColor(UiStyle.TEXT_DISABLED);
                holder.freezeBtn.setTypeface(null, Typeface.NORMAL);
                holder.applyFreezeBg(2);
            } else {
                holder.freezeBtn.setText(isFrozen ? "❄已冻" : "冻结");
                holder.freezeBtn.setTextColor(isFrozen ? UiStyle.HEX_AMBER : UiStyle.TEXT_SECONDARY);
                holder.freezeBtn.setTypeface(null, isFrozen ? Typeface.BOLD : Typeface.NORMAL);
                holder.applyFreezeBg(isFrozen ? 1 : 0);
            }

            holder.delBtn.setText(isConfirmDel ? "确认?" : "×");
            holder.delBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, isConfirmDel ? 10.5f : 13f);
            holder.applyDelBg(isConfirmDel);

            return convertView;
        }
    }

    /* =========================================================================
       M3 Probe Control — Native.probeStart / probeCancel / probeRunning / probeResult
       ========================================================================= */

    private boolean isAddrProbing(long addr) {
        return probeInFlight && probeAddr == addr;
    }

    private AddressEntry findAddressEntry(long addr) {
        for (AddressEntry e : addressEntries) {
            if (e.address == addr) {
                return e;
            }
        }
        return null;
    }

    /**
     * Restores a temporarily paused freeze ONLY if the address entry still exists and remains frozen.
     * Always reads the latest freeze value from AddressEntry and updates nativeFrozenCountCache on main thread.
     * @return true if a native freeze restore task was scheduled, false otherwise.
     */
    private boolean restorePausedFreezeIfNeeded() {
        if (!probePausedFreeze) {
            return false;
        }
        final long fAddr = probePausedFreezeAddr;
        probePausedFreeze = false;

        AddressEntry entry = findAddressEntry(fAddr);
        if (entry == null || !entry.frozen) {
            liveFrozenTypeByAddr.remove(fAddr);
            return false;
        }
        final int fType = typeCodeFromName(entry.type);
        final boolean fIsInt = isIntType(fType);
        final long fLongVal = entry.freezeIsInt ? entry.freezeLongValue : rawToSignedLong(entry.rawValue, fType);
        final double fVal = entry.freezeValue;
        liveFrozenTypeByAddr.put(fAddr, fType);

        boolean submitted = executeSafe(ioExecutor, () -> {
            int rc = 0;
            int cnt = -1;
            try {
                rc = fIsInt
                        ? nativeFreezeInt(fAddr, fType, fLongVal)
                        : Native.freeze(fAddr, fType, fVal);
                cnt = Native.frozenCount();
            } catch (Throwable t) {
                Log.w(Boot.TAG, "[ui] probe_restore_freeze error: " + t.getMessage());
            }
            final int finalRc = rc;
            final int finalCnt = cnt;
            mainHandler.post(() -> {
                if (finalCnt >= 0) {
                    nativeFrozenCountCache = finalCnt;
                }
                Log.i(Boot.TAG, "[ui] probe_restore_freeze addr=" + formatAddr(fAddr) + " rc=" + finalRc);
                updateAddressStatusHeader();
            });
        });
        return submitted;
    }

    private void startProbe(final long addr, final int type) {
        if (probeInFlight) {
            if (probeAddr == addr) {
                cancelProbe();
                return;
            }
            showFeedback("已有探针正在运行，请先取消或等待完成");
            return;
        }
        cancelActiveStepperRepeat();
        final int gen = ++probeGeneration;
        probeInFlight = true;
        probePollScheduled = false;
        probePollInFlight = false;
        probeCancelRequested = false;
        probeAddr = addr;
        probeType = type;
        final int durationMs = getProbeDurationMs();
        probeActiveDurationMs = durationMs;
        probeStartedAtMs = System.currentTimeMillis();
        lastProbeHasPostRaw = false;
        lastProbePostRaw = 0L;

        // If target address is currently frozen by us, temporarily pause freeze so our own
        // freeze writer does not trigger a false-positive REFILL_PER_FRAME verdict.
        AddressEntry frozenEntry = findAddressEntry(addr);
        final boolean needPauseFreeze = (frozenEntry != null && frozenEntry.frozen);
        if (needPauseFreeze) {
            probePausedFreeze = true;
            probePausedFreezeAddr = addr;
            probePausedFreezeType = typeCodeFromName(frozenEntry.type);
            probePausedFreezeVal = frozenEntry.freezeValue;
            probePausedFreezeLongVal = frozenEntry.freezeIsInt
                    ? frozenEntry.freezeLongValue
                    : rawToSignedLong(frozenEntry.rawValue, probePausedFreezeType);
            probePausedFreezeIsInt = isIntType(probePausedFreezeType);
        } else {
            probePausedFreeze = false;
        }

        final String addrStr = formatAddr(addr);
        final String typeStr = safeTypeName(type);
        setStatusText(needPauseFreeze
                ? ("暂停冻结并启动探针 " + addrStr + "...")
                : ("正在启动探针 " + addrStr + "..."));
        updateProbeButtonsUi();

        boolean submitted = executeSafe(probeExecutor, () -> {
            int rc = 0;
            String err = null;
            try {
                if (needPauseFreeze) {
                    try {
                        Native.unfreeze(addr);
                    } catch (Throwable t) {
                        Log.w(Boot.TAG, "[ui] probe pause unfreeze error addr=" + addrStr + " err=" + t.getMessage());
                    }
                    try {
                        Thread.sleep(45L);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        err = "探针启动被中断";
                    }
                }
                if (err == null) {
                    rc = Native.probeStart(addr, type, durationMs);
                }
            } catch (UnsatisfiedLinkError ule) {
                err = "Native 库缺少探针接口 (probeStart)";
            } catch (Throwable t) {
                err = "启动探针异常: " + t.getMessage();
            } finally {
                final int finalRc = rc;
                final String finalErr = err;
                mainHandler.post(() -> {
                    if (gen != probeGeneration) {
                        return;
                    }
                    if (finalErr != null) {
                        probeInFlight = false;
                        restorePausedFreezeIfNeeded();
                        Log.w(Boot.TAG, "[ui] probe_start_err addr=" + addrStr + " err=" + finalErr);
                        showFeedback(finalErr);
                        updateProbeButtonsUi();
                        return;
                    }
                    if (finalRc != 1) {
                        probeInFlight = false;
                        restorePausedFreezeIfNeeded();
                        Log.w(Boot.TAG, "[ui] probe_start_rejected addr=" + addrStr
                                + " type=" + typeStr + " rc=" + finalRc);
                        showFeedback("探针启动失败（已有探针在跑或地址不可写）");
                        updateProbeButtonsUi();
                        return;
                    }

                    probeStartedAtMs = System.currentTimeMillis();
                    Log.i(Boot.TAG, "[ui] probe_start addr=" + addrStr
                            + " type=" + typeStr + " durationMs=" + durationMs
                            + " pausedFreeze=" + needPauseFreeze + " rc=1");
                    setStatusText(needPauseFreeze
                            ? ("探针采样中（已临时暂停冻结）" + addrStr)
                            : ("探针采样中 " + addrStr + " (" + typeStr + ")..."));
                    probePanel.showProgress(addr, typeStr, 0, durationMs);
                    syncProbeScrollVisibility();
                    updateProbeButtonsUi();
                    scheduleProbePoll();
                });
            }
        });
        if (!submitted) {
            probeInFlight = false;
            restorePausedFreezeIfNeeded();
            updateProbeButtonsUi();
            showFeedback("探针启动任务提交失败");
        }
    }

    private void cancelProbe() {
        if (!probeInFlight) {
            return;
        }
        probeCancelRequested = true;
        final String addrStr = formatAddr(probeAddr);
        setStatusText("正在取消探针 " + addrStr + "...");
        boolean submitted = executeSafe(probeExecutor, () -> {
            int rc = 0;
            String err = null;
            try {
                rc = Native.probeCancel();
            } catch (UnsatisfiedLinkError ule) {
                err = "Native 库缺少 probeCancel";
            } catch (Throwable t) {
                err = "取消探针异常: " + t.getMessage();
            }
            final int finalRc = rc;
            final String finalErr = err;
            mainHandler.post(() -> {
                if (finalErr != null) {
                    Log.w(Boot.TAG, "[ui] probe_cancel_err addr=" + addrStr + " err=" + finalErr);
                    finishProbeWithError(finalErr);
                } else {
                    Log.i(Boot.TAG, "[ui] probe_cancel addr=" + addrStr + " rc=" + finalRc);
                    if (!probePollInFlight && probeInFlight) {
                        pollProbeStatusAsync();
                    }
                }
            });
        });
        if (!submitted) {
            probeCancelRequested = false;
            finishProbeWithError("取消探针任务提交失败");
        }
    }

    private void scheduleProbePoll() {
        if (!probeInFlight || probePollScheduled) {
            return;
        }
        probePollScheduled = true;
        mainHandler.postDelayed(probePollTick, PROBE_POLL_INTERVAL_MS);
    }

    private void stopProbePolling() {
        probePollScheduled = false;
        mainHandler.removeCallbacks(probePollTick);
    }

    private void pollProbeStatusAsync() {
        if (!probeInFlight || probePollInFlight) {
            return;
        }
        probePollInFlight = true;
        final int gen = probeGeneration;
        final long targetAddr = probeAddr;
        final int targetType = probeType;
        final long elapsed = Math.max(0L, System.currentTimeMillis() - probeStartedAtMs);

        boolean submitted = executeSafe(probeExecutor, () -> {
            boolean running = false;
            String rawResult = null;
            long postRaw = 0L;
            boolean hasPostRaw = false;
            String err = null;
            try {
                running = Native.probeRunning();
                if (!running) {
                    rawResult = Native.probeResult();
                    try {
                        if (Native.isMapped(targetAddr)) {
                            postRaw = Native.readRaw(targetAddr, targetType);
                            hasPostRaw = true;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            } catch (UnsatisfiedLinkError ule) {
                err = "Native 库缺少探针轮询接口";
            } catch (Throwable t) {
                err = "探针轮询异常: " + t.getMessage();
            } finally {
                final boolean finalRunning = running;
                final String finalRawResult = rawResult;
                final long finalPostRaw = postRaw;
                final boolean finalHasPostRaw = hasPostRaw;
                final String finalErr = err;
                mainHandler.post(() -> {
                    probePollInFlight = false;
                    if (gen != probeGeneration || !probeInFlight) {
                        return;
                    }
                    if (finalErr != null) {
                        finishProbeWithError(finalErr);
                        return;
                    }
                    if (finalRunning) {
                        long timeoutMs = Math.max(PROBE_POLL_TIMEOUT_MS, probeActiveDurationMs + 8000L);
                        if (elapsed >= timeoutMs) {
                            Log.w(Boot.TAG, "[ui] probe_poll_timeout addr=" + formatAddr(targetAddr));
                            cancelProbe();
                            return;
                        }
                        probePanel.showProgress(targetAddr, safeTypeName(targetType), (int) elapsed, probeActiveDurationMs);
                        syncProbeScrollVisibility();
                        scheduleProbePoll();
                        return;
                    }

                    // Probe completed or canceled
                    boolean wasPausedFreeze = probePausedFreeze;
                    probeInFlight = false;
                    stopProbePolling();
                    boolean restoredFreeze = restorePausedFreezeIfNeeded();
                    updateProbeButtonsUi();

                    if (finalRawResult == null || finalRawResult.trim().isEmpty()) {
                        probePanel.hide();
                        syncProbeScrollVisibility();
                        String msg = probeCancelRequested
                                ? (restoredFreeze ? "已取消探针，已恢复冻结" : "已取消探针")
                                : "探针结束但未返回结果";
                        Log.i(Boot.TAG, "[ui] probe_done addr=" + formatAddr(targetAddr)
                                + " result=null canceled=" + probeCancelRequested
                                + " restoredFreeze=" + restoredFreeze);
                        showFeedback(msg);
                        return;
                    }

                    ProbeResult parsed = null;
                    try {
                        parsed = ProbeResult.parse(finalRawResult);
                    } catch (Throwable t) {
                        Log.w(Boot.TAG, "[ui] probe_parse_err raw=" + finalRawResult + " err=" + t.getMessage());
                    }
                    if (parsed == null) {
                        probePanel.hide();
                        syncProbeScrollVisibility();
                        Log.w(Boot.TAG, "[ui] probe_parse_null raw=" + finalRawResult);
                        showFeedback("探针结果解析失败: " + finalRawResult);
                        return;
                    }

                    lastProbePostRaw = finalPostRaw;
                    lastProbeHasPostRaw = finalHasPostRaw;

                    String action = parsed.suggestedAction();
                    boolean effHex = effectiveHexMode(targetType);
                    String origDisp = formatRawForDisplay(parsed.orig, targetType, effHex);
                    String sentinelDisp = formatRawForDisplay(parsed.sentinel, targetType, effHex);
                    long restoredRaw = resolveRestoredRaw(parsed, finalPostRaw, finalHasPostRaw);
                    String restoredDisp = formatRawForDisplay(restoredRaw, targetType, effHex);
                    String freezeNote = null;
                    if (wasPausedFreeze) {
                        freezeNote = restoredFreeze
                                ? "ℹ 探测期间已临时暂停该地址冻结（避免误判），探测结束后已自动恢复冻结"
                                : "ℹ 探测期间曾临时暂停冻结，但条目已移除或解冻，未重新冻结";
                    }

                    Log.i(Boot.TAG, "[ui] probe_result addr=" + formatAddr(targetAddr)
                            + " type=" + safeTypeName(targetType)
                            + " verdict=" + parsed.verdict
                            + " samples=" + parsed.samples
                            + " changes=" + parsed.changes
                            + " periodMs=" + parsed.periodMs
                            + " elapsedMs=" + parsed.elapsedMs
                            + " restoreOk=" + parsed.restoreOk
                            + " pausedFreeze=" + wasPausedFreeze
                            + " restoredFreeze=" + restoredFreeze
                            + " action=" + action);

                    probePanel.showResult(
                            targetAddr,
                            targetType,
                            safeTypeName(targetType),
                            parsed,
                            origDisp,
                            sentinelDisp,
                            restoredDisp,
                            freezeNote
                    );
                    syncProbeScrollVisibility();
                    setStatusText("探针完成: " + parsed.verdict + " · " + parsed.describe());
                    if (activeTab == TAB_ADDRESSES && !addressEntries.isEmpty()) {
                        pollAddressValuesAsync();
                    }
                });
            }
        });
        if (!submitted) {
            probePollInFlight = false;
            finishProbeWithError("探针轮询任务提交失败");
        }
    }

    private void finishProbeWithError(String err) {
        probeInFlight = false;
        stopProbePolling();
        restorePausedFreezeIfNeeded();
        probePanel.hide();
        syncProbeScrollVisibility();
        updateProbeButtonsUi();
        showFeedback(err);
    }

    private void updateProbeButtonsUi() {
        renderAddressTable();
        if (resultAdapter != null) {
            resultAdapter.notifyDataSetChanged();
        }
    }

    private void handleProbeFollowUpAction(String actionId, final long addr, final int type, final ProbeResult result) {
        final String addrStr = formatAddr(addr);
        if ("restore_manual".equals(actionId)) {
            final boolean useLong = isIntType(type);
            final long origLong = useLong ? rawToSignedLong(result.orig, type) : 0L;
            final double origVal = rawToDouble(result.orig, type);
            final String origDisp = formatRawForDisplay(result.orig, type, effectiveHexMode(type));
            boolean submitted = executeSafe(ioExecutor, () -> {
                int rc = 0;
                try {
                    rc = useLong
                            ? nativeWriteInt(addr, type, origLong)
                            : Native.write(addr, type, origVal);
                } catch (Throwable ignored) {
                }
                final int finalRc = rc;
                mainHandler.post(() -> {
                    probePanel.hide();
                    syncProbeScrollVisibility();
                    if (finalRc == 1) {
                        showFeedback("已手动写回原值 " + addrStr + " = " + origDisp);
                        if (!addressEntries.isEmpty()) {
                            pollAddressValuesAsync();
                        }
                    } else {
                        openHexAt(addr);
                        showFeedback("手动写回失败，已跳转 Hex 视图检查 " + addrStr);
                    }
                });
            });
            if (!submitted) {
                showFeedback("写回任务提交失败");
            }
            return;
        }
        if ("freeze".equals(actionId)) {
            final boolean freezeIsInt = isIntType(type);
            boolean submitted = executeSafe(ioExecutor, () -> {
                int rc = 0;
                long freshRaw = result.orig;
                long freezeLongVal = freezeIsInt ? rawToSignedLong(result.orig, type) : 0L;
                double freezeVal = rawToDouble(result.orig, type);
                int countAfter = -1;
                String err = null;
                try {
                    try {
                        if (Native.isMapped(addr)) {
                            freshRaw = Native.readRaw(addr, type);
                            if (freezeIsInt) {
                                freezeLongVal = rawToSignedLong(freshRaw, type);
                                freezeVal = (double) freezeLongVal;
                            } else {
                                freezeVal = rawToDouble(freshRaw, type);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    rc = freezeIsInt
                            ? nativeFreezeInt(addr, type, freezeLongVal)
                            : Native.freeze(addr, type, freezeVal);
                    try {
                        countAfter = Native.frozenCount();
                    } catch (Throwable ignored) {
                    }
                } catch (UnsatisfiedLinkError ule) {
                    err = "Native 库缺少 freeze 接口";
                } catch (Throwable t) {
                    err = "一键冻结异常: " + t.getMessage();
                }

                final int finalRc = rc;
                final long finalRaw = freshRaw;
                final long finalLongVal = freezeLongVal;
                final double finalVal = freezeVal;
                final int finalCount = countAfter;
                final String finalErr = err;
                mainHandler.post(() -> {
                    if (finalCount >= 0) {
                        nativeFrozenCountCache = finalCount;
                    }
                    if (finalErr != null) {
                        Log.w(Boot.TAG, "[ui] probe_action_err action=freeze addr=" + addrStr + " err=" + finalErr);
                        showFeedback(finalErr);
                        return;
                    }
                    if (finalRc == 1) {
                        String valDisp = formatRawForDisplay(finalRaw, type, effectiveHexMode(type));
                        AddressEntry targetEntry = null;
                        for (AddressEntry e : addressEntries) {
                            if (e.address == addr) {
                                targetEntry = e;
                                break;
                            }
                        }
                        if (targetEntry == null) {
                            targetEntry = new AddressEntry(
                                    "探针#" + (nextAddrLabelSeq++),
                                    addr,
                                    safeTypeName(type),
                                    valDisp,
                                    true
                            );
                            addressEntries.add(targetEntry);
                        }
                        targetEntry.frozen = true;
                        targetEntry.freezeValue = finalVal;
                        targetEntry.freezeLongValue = finalLongVal;
                        targetEntry.freezeIsInt = freezeIsInt;
                        targetEntry.rawValue = finalRaw;
                        targetEntry.hasRawValue = true;
                        targetEntry.value = valDisp;
                        liveFrozenTypeByAddr.put(addr, typeCodeFromName(targetEntry.type));
                        if (callbacks != null) {
                            callbacks.onFreezeToggled(targetEntry, true);
                        }
                        probePanel.hide();
                        syncProbeScrollVisibility();
                        renderAddressTable();
                        Log.i(Boot.TAG, "[ui] probe_action action=freeze addr=" + addrStr
                                + " type=" + safeTypeName(type) + " val=" + valDisp + " rc=1");
                        showFeedback("❄ 已一键冻结 " + addrStr + " = " + valDisp);
                    } else {
                        Log.w(Boot.TAG, "[ui] probe_action_rejected action=freeze addr=" + addrStr + " rc=" + finalRc);
                        showFeedback("冻结被拒（地址不可写或类型非法）");
                    }
                });
            });
            if (!submitted) {
                showFeedback("一键冻结任务提交失败");
            }
            return;
        }

        if ("search_restored".equals(actionId)) {
            long restoredRaw = resolveRestoredRaw(result, lastProbePostRaw, lastProbeHasPostRaw);
            int typeIdx = indexOfTypeCode(type);
            if (typeIdx >= 0) {
                valueTypeIdx = typeIdx;
            }
            if (isFloatType(type)) {
                hexMode = false;
            }
            boolean effHex = effectiveHexMode(type);
            String formatted;
            try {
                formatted = ValueFormat.format(restoredRaw, type, effHex);
            } catch (Throwable t) {
                formatted = Long.toString(restoredRaw);
            }
            selectedMode = Native.M_EXACT;
            searchBuf1.setLength(0);
            if (formatted != null) {
                String inputVal = formatted;
                if (effHex && (inputVal.startsWith("0x") || inputVal.startsWith("0X"))) {
                    inputVal = inputVal.substring(2);
                }
                searchBuf1.append(inputVal);
            }
            inputTarget = InputTarget.SEARCH_VALUE_1;
            probePanel.hide();
            syncProbeScrollVisibility();
            selectTab(TAB_SEARCH);
            syncSearchControlsState();
            Log.i(Boot.TAG, "[ui] probe_action action=search_restored addr=" + addrStr
                    + " type=" + safeTypeName(type) + " val=" + formatted);
            showFeedback("已填入恢复值 " + formatted + "，点击「首次扫描」搜索");
            return;
        }

        if ("remove".equals(actionId)) {
            int foundIdx = -1;
            for (int i = 0; i < addressEntries.size(); i++) {
                if (addressEntries.get(i).address == addr) {
                    foundIdx = i;
                    break;
                }
            }
            probePanel.hide();
            syncProbeScrollVisibility();
            if (foundIdx >= 0) {
                deleteAddressEntry(foundIdx);
                Log.i(Boot.TAG, "[ui] probe_action action=remove addr=" + addrStr + " removed=true");
                showFeedback("已从地址表移除 " + addrStr);
            } else {
                Log.i(Boot.TAG, "[ui] probe_action action=remove addr=" + addrStr + " removed=false");
                showFeedback("该地址不在地址表中");
            }
            return;
        }

        // "none" or unknown action -> acknowledge & dismiss
        probePanel.hide();
        syncProbeScrollVisibility();
        Log.i(Boot.TAG, "[ui] probe_action action=" + actionId + " addr=" + addrStr);
        setStatusText("就绪");
    }

    private static long resolveRestoredRaw(ProbeResult parsed, long postRaw, boolean hasPostRaw) {
        if (hasPostRaw && postRaw != parsed.sentinel) {
            return postRaw;
        }
        return parsed.orig;
    }

    private static int indexOfTypeCode(int type) {
        for (int i = 0; i < VALUE_TYPE_CODES.length; i++) {
            if (VALUE_TYPE_CODES[i] == type) {
                return i;
            }
        }
        return -1;
    }

    private void refreshSettingsViews() {
        if (settingDefaultType == null) {
            return;
        }
        if (settingPassthrough != null) {
            settingPassthrough.setText(passthroughActive ? "穿透中…" : "关闭 · 点此开启(5s)");
            settingPassthrough.setTextColor(passthroughActive ? UiStyle.PROBE_PURPLE : UiStyle.ACCENT);
        }
        if (settingPassthroughHint != null) {
            settingPassthroughHint.setText(passthroughNotice);
        }
        if (settingAutoCollapse != null) {
            settingAutoCollapse.setText(autoCollapseEnabled ? "开启 (15s)" : "关闭");
            settingAutoCollapse.setTextColor(autoCollapseEnabled ? UiStyle.SUCCESS : UiStyle.TEXT_SECONDARY);
        }
        if (settingDefaultHex != null) {
            boolean isFloat = isFloatType(currentSelectedType());
            if (isFloat) {
                settingDefaultHex.setText("关闭 (浮点禁0x)");
                settingDefaultHex.setTextColor(UiStyle.TEXT_MUTED);
            } else {
                settingDefaultHex.setText(hexMode ? "开启 (0x)" : "关闭 (十进制)");
                settingDefaultHex.setTextColor(hexMode ? UiStyle.HEX_AMBER : UiStyle.ACCENT);
            }
        }
        settingDefaultType.setText(safeTypeName(currentSelectedType()));
        if (settingDefaultScanMode != null) {
            settingDefaultScanMode.setText(modeLabel(DEFAULT_FIRST_SCAN_MODES[defaultScanModeIdx]));
        }
        settingDefaultAlign.setText(ALIGNMENTS[alignIdx] + " B");
        if (settingProbeDuration != null) {
            settingProbeDuration.setText(getProbeDurationMs() + " ms");
        }
        settingRefresh.setText(REFRESH_MS[refreshIdx] + " ms");
        settingScope.setText("全进程可写区 (rw-p/rw-s)");
        settingScope.setTextColor(UiStyle.TEXT_MUTED);
        settingAutoRetract.setText(autoRetractSetting ? "开启" : "关闭");
        settingOpacity.setText(PANEL_ALPHAS[opacityIdx] + "%");
        String diag = "诊断: Native=" + (nativeLoadedFlag ? "so_loaded" : "not_loaded")
                + " | 挂载=" + mountModeLabel
                + " | 布局=" + (landscapeMode ? "横屏左右" : "竖屏上下");
        if (il2cppInfo != null && !il2cppInfo.isEmpty()) {
            diag += "\nIL2CPP：" + il2cppInfo;
        }
        settingDiagnostics.setText(diag);
    }

    private void applyOpacity() {
        setAlpha(PANEL_ALPHAS[opacityIdx] / 100f);
    }

    private void loadSettings(Context ctx) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            valueTypeIdx = clampIdx(sp.getInt("type_idx", 2), VALUE_TYPE_CODES.length);
            defaultScanModeIdx = clampIdx(sp.getInt("scan_mode_idx", 0), DEFAULT_FIRST_SCAN_MODES.length);
            selectedMode = DEFAULT_FIRST_SCAN_MODES[defaultScanModeIdx];
            alignIdx = clampIdx(sp.getInt("align_idx", 2), ALIGNMENTS.length);
            hexMode = !isFloatType(currentSelectedType()) && sp.getBoolean("hex_mode", false);
            probeDurationIdx = clampIdx(sp.getInt("probe_duration_idx", 1), PROBE_DURATIONS_MS.length);
            autoCollapseEnabled = sp.getBoolean("auto_collapse", true);
            refreshIdx = clampIdx(sp.getInt("refresh_idx", 2), REFRESH_MS.length);
            scopeIdx = clampIdx(sp.getInt("scope_idx", 0), SCAN_SCOPES.length);
            opacityIdx = clampIdx(sp.getInt("opacity_idx", 0), PANEL_ALPHAS.length);
            autoRetractSetting = sp.getBoolean("auto_retract", true);
        } catch (Throwable ignored) {
        }
    }

    private void saveSettings(Context ctx) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            sp.edit()
                    .putInt("type_idx", valueTypeIdx)
                    .putInt("scan_mode_idx", defaultScanModeIdx)
                    .putInt("align_idx", alignIdx)
                    .putBoolean("hex_mode", hexMode)
                    .putInt("probe_duration_idx", probeDurationIdx)
                    .putInt("probe_duration_ms", getProbeDurationMs())
                    .putBoolean("auto_collapse", autoCollapseEnabled)
                    .putInt("refresh_idx", refreshIdx)
                    .putInt("scope_idx", scopeIdx)
                    .putInt("opacity_idx", opacityIdx)
                    .putBoolean("auto_retract", autoRetractSetting)
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    /* =========================================================================
       ValueFormat & Formatting / Validation Helpers
       ========================================================================= */

    private Double parseValueWithFeedback(String text, int type, boolean effHex) {
        if (text == null || text.trim().isEmpty()) {
            showFeedback("请先用自绘键盘输入数值");
            return null;
        }
        try {
            Double parsed = ValueFormat.parse(text.trim(), type, effHex);
            if (parsed == null) {
                showFeedback("数值格式错误或超出 " + safeTypeName(type) + " 范围");
            }
            return parsed;
        } catch (UnsupportedOperationException uoe) {
            showFeedback("ValueFormat.parse 尚未合并实现（当前为桩）");
            return null;
        } catch (Throwable t) {
            showFeedback("数值解析异常: " + t.getMessage());
            return null;
        }
    }

    private static String formatRawForDisplay(long raw, int type, boolean effHex) {
        try {
            String s = ValueFormat.format(raw, type, effHex);
            return s != null ? s : "—";
        } catch (UnsupportedOperationException uoe) {
            return "(ValueFormat 桩)";
        } catch (Throwable t) {
            return "(格式化错误)";
        }
    }

    private static String safeTypeName(int type) {
        if (type == T_BYTES) {
            return "Bytes";
        }
        try {
            String n = ValueFormat.typeName(type);
            if (n != null && !n.isEmpty()) {
                return n;
            }
        } catch (UnsupportedOperationException ignored) {
        }
        switch (type) {
            case Native.T_I8:
                return "i8";
            case Native.T_I16:
                return "i16";
            case Native.T_I32:
                return "i32";
            case Native.T_I64:
                return "i64";
            case Native.T_F32:
                return "f32";
            case Native.T_F64:
                return "f64";
            default:
                return "i32";
        }
    }

    private static int typeCodeFromName(String name) {
        if ("i8".equals(name)) return Native.T_I8;
        if ("i16".equals(name)) return Native.T_I16;
        if ("i64".equals(name)) return Native.T_I64;
        if ("f32".equals(name)) return Native.T_F32;
        if ("f64".equals(name)) return Native.T_F64;
        return Native.T_I32;
    }

    private int currentSelectedType() {
        return VALUE_TYPE_CODES[valueTypeIdx];
    }

    private boolean isBytesSelected() {
        return currentSelectedType() == T_BYTES;
    }

    private boolean searchNeedsValue1() {
        return isBytesSelected() || modeNeedsValue1(selectedMode);
    }

    private boolean searchNeedsValue2() {
        return !isBytesSelected() && modeNeedsValue2(selectedMode);
    }

    private static String formatBytesPatternInput(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(raw.length() + raw.length() / 2);
        int group = 0;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                continue;
            }
            if (group == 2) {
                sb.append(' ');
                group = 0;
            }
            sb.append(Character.toUpperCase(c));
            group++;
        }
        return sb.toString();
    }

    private static boolean isSmallIntHighlight(long raw, int type) {
        if (type == Native.T_I16) {
            int v = (short) (raw & 0xFFFFL);
            return v >= 1 && v <= 0x200;
        }
        if (type == Native.T_I32) {
            int v = (int) (raw & 0xFFFFFFFFL);
            return v >= 1 && v <= 0x200;
        }
        return false;
    }

    private boolean effectiveHexMode(int type) {
        return type != T_BYTES && !isFloatType(type) && hexMode;
    }

    private static boolean isFloatType(int type) {
        return type == Native.T_F32 || type == Native.T_F64;
    }

    private static boolean isFirstScanMode(int mode) {
        return mode == Native.M_EXACT
                || mode == Native.M_GT
                || mode == Native.M_LT
                || mode == Native.M_BETWEEN
                || mode == Native.M_UNKNOWN;
    }

    private static boolean isNextScanMode(int mode) {
        return mode == Native.M_EXACT
                || mode == Native.M_CHANGED
                || mode == Native.M_SAME
                || mode == Native.M_UP
                || mode == Native.M_DOWN
                || mode == Native.M_INC_BY
                || mode == Native.M_DEC_BY;
    }

    private static boolean isSecondaryMode(int mode) {
        for (int m : SECONDARY_MODES) {
            if (m == mode) {
                return true;
            }
        }
        return false;
    }

    private static boolean modeNeedsValue1(int mode) {
        return mode == Native.M_EXACT
                || mode == Native.M_GT
                || mode == Native.M_LT
                || mode == Native.M_BETWEEN
                || mode == Native.M_INC_BY
                || mode == Native.M_DEC_BY;
    }

    private static boolean modeNeedsValue2(int mode) {
        return mode == Native.M_BETWEEN;
    }

    private static String modeLabel(int mode) {
        switch (mode) {
            case Native.M_EXACT:
                return "精确";
            case Native.M_GT:
                return "大于";
            case Native.M_LT:
                return "小于";
            case Native.M_BETWEEN:
                return "介于";
            case Native.M_UNKNOWN:
                return "未知";
            case Native.M_CHANGED:
                return "变化";
            case Native.M_SAME:
                return "未变";
            case Native.M_UP:
                return "变大";
            case Native.M_DOWN:
                return "变小";
            case Native.M_INC_BY:
                return "增N";
            case Native.M_DEC_BY:
                return "减N";
            default:
                return "精确";
        }
    }

    private void showFeedback(String msg) {
        if (msg == null || msg.isEmpty()) {
            return;
        }
        setStatusText(msg);
        try {
            if (activeToast != null) {
                activeToast.cancel();
            }
            Context appCtx = getContext().getApplicationContext();
            activeToast = Toast.makeText(appCtx != null ? appCtx : getContext(), msg, Toast.LENGTH_SHORT);
            activeToast.show();
        } catch (Throwable ignored) {
        }
    }

    private static void sanitizeBufferForRadix(StringBuilder buf, boolean hexEnabled, boolean allowDot) {
        for (int i = buf.length() - 1; i >= 0; i--) {
            char c = buf.charAt(i);
            if (hexEnabled) {
                if (c == '.' || c == '-') {
                    buf.deleteCharAt(i);
                }
            } else {
                if ((c >= 'A' && c <= 'F') || (c >= 'a' && c <= 'f')) {
                    buf.deleteCharAt(i);
                } else if (c == '.' && !allowDot) {
                    buf.deleteCharAt(i);
                }
            }
        }
    }

    private static void stripDecimalPoint(StringBuilder buf) {
        for (int i = buf.length() - 1; i >= 0; i--) {
            if (buf.charAt(i) == '.') {
                buf.deleteCharAt(i);
            }
        }
    }

    /**
     * API 24-safe unsigned 64-bit hex parser (avoids API 26 Long.parseUnsignedLong).
     */
    private static Long parseUnsignedHexLong(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        if (t.startsWith("0x") || t.startsWith("0X")) {
            t = t.substring(2);
        }
        if (t.isEmpty() || t.length() > 16) {
            return null;
        }
        long acc = 0L;
        for (int i = 0; i < t.length(); i++) {
            int d = Character.digit(t.charAt(i), 16);
            if (d < 0) {
                return null;
            }
            acc = (acc << 4) | (d & 0xFL);
        }
        return acc;
    }

    private static boolean isScreenLandscape(Context ctx) {
        return ctx.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
    }

    private static int clampIdx(int idx, int len) {
        if (idx < 0 || idx >= len) {
            return 0;
        }
        return idx;
    }

    private static double rawToDouble(long raw, int type) {
        switch (type) {
            case Native.T_I8:
                return (double) ((byte) (raw & 0xFFL));
            case Native.T_I16:
                return (double) ((short) (raw & 0xFFFFL));
            case Native.T_I32:
                return (double) ((int) (raw & 0xFFFFFFFFL));
            case Native.T_I64:
                return (double) raw;
            case Native.T_F32:
                return (double) Float.intBitsToFloat((int) (raw & 0xFFFFFFFFL));
            case Native.T_F64:
                return Double.longBitsToDouble(raw);
            default:
                return (double) ((int) (raw & 0xFFFFFFFFL));
        }
    }

    /* =========================================================================
       M5 Stepper (+/- buttons: short press +-1 / +-0.1, long press continuous +-10 / +-1.0)
       ========================================================================= */

    private interface StepAction {
        void onStep(StepTarget target, boolean largeStep);
    }

    private TextView makeStepperButton(Context ctx, String symbol, int sizePx) {
        TextView btn = UiStyle.makeButton(
                ctx, symbol, UiStyle.BG_KEY, UiStyle.BG_KEY_PRESSED,
                UiStyle.BORDER_SUBTLE, UiStyle.TEXT_PRIMARY, 16f, 5f
        );
        btn.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        btn.setMinWidth(sizePx);
        btn.setMinHeight(sizePx);
        btn.setPadding(0, 0, 0, 0);
        return btn;
    }

    private void cancelActiveStepperRepeat() {
        stepSessionGen++;
        pendingSteps.clear();
        Runnable cancel = activeStepperCancel;
        activeStepperCancel = null;
        if (cancel != null) {
            cancel.run();
        }
    }

    /**
     * Touch handler for +/- stepper buttons:
     * - Locks the bound target (addr/type/position) on ACTION_DOWN and aborts if the ListView
     *   ViewHolder is recycled to a different address during a hold.
     * - Short tap (<420ms) triggers single small step (+/-1 int, +/-0.1 float).
     * - Holding (>=420ms) triggers continuous large steps (+/-10 int, +/-1.0 float) every 150ms.
     * - Increments stepSessionGen on release/cancel so queued tasks cannot overshoot after lift.
     */
    private final class StepperTouchHelper implements View.OnTouchListener {
        private final StepTargetResolver resolver;
        private final StepAction action;
        private final int touchSlop;
        private float downX;
        private float downY;
        private boolean longPressFired;
        private boolean canceled;
        private View pressedView;
        private StepTarget lockedTarget;

        private final Runnable repeatTick = new Runnable() {
            @Override
            public void run() {
                View v = pressedView;
                if (canceled || v == null || !v.isEnabled() || !v.isShown() || !v.isAttachedToWindow()
                        || !resolver.matches(lockedTarget)) {
                    stop(true);
                    return;
                }
                if (!longPressFired) {
                    longPressFired = true;
                    if (v.getParent() != null) {
                        v.getParent().requestDisallowInterceptTouchEvent(true);
                    }
                }
                action.onStep(lockedTarget, true);
                if (!canceled) {
                    mainHandler.postDelayed(this, STEPPER_REPEAT_INTERVAL_MS);
                }
            }
        };

        private final Runnable cancelHook = () -> stop(false);

        StepperTouchHelper(Context ctx, StepTargetResolver resolver, StepAction action) {
            this.resolver = resolver;
            this.action = action;
            this.touchSlop = ViewConfiguration.get(ctx).getScaledTouchSlop();
        }

        private void stop(boolean bumpSession) {
            canceled = true;
            mainHandler.removeCallbacks(repeatTick);
            if (pressedView != null) {
                pressedView.setPressed(false);
                pressedView = null;
            }
            lockedTarget = null;
            if (activeStepperCancel == cancelHook) {
                activeStepperCancel = null;
            }
            if (bumpSession) {
                stepSessionGen++;
                pendingSteps.clear();
            }
        }

        @Override
        public boolean onTouch(View v, MotionEvent ev) {
            if (!v.isEnabled()) {
                return false;
            }
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    StepTarget captured = resolver.capture();
                    if (captured == null) {
                        return false;
                    }
                    cancelActiveStepperRepeat();
                    downX = ev.getX();
                    downY = ev.getY();
                    longPressFired = false;
                    canceled = false;
                    pressedView = v;
                    lockedTarget = captured;
                    activeStepperCancel = cancelHook;
                    v.setPressed(true);
                    mainHandler.postDelayed(repeatTick, STEPPER_HOLD_DELAY_MS);
                    return true;
                }
                case MotionEvent.ACTION_MOVE:
                    if (!canceled) {
                        float dx = ev.getX() - downX;
                        float dy = ev.getY() - downY;
                        boolean outOfBounds = ev.getX() < -touchSlop || ev.getY() < -touchSlop
                                || ev.getX() > v.getWidth() + touchSlop
                                || ev.getY() > v.getHeight() + touchSlop;
                        if ((!longPressFired && (dx * dx + dy * dy > (float) touchSlop * touchSlop))
                                || outOfBounds
                                || !resolver.matches(lockedTarget)) {
                            stop(true);
                        }
                    }
                    return !canceled;
                case MotionEvent.ACTION_UP: {
                    StepTarget target = lockedTarget;
                    boolean shouldShortStep = !canceled && !longPressFired && resolver.matches(target);
                    stop(longPressFired);
                    if (shouldShortStep && target != null) {
                        v.performClick();
                        action.onStep(target, false);
                    }
                    return true;
                }
                case MotionEvent.ACTION_CANCEL:
                    stop(true);
                    return false;
                default:
                    return false;
            }
        }
    }

    /**
     * Steps the current value at {@code target.addr} with per-address in-flight coalescing
     * (prevents queue overshoot), exact 64-bit freezeLong sync (no write-before-freeze race),
     * and API 21+ integer range checking.
     */
    private void stepAddressValue(
            final StepTarget target,
            final boolean positive,
            final boolean largeStep
    ) {
        if (target == null || scanning || target.type == T_BYTES) {
            return;
        }
        if (isAddrProbing(target.addr)) {
            cancelActiveStepperRepeat();
            showFeedback("该地址正在探测，请先取消探针");
            return;
        }
        long intDelta = 0L;
        BigDecimal floatDelta = null;
        if (isIntType(target.type)) {
            long mag = largeStep ? STEP_INT_LONG : STEP_INT_SHORT;
            intDelta = positive ? mag : -mag;
        } else {
            BigDecimal mag = largeStep ? STEP_FLOAT_LONG : STEP_FLOAT_SHORT;
            floatDelta = positive ? mag : mag.negate();
        }
        enqueueOrDispatchStep(target.addr, target.type, target.resultPosition, stepSessionGen, intDelta, floatDelta);
    }

    private void enqueueOrDispatchStep(
            final long addr,
            final int type,
            final int resultPosition,
            final int reqSessionGen,
            final long intDelta,
            final BigDecimal floatDelta
    ) {
        if (stepInFlightAddrs.contains(addr)) {
            PendingStep prev = pendingSteps.get(addr);
            if (prev != null && prev.type == type && prev.sessionGen == reqSessionGen) {
                if (isIntType(type)) {
                    // Saturate coalesced delta safely without long overflow
                    long sum = prev.intDelta + intDelta;
                    if (((prev.intDelta ^ sum) & (intDelta ^ sum)) >= 0L) {
                        prev.intDelta = sum;
                    }
                } else if (prev.floatDelta != null && floatDelta != null) {
                    prev.floatDelta = prev.floatDelta.add(floatDelta);
                }
            } else {
                pendingSteps.put(addr, new PendingStep(addr, type, resultPosition, reqSessionGen, intDelta, floatDelta));
            }
            return;
        }

        stepInFlightAddrs.add(addr);
        final int gen = scanGeneration;
        final boolean effHex = effectiveHexMode(type);

        boolean submitted = executeSafe(ioExecutor, () -> {
            int writeRc = 0;
            long freshRaw = 0L;
            double freezeVal = 0.0;
            long freezeLongVal = 0L;
            boolean freezeIsInt = isIntType(type);
            boolean updatedFreeze = false;
            String deltaLabel = "";
            String err = null;
            boolean outOfRange = false;

            try {
                boolean mapped = true;
                try {
                    mapped = Native.isMapped(addr);
                } catch (UnsatisfiedLinkError ignored) {
                    mapped = true;
                }
                if (!mapped) {
                    err = "地址未映射，无法步进";
                } else {
                    Integer liveFrozenType = liveFrozenTypeByAddr.get(addr);
                    boolean shouldFreeze = (liveFrozenType != null && liveFrozenType == type);
                    long curRaw = Native.readRaw(addr, type);
                    if (freezeIsInt) {
                        deltaLabel = intDelta >= 0L ? ("+" + intDelta) : Long.toString(intDelta);
                        long curVal = rawToSignedLong(curRaw, type);
                        boolean overflow = (intDelta > 0L && curVal > Long.MAX_VALUE - intDelta)
                                || (intDelta < 0L && curVal < Long.MIN_VALUE - intDelta);
                        if (overflow) {
                            outOfRange = true;
                            err = "超出 " + safeTypeName(type) + " 范围，未写入";
                        } else {
                            long nextVal = curVal + intDelta;
                            int bits = intBits(type);
                            long min = (bits == 64) ? Long.MIN_VALUE : -(1L << (bits - 1));
                            long max = (bits == 64) ? Long.MAX_VALUE : ((1L << (bits - 1)) - 1L);
                            if (nextVal < min || nextVal > max) {
                                outOfRange = true;
                                err = "超出 " + safeTypeName(type) + " 范围 (" + nextVal + ")，未写入";
                            } else {
                                freezeLongVal = nextVal;
                                freezeVal = (double) nextVal;
                                if (shouldFreeze) {
                                    // Atomic write + freeze update under native freeze_lock (prevents old freeze value racing back)
                                    writeRc = nativeFreezeInt(addr, type, nextVal);
                                    updatedFreeze = (writeRc == 1);
                                } else {
                                    writeRc = nativeWriteInt(addr, type, nextVal);
                                }
                                if (writeRc == 1) {
                                    freshRaw = Native.readRaw(addr, type);
                                } else {
                                    err = "步进写入失败（地址不可写或被拒）";
                                }
                            }
                        }
                    } else {
                        BigDecimal bd = floatDelta != null ? floatDelta : BigDecimal.ZERO;
                        deltaLabel = (bd.signum() >= 0 ? "+" : "") + bd.toPlainString();
                        double curD = rawToDouble(curRaw, type);
                        if (Double.isNaN(curD) || Double.isInfinite(curD)) {
                            outOfRange = true;
                            err = "当前值为 NaN/无穷大，无法步进";
                        } else {
                            String curStr = (type == Native.T_F32)
                                    ? Float.toString(Float.intBitsToFloat((int) (curRaw & 0xFFFFFFFFL)))
                                    : Double.toString(curD);
                            BigDecimal sum = new BigDecimal(curStr).add(bd);
                            String nextStr;
                            boolean invalidFloat;
                            if (type == Native.T_F32) {
                                float nextF = sum.floatValue();
                                invalidFloat = Float.isNaN(nextF) || Float.isInfinite(nextF);
                                nextStr = Float.toString(nextF);
                            } else {
                                double nextD = sum.doubleValue();
                                invalidFloat = Double.isNaN(nextD) || Double.isInfinite(nextD);
                                nextStr = Double.toString(nextD);
                            }
                            Double validated = invalidFloat ? null : ValueFormat.parse(nextStr, type, false);
                            if (validated == null) {
                                outOfRange = true;
                                err = "超出 " + safeTypeName(type) + " 范围，未写入";
                            } else {
                                freezeVal = validated;
                                if (shouldFreeze) {
                                    writeRc = Native.freeze(addr, type, validated);
                                    updatedFreeze = (writeRc == 1);
                                } else {
                                    writeRc = Native.write(addr, type, validated);
                                }
                                if (writeRc == 1) {
                                    freshRaw = Native.readRaw(addr, type);
                                } else {
                                    err = "步进写入失败（地址不可写或被拒）";
                                }
                            }
                        }
                    }
                }
            } catch (UnsatisfiedLinkError ule) {
                err = "步进失败：Native 库未加载";
            } catch (Throwable t) {
                err = "步进异常: " + t.getMessage();
            } finally {
                final int finalRc = writeRc;
                final long finalRaw = freshRaw;
                final double finalFreezeVal = freezeVal;
                final long finalFreezeLongVal = freezeLongVal;
                final boolean finalFreezeIsInt = freezeIsInt;
                final boolean finalUpdatedFreeze = updatedFreeze;
                final String finalDelta = deltaLabel;
                final String finalErr = err;
                final boolean finalOutOfRange = outOfRange;
                mainHandler.post(() -> {
                    stepInFlightAddrs.remove(addr);
                    PendingStep next = pendingSteps.remove(addr);
                    if (finalErr != null) {
                        if (finalOutOfRange || finalRc != 1) {
                            cancelActiveStepperRepeat();
                        }
                        Log.w(Boot.TAG, "[ui] step_rejected addr=" + formatAddr(addr)
                                + " type=" + safeTypeName(type) + " delta=" + finalDelta + " err=" + finalErr);
                        showFeedback(finalErr);
                        return;
                    }
                    String formatted = formatRawForDisplay(finalRaw, type, effHex);
                    if (gen == scanGeneration) {
                        updateSearchRowInPlace(addr, type, finalRaw, formatted, resultPosition);
                    }
                    updateAddressRowInPlace(addr, type, finalRaw, formatted,
                            finalUpdatedFreeze, finalFreezeVal, finalFreezeLongVal, finalFreezeIsInt);
                    // Sync inline edit banner if this address is currently open for editing
                    if (inputTarget == InputTarget.RESULT_VALUE && editingResultAddress == addr) {
                        editingResultOldDisplay = formatted;
                        refreshInputDisplay();
                    }
                    setStatusText("步进 " + formatAddr(addr) + " (" + finalDelta + ") = " + formatted);
                    Log.i(Boot.TAG, "[ui] step addr=" + formatAddr(addr)
                            + " type=" + safeTypeName(type)
                            + " delta=" + finalDelta
                            + " val=" + formatted + " rc=1");

                    // Dispatch coalesced pending step ONLY if session is still active (user hasn't released)
                    if (next != null
                            && next.sessionGen == stepSessionGen
                            && !scanning
                            && !isAddrProbing(addr)) {
                        enqueueOrDispatchStep(next.addr, next.type, next.resultPosition,
                                next.sessionGen, next.intDelta, next.floatDelta);
                    }
                });
            }
        });
        if (!submitted) {
            stepInFlightAddrs.remove(addr);
            pendingSteps.remove(addr);
            cancelActiveStepperRepeat();
            showFeedback("步进任务提交失败");
        }
    }

    private void updateSearchRowInPlace(long addr, int type, long freshRaw, String formatted, int hintPosition) {
        if (!hasActiveScan || activeScanIsBytes || activeScanType != type) {
            return;
        }
        if (hintPosition >= 0) {
            int pageIdx = hintPosition / PAGE_SIZE;
            int offset = hintPosition % PAGE_SIZE;
            ResultPage page = pageCache.get(pageIdx);
            if (page != null && offset >= 0 && offset < page.addrs.length && page.addrs[offset] == addr) {
                page.raws[offset] = freshRaw;
            }
        } else {
            Map<Integer, ResultPage> snap = pageCache.snapshot();
            for (ResultPage page : snap.values()) {
                if (page == null || page.addrs == null) {
                    continue;
                }
                for (int i = 0; i < page.addrs.length; i++) {
                    if (page.addrs[i] == addr) {
                        page.raws[i] = freshRaw;
                    }
                }
            }
        }
        if (resultsListView != null) {
            boolean smallInt = isSmallIntHighlight(freshRaw, type);
            int childCount = resultsListView.getChildCount();
            for (int i = 0; i < childCount; i++) {
                View child = resultsListView.getChildAt(i);
                Object tag = child != null ? child.getTag() : null;
                if (tag instanceof SearchResultAdapter.ViewHolder) {
                    SearchResultAdapter.ViewHolder h = (SearchResultAdapter.ViewHolder) tag;
                    if (h.boundValid && !h.boundIsBytes && h.boundAddr == addr) {
                        h.boundRaw = freshRaw;
                        h.boundValStr = formatted;
                        h.valTv.setText(formatted);
                        h.valTv.setTextColor(smallInt ? UiStyle.SMALL_INT_HIGHLIGHT : UiStyle.TEXT_PRIMARY);
                    }
                }
            }
        }
    }

    private void updateAddressRowInPlace(
            long addr,
            int type,
            long freshRaw,
            String formatted,
            boolean updateFreezeVal,
            double freezeVal,
            long freezeLongVal,
            boolean freezeIsInt
    ) {
        boolean matchedAny = false;
        for (int i = 0; i < addressEntries.size(); i++) {
            AddressEntry e = addressEntries.get(i);
            if (e.address == addr && typeCodeFromName(e.type) == type) {
                e.rawValue = freshRaw;
                e.hasRawValue = true;
                e.mapped = true;
                e.value = formatted;
                if (updateFreezeVal && e.frozen) {
                    e.freezeValue = freezeVal;
                    e.freezeLongValue = freezeLongVal;
                    e.freezeIsInt = freezeIsInt;
                }
                matchedAny = true;
            }
        }
        if (matchedAny && addressListView != null) {
            int childCount = addressListView.getChildCount();
            for (int i = 0; i < childCount; i++) {
                View child = addressListView.getChildAt(i);
                Object tag = child != null ? child.getTag() : null;
                if (tag instanceof AddressTableAdapter.AddressViewHolder) {
                    AddressTableAdapter.AddressViewHolder h = (AddressTableAdapter.AddressViewHolder) tag;
                    if (h.boundValid && h.boundAddr == addr && h.boundTypeCode == type) {
                        h.valBtn.setText(formatted);
                    }
                }
            }
        }
    }

    /* =========================================================================
       M8 64-bit Exact Integer Parsing & JNI Wrappers
       ========================================================================= */

    private static boolean isIntType(int type) {
        return type == Native.T_I8
                || type == Native.T_I16
                || type == Native.T_I32
                || type == Native.T_I64;
    }

    private static int intBits(int type) {
        switch (type) {
            case Native.T_I8:
                return 8;
            case Native.T_I16:
                return 16;
            case Native.T_I32:
                return 32;
            case Native.T_I64:
                return 64;
            default:
                return 0;
        }
    }

    private static long signExtend(long u, int bits) {
        if (bits == 64) {
            return u;
        }
        long m = (1L << bits) - 1L;
        long v = u & m;
        long signBit = 1L << (bits - 1);
        if ((v & signBit) != 0L) {
            v |= ~m;
        }
        return v;
    }

    private static long rawToSignedLong(long raw, int type) {
        int bits = intBits(type);
        return bits > 0 ? signExtend(raw, bits) : raw;
    }

    /**
     * Exact 64-bit integer parser matching ValueFormat's contract without double precision loss
     * (API 21+ safe: avoids API 26 Long.parseUnsignedLong / Long.compareUnsigned).
     * Returns null for non-integer types, empty/invalid syntax, or out-of-range values.
     */
    private static Long parseIntLong(String text, int type, boolean hexMode) {
        int bits = intBits(type);
        if (bits == 0 || text == null) {
            return null;
        }
        String s = text.trim();
        if (s.isEmpty()) {
            return null;
        }
        boolean neg = s.startsWith("-");
        String body = neg ? s.substring(1) : s;
        if (body.isEmpty()) {
            return null;
        }

        boolean prefix = body.startsWith("0x") || body.startsWith("0X");
        if (prefix) {
            body = body.substring(2);
        }
        if (body.isEmpty()) {
            return null;
        }

        boolean hex = prefix || hexMode;
        if (!hex) {
            for (int i = 0; i < body.length(); i++) {
                char c = body.charAt(i);
                if (c < '0' || c > '9') {
                    return null;
                }
            }
            long v;
            try {
                v = Long.parseLong(neg ? ("-" + body) : body);
            } catch (NumberFormatException e) {
                return null;
            }
            long min = (bits == 64) ? Long.MIN_VALUE : -(1L << (bits - 1));
            long max = (bits == 64) ? Long.MAX_VALUE : ((1L << (bits - 1)) - 1L);
            if (v < min || v > max) {
                return null;
            }
            return v;
        }

        long u = 0L;
        for (int i = 0; i < body.length(); i++) {
            int d = Character.digit(body.charAt(i), 16);
            if (d < 0) {
                return null;
            }
            if ((u & 0xF000000000000000L) != 0L) {
                return null;
            }
            u = (u << 4) | (d & 0xFL);
        }

        if (neg) {
            long minMag = (bits == 64) ? Long.MIN_VALUE : (1L << (bits - 1));
            if ((u ^ Long.MIN_VALUE) > (minMag ^ Long.MIN_VALUE)) {
                return null;
            }
            return -u;
        }

        if (bits < 64) {
            long m = (1L << bits) - 1L;
            if ((u & ~m) != 0L) {
                return null;
            }
        }
        return signExtend(u, bits);
    }

    private static long nativeScanFirstInt(int type, int align, int mode, long v1, long v2) {
        try {
            return Native.scanFirstLong(type, align, mode, v1, v2);
        } catch (UnsatisfiedLinkError ule) {
            Log.w(Boot.TAG, "[ui] scanFirstLong unavailable in current .so, falling back to scanFirst");
            return Native.scanFirst(type, align, mode, (double) v1, (double) v2);
        }
    }

    private static long nativeScanNextInt(int mode, long v1) {
        try {
            return Native.scanNextLong(mode, v1);
        } catch (UnsatisfiedLinkError ule) {
            Log.w(Boot.TAG, "[ui] scanNextLong unavailable in current .so, falling back to scanNext");
            return Native.scanNext(mode, (double) v1);
        }
    }

    private static int nativeWriteInt(long addr, int type, long value) {
        try {
            return Native.writeLong(addr, type, value);
        } catch (UnsatisfiedLinkError ule) {
            Log.w(Boot.TAG, "[ui] writeLong unavailable in current .so, falling back to write");
            return Native.write(addr, type, (double) value);
        }
    }

    /**
     * Freezes an integer address with full 64-bit precision via Native.freezeLong when declared
     * and exported by libscan, falling back safely to Native.freeze otherwise.
     * Resolved once via reflection so payload.dex stays compatible even before payload/java/Native.java
     * adds the freezeLong declaration.
     */
    private static int nativeFreezeInt(long addr, int type, long value) {
        if (!freezeLongLookupDone) {
            try {
                freezeLongMethod = Native.class.getMethod("freezeLong", long.class, int.class, long.class);
            } catch (Throwable ignored) {
                freezeLongMethod = null;
            }
            freezeLongLookupDone = true;
        }
        Method m = freezeLongMethod;
        if (m != null) {
            try {
                Object res = m.invoke(null, Long.valueOf(addr), Integer.valueOf(type), Long.valueOf(value));
                if (res instanceof Integer) {
                    return ((Integer) res).intValue();
                }
            } catch (InvocationTargetException ite) {
                Throwable cause = ite.getCause();
                if (cause instanceof UnsatisfiedLinkError) {
                    Log.w(Boot.TAG, "[ui] freezeLong unavailable in current .so, falling back to freeze");
                    freezeLongMethod = null;
                } else {
                    Log.w(Boot.TAG, "[ui] freezeLong invocation failed: " + (cause != null ? cause.getMessage() : ite.getMessage()));
                }
            } catch (Throwable t) {
                Log.w(Boot.TAG, "[ui] freezeLong reflection error: " + t.getMessage());
                freezeLongMethod = null;
            }
        }
        return Native.freeze(addr, type, (double) value);
    }

    private static String formatAddr(long addr) {
        return HexCodec.formatAddr(addr);
    }

    private static String formatCompactAddr(long addr) {
        if ((addr >>> 32) == 0L) {
            return String.format(java.util.Locale.US, "0x%08X", addr & 0xFFFFFFFFL);
        }
        String full = HexCodec.formatAddr(addr);
        return full.length() > 14 ? ("0x.." + full.substring(full.length() - 10)) : full;
    }
}
