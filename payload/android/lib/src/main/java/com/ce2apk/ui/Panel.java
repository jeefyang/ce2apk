package com.ce2apk.ui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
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
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.ce2apk.Boot;
import com.ce2apk.core.BytesPattern;
import com.ce2apk.core.ChangelogData;
import com.ce2apk.core.CheatTable;
import com.ce2apk.core.CwCheat;
import com.ce2apk.core.GbaCheat;
import com.ce2apk.core.GroupPattern;
import com.ce2apk.core.HexCodec;
import com.ce2apk.core.Native;
import com.ce2apk.core.ProbeResult;
import com.ce2apk.core.RegionHelper;
import com.ce2apk.core.StepInfer;
import com.ce2apk.core.ValueFormat;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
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
    private static final String PREF_SCOPE_PICKER_FULL_MODE = "scope_picker_full_mode";
    private static final String PREF_OVERFLOW_MODE = "overflow_mode";

    private static final String[] EMU_FILTER_LABELS = {
            "全部", "GBA", "SFC·MD", "PS1", "NDS·N64", "PSP·PS2", "GC·Wii·3DS"
    };
    private static final String[][] EMU_FILTER_KEYWORDS = {
            null,
            {"GBA", "GBC"},
            {"SFC", "SNES", "MD"},
            {"PS1"},
            {"NDS", "N64", "DSI"},
            {"PSP", "PS2"},
            {"GC", "WII", "3DS", "DC"}
    };

    private static final int T_BYTES = 100;
    private static final int T_GROUP = 101;
    private static final int T_STRING = 102;
    private static final int NUMERIC_TYPE_COUNT = 6;
    private static final int[] VALUE_TYPE_CODES = {
            Native.T_I8, Native.T_I16, Native.T_I32,
            Native.T_I64, Native.T_F32, Native.T_F64,
            Native.T_ALL, T_BYTES, T_GROUP, T_STRING
    };
    private static final int[] ALIGNMENTS = {1, 2, 4, 8};
    private static final int[] REFRESH_MS = {100, 250, 500, 1000};
    private static final int[] PROBE_DURATIONS_MS = {1000, 2000, 3000, 5000};
    private static final int[] DEFAULT_FIRST_SCAN_MODES = {
            Native.M_EXACT, Native.M_UNKNOWN, Native.M_GT, Native.M_LT, Native.M_BETWEEN
    };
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
    private static final int HOST_PTR_BYTES = detectHostPtrBytes();

    private static int detectHostPtrBytes() {
        try {
            String arch = System.getProperty("os.arch", "");
            if (arch != null && !arch.contains("64")) {
                return 4;
            }
        } catch (Throwable ignored) {
        }
        return 8;
    }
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
        public long address;
        public String type;
        public String value;
        public boolean frozen;
        public long rawValue;
        public boolean hasRawValue;
        public double freezeValue;
        public long freezeLongValue;
        public boolean freezeIsInt;
        public boolean mapped = true;
        public boolean xorActive = false;
        public long xorKey = 0L;
        public int freezeMode = Native.FREEZE_EQ;
        // v0.8.6: Anchor fingerprint (anti-relocation) & 1-level pointer binding
        public byte[] anchorPre;
        public byte[] anchorPost;
        public long anchorRegionStart;
        public long anchorRegionEnd;
        public boolean anchorDrifted;
        public boolean pointerBound;
        public long pointerAddr;
        public long pointerOffset;
        private long lastAutoRelocateTryMs;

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
        default void onTextInputFocusRequested(boolean focusable) {}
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
        final boolean xorActive;
        final long xorKey;

        StepTarget(long addr, int type, int resultPosition, boolean xorActive, long xorKey) {
            this.addr = addr;
            this.type = type;
            this.resultPosition = resultPosition;
            this.xorActive = xorActive;
            this.xorKey = xorKey;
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
        final boolean xorActive;
        final long xorKey;
        final int sessionGen;
        long intDelta;
        BigDecimal floatDelta;

        PendingStep(
                long addr,
                int type,
                int resultPosition,
                boolean xorActive,
                long xorKey,
                int sessionGen,
                long intDelta,
                BigDecimal floatDelta
        ) {
            this.addr = addr;
            this.type = type;
            this.resultPosition = resultPosition;
            this.xorActive = xorActive;
            this.xorKey = xorKey;
            this.sessionGen = sessionGen;
            this.intDelta = intDelta;
            this.floatDelta = floatDelta;
        }
    }

    private static final class ResultPage {
        final long[] addrs;
        final long[] raws;
        final long[] xorKeys;
        final String[] bytePreviews;
        final int[] types;
        final long[] prevRaws;
        final long[] firstRaws;

        ResultPage(long[] addrs, long[] raws) {
            this(addrs, raws, null, null, null, null, null);
        }

        ResultPage(long[] addrs, long[] raws, String[] bytePreviews) {
            this(addrs, raws, null, bytePreviews, null, null, null);
        }

        ResultPage(long[] addrs, long[] raws, long[] xorKeys, String[] bytePreviews) {
            this(addrs, raws, xorKeys, bytePreviews, null, null, null);
        }

        ResultPage(long[] addrs, long[] raws, long[] xorKeys, String[] bytePreviews, int[] types) {
            this(addrs, raws, xorKeys, bytePreviews, types, null, null);
        }

        ResultPage(long[] addrs, long[] raws, long[] xorKeys, String[] bytePreviews,
                   int[] types, long[] prevRaws, long[] firstRaws) {
            this.addrs = addrs;
            this.raws = raws;
            this.xorKeys = xorKeys;
            this.bytePreviews = bytePreviews;
            this.types = types;
            this.prevRaws = prevRaws;
            this.firstRaws = firstRaws;
        }
    }

    private static final class UndoMeta {
        final boolean hasActive;
        final int scanType;
        final boolean isBytes;
        final int bytesLen;
        final String bytesLabel;
        final boolean xorActive;
        final int xorRound;
        final long xorPlain;
        final int roundCount;

        UndoMeta(boolean hasActive, int scanType, boolean isBytes, int bytesLen, String bytesLabel,
                 boolean xorActive, int xorRound, long xorPlain, int roundCount) {
            this.hasActive = hasActive;
            this.scanType = scanType;
            this.isBytes = isBytes;
            this.bytesLen = bytesLen;
            this.bytesLabel = bytesLabel;
            this.xorActive = xorActive;
            this.xorRound = xorRound;
            this.xorPlain = xorPlain;
            this.roundCount = roundCount;
        }
    }

    private static final class BatchBackupItem {
        final long addr;
        final int type;
        final long oldRaw;
        final boolean xorActive;
        final long xorKey;

        BatchBackupItem(long addr, int type, long oldRaw, boolean xorActive, long xorKey) {
            this.addr = addr;
            this.type = type;
            this.oldRaw = oldRaw;
            this.xorActive = xorActive;
            this.xorKey = xorKey;
        }
    }

    private static final class ScopePickerSnapshot {
        final boolean hasMaps;
        final int allCount;
        final long totalAllBytes;
        final int anonCount;
        final long totalAnonBytes;
        final int emuSmallCount;
        final long totalEmuSmallBytes;
        final int emuMedCount;
        final long totalEmuMedBytes;
        final int emuLargeCount;
        final long totalEmuLargeBytes;
        final List<RegionHelper.RegionInfo> emuRegions;
        final List<RegionHelper.RegionInfo> topRegions;
        final String err;

        ScopePickerSnapshot(
                boolean hasMaps,
                int allCount,
                long totalAllBytes,
                int anonCount,
                long totalAnonBytes,
                int emuSmallCount,
                long totalEmuSmallBytes,
                int emuMedCount,
                long totalEmuMedBytes,
                int emuLargeCount,
                long totalEmuLargeBytes,
                List<RegionHelper.RegionInfo> emuRegions,
                List<RegionHelper.RegionInfo> topRegions,
                String err
        ) {
            this.hasMaps = hasMaps;
            this.allCount = allCount;
            this.totalAllBytes = totalAllBytes;
            this.anonCount = anonCount;
            this.totalAnonBytes = totalAnonBytes;
            this.emuSmallCount = emuSmallCount;
            this.totalEmuSmallBytes = totalEmuSmallBytes;
            this.emuMedCount = emuMedCount;
            this.totalEmuMedBytes = totalEmuMedBytes;
            this.emuLargeCount = emuLargeCount;
            this.totalEmuLargeBytes = totalEmuLargeBytes;
            this.emuRegions = emuRegions != null ? emuRegions : Collections.emptyList();
            this.topRegions = topRegions != null ? topRegions : Collections.emptyList();
            this.err = err;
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
    private final FrameLayout scopePickerOverlay;
    private TextView scopePickerSimpleTabBtn;
    private TextView scopePickerFullTabBtn;
    private TextView scopePickerSummaryTv;
    private ScrollView scopePickerScroll;
    private LinearLayout scopePickerContentBox;
    private TextView scopePickerEmuHeaderTv;
    private LinearLayout scopePickerEmuFilterRow;
    private LinearLayout scopePickerEmuListBox;
    private final FrameLayout pointerPickerOverlay;
    private TextView pointerPickerSummaryTv;
    private ScrollView pointerPickerScroll;
    private LinearLayout pointerPickerContentBox;
    private AddressEntry pointerPickerTargetEntry;
    private int pointerPickerGen = 0;

    private final FrameLayout textSearchOverlay;
    private TextView textSearchTitleTv;
    private TextView textSearchHintTv;
    private EditText textSearchEditText;
    private LinearLayout textSearchCharsetBar;
    private final TextView[] textSearchCharsetBtns = new TextView[3];
    private LinearLayout textSearchQuickTokenBar;
    private TextView textSearchPreviewTv;
    private boolean textSearchForString = false;
    private boolean textSearchUpdatingEdit = false;

    private final FrameLayout batchEditOverlay;
    private TextView batchEditSummaryTv;
    private EditText batchEditInput;
    private TextView batchEditAllBtn;
    private TextView batchEditFirstHalfBtn;
    private TextView batchEditSecondHalfBtn;
    private TextView batchEditRestoreBtn;
    private TextView batchEditStatusTv;

    private final FrameLayout ctOverlay;
    private TextView ctFileInfoTv;
    private EditText ctJsonEditText;
    private TextView ctStatusTv;

    private final FrameLayout cheatOverlay;
    private TextView cheatGbaTabBtn;
    private TextView cheatPspTabBtn;
    private TextView cheatBaseHintTv;
    private EditText cheatBaseEditText;
    private EditText cheatCodeEditText;
    private TextView cheatParseInfoTv;
    private TextView cheatStatusTv;
    private boolean cheatIsPsp = false;
    private long cheatDetectedRegionSize = 0L;
    private int cheatGen = 0;

    private final FrameLayout il2cppOverlay;
    private TextView il2cppOverlaySummaryTv;
    private EditText il2cppKeywordInput;
    private LinearLayout il2cppResultsBox;
    private int il2cppGen = 0;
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
    private LinearLayout addressCtRow;
    private LinearLayout addressCtRow2;
    private TextView addManualBtn;
    private TextView unfreezeAllBtn;
    private TextView clearAddrBtn;
    private TextView structEntryBtn;
    private TextView snapSaveBtn;
    private TextView snapLoadBtn;
    private TextView ctSaveBtn;
    private TextView ctLoadBtn;
    private TextView ctJsonBtn;
    private TextView ctCheatBtn;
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
    private TextView numModToggleBtn;
    private TextView xorToggleBtn;
    private TextView firstScanBtn;
    private TextView nextScanBtn;
    private TextView undoScanBtn;
    private TextView alignBtn;
    private TextView clearScanBtn;
    private TextView scopeBtn;
    private TextView endianToggleBtn;
    private TextView xorBannerView;
    private LinearLayout scanProgressRow;
    private TextView scanProgressText;
    private TextView scanCancelBtn;
    private View scanProgressFillView;
    private View scanProgressRemainView;
    private TextView hitCountView;
    private TextView stepHintView;
    private TextView batchEditBtn;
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
    private TextView settingBigEndian;
    private TextView settingOverflowMode;
    private TextView settingAutoRetract;
    private TextView settingOpacity;
    private TextView settingDiagnostics;
    private TextView settingsIl2cppBrowserBtn;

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
    private boolean unsignedMode = false;
    private boolean floatApproxMode = false;
    private boolean bigEndianMode = false;
    private int overflowMode = ValueFormat.OVERFLOW_STRICT;
    private String groupSearchExpr = "";
    private String stringSearchText = "";
    private int stringSearchCharset = GroupPattern.CHARSET_UTF8;
    private int probeDurationIdx = 1; // 2000ms default
    private boolean autoCollapseEnabled = true;
    private boolean passthroughActive = false;
    private String passthroughNotice = "穿透态设 FLAG_NOT_TOUCHABLE 不接收触摸，5 秒后自动恢复";

    private int refreshIdx = 2;   // 500ms default
    private int activeScopeMode = Native.SCOPE_ALL;
    private long activeScopeStart = 0L;
    private long activeScopeEnd = 0L;
    private String activeScopeShortLabel = "全进程";
    private String activeScopeDetailLabel = "全进程（默认·普通单机）";
    private int scopePickerGen = 0;
    private boolean scopePickerFullMode = false;
    private int scopePickerEmuFilterIdx = 0;
    private ScopePickerSnapshot lastScopeSnapshot = null;
    private String lastScanErrorHint = "";
    private boolean xorSearchEnabled = false;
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
    private final Set<AddressEntry> relocateInFlightEntries = new HashSet<>();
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
    private String activeScanBytesLabel = "Bytes";
    private boolean activeScanXor = false;
    private int activeScanXorRound = 0;
    private long activeScanXorPlain = 0L;
    private int inferredStep = 0;
    private int scanGeneration = 0;
    private int scanRoundCount = 0;
    private int undoDepth = 0;
    private final List<UndoMeta> undoMetaStack = new ArrayList<>();
    private final List<BatchBackupItem> lastBatchBackup = new ArrayList<>();
    private boolean batchInFlight = false;

    // 1-level undo display metadata (matches Native.scanUndo 1-level history)
    private boolean hasUndoMeta = false;
    private int prevScanType = Native.T_I32;
    private boolean prevScanIsBytes = false;
    private int prevBytesPatternLen = 0;
    private String prevScanBytesLabel = "Bytes";
    private boolean prevScanXor = false;
    private int prevScanXorRound = 0;
    private long prevScanXorPlain = 0L;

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
    private int probePausedFreezeMode = Native.FREEZE_EQ;
    private boolean probePausedFreezeXor = false;
    private long probePausedFreezeXorKey = 0L;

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
    private int editingResultType = Native.T_I32;
    private String editingResultOldDisplay = "";
    private boolean editingResultXorActive = false;
    private long editingResultXorKey = 0L;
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
            closeAllOverlays();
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

        // Body stack: bodyContainer + in-panel Scope Picker overlay (never uses AlertDialog)
        FrameLayout bodyStack = new FrameLayout(context);
        addView(bodyStack, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        // Body container switches between VERTICAL (portrait) and HORIZONTAL (landscape)
        bodyContainer = new LinearLayout(context);
        int bodyPad = UiStyle.dpInt(context, 8f);
        bodyContainer.setPadding(bodyPad, bodyPad, bodyPad, bodyPad);
        bodyStack.addView(bodyContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

        scopePickerOverlay = buildScopePickerOverlay(context);
        scopePickerOverlay.setVisibility(GONE);
        bodyStack.addView(scopePickerOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

        pointerPickerOverlay = buildPointerPickerOverlay(context);
        pointerPickerOverlay.setVisibility(GONE);
        bodyStack.addView(pointerPickerOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

        textSearchOverlay = buildTextSearchOverlay(context);
        textSearchOverlay.setVisibility(GONE);
        bodyStack.addView(textSearchOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

        batchEditOverlay = buildBatchEditOverlay(context);
        batchEditOverlay.setVisibility(GONE);
        bodyStack.addView(batchEditOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

        ctOverlay = buildCtOverlay(context);
        ctOverlay.setVisibility(GONE);
        bodyStack.addView(ctOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

        cheatOverlay = buildCheatOverlay(context);
        cheatOverlay.setVisibility(GONE);
        bodyStack.addView(cheatOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

        il2cppOverlay = buildIl2cppOverlay(context);
        il2cppOverlay.setVisibility(GONE);
        bodyStack.addView(il2cppOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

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

        if (hexView != null) {
            hexView.setBigEndian(bigEndianMode);
        }
        wireKeypad();
        applyOpacity();
        selectTab(TAB_SEARCH);
        updateOrientationLayout(isScreenLandscape(context));
        syncSearchControlsState();
        renderAddressTable();
        refreshSettingsViews();
        syncLoadedScopeToNativeAsync();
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
        if (becameLoaded) {
            syncLoadedScopeToNativeAsync();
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
        relocateInFlightEntries.clear();
        lastBatchBackup.clear();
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
        final long restoreLongVal = shouldRestore
                ? (entry.freezeIsInt ? entry.freezeLongValue
                : (entry.xorActive ? RegionHelper.xorDecodeSigned(entry.rawValue, entry.xorKey, restoreType)
                : rawToSignedLong(entry.rawValue, restoreType)))
                : probePausedFreezeLongVal;
        final double restoreVal = shouldRestore ? entry.freezeValue : probePausedFreezeVal;
        final int restoreFreezeMode = shouldRestore ? entry.freezeMode : probePausedFreezeMode;
        final boolean restoreXor = shouldRestore ? entry.xorActive : probePausedFreezeXor;
        final long restoreXorKey = shouldRestore ? entry.xorKey : probePausedFreezeXorKey;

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
                        nativeFreezeExInt(restoreAddr, restoreType, restoreLongVal, restoreFreezeMode, restoreXor, restoreXorKey);
                    } else {
                        nativeFreezeExFloat(restoreAddr, restoreType, restoreVal, restoreFreezeMode);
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
        closeAllOverlays();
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
        if (hasActiveScan && !activeScanIsBytes && activeScanType != Native.T_ALL) {
            return activeScanType;
        }
        int sel = currentSelectedType();
        return (isBytePatternType(sel) || sel == Native.T_ALL) ? Native.T_I32 : sel;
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
        captureAnchorForEntryAsync(entry);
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
        closeAllOverlays();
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
        if (scopePickerOverlay != null && scopePickerOverlay.getVisibility() == VISIBLE && lastScopeSnapshot != null) {
            renderScopePicker(lastScopeSnapshot);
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
            if (xorToggleBtn != null) {
                xorToggleBtn.setMinHeight(inH);
                xorToggleBtn.setMinWidth(UiStyle.dpInt(ctx, 48f));
                xorToggleBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
                xorToggleBtn.setPadding(UiStyle.dpInt(ctx, 5f), UiStyle.dpInt(ctx, 3f),
                        UiStyle.dpInt(ctx, 5f), UiStyle.dpInt(ctx, 3f));
            }
            if (numModToggleBtn != null) {
                numModToggleBtn.setMinHeight(inH);
                numModToggleBtn.setMinWidth(UiStyle.dpInt(ctx, 42f));
                numModToggleBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
                numModToggleBtn.setPadding(UiStyle.dpInt(ctx, 5f), UiStyle.dpInt(ctx, 3f),
                        UiStyle.dpInt(ctx, 5f), UiStyle.dpInt(ctx, 3f));
            }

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
            if (scopeBtn != null) {
                scopeBtn.setMinHeight(actH2);
                scopeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
                scopeBtn.setPadding(UiStyle.dpInt(ctx, 8f), actPadV, UiStyle.dpInt(ctx, 8f), actPadV);
            }
            if (endianToggleBtn != null) {
                endianToggleBtn.setMinHeight(actH2);
                endianToggleBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
                endianToggleBtn.setPadding(UiStyle.dpInt(ctx, 7f), actPadV, UiStyle.dpInt(ctx, 7f), actPadV);
            }

            if (scanCancelBtn != null) {
                scanCancelBtn.setMinHeight(UiStyle.dpInt(ctx, 32f));
                scanCancelBtn.setPadding(UiStyle.dpInt(ctx, 10f), UiStyle.dpInt(ctx, 3f),
                        UiStyle.dpInt(ctx, 10f), UiStyle.dpInt(ctx, 3f));
            }
            if (batchEditBtn != null) {
                batchEditBtn.setMinHeight(UiStyle.dpInt(ctx, 30f));
                batchEditBtn.setPadding(UiStyle.dpInt(ctx, 7f), UiStyle.dpInt(ctx, 2f),
                        UiStyle.dpInt(ctx, 7f), UiStyle.dpInt(ctx, 2f));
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
            if (xorToggleBtn != null) {
                xorToggleBtn.setMinHeight(inH);
                xorToggleBtn.setMinWidth(UiStyle.dpInt(ctx, 50f));
                xorToggleBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
                xorToggleBtn.setPadding(UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 6f),
                        UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 6f));
            }
            if (numModToggleBtn != null) {
                numModToggleBtn.setMinHeight(inH);
                numModToggleBtn.setMinWidth(UiStyle.dpInt(ctx, 44f));
                numModToggleBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
                numModToggleBtn.setPadding(UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 6f),
                        UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 6f));
            }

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
            if (scopeBtn != null) {
                scopeBtn.setMinHeight(UiStyle.dpInt(ctx, 40f));
                scopeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
                scopeBtn.setPadding(UiStyle.dpInt(ctx, 10f), UiStyle.dpInt(ctx, 5f),
                        UiStyle.dpInt(ctx, 10f), UiStyle.dpInt(ctx, 5f));
            }
            if (endianToggleBtn != null) {
                endianToggleBtn.setMinHeight(UiStyle.dpInt(ctx, 40f));
                endianToggleBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
                endianToggleBtn.setPadding(UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 5f),
                        UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 5f));
            }

            if (scanCancelBtn != null) {
                scanCancelBtn.setMinHeight(actH);
                scanCancelBtn.setPadding(UiStyle.dpInt(ctx, 12f), UiStyle.dpInt(ctx, 6f),
                        UiStyle.dpInt(ctx, 12f), UiStyle.dpInt(ctx, 6f));
            }
            if (batchEditBtn != null) {
                batchEditBtn.setMinHeight(UiStyle.dpInt(ctx, 40f));
                batchEditBtn.setPadding(UiStyle.dpInt(ctx, 9f), UiStyle.dpInt(ctx, 6f),
                        UiStyle.dpInt(ctx, 9f), UiStyle.dpInt(ctx, 6f));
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

            if (ctSaveBtn != null && ctLoadBtn != null && ctJsonBtn != null && ctCheatBtn != null) {
                ctSaveBtn.setMinHeight(btnH2);
                ctSaveBtn.setPadding(padH, padV, padH, padV);
                ctLoadBtn.setMinHeight(btnH2);
                ctLoadBtn.setPadding(padH, padV, padH, padV);
                ctJsonBtn.setMinHeight(btnH2);
                ctJsonBtn.setPadding(padH, padV, padH, padV);
                ctCheatBtn.setMinHeight(btnH2);
                ctCheatBtn.setPadding(padH, padV, padH, padV);
                reparentView(ctJsonBtn, addressCtRow2, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
                LayoutParams chLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
                chLp.leftMargin = gap4;
                reparentView(ctCheatBtn, addressCtRow2, chLp);
                addressCtRow2.setVisibility(VISIBLE);
            }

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

            if (ctSaveBtn != null && ctLoadBtn != null && ctJsonBtn != null && ctCheatBtn != null) {
                ctSaveBtn.setMinHeight(btnH2);
                ctSaveBtn.setPadding(padH, padV, padH, padV);
                ctLoadBtn.setMinHeight(btnH2);
                ctLoadBtn.setPadding(padH, padV, padH, padV);
                ctJsonBtn.setMinHeight(btnH2);
                ctJsonBtn.setPadding(padH, padV, padH, padV);
                ctCheatBtn.setMinHeight(btnH2);
                ctCheatBtn.setPadding(padH, padV, padH, padV);
                LayoutParams ctjLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.9f);
                ctjLp.leftMargin = gap4;
                reparentView(ctJsonBtn, addressCtRow, ctjLp);
                LayoutParams chLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.05f);
                chLp.leftMargin = gap4;
                reparentView(ctCheatBtn, addressCtRow, chLp);
                addressCtRow2.setVisibility(GONE);
            }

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

        // Row 1: Type selection chips (2 neat 5-chip rows: i8/i16/i32/i64/f32 + f64/All/Bytes/Group/Str)
        LinearLayout typeRow1 = new LinearLayout(ctx);
        typeRow1.setOrientation(HORIZONTAL);
        LayoutParams tr1Lp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        tr1Lp.bottomMargin = gap4;
        controlsBox.addView(typeRow1, tr1Lp);

        LinearLayout typeRow2 = new LinearLayout(ctx);
        typeRow2.setOrientation(HORIZONTAL);
        LayoutParams tr2Lp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        tr2Lp.bottomMargin = gap5;
        controlsBox.addView(typeRow2, tr2Lp);

        for (int i = 0; i < VALUE_TYPE_CODES.length; i++) {
            final int idx = i;
            TextView chip = new TextView(ctx);
            chip.setText(safeTypeName(VALUE_TYPE_CODES[i]));
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            chip.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
            chip.setGravity(Gravity.CENTER);
            chip.setSingleLine(true);
            chip.setClickable(true);
            chip.setFocusable(false);
            chip.setMinHeight(UiStyle.dpInt(ctx, 34f));
            chip.setPadding(UiStyle.dpInt(ctx, 1f), UiStyle.dpInt(ctx, 4f), UiStyle.dpInt(ctx, 1f), UiStyle.dpInt(ctx, 4f));
            chip.setOnClickListener(v -> {
                if (scanning) {
                    return;
                }
                onTypeSelected(idx);
            });

            LinearLayout targetRow = (i < 5) ? typeRow1 : typeRow2;
            int col = (i < 5) ? i : (i - 5);
            LayoutParams cLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
            if (col > 0) {
                cLp.leftMargin = gap4;
            }
            targetRow.addView(chip, cLp);
            typeChips[i] = chip;
        }

        // Row 2: Value display box(es) + 0x toggle + contextual u/≈/charset toggle + XOR toggle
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
            int selType = currentSelectedType();
            if (selType == T_GROUP || selType == T_STRING) {
                cancelResultEdit(false);
                openTextSearchOverlay(selType == T_STRING);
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
            int curT = currentSelectedType();
            if (isBytePatternType(curT)) {
                if (curT == T_GROUP || curT == T_STRING) {
                    openTextSearchOverlay(curT == T_STRING);
                } else {
                    showFeedback("Bytes 模式固定十六进制（支持 ?? 通配）");
                }
                return;
            }
            if (isFloatType(curT) || curT == Native.T_ALL) {
                showFeedback(curT == Native.T_ALL ? "All 联合类型固定十进制" : "浮点类型 (f32/f64) 强制十进制");
                return;
            }
            setGlobalHexMode(!hexMode);
        });
        LayoutParams hexLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        hexLp.leftMargin = gap4;
        inputRow.addView(hexToggleBtn, hexLp);

        // Contextual modifier toggle: 无符号 (i8/i16/i32) | 近似≈ (f32/f64) | 编码 (Str)
        numModToggleBtn = new TextView(ctx);
        numModToggleBtn.setText("无符号");
        numModToggleBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        numModToggleBtn.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        numModToggleBtn.setGravity(Gravity.CENTER);
        numModToggleBtn.setSingleLine(true);
        numModToggleBtn.setClickable(true);
        numModToggleBtn.setFocusable(false);
        numModToggleBtn.setMinHeight(UiStyle.dpInt(ctx, 44f));
        numModToggleBtn.setMinWidth(UiStyle.dpInt(ctx, 44f));
        numModToggleBtn.setPadding(UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 6f));
        numModToggleBtn.setOnClickListener(v -> {
            if (scanning) {
                return;
            }
            int curT = currentSelectedType();
            if (isUnsignedEligibleType(curT)) {
                unsignedMode = !unsignedMode;
                if (unsignedMode) {
                    stripNegativeSign(searchBuf1);
                    stripNegativeSign(searchBuf2);
                    if (!isUnsignedSafeScanMode(selectedMode)) {
                        selectedMode = Native.M_EXACT;
                    }
                }
                saveSettings(ctx);
                syncSearchControlsState();
                resultAdapter.notifyDataSetChanged();
                renderAddressTable();
                showFeedback(unsignedMode ? "已开启无符号模式 (u8/u16/u32 · 精确/变化/未变/XOR)" : "已切换回有符号模式");
            } else if (isFloatType(curT)) {
                floatApproxMode = !floatApproxMode;
                saveSettings(ctx);
                syncSearchControlsState();
                showFeedback(floatApproxMode ? "已开启浮点近似≈（如 12.3 自动扫 12.25~12.35）" : "已关闭浮点近似模式");
            } else if (curT == T_STRING) {
                stringSearchCharset = (stringSearchCharset + 1) % 3;
                syncSearchControlsState();
                showFeedback("字符串编码: " + charsetLabel(stringSearchCharset));
            }
        });
        LayoutParams modLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        modLp.leftMargin = gap4;
        inputRow.addView(numModToggleBtn, modLp);

        xorToggleBtn = new TextView(ctx);
        xorToggleBtn.setText("加密XOR");
        xorToggleBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        xorToggleBtn.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        xorToggleBtn.setGravity(Gravity.CENTER);
        xorToggleBtn.setSingleLine(true);
        xorToggleBtn.setClickable(true);
        xorToggleBtn.setFocusable(false);
        xorToggleBtn.setMinHeight(UiStyle.dpInt(ctx, 44f));
        xorToggleBtn.setMinWidth(UiStyle.dpInt(ctx, 54f));
        xorToggleBtn.setPadding(UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 6f));
        xorToggleBtn.setOnClickListener(v -> {
            if (scanning) {
                return;
            }
            setXorSearchMode(!xorSearchEnabled);
        });
        LayoutParams xorLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        xorLp.leftMargin = gap4;
        inputRow.addView(xorToggleBtn, xorLp);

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
            if (hasActiveScan) {
                showFeedback("新对齐方式在下次「首次扫描」时生效");
            }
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

        // Row 5c: Scan Scope selector + compact Big Endian (BE/LE) toggle
        LinearLayout scopeAndEndianRow = new LinearLayout(ctx);
        scopeAndEndianRow.setOrientation(HORIZONTAL);
        scopeAndEndianRow.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams scRowLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        scRowLp.bottomMargin = gap4;
        controlsBox.addView(scopeAndEndianRow, scRowLp);

        scopeBtn = UiStyle.makeButton(
                ctx, "范围: 全进程 ▾", UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED,
                UiStyle.BORDER_SUBTLE, UiStyle.TEXT_SECONDARY, 11f, 6f
        );
        scopeBtn.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        scopeBtn.setEllipsize(TextUtils.TruncateAt.END);
        scopeBtn.setMinHeight(UiStyle.dpInt(ctx, 40f));
        scopeBtn.setPadding(UiStyle.dpInt(ctx, 10f), UiStyle.dpInt(ctx, 5f),
                UiStyle.dpInt(ctx, 10f), UiStyle.dpInt(ctx, 5f));
        scopeBtn.setOnClickListener(v -> {
            if (scanning) {
                return;
            }
            openScopePicker();
        });
        scopeAndEndianRow.addView(scopeBtn, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        endianToggleBtn = UiStyle.makeButton(
                ctx, "LE", UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED,
                UiStyle.BORDER_SUBTLE, UiStyle.TEXT_SECONDARY, 10.5f, 6f
        );
        endianToggleBtn.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        endianToggleBtn.setMinHeight(UiStyle.dpInt(ctx, 40f));
        endianToggleBtn.setPadding(UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 5f),
                UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 5f));
        endianToggleBtn.setOnClickListener(v -> {
            if (scanning) {
                return;
            }
            setBigEndianMode(!bigEndianMode);
        });
        LayoutParams endLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        endLp.leftMargin = gap4;
        scopeAndEndianRow.addView(endianToggleBtn, endLp);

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

        batchEditBtn = UiStyle.makeButton(
                ctx, "批量改", UiStyle.HEX_AMBER_BG, UiStyle.HEX_AMBER_PRESSED,
                UiStyle.HEX_AMBER, UiStyle.HEX_AMBER, 10.5f, 5f
        );
        batchEditBtn.setTypeface(null, Typeface.BOLD);
        batchEditBtn.setMinHeight(UiStyle.dpInt(ctx, 40f));
        batchEditBtn.setPadding(UiStyle.dpInt(ctx, 9f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 9f), UiStyle.dpInt(ctx, 6f));
        batchEditBtn.setVisibility(GONE);
        batchEditBtn.setOnClickListener(v -> openBatchEditOverlay());
        LayoutParams beLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        beLp.leftMargin = gap4;
        hitBar.addView(batchEditBtn, beLp);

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

        // Row 6.5: XOR encryption guidance / baseline status strip
        xorBannerView = new TextView(ctx);
        xorBannerView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        xorBannerView.setTextColor(UiStyle.XOR_CYAN);
        xorBannerView.setBackground(UiStyle.roundedRect(ctx, UiStyle.XOR_BG, UiStyle.XOR_CYAN, 0.9f, 5f));
        xorBannerView.setPadding(UiStyle.dpInt(ctx, 7f), UiStyle.dpInt(ctx, 4f),
                UiStyle.dpInt(ctx, 7f), UiStyle.dpInt(ctx, 4f));
        xorBannerView.setVisibility(GONE);
        LayoutParams xbLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        xbLp.bottomMargin = gap4;
        searchResultsPane.addView(xorBannerView, xbLp);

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
        if (xorSearchEnabled && !isIntType(type)) {
            xorSearchEnabled = false;
            if (selectedMode == Native.M_XOR_EXACT) {
                selectedMode = Native.M_EXACT;
            }
            showFeedback("已切换为 " + safeTypeName(type) + "，自动关闭 XOR 加密模式");
        }
        if (type == Native.T_ALL && selectedMode == Native.M_UNKNOWN) {
            selectedMode = Native.M_EXACT;
            showFeedback("All 联合类型不支持未知初值，已切回精确模式");
        }
        if (isBytePatternType(type)) {
            if (inputTarget == InputTarget.SEARCH_VALUE_2) {
                inputTarget = InputTarget.SEARCH_VALUE_1;
            }
            if (type == T_GROUP || type == T_STRING) {
                keypadVisible = false;
                updateKeypadVisibility();
                setStatusText(type == T_GROUP
                        ? "已选 Group 组合搜索（点输入框或首次扫描输入表达式，如 u16:14 u16:7）"
                        : "已选 Str 字符串搜索（支持 UTF-8 / UTF-16LE / UTF-16BE）");
            } else {
                setStatusText("已选 Bytes 模式（支持 0-9 A-F 与 ?? 通配，仅首次扫描）");
            }
        } else {
            if ((isFloatType(type) || type == Native.T_ALL) && hexMode) {
                hexMode = false;
                sanitizeBufferForRadix(searchBuf1, false, true);
                sanitizeBufferForRadix(searchBuf2, false, true);
            } else if (!isFloatType(type) && type != Native.T_ALL) {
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
        if (isBytePatternSelected()) {
            showFeedback(safeTypeName(currentSelectedType()) + " 模式固定执行首次特征扫描");
            return;
        }
        if (currentSelectedType() == Native.T_ALL && mode == Native.M_UNKNOWN) {
            showFeedback("All 联合类型不支持「未知」初值，请改选具体类型");
            return;
        }
        if (unsignedMode && isUnsignedEligibleType(currentSelectedType()) && !isUnsignedSafeScanMode(mode)) {
            showFeedback("无符号模式暂只支持精确/变化/未变/加密XOR，比较大小请关闭无符号开关");
            return;
        }
        if (xorSearchEnabled) {
            showFeedback("XOR 加密模式固定使用「加密精确」，请先关闭加密XOR再切换模式");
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

    private void setXorSearchMode(boolean enabled) {
        if (enabled) {
            int curType = currentSelectedType();
            if (!isIntType(curType)) {
                int i32Idx = indexOfTypeCode(Native.T_I32);
                if (i32Idx >= 0) {
                    valueTypeIdx = i32Idx;
                }
                showFeedback("XOR 加密扫描仅支持整数类型 i8/i16/i32/i64，已自动切回 i32");
            }
            xorSearchEnabled = true;
            selectedMode = Native.M_XOR_EXACT;
            if (inputTarget == InputTarget.SEARCH_VALUE_2) {
                inputTarget = InputTarget.SEARCH_VALUE_1;
            }
            stripDecimalPoint(searchBuf1);
            setStatusText("已开启 XOR 加密扫描：输入明文数值 → 首次扫描 → 改变数值后输入新明文点「再次扫描」");
        } else {
            xorSearchEnabled = false;
            if (selectedMode == Native.M_XOR_EXACT) {
                selectedMode = Native.M_EXACT;
            }
            setStatusText("已关闭 XOR 加密扫描");
        }
        syncSearchControlsState();
        syncKeypadForCurrentTarget();
        refreshSettingsViews();
    }

    private void setGlobalHexMode(boolean enabled) {
        int curT = currentSelectedType();
        if (isBytePatternType(curT)) {
            return;
        }
        boolean effective = !isFloatType(curT) && curT != Native.T_ALL && enabled;
        this.hexMode = effective;
        sanitizeBufferForRadix(searchBuf1, effective, isFloatType(curT) || curT == Native.T_ALL);
        sanitizeBufferForRadix(searchBuf2, effective, isFloatType(curT) || curT == Native.T_ALL);
        if (inputTarget == InputTarget.RESULT_VALUE) {
            sanitizeBufferForRadix(editBuf, effective && !isFloatType(editingResultType), isFloatType(editingResultType));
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
        boolean isBytes = isBytePatternType(selType);
        boolean isAll = (selType == Native.T_ALL);
        boolean isFloat = isFloatType(selType);
        boolean effHex = effectiveHexMode(selType);

        // 1. Type chips
        for (int i = 0; i < typeChips.length; i++) {
            boolean selected = (i == valueTypeIdx);
            int code = VALUE_TYPE_CODES[i];
            boolean patChip = isBytePatternType(code);
            boolean allChip = (code == Native.T_ALL);
            TextView chip = typeChips[i];
            chip.setEnabled(!scanning);
            chip.setAlpha(scanning ? 0.45f : 1f);
            int selBg = patChip ? UiStyle.HEX_AMBER_BG : (allChip ? UiStyle.SCOPE_BG : UiStyle.ACCENT_BG);
            int selBorder = patChip ? UiStyle.HEX_AMBER : (allChip ? UiStyle.SCOPE_EMERALD : UiStyle.ACCENT);
            int selText = patChip ? UiStyle.HEX_AMBER : (allChip ? UiStyle.SCOPE_EMERALD : UiStyle.TEXT_PRIMARY);
            chip.setTextColor(selected ? selText : UiStyle.TEXT_SECONDARY);
            chip.setBackground(UiStyle.roundedRect(
                    ctx,
                    selected ? selBg : UiStyle.BG_SURFACE,
                    selected ? selBorder : UiStyle.BORDER_SUBTLE,
                    1f,
                    5f
            ));
        }

        // 2. Mode chips (Row 1 + Row 2) — dimmed in Bytes/Group/Str mode; XOR highlights chip 0
        for (int i = 0; i < PRIMARY_MODES.length; i++) {
            if (i == 0 && xorSearchEnabled && !isBytes) {
                TextView chip = primaryModeChips[0];
                chip.setText("加密精确");
                chip.setEnabled(!scanning);
                chip.setAlpha(scanning ? 0.45f : 1f);
                chip.setTextColor(UiStyle.XOR_CYAN);
                chip.setTypeface(null, Typeface.BOLD);
                chip.setBackground(UiStyle.roundedRect(ctx, UiStyle.XOR_BG, UiStyle.XOR_CYAN, 1.1f, 5f));
            } else {
                if (i == 0) {
                    primaryModeChips[0].setText(modeLabel(PRIMARY_MODES[0]));
                }
                styleModeChip(primaryModeChips[i], !isBytes && !xorSearchEnabled && PRIMARY_MODES[i] == selectedMode, isBytes || xorSearchEnabled);
            }
        }
        for (int i = 0; i < SECONDARY_MODES.length; i++) {
            boolean disabledMode = isBytes || xorSearchEnabled || (isAll && SECONDARY_MODES[i] == Native.M_UNKNOWN);
            styleModeChip(secondaryModeChips[i], !disabledMode && SECONDARY_MODES[i] == selectedMode, disabledMode);
        }
        syncSecondaryModesVisibility();

        // 2.4 Contextual modifier toggle: 无符号 (i8/i16/i32) | 近似≈ (f32/f64) | 编码 (Str)
        if (numModToggleBtn != null) {
            if (isUnsignedEligibleType(selType)) {
                numModToggleBtn.setVisibility(VISIBLE);
                numModToggleBtn.setEnabled(!scanning);
                numModToggleBtn.setAlpha(scanning ? 0.45f : 1f);
                numModToggleBtn.setText(unsignedMode ? "无符号✓" : "无符号");
                numModToggleBtn.setTextColor(unsignedMode ? UiStyle.SCOPE_EMERALD : UiStyle.TEXT_SECONDARY);
                numModToggleBtn.setBackground(UiStyle.selectableRounded(
                        ctx,
                        unsignedMode ? UiStyle.SCOPE_BG : UiStyle.BG_SURFACE,
                        unsignedMode ? UiStyle.SCOPE_PRESSED : UiStyle.BG_SURFACE_PRESSED,
                        unsignedMode ? UiStyle.SCOPE_EMERALD : UiStyle.BORDER_SUBTLE,
                        unsignedMode ? 1.15f : 1f,
                        6f
                ));
            } else if (isFloat) {
                numModToggleBtn.setVisibility(VISIBLE);
                numModToggleBtn.setEnabled(!scanning);
                numModToggleBtn.setAlpha(scanning ? 0.45f : 1f);
                numModToggleBtn.setText(floatApproxMode ? "近似≈✓" : "近似≈");
                numModToggleBtn.setTextColor(floatApproxMode ? UiStyle.ACCENT : UiStyle.TEXT_SECONDARY);
                numModToggleBtn.setBackground(UiStyle.selectableRounded(
                        ctx,
                        floatApproxMode ? UiStyle.ACCENT_BG : UiStyle.BG_SURFACE,
                        floatApproxMode ? UiStyle.ACCENT_BG_PRESSED : UiStyle.BG_SURFACE_PRESSED,
                        floatApproxMode ? UiStyle.ACCENT : UiStyle.BORDER_SUBTLE,
                        floatApproxMode ? 1.15f : 1f,
                        6f
                ));
            } else if (selType == T_STRING) {
                numModToggleBtn.setVisibility(VISIBLE);
                numModToggleBtn.setEnabled(!scanning);
                numModToggleBtn.setAlpha(scanning ? 0.45f : 1f);
                numModToggleBtn.setText(charsetLabel(stringSearchCharset));
                numModToggleBtn.setTextColor(UiStyle.HEX_AMBER);
                numModToggleBtn.setBackground(UiStyle.selectableRounded(
                        ctx, UiStyle.HEX_AMBER_BG, UiStyle.HEX_AMBER_PRESSED, UiStyle.HEX_AMBER, 1f, 6f
                ));
            } else {
                numModToggleBtn.setVisibility(GONE);
            }
        }

        // 2.5 XOR toggle chip & Scope selector bar
        if (xorToggleBtn != null) {
            boolean xorSupported = isIntType(selType);
            xorToggleBtn.setEnabled(!scanning);
            xorToggleBtn.setAlpha((scanning || (!xorSupported && !xorSearchEnabled)) ? 0.45f : 1f);
            if (xorSearchEnabled) {
                xorToggleBtn.setText("XOR ✓");
                xorToggleBtn.setTextColor(UiStyle.XOR_CYAN);
                xorToggleBtn.setBackground(UiStyle.selectableRounded(
                        ctx, UiStyle.XOR_BG, UiStyle.XOR_PRESSED, UiStyle.XOR_CYAN, 1.2f, 6f
                ));
            } else {
                xorToggleBtn.setText("加密XOR");
                xorToggleBtn.setTextColor(UiStyle.TEXT_SECONDARY);
                xorToggleBtn.setBackground(UiStyle.selectableRounded(
                        ctx, UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED, UiStyle.BORDER_SUBTLE, 1f, 6f
                ));
            }
        }
        if (scopeBtn != null) {
            scopeBtn.setEnabled(!scanning);
            scopeBtn.setAlpha(scanning ? 0.45f : 1f);
            scopeBtn.setText((bigEndianMode ? "[BE] 范围: " : "范围: ") + activeScopeShortLabel + " ▾");
            boolean narrowed = (activeScopeMode != Native.SCOPE_ALL);
            scopeBtn.setTextColor(narrowed ? UiStyle.SCOPE_EMERALD : (bigEndianMode ? UiStyle.HEX_AMBER : UiStyle.TEXT_SECONDARY));
            scopeBtn.setBackground(UiStyle.selectableRounded(
                    ctx,
                    narrowed ? UiStyle.SCOPE_BG : (bigEndianMode ? UiStyle.HEX_AMBER_BG : UiStyle.BG_SURFACE),
                    narrowed ? UiStyle.SCOPE_PRESSED : (bigEndianMode ? UiStyle.HEX_AMBER_PRESSED : UiStyle.BG_SURFACE_PRESSED),
                    narrowed ? UiStyle.SCOPE_EMERALD : (bigEndianMode ? UiStyle.HEX_AMBER : UiStyle.BORDER_SUBTLE),
                    (narrowed || bigEndianMode) ? 1.1f : 1f,
                    6f
            ));
        }
        if (endianToggleBtn != null) {
            endianToggleBtn.setEnabled(!scanning);
            endianToggleBtn.setAlpha(scanning ? 0.45f : 1f);
            endianToggleBtn.setText(bigEndianMode ? "BE ✓" : "LE");
            endianToggleBtn.setTextColor(bigEndianMode ? UiStyle.HEX_AMBER : UiStyle.TEXT_SECONDARY);
            endianToggleBtn.setBackground(UiStyle.selectableRounded(
                    ctx,
                    bigEndianMode ? UiStyle.HEX_AMBER_BG : UiStyle.BG_SURFACE,
                    bigEndianMode ? UiStyle.HEX_AMBER_PRESSED : UiStyle.BG_SURFACE_PRESSED,
                    bigEndianMode ? UiStyle.HEX_AMBER : UiStyle.BORDER_SUBTLE,
                    bigEndianMode ? 1.15f : 1f,
                    6f
            ));
        }
        if (xorBannerView != null) {
            if (activeScanXor && hasActiveScan && totalHitCount > 0L) {
                xorBannerView.setVisibility(VISIBLE);
                if (activeScanXorRound == 0) {
                    xorBannerView.setText("已建立 XOR 基线，请在游戏内改变数值后输入新明文点「再次扫描」");
                    xorBannerView.setTextColor(UiStyle.HEX_AMBER);
                    xorBannerView.setBackground(UiStyle.roundedRect(ctx, UiStyle.HEX_AMBER_BG, UiStyle.HEX_AMBER, 0.9f, 5f));
                } else {
                    xorBannerView.setText("XOR 密钥已破解（第 " + activeScanXorRound + " 轮）· 列表展示明文，点数值可直接输入明文改写");
                    xorBannerView.setTextColor(UiStyle.XOR_CYAN);
                    xorBannerView.setBackground(UiStyle.roundedRect(ctx, UiStyle.XOR_BG, UiStyle.XOR_CYAN, 0.9f, 5f));
                }
            } else if (xorSearchEnabled) {
                xorBannerView.setVisibility(VISIBLE);
                xorBannerView.setText("XOR 加密扫描：输入屏幕明文数值 → 首次扫描 → 游戏中改值后输入新明文点「再次扫描」自动破解异或密钥");
                xorBannerView.setTextColor(UiStyle.XOR_CYAN);
                xorBannerView.setBackground(UiStyle.roundedRect(ctx, UiStyle.XOR_BG, UiStyle.XOR_CYAN, 0.9f, 5f));
            } else {
                xorBannerView.setVisibility(GONE);
            }
        }

        // 3. Global 0x toggle button
        if (isBytes) {
            hexToggleBtn.setEnabled(!scanning);
            hexToggleBtn.setAlpha(scanning ? 0.45f : 1f);
            hexToggleBtn.setText(selType == T_BYTES ? "HEX" : "编辑");
            hexToggleBtn.setTextColor(UiStyle.HEX_AMBER);
            hexToggleBtn.setBackground(UiStyle.selectableRounded(
                    ctx, UiStyle.HEX_AMBER_BG, UiStyle.HEX_AMBER_PRESSED, UiStyle.HEX_AMBER, 1f, 6f
            ));
        } else if (isFloat || isAll) {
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

        // 5. Action buttons & scanning lock (Next scan disabled/greyed under Bytes/Group/Str)
        boolean canNext = !scanning && !isBytes && !activeScanIsBytes && hasActiveScan && totalHitCount > 0;
        firstScanBtn.setEnabled(!scanning);
        firstScanBtn.setAlpha(scanning ? 0.45f : 1f);
        firstScanBtn.setText(scanning ? "扫描中..." : "首次扫描");

        nextScanBtn.setEnabled(canNext);
        nextScanBtn.setAlpha(canNext ? 1f : 0.4f);

        boolean canUndo = !scanning && undoDepth > 0;
        undoScanBtn.setEnabled(canUndo);
        undoScanBtn.setAlpha(canUndo ? 1f : 0.4f);
        undoScanBtn.setText(undoDepth > 0 ? ("撤销(" + undoDepth + ")") : "撤销");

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

        if (batchEditBtn != null) {
            boolean showBatch = !scanning && hasActiveScan && !activeScanIsBytes
                    && totalHitCount >= 2L && totalHitCount <= 64L;
            batchEditBtn.setVisibility(showBatch ? VISIBLE : GONE);
        }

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
            if (lastScanErrorHint != null && !lastScanErrorHint.isEmpty()) {
                resultsEmptyView.setText(lastScanErrorHint);
                resultsEmptyView.setTextColor(UiStyle.HEX_AMBER);
            } else {
                resultsEmptyView.setTextColor(UiStyle.TEXT_MUTED);
                int selT = currentSelectedType();
                resultsEmptyView.setText(selT == T_BYTES
                        ? "点击上方输入框输入字节序列（如 A1 ?? FF），再点「首次扫描」"
                        : (selT == T_GROUP
                        ? "点击上方输入框输入组合表达式（如 u16:14 u16:7 或 i32:100 ??4 i32:50），再点「首次扫描」"
                        : (selT == T_STRING
                        ? "点击上方输入框输入要搜索的字符串（支持 UTF-8 / UTF-16LE / UTF-16BE），再点「首次扫描」"
                        : (selT == Native.T_ALL
                        ? "All 联合扫描将一次覆盖 i16 / i32 / f32，输入数值后点「首次扫描」"
                        : (xorSearchEnabled
                        ? "输入屏幕上看到的明文数值 → 首次扫描 → 在游戏中改变数值 → 输入新明文点「再次扫描」自动破解异或密钥"
                        : "点击上方输入框用自绘键盘输入数值，再点「首次扫描」")))));
            }
            return;
        }
        String suffix = activeScanIsBytes
                ? (" · " + activeScanBytesLabel + "(" + activeBytesPatternLen + "B)")
                : (" · " + safeTypeName(activeScanType));
        if (!activeScanIsBytes && unsignedMode && isUnsignedEligibleType(activeScanType)) {
            suffix += "(u)";
        }
        if (!activeScanIsBytes && floatApproxMode && isFloatType(activeScanType)) {
            suffix += "(≈)";
        }
        if (bigEndianMode) {
            suffix += " · BE";
        }
        if (activeScanXor) {
            suffix += (activeScanXorRound == 0 ? " · XOR基线" : (" · XOR#" + activeScanXorRound));
        }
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
            if (lastScanErrorHint != null && !lastScanErrorHint.isEmpty()) {
                resultsEmptyView.setText(lastScanErrorHint);
                resultsEmptyView.setTextColor(UiStyle.HEX_AMBER);
            } else {
                resultsEmptyView.setTextColor(UiStyle.TEXT_MUTED);
                resultsEmptyView.setText(activeScanIsBytes
                        ? "命中 0 条。可修改字节模式后重新「首次扫描」，或点「撤销」。"
                        : "可用对齐 1 重新「首次扫描」。若再次扫描没有结果，可撤销后按「变化」筛选。\n"
                        + "如果剩余量由游戏实时计算，试试搜索已用量。");
            }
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

    private UndoMeta captureCurrentUndoMeta() {
        return new UndoMeta(
                hasActiveScan, activeScanType, activeScanIsBytes,
                activeBytesPatternLen, activeScanBytesLabel,
                activeScanXor, activeScanXorRound, activeScanXorPlain, scanRoundCount
        );
    }

    private void commitUndoMetaOnScanSuccess(UndoMeta preMeta, long prevHitsBeforeScan, int nativeDepth) {
        if (preMeta != null && prevHitsBeforeScan > 0L && nativeDepth > 0) {
            undoMetaStack.add(preMeta);
        }
        trimUndoMetaToDepth(nativeDepth);
    }

    private void trimUndoMetaToDepth(int nativeDepth) {
        int cap = Math.max(0, Math.min(8, nativeDepth));
        if (cap == 0) {
            undoMetaStack.clear();
        } else {
            while (undoMetaStack.size() > cap) {
                undoMetaStack.remove(0);
            }
        }
        hasUndoMeta = !undoMetaStack.isEmpty();
        if (hasUndoMeta) {
            UndoMeta top = undoMetaStack.get(undoMetaStack.size() - 1);
            prevScanType = top.scanType;
            prevScanIsBytes = top.isBytes;
            prevBytesPatternLen = top.bytesLen;
            prevScanBytesLabel = top.bytesLabel;
            prevScanXor = top.xorActive;
            prevScanXorRound = top.xorRound;
            prevScanXorPlain = top.xorPlain;
        }
    }

    private void unfreezeOrphanAsync(final long orphanAddr) {
        liveFrozenTypeByAddr.remove(orphanAddr);
        executeSafe(ioExecutor, () -> {
            int cnt = -1;
            try {
                Native.unfreeze(orphanAddr);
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

    private void setBigEndianMode(boolean enabled) {
        if (this.bigEndianMode == enabled) {
            return;
        }
        this.bigEndianMode = enabled;
        saveSettings(getContext());
        if (hexView != null) {
            hexView.setBigEndian(enabled);
        }
        final boolean targetBe = enabled;
        executeSafe(ioExecutor, () -> {
            try {
                Native.setBigEndian(targetBe);
            } catch (UnsatisfiedLinkError ignored) {
            } catch (Throwable t) {
                Log.w(Boot.TAG, "[ui] setBigEndian error: " + t.getMessage());
            }
            mainHandler.post(() -> {
                if (hasActiveScan && totalHitCount > 0L && !activeScanIsBytes) {
                    refreshCachedResultValues();
                }
                if (!addressEntries.isEmpty()) {
                    pollAddressValuesAsync();
                }
            });
        });
        updateTextSearchPreview();
        syncSearchControlsState();
        refreshSettingsViews();
        showFeedback(enabled ? "已开启大端序 [BE]（适配 MD / N64 / GC / Wii）" : "已切回小端序 [LE]（默认）");
    }

    private static int safeScanUndoDepth() {
        try {
            return Math.max(0, Native.scanUndoDepth());
        } catch (UnsatisfiedLinkError ignored) {
            return 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static long[] safeResultPrevRaws(int from, int count) {
        try {
            return Native.resultPrevRaws(from, count);
        } catch (UnsatisfiedLinkError ignored) {
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static long[] safeResultFirstRaws(int from, int count) {
        try {
            return Native.resultFirstRaws(from, count);
        } catch (UnsatisfiedLinkError ignored) {
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /* =========================================================================
       Embedded Scan Scope Selector: Simple Mode (CE Switches) + Full Mode
       ========================================================================= */

    private FrameLayout buildScopePickerOverlay(Context ctx) {
        FrameLayout scrim = new FrameLayout(ctx);
        scrim.setBackgroundColor(0xCC06090F);
        scrim.setClickable(true);
        scrim.setFocusable(false);
        scrim.setOnClickListener(v -> closeScopePicker());

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(VERTICAL);
        card.setClickable(true);
        card.setFocusable(false);
        card.setBackground(UiStyle.roundedRect(ctx, UiStyle.BG_PANEL, UiStyle.BORDER_ACTIVE, 1.2f, 10f));
        int pad = UiStyle.dpInt(ctx, 10f);
        card.setPadding(pad, pad, pad, pad);

        // Header row
        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams hLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        hLp.bottomMargin = UiStyle.dpInt(ctx, 6f);
        card.addView(header, hLp);

        TextView title = new TextView(ctx);
        title.setText("扫描范围选择");
        title.setTextColor(UiStyle.TEXT_PRIMARY);
        title.setTypeface(null, Typeface.BOLD);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(title, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView refreshBtn = UiStyle.makeButton(
                ctx, "刷新", UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED,
                UiStyle.BORDER_SUBTLE, UiStyle.TEXT_SECONDARY, 11f, 5f
        );
        refreshBtn.setMinHeight(UiStyle.dpInt(ctx, 36f));
        refreshBtn.setPadding(UiStyle.dpInt(ctx, 10f), UiStyle.dpInt(ctx, 4f),
                UiStyle.dpInt(ctx, 10f), UiStyle.dpInt(ctx, 4f));
        refreshBtn.setOnClickListener(v -> loadScopePickerRegionsAsync());
        LayoutParams rLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        rLp.leftMargin = UiStyle.dpInt(ctx, 6f);
        header.addView(refreshBtn, rLp);

        TextView closeOverlayBtn = UiStyle.makeButton(
                ctx, "×", UiStyle.DANGER_BG, UiStyle.DANGER_PRESSED,
                UiStyle.DANGER, UiStyle.TEXT_PRIMARY, 14f, 5f
        );
        closeOverlayBtn.setMinHeight(UiStyle.dpInt(ctx, 36f));
        closeOverlayBtn.setMinWidth(UiStyle.dpInt(ctx, 36f));
        closeOverlayBtn.setOnClickListener(v -> closeScopePicker());
        LayoutParams cLp = new LayoutParams(UiStyle.dpInt(ctx, 36f), LayoutParams.WRAP_CONTENT);
        cLp.leftMargin = UiStyle.dpInt(ctx, 6f);
        header.addView(closeOverlayBtn, cLp);

        // Compact 2-segment toggle bar: [精简模式] | [完全模式]
        LinearLayout modeSegBar = new LinearLayout(ctx);
        modeSegBar.setOrientation(HORIZONTAL);
        modeSegBar.setGravity(Gravity.CENTER_VERTICAL);
        modeSegBar.setBackground(UiStyle.roundedRect(ctx, UiStyle.BG_INPUT, UiStyle.BORDER_SUBTLE, 1f, 7f));
        int segPad = UiStyle.dpInt(ctx, 2.5f);
        modeSegBar.setPadding(segPad, segPad, segPad, segPad);
        LayoutParams segLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        segLp.bottomMargin = UiStyle.dpInt(ctx, 5f);
        card.addView(modeSegBar, segLp);

        scopePickerSimpleTabBtn = makeScopeModeSegmentBtn(ctx, "精简模式", v -> switchScopePickerViewMode(false));
        scopePickerFullTabBtn = makeScopeModeSegmentBtn(ctx, "完全模式", v -> switchScopePickerViewMode(true));

        LayoutParams leftSegLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        modeSegBar.addView(scopePickerSimpleTabBtn, leftSegLp);

        View segDivider = new View(ctx);
        segDivider.setBackgroundColor(UiStyle.BORDER_SUBTLE);
        LayoutParams divLp = new LayoutParams(UiStyle.dpInt(ctx, 1f), UiStyle.dpInt(ctx, 16f));
        divLp.leftMargin = UiStyle.dpInt(ctx, 3f);
        divLp.rightMargin = UiStyle.dpInt(ctx, 3f);
        modeSegBar.addView(segDivider, divLp);

        LayoutParams rightSegLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        modeSegBar.addView(scopePickerFullTabBtn, rightSegLp);
        syncScopePickerModeTabs();

        scopePickerSummaryTv = new TextView(ctx);
        scopePickerSummaryTv.setTextColor(UiStyle.SCOPE_EMERALD);
        scopePickerSummaryTv.setTypeface(Typeface.MONOSPACE);
        scopePickerSummaryTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        scopePickerSummaryTv.setSingleLine(true);
        scopePickerSummaryTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        LayoutParams sumLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        sumLp.bottomMargin = UiStyle.dpInt(ctx, 5f);
        card.addView(scopePickerSummaryTv, sumLp);

        scopePickerScroll = new ScrollView(ctx);
        scopePickerScroll.setBackground(UiStyle.roundedRect(ctx, UiStyle.BG_INPUT, UiStyle.BORDER_SUBTLE, 1f, 6f));
        int sPad = UiStyle.dpInt(ctx, 6f);
        scopePickerScroll.setPadding(sPad, sPad, sPad, sPad);
        scopePickerContentBox = new LinearLayout(ctx);
        scopePickerContentBox.setOrientation(VERTICAL);
        scopePickerScroll.addView(scopePickerContentBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        card.addView(scopePickerScroll, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        );
        int margin = UiStyle.dpInt(ctx, 10f);
        cardLp.setMargins(margin, margin, margin, margin);
        scrim.addView(card, cardLp);
        return scrim;
    }

    private TextView makeScopeModeSegmentBtn(Context ctx, String label, OnClickListener onClick) {
        TextView btn = new TextView(ctx);
        btn.setText(label);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        btn.setGravity(Gravity.CENTER);
        btn.setSingleLine(true);
        btn.setClickable(true);
        btn.setFocusable(false);
        btn.setMinHeight(UiStyle.dpInt(ctx, 32f));
        btn.setPadding(UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 4f),
                UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 4f));
        btn.setOnClickListener(onClick);
        return btn;
    }

    private void syncScopePickerModeTabs() {
        Context ctx = getContext();
        if (scopePickerSimpleTabBtn != null) {
            boolean active = !scopePickerFullMode;
            scopePickerSimpleTabBtn.setTextColor(active ? UiStyle.TEXT_PRIMARY : UiStyle.TEXT_SECONDARY);
            scopePickerSimpleTabBtn.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
            scopePickerSimpleTabBtn.setBackground(active
                    ? UiStyle.roundedRect(ctx, UiStyle.ACCENT_BG, UiStyle.ACCENT, 1f, 5f)
                    : UiStyle.selectableRounded(ctx, 0x00000000, UiStyle.BG_SURFACE_PRESSED, 0, 0f, 5f));
        }
        if (scopePickerFullTabBtn != null) {
            boolean active = scopePickerFullMode;
            scopePickerFullTabBtn.setTextColor(active ? UiStyle.TEXT_PRIMARY : UiStyle.TEXT_SECONDARY);
            scopePickerFullTabBtn.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
            scopePickerFullTabBtn.setBackground(active
                    ? UiStyle.roundedRect(ctx, UiStyle.ACCENT_BG, UiStyle.ACCENT, 1f, 5f)
                    : UiStyle.selectableRounded(ctx, 0x00000000, UiStyle.BG_SURFACE_PRESSED, 0, 0f, 5f));
        }
    }

    private void switchScopePickerViewMode(boolean fullMode) {
        if (scopePickerFullMode == fullMode) {
            return;
        }
        scopePickerFullMode = fullMode;
        saveSettings(getContext());
        syncScopePickerModeTabs();
        if (scopePickerScroll != null) {
            scopePickerScroll.scrollTo(0, 0);
        }
        if (lastScopeSnapshot != null) {
            renderScopePicker(lastScopeSnapshot);
        } else {
            loadScopePickerRegionsAsync();
        }
    }

    private boolean hasVisibleTextInputOverlay() {
        return (textSearchOverlay != null && textSearchOverlay.getVisibility() == VISIBLE)
                || (batchEditOverlay != null && batchEditOverlay.getVisibility() == VISIBLE)
                || (ctOverlay != null && ctOverlay.getVisibility() == VISIBLE)
                || (cheatOverlay != null && cheatOverlay.getVisibility() == VISIBLE)
                || (il2cppOverlay != null && il2cppOverlay.getVisibility() == VISIBLE);
    }

    private void syncTextInputFocus() {
        if (callbacks != null) {
            callbacks.onTextInputFocusRequested(hasVisibleTextInputOverlay());
        }
    }

    private void closeAllOverlays() {
        closeScopePicker();
        closePointerPicker();
        closeTextSearchOverlay();
        closeBatchEditOverlay();
        closeCtOverlay();
        closeCheatOverlay();
        closeIl2cppOverlay();
        if (callbacks != null) {
            callbacks.onTextInputFocusRequested(false);
        }
    }

    private void openScopePicker() {
        if (scopePickerOverlay == null) {
            return;
        }
        closeAllOverlays();
        keypadVisible = false;
        updateKeypadVisibility();
        syncScopePickerModeTabs();
        scopePickerSummaryTv.setText("当前范围: " + activeScopeDetailLabel);
        scopePickerOverlay.setVisibility(VISIBLE);
        if (scopePickerScroll != null) {
            scopePickerScroll.scrollTo(0, 0);
        }
        loadScopePickerRegionsAsync();
    }

    private void closeScopePicker() {
        if (scopePickerOverlay != null && scopePickerOverlay.getVisibility() != GONE) {
            scopePickerOverlay.setVisibility(GONE);
        }
    }

    private static long sumRegionBytes(List<RegionHelper.RegionInfo> list) {
        long total = 0L;
        if (list != null) {
            for (RegionHelper.RegionInfo r : list) {
                total += r.size;
            }
        }
        return total;
    }

    private void loadScopePickerRegionsAsync() {
        if (scopePickerContentBox == null) {
            return;
        }
        final int gen = ++scopePickerGen;
        scopePickerContentBox.removeAllViews();
        scopePickerEmuHeaderTv = null;
        scopePickerEmuFilterRow = null;
        scopePickerEmuListBox = null;
        TextView loading = new TextView(getContext());
        loading.setText("正在读取内存区域统计...");
        loading.setTextColor(UiStyle.TEXT_MUTED);
        loading.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        loading.setGravity(Gravity.CENTER);
        loading.setPadding(UiStyle.dpInt(getContext(), 12f), UiStyle.dpInt(getContext(), 20f),
                UiStyle.dpInt(getContext(), 12f), UiStyle.dpInt(getContext(), 20f));
        scopePickerContentBox.addView(loading, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        boolean submitted = executeSafe(ioExecutor, () -> {
            String[] maps = null;
            String err = null;
            try {
                maps = Native.scannableMaps();
            } catch (UnsatisfiedLinkError ule) {
                err = "Native 库未加载，仅可切换快捷预设";
            } catch (Throwable t) {
                err = "读取内存映射异常: " + t.getMessage();
            }
            boolean hasMaps = (maps != null);
            List<RegionHelper.RegionInfo> allRegions = hasMaps
                    ? RegionHelper.filterByScope(maps, Native.SCOPE_ALL) : Collections.emptyList();
            List<RegionHelper.RegionInfo> anonRegions = hasMaps
                    ? RegionHelper.filterByScope(maps, Native.SCOPE_ANON_HEAP) : Collections.emptyList();
            List<RegionHelper.RegionInfo> emuSmallRegions = hasMaps
                    ? RegionHelper.filterByScope(maps, Native.SCOPE_EMU_SMALL) : Collections.emptyList();
            List<RegionHelper.RegionInfo> emuMedRegions = hasMaps
                    ? RegionHelper.filterByScope(maps, Native.SCOPE_EMU_MED) : Collections.emptyList();
            List<RegionHelper.RegionInfo> emuLargeRegions = hasMaps
                    ? RegionHelper.filterByScope(maps, Native.SCOPE_EMU_LARGE) : Collections.emptyList();
            List<RegionHelper.RegionInfo> emuRegions = hasMaps
                    ? RegionHelper.recommendEmulatorRegions(maps) : Collections.emptyList();

            List<RegionHelper.RegionInfo> topRegions = new ArrayList<>(allRegions);
            Collections.sort(topRegions, new Comparator<RegionHelper.RegionInfo>() {
                @Override
                public int compare(RegionHelper.RegionInfo a, RegionHelper.RegionInfo b) {
                    int cmp = ValueFormat.compareUnsignedLong(b.size, a.size);
                    return cmp != 0 ? cmp : ValueFormat.compareUnsignedLong(a.start, b.start);
                }
            });
            if (topRegions.size() > 30) {
                topRegions = new ArrayList<>(topRegions.subList(0, 30));
            }

            final ScopePickerSnapshot snapshot = new ScopePickerSnapshot(
                    hasMaps,
                    allRegions.size(),
                    sumRegionBytes(allRegions),
                    anonRegions.size(),
                    sumRegionBytes(anonRegions),
                    emuSmallRegions.size(),
                    sumRegionBytes(emuSmallRegions),
                    emuMedRegions.size(),
                    sumRegionBytes(emuMedRegions),
                    emuLargeRegions.size(),
                    sumRegionBytes(emuLargeRegions),
                    emuRegions,
                    topRegions,
                    err
            );
            mainHandler.post(() -> {
                if (gen != scopePickerGen || scopePickerContentBox == null) {
                    return;
                }
                lastScopeSnapshot = snapshot;
                renderScopePicker(snapshot);
            });
        });
        if (!submitted) {
            ScopePickerSnapshot fallback = new ScopePickerSnapshot(
                    false, 0, 0L, 0, 0L, 0, 0L, 0, 0L, 0, 0L,
                    Collections.emptyList(), Collections.emptyList(), "任务提交失败"
            );
            lastScopeSnapshot = fallback;
            renderScopePicker(fallback);
        }
    }

    private static String formatScopeStatsText(boolean hasMaps, int count, long bytes) {
        if (!hasMaps) {
            return "";
        }
        return "共 " + count + " 段 / " + RegionHelper.formatSize(bytes);
    }

    private void renderScopePicker(ScopePickerSnapshot snap) {
        Context ctx = getContext();
        scopePickerContentBox.removeAllViews();
        scopePickerEmuHeaderTv = null;
        scopePickerEmuFilterRow = null;
        scopePickerEmuListBox = null;
        scopePickerSummaryTv.setText("当前范围: " + activeScopeDetailLabel);

        if (snap.err != null && !snap.err.isEmpty()) {
            TextView warn = new TextView(ctx);
            warn.setText(snap.err);
            warn.setTextColor(UiStyle.HEX_AMBER);
            warn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            LayoutParams wLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            wLp.bottomMargin = UiStyle.dpInt(ctx, 6f);
            scopePickerContentBox.addView(warn, wLp);
        }

        if (!scopePickerFullMode) {
            renderSimpleScopePicker(ctx, snap);
        } else {
            renderFullScopePicker(ctx, snap);
        }
    }

    private void renderSimpleScopePicker(Context ctx, ScopePickerSnapshot snap) {
        addScopeSectionHeader(ctx, "常规范围");
        addRegularPresetCards(ctx, snap);

        addScopeSectionHeader(ctx, "模拟器一键开关");
        addEmuPresetCards(ctx, snap);

        TextView switchHint = new TextView(ctx);
        switchHint.setText("需要查看具体地址或手动锁单块内存？点此切换「完全模式」→");
        switchHint.setTextColor(UiStyle.TEXT_MUTED);
        switchHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        switchHint.setGravity(Gravity.CENTER);
        switchHint.setClickable(true);
        switchHint.setFocusable(false);
        switchHint.setPadding(UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 8f),
                UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 6f));
        switchHint.setOnClickListener(v -> switchScopePickerViewMode(true));
        scopePickerContentBox.addView(switchHint, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
    }

    private void renderFullScopePicker(Context ctx, ScopePickerSnapshot snap) {
        // 1. Quick presets (including 3 emulator one-click tiers)
        addScopeSectionHeader(ctx, "快捷预设（一键档位）");
        addRegularPresetCards(ctx, snap);
        addEmuPresetCards(ctx, snap);

        // 2. Emulator RAM recommendations + console filter pills
        scopePickerEmuHeaderTv = addScopeSectionHeader(ctx, "模拟器 RAM 推荐区 (" + snap.emuRegions.size() + ")");

        HorizontalScrollView filterScroll = new HorizontalScrollView(ctx);
        filterScroll.setHorizontalScrollBarEnabled(false);
        filterScroll.setFocusable(false);
        scopePickerEmuFilterRow = new LinearLayout(ctx);
        scopePickerEmuFilterRow.setOrientation(HORIZONTAL);
        scopePickerEmuFilterRow.setGravity(Gravity.CENTER_VERTICAL);
        filterScroll.addView(scopePickerEmuFilterRow, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        LayoutParams fsLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        fsLp.bottomMargin = UiStyle.dpInt(ctx, 6f);
        scopePickerContentBox.addView(filterScroll, fsLp);

        scopePickerEmuListBox = new LinearLayout(ctx);
        scopePickerEmuListBox.setOrientation(VERTICAL);
        scopePickerContentBox.addView(scopePickerEmuListBox, new LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT
        ));
        refreshScopePickerEmuSection(ctx, snap);

        // 3. Top 30 scannable regions by size descending
        String topTitle = "全部可扫区域" + (snap.allCount > 0
                ? ("（按大小降序 Top " + snap.topRegions.size() + " / 共 " + snap.allCount + " 段）")
                : "");
        addScopeSectionHeader(ctx, topTitle);
        if (snap.topRegions.isEmpty()) {
            TextView emptyAll = new TextView(ctx);
            emptyAll.setText("暂无可扫区域列表");
            emptyAll.setTextColor(UiStyle.TEXT_MUTED);
            emptyAll.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            emptyAll.setPadding(UiStyle.dpInt(ctx, 4f), UiStyle.dpInt(ctx, 2f),
                    UiStyle.dpInt(ctx, 4f), UiStyle.dpInt(ctx, 6f));
            scopePickerContentBox.addView(emptyAll, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        } else {
            for (RegionHelper.RegionInfo r : snap.topRegions) {
                addRegionOptionCard(ctx, scopePickerContentBox, r, false);
            }
        }
    }

    private void addRegularPresetCards(Context ctx, ScopePickerSnapshot snap) {
        String allStats = formatScopeStatsText(snap.hasMaps, snap.allCount, snap.totalAllBytes);
        addScopeSwitchCard(
                ctx,
                "全进程（默认·普通单机）",
                "覆盖全部可写内存，普通单机游戏防漏扫首选",
                allStats,
                !snap.hasMaps || snap.allCount > 0,
                activeScopeMode == Native.SCOPE_ALL,
                false,
                v -> applyScanScope(
                        Native.SCOPE_ALL, 0L, 0L,
                        "全进程",
                        "全进程（默认·普通单机）",
                        "扫描范围已切换：全进程（默认）",
                        true
                )
        );

        String anonStats = formatScopeStatsText(snap.hasMaps, snap.anonCount, snap.totalAnonBytes);
        addScopeSwitchCard(
                ctx,
                "游戏/原生堆（去杂项）",
                "排除系统库、WebView 与 Dalvik，扫得更快更干净",
                anonStats,
                !snap.hasMaps || snap.anonCount > 0,
                activeScopeMode == Native.SCOPE_ANON_HEAP,
                true,
                v -> applyScanScope(
                        Native.SCOPE_ANON_HEAP, 0L, 0L,
                        "游戏/原生堆",
                        "游戏/原生堆（去杂项）",
                        "扫描范围已切换：游戏/原生堆（去杂项）",
                        true
                )
        );
    }

    private void addEmuPresetCards(Context ctx, ScopePickerSnapshot snap) {
        String smallStats = formatScopeStatsText(snap.hasMaps, snap.emuSmallCount, snap.totalEmuSmallBytes);
        addScopeSwitchCard(
                ctx,
                "掌机/复古 (GBA·SFC·MD)",
                "仅扫 32KB~512KB 匿名与共享内存块",
                smallStats,
                !snap.hasMaps || snap.emuSmallCount > 0,
                activeScopeMode == Native.SCOPE_EMU_SMALL,
                true,
                v -> applyScanScope(
                        Native.SCOPE_EMU_SMALL, 0L, 0L,
                        "掌机/复古",
                        "掌机/复古 (GBA·SFC·MD)",
                        "扫描范围已切换：掌机/复古 (GBA·SFC·MD)",
                        true
                )
        );

        String medStats = formatScopeStatsText(snap.hasMaps, snap.emuMedCount, snap.totalEmuMedBytes);
        addScopeSwitchCard(
                ctx,
                "中型主机 (PS1·NDS·N64)",
                "仅扫 1MB~8MB 匿名与共享内存块",
                medStats,
                !snap.hasMaps || snap.emuMedCount > 0,
                activeScopeMode == Native.SCOPE_EMU_MED,
                true,
                v -> applyScanScope(
                        Native.SCOPE_EMU_MED, 0L, 0L,
                        "中型主机",
                        "中型主机 (PS1·NDS·N64)",
                        "扫描范围已切换：中型主机 (PS1·NDS·N64)",
                        true
                )
        );

        String largeStats = formatScopeStatsText(snap.hasMaps, snap.emuLargeCount, snap.totalEmuLargeBytes);
        addScopeSwitchCard(
                ctx,
                "大型主机 (PSP·PS2·GC·3DS)",
                "仅扫 16MB~64MB 匿名与共享内存块",
                largeStats,
                !snap.hasMaps || snap.emuLargeCount > 0,
                activeScopeMode == Native.SCOPE_EMU_LARGE,
                true,
                v -> applyScanScope(
                        Native.SCOPE_EMU_LARGE, 0L, 0L,
                        "大型主机",
                        "大型主机 (PSP·PS2·GC·3DS)",
                        "扫描范围已切换：大型主机 (PSP·PS2·GC·3DS)",
                        true
                )
        );
    }

    private static boolean matchesEmuFilter(RegionHelper.RegionInfo r, int filterIdx) {
        if (r == null) {
            return false;
        }
        if (filterIdx <= 0 || filterIdx >= EMU_FILTER_KEYWORDS.length) {
            return true;
        }
        String[] keywords = EMU_FILTER_KEYWORDS[filterIdx];
        if (keywords == null || keywords.length == 0) {
            return true;
        }
        if (r.emuHint == null || r.emuHint.isEmpty()) {
            return false;
        }
        String upper = r.emuHint.toUpperCase(Locale.US);
        for (String kw : keywords) {
            if (upper.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    private static List<RegionHelper.RegionInfo> filterEmuRegions(List<RegionHelper.RegionInfo> emuRegions, int filterIdx) {
        if (emuRegions == null || emuRegions.isEmpty()) {
            return Collections.emptyList();
        }
        if (filterIdx <= 0 || filterIdx >= EMU_FILTER_KEYWORDS.length) {
            return emuRegions;
        }
        List<RegionHelper.RegionInfo> filtered = new ArrayList<>();
        for (RegionHelper.RegionInfo r : emuRegions) {
            if (matchesEmuFilter(r, filterIdx)) {
                filtered.add(r);
            }
        }
        return filtered;
    }

    private void refreshScopePickerEmuSection(Context ctx, ScopePickerSnapshot snap) {
        if (scopePickerEmuHeaderTv == null || scopePickerEmuFilterRow == null || scopePickerEmuListBox == null) {
            return;
        }
        if (scopePickerEmuFilterIdx < 0 || scopePickerEmuFilterIdx >= EMU_FILTER_LABELS.length) {
            scopePickerEmuFilterIdx = 0;
        }

        List<RegionHelper.RegionInfo> filtered = filterEmuRegions(snap.emuRegions, scopePickerEmuFilterIdx);
        int totalEmu = snap.emuRegions.size();
        if (scopePickerEmuFilterIdx == 0) {
            scopePickerEmuHeaderTv.setText("模拟器 RAM 推荐区 (共 " + totalEmu + " 块)");
        } else {
            scopePickerEmuHeaderTv.setText(
                    "模拟器 RAM 推荐区（" + EMU_FILTER_LABELS[scopePickerEmuFilterIdx]
                            + "：" + filtered.size() + " / " + totalEmu + " 块）"
            );
        }

        // Rebuild horizontal filter capsules
        scopePickerEmuFilterRow.removeAllViews();
        int chipGap = UiStyle.dpInt(ctx, 5f);
        int chipPadH = UiStyle.dpInt(ctx, 9f);
        int chipPadV = UiStyle.dpInt(ctx, 4f);
        int chipMinH = UiStyle.dpInt(ctx, landscapeMode ? 28f : 32f);
        for (int i = 0; i < EMU_FILTER_LABELS.length; i++) {
            final int idx = i;
            int hitCount = (i == 0) ? totalEmu : filterEmuRegions(snap.emuRegions, i).size();
            boolean selected = (i == scopePickerEmuFilterIdx);
            boolean hasHits = (hitCount > 0);

            String label = EMU_FILTER_LABELS[i] + (hasHits ? (" (" + hitCount + ")") : "");
            TextView chip = new TextView(ctx);
            chip.setText(label);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            chip.setGravity(Gravity.CENTER);
            chip.setSingleLine(true);
            chip.setClickable(true);
            chip.setFocusable(false);
            chip.setMinHeight(chipMinH);
            chip.setPadding(chipPadH, chipPadV, chipPadH, chipPadV);
            chip.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
            chip.setTextColor(selected
                    ? UiStyle.SCOPE_EMERALD
                    : (hasHits ? UiStyle.TEXT_PRIMARY : UiStyle.TEXT_MUTED));
            chip.setBackground(UiStyle.selectableRounded(
                    ctx,
                    selected ? UiStyle.SCOPE_BG : UiStyle.BG_SURFACE,
                    selected ? UiStyle.SCOPE_PRESSED : UiStyle.BG_SURFACE_PRESSED,
                    selected ? UiStyle.SCOPE_EMERALD : (hasHits ? UiStyle.ACCENT : UiStyle.BORDER_SUBTLE),
                    selected ? 1.1f : 0.85f,
                    14f
            ));
            chip.setOnClickListener(v -> {
                if (scopePickerEmuFilterIdx != idx) {
                    scopePickerEmuFilterIdx = idx;
                    refreshScopePickerEmuSection(ctx, snap);
                }
            });
            LayoutParams cLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            if (i > 0) {
                cLp.leftMargin = chipGap;
            }
            scopePickerEmuFilterRow.addView(chip, cLp);
        }

        // Rebuild filtered emulator region cards
        scopePickerEmuListBox.removeAllViews();
        if (snap.emuRegions.isEmpty()) {
            TextView emptyEmu = new TextView(ctx);
            emptyEmu.setText("未检测到典型模拟器 RAM 特征块（GBA 32~288KB / SFC·MD 64~128KB / PS1 2MB / NDS·N64 4~8MB / PSP·PS2·GC·Wii·3DS 16~128MB），可从下方手动选区");
            emptyEmu.setTextColor(UiStyle.TEXT_MUTED);
            emptyEmu.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            emptyEmu.setPadding(UiStyle.dpInt(ctx, 4f), UiStyle.dpInt(ctx, 2f),
                    UiStyle.dpInt(ctx, 4f), UiStyle.dpInt(ctx, 6f));
            scopePickerEmuListBox.addView(emptyEmu, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        } else if (filtered.isEmpty()) {
            TextView emptyFiltered = new TextView(ctx);
            emptyFiltered.setText("「" + EMU_FILTER_LABELS[scopePickerEmuFilterIdx]
                    + "」当前无匹配内存块（其余机种共 " + totalEmu + " 块，点「全部」查看）");
            emptyFiltered.setTextColor(UiStyle.TEXT_MUTED);
            emptyFiltered.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            emptyFiltered.setPadding(UiStyle.dpInt(ctx, 4f), UiStyle.dpInt(ctx, 4f),
                    UiStyle.dpInt(ctx, 4f), UiStyle.dpInt(ctx, 6f));
            scopePickerEmuListBox.addView(emptyFiltered, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        } else {
            for (RegionHelper.RegionInfo r : filtered) {
                addRegionOptionCard(ctx, scopePickerEmuListBox, r, true);
            }
        }
    }

    private TextView addScopeSectionHeader(Context ctx, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(UiStyle.ACCENT);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        lp.topMargin = UiStyle.dpInt(ctx, 6f);
        lp.bottomMargin = UiStyle.dpInt(ctx, 4f);
        scopePickerContentBox.addView(tv, lp);
        return tv;
    }

    private void addScopeSwitchCard(
            Context ctx,
            String title,
            String description,
            String statsText,
            boolean hasHits,
            boolean selected,
            boolean recommended,
            OnClickListener onClick
    ) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(VERTICAL);
        row.setClickable(true);
        row.setFocusable(false);
        row.setMinimumHeight(UiStyle.dpInt(ctx, landscapeMode ? 42f : 48f));
        int pH = UiStyle.dpInt(ctx, 9f);
        int pV = UiStyle.dpInt(ctx, 6f);
        row.setPadding(pH, pV, pH, pV);
        row.setBackground(UiStyle.selectableRounded(
                ctx,
                selected ? UiStyle.SCOPE_BG : UiStyle.BG_SURFACE,
                selected ? UiStyle.SCOPE_PRESSED : UiStyle.BG_SURFACE_PRESSED,
                selected ? UiStyle.SCOPE_EMERALD : (recommended ? UiStyle.ACCENT : UiStyle.BORDER_SUBTLE),
                selected ? 1.2f : 0.9f,
                6f
        ));
        row.setOnClickListener(onClick);

        LinearLayout topLine = new LinearLayout(ctx);
        topLine.setOrientation(HORIZONTAL);
        topLine.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(topLine, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        TextView tTv = new TextView(ctx);
        tTv.setText((selected ? "✓ " : "") + title);
        tTv.setTextColor(selected ? UiStyle.SCOPE_EMERALD : UiStyle.TEXT_PRIMARY);
        tTv.setTypeface(null, Typeface.BOLD);
        tTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tTv.setSingleLine(true);
        tTv.setEllipsize(TextUtils.TruncateAt.END);
        topLine.addView(tTv, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        if (statsText != null && !statsText.isEmpty()) {
            TextView stTv = new TextView(ctx);
            stTv.setText(statsText);
            stTv.setTextColor(selected
                    ? UiStyle.SCOPE_EMERALD
                    : (hasHits ? UiStyle.ACCENT : UiStyle.TEXT_MUTED));
            stTv.setTypeface(Typeface.MONOSPACE);
            stTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
            stTv.setSingleLine(true);
            LayoutParams stLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            stLp.leftMargin = UiStyle.dpInt(ctx, 6f);
            topLine.addView(stTv, stLp);
        }

        TextView dTv = new TextView(ctx);
        dTv.setText(description);
        dTv.setTextColor(UiStyle.TEXT_SECONDARY);
        dTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        dTv.setSingleLine(true);
        dTv.setEllipsize(TextUtils.TruncateAt.END);
        LayoutParams dLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        dLp.topMargin = UiStyle.dpInt(ctx, 2f);
        row.addView(dTv, dLp);

        LayoutParams rLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        rLp.bottomMargin = UiStyle.dpInt(ctx, 5f);
        scopePickerContentBox.addView(row, rLp);
    }

    private void addScopeOptionCard(
            Context ctx,
            LinearLayout container,
            String title,
            String subtitle,
            boolean selected,
            boolean recommended,
            OnClickListener onClick
    ) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(VERTICAL);
        row.setClickable(true);
        row.setFocusable(false);
        row.setMinimumHeight(UiStyle.dpInt(ctx, landscapeMode ? 40f : 46f));
        int pH = UiStyle.dpInt(ctx, 9f);
        int pV = UiStyle.dpInt(ctx, 6f);
        row.setPadding(pH, pV, pH, pV);
        row.setBackground(UiStyle.selectableRounded(
                ctx,
                selected ? UiStyle.SCOPE_BG : UiStyle.BG_SURFACE,
                selected ? UiStyle.SCOPE_PRESSED : UiStyle.BG_SURFACE_PRESSED,
                selected ? UiStyle.SCOPE_EMERALD : (recommended ? UiStyle.ACCENT : UiStyle.BORDER_SUBTLE),
                selected ? 1.2f : 0.9f,
                6f
        ));
        row.setOnClickListener(onClick);

        TextView tTv = new TextView(ctx);
        tTv.setText((selected ? "✓ " : "") + title);
        tTv.setTextColor(selected ? UiStyle.SCOPE_EMERALD : UiStyle.TEXT_PRIMARY);
        tTv.setTypeface(null, Typeface.BOLD);
        tTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tTv.setSingleLine(true);
        tTv.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(tTv, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        TextView sTv = new TextView(ctx);
        sTv.setText(subtitle);
        sTv.setTextColor(UiStyle.TEXT_SECONDARY);
        sTv.setTypeface(Typeface.MONOSPACE);
        sTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        sTv.setSingleLine(true);
        sTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        LayoutParams sLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        sLp.topMargin = UiStyle.dpInt(ctx, 2f);
        row.addView(sTv, sLp);

        LayoutParams rLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        rLp.bottomMargin = UiStyle.dpInt(ctx, 5f);
        container.addView(row, rLp);
    }

    private void addRegionOptionCard(Context ctx, LinearLayout container, final RegionHelper.RegionInfo r, boolean emphasizeEmu) {
        if (r == null) {
            return;
        }
        boolean selected = (activeScopeMode == Native.SCOPE_RANGE
                && activeScopeStart == r.start
                && activeScopeEnd == r.end);
        String sizeStr = RegionHelper.formatSize(r.size);
        boolean hasHint = (r.emuHint != null && !r.emuHint.isEmpty());
        String displayName = (r.name != null && !r.name.isEmpty()) ? r.name : "[匿名]";
        String headline = hasHint
                ? (r.emuHint + " · " + formatCompactAddr(r.start))
                : (sizeStr + " · " + displayName);
        String sub = formatAddr(r.start) + " ~ " + formatAddr(r.end)
                + "  (" + sizeStr + ", " + r.perms + ")"
                + (hasHint && r.name != null && !r.name.isEmpty() ? ("  " + r.name) : "");

        final String shortLabel = hasHint ? r.emuHint : ("锁区 " + sizeStr);
        final String detailLabel = shortLabel + " (" + formatCompactAddr(r.start) + ", " + sizeStr + ")";
        final String toastMsg = "已锁定扫描区: " + shortLabel
                + " · " + formatAddr(r.start) + " ~ " + formatAddr(r.end)
                + " (" + sizeStr + ")";

        addScopeOptionCard(
                ctx,
                container,
                headline,
                sub,
                selected,
                emphasizeEmu,
                v -> applyScanScope(Native.SCOPE_RANGE, r.start, r.end, shortLabel, detailLabel, toastMsg, true)
        );
    }

    private void applyScanScope(
            final int scopeMode,
            final long start,
            final long end,
            final String shortLabel,
            final String detailLabel,
            final String toastMsg,
            final boolean closeAfter
    ) {
        boolean submitted = executeSafe(ioExecutor, () -> {
            int rc = 1;
            String err = null;
            try {
                rc = Native.setScanScope(scopeMode, start, end);
            } catch (UnsatisfiedLinkError ule) {
                err = "Native 库缺少 setScanScope 接口";
            } catch (Throwable t) {
                err = "设置扫描范围异常: " + t.getMessage();
            }
            final int finalRc = rc;
            final String finalErr = err;
            mainHandler.post(() -> {
                if (finalErr != null) {
                    showFeedback(finalErr);
                    return;
                }
                if (finalRc != 1) {
                    showFeedback("设置扫描范围失败（参数无效）");
                    return;
                }
                activeScopeMode = scopeMode;
                activeScopeStart = (scopeMode == Native.SCOPE_RANGE) ? start : 0L;
                activeScopeEnd = (scopeMode == Native.SCOPE_RANGE) ? end : 0L;
                activeScopeShortLabel = shortLabel;
                activeScopeDetailLabel = detailLabel;
                lastScanErrorHint = "";
                if (scopePickerSummaryTv != null) {
                    scopePickerSummaryTv.setText("当前范围: " + activeScopeDetailLabel);
                }
                if (closeAfter) {
                    closeScopePicker();
                }
                syncSearchControlsState();
                refreshSettingsViews();
                Log.i(Boot.TAG, "[ui] scan_scope mode=" + scopeMode
                        + " start=" + formatAddr(activeScopeStart)
                        + " end=" + formatAddr(activeScopeEnd)
                        + " label=" + shortLabel);
                if (toastMsg != null && !toastMsg.isEmpty()) {
                    showFeedback(toastMsg);
                }
            });
        });
        if (!submitted) {
            showFeedback("范围设置任务提交失败");
        }
    }

    private void syncLoadedScopeToNativeAsync() {
        final int mode = activeScopeMode;
        final long start = activeScopeStart;
        final long end = activeScopeEnd;
        final boolean be = bigEndianMode;
        executeSafe(ioExecutor, () -> {
            try {
                Native.setScanScope(mode, start, end);
            } catch (UnsatisfiedLinkError ignored) {
            } catch (Throwable t) {
                Log.w(Boot.TAG, "[ui] syncLoadedScopeToNative error: " + t.getMessage());
            }
            try {
                Native.setBigEndian(be);
            } catch (UnsatisfiedLinkError ignored) {
            } catch (Throwable t) {
                Log.w(Boot.TAG, "[ui] syncBigEndianToNative error: " + t.getMessage());
            }
        });
    }

    private void lockRegionForAddr(final long addr) {
        if (scanning) {
            showFeedback("当前正在扫描，请稍后再锁区");
            return;
        }
        boolean submitted = executeSafe(ioExecutor, () -> {
            String line = "";
            String err = null;
            try {
                line = Native.regionForAddr(addr);
            } catch (UnsatisfiedLinkError ule) {
                err = "Native 库缺少 regionForAddr 接口";
            } catch (Throwable t) {
                err = "查询地址所属区间异常: " + t.getMessage();
            }
            final String finalErr = err;
            final RegionHelper.RegionInfo info = (finalErr == null && line != null && !line.isEmpty())
                    ? RegionHelper.parseLine(line) : null;
            if (finalErr == null && info != null && ValueFormat.compareUnsignedLong(info.start, info.end) < 0) {
                int rc = 0;
                try {
                    rc = Native.setScanScope(Native.SCOPE_RANGE, info.start, info.end);
                } catch (Throwable t) {
                    err = "锁定扫描区失败: " + t.getMessage();
                }
                final int finalRc = rc;
                final String setErr = err;
                mainHandler.post(() -> {
                    if (setErr != null) {
                        showFeedback(setErr);
                        return;
                    }
                    if (finalRc != 1) {
                        showFeedback("锁定扫描区失败（区间参数无效）");
                        return;
                    }
                    String sizeStr = RegionHelper.formatSize(info.size);
                    boolean hasHint = (info.emuHint != null && !info.emuHint.isEmpty());
                    String shortLabel = hasHint ? info.emuHint : ("锁区 " + sizeStr);
                    activeScopeMode = Native.SCOPE_RANGE;
                    activeScopeStart = info.start;
                    activeScopeEnd = info.end;
                    activeScopeShortLabel = shortLabel;
                    activeScopeDetailLabel = shortLabel + " (" + formatCompactAddr(info.start) + ", " + sizeStr + ")";
                    lastScanErrorHint = "";
                    syncSearchControlsState();
                    refreshSettingsViews();
                    Log.i(Boot.TAG, "[ui] lock_region addr=" + formatAddr(addr)
                            + " range=" + formatAddr(info.start) + "-" + formatAddr(info.end)
                            + " size=" + sizeStr);
                    showFeedback("已锁定区间 " + formatAddr(info.start) + " ~ " + formatAddr(info.end)
                            + " (" + sizeStr + (hasHint ? (" · " + info.emuHint) : "") + ")");
                });
            } else {
                mainHandler.post(() -> {
                    if (finalErr != null) {
                        showFeedback(finalErr);
                    } else {
                        showFeedback("未找到 " + formatAddr(addr) + " 所属的可扫内存区");
                    }
                });
            }
        });
        if (!submitted) {
            showFeedback("锁区任务提交失败");
        }
    }

    private static int safeLastScanError() {
        try {
            return Native.lastScanError();
        } catch (Throwable ignored) {
            return Native.ERR_NONE;
        }
    }

    private static boolean safeScanXorActive() {
        try {
            return Native.scanXorActive();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static int safeScanXorRound() {
        try {
            return Native.scanXorRound();
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static long safeScanXorPlain() {
        try {
            return Native.scanXorPlain();
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private static String formatScanErrorMessage(int errCode, long rc) {
        switch (errCode) {
            case Native.ERR_HIT_LIMIT:
                return "候选数超出上限（当前进程内存过大）。请点击「范围」切到匿名堆或锁定模拟器 RAM 区后重试。";
            case Native.ERR_EMPTY_RANGE:
                return "当前锁定范围无可读内存，请重新选择扫描范围。";
            case Native.ERR_BUSY:
                return "已有扫描任务正在运行，请等待完成或取消后重试。";
            case Native.ERR_CANCELLED:
                return "扫描已取消。";
            case Native.ERR_INVALID:
                return "扫描参数非法（类型、模式或范围无效），请检查后重试。";
            case Native.ERR_OOM:
                return "内存不足，无法完成扫描。请点击「范围」缩小扫描区域后重试。";
            default:
                return "扫描失败 (code=" + rc + (errCode != Native.ERR_NONE ? (", err=" + errCode) : "") + ")";
        }
    }

    private static String formatShortHexKey(long key, int type) {
        long masked = key & RegionHelper.typeMask(type);
        if (type == Native.T_I8) {
            return String.format(java.util.Locale.US, "%02X", masked & 0xFFL);
        }
        return String.format(java.util.Locale.US, "%04X", masked & 0xFFFFL);
    }

    private String formatEntryRawForDisplay(AddressEntry entry, long raw, int typeCode) {
        long displayRaw = (entry != null && entry.xorActive && isIntType(typeCode))
                ? RegionHelper.xorDecodeSigned(raw, entry.xorKey, typeCode)
                : raw;
        return formatRawForDisplay(displayRaw, typeCode, effectiveHexMode(typeCode));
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
        final int selType = currentSelectedType();
        if (selType == T_BYTES) {
            triggerFirstBytesScan();
            return;
        }
        if (selType == T_GROUP) {
            triggerFirstGroupScan();
            return;
        }
        if (selType == T_STRING) {
            triggerFirstStringScan();
            return;
        }
        final int rawMode = xorSearchEnabled ? Native.M_XOR_EXACT : selectedMode;
        if (!isFirstScanMode(rawMode)) {
            showFeedback("首次扫描仅支持：精确 / 大于 / 小于 / 介于 / 未知 / 加密精确");
            return;
        }

        final int type = selType;
        if (type == Native.T_ALL && (rawMode == Native.M_XOR_EXACT || rawMode == Native.M_UNKNOWN)) {
            showFeedback("All 联合类型不支持加密XOR或未知初值");
            return;
        }
        if (rawMode == Native.M_XOR_EXACT && !isIntType(type)) {
            showFeedback("XOR 加密扫描仅支持整数类型 i8/i16/i32/i64");
            return;
        }
        if (unsignedMode && isUnsignedEligibleType(type) && !isUnsignedSafeScanMode(rawMode)) {
            showFeedback("无符号模式暂只支持精确/变化/未变/加密XOR，比较大小请关闭无符号开关");
            return;
        }
        final int align = ALIGNMENTS[alignIdx];
        final boolean effHex = effectiveHexMode(type);

        int effectiveMode = rawMode;
        boolean useLongApi = false;
        long lv1 = 0L;
        long lv2 = 0L;
        double v1 = 0.0;
        double v2 = 0.0;
        boolean usedFloatApprox = false;

        if (rawMode == Native.M_EXACT && floatApproxMode && isFloatType(type)) {
            double[] bounds = ValueFormat.floatApproxBounds(searchBuf1.toString());
            if (bounds == null) {
                showFeedback("请输入有效十进制浮点数（如 12.3）");
                return;
            }
            effectiveMode = Native.M_BETWEEN;
            v1 = bounds[0];
            v2 = bounds[1];
            usedFloatApprox = true;
        } else if (isIntType(type)) {
            Long parsedL1 = modeNeedsValue1(rawMode) ? parseIntForMode(searchBuf1.toString(), type, effHex) : Long.valueOf(0L);
            Long parsedL2 = modeNeedsValue2(rawMode) ? parseIntForMode(searchBuf2.toString(), type, effHex) : Long.valueOf(0L);
            if (parsedL1 != null && parsedL2 != null) {
                useLongApi = true;
                lv1 = parsedL1;
                lv2 = parsedL2;
                if (modeNeedsValue2(rawMode) && lv1 > lv2) {
                    long tmp = lv1;
                    lv1 = lv2;
                    lv2 = tmp;
                }
            } else {
                if (unsignedMode && isUnsignedEligibleType(type)) {
                    showFeedback("数值格式错误或超出无符号 " + safeTypeName(type) + " 范围");
                    return;
                }
                if (rawMode == Native.M_XOR_EXACT) {
                    parseValueWithFeedback(searchBuf1.toString(), type, effHex);
                    return;
                }
            }
        }

        if (!useLongApi && !usedFloatApprox) {
            int parseType = (type == Native.T_ALL) ? Native.T_F64 : type;
            if (modeNeedsValue1(rawMode)) {
                Double parsed1 = parseValueWithFeedback(searchBuf1.toString(), parseType, effHex);
                if (parsed1 == null) {
                    return;
                }
                v1 = parsed1;
            }
            if (modeNeedsValue2(rawMode)) {
                Double parsed2 = parseValueWithFeedback(searchBuf2.toString(), parseType, effHex);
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

        final int mode = effectiveMode;
        if (callbacks != null) {
            callbacks.onFirstScan(modeLabel(mode), searchBuf1.toString(), effHex, safeTypeName(type), align);
        }

        final UndoMeta preScanMeta = captureCurrentUndoMeta();
        final long prevHitsBeforeScan = totalHitCount;
        final boolean fUseLong = useLongApi;
        final long flv1 = lv1;
        final long flv2 = lv2;
        final double fv1 = v1;
        final double fv2 = v2;
        final int oldScanType = activeScanType;
        final boolean oldScanIsBytes = activeScanIsBytes;
        final int oldBytesLen = activeBytesPatternLen;
        final int gen = ++scanGeneration;
        scanning = true;
        lastScanErrorHint = "";
        inferredStep = 0;
        pageCache.evictAll();
        loadingPages.clear();
        resultAdapter.notifyDataSetChanged();
        setStatusText(usedFloatApprox
                ? ("近似首扫 [" + fv1 + ", " + fv2 + "]...")
                : ("首次扫描中 (" + safeTypeName(type) + " / " + modeLabel(mode) + ")..."));
        syncSearchControlsState();
        startScanProgressPolling();

        boolean submitted = executeSafe(scanExecutor, () -> {
            long rc = -1L;
            long count = 0L;
            ResultPage page0 = null;
            int step = 0;
            boolean xorAct = false;
            int xorRnd = 0;
            long xorPln = 0L;
            int depthAfter = 0;
            String err = null;
            try {
                rc = fUseLong
                        ? nativeScanFirstInt(type, align, mode, flv1, flv2)
                        : Native.scanFirst(type, align, mode, fv1, fv2);
                count = Native.resultCount();
                xorAct = safeScanXorActive();
                xorRnd = safeScanXorRound();
                xorPln = safeScanXorPlain();
                depthAfter = safeScanUndoDepth();
                if (rc < 0L) {
                    int errCode = safeLastScanError();
                    err = formatScanErrorMessage(errCode, rc);
                    if (count > 0L) {
                        page0 = fetchPageSync(0, oldScanType, oldScanIsBytes, oldBytesLen, xorAct, xorRnd);
                        step = inferStepFromPage(count, page0);
                    }
                } else if (count > 0L) {
                    page0 = fetchPageSync(0, type, false, 0, xorAct, xorRnd);
                    step = inferStepFromPage(count, page0);
                }
            } catch (UnsatisfiedLinkError ule) {
                err = "Native 库未加载: " + ule.getMessage();
            } catch (Throwable t) {
                err = "首次扫描异常: " + t.getMessage();
            } finally {
                final long finalRc = rc;
                final long finalCount = Math.max(0L, count);
                final ResultPage finalPage0 = page0;
                final int finalStep = step;
                final boolean finalXorAct = xorAct;
                final int finalXorRnd = xorRnd;
                final long finalXorPln = xorPln;
                final int finalDepth = depthAfter;
                final String finalErr = err;
                mainHandler.post(() -> {
                    if (gen != scanGeneration) {
                        return;
                    }
                    boolean wasCanceled = scanCancelRequested;
                    scanning = false;
                    stopScanProgressPolling();
                    scanCancelRequested = false;
                    undoDepth = finalDepth;

                    if (wasCanceled) {
                        trimUndoMetaToDepth(undoDepth);
                        hasActiveScan = finalCount > 0L;
                        if (finalCount > 0L) {
                            if (finalRc >= 0L) {
                                activeScanType = type;
                                activeScanIsBytes = false;
                                activeBytesPatternLen = 0;
                                scanRoundCount = 0;
                            }
                            activeScanXor = finalXorAct;
                            activeScanXorRound = finalXorRnd;
                            activeScanXorPlain = finalXorPln;
                        } else {
                            activeScanXor = false;
                            activeScanXorRound = 0;
                            activeScanXorPlain = 0L;
                            scanRoundCount = 0;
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
                        trimUndoMetaToDepth(undoDepth);
                        hasActiveScan = finalCount > 0L;
                        totalHitCount = finalCount;
                        inferredStep = finalStep;
                        if (finalCount > 0L) {
                            activeScanXor = finalXorAct;
                            activeScanXorRound = finalXorRnd;
                            activeScanXorPlain = finalXorPln;
                            pageCache.evictAll();
                            loadingPages.clear();
                            if (finalPage0 != null) {
                                pageCache.put(0, finalPage0);
                            }
                        } else {
                            activeScanXor = false;
                            activeScanXorRound = 0;
                            activeScanXorPlain = 0L;
                        }
                        lastScanErrorHint = finalErr;
                        showFeedback(finalErr);
                    } else {
                        commitUndoMetaOnScanSuccess(preScanMeta, prevHitsBeforeScan, undoDepth);
                        hasActiveScan = true;
                        activeScanType = type;
                        activeScanIsBytes = false;
                        activeBytesPatternLen = 0;
                        scanRoundCount = 0;
                        activeScanXor = finalXorAct;
                        activeScanXorRound = finalXorRnd;
                        activeScanXorPlain = finalXorPln;
                        lastScanErrorHint = "";
                        totalHitCount = finalCount;
                        inferredStep = finalStep;
                        pageCache.evictAll();
                        loadingPages.clear();
                        if (finalPage0 != null) {
                            pageCache.put(0, finalPage0);
                        }
                        String stepMsg = finalStep > 0 ? (" · 疑似 " + finalStep + "B 结构") : "";
                        if (finalXorAct && finalXorRnd == 0) {
                            setStatusText("已建立 XOR 基线 · 命中 " + totalHitCount + " · 请在游戏中改变数值后点「再次扫描」");
                        } else {
                            setStatusText("首次扫描完成 · 命中 " + totalHitCount + stepMsg);
                        }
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
        executeBytesPatternScan(parsed, "Bytes", parsed.format());
    }

    private void triggerFirstGroupScan() {
        if (scanning) {
            return;
        }
        String expr = groupSearchExpr != null ? groupSearchExpr.trim() : "";
        if (expr.isEmpty()) {
            openTextSearchOverlay(false);
            showFeedback("请输入组合搜索表达式（如 u16:14 u16:7）");
            return;
        }
        BytesPattern parsed;
        try {
            parsed = GroupPattern.parseGroup(expr, bigEndianMode);
        } catch (Throwable t) {
            showFeedback("组合表达式解析异常: " + t.getMessage());
            return;
        }
        if (parsed == null || !parsed.hasFixedByte()) {
            showFeedback("组合表达式非法或全为通配，请检查（如 u16:14 ??2 u16:7）");
            return;
        }
        executeBytesPatternScan(parsed, "Group", expr);
    }

    private void triggerFirstStringScan() {
        if (scanning) {
            return;
        }
        String text = stringSearchText != null ? stringSearchText : "";
        if (text.isEmpty()) {
            openTextSearchOverlay(true);
            showFeedback("请输入要搜索的文本");
            return;
        }
        BytesPattern parsed;
        try {
            parsed = GroupPattern.fromString(text, stringSearchCharset);
        } catch (Throwable t) {
            showFeedback("字符串编码异常: " + t.getMessage());
            return;
        }
        if (parsed == null || parsed.pat.length == 0) {
            showFeedback("字符串为空或超出最大搜索字节上限 (" + BytesPattern.MAX_BYTES + "B)");
            return;
        }
        executeBytesPatternScan(parsed, "Str/" + charsetLabel(stringSearchCharset), text);
    }

    private void executeBytesPatternScan(final BytesPattern bp, final String kindLabel, final String desc) {
        cancelResultEdit(false);
        keypadVisible = false;
        updateKeypadVisibility();

        final String prettyPat = bp.format();
        if (callbacks != null) {
            callbacks.onFirstScan(kindLabel, prettyPat, true, kindLabel, 1);
        }

        final UndoMeta preScanMeta = captureCurrentUndoMeta();
        final long prevHitsBeforeScan = totalHitCount;
        final int oldScanType = activeScanType;
        final boolean oldScanIsBytes = activeScanIsBytes;
        final int oldBytesLen = activeBytesPatternLen;
        final int gen = ++scanGeneration;
        scanning = true;
        lastScanErrorHint = "";
        inferredStep = 0;
        pageCache.evictAll();
        loadingPages.clear();
        resultAdapter.notifyDataSetChanged();
        setStatusText(kindLabel + " 扫描中 (" + desc + ")...");
        syncSearchControlsState();
        startScanProgressPolling();

        boolean submitted = executeSafe(scanExecutor, () -> {
            long rc = -1L;
            long count = 0L;
            ResultPage page0 = null;
            int step = 0;
            boolean xorAct = false;
            int xorRnd = 0;
            long xorPln = 0L;
            int depthAfter = 0;
            String err = null;
            try {
                rc = Native.scanFirstBytes(bp.pat, bp.mask);
                count = Native.resultCount();
                xorAct = safeScanXorActive();
                xorRnd = safeScanXorRound();
                xorPln = safeScanXorPlain();
                depthAfter = safeScanUndoDepth();
                if (rc < 0L) {
                    int errCode = safeLastScanError();
                    err = formatScanErrorMessage(errCode, rc);
                    if (count > 0L) {
                        page0 = fetchPageSync(0, oldScanType, oldScanIsBytes, oldBytesLen, xorAct, xorRnd);
                        step = inferStepFromPage(count, page0);
                    }
                } else if (count > 0L) {
                    page0 = fetchPageSync(0, Native.T_I32, true, bp.pat.length, false, 0);
                    step = inferStepFromPage(count, page0);
                }
            } catch (UnsatisfiedLinkError ule) {
                err = "Native 库缺少 scanFirstBytes 接口";
            } catch (Throwable t) {
                err = kindLabel + " 扫描异常: " + t.getMessage();
            } finally {
                final long finalRc = rc;
                final long finalCount = Math.max(0L, count);
                final ResultPage finalPage0 = page0;
                final int finalStep = step;
                final boolean finalXorAct = xorAct;
                final int finalXorRnd = xorRnd;
                final long finalXorPln = xorPln;
                final int finalDepth = depthAfter;
                final String finalErr = err;
                mainHandler.post(() -> {
                    if (gen != scanGeneration) {
                        return;
                    }
                    boolean wasCanceled = scanCancelRequested;
                    scanning = false;
                    stopScanProgressPolling();
                    scanCancelRequested = false;
                    undoDepth = finalDepth;

                    if (wasCanceled) {
                        trimUndoMetaToDepth(undoDepth);
                        hasActiveScan = finalCount > 0L;
                        if (finalCount > 0L) {
                            if (finalRc >= 0L) {
                                activeScanIsBytes = true;
                                activeBytesPatternLen = bp.pat.length;
                                activeScanBytesLabel = kindLabel;
                                scanRoundCount = 0;
                            }
                            activeScanXor = finalXorAct;
                            activeScanXorRound = finalXorRnd;
                            activeScanXorPlain = finalXorPln;
                        } else {
                            activeScanXor = false;
                            activeScanXorRound = 0;
                            activeScanXorPlain = 0L;
                            scanRoundCount = 0;
                        }
                        totalHitCount = finalCount;
                        inferredStep = finalStep;
                        pageCache.evictAll();
                        loadingPages.clear();
                        if (finalPage0 != null) {
                            pageCache.put(0, finalPage0);
                        }
                        showFeedback("已取消 " + kindLabel + " 扫描 · 当前命中 " + totalHitCount);
                    } else if (finalErr != null) {
                        trimUndoMetaToDepth(undoDepth);
                        hasActiveScan = finalCount > 0L;
                        totalHitCount = finalCount;
                        inferredStep = finalStep;
                        if (finalCount > 0L) {
                            activeScanXor = finalXorAct;
                            activeScanXorRound = finalXorRnd;
                            activeScanXorPlain = finalXorPln;
                            pageCache.evictAll();
                            loadingPages.clear();
                            if (finalPage0 != null) {
                                pageCache.put(0, finalPage0);
                            }
                        } else {
                            activeScanXor = false;
                            activeScanXorRound = 0;
                            activeScanXorPlain = 0L;
                        }
                        lastScanErrorHint = finalErr;
                        showFeedback(finalErr);
                    } else {
                        commitUndoMetaOnScanSuccess(preScanMeta, prevHitsBeforeScan, undoDepth);
                        hasActiveScan = true;
                        activeScanIsBytes = true;
                        activeBytesPatternLen = bp.pat.length;
                        activeScanBytesLabel = kindLabel;
                        scanRoundCount = 0;
                        activeScanXor = false;
                        activeScanXorRound = 0;
                        activeScanXorPlain = 0L;
                        lastScanErrorHint = "";
                        totalHitCount = finalCount;
                        inferredStep = finalStep;
                        pageCache.evictAll();
                        loadingPages.clear();
                        if (finalPage0 != null) {
                            pageCache.put(0, finalPage0);
                        }
                        String stepMsg = finalStep > 0 ? (" · 疑似 " + finalStep + "B 结构") : "";
                        setStatusText(kindLabel + " 扫描完成 · 命中 " + totalHitCount + stepMsg);
                        Log.i(Boot.TAG, "[ui] pattern_scan kind=" + kindLabel + " pat=" + prettyPat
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
            showFeedback(kindLabel + " 扫描任务提交失败，请重试");
        }
    }

    private void triggerNextScan() {
        if (scanning) {
            return;
        }
        if (isBytePatternSelected() || activeScanIsBytes) {
            showFeedback("字节/组合/字符串模式不支持再次扫描");
            return;
        }
        if (!hasActiveScan || totalHitCount <= 0L) {
            showFeedback("请先执行「首次扫描」获得候选集");
            return;
        }
        if (activeScanXor && !xorSearchEnabled) {
            xorSearchEnabled = true;
            selectedMode = Native.M_XOR_EXACT;
        } else if (!activeScanXor && xorSearchEnabled) {
            showFeedback("当前候选集不是 XOR 会话，请先点「首次扫描」建立 XOR 基线或关闭「加密XOR」");
            return;
        }
        final int mode = activeScanXor ? Native.M_XOR_EXACT : selectedMode;
        if (!isNextScanMode(mode)) {
            showFeedback("再次扫描仅支持：精确 / 变化 / 未变 / 变大 / 变小 / 增N / 减N / 介于 / 加密精确");
            return;
        }
        if (currentSelectedType() != activeScanType) {
            showFeedback("类型已改为 " + safeTypeName(currentSelectedType()) + "，请重新「首次扫描」");
            return;
        }
        if (unsignedMode && isUnsignedEligibleType(activeScanType) && !isUnsignedSafeScanMode(mode)) {
            showFeedback("无符号模式暂只支持精确/变化/未变/加密XOR，比较大小请关闭无符号开关");
            return;
        }

        final int type = activeScanType;
        final boolean effHex = effectiveHexMode(type);
        boolean useBetweenApi = false;
        boolean useLongApi = false;
        long lv1 = 0L;
        double v1 = 0.0;
        double v2 = 0.0;
        boolean usedFloatApprox = false;

        if (mode == Native.M_EXACT && floatApproxMode && isFloatType(type)) {
            double[] bounds = ValueFormat.floatApproxBounds(searchBuf1.toString());
            if (bounds == null) {
                showFeedback("请输入有效十进制浮点数（如 12.3）");
                return;
            }
            useBetweenApi = true;
            usedFloatApprox = true;
            v1 = bounds[0];
            v2 = bounds[1];
        } else if (mode == Native.M_BETWEEN) {
            int parseType = (type == Native.T_ALL) ? Native.T_F64 : type;
            Double p1 = parseValueWithFeedback(searchBuf1.toString(), parseType, effHex);
            if (p1 == null) return;
            Double p2 = parseValueWithFeedback(searchBuf2.toString(), parseType, effHex);
            if (p2 == null) return;
            v1 = Math.min(p1, p2);
            v2 = Math.max(p1, p2);
            useBetweenApi = true;
        } else if (isIntType(type)) {
            Long parsedL1 = modeNeedsValue1(mode) ? parseIntForMode(searchBuf1.toString(), type, effHex) : Long.valueOf(0L);
            if (parsedL1 != null) {
                useLongApi = true;
                lv1 = parsedL1;
            } else {
                if (unsignedMode && isUnsignedEligibleType(type)) {
                    showFeedback("数值格式错误或超出无符号 " + safeTypeName(type) + " 范围");
                    return;
                }
                if (mode == Native.M_XOR_EXACT) {
                    parseValueWithFeedback(searchBuf1.toString(), type, effHex);
                    return;
                }
            }
        }
        if (!useBetweenApi && !useLongApi && modeNeedsValue1(mode)) {
            int parseType = (type == Native.T_ALL) ? Native.T_F64 : type;
            Double parsed1 = parseValueWithFeedback(searchBuf1.toString(), parseType, effHex);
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

        final UndoMeta preScanMeta = captureCurrentUndoMeta();
        final long prevHitsBeforeScan = totalHitCount;
        final boolean fUseBetween = useBetweenApi;
        final boolean fUseLong = useLongApi;
        final long flv1 = lv1;
        final double fv1 = v1;
        final double fv2 = v2;
        final int gen = ++scanGeneration;
        scanning = true;
        lastScanErrorHint = "";
        inferredStep = 0;
        pageCache.evictAll();
        loadingPages.clear();
        resultAdapter.notifyDataSetChanged();
        setStatusText(usedFloatApprox
                ? ("近似再扫 [" + fv1 + ", " + fv2 + "]...")
                : ("再次扫描中 (" + modeLabel(mode) + ")..."));
        syncSearchControlsState();
        startScanProgressPolling();

        boolean submitted = executeSafe(scanExecutor, () -> {
            long rc = -1L;
            long count = 0L;
            ResultPage page0 = null;
            int step = 0;
            boolean xorAct = false;
            int xorRnd = 0;
            long xorPln = 0L;
            int depthAfter = 0;
            String err = null;
            try {
                rc = fUseBetween
                        ? Native.scanNextBetween(fv1, fv2)
                        : (fUseLong
                        ? nativeScanNextInt(mode, flv1)
                        : Native.scanNext(mode, fv1));
                count = Native.resultCount();
                xorAct = safeScanXorActive();
                xorRnd = safeScanXorRound();
                xorPln = safeScanXorPlain();
                depthAfter = safeScanUndoDepth();
                if (rc < 0L) {
                    int errCode = safeLastScanError();
                    err = formatScanErrorMessage(errCode, rc);
                }
                if (count > 0L) {
                    page0 = fetchPageSync(0, type, false, 0, xorAct, xorRnd);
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
                final boolean finalXorAct = xorAct;
                final int finalXorRnd = xorRnd;
                final long finalXorPln = xorPln;
                final int finalDepth = depthAfter;
                final String finalErr = err;
                mainHandler.post(() -> {
                    if (gen != scanGeneration) {
                        return;
                    }
                    boolean wasCanceled = scanCancelRequested;
                    scanning = false;
                    stopScanProgressPolling();
                    scanCancelRequested = false;
                    undoDepth = finalDepth;

                    if (wasCanceled) {
                        trimUndoMetaToDepth(undoDepth);
                        totalHitCount = finalCount;
                        hasActiveScan = finalCount > 0L;
                        activeScanXor = finalCount > 0L && finalXorAct;
                        activeScanXorRound = finalCount > 0L ? finalXorRnd : 0;
                        activeScanXorPlain = finalCount > 0L ? finalXorPln : 0L;
                        inferredStep = finalStep;
                        pageCache.evictAll();
                        loadingPages.clear();
                        if (finalPage0 != null) {
                            pageCache.put(0, finalPage0);
                        }
                        showFeedback("已取消再次扫描 · 当前命中 " + totalHitCount);
                    } else if (finalErr != null) {
                        trimUndoMetaToDepth(undoDepth);
                        totalHitCount = finalCount;
                        hasActiveScan = finalCount > 0L;
                        inferredStep = finalStep;
                        if (finalCount > 0L) {
                            activeScanXor = finalXorAct;
                            activeScanXorRound = finalXorRnd;
                            activeScanXorPlain = finalXorPln;
                            pageCache.evictAll();
                            loadingPages.clear();
                            if (finalPage0 != null) {
                                pageCache.put(0, finalPage0);
                            }
                        } else {
                            activeScanXor = false;
                            activeScanXorRound = 0;
                            activeScanXorPlain = 0L;
                        }
                        lastScanErrorHint = finalErr;
                        showFeedback(finalErr);
                    } else {
                        commitUndoMetaOnScanSuccess(preScanMeta, prevHitsBeforeScan, undoDepth);
                        hasActiveScan = true;
                        scanRoundCount++;
                        activeScanXor = finalXorAct;
                        activeScanXorRound = finalXorRnd;
                        activeScanXorPlain = finalXorPln;
                        lastScanErrorHint = "";
                        totalHitCount = finalCount;
                        inferredStep = finalStep;
                        pageCache.evictAll();
                        loadingPages.clear();
                        if (finalPage0 != null) {
                            pageCache.put(0, finalPage0);
                        }
                        String stepMsg = finalStep > 0 ? (" · 疑似 " + finalStep + "B 结构") : "";
                        if (finalXorAct && finalXorRnd >= 1) {
                            setStatusText("XOR 再次扫描完成（第 " + finalXorRnd + " 轮）· 命中 " + totalHitCount + stepMsg);
                        } else {
                            setStatusText("再次扫描完成 · 命中 " + totalHitCount + stepMsg);
                        }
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
        final UndoMeta topMeta = !undoMetaStack.isEmpty()
                ? undoMetaStack.get(undoMetaStack.size() - 1) : null;
        final boolean restoreBytes = (topMeta != null) ? topMeta.isBytes : (hasUndoMeta ? prevScanIsBytes : activeScanIsBytes);
        final int restoreType = (topMeta != null) ? topMeta.scanType : (hasUndoMeta ? prevScanType : activeScanType);
        final int restoreBytesLen = (topMeta != null) ? topMeta.bytesLen : (hasUndoMeta ? prevBytesPatternLen : activeBytesPatternLen);
        final String restoreBytesLabel = (topMeta != null) ? topMeta.bytesLabel : (hasUndoMeta ? prevScanBytesLabel : activeScanBytesLabel);
        final int restoreRoundCount = (topMeta != null) ? topMeta.roundCount : Math.max(0, scanRoundCount - 1);
        scanning = true;
        setStatusText("正在撤销上一次扫描...");
        syncSearchControlsState();

        boolean submitted = executeSafe(scanExecutor, () -> {
            int rc = 0;
            long count = 0L;
            ResultPage page0 = null;
            int step = 0;
            boolean xorAct = (topMeta != null) ? topMeta.xorActive : prevScanXor;
            int xorRnd = (topMeta != null) ? topMeta.xorRound : prevScanXorRound;
            long xorPln = (topMeta != null) ? topMeta.xorPlain : prevScanXorPlain;
            int depthAfter = 0;
            String err = null;
            try {
                rc = Native.scanUndo();
                depthAfter = safeScanUndoDepth();
                if (rc == 1) {
                    count = Native.resultCount();
                    xorAct = safeScanXorActive();
                    xorRnd = safeScanXorRound();
                    xorPln = safeScanXorPlain();
                    if (count > 0L) {
                        page0 = fetchPageSync(0, restoreType, restoreBytes, restoreBytesLen, xorAct, xorRnd);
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
                final boolean finalXorAct = xorAct;
                final int finalXorRnd = xorRnd;
                final long finalXorPln = xorPln;
                final int finalDepth = depthAfter;
                final String finalErr = err;
                mainHandler.post(() -> {
                    if (gen != scanGeneration) {
                        return;
                    }
                    scanning = false;
                    undoDepth = finalDepth;
                    if (finalErr != null) {
                        syncSearchControlsState();
                        showFeedback(finalErr);
                        return;
                    }
                    if (finalRc == 1) {
                        if (!undoMetaStack.isEmpty()) {
                            undoMetaStack.remove(undoMetaStack.size() - 1);
                        }
                        trimUndoMetaToDepth(undoDepth);
                        activeScanIsBytes = restoreBytes;
                        activeScanType = restoreType;
                        activeBytesPatternLen = restoreBytesLen;
                        activeScanBytesLabel = restoreBytesLabel;
                        scanRoundCount = restoreRoundCount;
                        activeScanXor = finalXorAct;
                        activeScanXorRound = finalXorRnd;
                        activeScanXorPlain = finalXorPln;
                        lastScanErrorHint = "";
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
                        Log.i(Boot.TAG, "[ui] scan_undo rc=1 hits=" + totalHitCount + " depth=" + undoDepth + " step=" + finalStep);
                        showFeedback("已撤销上一次扫描 · 命中 " + totalHitCount
                                + (undoDepth > 0 ? (" (剩余可撤 " + undoDepth + " 层)") : ""));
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
        closeBatchEditOverlay();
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
        scanRoundCount = 0;
        undoDepth = 0;
        undoMetaStack.clear();
        activeScanXor = false;
        activeScanXorRound = 0;
        activeScanXorPlain = 0L;
        lastScanErrorHint = "";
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
                    activeScanXor = false;
                    activeScanXorRound = 0;
                    activeScanXorPlain = 0L;
                    lastScanErrorHint = "";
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
        final boolean isXor = activeScanXor;
        final int xorRnd = activeScanXorRound;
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
                page = fetchPageSync(pageIdx, type, isBytes, bytesLen, isXor, xorRnd);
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

    private ResultPage fetchPageSync(int pageIdx, int type, boolean isBytes, int bytesLen, boolean isXor, int xorRound) {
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
            return new ResultPage(addrs, new long[addrs.length], null, previews);
        }
        long[] raws = new long[addrs.length];
        int[] hitTypes = null;
        if (type == Native.T_ALL && addrs.length > 0) {
            try {
                hitTypes = Native.resultTypes(from, addrs.length);
            } catch (Throwable ignored) {
                hitTypes = null;
            }
        }
        long[] xorKeys = (isXor && xorRound >= 1 && type != Native.T_ALL) ? new long[addrs.length] : null;
        for (int i = 0; i < addrs.length; i++) {
            int rowType = (type == Native.T_ALL)
                    ? ((hitTypes != null && i < hitTypes.length && hitTypes[i] >= 0 && hitTypes[i] <= Native.T_F64)
                    ? hitTypes[i] : Native.T_I32)
                    : type;
            raws[i] = Native.readRaw(addrs[i], rowType);
            if (xorKeys != null) {
                try {
                    xorKeys[i] = Native.scanXorKeyForAddr(addrs[i]);
                } catch (Throwable ignored) {
                    xorKeys[i] = 0L;
                }
            }
        }
        long[] prevRaws = addrs.length > 0 ? safeResultPrevRaws(from, addrs.length) : null;
        long[] firstRaws = addrs.length > 0 ? safeResultFirstRaws(from, addrs.length) : null;
        return new ResultPage(addrs, raws, xorKeys, null, hitTypes, prevRaws, firstRaws);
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
        final boolean isXor = activeScanXor;
        final int xorRnd = activeScanXorRound;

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
                page = fetchPageSync(pageIdx, type, isBytes, bytesLen, isXor, xorRnd);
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

    private void beginEditResultRow(int position, long addr, int rowType, String curDisplay, boolean xorActive, long xorKey) {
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
        this.editingResultType = (rowType >= 0 && rowType <= Native.T_F64) ? rowType : Native.T_I32;
        this.editingResultOldDisplay = curDisplay != null ? curDisplay : "";
        this.editingResultXorActive = xorActive;
        this.editingResultXorKey = xorKey;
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
        editingResultType = Native.T_I32;
        editingResultOldDisplay = "";
        editingResultXorActive = false;
        editingResultXorKey = 0L;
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
        final int origType = editingResultType;
        final boolean effHex = effectiveHexMode(origType);
        final boolean isXorWrite = editingResultXorActive && isIntType(origType);
        final long xorKey = editingResultXorKey;
        final String rawText = editBuf.toString();
        final boolean useUnsigned = unsignedMode && isUnsignedEligibleType(origType);
        final int usedOverflow = effectiveOverflowModeForWrite(isXorWrite);

        final ValueFormat.WriteParseResult parsed;
        try {
            parsed = ValueFormat.parseForWrite(rawText, origType, effHex, useUnsigned, usedOverflow);
        } catch (Throwable t) {
            showFeedback("数值解析异常: " + t.getMessage());
            return;
        }
        if (parsed == null || !parsed.ok) {
            showFeedback(formatWriteParseError(rawText, origType, useUnsigned));
            return;
        }

        final int writeType = parsed.actualType;
        final boolean widened = parsed.widened;
        final boolean fUseLong = parsed.isInt;
        final long fLongVal = parsed.intVal;
        final double valueToWrite = parsed.floatVal;
        final AddressEntry existingEntry = findAddressEntry(addr);
        final int freezeModeSnap = (existingEntry != null) ? existingEntry.freezeMode : Native.FREEZE_EQ;
        final boolean hasOrigFreezeVal = (existingEntry != null && existingEntry.frozen);
        final long origFreezeLongVal = (hasOrigFreezeVal && existingEntry.freezeIsInt)
                ? existingEntry.freezeLongValue
                : ((existingEntry != null && existingEntry.hasRawValue)
                ? (isXorWrite ? RegionHelper.xorDecodeSigned(existingEntry.rawValue, xorKey, origType)
                : rawToSignedLong(existingEntry.rawValue, origType))
                : fLongVal);
        final double origFreezeDoubleVal = hasOrigFreezeVal ? existingEntry.freezeValue : valueToWrite;
        final int gen = scanGeneration;
        setStatusText("写入 " + formatAddr(addr) + "...");

        boolean submitted = executeSafe(ioExecutor, () -> {
            int writeRc = 0;
            long freshRaw = 0L;
            boolean updatedFreeze = false;
            String err = null;
            try {
                Integer liveFrozenType = liveFrozenTypeByAddr.get(addr);
                boolean shouldFreeze = (liveFrozenType != null && (liveFrozenType == origType || liveFrozenType == writeType));
                if (shouldFreeze) {
                    if (widened) {
                        try {
                            Native.unfreeze(addr);
                        } catch (Throwable ignored) {
                        }
                    }
                    writeRc = fUseLong
                            ? nativeWriteAndRefreezeInt(addr, writeType, fLongVal, origFreezeLongVal, freezeModeSnap, isXorWrite, xorKey)
                            : nativeWriteAndRefreezeFloat(addr, writeType, valueToWrite, origFreezeDoubleVal, freezeModeSnap);
                    updatedFreeze = (writeRc == 1);
                } else if (isXorWrite) {
                    long encodedSigned = rawToSignedLong(RegionHelper.xorEncode(fLongVal, xorKey, writeType), writeType);
                    writeRc = nativeWriteInt(addr, writeType, encodedSigned);
                } else {
                    writeRc = fUseLong
                            ? nativeWriteInt(addr, writeType, fLongVal)
                            : Native.write(addr, writeType, valueToWrite);
                }
                if (writeRc == 1) {
                    freshRaw = Native.readRaw(addr, writeType);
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
                            if (widened && page.types != null && offset < page.types.length) {
                                page.types[offset] = writeType;
                            }
                        }
                    }
                    long displayRaw = isXorWrite
                            ? RegionHelper.xorDecodeSigned(finalRaw, xorKey, writeType)
                            : finalRaw;
                    String formatted = formatRawForDisplay(displayRaw, writeType, effectiveHexMode(writeType));
                    updateAddressRowInPlace(addr, origType, writeType, finalRaw, formatted, finalUpdatedFreeze, valueToWrite, fLongVal, fUseLong);
                    AddressEntry syncedEntry = findAddressEntry(addr);
                    if (syncedEntry != null && !syncedEntry.anchorDrifted) {
                        captureAnchorForEntryAsync(syncedEntry);
                    }
                    cancelResultEdit(true);
                    resultAdapter.notifyDataSetChanged();
                    String ovToast = formatOverflowWriteToast(origType, parsed, usedOverflow, isXorWrite, formatted);
                    if (ovToast != null) {
                        showFeedback(ovToast);
                    } else {
                        showFeedback((isXorWrite ? "已写入内存(XOR) " : "已写入内存 ")
                                + formatAddr(addr) + " = " + formatted
                                + "\n请在游戏进行中验证，结算画面可能不刷新");
                    }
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
            final TextView typeBadgeTv;
            final TextView xorBadgeTv;
            final TextView historyTv;
            final TextView minusBtn;
            final TextView valTv;
            final TextView plusBtn;
            final TextView lockBtn;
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
            boolean boundXorActive = false;
            long boundXorKey = 0L;
            int boundRowType = Native.T_I32;
            int boundPosition = -1;
            long boundAddr = 0L;
            long boundRaw = 0L;
            String boundValStr = "";
            String boundHexFrag = "";

            ViewHolder(
                    Context ctx,
                    LinearLayout row,
                    TextView addrTv,
                    TextView typeBadgeTv,
                    TextView xorBadgeTv,
                    TextView historyTv,
                    TextView minusBtn,
                    TextView valTv,
                    TextView plusBtn,
                    TextView lockBtn,
                    TextView probeBtn,
                    TextView addBtn
            ) {
                this.row = row;
                this.addrTv = addrTv;
                this.typeBadgeTv = typeBadgeTv;
                this.xorBadgeTv = xorBadgeTv;
                this.historyTv = historyTv;
                this.minusBtn = minusBtn;
                this.valTv = valTv;
                this.plusBtn = plusBtn;
                this.lockBtn = lockBtn;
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
                        beginEditResultRow(boundPosition, boundAddr, boundRowType, boundValStr, boundXorActive, boundXorKey);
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
                        return new StepTarget(boundAddr, boundRowType, boundPosition, boundXorActive, boundXorKey);
                    }

                    @Override
                    public boolean matches(StepTarget captured) {
                        return captured != null
                                && boundValid
                                && !boundIsBytes
                                && boundAddr == captured.addr
                                && boundRowType == captured.type
                                && boundXorActive == captured.xorActive
                                && boundXorKey == captured.xorKey;
                    }
                };
                minusBtn.setOnTouchListener(new StepperTouchHelper(ctx, resolver,
                        (target, largeStep) -> stepAddressValue(target, false, largeStep)));
                plusBtn.setOnTouchListener(new StepperTouchHelper(ctx, resolver,
                        (target, largeStep) -> stepAddressValue(target, true, largeStep)));

                lockBtn.setOnClickListener(v -> {
                    if (!boundValid) {
                        return;
                    }
                    lockRegionForAddr(boundAddr);
                });

                probeBtn.setOnClickListener(v -> {
                    if (!boundValid || boundIsBytes) {
                        return;
                    }
                    if (probeInFlight && probeAddr == boundAddr) {
                        cancelProbe();
                    } else {
                        startProbe(boundAddr, boundRowType);
                    }
                });
                addBtn.setOnClickListener(v -> {
                    if (!boundValid) {
                        return;
                    }
                    for (AddressEntry existing : addressEntries) {
                        if (existing.address == boundAddr) {
                            showFeedback("已在地址表中 (" + existing.type + "): " + formatAddr(boundAddr));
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
                        captureAnchorForEntryAsync(entry);
                        renderAddressTable();
                        Log.i(Boot.TAG, "[ui] addr_add_bytes addr=" + formatAddr(boundAddr)
                                + " type=" + entry.type + " hex=" + boundHexFrag);
                        showFeedback("已加入地址表: " + formatAddr(boundAddr));
                    } else {
                        AddressEntry entry = new AddressEntry(
                                (boundXorActive ? "XOR#" : "结果#") + (nextAddrLabelSeq++),
                                boundAddr,
                                safeTypeName(boundRowType),
                                boundValStr,
                                false
                        );
                        entry.rawValue = boundRaw;
                        entry.hasRawValue = true;
                        entry.xorActive = boundXorActive;
                        entry.xorKey = boundXorKey;
                        entry.freezeMode = Native.FREEZE_EQ;
                        addressEntries.add(entry);
                        captureAnchorForEntryAsync(entry);
                        renderAddressTable();
                        Log.i(Boot.TAG, "[ui] addr_add addr=" + formatAddr(boundAddr)
                                + " type=" + entry.type + " xor=" + boundXorActive + " val=" + boundValStr);
                        showFeedback((boundXorActive ? "已加入地址表(XOR): " : "已加入地址表: ")
                                + formatAddr(boundAddr) + " (" + entry.type + ")");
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
                    // Landscape single-line dense row: [Address + XOR badge] [−] [Value] [+] [锁] [探] [+表]
                    LinearLayout row = new LinearLayout(ctx);
                    row.setOrientation(HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setClickable(true);
                    row.setFocusable(false);
                    int pH = UiStyle.dpInt(ctx, 5f);
                    int pV = UiStyle.dpInt(ctx, 3f);
                    row.setPadding(pH, pV, pH, pV);

                    int ctlH = UiStyle.dpInt(ctx, 38f);
                    int stepW = UiStyle.dpInt(ctx, 34f);
                    int lockW = UiStyle.dpInt(ctx, 36f);
                    int probeW = UiStyle.dpInt(ctx, 36f);
                    int addW = UiStyle.dpInt(ctx, 40f);
                    int gap3 = UiStyle.dpInt(ctx, 3f);
                    int gap4 = UiStyle.dpInt(ctx, 4f);

                    LinearLayout addrCol = new LinearLayout(ctx);
                    addrCol.setOrientation(VERTICAL);
                    addrCol.setGravity(Gravity.CENTER_VERTICAL);
                    LinearLayout.LayoutParams acLp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.12f);
                    acLp.rightMargin = gap4;
                    row.addView(addrCol, acLp);

                    TextView addrTv = new TextView(ctx);
                    addrTv.setTextColor(UiStyle.ACCENT);
                    addrTv.setTypeface(Typeface.MONOSPACE);
                    addrTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
                    addrTv.setSingleLine(true);
                    addrTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                    addrTv.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
                    addrCol.addView(addrTv, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

                    LinearLayout badgeRow = new LinearLayout(ctx);
                    badgeRow.setOrientation(HORIZONTAL);
                    badgeRow.setGravity(Gravity.CENTER_VERTICAL);
                    LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
                    brLp.topMargin = UiStyle.dpInt(ctx, 1f);
                    addrCol.addView(badgeRow, brLp);

                    TextView typeBadgeTv = new TextView(ctx);
                    typeBadgeTv.setTextColor(UiStyle.SCOPE_EMERALD);
                    typeBadgeTv.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
                    typeBadgeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.8f);
                    typeBadgeTv.setSingleLine(true);
                    typeBadgeTv.setBackground(UiStyle.roundedRect(ctx, UiStyle.SCOPE_BG, UiStyle.SCOPE_EMERALD, 0.8f, 3f));
                    typeBadgeTv.setPadding(UiStyle.dpInt(ctx, 4f), 0, UiStyle.dpInt(ctx, 4f), 0);
                    typeBadgeTv.setVisibility(GONE);
                    LinearLayout.LayoutParams tbLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
                    tbLp.rightMargin = gap3;
                    badgeRow.addView(typeBadgeTv, tbLp);

                    TextView xorBadgeTv = new TextView(ctx);
                    xorBadgeTv.setTextColor(UiStyle.XOR_CYAN);
                    xorBadgeTv.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
                    xorBadgeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.8f);
                    xorBadgeTv.setSingleLine(true);
                    xorBadgeTv.setBackground(UiStyle.roundedRect(ctx, UiStyle.XOR_BG, UiStyle.XOR_CYAN, 0.8f, 3f));
                    xorBadgeTv.setPadding(UiStyle.dpInt(ctx, 4f), 0, UiStyle.dpInt(ctx, 4f), 0);
                    xorBadgeTv.setVisibility(GONE);
                    badgeRow.addView(xorBadgeTv, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

                    TextView historyTv = new TextView(ctx);
                    historyTv.setTextColor(UiStyle.TEXT_MUTED);
                    historyTv.setTypeface(Typeface.MONOSPACE);
                    historyTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.8f);
                    historyTv.setSingleLine(true);
                    historyTv.setEllipsize(TextUtils.TruncateAt.END);
                    historyTv.setVisibility(GONE);
                    LinearLayout.LayoutParams hstLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
                    hstLp.topMargin = UiStyle.dpInt(ctx, 1f);
                    addrCol.addView(historyTv, hstLp);

                    TextView minusBtn = makeStepperButton(ctx, "−", stepW);
                    minusBtn.setMinHeight(ctlH);
                    minusBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
                    LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(stepW, ctlH);
                    mLp.rightMargin = gap3;
                    row.addView(minusBtn, mLp);

                    TextView valTv = new TextView(ctx);
                    valTv.setTextColor(UiStyle.TEXT_PRIMARY);
                    valTv.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
                    valTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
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
                    row.addView(valTv, new LinearLayout.LayoutParams(0, ctlH, 0.92f));

                    TextView plusBtn = makeStepperButton(ctx, "+", stepW);
                    plusBtn.setMinHeight(ctlH);
                    plusBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
                    LinearLayout.LayoutParams plLp = new LinearLayout.LayoutParams(stepW, ctlH);
                    plLp.leftMargin = gap3;
                    plLp.rightMargin = gap4;
                    row.addView(plusBtn, plLp);

                    TextView lockBtn = UiStyle.makeButton(
                            ctx, "锁", UiStyle.SCOPE_BG, UiStyle.SCOPE_PRESSED,
                            UiStyle.SCOPE_EMERALD, UiStyle.SCOPE_EMERALD, 11f, 4f
                    );
                    lockBtn.setMinWidth(lockW);
                    lockBtn.setMinHeight(ctlH);
                    lockBtn.setPadding(UiStyle.dpInt(ctx, 2f), UiStyle.dpInt(ctx, 2f),
                            UiStyle.dpInt(ctx, 2f), UiStyle.dpInt(ctx, 2f));
                    LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(lockW, ctlH);
                    lLp.rightMargin = gap3;
                    row.addView(lockBtn, lLp);

                    TextView probeBtn = UiStyle.makeButton(
                            ctx, "探", UiStyle.PROBE_BG, UiStyle.PROBE_PRESSED,
                            UiStyle.PROBE_PURPLE, UiStyle.PROBE_PURPLE, 11f, 4f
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
                            UiStyle.ACCENT, UiStyle.TEXT_PRIMARY, 10.5f, 4f
                    );
                    addBtn.setMinWidth(addW);
                    addBtn.setMinHeight(ctlH);
                    addBtn.setPadding(UiStyle.dpInt(ctx, 2f), UiStyle.dpInt(ctx, 2f),
                            UiStyle.dpInt(ctx, 2f), UiStyle.dpInt(ctx, 2f));
                    row.addView(addBtn, new LinearLayout.LayoutParams(addW, ctlH));

                    holder = new ViewHolder(ctx, row, addrTv, typeBadgeTv, xorBadgeTv, historyTv, minusBtn, valTv, plusBtn, lockBtn, probeBtn, addBtn);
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

                    // Line 1: [Address + Type/XOR badges] [锁区 (44dp)] [探 (44dp)] [+表 (44dp)]
                    LinearLayout line1 = new LinearLayout(ctx);
                    line1.setOrientation(HORIZONTAL);
                    line1.setGravity(Gravity.CENTER_VERTICAL);
                    row.addView(line1, new LinearLayout.LayoutParams(
                            LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

                    LinearLayout addrWrap = new LinearLayout(ctx);
                    addrWrap.setOrientation(VERTICAL);
                    addrWrap.setGravity(Gravity.CENTER_VERTICAL);
                    LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
                    aLp.rightMargin = gap4;
                    line1.addView(addrWrap, aLp);

                    TextView addrTv = new TextView(ctx);
                    addrTv.setTextColor(UiStyle.ACCENT);
                    addrTv.setTypeface(Typeface.MONOSPACE);
                    addrTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
                    addrTv.setSingleLine(true);
                    addrTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                    addrWrap.addView(addrTv, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

                    LinearLayout badgeRow = new LinearLayout(ctx);
                    badgeRow.setOrientation(HORIZONTAL);
                    badgeRow.setGravity(Gravity.CENTER_VERTICAL);
                    LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
                    brLp.topMargin = UiStyle.dpInt(ctx, 2f);
                    addrWrap.addView(badgeRow, brLp);

                    TextView typeBadgeTv = new TextView(ctx);
                    typeBadgeTv.setTextColor(UiStyle.SCOPE_EMERALD);
                    typeBadgeTv.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
                    typeBadgeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
                    typeBadgeTv.setSingleLine(true);
                    typeBadgeTv.setBackground(UiStyle.roundedRect(ctx, UiStyle.SCOPE_BG, UiStyle.SCOPE_EMERALD, 0.8f, 4f));
                    typeBadgeTv.setPadding(UiStyle.dpInt(ctx, 5f), UiStyle.dpInt(ctx, 1f),
                            UiStyle.dpInt(ctx, 5f), UiStyle.dpInt(ctx, 1f));
                    typeBadgeTv.setVisibility(GONE);
                    LinearLayout.LayoutParams tbLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
                    tbLp.rightMargin = gap4;
                    badgeRow.addView(typeBadgeTv, tbLp);

                    TextView xorBadgeTv = new TextView(ctx);
                    xorBadgeTv.setTextColor(UiStyle.XOR_CYAN);
                    xorBadgeTv.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
                    xorBadgeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
                    xorBadgeTv.setSingleLine(true);
                    xorBadgeTv.setBackground(UiStyle.roundedRect(ctx, UiStyle.XOR_BG, UiStyle.XOR_CYAN, 0.8f, 4f));
                    xorBadgeTv.setPadding(UiStyle.dpInt(ctx, 5f), UiStyle.dpInt(ctx, 1f),
                            UiStyle.dpInt(ctx, 5f), UiStyle.dpInt(ctx, 1f));
                    xorBadgeTv.setVisibility(GONE);
                    badgeRow.addView(xorBadgeTv, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

                    TextView historyTv = new TextView(ctx);
                    historyTv.setTextColor(UiStyle.TEXT_MUTED);
                    historyTv.setTypeface(Typeface.MONOSPACE);
                    historyTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
                    historyTv.setSingleLine(true);
                    historyTv.setEllipsize(TextUtils.TruncateAt.END);
                    historyTv.setVisibility(GONE);
                    LinearLayout.LayoutParams hstLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
                    hstLp.topMargin = UiStyle.dpInt(ctx, 2f);
                    addrWrap.addView(historyTv, hstLp);

                    TextView lockBtn = UiStyle.makeButton(
                            ctx, "锁区", UiStyle.SCOPE_BG, UiStyle.SCOPE_PRESSED,
                            UiStyle.SCOPE_EMERALD, UiStyle.SCOPE_EMERALD, 11f, 5f
                    );
                    lockBtn.setMinWidth(btnSize);
                    lockBtn.setMinHeight(btnSize);
                    lockBtn.setPadding(UiStyle.dpInt(ctx, 4f), UiStyle.dpInt(ctx, 4f),
                            UiStyle.dpInt(ctx, 4f), UiStyle.dpInt(ctx, 4f));
                    LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(btnSize, btnSize);
                    lLp.rightMargin = gap4;
                    line1.addView(lockBtn, lLp);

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

                    holder = new ViewHolder(ctx, row, addrTv, typeBadgeTv, xorBadgeTv, historyTv, minusBtn, valTv, plusBtn, lockBtn, probeBtn, addBtn);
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
                holder.boundXorActive = false;
                holder.boundXorKey = 0L;
                holder.boundRowType = Native.T_I32;
                holder.addrTv.setText("加载中 #" + position + "...");
                holder.typeBadgeTv.setVisibility(GONE);
                holder.xorBadgeTv.setVisibility(GONE);
                holder.historyTv.setVisibility(GONE);
                holder.valTv.setText("—");
                holder.valTv.setTextColor(UiStyle.TEXT_MUTED);
                holder.minusBtn.setVisibility(activeScanIsBytes ? GONE : VISIBLE);
                holder.plusBtn.setVisibility(activeScanIsBytes ? GONE : VISIBLE);
                holder.minusBtn.setEnabled(false);
                holder.minusBtn.setAlpha(0.35f);
                holder.plusBtn.setEnabled(false);
                holder.plusBtn.setAlpha(0.35f);
                holder.lockBtn.setEnabled(false);
                holder.lockBtn.setAlpha(0.4f);
                holder.probeBtn.setEnabled(false);
                holder.probeBtn.setAlpha(0.4f);
                holder.applyProbeBackground(false);
                holder.addBtn.setEnabled(false);
                requestPageAsync(pageIdx);
            } else if (offset >= page.addrs.length) {
                holder.boundValid = false;
                holder.boundXorActive = false;
                holder.boundXorKey = 0L;
                holder.boundRowType = Native.T_I32;
                holder.addrTv.setText("—");
                holder.typeBadgeTv.setVisibility(GONE);
                holder.xorBadgeTv.setVisibility(GONE);
                holder.historyTv.setVisibility(GONE);
                holder.valTv.setText("—");
                holder.valTv.setTextColor(UiStyle.TEXT_MUTED);
                holder.minusBtn.setVisibility(GONE);
                holder.plusBtn.setVisibility(GONE);
                holder.minusBtn.setEnabled(false);
                holder.plusBtn.setEnabled(false);
                holder.lockBtn.setEnabled(false);
                holder.lockBtn.setAlpha(0.4f);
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
                holder.boundXorActive = false;
                holder.boundXorKey = 0L;
                holder.boundRowType = Native.T_I32;
                holder.boundPosition = position;
                holder.boundAddr = addr;
                holder.boundHexFrag = hexFrag;

                holder.addrTv.setText(isLandRow ? formatCompactAddr(addr) : formatAddr(addr));
                holder.typeBadgeTv.setVisibility(GONE);
                holder.xorBadgeTv.setVisibility(GONE);
                holder.historyTv.setVisibility(GONE);
                holder.valTv.setText(hexFrag);
                holder.valTv.setTextColor(UiStyle.HEX_AMBER);
                holder.minusBtn.setVisibility(GONE);
                holder.plusBtn.setVisibility(GONE);
                holder.minusBtn.setEnabled(false);
                holder.plusBtn.setEnabled(false);
                holder.lockBtn.setEnabled(!scanning);
                holder.lockBtn.setAlpha(scanning ? 0.4f : 1f);
                holder.probeBtn.setEnabled(false);
                holder.probeBtn.setAlpha(0.35f);
                holder.probeBtn.setText("探");
                holder.probeBtn.setTextColor(UiStyle.PROBE_PURPLE);
                holder.applyProbeBackground(false);
                holder.addBtn.setEnabled(true);
            } else {
                long addr = page.addrs[offset];
                long raw = page.raws[offset];
                int rowType = (activeScanType == Native.T_ALL)
                        ? ((page.types != null && offset < page.types.length && page.types[offset] >= 0 && page.types[offset] <= Native.T_F64)
                        ? page.types[offset] : Native.T_I32)
                        : activeScanType;
                boolean rowXorActive = activeScanXor && activeScanXorRound >= 1 && isIntType(rowType);
                long rowXorKey = (rowXorActive && page.xorKeys != null && offset < page.xorKeys.length)
                        ? page.xorKeys[offset] : 0L;
                long displayRaw = rowXorActive
                        ? RegionHelper.xorDecodeSigned(raw, rowXorKey, rowType)
                        : raw;
                String valStr = formatRawForDisplay(displayRaw, rowType, effectiveHexMode(rowType));
                boolean isProbingThis = (probeInFlight && probeAddr == addr);
                boolean smallInt = isSmallIntHighlight(displayRaw, rowType);

                holder.boundValid = true;
                holder.boundIsBytes = false;
                holder.boundXorActive = rowXorActive;
                holder.boundXorKey = rowXorKey;
                holder.boundRowType = rowType;
                holder.boundPosition = position;
                holder.boundAddr = addr;
                holder.boundRaw = raw;
                holder.boundValStr = valStr;

                holder.addrTv.setText(isLandRow ? formatCompactAddr(addr) : formatAddr(addr));
                if (activeScanType == Native.T_ALL) {
                    holder.typeBadgeTv.setText(safeTypeName(rowType));
                    holder.typeBadgeTv.setTextColor(isFloatType(rowType) ? UiStyle.HEX_AMBER : UiStyle.SCOPE_EMERALD);
                    holder.typeBadgeTv.setVisibility(VISIBLE);
                } else {
                    holder.typeBadgeTv.setVisibility(GONE);
                }
                if (rowXorActive) {
                    holder.xorBadgeTv.setText("XOR K:" + formatShortHexKey(rowXorKey, rowType));
                    holder.xorBadgeTv.setTextColor(UiStyle.XOR_CYAN);
                    holder.xorBadgeTv.setVisibility(VISIBLE);
                } else if (activeScanXor) {
                    holder.xorBadgeTv.setText("XOR基线");
                    holder.xorBadgeTv.setTextColor(UiStyle.HEX_AMBER);
                    holder.xorBadgeTv.setVisibility(VISIBLE);
                } else {
                    holder.xorBadgeTv.setVisibility(GONE);
                }
                boolean showHist = (scanRoundCount > 0 || activeScanXorRound > 0);
                boolean hasFirst = showHist && page.firstRaws != null && offset < page.firstRaws.length;
                boolean hasPrev = showHist && page.prevRaws != null && offset < page.prevRaws.length;
                if (hasFirst || hasPrev) {
                    boolean rowHex = effectiveHexMode(rowType);
                    StringBuilder histSb = new StringBuilder();
                    if (hasFirst) {
                        long fRaw = rowXorActive
                                ? RegionHelper.xorDecodeSigned(page.firstRaws[offset], rowXorKey, rowType)
                                : page.firstRaws[offset];
                        histSb.append("首:").append(formatRawForDisplay(fRaw, rowType, rowHex));
                    }
                    if (hasPrev) {
                        if (histSb.length() > 0) histSb.append(" · ");
                        long pRaw = rowXorActive
                                ? RegionHelper.xorDecodeSigned(page.prevRaws[offset], rowXorKey, rowType)
                                : page.prevRaws[offset];
                        histSb.append("上:").append(formatRawForDisplay(pRaw, rowType, rowHex));
                    }
                    holder.historyTv.setText(histSb.toString());
                    holder.historyTv.setVisibility(VISIBLE);
                } else {
                    holder.historyTv.setVisibility(GONE);
                }
                holder.valTv.setText(valStr);
                holder.valTv.setTextColor(rowXorActive
                        ? UiStyle.XOR_CYAN
                        : (smallInt ? UiStyle.SMALL_INT_HIGHLIGHT : UiStyle.TEXT_PRIMARY));
                holder.minusBtn.setVisibility(VISIBLE);
                holder.plusBtn.setVisibility(VISIBLE);
                boolean stepEnabled = !scanning && !isProbingThis;
                holder.minusBtn.setEnabled(stepEnabled);
                holder.minusBtn.setAlpha(stepEnabled ? 1f : 0.4f);
                holder.plusBtn.setEnabled(stepEnabled);
                holder.plusBtn.setAlpha(stepEnabled ? 1f : 0.4f);
                holder.lockBtn.setEnabled(!scanning);
                holder.lockBtn.setAlpha(scanning ? 0.4f : 1f);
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

        // Row 3: Cheat Table persistence (存表 / 读表 / JSON 导入导出)
        addressCtRow = new LinearLayout(ctx);
        addressCtRow.setOrientation(HORIZONTAL);
        LayoutParams ctRowLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        ctRowLp.bottomMargin = gap4;
        ctrlBox.addView(addressCtRow, ctRowLp);

        ctSaveBtn = UiStyle.makeButton(
                ctx, "存表", UiStyle.SCOPE_BG, UiStyle.SCOPE_PRESSED,
                UiStyle.SCOPE_EMERALD, UiStyle.SCOPE_EMERALD, 11f, 6f
        );
        ctSaveBtn.setTypeface(null, Typeface.BOLD);
        ctSaveBtn.setMinHeight(UiStyle.dpInt(ctx, 40f));
        ctSaveBtn.setOnClickListener(v -> triggerSaveCheatTable(false));
        addressCtRow.addView(ctSaveBtn, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        ctLoadBtn = UiStyle.makeButton(
                ctx, "读表", UiStyle.ACCENT_BG, UiStyle.ACCENT_BG_PRESSED,
                UiStyle.ACCENT, UiStyle.TEXT_PRIMARY, 11f, 6f
        );
        ctLoadBtn.setMinHeight(UiStyle.dpInt(ctx, 40f));
        ctLoadBtn.setOnClickListener(v -> triggerLoadCheatTable(false));
        LayoutParams ctlLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        ctlLp.leftMargin = gap4;
        addressCtRow.addView(ctLoadBtn, ctlLp);

        ctJsonBtn = UiStyle.makeButton(
                ctx, "JSON", UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED,
                UiStyle.BORDER_SUBTLE, UiStyle.TEXT_PRIMARY, 11f, 6f
        );
        ctJsonBtn.setMinHeight(UiStyle.dpInt(ctx, 40f));
        ctJsonBtn.setOnClickListener(v -> openCtOverlay());
        LayoutParams ctjLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.9f);
        ctjLp.leftMargin = gap4;
        addressCtRow.addView(ctJsonBtn, ctjLp);

        ctCheatBtn = UiStyle.makeButton(
                ctx, "金手指", UiStyle.HEX_AMBER_BG, UiStyle.HEX_AMBER_PRESSED,
                UiStyle.HEX_AMBER, UiStyle.HEX_AMBER, 11f, 6f
        );
        ctCheatBtn.setTypeface(null, Typeface.BOLD);
        ctCheatBtn.setMinHeight(UiStyle.dpInt(ctx, 40f));
        ctCheatBtn.setOnClickListener(v -> openCheatOverlay());
        LayoutParams chLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.05f);
        chLp.leftMargin = gap4;
        addressCtRow.addView(ctCheatBtn, chLp);

        addressCtRow2 = new LinearLayout(ctx);
        addressCtRow2.setOrientation(HORIZONTAL);
        addressCtRow2.setVisibility(GONE);
        LayoutParams ctRow2Lp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        ctRow2Lp.bottomMargin = gap4;
        ctrlBox.addView(addressCtRow2, ctRow2Lp);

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
                    page0 = fetchPageSync(0, loadType, false, 0, false, 0);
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
                        activeScanXor = false;
                        activeScanXorRound = 0;
                        activeScanXorPlain = 0L;
                        lastScanErrorHint = "";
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
            xorSearchEnabled = false;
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

        settingScope = addSettingRow(ctx, settingsColRight, "扫描范围", v -> {
            if (scanning) {
                showFeedback("当前正在扫描，请稍后再调整扫描范围");
                return;
            }
            openScopePicker();
        });

        settingBigEndian = addSettingRow(ctx, settingsColRight, "大端序 (BE · MD/N64/GC/Wii)", v -> {
            if (scanning) {
                showFeedback("当前正在扫描，请稍后再切换字节序");
                return;
            }
            setBigEndianMode(!bigEndianMode);
        });

        settingOverflowMode = addSettingRow(ctx, settingsColRight, "越界写入模式", v -> {
            overflowMode = (normalizeOverflowMode(overflowMode) + 1) % 4;
            saveSettings(ctx);
            refreshSettingsViews();
            setStatusText("越界写入: " + overflowModeLabel(overflowMode));
            showFeedback("越界写入模式：" + overflowModeDesc(overflowMode));
        });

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

        settingsIl2cppBrowserBtn = UiStyle.makeButton(
                ctx, "IL2CPP 类/字段查询",
                UiStyle.PROBE_BG, UiStyle.PROBE_PRESSED,
                UiStyle.PROBE_PURPLE, UiStyle.PROBE_PURPLE, 11.5f, 6f
        );
        settingsIl2cppBrowserBtn.setTypeface(null, Typeface.BOLD);
        settingsIl2cppBrowserBtn.setMinHeight(UiStyle.dpInt(ctx, 38f));
        settingsIl2cppBrowserBtn.setOnClickListener(v -> openIl2cppOverlay());
        LayoutParams ilLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        ilLp.topMargin = UiStyle.dpInt(ctx, 6f);
        ilLp.bottomMargin = UiStyle.dpInt(ctx, 4f);
        settingsColRight.addView(settingsIl2cppBrowserBtn, ilLp);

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
            targetType = editingResultType;
        } else if (inputTarget == InputTarget.ADDRESS_VALUE
                && editingAddressIndex >= 0 && editingAddressIndex < addressEntries.size()) {
            targetType = typeCodeFromName(addressEntries.get(editingAddressIndex).type);
        } else {
            targetType = currentSelectedType();
        }
        boolean allowDecimal = isFloatType(targetType) || targetType == Native.T_ALL;
        boolean allowHex = !allowDecimal && !isBytePatternType(targetType);
        keypad.setHexToggleEnabled(allowHex);
        keypad.setDecimalPointEnabled(allowDecimal);
        keypad.setHexMode(allowHex && hexMode);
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
                            (isBytePatternSelected() || currentSelectedType() == Native.T_ALL)
                                    ? "i32" : safeTypeName(currentSelectedType()),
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
        final int origType = typeCodeFromName(entry.type);
        final boolean effHex = effectiveHexMode(origType);
        final boolean isXorWrite = entry.xorActive && isIntType(origType);
        final long xorKey = entry.xorKey;
        final int freezeModeSnap = entry.freezeMode;
        final boolean useUnsigned = unsignedMode && isUnsignedEligibleType(origType);
        final int usedOverflow = effectiveOverflowModeForWrite(isXorWrite);

        final ValueFormat.WriteParseResult parsed;
        try {
            parsed = ValueFormat.parseForWrite(raw, origType, effHex, useUnsigned, usedOverflow);
        } catch (Throwable t) {
            showFeedback("数值解析异常: " + t.getMessage());
            return;
        }
        if (parsed == null || !parsed.ok) {
            showFeedback(formatWriteParseError(raw, origType, useUnsigned));
            return;
        }

        final int writeType = parsed.actualType;
        final boolean widened = parsed.widened;
        final boolean fUseLong = parsed.isInt;
        final long fLongVal = parsed.intVal;
        final double val = parsed.floatVal;
        final long origFreezeLongVal = entry.freezeIsInt
                ? entry.freezeLongValue
                : (entry.hasRawValue
                ? (isXorWrite ? RegionHelper.xorDecodeSigned(entry.rawValue, xorKey, origType)
                : rawToSignedLong(entry.rawValue, origType))
                : fLongVal);
        final double origFreezeDoubleVal = entry.frozen ? entry.freezeValue : val;
        final long oldAddr = entry.address;
        final int origElemSize = typeByteSize(origType);
        final int writeElemSize = typeByteSize(writeType);
        final byte[] snapPre = entry.anchorPre;
        final byte[] snapPost = entry.anchorPost;
        final boolean hasAnchor = hasValidAnchorBytes(snapPre, snapPost);
        final long snapExpectedRaw = entry.rawValue;
        final boolean snapHasExpected = entry.hasRawValue;
        final long snapRegStart = entry.anchorRegionStart;
        final long snapRegEnd = entry.anchorRegionEnd;
        final boolean snapPtrBound = entry.pointerBound;
        final long snapPtrAddr = entry.pointerAddr;
        final long snapPtrOffset = entry.pointerOffset;
        if (callbacks != null) {
            callbacks.onWriteAddress(entry, raw, effHex);
        }

        boolean submitted = executeSafe(ioExecutor, () -> {
            int rc = 0;
            long freshRaw = 0L;
            boolean updatedFreeze = false;
            long writeAddr = oldAddr;
            boolean autoRelocated = false;
            boolean relocatedByPtr = false;
            boolean driftDetected = false;
            AnchorCapture freshAnchor = null;
            int countAfter = -1;
            String err = null;
            try {
                // v0.8.6: Pre-write anti-relocation check (pointer first, then anchor fingerprint)
                boolean ptrResolvedValid = false;
                if (snapPtrBound) {
                    long ptrTarget = resolvePointerTargetOnIo(snapPtrAddr, snapPtrOffset);
                    if (ptrTarget != 0L) {
                        ptrResolvedValid = true;
                        if (ptrTarget != oldAddr) {
                            writeAddr = ptrTarget;
                            autoRelocated = true;
                            relocatedByPtr = true;
                        }
                    }
                }
                if (!autoRelocated && !ptrResolvedValid && hasAnchor) {
                    boolean ok = safeVerifyAnchorOnIo(oldAddr, origElemSize, snapPre, snapPost);
                    if (!ok) {
                        long reloc = safeRelocateByAnchorOnIo(
                                oldAddr, origElemSize, snapPre, snapPost,
                                snapExpectedRaw, snapHasExpected, snapRegStart, snapRegEnd
                        );
                        if (reloc != 0L && reloc != oldAddr) {
                            writeAddr = reloc;
                            autoRelocated = true;
                        } else if (reloc == 0L) {
                            driftDetected = true;
                        }
                    }
                }

                Integer liveFrozenType = liveFrozenTypeByAddr.get(oldAddr);
                boolean shouldFreeze = (liveFrozenType != null && (liveFrozenType == origType || liveFrozenType == writeType));
                if (shouldFreeze) {
                    if (widened) {
                        try {
                            Native.unfreeze(writeAddr);
                        } catch (Throwable ignored) {
                        }
                    }
                    rc = fUseLong
                            ? nativeWriteAndRefreezeInt(writeAddr, writeType, fLongVal, origFreezeLongVal, freezeModeSnap, isXorWrite, xorKey)
                            : nativeWriteAndRefreezeFloat(writeAddr, writeType, val, origFreezeDoubleVal, freezeModeSnap);
                    updatedFreeze = (rc == 1);
                    if (autoRelocated && updatedFreeze) {
                        try {
                            Native.unfreeze(oldAddr);
                        } catch (Throwable ignored) {
                        }
                    }
                    try {
                        countAfter = Native.frozenCount();
                    } catch (Throwable ignored) {
                    }
                } else if (isXorWrite) {
                    long encodedSigned = rawToSignedLong(RegionHelper.xorEncode(fLongVal, xorKey, writeType), writeType);
                    rc = nativeWriteInt(writeAddr, writeType, encodedSigned);
                } else {
                    rc = fUseLong
                            ? nativeWriteInt(writeAddr, writeType, fLongVal)
                            : Native.write(writeAddr, writeType, val);
                }
                if (rc == 1) {
                    freshRaw = Native.readRaw(writeAddr, writeType);
                    if (!driftDetected) {
                        freshAnchor = readAnchorBytesOnIo(writeAddr, writeElemSize);
                    }
                }
            } catch (UnsatisfiedLinkError ule) {
                err = "写入失败：Native 库未加载";
            } catch (Throwable t) {
                err = "写入异常: " + t.getMessage();
            }

            final int finalRc = rc;
            final long finalRaw = freshRaw;
            final boolean finalUpdatedFreeze = updatedFreeze;
            final long finalWriteAddr = writeAddr;
            final boolean finalAutoRelocated = autoRelocated;
            final boolean finalRelocatedByPtr = relocatedByPtr;
            final boolean finalDriftDetected = driftDetected;
            final AnchorCapture finalFreshAnchor = freshAnchor;
            final int finalCountAfter = countAfter;
            final String finalErr = err;
            mainHandler.post(() -> {
                if (finalCountAfter >= 0) {
                    nativeFrozenCountCache = finalCountAfter;
                }
                if (finalErr != null) {
                    showFeedback(finalErr);
                    return;
                }
                if (finalRc == 1) {
                    boolean entryAlive = addressEntries.contains(entry) && entry.address == oldAddr;
                    if (!entryAlive) {
                        if (finalUpdatedFreeze) {
                            unfreezeOrphanAsync(finalWriteAddr);
                        }
                        return;
                    }
                    if (widened) {
                        entry.type = safeTypeName(writeType);
                    }
                    if (finalAutoRelocated) {
                        entry.address = finalWriteAddr;
                        liveFrozenTypeByAddr.remove(oldAddr);
                        if (finalUpdatedFreeze) {
                            if (entry.frozen) {
                                liveFrozenTypeByAddr.put(finalWriteAddr, writeType);
                            } else {
                                unfreezeOrphanAsync(finalWriteAddr);
                            }
                        }
                        if (hasPendingDelete && pendingDeleteAddress == oldAddr) {
                            pendingDeleteAddress = finalWriteAddr;
                        }
                        if (probePausedFreeze && probePausedFreezeAddr == oldAddr) {
                            probePausedFreezeAddr = finalWriteAddr;
                        }
                    } else if (finalUpdatedFreeze) {
                        if (entry.frozen) {
                            liveFrozenTypeByAddr.put(finalWriteAddr, writeType);
                        } else {
                            unfreezeOrphanAsync(finalWriteAddr);
                        }
                    }
                    entry.rawValue = finalRaw;
                    entry.hasRawValue = true;
                    entry.mapped = true;
                    entry.value = formatEntryRawForDisplay(entry, finalRaw, writeType);
                    if (finalUpdatedFreeze && entry.frozen) {
                        entry.freezeValue = val;
                        entry.freezeLongValue = fLongVal;
                        entry.freezeIsInt = fUseLong;
                    }
                    if (finalFreshAnchor != null && finalFreshAnchor.hasValidContext()) {
                        entry.anchorPre = finalFreshAnchor.pre;
                        entry.anchorPost = finalFreshAnchor.post;
                        entry.anchorRegionStart = finalFreshAnchor.regionStart;
                        entry.anchorRegionEnd = finalFreshAnchor.regionEnd;
                        entry.anchorDrifted = false;
                    } else if (finalDriftDetected) {
                        entry.anchorDrifted = true;
                    }
                    updateSearchRowInPlace(entry.address, writeType, finalRaw, entry.value, -1);
                    editingAddressIndex = -1;
                    editBuf.setLength(0);
                    addressInputBanner.setVisibility(GONE);
                    keypadVisible = false;
                    updateKeypadVisibility();
                    renderAddressTable();
                    String ovToast = formatOverflowWriteToast(origType, parsed, usedOverflow, isXorWrite, entry.value);
                    if (finalAutoRelocated) {
                        Log.i(Boot.TAG, "[ui] write_auto_relocate old=" + formatAddr(oldAddr)
                                + " new=" + formatAddr(finalWriteAddr) + " byPtr=" + finalRelocatedByPtr);
                        showFeedback((finalRelocatedByPtr ? "已按指针追回并写入 " : "检测到搬家，已自动追回并写入 ")
                                + formatAddr(finalWriteAddr) + " (" + formatSignedHexDelta(oldAddr, finalWriteAddr) + ") = " + entry.value
                                + (ovToast != null ? (" · " + ovToast) : ""));
                    } else if (ovToast != null) {
                        showFeedback(ovToast + (finalDriftDetected ? "（上下文已变化，若无效请点「追址」）" : ""));
                    } else if (finalDriftDetected) {
                        showFeedback((isXorWrite ? "已写入(XOR) " : "已写入 ") + formatAddr(entry.address)
                                + " = " + entry.value + "（上下文已变化，若无效请点「追址」）");
                    } else {
                        showFeedback((isXorWrite ? "已写入(XOR) " : "已写入 ") + formatAddr(entry.address) + " = " + entry.value);
                    }
                } else {
                    if (finalDriftDetected) {
                        entry.anchorDrifted = true;
                        renderAddressTable();
                    }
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

        if (selType == T_BYTES) {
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
        } else if (selType == T_GROUP) {
            styleValueBox(
                    valueDisplayView,
                    groupSearchExpr != null ? groupSearchExpr : "",
                    "",
                    true,
                    false,
                    true,
                    "点此输入/粘贴组合式 (如 u16:14 u16:7)"
            );
            styleValueBox(value2DisplayView, "", "", false, false, false, "");
        } else if (selType == T_STRING) {
            styleValueBox(
                    valueDisplayView,
                    stringSearchText != null ? stringSearchText : "",
                    "",
                    true,
                    false,
                    true,
                    "点此输入/粘贴文本 (" + charsetLabel(stringSearchCharset) + ")"
            );
            styleValueBox(value2DisplayView, "", "", false, false, false, "");
        } else {
            String prefix = effHex ? "0x" : "";

            boolean needV1 = modeNeedsValue1(selectedMode);
            boolean v1Focused = (activeTab == TAB_SEARCH && inputTarget == InputTarget.SEARCH_VALUE_1 && keypadVisible && needV1);
            String v1Hint = modeNeedsValue2(selectedMode)
                    ? "下限 v1"
                    : (needV1
                    ? (xorSearchEnabled
                    ? (effHex ? "明文 0x..." : (unsignedMode && isUnsignedEligibleType(selType) ? "无符号明文 (XOR)" : "输入明文数值 (XOR)"))
                    : (floatApproxMode && isFloatType(selType)
                    ? "近似值 (如 12.3 -> 12.25~12.35)"
                    : (unsignedMode && isUnsignedEligibleType(selType)
                    ? (effHex ? "无符号 0x..." : "输入无符号整数")
                    : (selType == Native.T_ALL
                    ? "输入数值 (联合扫 i16/i32/f32)"
                    : (effHex ? "0x..." : "点击输入数值")))))
                    : "无需输入 (" + modeLabel(selectedMode) + ")");
            styleValueBox(
                    valueDisplayView,
                    searchBuf1.toString(),
                    prefix,
                    needV1,
                    v1Focused,
                    effHex,
                    v1Hint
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
            String editPrefix = effectiveHexMode(editingResultType) ? "0x" : "";
            String typed = editBuf.toString();
            // In landscape keypad mode, landscapeKeypadBanner already renders the live edit target above the keys
            resultEditBannerRow.setVisibility((landscapeMode && keypadVisible) ? GONE : VISIBLE);
            resultEditBannerText.setText(
                    (editingResultXorActive ? "改(XOR明文) " : "改 ") + formatAddr(editingResultAddress)
                            + " (" + safeTypeName(editingResultType) + ", 原 " + editingResultOldDisplay + ") -> "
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
            addressInputBanner.setText((entry.xorActive ? "改值(XOR明文) " : "改值 ")
                    + formatAddr(entry.address) + " -> " + ePrefix + editBuf + "▎");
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
            String prefix = effectiveHexMode(editingResultType) ? "0x" : "";
            text = (editingResultXorActive ? "改(XOR) " : "改 ") + formatCompactAddr(editingResultAddress) + " -> " + prefix + editBuf + "▎";
            color = editingResultXorActive ? UiStyle.XOR_CYAN : UiStyle.HEX_AMBER;
        } else if (inputTarget == InputTarget.MANUAL_ADDRESS) {
            text = "新增地址: 0x" + editBuf + "▎";
            color = UiStyle.HEX_AMBER;
        } else if (inputTarget == InputTarget.ADDRESS_VALUE
                && editingAddressIndex >= 0 && editingAddressIndex < addressEntries.size()) {
            AddressEntry entry = addressEntries.get(editingAddressIndex);
            String prefix = effectiveHexMode(typeCodeFromName(entry.type)) ? "0x" : "";
            text = (entry.xorActive ? "改值(XOR) " : "改值 ") + formatCompactAddr(entry.address) + " -> " + prefix + editBuf + "▎";
            color = entry.xorActive ? UiStyle.XOR_CYAN : UiStyle.HEX_AMBER;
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

    private static final class PollEntrySnap {
        final AddressEntry entry;
        final long oldAddr;
        final int type;
        final int elemSize;
        final byte[] pre;
        final byte[] post;
        final boolean hasAnchor;
        final long expectedRaw;
        final boolean hasExpected;
        final long regionStart;
        final long regionEnd;
        final boolean wasDrifted;
        final long lastAutoRelocateTryMs;
        final boolean pointerBound;
        final long pointerAddr;
        final long pointerOffset;
        final boolean wasFrozen;
        final int freezeMode;
        final boolean freezeIsInt;
        final long freezeLongValue;
        final double freezeValue;
        final boolean xorActive;
        final long xorKey;
        final boolean busy;

        PollEntrySnap(AddressEntry e, boolean busy) {
            this.entry = e;
            this.oldAddr = e.address;
            this.type = typeCodeFromName(e.type);
            this.elemSize = typeByteSize(this.type);
            this.pre = e.anchorPre;
            this.post = e.anchorPost;
            this.hasAnchor = hasValidAnchorBytes(this.pre, this.post);
            this.expectedRaw = e.rawValue;
            this.hasExpected = e.hasRawValue;
            this.regionStart = e.anchorRegionStart;
            this.regionEnd = e.anchorRegionEnd;
            this.wasDrifted = e.anchorDrifted;
            this.lastAutoRelocateTryMs = e.lastAutoRelocateTryMs;
            this.pointerBound = e.pointerBound;
            this.pointerAddr = e.pointerAddr;
            this.pointerOffset = e.pointerOffset;
            this.wasFrozen = e.frozen;
            this.freezeMode = e.freezeMode;
            this.freezeIsInt = e.freezeIsInt;
            this.freezeLongValue = e.freezeLongValue;
            this.freezeValue = e.freezeValue;
            this.xorActive = e.xorActive && isIntType(this.type);
            this.xorKey = e.xorKey;
            this.busy = busy;
        }
    }

    private static final class PollEntryResult {
        boolean mapped = true;
        long raw = 0L;
        boolean hasRaw = false;
        boolean drifted = false;
        boolean attemptedAutoRelocate = false;
        boolean relocated = false;
        boolean relocatedByPtr = false;
        long newAddr = 0L;
        boolean reboundFrozen = false;
        AnchorCapture freshAnchor = null;
    }

    private void pollAddressValuesAsync() {
        if (addrRefreshInFlight || addressEntries.isEmpty()) {
            scheduleAddressRefresh();
            return;
        }
        final int n = addressEntries.size();
        final PollEntrySnap[] snaps = new PollEntrySnap[n];
        for (int i = 0; i < n; i++) {
            AddressEntry e = addressEntries.get(i);
            boolean busy = isAddrProbing(e.address)
                    || freezeInFlightAddrs.contains(e.address)
                    || relocateInFlightEntries.contains(e)
                    || stepInFlightAddrs.contains(e.address);
            snaps[i] = new PollEntrySnap(e, busy);
        }
        addrRefreshInFlight = true;

        boolean submitted = executeSafe(ioExecutor, () -> {
            final PollEntryResult[] results = new PollEntryResult[n];
            final long nowMs = System.currentTimeMillis();
            int frozenCount = -1;
            try {
                for (int i = 0; i < n; i++) {
                    PollEntrySnap s = snaps[i];
                    PollEntryResult res = new PollEntryResult();
                    results[i] = res;
                    long effAddr = s.oldAddr;

                    if (!s.busy) {
                        // 1. 1-level pointer auto-follow (if bound)
                        boolean ptrResolvedValid = false;
                        if (s.pointerBound) {
                            long ptrTarget = resolvePointerTargetOnIo(s.pointerAddr, s.pointerOffset);
                            if (ptrTarget != 0L) {
                                ptrResolvedValid = true;
                                if (ptrTarget != s.oldAddr) {
                                    effAddr = ptrTarget;
                                    res.relocated = true;
                                    res.relocatedByPtr = true;
                                    res.newAddr = ptrTarget;
                                    res.drifted = false;
                                }
                            }
                        }
                        // 2. Anchor fingerprint drift check + throttled auto-relocate
                        if (!res.relocated && !ptrResolvedValid && s.hasAnchor) {
                            boolean ok = safeVerifyAnchorOnIo(s.oldAddr, s.elemSize, s.pre, s.post);
                            if (ok) {
                                res.drifted = false;
                            } else {
                                res.drifted = true;
                                if (!s.wasDrifted || (nowMs - s.lastAutoRelocateTryMs >= 3000L)) {
                                    res.attemptedAutoRelocate = true;
                                    long reloc = safeRelocateByAnchorOnIo(
                                            s.oldAddr, s.elemSize, s.pre, s.post,
                                            s.expectedRaw, s.hasExpected, s.regionStart, s.regionEnd
                                    );
                                    if (reloc != 0L && reloc != s.oldAddr) {
                                        effAddr = reloc;
                                        res.relocated = true;
                                        res.newAddr = reloc;
                                        res.drifted = false;
                                    }
                                }
                            }
                        }

                        if (res.relocated) {
                            if (s.wasFrozen) {
                                res.reboundFrozen = rebindFreezeOnIo(
                                        s.oldAddr, effAddr, s.type, s.freezeIsInt,
                                        s.freezeLongValue, s.freezeValue, s.freezeMode,
                                        s.xorActive, s.xorKey, s.expectedRaw
                                );
                            }
                            res.freshAnchor = readAnchorBytesOnIo(effAddr, s.elemSize);
                        }
                    } else {
                        res.drifted = s.wasDrifted;
                    }

                    boolean isMap = true;
                    try {
                        isMap = Native.isMapped(effAddr);
                    } catch (UnsatisfiedLinkError ignored) {
                        isMap = true;
                    } catch (Throwable ignored) {
                        isMap = true;
                    }
                    res.mapped = isMap;
                    if (isMap) {
                        try {
                            res.raw = Native.readRaw(effAddr, s.type);
                            res.hasRaw = true;
                        } catch (Throwable ignored) {
                            res.mapped = false;
                        }
                    }
                }
                try {
                    frozenCount = Native.frozenCount();
                } catch (Throwable ignored) {
                }
            } finally {
                final int finalFrozenCount = frozenCount;
                final long finishMs = System.currentTimeMillis();
                mainHandler.post(() -> {
                    addrRefreshInFlight = false;
                    if (finalFrozenCount >= 0) {
                        nativeFrozenCountCache = finalFrozenCount;
                    }
                    Map<Long, AddressEntry> updatedMap = new HashMap<>(addressEntries.size() * 2);
                    boolean needFullRender = false;
                    String autoRelocToast = null;

                    for (int i = 0; i < n; i++) {
                        PollEntrySnap s = snaps[i];
                        PollEntryResult res = results[i];
                        AddressEntry e = s.entry;
                        if (res == null || !addressEntries.contains(e) || e.address != s.oldAddr) {
                            if (res != null && res.relocated && res.reboundFrozen) {
                                unfreezeOrphanAsync(res.newAddr);
                            }
                            continue;
                        }
                        if (res.attemptedAutoRelocate) {
                            e.lastAutoRelocateTryMs = finishMs;
                        }
                        if (res.relocated) {
                            boolean effectiveRebound = res.reboundFrozen;
                            if (res.reboundFrozen && !e.frozen) {
                                unfreezeOrphanAsync(res.newAddr);
                                effectiveRebound = false;
                            }
                            applyRelocatedEntryOnMain(
                                    e, s.oldAddr, res.newAddr, s.type,
                                    s.wasFrozen, effectiveRebound,
                                    res.raw, res.hasRaw, res.freshAnchor
                            );
                            needFullRender = true;
                            Log.i(Boot.TAG, "[ui] poll_auto_relocate label=" + e.label
                                    + " old=" + formatAddr(s.oldAddr) + " new=" + formatAddr(res.newAddr)
                                    + " byPtr=" + res.relocatedByPtr);
                            if (autoRelocToast == null) {
                                autoRelocToast = (res.relocatedByPtr ? "指针追踪已自动更新 " : "检测到搬家，已自动追回 ")
                                        + e.label + " -> " + formatCompactAddr(res.newAddr)
                                        + " (" + formatSignedHexDelta(s.oldAddr, res.newAddr) + ")";
                            }
                        } else {
                            if (e.anchorDrifted != res.drifted) {
                                e.anchorDrifted = res.drifted;
                                needFullRender = true;
                            }
                            e.mapped = res.mapped;
                            if (res.mapped && res.hasRaw) {
                                e.rawValue = res.raw;
                                e.hasRawValue = true;
                                e.value = formatEntryRawForDisplay(e, res.raw, s.type);
                            } else if (!res.mapped) {
                                e.value = "—";
                            }
                            updatedMap.put(e.address, e);
                        }
                    }
                    if (needFullRender) {
                        renderAddressTable();
                    } else {
                        refreshVisibleAddressValueViews(updatedMap);
                        updateAddressStatusHeader();
                    }
                    if (autoRelocToast != null) {
                        showFeedback(autoRelocToast);
                    }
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

    private static String freezeModeSymbol(int mode) {
        switch (mode) {
            case Native.FREEZE_GTE:
                return "≥";
            case Native.FREEZE_LTE:
                return "≤";
            case Native.FREEZE_EQ:
            default:
                return "=";
        }
    }

    private static String freezeModeDesc(int mode) {
        switch (mode) {
            case Native.FREEZE_GTE:
                return "只增不减";
            case Native.FREEZE_LTE:
                return "只减不增";
            case Native.FREEZE_EQ:
            default:
                return "锁死";
        }
    }

    private static int nextFreezeMode(int mode) {
        if (mode == Native.FREEZE_EQ) {
            return Native.FREEZE_GTE;
        }
        if (mode == Native.FREEZE_GTE) {
            return Native.FREEZE_LTE;
        }
        return Native.FREEZE_EQ;
    }

    private void cycleFreezeMode(final int idx) {
        if (idx < 0 || idx >= addressEntries.size()) {
            return;
        }
        final AddressEntry entry = addressEntries.get(idx);
        final long snapAddr = entry.address;
        if (isAddrProbing(snapAddr)) {
            showFeedback("该地址正在探测，请先取消探针");
            return;
        }
        if (freezeInFlightAddrs.contains(snapAddr)) {
            return;
        }
        final int type = typeCodeFromName(entry.type);
        final int oldMode = entry.freezeMode;
        final int newMode = nextFreezeMode(oldMode);
        if (unsignedMode && isUnsignedEligibleType(type) && newMode != Native.FREEZE_EQ) {
            entry.freezeMode = Native.FREEZE_EQ;
            renderAddressTable();
            showFeedback("无符号模式下冻结仅支持「=」锁死，如需只增不减/只减不增请关闭无符号开关");
            return;
        }
        entry.freezeMode = newMode;
        renderAddressTable();
        String modeHint = "冻结模式: " + freezeModeSymbol(newMode) + " " + freezeModeDesc(newMode);
        if (!entry.frozen) {
            showFeedback(modeHint);
            return;
        }
        final boolean isInt = isIntType(type);
        final boolean xorAct = entry.xorActive && isInt;
        final long xorKey = entry.xorKey;
        final long plainVal = entry.freezeIsInt
                ? entry.freezeLongValue
                : (xorAct ? RegionHelper.xorDecodeSigned(entry.rawValue, xorKey, type)
                : rawToSignedLong(entry.rawValue, type));
        final double floatVal = entry.freezeValue;
        freezeInFlightAddrs.add(snapAddr);

        boolean submitted = executeSafe(ioExecutor, () -> {
            int rc = 0;
            String err = null;
            try {
                rc = isInt
                        ? nativeFreezeExInt(snapAddr, type, plainVal, newMode, xorAct, xorKey)
                        : nativeFreezeExFloat(snapAddr, type, floatVal, newMode);
            } catch (UnsatisfiedLinkError ule) {
                err = "Native 库缺少增强冻结接口 (freezeEx)";
            } catch (Throwable t) {
                err = "切换冻结模式异常: " + t.getMessage();
            }
            final int finalRc = rc;
            final String finalErr = err;
            mainHandler.post(() -> {
                freezeInFlightAddrs.remove(snapAddr);
                boolean entryAlive = addressEntries.contains(entry) && entry.address == snapAddr;
                if (!entryAlive || !entry.frozen) {
                    if (finalRc == 1) {
                        unfreezeOrphanAsync(snapAddr);
                    }
                    renderAddressTable();
                    return;
                }
                if (finalErr != null) {
                    entry.freezeMode = oldMode;
                    renderAddressTable();
                    showFeedback(finalErr);
                } else if (finalRc == 1) {
                    renderAddressTable();
                    Log.i(Boot.TAG, "[ui] freeze_mode addr=" + formatAddr(snapAddr)
                            + " mode=" + newMode + " xor=" + xorAct);
                    showFeedback("已切换" + modeHint + " (" + formatAddr(snapAddr) + ")");
                } else {
                    entry.freezeMode = oldMode;
                    renderAddressTable();
                    showFeedback("冻结模式更新被拒");
                }
            });
        });
        if (!submitted) {
            freezeInFlightAddrs.remove(snapAddr);
            entry.freezeMode = oldMode;
            renderAddressTable();
            showFeedback("冻结模式切换任务提交失败");
        }
    }

    private void toggleFreezeEntry(final int idx) {
        if (idx < 0 || idx >= addressEntries.size()) {
            return;
        }
        final AddressEntry entry = addressEntries.get(idx);
        final long snapAddr = entry.address;
        if (isAddrProbing(snapAddr)) {
            showFeedback("该地址正在探测，请先取消探针");
            return;
        }
        if (freezeInFlightAddrs.contains(snapAddr)) {
            return;
        }
        final int type = typeCodeFromName(entry.type);
        final boolean targetFreeze = !entry.frozen;
        final int freezeModeSnap = entry.freezeMode;
        if (targetFreeze && unsignedMode && isUnsignedEligibleType(type) && freezeModeSnap != Native.FREEZE_EQ) {
            showFeedback("无符号模式下不支持 ≥/≤ 冻结，请切回「=」锁死或关闭无符号开关");
            return;
        }
        final boolean xorAct = entry.xorActive && isIntType(type);
        final long xorKey = entry.xorKey;
        final String addrStr = formatAddr(snapAddr);
        freezeInFlightAddrs.add(snapAddr);
        if (!targetFreeze) {
            liveFrozenTypeByAddr.remove(snapAddr);
            if (probePausedFreeze && probePausedFreezeAddr == snapAddr) {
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
                    freshRaw = Native.readRaw(snapAddr, type);
                    if (frozenIsInt) {
                        frozenLongVal = xorAct
                                ? RegionHelper.xorDecodeSigned(freshRaw, xorKey, type)
                                : rawToSignedLong(freshRaw, type);
                        frozenVal = (double) frozenLongVal;
                        rc = nativeFreezeExInt(snapAddr, type, frozenLongVal, freezeModeSnap, xorAct, xorKey);
                    } else {
                        frozenVal = rawToDouble(freshRaw, type);
                        rc = nativeFreezeExFloat(snapAddr, type, frozenVal, freezeModeSnap);
                    }
                } else {
                    rc = Native.unfreeze(snapAddr);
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
                    freezeInFlightAddrs.remove(snapAddr);
                    if (finalCount >= 0) {
                        nativeFrozenCountCache = finalCount;
                    }
                    if (finalErr != null) {
                        if (!targetFreeze && entry.frozen && entry.address == snapAddr) {
                            liveFrozenTypeByAddr.put(snapAddr, type);
                        }
                        Log.w(Boot.TAG, "[ui] freeze_err addr=" + addrStr + " err=" + finalErr);
                        showFeedback(finalErr);
                        renderAddressTable();
                        return;
                    }
                    // If entry was deleted OR relocated while freeze request was in flight, ensure native unfreeze!
                    if (!addressEntries.contains(entry) || entry.address != snapAddr) {
                        if (targetFreeze && finalRc == 1) {
                            unfreezeOrphanAsync(snapAddr);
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
                            entry.value = formatEntryRawForDisplay(entry, finalRaw, type);
                            liveFrozenTypeByAddr.put(snapAddr, type);
                            Log.i(Boot.TAG, "[ui] freeze_on addr=" + addrStr + " type=" + entry.type
                                    + " mode=" + freezeModeSnap + " xor=" + xorAct + " val=" + entry.value + " rc=1");
                            if (callbacks != null) {
                                callbacks.onFreezeToggled(entry, true);
                            }
                            renderAddressTable();
                            showFeedback("❄ 已冻结(" + freezeModeSymbol(freezeModeSnap) + freezeModeDesc(freezeModeSnap) + ") "
                                    + addrStr + " = " + entry.value);
                        } else {
                            Log.w(Boot.TAG, "[ui] freeze_rejected addr=" + addrStr + " type=" + entry.type);
                            renderAddressTable();
                            showFeedback("冻结被拒（地址不可写或类型非法）");
                        }
                    } else {
                        entry.frozen = false;
                        liveFrozenTypeByAddr.remove(snapAddr);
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
            freezeInFlightAddrs.remove(snapAddr);
            if (!targetFreeze && entry.frozen && entry.address == snapAddr) {
                liveFrozenTypeByAddr.put(snapAddr, type);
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
        relocateInFlightEntries.clear();
        closePointerPicker();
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
        relocateInFlightEntries.remove(removed);
        if (pointerPickerTargetEntry == removed) {
            closePointerPicker();
        }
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
                entry.value = formatEntryRawForDisplay(entry, entry.rawValue, typeCode);
            }
        }
        if (addressEmptyView != null) {
            addressEmptyView.setVisibility(addressEntries.isEmpty() ? VISIBLE : GONE);
        }
        if (addressAdapter != null) {
            addressAdapter.notifyDataSetChanged();
        }
    }

    /* =========================================================================
       v0.8.6 Anchor Fingerprint Anti-Relocation & 1-Level Pointer Binding
       ========================================================================= */

    private static final class AnchorCapture {
        final byte[] pre;
        final byte[] post;
        final long regionStart;
        final long regionEnd;

        AnchorCapture(byte[] pre, byte[] post, long regionStart, long regionEnd) {
            this.pre = pre;
            this.post = post;
            this.regionStart = regionStart;
            this.regionEnd = regionEnd;
        }

        boolean hasValidContext() {
            return hasValidAnchorBytes(pre, post);
        }
    }

    private static final class PointerCandidate {
        final long ptrAddr;
        final long offset;
        final String regionLabel;
        final boolean isStaticModule;

        PointerCandidate(long ptrAddr, long offset, String regionLabel, boolean isStaticModule) {
            this.ptrAddr = ptrAddr;
            this.offset = offset;
            this.regionLabel = regionLabel;
            this.isStaticModule = isStaticModule;
        }
    }

    private static int typeByteSize(int type) {
        switch (type) {
            case Native.T_I8:
                return 1;
            case Native.T_I16:
                return 2;
            case Native.T_I32:
            case Native.T_F32:
                return 4;
            case Native.T_I64:
            case Native.T_F64:
                return 8;
            default:
                return 4;
        }
    }

    private static boolean hasValidAnchorBytes(byte[] pre, byte[] post) {
        int preLen = (pre != null) ? pre.length : 0;
        int postLen = (post != null) ? post.length : 0;
        return (preLen + postLen) >= 4;
    }

    private static String formatSignedHexDelta(long oldAddr, long newAddr) {
        long delta = newAddr - oldAddr;
        if (delta >= 0L) {
            return "+0x" + Long.toHexString(delta).toUpperCase(Locale.US);
        }
        return "-0x" + Long.toHexString(-delta).toUpperCase(Locale.US);
    }

    private static String formatHexOffset(long offset) {
        return "+0x" + Long.toHexString(offset).toUpperCase(Locale.US);
    }

    private static byte[] readContextBytesBeforeOnIo(long addr) {
        int[] tryLens = {16, 8, 4};
        for (int len : tryLens) {
            if (ValueFormat.compareUnsignedLong(addr, len) < 0) {
                continue;
            }
            try {
                byte[] buf = Native.readBytes(addr - len, len);
                if (buf != null && buf.length == len) {
                    return buf;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static byte[] readContextBytesAfterOnIo(long afterAddr) {
        int[] tryLens = {16, 8, 4};
        for (int len : tryLens) {
            try {
                byte[] buf = Native.readBytes(afterAddr, len);
                if (buf != null && buf.length == len) {
                    return buf;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static AnchorCapture readAnchorBytesOnIo(long addr, int elemSize) {
        byte[] pre = readContextBytesBeforeOnIo(addr);
        long afterAddr = addr + elemSize;
        byte[] post = (ValueFormat.compareUnsignedLong(afterAddr, addr) >= 0)
                ? readContextBytesAfterOnIo(afterAddr) : null;
        long regStart = 0L;
        long regEnd = 0L;
        try {
            String line = Native.regionForAddr(addr);
            if (line != null && !line.isEmpty()) {
                RegionHelper.RegionInfo info = RegionHelper.parseLine(line);
                if (info != null) {
                    regStart = info.start;
                    regEnd = info.end;
                }
            }
        } catch (Throwable ignored) {
        }
        return new AnchorCapture(pre, post, regStart, regEnd);
    }

    private static boolean safeVerifyAnchorOnIo(long addr, int elemSize, byte[] pre, byte[] post) {
        if (!hasValidAnchorBytes(pre, post)) {
            return true;
        }
        try {
            return Native.verifyAnchor(addr, elemSize, pre, post);
        } catch (UnsatisfiedLinkError ignored) {
            return true;
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static long safeRelocateByAnchorOnIo(
            long oldAddr,
            int elemSize,
            byte[] pre,
            byte[] post,
            long expectedRaw,
            boolean hasExpected,
            long regStart,
            long regEnd
    ) {
        if (!hasValidAnchorBytes(pre, post)) {
            return 0L;
        }
        try {
            return Native.relocateByAnchor(oldAddr, elemSize, pre, post, expectedRaw, hasExpected, regStart, regEnd);
        } catch (UnsatisfiedLinkError ignored) {
            return 0L;
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private static long resolvePointerTargetOnIo(long ptrAddr, long ptrOffset) {
        if (ptrAddr == 0L) {
            return 0L;
        }
        try {
            if (!Native.isMapped(ptrAddr)) {
                return 0L;
            }
            byte[] rawBytes = Native.readBytes(ptrAddr, HOST_PTR_BYTES);
            if (rawBytes == null || rawBytes.length != HOST_PTR_BYTES) {
                return 0L;
            }
            long base = 0L;
            for (int i = 0; i < HOST_PTR_BYTES; i++) {
                base |= ((rawBytes[i] & 0xFFL) << (i * 8));
            }
            if (base == 0L) {
                return 0L;
            }
            long target = base + ptrOffset;
            if (ValueFormat.compareUnsignedLong(target, base) < 0) {
                return 0L;
            }
            if (!Native.isMapped(target)) {
                return 0L;
            }
            return target;
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private boolean rebindFreezeOnIo(
            long oldAddr,
            long newAddr,
            int type,
            boolean freezeIsInt,
            long freezeLongValue,
            double freezeValue,
            int freezeMode,
            boolean xorActive,
            long xorKey,
            long fallbackRaw
    ) {
        try {
            Native.unfreeze(oldAddr);
        } catch (Throwable ignored) {
        }
        try {
            int rc;
            if (isIntType(type)) {
                long plainTarget = freezeIsInt
                        ? freezeLongValue
                        : (xorActive
                        ? RegionHelper.xorDecodeSigned(fallbackRaw, xorKey, type)
                        : rawToSignedLong(fallbackRaw, type));
                rc = nativeFreezeExInt(newAddr, type, plainTarget, freezeMode, xorActive, xorKey);
            } else {
                rc = nativeFreezeExFloat(newAddr, type, freezeValue, freezeMode);
            }
            return rc == 1;
        } catch (Throwable t) {
            Log.w(Boot.TAG, "[ui] rebindFreeze error: " + t.getMessage());
            return false;
        }
    }

    private void applyRelocatedEntryOnMain(
            AddressEntry entry,
            long oldAddr,
            long newAddr,
            int type,
            boolean wasFrozen,
            boolean reboundFrozen,
            long freshRaw,
            boolean hasFreshRaw,
            AnchorCapture freshAnchor
    ) {
        entry.address = newAddr;
        liveFrozenTypeByAddr.remove(oldAddr);
        if (entry.frozen) {
            if (reboundFrozen) {
                liveFrozenTypeByAddr.put(newAddr, type);
            } else if (wasFrozen) {
                entry.frozen = false;
            }
        }
        if (hasPendingDelete && pendingDeleteAddress == oldAddr) {
            pendingDeleteAddress = newAddr;
        }
        if (probePausedFreeze && probePausedFreezeAddr == oldAddr) {
            probePausedFreezeAddr = newAddr;
        }
        entry.mapped = true;
        if (hasFreshRaw) {
            entry.rawValue = freshRaw;
            entry.hasRawValue = true;
            entry.value = formatEntryRawForDisplay(entry, freshRaw, type);
        }
        if (freshAnchor != null && freshAnchor.hasValidContext()) {
            entry.anchorPre = freshAnchor.pre;
            entry.anchorPost = freshAnchor.post;
            entry.anchorRegionStart = freshAnchor.regionStart;
            entry.anchorRegionEnd = freshAnchor.regionEnd;
        }
        entry.anchorDrifted = false;
        if (inputTarget == InputTarget.ADDRESS_VALUE
                && editingAddressIndex >= 0
                && editingAddressIndex < addressEntries.size()
                && addressEntries.get(editingAddressIndex) == entry) {
            refreshInputDisplay();
        }
    }

    private void captureAnchorForEntryAsync(final AddressEntry entry) {
        if (entry == null) {
            return;
        }
        final long targetAddr = entry.address;
        final int elemSize = typeByteSize(typeCodeFromName(entry.type));
        executeSafe(ioExecutor, () -> {
            AnchorCapture cap = readAnchorBytesOnIo(targetAddr, elemSize);
            mainHandler.post(() -> {
                if (!addressEntries.contains(entry) || entry.address != targetAddr) {
                    return;
                }
                if (cap.hasValidContext()) {
                    entry.anchorPre = cap.pre;
                    entry.anchorPost = cap.post;
                    entry.anchorRegionStart = cap.regionStart;
                    entry.anchorRegionEnd = cap.regionEnd;
                    entry.anchorDrifted = false;
                    Log.i(Boot.TAG, "[ui] anchor_captured addr=" + formatAddr(targetAddr)
                            + " pre=" + (cap.pre != null ? cap.pre.length : 0)
                            + " post=" + (cap.post != null ? cap.post.length : 0)
                            + " region=" + formatAddr(cap.regionStart) + "-" + formatAddr(cap.regionEnd));
                }
            });
        });
    }

    private void triggerRelocateAddressEntry(final int idx) {
        if (idx < 0 || idx >= addressEntries.size()) {
            return;
        }
        final AddressEntry entry = addressEntries.get(idx);
        if (isAddrProbing(entry.address)) {
            showFeedback("该地址正在探测，请先取消探针");
            return;
        }
        if (relocateInFlightEntries.contains(entry)) {
            return;
        }
        final long oldAddr = entry.address;
        final int type = typeCodeFromName(entry.type);
        final int elemSize = typeByteSize(type);
        final byte[] pre = entry.anchorPre;
        final byte[] post = entry.anchorPost;
        final boolean hasAnchor = hasValidAnchorBytes(pre, post);
        final long expectedRaw = entry.rawValue;
        final boolean hasExpected = entry.hasRawValue;
        final long regStart = entry.anchorRegionStart;
        final long regEnd = entry.anchorRegionEnd;
        final boolean ptrBound = entry.pointerBound;
        final long ptrAddr = entry.pointerAddr;
        final long ptrOffset = entry.pointerOffset;
        final boolean wasFrozen = entry.frozen;
        final int freezeMode = entry.freezeMode;
        final boolean freezeIsInt = entry.freezeIsInt;
        final long freezeLongVal = entry.freezeLongValue;
        final double freezeVal = entry.freezeValue;
        final boolean xorAct = entry.xorActive && isIntType(type);
        final long xorKey = entry.xorKey;

        if (!hasAnchor && !ptrBound) {
            captureAnchorForEntryAsync(entry);
            showFeedback("尚未采集上下文指纹，已立即采集当前锚点");
            return;
        }

        relocateInFlightEntries.add(entry);
        setStatusText("正在追址 " + formatCompactAddr(oldAddr) + "...");
        boolean submitted = executeSafe(ioExecutor, () -> {
            long newAddr = 0L;
            boolean byPtr = false;
            boolean reboundFrozen = false;
            long freshRaw = 0L;
            boolean hasFreshRaw = false;
            AnchorCapture freshAnchor = null;
            int countAfter = -1;
            String err = null;
            try {
                if (ptrBound) {
                    long ptrTarget = resolvePointerTargetOnIo(ptrAddr, ptrOffset);
                    if (ptrTarget != 0L && ptrTarget != oldAddr) {
                        newAddr = ptrTarget;
                        byPtr = true;
                    } else if (ptrTarget == oldAddr && (!hasAnchor || safeVerifyAnchorOnIo(oldAddr, elemSize, pre, post))) {
                        newAddr = oldAddr;
                        byPtr = true;
                    }
                }
                if (newAddr == 0L && hasAnchor) {
                    newAddr = Native.relocateByAnchor(
                            oldAddr, elemSize, pre, post, expectedRaw, hasExpected, regStart, regEnd
                    );
                }
                if (newAddr != 0L && newAddr != oldAddr) {
                    if (wasFrozen) {
                        reboundFrozen = rebindFreezeOnIo(
                                oldAddr, newAddr, type, freezeIsInt, freezeLongVal,
                                freezeVal, freezeMode, xorAct, xorKey, expectedRaw
                        );
                        try {
                            countAfter = Native.frozenCount();
                        } catch (Throwable ignored) {
                        }
                    }
                    try {
                        freshRaw = Native.readRaw(newAddr, type);
                        hasFreshRaw = true;
                    } catch (Throwable ignored) {
                    }
                    freshAnchor = readAnchorBytesOnIo(newAddr, elemSize);
                } else if (newAddr == oldAddr) {
                    try {
                        if (Native.isMapped(oldAddr)) {
                            freshRaw = Native.readRaw(oldAddr, type);
                            hasFreshRaw = true;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            } catch (UnsatisfiedLinkError ule) {
                err = "Native 库缺少 relocateByAnchor 接口";
            } catch (Throwable t) {
                err = "追址异常: " + t.getMessage();
            } finally {
                final long fNewAddr = newAddr;
                final boolean fByPtr = byPtr;
                final boolean fReboundFrozen = reboundFrozen;
                final long fFreshRaw = freshRaw;
                final boolean fHasFreshRaw = hasFreshRaw;
                final AnchorCapture fFreshAnchor = freshAnchor;
                final int fCountAfter = countAfter;
                final String fErr = err;
                mainHandler.post(() -> {
                    relocateInFlightEntries.remove(entry);
                    if (fCountAfter >= 0) {
                        nativeFrozenCountCache = fCountAfter;
                    }
                    if (!addressEntries.contains(entry) || entry.address != oldAddr) {
                        if (fNewAddr != 0L && fNewAddr != oldAddr && fReboundFrozen) {
                            unfreezeOrphanAsync(fNewAddr);
                        }
                        return;
                    }
                    if (fErr != null) {
                        setStatusText("就绪");
                        showFeedback(fErr);
                        return;
                    }
                    if (fNewAddr != 0L && fNewAddr != oldAddr) {
                        boolean effectiveRebound = fReboundFrozen;
                        if (fReboundFrozen && !entry.frozen) {
                            unfreezeOrphanAsync(fNewAddr);
                            effectiveRebound = false;
                        }
                        applyRelocatedEntryOnMain(
                                entry, oldAddr, fNewAddr, type,
                                wasFrozen, effectiveRebound, fFreshRaw, fHasFreshRaw, fFreshAnchor
                        );
                        renderAddressTable();
                        String deltaStr = formatSignedHexDelta(oldAddr, fNewAddr);
                        setStatusText("已追回 " + formatCompactAddr(fNewAddr) + " (" + deltaStr + ")");
                        Log.i(Boot.TAG, "[ui] manual_relocate old=" + formatAddr(oldAddr)
                                + " new=" + formatAddr(fNewAddr) + " delta=" + deltaStr + " byPtr=" + fByPtr);
                        showFeedback((fByPtr ? "已按指针追回地址: " : "已追回搬家地址: ")
                                + formatAddr(fNewAddr) + " (偏移 " + deltaStr + ")");
                    } else if (fNewAddr == oldAddr) {
                        entry.anchorDrifted = false;
                        if (fHasFreshRaw) {
                            entry.rawValue = fFreshRaw;
                            entry.hasRawValue = true;
                            entry.mapped = true;
                            entry.value = formatEntryRawForDisplay(entry, fFreshRaw, type);
                        }
                        renderAddressTable();
                        setStatusText("地址完好");
                        showFeedback("地址上下文完好，未发生搬家");
                    } else {
                        entry.anchorDrifted = true;
                        renderAddressTable();
                        setStatusText("未找到搬家位置");
                        showFeedback("未找到高置信搬家位置（可能已释放或周围数据变化过大）");
                    }
                });
            }
        });
        if (!submitted) {
            relocateInFlightEntries.remove(entry);
            showFeedback("追址任务提交失败");
        }
    }

    private FrameLayout buildPointerPickerOverlay(Context ctx) {
        FrameLayout scrim = new FrameLayout(ctx);
        scrim.setBackgroundColor(0xCC06090F);
        scrim.setClickable(true);
        scrim.setFocusable(false);
        scrim.setOnClickListener(v -> closePointerPicker());

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(VERTICAL);
        card.setClickable(true);
        card.setFocusable(false);
        card.setBackground(UiStyle.roundedRect(ctx, UiStyle.BG_PANEL, UiStyle.XOR_CYAN, 1.2f, 10f));
        int pad = UiStyle.dpInt(ctx, 10f);
        card.setPadding(pad, pad, pad, pad);

        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams hLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        hLp.bottomMargin = UiStyle.dpInt(ctx, 6f);
        card.addView(header, hLp);

        TextView title = new TextView(ctx);
        title.setText("1 级指针扫描 · 绑定动态地址");
        title.setTextColor(UiStyle.TEXT_PRIMARY);
        title.setTypeface(null, Typeface.BOLD);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(title, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView rescanBtn = UiStyle.makeButton(
                ctx, "重扫", UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED,
                UiStyle.BORDER_SUBTLE, UiStyle.TEXT_SECONDARY, 11f, 5f
        );
        rescanBtn.setMinHeight(UiStyle.dpInt(ctx, 36f));
        rescanBtn.setPadding(UiStyle.dpInt(ctx, 10f), UiStyle.dpInt(ctx, 4f),
                UiStyle.dpInt(ctx, 10f), UiStyle.dpInt(ctx, 4f));
        rescanBtn.setOnClickListener(v -> {
            if (pointerPickerTargetEntry != null && addressEntries.contains(pointerPickerTargetEntry)) {
                loadPointerCandidatesAsync(pointerPickerTargetEntry);
            }
        });
        LayoutParams rLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        rLp.leftMargin = UiStyle.dpInt(ctx, 6f);
        header.addView(rescanBtn, rLp);

        TextView closeBtnOverlay = UiStyle.makeButton(
                ctx, "×", UiStyle.DANGER_BG, UiStyle.DANGER_PRESSED,
                UiStyle.DANGER, UiStyle.TEXT_PRIMARY, 14f, 5f
        );
        closeBtnOverlay.setMinHeight(UiStyle.dpInt(ctx, 36f));
        closeBtnOverlay.setMinWidth(UiStyle.dpInt(ctx, 36f));
        closeBtnOverlay.setOnClickListener(v -> closePointerPicker());
        LayoutParams cLp = new LayoutParams(UiStyle.dpInt(ctx, 36f), LayoutParams.WRAP_CONTENT);
        cLp.leftMargin = UiStyle.dpInt(ctx, 6f);
        header.addView(closeBtnOverlay, cLp);

        pointerPickerSummaryTv = new TextView(ctx);
        pointerPickerSummaryTv.setTextColor(UiStyle.XOR_CYAN);
        pointerPickerSummaryTv.setTypeface(Typeface.MONOSPACE);
        pointerPickerSummaryTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        pointerPickerSummaryTv.setSingleLine(true);
        pointerPickerSummaryTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        LayoutParams sumLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        sumLp.bottomMargin = UiStyle.dpInt(ctx, 5f);
        card.addView(pointerPickerSummaryTv, sumLp);

        pointerPickerScroll = new ScrollView(ctx);
        pointerPickerScroll.setBackground(UiStyle.roundedRect(ctx, UiStyle.BG_INPUT, UiStyle.BORDER_SUBTLE, 1f, 6f));
        int sPad = UiStyle.dpInt(ctx, 6f);
        pointerPickerScroll.setPadding(sPad, sPad, sPad, sPad);
        pointerPickerContentBox = new LinearLayout(ctx);
        pointerPickerContentBox.setOrientation(VERTICAL);
        pointerPickerScroll.addView(pointerPickerContentBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        card.addView(pointerPickerScroll, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        );
        int margin = UiStyle.dpInt(ctx, 10f);
        cardLp.setMargins(margin, margin, margin, margin);
        scrim.addView(card, cardLp);
        return scrim;
    }

    private void openPointerPicker(int idx) {
        if (pointerPickerOverlay == null || idx < 0 || idx >= addressEntries.size()) {
            return;
        }
        AddressEntry entry = addressEntries.get(idx);
        closeAllOverlays();
        keypadVisible = false;
        updateKeypadVisibility();
        pointerPickerTargetEntry = entry;
        pointerPickerSummaryTv.setText("目标: " + entry.label + " · " + formatAddr(entry.address) + " (最大偏移 0x1000)");
        pointerPickerOverlay.setVisibility(VISIBLE);
        if (pointerPickerScroll != null) {
            pointerPickerScroll.scrollTo(0, 0);
        }
        loadPointerCandidatesAsync(entry);
    }

    private void closePointerPicker() {
        if (pointerPickerOverlay != null && pointerPickerOverlay.getVisibility() != GONE) {
            pointerPickerOverlay.setVisibility(GONE);
        }
        pointerPickerTargetEntry = null;
    }

    private void loadPointerCandidatesAsync(final AddressEntry entry) {
        if (pointerPickerContentBox == null || entry == null) {
            return;
        }
        final int gen = ++pointerPickerGen;
        final long targetAddr = entry.address;
        pointerPickerSummaryTv.setText("目标: " + entry.label + " · " + formatAddr(targetAddr) + " (最大偏移 0x1000)");
        pointerPickerContentBox.removeAllViews();

        TextView loading = new TextView(getContext());
        loading.setText("正在扫描指向 " + formatAddr(targetAddr) + " 的 1 级指针...");
        loading.setTextColor(UiStyle.TEXT_MUTED);
        loading.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        loading.setGravity(Gravity.CENTER);
        loading.setPadding(UiStyle.dpInt(getContext(), 12f), UiStyle.dpInt(getContext(), 20f),
                UiStyle.dpInt(getContext(), 12f), UiStyle.dpInt(getContext(), 20f));
        pointerPickerContentBox.addView(loading, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        boolean submitted = executeSafe(ioExecutor, () -> {
            long[] pairs = null;
            String err = null;
            try {
                pairs = Native.scanPointersTo(targetAddr, 4096, 32);
            } catch (UnsatisfiedLinkError ule) {
                err = "Native 库缺少 scanPointersTo 接口";
            } catch (Throwable t) {
                err = "1 级指针扫描异常: " + t.getMessage();
            }
            List<PointerCandidate> candidates = new ArrayList<>();
            if (err == null && pairs != null && pairs.length >= 2) {
                int count = pairs.length / 2;
                for (int i = 0; i < count; i++) {
                    long pAddr = pairs[i * 2];
                    long off = pairs[i * 2 + 1];
                    String regLabel = "[匿名/堆]";
                    boolean isStaticMod = false;
                    try {
                        String line = Native.regionForAddr(pAddr);
                        if (line != null && !line.isEmpty()) {
                            RegionHelper.RegionInfo info = RegionHelper.parseLine(line);
                            if (info != null && info.name != null && !info.name.isEmpty()) {
                                String nm = info.name;
                                int slash = nm.lastIndexOf('/');
                                regLabel = (slash >= 0 && slash < nm.length() - 1) ? nm.substring(slash + 1) : nm;
                                String lower = nm.toLowerCase(Locale.US);
                                isStaticMod = lower.endsWith(".so") || lower.contains("libil2cpp") || lower.contains("libunity");
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    candidates.add(new PointerCandidate(pAddr, off, regLabel, isStaticMod));
                }
            }
            final List<PointerCandidate> fCands = candidates;
            final String fErr = err;
            mainHandler.post(() -> {
                if (gen != pointerPickerGen || pointerPickerContentBox == null || pointerPickerTargetEntry != entry) {
                    return;
                }
                renderPointerPicker(entry, targetAddr, fCands, fErr);
            });
        });
        if (!submitted) {
            renderPointerPicker(entry, targetAddr, Collections.emptyList(), "扫描任务提交失败");
        }
    }

    private void renderPointerPicker(
            final AddressEntry entry,
            final long targetAddr,
            List<PointerCandidate> candidates,
            String err
    ) {
        Context ctx = getContext();
        pointerPickerContentBox.removeAllViews();

        // Current binding status card (if already bound)
        if (entry.pointerBound) {
            LinearLayout boundBox = new LinearLayout(ctx);
            boundBox.setOrientation(VERTICAL);
            boundBox.setBackground(UiStyle.roundedRect(ctx, UiStyle.XOR_BG, UiStyle.XOR_CYAN, 1.1f, 6f));
            int p = UiStyle.dpInt(ctx, 8f);
            boundBox.setPadding(p, p, p, p);

            TextView boundTitle = new TextView(ctx);
            boundTitle.setText("当前已绑定 1 级指针");
            boundTitle.setTextColor(UiStyle.XOR_CYAN);
            boundTitle.setTypeface(null, Typeface.BOLD);
            boundTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            boundBox.addView(boundTitle, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

            TextView boundExpr = new TextView(ctx);
            boundExpr.setText("*[" + formatAddr(entry.pointerAddr) + "] " + formatHexOffset(entry.pointerOffset)
                    + " -> " + formatCompactAddr(entry.address));
            boundExpr.setTextColor(UiStyle.TEXT_PRIMARY);
            boundExpr.setTypeface(Typeface.MONOSPACE);
            boundExpr.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
            LayoutParams beLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            beLp.topMargin = UiStyle.dpInt(ctx, 2f);
            beLp.bottomMargin = UiStyle.dpInt(ctx, 6f);
            boundBox.addView(boundExpr, beLp);

            LinearLayout btnRow = new LinearLayout(ctx);
            btnRow.setOrientation(HORIZONTAL);
            TextView followNowBtn = UiStyle.makeButton(
                    ctx, "立即按指针追址", UiStyle.SCOPE_BG, UiStyle.SCOPE_PRESSED,
                    UiStyle.SCOPE_EMERALD, UiStyle.SCOPE_EMERALD, 11f, 5f
            );
            followNowBtn.setMinHeight(UiStyle.dpInt(ctx, 34f));
            followNowBtn.setOnClickListener(v -> {
                int idx = addressEntries.indexOf(entry);
                closePointerPicker();
                if (idx >= 0) {
                    triggerRelocateAddressEntry(idx);
                }
            });
            btnRow.addView(followNowBtn, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.2f));

            TextView unbindBtn = UiStyle.makeButton(
                    ctx, "解绑指针", UiStyle.DANGER_BG, UiStyle.DANGER_PRESSED,
                    UiStyle.DANGER, UiStyle.TEXT_PRIMARY, 11f, 5f
            );
            unbindBtn.setMinHeight(UiStyle.dpInt(ctx, 34f));
            unbindBtn.setOnClickListener(v -> {
                entry.pointerBound = false;
                entry.pointerAddr = 0L;
                entry.pointerOffset = 0L;
                renderAddressTable();
                closePointerPicker();
                showFeedback("已解除 1 级指针绑定: " + entry.label);
            });
            LayoutParams ubLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
            ubLp.leftMargin = UiStyle.dpInt(ctx, 6f);
            btnRow.addView(unbindBtn, ubLp);
            boundBox.addView(btnRow, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

            LayoutParams bbLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            bbLp.bottomMargin = UiStyle.dpInt(ctx, 8f);
            pointerPickerContentBox.addView(boundBox, bbLp);
        }

        if (err != null && !err.isEmpty()) {
            TextView warn = new TextView(ctx);
            warn.setText(err);
            warn.setTextColor(UiStyle.HEX_AMBER);
            warn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            warn.setPadding(UiStyle.dpInt(ctx, 4f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 4f), UiStyle.dpInt(ctx, 6f));
            pointerPickerContentBox.addView(warn, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
            return;
        }

        TextView secTv = new TextView(ctx);
        secTv.setText("候选 1 级指针 (共 " + candidates.size() + " 条 · 点选即绑定)");
        secTv.setTextColor(UiStyle.ACCENT);
        secTv.setTypeface(null, Typeface.BOLD);
        secTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        LayoutParams sLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        sLp.bottomMargin = UiStyle.dpInt(ctx, 5f);
        pointerPickerContentBox.addView(secTv, sLp);

        if (candidates.isEmpty()) {
            TextView empty = new TextView(ctx);
            empty.setText("未找到指向 " + formatAddr(targetAddr)
                    + " 的 1 级指针（0 ~ +0x1000）。\n提示：GBA/PS1/NDS 等模拟器游戏请直接点地址表的「追址」按钮（邻域指纹防搬家）。");
            empty.setTextColor(UiStyle.TEXT_MUTED);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            empty.setPadding(UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 10f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 10f));
            pointerPickerContentBox.addView(empty, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
            return;
        }

        for (final PointerCandidate c : candidates) {
            boolean selected = entry.pointerBound && entry.pointerAddr == c.ptrAddr && entry.pointerOffset == c.offset;
            String titleStr = "*[" + formatAddr(c.ptrAddr) + "] " + formatHexOffset(c.offset);
            String subStr = c.regionLabel + "  ->  " + formatCompactAddr(targetAddr)
                    + (c.isStaticModule ? "  [静态模块优先]" : "");
            addScopeOptionCard(
                    ctx,
                    pointerPickerContentBox,
                    titleStr,
                    subStr,
                    selected,
                    c.isStaticModule,
                    v -> {
                        entry.pointerBound = true;
                        entry.pointerAddr = c.ptrAddr;
                        entry.pointerOffset = c.offset;
                        entry.anchorDrifted = false;
                        closePointerPicker();
                        renderAddressTable();
                        Log.i(Boot.TAG, "[ui] pointer_bound label=" + entry.label
                                + " ptr=" + formatAddr(c.ptrAddr) + " off=" + formatHexOffset(c.offset));
                        showFeedback("已绑定 1 级指针: *[" + formatCompactAddr(c.ptrAddr) + "] " + formatHexOffset(c.offset));
                    }
            );
        }
    }

    /* =========================================================================
       v0.8.6 Wave 2: Group / String Search, Batch Edit / Bisect, & CT Table
       ========================================================================= */

    private String readClipboardText() {
        try {
            ClipboardManager cm = (ClipboardManager) getContext().getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip()) {
                ClipData clip = cm.getPrimaryClip();
                if (clip != null && clip.getItemCount() > 0) {
                    CharSequence cs = clip.getItemAt(0).coerceToText(getContext());
                    return cs != null ? cs.toString() : "";
                }
            }
        } catch (Throwable t) {
            Log.w(Boot.TAG, "[ui] readClipboard error: " + t.getMessage());
        }
        return "";
    }

    private boolean writeClipboardText(String label, String text) {
        try {
            ClipboardManager cm = (ClipboardManager) getContext().getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText(label, text != null ? text : ""));
                return true;
            }
        } catch (Throwable t) {
            Log.w(Boot.TAG, "[ui] writeClipboard error: " + t.getMessage());
        }
        return false;
    }

    private EditText makeOverlayEditText(Context ctx, String hint, int maxLines) {
        EditText et = new EditText(ctx);
        et.setHint(hint);
        et.setHintTextColor(UiStyle.TEXT_MUTED);
        et.setTextColor(UiStyle.TEXT_PRIMARY);
        et.setTypeface(Typeface.MONOSPACE);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        et.setBackground(UiStyle.roundedRect(ctx, UiStyle.BG_INPUT, UiStyle.ACCENT, 1f, 6f));
        int pH = UiStyle.dpInt(ctx, 8f);
        int pV = UiStyle.dpInt(ctx, 6f);
        et.setPadding(pH, pV, pH, pV);
        et.setSingleLine(maxLines <= 1);
        if (maxLines > 1) {
            et.setMaxLines(maxLines);
            et.setGravity(Gravity.TOP | Gravity.START);
        } else {
            et.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        }
        et.setMinHeight(UiStyle.dpInt(ctx, maxLines > 1 ? 56f : 40f));
        return et;
    }

    /* ---------- 1. Group / String Search Overlay ---------- */

    private FrameLayout buildTextSearchOverlay(Context ctx) {
        FrameLayout scrim = new FrameLayout(ctx);
        scrim.setBackgroundColor(0xCC06090F);
        scrim.setClickable(true);
        scrim.setFocusable(false);
        scrim.setOnClickListener(v -> closeTextSearchOverlay());

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(VERTICAL);
        card.setClickable(true);
        card.setFocusable(false);
        card.setBackground(UiStyle.roundedRect(ctx, UiStyle.BG_PANEL, UiStyle.HEX_AMBER, 1.2f, 10f));
        int pad = UiStyle.dpInt(ctx, 10f);
        card.setPadding(pad, pad, pad, pad);

        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams hLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        hLp.bottomMargin = UiStyle.dpInt(ctx, 6f);
        card.addView(header, hLp);

        textSearchTitleTv = new TextView(ctx);
        textSearchTitleTv.setText("组合搜索 (Group)");
        textSearchTitleTv.setTextColor(UiStyle.TEXT_PRIMARY);
        textSearchTitleTv.setTypeface(null, Typeface.BOLD);
        textSearchTitleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        textSearchTitleTv.setSingleLine(true);
        header.addView(textSearchTitleTv, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView closeBtnOverlay = UiStyle.makeButton(
                ctx, "×", UiStyle.DANGER_BG, UiStyle.DANGER_PRESSED,
                UiStyle.DANGER, UiStyle.TEXT_PRIMARY, 14f, 5f
        );
        closeBtnOverlay.setMinHeight(UiStyle.dpInt(ctx, 36f));
        closeBtnOverlay.setMinWidth(UiStyle.dpInt(ctx, 36f));
        closeBtnOverlay.setOnClickListener(v -> closeTextSearchOverlay());
        header.addView(closeBtnOverlay, new LayoutParams(UiStyle.dpInt(ctx, 36f), LayoutParams.WRAP_CONTENT));

        ScrollView scroll = new ScrollView(ctx);
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(VERTICAL);
        scroll.addView(body, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        card.addView(scroll, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        textSearchHintTv = new TextView(ctx);
        textSearchHintTv.setTextColor(UiStyle.TEXT_SECONDARY);
        textSearchHintTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        LayoutParams hintLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        hintLp.bottomMargin = UiStyle.dpInt(ctx, 5f);
        body.addView(textSearchHintTv, hintLp);

        // Charset 3-pill selector (visible only for Str)
        textSearchCharsetBar = new LinearLayout(ctx);
        textSearchCharsetBar.setOrientation(HORIZONTAL);
        textSearchCharsetBar.setGravity(Gravity.CENTER_VERTICAL);
        String[] csLabels = {"UTF-8", "UTF-16LE", "UTF-16BE"};
        for (int i = 0; i < 3; i++) {
            final int csIdx = i;
            TextView btn = new TextView(ctx);
            btn.setText(csLabels[i]);
            btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            btn.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
            btn.setGravity(Gravity.CENTER);
            btn.setSingleLine(true);
            btn.setClickable(true);
            btn.setFocusable(false);
            btn.setMinHeight(UiStyle.dpInt(ctx, 34f));
            btn.setOnClickListener(v -> {
                stringSearchCharset = csIdx;
                syncTextSearchCharsetTabs();
                updateTextSearchPreview();
                syncSearchControlsState();
            });
            LayoutParams cLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) cLp.leftMargin = UiStyle.dpInt(ctx, 5f);
            textSearchCharsetBar.addView(btn, cLp);
            textSearchCharsetBtns[i] = btn;
        }
        LayoutParams csLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        csLp.bottomMargin = UiStyle.dpInt(ctx, 6f);
        body.addView(textSearchCharsetBar, csLp);

        // EditText input
        textSearchEditText = makeOverlayEditText(ctx, "", 3);
        textSearchEditText.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                if (textSearchUpdatingEdit) return;
                String txt = s != null ? s.toString() : "";
                if (textSearchForString) {
                    stringSearchText = txt;
                } else {
                    groupSearchExpr = txt;
                }
                updateTextSearchPreview();
                refreshInputDisplay();
            }
        });
        LayoutParams etLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        etLp.bottomMargin = UiStyle.dpInt(ctx, 6f);
        body.addView(textSearchEditText, etLp);

        // Paste / Clear row
        LinearLayout clipRow = new LinearLayout(ctx);
        clipRow.setOrientation(HORIZONTAL);
        TextView pasteBtn = UiStyle.makeButton(
                ctx, "粘贴剪贴板", UiStyle.ACCENT_BG, UiStyle.ACCENT_BG_PRESSED,
                UiStyle.ACCENT, UiStyle.TEXT_PRIMARY, 11f, 5f
        );
        pasteBtn.setMinHeight(UiStyle.dpInt(ctx, 36f));
        pasteBtn.setOnClickListener(v -> {
            String clip = readClipboardText();
            if (clip.isEmpty()) {
                showFeedback("剪贴板为空");
                return;
            }
            textSearchEditText.setText(clip);
            textSearchEditText.setSelection(clip.length());
            showFeedback("已粘贴剪贴板内容");
        });
        clipRow.addView(pasteBtn, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.3f));

        TextView clearBtn = UiStyle.makeButton(
                ctx, "清空", UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED,
                UiStyle.BORDER_SUBTLE, UiStyle.TEXT_SECONDARY, 11f, 5f
        );
        clearBtn.setMinHeight(UiStyle.dpInt(ctx, 36f));
        clearBtn.setOnClickListener(v -> textSearchEditText.setText(""));
        LayoutParams clLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.7f);
        clLp.leftMargin = UiStyle.dpInt(ctx, 6f);
        clipRow.addView(clearBtn, clLp);
        LayoutParams crLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        crLp.bottomMargin = UiStyle.dpInt(ctx, 6f);
        body.addView(clipRow, crLp);

        // Quick token insert row (Group mode only)
        HorizontalScrollView tokenScroll = new HorizontalScrollView(ctx);
        tokenScroll.setHorizontalScrollBarEnabled(false);
        textSearchQuickTokenBar = new LinearLayout(ctx);
        textSearchQuickTokenBar.setOrientation(HORIZONTAL);
        String[] quickTokens = {"u16:", "i32:", "f32:", "??2 ", "??4 ", "示例:u16"};
        for (int i = 0; i < quickTokens.length; i++) {
            final String tok = quickTokens[i];
            TextView tBtn = UiStyle.makeButton(
                    ctx, tok.trim(), UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED,
                    UiStyle.BORDER_SUBTLE, UiStyle.TEXT_SECONDARY, 10.5f, 4f
            );
            tBtn.setTypeface(Typeface.MONOSPACE);
            tBtn.setMinHeight(UiStyle.dpInt(ctx, 32f));
            tBtn.setPadding(UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 3f),
                    UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 3f));
            tBtn.setOnClickListener(v -> {
                if ("示例:u16".equals(tok)) {
                    String demo = "u16:14 u16:7";
                    textSearchEditText.setText(demo);
                    textSearchEditText.setSelection(demo.length());
                } else {
                    String cur = textSearchEditText.getText() != null ? textSearchEditText.getText().toString() : "";
                    String prefix = (!cur.isEmpty() && !cur.endsWith(" ") && !cur.endsWith(";")) ? " " : "";
                    String next = cur + prefix + tok;
                    textSearchEditText.setText(next);
                    textSearchEditText.setSelection(next.length());
                }
            });
            LayoutParams tLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            if (i > 0) tLp.leftMargin = UiStyle.dpInt(ctx, 4f);
            textSearchQuickTokenBar.addView(tBtn, tLp);
        }
        tokenScroll.addView(textSearchQuickTokenBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LayoutParams tsLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        tsLp.bottomMargin = UiStyle.dpInt(ctx, 6f);
        body.addView(tokenScroll, tsLp);

        // Live parsed pattern preview
        textSearchPreviewTv = new TextView(ctx);
        textSearchPreviewTv.setTypeface(Typeface.MONOSPACE);
        textSearchPreviewTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        textSearchPreviewTv.setTextColor(UiStyle.TEXT_MUTED);
        textSearchPreviewTv.setBackground(UiStyle.roundedRect(ctx, UiStyle.BG_INPUT, UiStyle.BORDER_SUBTLE, 0.8f, 5f));
        textSearchPreviewTv.setPadding(UiStyle.dpInt(ctx, 7f), UiStyle.dpInt(ctx, 5f),
                UiStyle.dpInt(ctx, 7f), UiStyle.dpInt(ctx, 5f));
        LayoutParams pvLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        pvLp.bottomMargin = UiStyle.dpInt(ctx, 8f);
        body.addView(textSearchPreviewTv, pvLp);

        // Bottom actions: [确定] + [立即首次扫描]
        LinearLayout footRow = new LinearLayout(ctx);
        footRow.setOrientation(HORIZONTAL);
        TextView saveBtn = UiStyle.makeButton(
                ctx, "保存关闭", UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED,
                UiStyle.BORDER_SUBTLE, UiStyle.TEXT_PRIMARY, 11.5f, 6f
        );
        saveBtn.setMinHeight(UiStyle.dpInt(ctx, 40f));
        saveBtn.setOnClickListener(v -> closeTextSearchOverlay());
        footRow.addView(saveBtn, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.85f));

        TextView scanNowBtn = UiStyle.makeButton(
                ctx, "立即首次扫描", UiStyle.SUCCESS_BG, UiStyle.SUCCESS_PRESSED,
                UiStyle.SUCCESS, UiStyle.TEXT_PRIMARY, 11.5f, 6f
        );
        scanNowBtn.setTypeface(null, Typeface.BOLD);
        scanNowBtn.setMinHeight(UiStyle.dpInt(ctx, 40f));
        scanNowBtn.setOnClickListener(v -> {
            closeTextSearchOverlay();
            if (textSearchForString) {
                triggerFirstStringScan();
            } else {
                triggerFirstGroupScan();
            }
        });
        LayoutParams snLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.35f);
        snLp.leftMargin = UiStyle.dpInt(ctx, 6f);
        footRow.addView(scanNowBtn, snLp);
        card.addView(footRow, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        );
        int margin = UiStyle.dpInt(ctx, 10f);
        cardLp.setMargins(margin, margin, margin, margin);
        scrim.addView(card, cardLp);
        return scrim;
    }

    private void openTextSearchOverlay(boolean forString) {
        if (textSearchOverlay == null) {
            return;
        }
        closeAllOverlays();
        keypadVisible = false;
        updateKeypadVisibility();
        textSearchForString = forString;
        textSearchTitleTv.setText(forString ? "字符串搜索 (Str)" : "组合搜索 (Group)");
        textSearchHintTv.setText(forString
                ? "输入或粘贴游戏文本（支持中英文），选择编码后转为精确字节模式扫描："
                : "空格/分号分隔：如 u16:14 u16:7、i32:100 ??4 i32:50、f32:1.5（??N 跳过 N 字节）");
        textSearchCharsetBar.setVisibility(forString ? VISIBLE : GONE);
        ((View) textSearchQuickTokenBar.getParent()).setVisibility(forString ? GONE : VISIBLE);
        textSearchEditText.setHint(forString ? "输入或粘贴要搜索的文本..." : "如 u16:14 u16:7 或 i32:100 ??4 i32:50");

        textSearchUpdatingEdit = true;
        String initial = forString ? (stringSearchText != null ? stringSearchText : "")
                : (groupSearchExpr != null ? groupSearchExpr : "");
        textSearchEditText.setText(initial);
        textSearchEditText.setSelection(initial.length());
        textSearchUpdatingEdit = false;

        syncTextSearchCharsetTabs();
        updateTextSearchPreview();
        textSearchOverlay.setVisibility(VISIBLE);
        syncTextInputFocus();
    }

    private void closeTextSearchOverlay() {
        if (textSearchOverlay != null && textSearchOverlay.getVisibility() != GONE) {
            textSearchOverlay.setVisibility(GONE);
            refreshInputDisplay();
            syncTextInputFocus();
        }
    }

    private void syncTextSearchCharsetTabs() {
        Context ctx = getContext();
        for (int i = 0; i < textSearchCharsetBtns.length; i++) {
            TextView btn = textSearchCharsetBtns[i];
            if (btn == null) continue;
            boolean active = (i == stringSearchCharset);
            btn.setTextColor(active ? UiStyle.HEX_AMBER : UiStyle.TEXT_SECONDARY);
            btn.setBackground(UiStyle.roundedRect(
                    ctx,
                    active ? UiStyle.HEX_AMBER_BG : UiStyle.BG_SURFACE,
                    active ? UiStyle.HEX_AMBER : UiStyle.BORDER_SUBTLE,
                    active ? 1.1f : 0.9f,
                    5f
            ));
        }
    }

    private void updateTextSearchPreview() {
        if (textSearchPreviewTv == null) {
            return;
        }
        String text = textSearchForString ? stringSearchText : groupSearchExpr;
        if (text == null || text.trim().isEmpty()) {
            textSearchPreviewTv.setText("字节预览：等待输入…");
            textSearchPreviewTv.setTextColor(UiStyle.TEXT_MUTED);
            return;
        }
        BytesPattern bp = textSearchForString
                ? GroupPattern.fromString(text, stringSearchCharset)
                : GroupPattern.parseGroup(text.trim(), bigEndianMode);
        if (bp == null || !bp.hasFixedByte()) {
            textSearchPreviewTv.setText(textSearchForString
                    ? "编码失败或超出 " + BytesPattern.MAX_BYTES + "B 上限"
                    : "表达式格式有误（示例：u16:14 ??2 u16:7）");
            textSearchPreviewTv.setTextColor(UiStyle.DANGER);
        } else {
            String fmt = bp.format();
            if (fmt.length() > 72) {
                fmt = fmt.substring(0, 72) + "…";
            }
            textSearchPreviewTv.setText("有效 " + bp.pat.length + "B"
                    + (!textSearchForString && bigEndianMode ? " [BE]" : "") + ": " + fmt);
            textSearchPreviewTv.setTextColor(UiStyle.SCOPE_EMERALD);
        }
    }

    /* ---------- 2. Batch Edit / Bisection Trial Overlay ---------- */

    private FrameLayout buildBatchEditOverlay(Context ctx) {
        FrameLayout scrim = new FrameLayout(ctx);
        scrim.setBackgroundColor(0xCC06090F);
        scrim.setClickable(true);
        scrim.setFocusable(false);
        scrim.setOnClickListener(v -> closeBatchEditOverlay());

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(VERTICAL);
        card.setClickable(true);
        card.setFocusable(false);
        card.setBackground(UiStyle.roundedRect(ctx, UiStyle.BG_PANEL, UiStyle.HEX_AMBER, 1.2f, 10f));
        int pad = UiStyle.dpInt(ctx, 10f);
        card.setPadding(pad, pad, pad, pad);

        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams hLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        hLp.bottomMargin = UiStyle.dpInt(ctx, 6f);
        card.addView(header, hLp);

        TextView title = new TextView(ctx);
        title.setText("批量改 · 二分试错");
        title.setTextColor(UiStyle.HEX_AMBER);
        title.setTypeface(null, Typeface.BOLD);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        title.setSingleLine(true);
        header.addView(title, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView closeBtnOverlay = UiStyle.makeButton(
                ctx, "×", UiStyle.DANGER_BG, UiStyle.DANGER_PRESSED,
                UiStyle.DANGER, UiStyle.TEXT_PRIMARY, 14f, 5f
        );
        closeBtnOverlay.setMinHeight(UiStyle.dpInt(ctx, 36f));
        closeBtnOverlay.setMinWidth(UiStyle.dpInt(ctx, 36f));
        closeBtnOverlay.setOnClickListener(v -> closeBatchEditOverlay());
        header.addView(closeBtnOverlay, new LayoutParams(UiStyle.dpInt(ctx, 36f), LayoutParams.WRAP_CONTENT));

        batchEditSummaryTv = new TextView(ctx);
        batchEditSummaryTv.setTextColor(UiStyle.TEXT_SECONDARY);
        batchEditSummaryTv.setTypeface(Typeface.MONOSPACE);
        batchEditSummaryTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        LayoutParams sLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        sLp.bottomMargin = UiStyle.dpInt(ctx, 6f);
        card.addView(batchEditSummaryTv, sLp);

        LinearLayout inRow = new LinearLayout(ctx);
        inRow.setOrientation(HORIZONTAL);
        inRow.setGravity(Gravity.CENTER_VERTICAL);
        batchEditInput = makeOverlayEditText(ctx, "输入目标数值（如 999）", 1);
        inRow.addView(batchEditInput, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView pasteValBtn = UiStyle.makeButton(
                ctx, "粘贴", UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED,
                UiStyle.BORDER_SUBTLE, UiStyle.TEXT_SECONDARY, 11f, 5f
        );
        pasteValBtn.setMinHeight(UiStyle.dpInt(ctx, 40f));
        pasteValBtn.setOnClickListener(v -> {
            String clip = readClipboardText().trim();
            if (!clip.isEmpty()) {
                batchEditInput.setText(clip);
                batchEditInput.setSelection(clip.length());
            }
        });
        LayoutParams pvLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        pvLp.leftMargin = UiStyle.dpInt(ctx, 6f);
        inRow.addView(pasteValBtn, pvLp);
        LayoutParams irLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        irLp.bottomMargin = UiStyle.dpInt(ctx, 8f);
        card.addView(inRow, irLp);

        // Quick preset test values row (helpful if IME doesn't open)
        LinearLayout quickValsRow = new LinearLayout(ctx);
        quickValsRow.setOrientation(HORIZONTAL);
        String[] quickVals = {"99", "999", "9999", "99999"};
        for (int i = 0; i < quickVals.length; i++) {
            final String qv = quickVals[i];
            TextView qBtn = UiStyle.makeButton(
                    ctx, qv, UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED,
                    UiStyle.BORDER_SUBTLE, UiStyle.TEXT_PRIMARY, 10.5f, 4f
            );
            qBtn.setTypeface(Typeface.MONOSPACE);
            qBtn.setMinHeight(UiStyle.dpInt(ctx, 32f));
            qBtn.setOnClickListener(v -> {
                batchEditInput.setText(qv);
                batchEditInput.setSelection(qv.length());
            });
            LayoutParams qLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) qLp.leftMargin = UiStyle.dpInt(ctx, 4f);
            quickValsRow.addView(qBtn, qLp);
        }
        LayoutParams qvLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        qvLp.bottomMargin = UiStyle.dpInt(ctx, 8f);
        card.addView(quickValsRow, qvLp);

        // 3 action buttons: 全改 / 改前半 / 改后半
        LinearLayout actRow = new LinearLayout(ctx);
        actRow.setOrientation(HORIZONTAL);

        batchEditAllBtn = UiStyle.makeButton(
                ctx, "全改", UiStyle.HEX_AMBER_BG, UiStyle.HEX_AMBER_PRESSED,
                UiStyle.HEX_AMBER, UiStyle.HEX_AMBER, 11f, 6f
        );
        batchEditAllBtn.setTypeface(null, Typeface.BOLD);
        batchEditAllBtn.setMinHeight(UiStyle.dpInt(ctx, 42f));
        batchEditAllBtn.setOnClickListener(v -> executeBatchWrite(0));
        actRow.addView(batchEditAllBtn, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        batchEditFirstHalfBtn = UiStyle.makeButton(
                ctx, "改前半", UiStyle.ACCENT_BG, UiStyle.ACCENT_BG_PRESSED,
                UiStyle.ACCENT, UiStyle.TEXT_PRIMARY, 11f, 6f
        );
        batchEditFirstHalfBtn.setMinHeight(UiStyle.dpInt(ctx, 42f));
        batchEditFirstHalfBtn.setOnClickListener(v -> executeBatchWrite(1));
        LayoutParams fhLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        fhLp.leftMargin = UiStyle.dpInt(ctx, 5f);
        actRow.addView(batchEditFirstHalfBtn, fhLp);

        batchEditSecondHalfBtn = UiStyle.makeButton(
                ctx, "改后半", UiStyle.SCOPE_BG, UiStyle.SCOPE_PRESSED,
                UiStyle.SCOPE_EMERALD, UiStyle.SCOPE_EMERALD, 11f, 6f
        );
        batchEditSecondHalfBtn.setMinHeight(UiStyle.dpInt(ctx, 42f));
        batchEditSecondHalfBtn.setOnClickListener(v -> executeBatchWrite(2));
        LayoutParams shLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        shLp.leftMargin = UiStyle.dpInt(ctx, 5f);
        actRow.addView(batchEditSecondHalfBtn, shLp);

        LayoutParams arLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        arLp.bottomMargin = UiStyle.dpInt(ctx, 8f);
        card.addView(actRow, arLp);

        // Restore last batch edit button
        batchEditRestoreBtn = UiStyle.makeButton(
                ctx, "↩ 还原上次批量改", UiStyle.DANGER_BG, UiStyle.DANGER_PRESSED,
                UiStyle.DANGER, UiStyle.TEXT_PRIMARY, 11.5f, 6f
        );
        batchEditRestoreBtn.setTypeface(null, Typeface.BOLD);
        batchEditRestoreBtn.setMinHeight(UiStyle.dpInt(ctx, 40f));
        batchEditRestoreBtn.setOnClickListener(v -> executeBatchRestore());
        LayoutParams rbLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        rbLp.bottomMargin = UiStyle.dpInt(ctx, 6f);
        card.addView(batchEditRestoreBtn, rbLp);

        batchEditStatusTv = new TextView(ctx);
        batchEditStatusTv.setTextColor(UiStyle.TEXT_MUTED);
        batchEditStatusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        batchEditStatusTv.setText("改前自动备份每条原值，试错无效可一键完整还原（兼容 XOR 密钥）");
        card.addView(batchEditStatusTv, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        cardLp.gravity = Gravity.CENTER;
        int margin = UiStyle.dpInt(ctx, 12f);
        cardLp.setMargins(margin, margin, margin, margin);
        scrim.addView(card, cardLp);
        return scrim;
    }

    private void openBatchEditOverlay() {
        if (batchEditOverlay == null || scanning || !hasActiveScan || activeScanIsBytes
                || totalHitCount < 2L || totalHitCount > 64L) {
            return;
        }
        closeAllOverlays();
        keypadVisible = false;
        updateKeypadVisibility();
        syncBatchEditButtons();
        batchEditOverlay.setVisibility(VISIBLE);
        syncTextInputFocus();
    }

    private void closeBatchEditOverlay() {
        if (batchEditOverlay != null && batchEditOverlay.getVisibility() != GONE) {
            batchEditOverlay.setVisibility(GONE);
            syncTextInputFocus();
        }
    }

    private void syncBatchEditButtons() {
        if (batchEditSummaryTv == null) return;
        int total = (int) Math.min(totalHitCount, 64L);
        int mid = total / 2;
        batchEditSummaryTv.setText("当前候选 " + total + " 条 · " + safeTypeName(activeScanType)
                + (activeScanXor ? " · XOR自动加密" : "")
                + (unsignedMode && isUnsignedEligibleType(activeScanType) ? " · 无符号" : ""));
        batchEditAllBtn.setText("全改 (" + total + ")");
        batchEditFirstHalfBtn.setText("改前半 (" + mid + ")");
        batchEditSecondHalfBtn.setText("改后半 (" + (total - mid) + ")");
        boolean enabled = !batchInFlight && !scanning;
        batchEditAllBtn.setEnabled(enabled);
        batchEditFirstHalfBtn.setEnabled(enabled);
        batchEditSecondHalfBtn.setEnabled(enabled);
        boolean canRestore = enabled && !lastBatchBackup.isEmpty();
        batchEditRestoreBtn.setEnabled(canRestore);
        batchEditRestoreBtn.setAlpha(canRestore ? 1f : 0.4f);
        batchEditRestoreBtn.setText(lastBatchBackup.isEmpty()
                ? "↩ 还原上次批量改（无记录）"
                : ("↩ 还原上次批量改 (" + lastBatchBackup.size() + " 条)"));
    }

    /** mode: 0 = all, 1 = first half [0, mid), 2 = second half [mid, n) */
    private void executeBatchWrite(final int sliceMode) {
        if (batchInFlight || scanning || !hasActiveScan || activeScanIsBytes || totalHitCount < 2L || totalHitCount > 64L) {
            return;
        }
        final String targetStr = batchEditInput.getText() != null ? batchEditInput.getText().toString().trim() : "";
        if (targetStr.isEmpty()) {
            showFeedback("请先输入目标数值");
            return;
        }
        final int total = (int) Math.min(totalHitCount, 64L);
        final int mid = total / 2;
        final int startIdx = (sliceMode == 2) ? mid : 0;
        final int endIdx = (sliceMode == 1) ? mid : total;
        final String sliceName = (sliceMode == 0) ? "全改" : (sliceMode == 1 ? "改前半" : "改后半");
        final int sessionType = activeScanType;
        final boolean isXor = activeScanXor && activeScanXorRound >= 1 && sessionType != Native.T_ALL;
        final boolean isUnsigned = unsignedMode;
        final boolean isHex = hexMode;
        final int snapOverflowMode = normalizeOverflowMode(overflowMode);

        // Pre-validate for single-type sessions so invalid input fails fast
        ValueFormat.WriteParseResult singlePreParsed = null;
        if (sessionType != Native.T_ALL) {
            boolean effHex = !isFloatType(sessionType) && isHex;
            boolean useUns = isUnsigned && isUnsignedEligibleType(sessionType);
            int usedOv = (isXor && snapOverflowMode == ValueFormat.OVERFLOW_AUTO_WIDEN)
                    ? ValueFormat.OVERFLOW_CLAMP : snapOverflowMode;
            singlePreParsed = ValueFormat.parseForWrite(targetStr, sessionType, effHex, useUns, usedOv);
            if (singlePreParsed == null || !singlePreParsed.ok) {
                showFeedback(formatWriteParseError(targetStr, sessionType, useUns));
                return;
            }
        } else {
            ValueFormat.WriteParseResult checkAll = ValueFormat.parseForWrite(
                    targetStr, Native.T_F64, false, false, snapOverflowMode);
            if (checkAll == null || !checkAll.ok) {
                showFeedback("目标值非法（需有效数值）");
                return;
            }
        }

        batchInFlight = true;
        syncBatchEditButtons();
        batchEditStatusTv.setText("正在执行 " + sliceName + " (" + (endIdx - startIdx) + " 条)...");

        boolean submitted = executeSafe(ioExecutor, () -> {
            List<BatchBackupItem> backups = new ArrayList<>();
            int okCount = 0;
            int attemptCount = 0;
            int widenedCount = 0;
            int adjustedCount = 0;
            int lastOrigType = sessionType;
            ValueFormat.WriteParseResult lastAdjustedRes = null;
            int lastUsedOv = snapOverflowMode;
            String err = null;
            try {
                long[] addrs = Native.resultAddrs(0, total);
                int[] types = (sessionType == Native.T_ALL) ? Native.resultTypes(0, total) : null;
                if (addrs == null || addrs.length == 0) {
                    err = "读取候选地址失败";
                } else {
                    int actualEnd = Math.min(endIdx, addrs.length);
                    // Phase 1: Parse + snapshot ALL original raw values at actualType width before writing any address
                    List<BatchBackupItem> planned = new ArrayList<>(Math.max(0, actualEnd - startIdx));
                    List<ValueFormat.WriteParseResult> plannedParsed = new ArrayList<>(Math.max(0, actualEnd - startIdx));
                    List<Integer> plannedOrigTypes = new ArrayList<>(Math.max(0, actualEnd - startIdx));
                    List<Integer> plannedOvModes = new ArrayList<>(Math.max(0, actualEnd - startIdx));
                    for (int i = startIdx; i < actualEnd; i++) {
                        long addr = addrs[i];
                        int rType = (sessionType == Native.T_ALL)
                                ? ((types != null && i < types.length && types[i] >= 0 && types[i] <= Native.T_F64)
                                ? types[i] : Native.T_I32)
                                : sessionType;
                        boolean rowXor = isXor && isIntType(rType);
                        long rowXorKey = 0L;
                        if (rowXor) {
                            try {
                                rowXorKey = Native.scanXorKeyForAddr(addr);
                            } catch (Throwable ignored) {
                            }
                        }
                        boolean effHex = !isFloatType(rType) && isHex && sessionType != Native.T_ALL;
                        boolean useUns = isUnsigned && isUnsignedEligibleType(rType);
                        int rowOv = (rowXor && snapOverflowMode == ValueFormat.OVERFLOW_AUTO_WIDEN)
                                ? ValueFormat.OVERFLOW_CLAMP : snapOverflowMode;
                        ValueFormat.WriteParseResult pr = ValueFormat.parseForWrite(targetStr, rType, effHex, useUns, rowOv);
                        int snapType = (pr != null && pr.ok) ? pr.actualType : rType;
                        long oldRaw = Native.readRaw(addr, snapType);
                        planned.add(new BatchBackupItem(addr, snapType, oldRaw, rowXor, rowXorKey));
                        plannedParsed.add(pr);
                        plannedOrigTypes.add(rType);
                        plannedOvModes.add(rowOv);
                    }
                    // Phase 2: Perform writes in order and record succeeded items
                    for (int i = 0; i < planned.size(); i++) {
                        BatchBackupItem item = planned.get(i);
                        ValueFormat.WriteParseResult pr = plannedParsed.get(i);
                        attemptCount++;
                        if (pr == null || !pr.ok) {
                            continue;
                        }
                        int wRc;
                        if (pr.isInt) {
                            if (item.xorActive) {
                                long enc = rawToSignedLong(RegionHelper.xorEncode(pr.intVal, item.xorKey, pr.actualType), pr.actualType);
                                wRc = nativeWriteInt(item.addr, pr.actualType, enc);
                            } else {
                                wRc = nativeWriteInt(item.addr, pr.actualType, pr.intVal);
                            }
                        } else {
                            wRc = Native.write(item.addr, pr.actualType, pr.floatVal);
                        }
                        if (wRc == 1) {
                            backups.add(item);
                            okCount++;
                            if (pr.widened) {
                                widenedCount++;
                                lastOrigType = plannedOrigTypes.get(i);
                                lastAdjustedRes = pr;
                                lastUsedOv = plannedOvModes.get(i);
                            } else if (pr.adjusted) {
                                adjustedCount++;
                                lastOrigType = plannedOrigTypes.get(i);
                                lastAdjustedRes = pr;
                                lastUsedOv = plannedOvModes.get(i);
                            }
                        }
                    }
                }
            } catch (Throwable t) {
                err = "批量改异常: " + t.getMessage();
            }
            final List<BatchBackupItem> fBackups = backups;
            final int fOk = okCount;
            final int fAttempt = attemptCount;
            final int fWidened = widenedCount;
            final int fAdjusted = adjustedCount;
            final int fLastOrigType = lastOrigType;
            final ValueFormat.WriteParseResult fLastAdjRes = lastAdjustedRes;
            final int fLastUsedOv = lastUsedOv;
            final String fErr = err;
            mainHandler.post(() -> {
                batchInFlight = false;
                if (fErr != null) {
                    batchEditStatusTv.setText(fErr);
                    showFeedback(fErr);
                    syncBatchEditButtons();
                    return;
                }
                if (!fBackups.isEmpty()) {
                    lastBatchBackup.clear();
                    lastBatchBackup.addAll(fBackups);
                }
                String extra = "";
                if (fWidened > 0 && fLastAdjRes != null) {
                    extra = "（含 " + fWidened + " 条自由扩宽 " + safeTypeName(fLastOrigType)
                            + "→" + safeTypeName(fLastAdjRes.actualType) + "，注意邻字节）";
                } else if (fAdjusted > 0 && fLastAdjRes != null) {
                    String adjDisp = fLastAdjRes.isInt
                            ? formatRawForDisplay(fLastAdjRes.intVal, fLastAdjRes.actualType, effectiveHexMode(fLastAdjRes.actualType))
                            : Double.toString(fLastAdjRes.floatVal);
                    extra = (fLastUsedOv == ValueFormat.OVERFLOW_TRUNCATE)
                            ? ("（已截断为 " + adjDisp + "）")
                            : ("（已钳制为 " + adjDisp + "）");
                }
                String msg = sliceName + "完成：成功写入 " + fOk + "/" + fAttempt + " 条 = " + targetStr + extra;
                batchEditStatusTv.setText(msg + "（可缩球回游戏验证，无效点「还原」）");
                syncBatchEditButtons();
                refreshCachedResultValues();
                Log.i(Boot.TAG, "[ui] batch_write slice=" + sliceName + " ok=" + fOk + "/" + fAttempt + " val=" + targetStr);
                showFeedback(msg);
            });
        });
        if (!submitted) {
            batchInFlight = false;
            syncBatchEditButtons();
            showFeedback("批量修改任务提交失败");
        }
    }

    private void executeBatchRestore() {
        if (batchInFlight || lastBatchBackup.isEmpty()) {
            return;
        }
        final List<BatchBackupItem> snapshot = new ArrayList<>(lastBatchBackup);
        batchInFlight = true;
        syncBatchEditButtons();
        batchEditStatusTv.setText("正在还原 " + snapshot.size() + " 条原值...");

        boolean submitted = executeSafe(ioExecutor, () -> {
            int okCount = 0;
            String err = null;
            try {
                // Reverse order restore prevents overlapping T_ALL hits from clobbering earlier bytes
                for (int i = snapshot.size() - 1; i >= 0; i--) {
                    BatchBackupItem item = snapshot.get(i);
                    int wRc;
                    if (isIntType(item.type)) {
                        wRc = nativeWriteInt(item.addr, item.type, rawToSignedLong(item.oldRaw, item.type));
                    } else {
                        wRc = Native.write(item.addr, item.type, rawToDouble(item.oldRaw, item.type));
                    }
                    if (wRc == 1) {
                        okCount++;
                    }
                }
            } catch (Throwable t) {
                err = "还原异常: " + t.getMessage();
            }
            final int fOk = okCount;
            final int fTotal = snapshot.size();
            final String fErr = err;
            mainHandler.post(() -> {
                batchInFlight = false;
                if (fErr != null) {
                    batchEditStatusTv.setText(fErr);
                    showFeedback(fErr);
                } else {
                    lastBatchBackup.clear();
                    String msg = "已还原 " + fOk + "/" + fTotal + " 条原值";
                    batchEditStatusTv.setText(msg);
                    refreshCachedResultValues();
                    Log.i(Boot.TAG, "[ui] batch_restore ok=" + fOk + "/" + fTotal);
                    showFeedback(msg);
                }
                syncBatchEditButtons();
            });
        });
        if (!submitted) {
            batchInFlight = false;
            syncBatchEditButtons();
            showFeedback("还原任务提交失败");
        }
    }

    /* ---------- 3. Cheat Table (CT) Persistence & JSON Import/Export ---------- */

    private File getCheatTableFile(Context ctx) {
        String pkg = ctx.getPackageName();
        String safePkg = (pkg == null || pkg.isEmpty()) ? "default" : pkg.replaceAll("[^a-zA-Z0-9._-]", "_");
        File dir = new File(ctx.getFilesDir(), "ce2apk_tables");
        return new File(dir, safePkg + ".ct.json");
    }

    private List<CheatTable.Entry> toCheatTableEntries() {
        List<CheatTable.Entry> list = new ArrayList<>(addressEntries.size());
        for (AddressEntry ae : addressEntries) {
            CheatTable.Entry ce = new CheatTable.Entry();
            ce.label = ae.label != null ? ae.label : "";
            ce.address = ae.address;
            ce.type = ae.type != null ? ae.type : "i32";
            ce.frozen = ae.frozen;
            ce.freezeMode = ae.freezeMode;
            ce.freezeValue = ae.freezeValue;
            ce.freezeLongValue = ae.freezeLongValue;
            ce.freezeIsInt = ae.freezeIsInt;
            ce.xorActive = ae.xorActive;
            ce.xorKey = ae.xorKey;
            ce.anchorPre = ae.anchorPre;
            ce.anchorPost = ae.anchorPost;
            ce.anchorRegionStart = ae.anchorRegionStart;
            ce.anchorRegionEnd = ae.anchorRegionEnd;
            ce.pointerBound = ae.pointerBound;
            ce.pointerAddr = ae.pointerAddr;
            ce.pointerOffset = ae.pointerOffset;
            list.add(ce);
        }
        return list;
    }

    private void restoreFromCheatTableEntries(List<CheatTable.Entry> loaded, String sourceDesc) {
        if (loaded == null) {
            showFeedback("CT 表 JSON 格式非法，无法导入");
            return;
        }
        boolean hadFrozen = probePausedFreeze || !liveFrozenTypeByAddr.isEmpty() || !freezeInFlightAddrs.isEmpty();
        for (AddressEntry e : addressEntries) {
            if (e.frozen) {
                hadFrozen = true;
                break;
            }
        }
        if (hadFrozen) {
            probePausedFreeze = false;
            liveFrozenTypeByAddr.clear();
            executeSafe(ioExecutor, () -> {
                try {
                    Native.unfreezeAll();
                } catch (Throwable ignored) {
                }
                mainHandler.post(() -> {
                    nativeFrozenCountCache = 0;
                    updateAddressStatusHeader();
                });
            });
        }
        addressEntries.clear();
        editingAddressIndex = -1;
        renamingAddressIndex = -1;
        if (quickLabelBar != null) {
            quickLabelBar.setVisibility(GONE);
        }
        Set<Long> seenAddrs = new HashSet<>();
        for (CheatTable.Entry ce : loaded) {
            if (ce == null || !seenAddrs.add(ce.address)) continue;
            String lbl = (ce.label != null && !ce.label.isEmpty()) ? ce.label : ("地址#" + (nextAddrLabelSeq++));
            String typ = (ce.type != null && !ce.type.isEmpty()) ? ce.type : "i32";
            // Default frozen=false on load to avoid writing stale addresses blindly
            AddressEntry ae = new AddressEntry(lbl, ce.address, typ, "—", false);
            ae.freezeMode = ce.freezeMode;
            ae.freezeValue = ce.freezeValue;
            ae.freezeLongValue = ce.freezeLongValue;
            ae.freezeIsInt = ce.freezeIsInt;
            ae.xorActive = ce.xorActive;
            ae.xorKey = ce.xorKey;
            ae.anchorPre = ce.anchorPre;
            ae.anchorPost = ce.anchorPost;
            ae.anchorRegionStart = ce.anchorRegionStart;
            ae.anchorRegionEnd = ce.anchorRegionEnd;
            ae.pointerBound = ce.pointerBound;
            ae.pointerAddr = ce.pointerAddr;
            ae.pointerOffset = ce.pointerOffset;
            addressEntries.add(ae);
            if (!hasValidAnchorBytes(ae.anchorPre, ae.anchorPost)) {
                captureAnchorForEntryAsync(ae);
            }
        }
        renderAddressTable();
        if (!addressEntries.isEmpty()) {
            pollAddressValuesAsync();
        }
        String msg = "已" + sourceDesc + " " + addressEntries.size() + " 条（默认未开启冻结）";
        Log.i(Boot.TAG, "[ui] ct_load source=" + sourceDesc + " count=" + addressEntries.size());
        showFeedback(msg);
    }

    private void triggerSaveCheatTable(final boolean fromOverlay) {
        if (addressEntries.isEmpty()) {
            showFeedback("地址表为空，无需保存");
            return;
        }
        final Context ctx = getContext();
        final File targetFile = getCheatTableFile(ctx);
        final String pkgName = ctx.getPackageName() != null ? ctx.getPackageName() : "";
        final List<CheatTable.Entry> snap = toCheatTableEntries();
        final int count = snap.size();

        boolean submitted = executeSafe(ioExecutor, () -> {
            String err = null;
            try {
                File parent = targetFile.getParentFile();
                if (parent != null && !parent.exists()) {
                    parent.mkdirs();
                }
                String json = CheatTable.toJson(pkgName, snap);
                try (FileOutputStream fos = new FileOutputStream(targetFile)) {
                    fos.write(json.getBytes(StandardCharsets.UTF_8));
                    fos.flush();
                }
            } catch (Throwable t) {
                err = "保存 CT 表失败: " + t.getMessage();
            }
            final String fErr = err;
            mainHandler.post(() -> {
                if (fErr != null) {
                    if (fromOverlay && ctStatusTv != null) ctStatusTv.setText(fErr);
                    showFeedback(fErr);
                } else {
                    String msg = "已保存 CT 表 (" + count + " 条) -> " + targetFile.getName();
                    if (fromOverlay && ctStatusTv != null) {
                        ctStatusTv.setText(msg);
                        refreshCtOverlayInfo();
                    }
                    Log.i(Boot.TAG, "[ui] ct_save count=" + count + " file=" + targetFile.getAbsolutePath());
                    showFeedback(msg);
                }
            });
        });
        if (!submitted) {
            showFeedback("保存 CT 表任务提交失败");
        }
    }

    private void triggerLoadCheatTable(final boolean fromOverlay) {
        final Context ctx = getContext();
        final File targetFile = getCheatTableFile(ctx);
        boolean submitted = executeSafe(ioExecutor, () -> {
            List<CheatTable.Entry> loaded = null;
            String err = null;
            try {
                if (!targetFile.exists() || !targetFile.isFile()) {
                    err = "未找到已保存的 CT 表 (" + targetFile.getName() + ")";
                } else {
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    try (FileInputStream fis = new FileInputStream(targetFile)) {
                        int r;
                        while ((r = fis.read(buf)) != -1) {
                            baos.write(buf, 0, r);
                        }
                    }
                    String json = new String(baos.toByteArray(), StandardCharsets.UTF_8);
                    loaded = CheatTable.fromJson(json);
                    if (loaded == null) {
                        err = "CT 表文件损坏或 JSON 格式错误";
                    }
                }
            } catch (Throwable t) {
                err = "读取 CT 表失败: " + t.getMessage();
            }
            final List<CheatTable.Entry> fLoaded = loaded;
            final String fErr = err;
            mainHandler.post(() -> {
                if (fErr != null) {
                    if (fromOverlay && ctStatusTv != null) ctStatusTv.setText(fErr);
                    showFeedback(fErr);
                } else {
                    restoreFromCheatTableEntries(fLoaded, "加载 CT 表");
                    if (fromOverlay) {
                        closeCtOverlay();
                    }
                }
            });
        });
        if (!submitted) {
            showFeedback("读取 CT 表任务提交失败");
        }
    }

    private FrameLayout buildCtOverlay(Context ctx) {
        FrameLayout scrim = new FrameLayout(ctx);
        scrim.setBackgroundColor(0xCC06090F);
        scrim.setClickable(true);
        scrim.setFocusable(false);
        scrim.setOnClickListener(v -> closeCtOverlay());

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(VERTICAL);
        card.setClickable(true);
        card.setFocusable(false);
        card.setBackground(UiStyle.roundedRect(ctx, UiStyle.BG_PANEL, UiStyle.SCOPE_EMERALD, 1.2f, 10f));
        int pad = UiStyle.dpInt(ctx, 10f);
        card.setPadding(pad, pad, pad, pad);

        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams hLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        hLp.bottomMargin = UiStyle.dpInt(ctx, 6f);
        card.addView(header, hLp);

        TextView title = new TextView(ctx);
        title.setText("CT 地址表 · 本地存读 & JSON 分享");
        title.setTextColor(UiStyle.TEXT_PRIMARY);
        title.setTypeface(null, Typeface.BOLD);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        title.setSingleLine(true);
        header.addView(title, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView closeBtnOverlay = UiStyle.makeButton(
                ctx, "×", UiStyle.DANGER_BG, UiStyle.DANGER_PRESSED,
                UiStyle.DANGER, UiStyle.TEXT_PRIMARY, 14f, 5f
        );
        closeBtnOverlay.setMinHeight(UiStyle.dpInt(ctx, 36f));
        closeBtnOverlay.setMinWidth(UiStyle.dpInt(ctx, 36f));
        closeBtnOverlay.setOnClickListener(v -> closeCtOverlay());
        header.addView(closeBtnOverlay, new LayoutParams(UiStyle.dpInt(ctx, 36f), LayoutParams.WRAP_CONTENT));

        ScrollView scroll = new ScrollView(ctx);
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(VERTICAL);
        scroll.addView(body, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(scroll, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        ctFileInfoTv = new TextView(ctx);
        ctFileInfoTv.setTextColor(UiStyle.SCOPE_EMERALD);
        ctFileInfoTv.setTypeface(Typeface.MONOSPACE);
        ctFileInfoTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        LayoutParams fiLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        fiLp.bottomMargin = UiStyle.dpInt(ctx, 6f);
        body.addView(ctFileInfoTv, fiLp);

        // Local file save / load row
        LinearLayout fileRow = new LinearLayout(ctx);
        fileRow.setOrientation(HORIZONTAL);
        TextView saveLocalBtn = UiStyle.makeButton(
                ctx, "保存到本地 CT", UiStyle.SCOPE_BG, UiStyle.SCOPE_PRESSED,
                UiStyle.SCOPE_EMERALD, UiStyle.SCOPE_EMERALD, 11f, 5f
        );
        saveLocalBtn.setTypeface(null, Typeface.BOLD);
        saveLocalBtn.setMinHeight(UiStyle.dpInt(ctx, 38f));
        saveLocalBtn.setOnClickListener(v -> triggerSaveCheatTable(true));
        fileRow.addView(saveLocalBtn, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView loadLocalBtn = UiStyle.makeButton(
                ctx, "读取本地 CT", UiStyle.ACCENT_BG, UiStyle.ACCENT_BG_PRESSED,
                UiStyle.ACCENT, UiStyle.TEXT_PRIMARY, 11f, 5f
        );
        loadLocalBtn.setMinHeight(UiStyle.dpInt(ctx, 38f));
        loadLocalBtn.setOnClickListener(v -> triggerLoadCheatTable(true));
        LayoutParams llLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        llLp.leftMargin = UiStyle.dpInt(ctx, 6f);
        fileRow.addView(loadLocalBtn, llLp);
        LayoutParams frLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        frLp.bottomMargin = UiStyle.dpInt(ctx, 6f);
        body.addView(fileRow, frLp);

        // Clipboard JSON copy / paste import row
        LinearLayout clipRow = new LinearLayout(ctx);
        clipRow.setOrientation(HORIZONTAL);
        TextView copyJsonBtn = UiStyle.makeButton(
                ctx, "复制 JSON", UiStyle.HEX_AMBER_BG, UiStyle.HEX_AMBER_PRESSED,
                UiStyle.HEX_AMBER, UiStyle.HEX_AMBER, 11f, 5f
        );
        copyJsonBtn.setTypeface(null, Typeface.BOLD);
        copyJsonBtn.setMinHeight(UiStyle.dpInt(ctx, 38f));
        copyJsonBtn.setOnClickListener(v -> {
            if (addressEntries.isEmpty()) {
                showFeedback("地址表为空，无可导出条目");
                return;
            }
            String pkgName = ctx.getPackageName() != null ? ctx.getPackageName() : "";
            String json = CheatTable.toJson(pkgName, toCheatTableEntries());
            ctJsonEditText.setText(json);
            if (writeClipboardText("CE2APK CheatTable", json)) {
                ctStatusTv.setText("已复制 " + addressEntries.size() + " 条 CT JSON 到剪贴板");
                showFeedback("已复制 CT 表 JSON 到剪贴板 (" + addressEntries.size() + " 条)");
            } else {
                ctStatusTv.setText("已生成 JSON（剪贴板写入受限，可从下方框复制）");
                showFeedback("已生成 CT 表 JSON");
            }
        });
        clipRow.addView(copyJsonBtn, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView pasteImportBtn = UiStyle.makeButton(
                ctx, "粘贴导入 JSON", UiStyle.SUCCESS_BG, UiStyle.SUCCESS_PRESSED,
                UiStyle.SUCCESS, UiStyle.TEXT_PRIMARY, 11f, 5f
        );
        pasteImportBtn.setTypeface(null, Typeface.BOLD);
        pasteImportBtn.setMinHeight(UiStyle.dpInt(ctx, 38f));
        pasteImportBtn.setOnClickListener(v -> {
            String clip = readClipboardText();
            if (clip == null || clip.trim().isEmpty()) {
                showFeedback("剪贴板为空，请先复制 CT 表 JSON");
                return;
            }
            ctJsonEditText.setText(clip);
            List<CheatTable.Entry> parsed = CheatTable.fromJson(clip);
            if (parsed == null) {
                ctStatusTv.setText("剪贴板内容不是有效的 CT 表 JSON");
                showFeedback("剪贴板内容不是有效的 CT 表 JSON");
                return;
            }
            restoreFromCheatTableEntries(parsed, "从剪贴板导入");
            closeCtOverlay();
        });
        LayoutParams piLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.15f);
        piLp.leftMargin = UiStyle.dpInt(ctx, 6f);
        clipRow.addView(pasteImportBtn, piLp);
        LayoutParams crLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        crLp.bottomMargin = UiStyle.dpInt(ctx, 6f);
        body.addView(clipRow, crLp);

        ctJsonEditText = makeOverlayEditText(ctx, "可在此查看或粘贴 CT 表 JSON 后点击下方导入...", 5);
        ctJsonEditText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        LayoutParams jeLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        jeLp.bottomMargin = UiStyle.dpInt(ctx, 6f);
        body.addView(ctJsonEditText, jeLp);

        TextView importBoxBtn = UiStyle.makeButton(
                ctx, "从上方文本框导入", UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED,
                UiStyle.BORDER_SUBTLE, UiStyle.TEXT_PRIMARY, 11f, 5f
        );
        importBoxBtn.setMinHeight(UiStyle.dpInt(ctx, 36f));
        importBoxBtn.setOnClickListener(v -> {
            String txt = ctJsonEditText.getText() != null ? ctJsonEditText.getText().toString() : "";
            List<CheatTable.Entry> parsed = CheatTable.fromJson(txt);
            if (parsed == null) {
                ctStatusTv.setText("文本框内容不是有效的 CT 表 JSON");
                showFeedback("文本框内容不是有效的 CT 表 JSON");
                return;
            }
            restoreFromCheatTableEntries(parsed, "从 JSON 导入");
            closeCtOverlay();
        });
        LayoutParams ibLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        ibLp.bottomMargin = UiStyle.dpInt(ctx, 5f);
        body.addView(importBoxBtn, ibLp);

        ctStatusTv = new TextView(ctx);
        ctStatusTv.setTextColor(UiStyle.TEXT_MUTED);
        ctStatusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        body.addView(ctStatusTv, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        );
        int margin = UiStyle.dpInt(ctx, 10f);
        cardLp.setMargins(margin, margin, margin, margin);
        scrim.addView(card, cardLp);
        return scrim;
    }

    private void refreshCtOverlayInfo() {
        if (ctFileInfoTv == null) return;
        File f = getCheatTableFile(getContext());
        ctFileInfoTv.setText("当前表: " + addressEntries.size() + " 条 · 本地文件: " + f.getName()
                + (f.exists() ? " (已存在)" : " (未保存)"));
    }

    private void openCtOverlay() {
        if (ctOverlay == null) {
            return;
        }
        closeAllOverlays();
        keypadVisible = false;
        updateKeypadVisibility();
        refreshCtOverlayInfo();
        ctStatusTv.setText("导入时保留标签/类型/XOR密钥/锚点指纹/指针，默认不自动开启冻结");
        if (!addressEntries.isEmpty()) {
            String pkgName = getContext().getPackageName() != null ? getContext().getPackageName() : "";
            ctJsonEditText.setText(CheatTable.toJson(pkgName, toCheatTableEntries()));
        } else {
            ctJsonEditText.setText("");
        }
        ctOverlay.setVisibility(VISIBLE);
        syncTextInputFocus();
    }

    private void closeCtOverlay() {
        if (ctOverlay != null && ctOverlay.getVisibility() != GONE) {
            ctOverlay.setVisibility(GONE);
            syncTextInputFocus();
        }
    }

    /* =========================================================================
       v0.8.6 Wave 3: GBA / PSP CWCheat Overlay & Unity IL2CPP Class Browser
       ========================================================================= */

    private static final class ResolvedCheatWrite {
        final long hostAddr;
        final long offset;
        final int nativeType;
        final long signedValue;
        final long rawValue;
        final String label;

        ResolvedCheatWrite(long hostAddr, long offset, int nativeType, long signedValue, long rawValue, String label) {
            this.hostAddr = hostAddr;
            this.offset = offset;
            this.nativeType = nativeType;
            this.signedValue = signedValue;
            this.rawValue = rawValue;
            this.label = label;
        }
    }

    private FrameLayout buildCheatOverlay(Context ctx) {
        FrameLayout scrim = new FrameLayout(ctx);
        scrim.setBackgroundColor(0xCC06090F);
        scrim.setClickable(true);
        scrim.setFocusable(false);
        scrim.setOnClickListener(v -> closeCheatOverlay());

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(VERTICAL);
        card.setClickable(true);
        card.setFocusable(false);
        card.setBackground(UiStyle.roundedRect(ctx, UiStyle.BG_PANEL, UiStyle.HEX_AMBER, 1.2f, 10f));
        int pad = UiStyle.dpInt(ctx, 10f);
        card.setPadding(pad, pad, pad, pad);

        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams hLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        hLp.bottomMargin = UiStyle.dpInt(ctx, 6f);
        card.addView(header, hLp);

        TextView title = new TextView(ctx);
        title.setText("金手指 · GBA 码 / PSP CWCheat");
        title.setTextColor(UiStyle.HEX_AMBER);
        title.setTypeface(null, Typeface.BOLD);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        title.setSingleLine(true);
        header.addView(title, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView closeBtnOverlay = UiStyle.makeButton(
                ctx, "×", UiStyle.DANGER_BG, UiStyle.DANGER_PRESSED,
                UiStyle.DANGER, UiStyle.TEXT_PRIMARY, 14f, 5f
        );
        closeBtnOverlay.setMinHeight(UiStyle.dpInt(ctx, 36f));
        closeBtnOverlay.setMinWidth(UiStyle.dpInt(ctx, 36f));
        closeBtnOverlay.setOnClickListener(v -> closeCheatOverlay());
        header.addView(closeBtnOverlay, new LayoutParams(UiStyle.dpInt(ctx, 36f), LayoutParams.WRAP_CONTENT));

        // 2-segment console toggle bar: [GBA 码] | [PSP CWCheat]
        LinearLayout segBar = new LinearLayout(ctx);
        segBar.setOrientation(HORIZONTAL);
        segBar.setGravity(Gravity.CENTER_VERTICAL);
        segBar.setBackground(UiStyle.roundedRect(ctx, UiStyle.BG_INPUT, UiStyle.BORDER_SUBTLE, 1f, 7f));
        int segPad = UiStyle.dpInt(ctx, 2.5f);
        segBar.setPadding(segPad, segPad, segPad, segPad);
        LayoutParams segLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        segLp.bottomMargin = UiStyle.dpInt(ctx, 6f);
        card.addView(segBar, segLp);

        cheatGbaTabBtn = makeScopeModeSegmentBtn(ctx, "GBA 码", v -> {
            if (cheatIsPsp) {
                cheatIsPsp = false;
                syncCheatConsoleTabs();
                detectCheatBaseAsync(false);
                updateCheatParseInfo();
            }
        });
        cheatPspTabBtn = makeScopeModeSegmentBtn(ctx, "PSP CWCheat", v -> {
            if (!cheatIsPsp) {
                cheatIsPsp = true;
                syncCheatConsoleTabs();
                detectCheatBaseAsync(true);
                updateCheatParseInfo();
            }
        });
        segBar.addView(cheatGbaTabBtn, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        View div = new View(ctx);
        div.setBackgroundColor(UiStyle.BORDER_SUBTLE);
        LayoutParams dLp = new LayoutParams(UiStyle.dpInt(ctx, 1f), UiStyle.dpInt(ctx, 16f));
        dLp.leftMargin = UiStyle.dpInt(ctx, 3f);
        dLp.rightMargin = UiStyle.dpInt(ctx, 3f);
        segBar.addView(div, dLp);
        segBar.addView(cheatPspTabBtn, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        syncCheatConsoleTabs();

        ScrollView scroll = new ScrollView(ctx);
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(VERTICAL);
        scroll.addView(body, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(scroll, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        cheatBaseHintTv = new TextView(ctx);
        cheatBaseHintTv.setTextColor(UiStyle.SCOPE_EMERALD);
        cheatBaseHintTv.setTypeface(Typeface.MONOSPACE);
        cheatBaseHintTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        LayoutParams bhLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        bhLp.bottomMargin = UiStyle.dpInt(ctx, 4f);
        body.addView(cheatBaseHintTv, bhLp);

        LinearLayout baseRow = new LinearLayout(ctx);
        baseRow.setOrientation(HORIZONTAL);
        baseRow.setGravity(Gravity.CENTER_VERTICAL);
        cheatBaseEditText = makeOverlayEditText(ctx, "0x 基址 (自动匹配或手填)", 1);
        baseRow.addView(cheatBaseEditText, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView autoBaseBtn = UiStyle.makeButton(
                ctx, "自动匹配", UiStyle.SCOPE_BG, UiStyle.SCOPE_PRESSED,
                UiStyle.SCOPE_EMERALD, UiStyle.SCOPE_EMERALD, 10.5f, 5f
        );
        autoBaseBtn.setMinHeight(UiStyle.dpInt(ctx, 40f));
        autoBaseBtn.setOnClickListener(v -> detectCheatBaseAsync(cheatIsPsp));
        LayoutParams abLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        abLp.leftMargin = UiStyle.dpInt(ctx, 6f);
        baseRow.addView(autoBaseBtn, abLp);
        LayoutParams brLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        brLp.bottomMargin = UiStyle.dpInt(ctx, 6f);
        body.addView(baseRow, brLp);

        cheatCodeEditText = makeOverlayEditText(ctx, "GBA: 82025A00 0063 或 02025A00:000F423F", 5);
        cheatCodeEditText.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                updateCheatParseInfo();
            }
        });
        LayoutParams ceLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        ceLp.bottomMargin = UiStyle.dpInt(ctx, 5f);
        body.addView(cheatCodeEditText, ceLp);

        LinearLayout toolRow = new LinearLayout(ctx);
        toolRow.setOrientation(HORIZONTAL);
        toolRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView pasteBtn = UiStyle.makeButton(
                ctx, "粘贴剪贴板", UiStyle.ACCENT_BG, UiStyle.ACCENT_BG_PRESSED,
                UiStyle.ACCENT, UiStyle.TEXT_PRIMARY, 10.5f, 5f
        );
        pasteBtn.setMinHeight(UiStyle.dpInt(ctx, 34f));
        pasteBtn.setOnClickListener(v -> {
            String clip = readClipboardText();
            if (clip.isEmpty()) {
                showFeedback("剪贴板为空");
                return;
            }
            cheatCodeEditText.setText(clip);
            cheatCodeEditText.setSelection(clip.length());
            updateCheatParseInfo();
        });
        toolRow.addView(pasteBtn, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        TextView clearBtn = UiStyle.makeButton(
                ctx, "清空", UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED,
                UiStyle.BORDER_SUBTLE, UiStyle.TEXT_SECONDARY, 10.5f, 5f
        );
        clearBtn.setMinHeight(UiStyle.dpInt(ctx, 34f));
        clearBtn.setOnClickListener(v -> cheatCodeEditText.setText(""));
        LayoutParams clLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        clLp.leftMargin = UiStyle.dpInt(ctx, 5f);
        toolRow.addView(clearBtn, clLp);

        cheatParseInfoTv = new TextView(ctx);
        cheatParseInfoTv.setTextColor(UiStyle.TEXT_MUTED);
        cheatParseInfoTv.setTypeface(Typeface.MONOSPACE);
        cheatParseInfoTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        cheatParseInfoTv.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        cheatParseInfoTv.setSingleLine(true);
        LayoutParams piLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        piLp.leftMargin = UiStyle.dpInt(ctx, 6f);
        toolRow.addView(cheatParseInfoTv, piLp);
        LayoutParams trLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        trLp.bottomMargin = UiStyle.dpInt(ctx, 6f);
        body.addView(toolRow, trLp);

        cheatStatusTv = new TextView(ctx);
        cheatStatusTv.setTextColor(UiStyle.TEXT_MUTED);
        cheatStatusTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        LayoutParams stLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        stLp.bottomMargin = UiStyle.dpInt(ctx, 6f);
        body.addView(cheatStatusTv, stLp);

        // Bottom actions: [立即写入] | [加入地址表]
        LinearLayout footRow = new LinearLayout(ctx);
        footRow.setOrientation(HORIZONTAL);
        TextView writeNowBtn = UiStyle.makeButton(
                ctx, "立即写入", UiStyle.SUCCESS_BG, UiStyle.SUCCESS_PRESSED,
                UiStyle.SUCCESS, UiStyle.TEXT_PRIMARY, 11.5f, 6f
        );
        writeNowBtn.setTypeface(null, Typeface.BOLD);
        writeNowBtn.setMinHeight(UiStyle.dpInt(ctx, 40f));
        writeNowBtn.setOnClickListener(v -> executeCheatWriteAll());
        footRow.addView(writeNowBtn, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView addAddrBtn = UiStyle.makeButton(
                ctx, "加入地址表", UiStyle.ACCENT_BG, UiStyle.ACCENT_BG_PRESSED,
                UiStyle.ACCENT, UiStyle.TEXT_PRIMARY, 11.5f, 6f
        );
        addAddrBtn.setTypeface(null, Typeface.BOLD);
        addAddrBtn.setMinHeight(UiStyle.dpInt(ctx, 40f));
        addAddrBtn.setOnClickListener(v -> executeCheatAddToTable());
        LayoutParams aaLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        aaLp.leftMargin = UiStyle.dpInt(ctx, 6f);
        footRow.addView(addAddrBtn, aaLp);
        card.addView(footRow, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        );
        int margin = UiStyle.dpInt(ctx, 10f);
        cardLp.setMargins(margin, margin, margin, margin);
        scrim.addView(card, cardLp);
        return scrim;
    }

    private void syncCheatConsoleTabs() {
        Context ctx = getContext();
        if (cheatGbaTabBtn != null) {
            boolean active = !cheatIsPsp;
            cheatGbaTabBtn.setTextColor(active ? UiStyle.HEX_AMBER : UiStyle.TEXT_SECONDARY);
            cheatGbaTabBtn.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
            cheatGbaTabBtn.setBackground(active
                    ? UiStyle.roundedRect(ctx, UiStyle.HEX_AMBER_BG, UiStyle.HEX_AMBER, 1f, 5f)
                    : UiStyle.selectableRounded(ctx, 0x00000000, UiStyle.BG_SURFACE_PRESSED, 0, 0f, 5f));
        }
        if (cheatPspTabBtn != null) {
            boolean active = cheatIsPsp;
            cheatPspTabBtn.setTextColor(active ? UiStyle.HEX_AMBER : UiStyle.TEXT_SECONDARY);
            cheatPspTabBtn.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
            cheatPspTabBtn.setBackground(active
                    ? UiStyle.roundedRect(ctx, UiStyle.HEX_AMBER_BG, UiStyle.HEX_AMBER, 1f, 5f)
                    : UiStyle.selectableRounded(ctx, 0x00000000, UiStyle.BG_SURFACE_PRESSED, 0, 0f, 5f));
        }
        if (cheatCodeEditText != null) {
            cheatCodeEditText.setHint(cheatIsPsp
                    ? "PSP CWCheat: 0x20123456 0x000003E7 或 _L 0x20123456 0x000003E7"
                    : "GBA: 82025A00 0063 / 32025A00 0063 / 02025A00:000F423F");
        }
    }

    private void openCheatOverlay() {
        if (cheatOverlay == null) return;
        closeAllOverlays();
        keypadVisible = false;
        updateKeypadVisibility();
        syncCheatConsoleTabs();
        cheatStatusTv.setText("支持明文写码直接换算宿主内存地址写入或加入地址表");
        cheatOverlay.setVisibility(VISIBLE);
        syncTextInputFocus();
        detectCheatBaseAsync(cheatIsPsp);
        updateCheatParseInfo();
    }

    private void closeCheatOverlay() {
        if (cheatOverlay != null && cheatOverlay.getVisibility() != GONE) {
            cheatOverlay.setVisibility(GONE);
            syncTextInputFocus();
        }
    }

    private void detectCheatBaseAsync(final boolean forPsp) {
        final int gen = ++cheatGen;
        // 1. Prefer currently locked SCOPE_RANGE base if active
        if (activeScopeMode == Native.SCOPE_RANGE
                && activeScopeStart != 0L
                && ValueFormat.compareUnsignedLong(activeScopeEnd, activeScopeStart) > 0) {
            long sz = activeScopeEnd - activeScopeStart;
            cheatDetectedRegionSize = sz;
            cheatBaseEditText.setText(formatAddr(activeScopeStart));
            cheatBaseHintTv.setText("已取当前锁区基址: " + activeScopeShortLabel
                    + " (" + RegionHelper.formatSize(sz) + ")");
            cheatBaseHintTv.setTextColor(UiStyle.SCOPE_EMERALD);
            return;
        }
        cheatBaseHintTv.setText("正在自动匹配 " + (forPsp ? "PSP 32MB/64MB" : "GBA 288KB/256KB") + " 模拟器 RAM 基址...");
        cheatBaseHintTv.setTextColor(UiStyle.TEXT_MUTED);
        executeSafe(ioExecutor, () -> {
            RegionHelper.RegionInfo best = null;
            try {
                String[] maps = Native.scannableMaps();
                List<RegionHelper.RegionInfo> emus = RegionHelper.recommendEmulatorRegions(maps);
                if (!forPsp) {
                    for (RegionHelper.RegionInfo r : emus) {
                        if (r.size == 288L * 1024L) { best = r; break; }
                    }
                    if (best == null) {
                        for (RegionHelper.RegionInfo r : emus) {
                            if (r.size == 256L * 1024L) { best = r; break; }
                        }
                    }
                    if (best == null) {
                        for (RegionHelper.RegionInfo r : emus) {
                            if (r.emuHint != null && r.emuHint.toUpperCase(Locale.US).contains("GBA")) {
                                best = r; break;
                            }
                        }
                    }
                } else {
                    for (RegionHelper.RegionInfo r : emus) {
                        if (r.size == 32L * 1024L * 1024L) { best = r; break; }
                    }
                    if (best == null) {
                        for (RegionHelper.RegionInfo r : emus) {
                            if (r.size == 64L * 1024L * 1024L) { best = r; break; }
                        }
                    }
                    if (best == null) {
                        for (RegionHelper.RegionInfo r : emus) {
                            if (r.emuHint != null && r.emuHint.toUpperCase(Locale.US).contains("PSP")) {
                                best = r; break;
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            final RegionHelper.RegionInfo fBest = best;
            mainHandler.post(() -> {
                if (gen != cheatGen || cheatBaseHintTv == null) return;
                if (fBest != null) {
                    cheatDetectedRegionSize = fBest.size;
                    cheatBaseEditText.setText(formatAddr(fBest.start));
                    cheatBaseHintTv.setText("自动匹配: " + fBest.emuHint
                            + " · " + RegionHelper.formatSize(fBest.size));
                    cheatBaseHintTv.setTextColor(UiStyle.SCOPE_EMERALD);
                } else {
                    cheatDetectedRegionSize = 0L;
                    cheatBaseHintTv.setText("未自动匹配到 " + (forPsp ? "PSP" : "GBA") + " RAM，请先锁区或手填 0x 基址");
                    cheatBaseHintTv.setTextColor(UiStyle.HEX_AMBER);
                }
            });
        });
    }

    private static String normalizeCwCheatInput(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(raw.length());
        String[] lines = raw.split("\r?\n", -1);
        for (String line : lines) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("_C") || t.startsWith("_S") || t.startsWith("_G")) {
                continue;
            }
            if ((t.startsWith("_L ") || t.startsWith("_l ") || t.startsWith("_L\t") || t.startsWith("_l\t"))) {
                t = t.substring(2).trim();
            }
            sb.append(t).append('\n');
        }
        return sb.toString();
    }

    private List<ResolvedCheatWrite> parseCurrentCheatItems(long hostBase) {
        List<ResolvedCheatWrite> out = new ArrayList<>();
        String text = cheatCodeEditText != null && cheatCodeEditText.getText() != null
                ? cheatCodeEditText.getText().toString() : "";
        if (text.trim().isEmpty()) return out;

        if (!cheatIsPsp) {
            List<GbaCheat.Entry> entries = GbaCheat.parse(text);
            boolean useCombined = (cheatDetectedRegionSize >= 288L * 1024L);
            for (GbaCheat.Entry e : entries) {
                long off = useCombined ? e.combinedOffset : e.offset;
                if (!useCombined && e.region == GbaCheat.REGION_IWRAM && cheatDetectedRegionSize == 256L * 1024L) {
                    continue;
                }
                long hostAddr = hostBase + off;
                String lbl = "GBA#" + Long.toHexString(e.guestAddr).toUpperCase(Locale.US);
                out.add(new ResolvedCheatWrite(hostAddr, off, e.nativeType, e.signedValue, e.rawValue, lbl));
            }
        } else {
            CwCheat.Code[] codes = CwCheat.parse(normalizeCwCheatInput(text));
            if (codes != null) {
                for (CwCheat.Code c : codes) {
                    int w = CwCheat.byteWidth(c.codeType);
                    if (w <= 0) continue;
                    int nt = (w == 1) ? Native.T_I8 : (w == 2 ? Native.T_I16 : Native.T_I32);
                    long off;
                    try {
                        off = (c.address >= 0x08800000L)
                                ? CwCheat.relativeOffset(c, 0x08800000L)
                                : CwCheat.relativeOffset(c, 0L);
                    } catch (ArithmeticException ex) {
                        continue;
                    }
                    long hostAddr = hostBase + off;
                    long signedVal = rawToSignedLong(c.value, nt);
                    String lbl = "PSP#" + Long.toHexString(c.address).toUpperCase(Locale.US);
                    out.add(new ResolvedCheatWrite(hostAddr, off, nt, signedVal, c.value, lbl));
                }
            }
        }
        return out;
    }

    private void updateCheatParseInfo() {
        if (cheatParseInfoTv == null) return;
        List<ResolvedCheatWrite> items = parseCurrentCheatItems(0L);
        if (items.isEmpty()) {
            cheatParseInfoTv.setText("有效写码: 0 条");
            cheatParseInfoTv.setTextColor(UiStyle.TEXT_MUTED);
        } else {
            cheatParseInfoTv.setText("解析到 " + items.size() + " 条写码");
            cheatParseInfoTv.setTextColor(UiStyle.SCOPE_EMERALD);
        }
    }

    private Long parseCheatHostBase() {
        String s = cheatBaseEditText != null && cheatBaseEditText.getText() != null
                ? cheatBaseEditText.getText().toString().trim() : "";
        if (s.isEmpty()) {
            showFeedback("请先自动匹配或填写 0x 宿主基址");
            return null;
        }
        Long base = parseUnsignedHexLong(s);
        if (base == null || base.longValue() == 0L) {
            showFeedback("基址格式非法，请填写有效十六进制地址");
            return null;
        }
        return base;
    }

    private void executeCheatWriteAll() {
        Long baseObj = parseCheatHostBase();
        if (baseObj == null) return;
        final List<ResolvedCheatWrite> items = parseCurrentCheatItems(baseObj.longValue());
        if (items.isEmpty()) {
            showFeedback("未解析到有效金手指写码");
            return;
        }
        cheatStatusTv.setText("正在写入 " + items.size() + " 条金手指...");
        boolean submitted = executeSafe(ioExecutor, () -> {
            int ok = 0;
            int fail = 0;
            String err = null;
            try {
                for (ResolvedCheatWrite item : items) {
                    int rc = nativeWriteInt(item.hostAddr, item.nativeType, item.signedValue);
                    if (rc == 1) ok++;
                    else fail++;
                }
            } catch (Throwable t) {
                err = "金手指写入异常: " + t.getMessage();
            }
            final int fOk = ok;
            final int fFail = fail;
            final String fErr = err;
            mainHandler.post(() -> {
                if (fErr != null) {
                    cheatStatusTv.setText(fErr);
                    showFeedback(fErr);
                } else {
                    String msg = "金手指写入完成：成功 " + fOk + " 条" + (fFail > 0 ? ("，失败 " + fFail + " 条") : "");
                    cheatStatusTv.setText(msg);
                    if (!addressEntries.isEmpty()) {
                        pollAddressValuesAsync();
                    }
                    Log.i(Boot.TAG, "[ui] cheat_write psp=" + cheatIsPsp + " ok=" + fOk + " fail=" + fFail);
                    showFeedback(msg);
                }
            });
        });
        if (!submitted) {
            showFeedback("金手指写入任务提交失败");
        }
    }

    private void executeCheatAddToTable() {
        Long baseObj = parseCheatHostBase();
        if (baseObj == null) return;
        List<ResolvedCheatWrite> items = parseCurrentCheatItems(baseObj.longValue());
        if (items.isEmpty()) {
            showFeedback("未解析到有效金手指写码");
            return;
        }
        int added = 0;
        for (ResolvedCheatWrite item : items) {
            boolean exists = false;
            for (AddressEntry existing : addressEntries) {
                if (existing.address == item.hostAddr) {
                    exists = true;
                    break;
                }
            }
            if (exists) continue;
            AddressEntry ae = new AddressEntry(
                    item.label,
                    item.hostAddr,
                    safeTypeName(item.nativeType),
                    formatRawForDisplay(item.signedValue, item.nativeType, effectiveHexMode(item.nativeType)),
                    false
            );
            ae.rawValue = item.signedValue;
            ae.hasRawValue = true;
            addressEntries.add(ae);
            captureAnchorForEntryAsync(ae);
            added++;
        }
        renderAddressTable();
        if (added > 0) {
            pollAddressValuesAsync();
        }
        closeCheatOverlay();
        showFeedback("已将 " + added + " 条金手指加入地址表"
                + (added < items.size() ? ("（跳过 " + (items.size() - added) + " 条重复）") : ""));
    }

    /* ---------- Unity IL2CPP Class & Field Browser Overlay (F-1002) ---------- */

    private FrameLayout buildIl2cppOverlay(Context ctx) {
        FrameLayout scrim = new FrameLayout(ctx);
        scrim.setBackgroundColor(0xCC06090F);
        scrim.setClickable(true);
        scrim.setFocusable(false);
        scrim.setOnClickListener(v -> closeIl2cppOverlay());

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(VERTICAL);
        card.setClickable(true);
        card.setFocusable(false);
        card.setBackground(UiStyle.roundedRect(ctx, UiStyle.BG_PANEL, UiStyle.PROBE_PURPLE, 1.2f, 10f));
        int pad = UiStyle.dpInt(ctx, 10f);
        card.setPadding(pad, pad, pad, pad);

        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams hLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        hLp.bottomMargin = UiStyle.dpInt(ctx, 6f);
        card.addView(header, hLp);

        TextView title = new TextView(ctx);
        title.setText("Unity IL2CPP 类/字段浏览器");
        title.setTextColor(UiStyle.PROBE_PURPLE);
        title.setTypeface(null, Typeface.BOLD);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        title.setSingleLine(true);
        header.addView(title, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView closeBtnOverlay = UiStyle.makeButton(
                ctx, "×", UiStyle.DANGER_BG, UiStyle.DANGER_PRESSED,
                UiStyle.DANGER, UiStyle.TEXT_PRIMARY, 14f, 5f
        );
        closeBtnOverlay.setMinHeight(UiStyle.dpInt(ctx, 36f));
        closeBtnOverlay.setMinWidth(UiStyle.dpInt(ctx, 36f));
        closeBtnOverlay.setOnClickListener(v -> closeIl2cppOverlay());
        header.addView(closeBtnOverlay, new LayoutParams(UiStyle.dpInt(ctx, 36f), LayoutParams.WRAP_CONTENT));

        il2cppOverlaySummaryTv = new TextView(ctx);
        il2cppOverlaySummaryTv.setTextColor(UiStyle.TEXT_SECONDARY);
        il2cppOverlaySummaryTv.setTypeface(Typeface.MONOSPACE);
        il2cppOverlaySummaryTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        LayoutParams sLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        sLp.bottomMargin = UiStyle.dpInt(ctx, 5f);
        card.addView(il2cppOverlaySummaryTv, sLp);

        LinearLayout searchRow = new LinearLayout(ctx);
        searchRow.setOrientation(HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        il2cppKeywordInput = makeOverlayEditText(ctx, "类名关键词 (如 Player / Gold，留空列前40)", 1);
        searchRow.addView(il2cppKeywordInput, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView pasteKwBtn = UiStyle.makeButton(
                ctx, "粘", UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED,
                UiStyle.BORDER_SUBTLE, UiStyle.TEXT_SECONDARY, 11f, 5f
        );
        pasteKwBtn.setMinHeight(UiStyle.dpInt(ctx, 40f));
        pasteKwBtn.setOnClickListener(v -> {
            String clip = readClipboardText().trim();
            if (!clip.isEmpty()) {
                il2cppKeywordInput.setText(clip);
                il2cppKeywordInput.setSelection(clip.length());
            }
        });
        LayoutParams pkLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        pkLp.leftMargin = UiStyle.dpInt(ctx, 4f);
        searchRow.addView(pasteKwBtn, pkLp);

        TextView queryBtn = UiStyle.makeButton(
                ctx, "查询", UiStyle.PROBE_BG, UiStyle.PROBE_PRESSED,
                UiStyle.PROBE_PURPLE, UiStyle.TEXT_PRIMARY, 11.5f, 5f
        );
        queryBtn.setTypeface(null, Typeface.BOLD);
        queryBtn.setMinHeight(UiStyle.dpInt(ctx, 40f));
        queryBtn.setOnClickListener(v -> searchIl2cppClassesAsync());
        LayoutParams qLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        qLp.leftMargin = UiStyle.dpInt(ctx, 5f);
        searchRow.addView(queryBtn, qLp);
        LayoutParams srLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        srLp.bottomMargin = UiStyle.dpInt(ctx, 6f);
        card.addView(searchRow, srLp);

        ScrollView scroll = new ScrollView(ctx);
        scroll.setBackground(UiStyle.roundedRect(ctx, UiStyle.BG_INPUT, UiStyle.BORDER_SUBTLE, 1f, 6f));
        int sPad = UiStyle.dpInt(ctx, 6f);
        scroll.setPadding(sPad, sPad, sPad, sPad);
        il2cppResultsBox = new LinearLayout(ctx);
        il2cppResultsBox.setOrientation(VERTICAL);
        scroll.addView(il2cppResultsBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(scroll, new LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        );
        int margin = UiStyle.dpInt(ctx, 10f);
        cardLp.setMargins(margin, margin, margin, margin);
        scrim.addView(card, cardLp);
        return scrim;
    }

    private void openIl2cppOverlay() {
        if (il2cppOverlay == null) return;
        closeAllOverlays();
        keypadVisible = false;
        updateKeypadVisibility();
        il2cppOverlaySummaryTv.setText((il2cppInfo != null && !il2cppInfo.isEmpty())
                ? ("探测结果: " + il2cppInfo)
                : "输入类名关键词查询 Unity IL2CPP 类与字段偏移（最多 40 条）");
        il2cppOverlay.setVisibility(VISIBLE);
        syncTextInputFocus();
        searchIl2cppClassesAsync();
    }

    private void closeIl2cppOverlay() {
        if (il2cppOverlay != null && il2cppOverlay.getVisibility() != GONE) {
            il2cppOverlay.setVisibility(GONE);
            syncTextInputFocus();
        }
    }

    private void searchIl2cppClassesAsync() {
        if (il2cppResultsBox == null) return;
        final int gen = ++il2cppGen;
        final String kw = il2cppKeywordInput != null && il2cppKeywordInput.getText() != null
                ? il2cppKeywordInput.getText().toString().trim() : "";
        il2cppResultsBox.removeAllViews();

        TextView loading = new TextView(getContext());
        loading.setText("正在枚举 IL2CPP 类" + (kw.isEmpty() ? "（前 40 条）..." : ("（关键词: " + kw + "）...")));
        loading.setTextColor(UiStyle.TEXT_MUTED);
        loading.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        loading.setGravity(Gravity.CENTER);
        loading.setPadding(UiStyle.dpInt(getContext(), 10f), UiStyle.dpInt(getContext(), 18f),
                UiStyle.dpInt(getContext(), 10f), UiStyle.dpInt(getContext(), 18f));
        il2cppResultsBox.addView(loading, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        boolean submitted = executeSafe(ioExecutor, () -> {
            String[] rows = null;
            String err = null;
            try {
                rows = Native.il2cppSearchClasses(kw, 40);
            } catch (UnsatisfiedLinkError ule) {
                err = "Native 库缺少 il2cppSearchClasses 接口";
            } catch (Throwable t) {
                err = "IL2CPP 查询异常: " + t.getMessage();
            }
            final String[] fRows = rows;
            final String fErr = err;
            mainHandler.post(() -> {
                if (gen != il2cppGen || il2cppResultsBox == null) return;
                renderIl2cppResults(kw, fRows, fErr);
            });
        });
        if (!submitted) {
            renderIl2cppResults(kw, null, "查询任务提交失败");
        }
    }

    private void renderIl2cppResults(String keyword, String[] rows, String err) {
        Context ctx = getContext();
        il2cppResultsBox.removeAllViews();
        if (err != null && !err.isEmpty()) {
            TextView warn = new TextView(ctx);
            warn.setText(err);
            warn.setTextColor(UiStyle.HEX_AMBER);
            warn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            warn.setPadding(UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 10f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 10f));
            il2cppResultsBox.addView(warn, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
            return;
        }
        if (rows == null || rows.length == 0) {
            il2cppOverlaySummaryTv.setText("命中 0 个类");
            TextView empty = new TextView(ctx);
            empty.setText(keyword.isEmpty()
                    ? "未找到任何 IL2CPP 类（当前进程可能不是 Unity IL2CPP 游戏，或 libil2cpp.so 尚未加载）"
                    : ("未找到包含「" + keyword + "」的 IL2CPP 类，或当前进程非 Unity IL2CPP"));
            empty.setTextColor(UiStyle.TEXT_MUTED);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            empty.setPadding(UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 12f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 12f));
            il2cppResultsBox.addView(empty, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
            return;
        }
        il2cppOverlaySummaryTv.setText("命中 " + rows.length + " 个类"
                + (keyword.isEmpty() ? "（最多 40 条）" : (" · 关键词: " + keyword)));

        int pH = UiStyle.dpInt(ctx, 8f);
        int pV = UiStyle.dpInt(ctx, 6f);
        for (String raw : rows) {
            if (raw == null || raw.isEmpty()) continue;
            int bar = raw.indexOf('|');
            final String clsName = (bar >= 0) ? raw.substring(0, bar) : raw;
            String fieldsRaw = (bar >= 0 && bar + 1 < raw.length()) ? raw.substring(bar + 1) : "";

            StringBuilder fieldsFmt = new StringBuilder();
            if (!fieldsRaw.isEmpty()) {
                String[] parts = fieldsRaw.split(";");
                for (String p : parts) {
                    String trimmed = p.trim();
                    if (trimmed.isEmpty()) continue;
                    if (fieldsFmt.length() > 0) fieldsFmt.append('\n');
                    int col = trimmed.lastIndexOf(':');
                    if (col > 0 && col + 1 < trimmed.length()) {
                        fieldsFmt.append("  ").append(trimmed.substring(0, col))
                                .append("  ").append(trimmed.substring(col + 1));
                    } else {
                        fieldsFmt.append("  ").append(trimmed);
                    }
                }
            }
            final String fieldsStr = fieldsFmt.length() > 0 ? fieldsFmt.toString() : "  (无实例字段)";

            LinearLayout itemCard = new LinearLayout(ctx);
            itemCard.setOrientation(VERTICAL);
            itemCard.setBackground(UiStyle.roundedRect(ctx, UiStyle.BG_SURFACE, UiStyle.BORDER_SUBTLE, 0.9f, 6f));
            itemCard.setPadding(pH, pV, pH, pV);

            LinearLayout topRow = new LinearLayout(ctx);
            topRow.setOrientation(HORIZONTAL);
            topRow.setGravity(Gravity.CENTER_VERTICAL);
            itemCard.addView(topRow, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

            TextView clsTv = new TextView(ctx);
            clsTv.setText(clsName);
            clsTv.setTextColor(UiStyle.ACCENT);
            clsTv.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
            clsTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            topRow.addView(clsTv, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

            TextView copyBtn = UiStyle.makeButton(
                    ctx, "复制", UiStyle.BG_INPUT, UiStyle.BG_SURFACE_PRESSED,
                    UiStyle.BORDER_SUBTLE, UiStyle.TEXT_SECONDARY, 9.5f, 4f
            );
            copyBtn.setPadding(UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 2f),
                    UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 2f));
            copyBtn.setOnClickListener(v -> {
                if (writeClipboardText(clsName, clsName + "\n" + fieldsStr)) {
                    showFeedback("已复制 " + clsName);
                }
            });
            LayoutParams cpLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            cpLp.leftMargin = UiStyle.dpInt(ctx, 6f);
            topRow.addView(copyBtn, cpLp);

            TextView fldTv = new TextView(ctx);
            fldTv.setText(fieldsStr);
            fldTv.setTextColor(UiStyle.TEXT_SECONDARY);
            fldTv.setTypeface(Typeface.MONOSPACE);
            fldTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
            LayoutParams fLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            fLp.topMargin = UiStyle.dpInt(ctx, 3f);
            itemCard.addView(fldTv, fLp);

            LayoutParams icLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            icLp.bottomMargin = UiStyle.dpInt(ctx, 5f);
            il2cppResultsBox.addView(itemCard, icLp);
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
        private static final int ROW_STATE_DRIFTED = 4;

        private final class AddressViewHolder {
            final LinearLayout row;
            final TextView labelTv;
            final TextView typeTv;
            final TextView xorBadge;
            final TextView ptrBadge;
            final TextView driftBadge;
            final TextView frozenBadge;
            final TextView addrTv;
            final TextView minusBtn;
            final TextView valBtn;
            final TextView plusBtn;
            final TextView hexBtn;
            final TextView probeBtn;
            final TextView relocateBtn;
            final TextView ptrBtn;
            final TextView freezeModeBtn;
            final TextView freezeBtn;
            final TextView delBtn;

            final Drawable rowBgNormal;
            final Drawable rowBgFrozen;
            final Drawable rowBgProbing;
            final Drawable rowBgEditing;
            final Drawable rowBgDrifted;
            final Drawable valBgNormal;
            final Drawable valBgFrozen;
            final Drawable probeBgNormal;
            final Drawable probeBgActive;
            final Drawable relocateBgNormal;
            final Drawable relocateBgDrifted;
            final Drawable ptrBgNormal;
            final Drawable ptrBgBound;
            final Drawable freezeModeBgNormal;
            final Drawable freezeModeBgCustom;
            final Drawable freezeModeBgFrozen;
            final Drawable freezeBgNormal;
            final Drawable freezeBgFrozen;
            final Drawable freezeBgDisabled;
            final Drawable delBgNormal;
            final Drawable delBgConfirm;

            int rowState = -1;
            int valState = -1;
            int probeState = -1;
            int relocateState = -1;
            int ptrState = -1;
            int freezeModeState = -1;
            int freezeState = -1;
            int delState = -1;

            boolean boundValid = false;
            int boundIndex = -1;
            long boundAddr = 0L;
            int boundTypeCode = Native.T_I32;
            boolean boundXorActive = false;
            long boundXorKey = 0L;

            AddressViewHolder(
                    Context ctx,
                    LinearLayout row,
                    TextView labelTv,
                    TextView typeTv,
                    TextView xorBadge,
                    TextView ptrBadge,
                    TextView driftBadge,
                    TextView frozenBadge,
                    TextView addrTv,
                    TextView minusBtn,
                    TextView valBtn,
                    TextView plusBtn,
                    TextView hexBtn,
                    TextView probeBtn,
                    TextView relocateBtn,
                    TextView ptrBtn,
                    TextView freezeModeBtn,
                    TextView freezeBtn,
                    TextView delBtn
            ) {
                this.row = row;
                this.labelTv = labelTv;
                this.typeTv = typeTv;
                this.xorBadge = xorBadge;
                this.ptrBadge = ptrBadge;
                this.driftBadge = driftBadge;
                this.frozenBadge = frozenBadge;
                this.addrTv = addrTv;
                this.minusBtn = minusBtn;
                this.valBtn = valBtn;
                this.plusBtn = plusBtn;
                this.hexBtn = hexBtn;
                this.probeBtn = probeBtn;
                this.relocateBtn = relocateBtn;
                this.ptrBtn = ptrBtn;
                this.freezeModeBtn = freezeModeBtn;
                this.freezeBtn = freezeBtn;
                this.delBtn = delBtn;

                this.rowBgNormal = UiStyle.roundedRect(ctx, UiStyle.BG_SURFACE, UiStyle.BORDER_SUBTLE, 1f, 6f);
                this.rowBgFrozen = UiStyle.roundedRect(ctx, UiStyle.BG_FROZEN_ROW, UiStyle.HEX_AMBER, 1.4f, 6f);
                this.rowBgProbing = UiStyle.roundedRect(ctx, UiStyle.BG_PROBE_ROW, UiStyle.PROBE_PURPLE, 1.4f, 6f);
                this.rowBgEditing = UiStyle.roundedRect(ctx, UiStyle.BG_SURFACE, UiStyle.ACCENT, 1.4f, 6f);
                this.rowBgDrifted = UiStyle.roundedRect(ctx, UiStyle.BG_FROZEN_ROW, UiStyle.HEX_AMBER, 1.3f, 6f);

                this.valBgNormal = UiStyle.selectableRounded(ctx, UiStyle.BG_INPUT, UiStyle.BG_SURFACE_PRESSED, UiStyle.ACCENT, 1f, 5f);
                this.valBgFrozen = UiStyle.selectableRounded(ctx, UiStyle.BG_INPUT, UiStyle.BG_SURFACE_PRESSED, UiStyle.HEX_AMBER, 1f, 5f);

                this.probeBgNormal = UiStyle.selectableRounded(ctx, UiStyle.PROBE_BG, UiStyle.PROBE_PRESSED, UiStyle.PROBE_PURPLE, 1f, 4f);
                this.probeBgActive = UiStyle.selectableRounded(ctx, UiStyle.DANGER_BG, UiStyle.DANGER_PRESSED, UiStyle.DANGER, 1f, 4f);

                this.relocateBgNormal = UiStyle.selectableRounded(ctx, UiStyle.SCOPE_BG, UiStyle.SCOPE_PRESSED, UiStyle.SCOPE_EMERALD, 1f, 4f);
                this.relocateBgDrifted = UiStyle.selectableRounded(ctx, UiStyle.HEX_AMBER_BG, UiStyle.HEX_AMBER_PRESSED, UiStyle.HEX_AMBER, 1.2f, 4f);

                this.ptrBgNormal = UiStyle.selectableRounded(ctx, UiStyle.BG_INPUT, UiStyle.BG_SURFACE_PRESSED, UiStyle.BORDER_SUBTLE, 1f, 4f);
                this.ptrBgBound = UiStyle.selectableRounded(ctx, UiStyle.XOR_BG, UiStyle.XOR_PRESSED, UiStyle.XOR_CYAN, 1f, 4f);

                this.freezeModeBgNormal = UiStyle.selectableRounded(ctx, UiStyle.BG_INPUT, UiStyle.BG_SURFACE_PRESSED, UiStyle.BORDER_SUBTLE, 1f, 4f);
                this.freezeModeBgCustom = UiStyle.selectableRounded(ctx, UiStyle.ACCENT_BG, UiStyle.ACCENT_BG_PRESSED, UiStyle.ACCENT, 1f, 4f);
                this.freezeModeBgFrozen = UiStyle.selectableRounded(ctx, UiStyle.HEX_AMBER_BG, UiStyle.HEX_AMBER_PRESSED, UiStyle.HEX_AMBER, 1f, 4f);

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
                        return new StepTarget(boundAddr, boundTypeCode, -1, boundXorActive, boundXorKey);
                    }

                    @Override
                    public boolean matches(StepTarget captured) {
                        return captured != null && boundValid
                                && boundAddr == captured.addr
                                && boundTypeCode == captured.type
                                && boundXorActive == captured.xorActive
                                && boundXorKey == captured.xorKey;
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
                relocateBtn.setOnClickListener(v -> {
                    if (boundValid) triggerRelocateAddressEntry(boundIndex);
                });
                ptrBtn.setOnClickListener(v -> {
                    if (boundValid) openPointerPicker(boundIndex);
                });
                freezeModeBtn.setOnClickListener(v -> {
                    if (boundValid) cycleFreezeMode(boundIndex);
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
                else if (state == ROW_STATE_DRIFTED) row.setBackground(rowBgDrifted);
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

            void applyRelocateBg(boolean drifted) {
                int s = drifted ? 1 : 0;
                if (relocateState == s) return;
                relocateState = s;
                relocateBtn.setBackground(drifted ? relocateBgDrifted : relocateBgNormal);
            }

            void applyPtrBg(boolean bound) {
                int s = bound ? 1 : 0;
                if (ptrState == s) return;
                ptrState = s;
                ptrBtn.setBackground(bound ? ptrBgBound : ptrBgNormal);
            }

            void applyFreezeModeBg(int s) {
                if (freezeModeState == s) return;
                freezeModeState = s;
                if (s == 2) freezeModeBtn.setBackground(freezeModeBgFrozen);
                else if (s == 1) freezeModeBtn.setBackground(freezeModeBgCustom);
                else freezeModeBtn.setBackground(freezeModeBgNormal);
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
                    // Landscape sleek 3-line card:
                    // Line 1: [Label] [Type] [XOR?] [PTR?] [⚠搬家?] [❄冻结?]   [Address -> Hex]
                    // Line 2: [−] [Value] [+]  [=] [❄冻结] [×]
                    // Line 3: [HEX] [探针] [追址 / ⚠疑似搬家·追址] [指针 / 指针✓]
                    int gap3 = UiStyle.dpInt(ctx, 3f);
                    int gap4 = UiStyle.dpInt(ctx, 4f);
                    int ctlH = UiStyle.dpInt(ctx, 36f);
                    int subH = UiStyle.dpInt(ctx, 32f);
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

                    TextView xorBadge = new TextView(ctx);
                    xorBadge.setText("XOR");
                    xorBadge.setTextColor(UiStyle.XOR_CYAN);
                    xorBadge.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
                    xorBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
                    xorBadge.setBackground(UiStyle.roundedRect(ctx, UiStyle.XOR_BG, UiStyle.XOR_CYAN, 0.8f, 4f));
                    xorBadge.setPadding(UiStyle.dpInt(ctx, 4f), UiStyle.dpInt(ctx, 1f), UiStyle.dpInt(ctx, 4f), UiStyle.dpInt(ctx, 1f));
                    xorBadge.setVisibility(GONE);
                    LinearLayout.LayoutParams xbLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
                    xbLp.leftMargin = gap4;
                    line1.addView(xorBadge, xbLp);

                    TextView ptrBadge = new TextView(ctx);
                    ptrBadge.setText("PTR");
                    ptrBadge.setTextColor(UiStyle.XOR_CYAN);
                    ptrBadge.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
                    ptrBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
                    ptrBadge.setBackground(UiStyle.roundedRect(ctx, UiStyle.XOR_BG, UiStyle.XOR_CYAN, 0.8f, 4f));
                    ptrBadge.setPadding(UiStyle.dpInt(ctx, 4f), UiStyle.dpInt(ctx, 1f), UiStyle.dpInt(ctx, 4f), UiStyle.dpInt(ctx, 1f));
                    ptrBadge.setVisibility(GONE);
                    LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
                    pbLp.leftMargin = gap4;
                    line1.addView(ptrBadge, pbLp);

                    TextView driftBadge = new TextView(ctx);
                    driftBadge.setText("⚠ 搬家");
                    driftBadge.setTextColor(UiStyle.HEX_AMBER);
                    driftBadge.setTypeface(null, Typeface.BOLD);
                    driftBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
                    driftBadge.setBackground(UiStyle.roundedRect(ctx, UiStyle.HEX_AMBER_BG, UiStyle.HEX_AMBER, 0.8f, 4f));
                    driftBadge.setPadding(UiStyle.dpInt(ctx, 4f), UiStyle.dpInt(ctx, 1f), UiStyle.dpInt(ctx, 4f), UiStyle.dpInt(ctx, 1f));
                    driftBadge.setVisibility(GONE);
                    LinearLayout.LayoutParams dbLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
                    dbLp.leftMargin = gap4;
                    line1.addView(driftBadge, dbLp);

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

                    // Line 2: Stepper + Freeze + Delete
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
                    plLp.rightMargin = UiStyle.dpInt(ctx, 5f);
                    line2.addView(plusBtn, plLp);

                    TextView freezeModeBtn = new TextView(ctx);
                    freezeModeBtn.setText("=");
                    freezeModeBtn.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
                    freezeModeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
                    freezeModeBtn.setGravity(Gravity.CENTER);
                    freezeModeBtn.setSingleLine(true);
                    freezeModeBtn.setClickable(true);
                    freezeModeBtn.setFocusable(false);
                    freezeModeBtn.setMinHeight(ctlH);
                    freezeModeBtn.setMinWidth(UiStyle.dpInt(ctx, 32f));
                    freezeModeBtn.setPadding(UiStyle.dpInt(ctx, 5f), UiStyle.dpInt(ctx, 2f), UiStyle.dpInt(ctx, 5f), UiStyle.dpInt(ctx, 2f));
                    line2.addView(freezeModeBtn, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, ctlH));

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
                    dLp.leftMargin = UiStyle.dpInt(ctx, 5f);
                    line2.addView(delBtn, dLp);

                    // Line 3: [HEX] [探针] [追址] [指针]
                    LinearLayout line3 = new LinearLayout(ctx);
                    line3.setOrientation(HORIZONTAL);
                    line3.setGravity(Gravity.CENTER_VERTICAL);
                    LinearLayout.LayoutParams l3Lp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
                    l3Lp.topMargin = gap3;
                    row.addView(line3, l3Lp);

                    TextView hexBtn = UiStyle.makeButton(
                            ctx, "HEX", UiStyle.ACCENT_BG, UiStyle.ACCENT_BG_PRESSED,
                            UiStyle.ACCENT, UiStyle.TEXT_PRIMARY, 10f, 4f
                    );
                    hexBtn.setMinHeight(subH);
                    hexBtn.setPadding(UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 2f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 2f));
                    line3.addView(hexBtn, new LinearLayout.LayoutParams(0, subH, 0.75f));

                    TextView probeBtn = new TextView(ctx);
                    probeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
                    probeBtn.setGravity(Gravity.CENTER);
                    probeBtn.setSingleLine(true);
                    probeBtn.setClickable(true);
                    probeBtn.setFocusable(false);
                    probeBtn.setMinHeight(subH);
                    probeBtn.setPadding(UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 2f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 2f));
                    LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(0, subH, 0.8f);
                    pLp.leftMargin = gap3;
                    line3.addView(probeBtn, pLp);

                    TextView relocateBtn = new TextView(ctx);
                    relocateBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
                    relocateBtn.setGravity(Gravity.CENTER);
                    relocateBtn.setSingleLine(true);
                    relocateBtn.setEllipsize(TextUtils.TruncateAt.END);
                    relocateBtn.setClickable(true);
                    relocateBtn.setFocusable(false);
                    relocateBtn.setMinHeight(subH);
                    relocateBtn.setPadding(UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 2f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 2f));
                    LinearLayout.LayoutParams relLp = new LinearLayout.LayoutParams(0, subH, 1.35f);
                    relLp.leftMargin = gap3;
                    line3.addView(relocateBtn, relLp);

                    TextView ptrBtn = new TextView(ctx);
                    ptrBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
                    ptrBtn.setGravity(Gravity.CENTER);
                    ptrBtn.setSingleLine(true);
                    ptrBtn.setEllipsize(TextUtils.TruncateAt.END);
                    ptrBtn.setClickable(true);
                    ptrBtn.setFocusable(false);
                    ptrBtn.setMinHeight(subH);
                    ptrBtn.setPadding(UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 2f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 2f));
                    LinearLayout.LayoutParams ptrLp = new LinearLayout.LayoutParams(0, subH, 1.05f);
                    ptrLp.leftMargin = gap3;
                    line3.addView(ptrBtn, ptrLp);

                    holder = new AddressViewHolder(ctx, row, labelTv, typeTv, xorBadge, ptrBadge, driftBadge, frozenBadge, addrTv,
                            minusBtn, valBtn, plusBtn, hexBtn, probeBtn, relocateBtn, ptrBtn, freezeModeBtn, freezeBtn, delBtn);
                    row.setTag(holder);
                    convertView = row;
                } else {
                    int gap4 = UiStyle.dpInt(ctx, 4f);
                    int rowBtnMinH = UiStyle.dpInt(ctx, 42f);
                    int subBtnMinH = UiStyle.dpInt(ctx, 36f);
                    int p = UiStyle.dpInt(ctx, 7f);

                    LinearLayout row = new LinearLayout(ctx);
                    row.setOrientation(VERTICAL);
                    row.setPadding(p, UiStyle.dpInt(ctx, 6f), p, UiStyle.dpInt(ctx, 6f));

                    // Line 1: [Label] [Type] [XOR?] [PTR?] [⚠搬家?] [❄冻结?]   [Address -> Hex]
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

                    TextView xorBadge = new TextView(ctx);
                    xorBadge.setText("XOR");
                    xorBadge.setTextColor(UiStyle.XOR_CYAN);
                    xorBadge.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
                    xorBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
                    xorBadge.setBackground(UiStyle.roundedRect(ctx, UiStyle.XOR_BG, UiStyle.XOR_CYAN, 0.8f, 4f));
                    xorBadge.setPadding(UiStyle.dpInt(ctx, 5f), UiStyle.dpInt(ctx, 1f), UiStyle.dpInt(ctx, 5f), UiStyle.dpInt(ctx, 1f));
                    xorBadge.setVisibility(GONE);
                    LinearLayout.LayoutParams xbLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
                    xbLp.leftMargin = UiStyle.dpInt(ctx, 4f);
                    line1.addView(xorBadge, xbLp);

                    TextView ptrBadge = new TextView(ctx);
                    ptrBadge.setText("PTR");
                    ptrBadge.setTextColor(UiStyle.XOR_CYAN);
                    ptrBadge.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
                    ptrBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
                    ptrBadge.setBackground(UiStyle.roundedRect(ctx, UiStyle.XOR_BG, UiStyle.XOR_CYAN, 0.8f, 4f));
                    ptrBadge.setPadding(UiStyle.dpInt(ctx, 5f), UiStyle.dpInt(ctx, 1f), UiStyle.dpInt(ctx, 5f), UiStyle.dpInt(ctx, 1f));
                    ptrBadge.setVisibility(GONE);
                    LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
                    pbLp.leftMargin = UiStyle.dpInt(ctx, 4f);
                    line1.addView(ptrBadge, pbLp);

                    TextView driftBadge = new TextView(ctx);
                    driftBadge.setText("⚠ 搬家");
                    driftBadge.setTextColor(UiStyle.HEX_AMBER);
                    driftBadge.setTypeface(null, Typeface.BOLD);
                    driftBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
                    driftBadge.setBackground(UiStyle.roundedRect(ctx, UiStyle.HEX_AMBER_BG, UiStyle.HEX_AMBER, 0.8f, 4f));
                    driftBadge.setPadding(UiStyle.dpInt(ctx, 5f), UiStyle.dpInt(ctx, 1f), UiStyle.dpInt(ctx, 5f), UiStyle.dpInt(ctx, 1f));
                    driftBadge.setVisibility(GONE);
                    LinearLayout.LayoutParams dbLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
                    dbLp.leftMargin = UiStyle.dpInt(ctx, 4f);
                    line1.addView(driftBadge, dbLp);

                    TextView frozenBadge = new TextView(ctx);
                    frozenBadge.setText("❄ 冻结中");
                    frozenBadge.setTextColor(UiStyle.HEX_AMBER);
                    frozenBadge.setTypeface(null, Typeface.BOLD);
                    frozenBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
                    frozenBadge.setBackground(UiStyle.roundedRect(ctx, UiStyle.HEX_AMBER_BG, UiStyle.HEX_AMBER, 0.8f, 4f));
                    frozenBadge.setPadding(UiStyle.dpInt(ctx, 5f), UiStyle.dpInt(ctx, 1f), UiStyle.dpInt(ctx, 5f), UiStyle.dpInt(ctx, 1f));
                    LinearLayout.LayoutParams fbLp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
                    fbLp.leftMargin = UiStyle.dpInt(ctx, 4f);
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

                    // Line 3: [HEX] [Probe] [=/≥/≤] [Freeze] [×/确认?]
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
                    hexBtn.setPadding(UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 6f));
                    line3.addView(hexBtn, new LinearLayout.LayoutParams(0, rowBtnMinH, 0.9f));

                    TextView probeBtn = new TextView(ctx);
                    probeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
                    probeBtn.setGravity(Gravity.CENTER);
                    probeBtn.setSingleLine(true);
                    probeBtn.setClickable(true);
                    probeBtn.setFocusable(false);
                    probeBtn.setMinHeight(rowBtnMinH);
                    probeBtn.setPadding(UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 6f));
                    LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(0, rowBtnMinH, 0.9f);
                    pLp.leftMargin = gap4;
                    line3.addView(probeBtn, pLp);

                    TextView freezeModeBtn = new TextView(ctx);
                    freezeModeBtn.setText("=");
                    freezeModeBtn.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
                    freezeModeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
                    freezeModeBtn.setGravity(Gravity.CENTER);
                    freezeModeBtn.setSingleLine(true);
                    freezeModeBtn.setClickable(true);
                    freezeModeBtn.setFocusable(false);
                    freezeModeBtn.setMinHeight(rowBtnMinH);
                    freezeModeBtn.setMinWidth(rowBtnMinH);
                    freezeModeBtn.setPadding(UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 6f));
                    LinearLayout.LayoutParams fmLp = new LinearLayout.LayoutParams(rowBtnMinH, rowBtnMinH);
                    fmLp.leftMargin = gap4;
                    line3.addView(freezeModeBtn, fmLp);

                    TextView freezeBtn = new TextView(ctx);
                    freezeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
                    freezeBtn.setGravity(Gravity.CENTER);
                    freezeBtn.setSingleLine(true);
                    freezeBtn.setClickable(true);
                    freezeBtn.setFocusable(false);
                    freezeBtn.setMinHeight(rowBtnMinH);
                    freezeBtn.setPadding(UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 6f), UiStyle.dpInt(ctx, 6f));
                    LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(0, rowBtnMinH, 1.05f);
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
                    dLp.leftMargin = UiStyle.dpInt(ctx, 6f);
                    line3.addView(delBtn, dLp);

                    // Line 4: [追址 / ⚠疑似搬家·点此追址] [1级指针 / 指针✓]
                    LinearLayout line4 = new LinearLayout(ctx);
                    line4.setOrientation(HORIZONTAL);
                    line4.setGravity(Gravity.CENTER_VERTICAL);
                    LinearLayout.LayoutParams l4Lp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
                    l4Lp.topMargin = gap4;
                    row.addView(line4, l4Lp);

                    TextView relocateBtn = new TextView(ctx);
                    relocateBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
                    relocateBtn.setGravity(Gravity.CENTER);
                    relocateBtn.setSingleLine(true);
                    relocateBtn.setEllipsize(TextUtils.TruncateAt.END);
                    relocateBtn.setClickable(true);
                    relocateBtn.setFocusable(false);
                    relocateBtn.setMinHeight(subBtnMinH);
                    relocateBtn.setPadding(UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 4f), UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 4f));
                    line4.addView(relocateBtn, new LinearLayout.LayoutParams(0, subBtnMinH, 1.3f));

                    TextView ptrBtn = new TextView(ctx);
                    ptrBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
                    ptrBtn.setGravity(Gravity.CENTER);
                    ptrBtn.setSingleLine(true);
                    ptrBtn.setEllipsize(TextUtils.TruncateAt.END);
                    ptrBtn.setClickable(true);
                    ptrBtn.setFocusable(false);
                    ptrBtn.setMinHeight(subBtnMinH);
                    ptrBtn.setPadding(UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 4f), UiStyle.dpInt(ctx, 8f), UiStyle.dpInt(ctx, 4f));
                    LinearLayout.LayoutParams ptrLp = new LinearLayout.LayoutParams(0, subBtnMinH, 1.0f);
                    ptrLp.leftMargin = gap4;
                    line4.addView(ptrBtn, ptrLp);

                    holder = new AddressViewHolder(ctx, row, labelTv, typeTv, xorBadge, ptrBadge, driftBadge, frozenBadge, addrTv,
                            minusBtn, valBtn, plusBtn, hexBtn, probeBtn, relocateBtn, ptrBtn, freezeModeBtn, freezeBtn, delBtn);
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
            boolean isDrifted = entry.anchorDrifted;
            boolean isPtrBound = entry.pointerBound;
            boolean isConfirmDel = (hasPendingDelete && pendingDeleteAddress == entry.address);

            holder.boundValid = true;
            holder.boundIndex = position;
            holder.boundAddr = entry.address;
            holder.boundTypeCode = typeCode;
            holder.boundXorActive = entry.xorActive && isIntType(typeCode);
            holder.boundXorKey = entry.xorKey;

            int rowBgState = isEditing ? ROW_STATE_EDITING
                    : (isProbing ? ROW_STATE_PROBING
                    : (isDrifted ? ROW_STATE_DRIFTED
                    : (isFrozen ? ROW_STATE_FROZEN : ROW_STATE_NORMAL)));
            holder.applyRowBg(rowBgState);

            holder.labelTv.setText(entry.label);
            holder.labelTv.setTextColor((isFrozen || isDrifted) ? UiStyle.HEX_AMBER : UiStyle.TEXT_PRIMARY);
            holder.typeTv.setText(entry.type);
            if (entry.xorActive && isIntType(typeCode)) {
                holder.xorBadge.setText("XOR:" + formatShortHexKey(entry.xorKey, typeCode));
                holder.xorBadge.setVisibility(VISIBLE);
            } else {
                holder.xorBadge.setVisibility(GONE);
            }
            if (isPtrBound) {
                holder.ptrBadge.setText("PTR" + formatHexOffset(entry.pointerOffset));
                holder.ptrBadge.setVisibility(VISIBLE);
            } else {
                holder.ptrBadge.setVisibility(GONE);
            }
            holder.driftBadge.setVisibility(isDrifted ? VISIBLE : GONE);
            holder.frozenBadge.setVisibility(isFrozen ? VISIBLE : GONE);
            holder.frozenBadge.setText((isProbing && probePausedFreeze && probePausedFreezeAddr == entry.address)
                    ? "❄ 暂停中"
                    : ("❄ " + freezeModeSymbol(entry.freezeMode) + freezeModeDesc(entry.freezeMode)));
            holder.addrTv.setText(formatAddr(entry.address));

            holder.valBtn.setText(entry.value);
            holder.valBtn.setTextColor(isFrozen ? UiStyle.HEX_AMBER
                    : (entry.xorActive ? UiStyle.XOR_CYAN : UiStyle.TEXT_PRIMARY));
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

            boolean relocating = relocateInFlightEntries.contains(entry);
            holder.relocateBtn.setEnabled(!isProbing && !relocating);
            holder.relocateBtn.setAlpha((isProbing || relocating) ? 0.5f : 1f);
            if (relocating) {
                holder.relocateBtn.setText("追址中...");
            } else if (isDrifted) {
                holder.relocateBtn.setText(isLandRow ? "⚠ 疑似搬家·追址" : "⚠ 疑似搬家·点此追址");
            } else {
                holder.relocateBtn.setText("追址");
            }
            holder.relocateBtn.setTextColor(isDrifted ? UiStyle.HEX_AMBER : UiStyle.SCOPE_EMERALD);
            holder.relocateBtn.setTypeface(null, isDrifted ? Typeface.BOLD : Typeface.NORMAL);
            holder.applyRelocateBg(isDrifted);

            holder.ptrBtn.setEnabled(!isProbing);
            holder.ptrBtn.setAlpha(isProbing ? 0.5f : 1f);
            if (isPtrBound) {
                holder.ptrBtn.setText("指针✓ " + formatHexOffset(entry.pointerOffset));
                holder.ptrBtn.setTextColor(UiStyle.XOR_CYAN);
                holder.ptrBtn.setTypeface(null, Typeface.BOLD);
            } else {
                holder.ptrBtn.setText(isLandRow ? "指针" : "1级指针");
                holder.ptrBtn.setTextColor(UiStyle.TEXT_SECONDARY);
                holder.ptrBtn.setTypeface(null, Typeface.NORMAL);
            }
            holder.applyPtrBg(isPtrBound);

            boolean freezeDisabled = isProbing || freezeInFlightAddrs.contains(entry.address);
            holder.freezeModeBtn.setEnabled(!freezeDisabled);
            holder.freezeModeBtn.setAlpha(freezeDisabled ? 0.45f : 1f);
            holder.freezeModeBtn.setText(freezeModeSymbol(entry.freezeMode));
            if (isFrozen) {
                holder.freezeModeBtn.setTextColor(UiStyle.HEX_AMBER);
                holder.applyFreezeModeBg(2);
            } else if (entry.freezeMode != Native.FREEZE_EQ) {
                holder.freezeModeBtn.setTextColor(UiStyle.ACCENT);
                holder.applyFreezeModeBg(1);
            } else {
                holder.freezeModeBtn.setTextColor(UiStyle.TEXT_SECONDARY);
                holder.applyFreezeModeBg(0);
            }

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
        final boolean fXor = entry.xorActive && fIsInt;
        final long fXorKey = entry.xorKey;
        final int fMode = entry.freezeMode;
        final long fLongVal = entry.freezeIsInt
                ? entry.freezeLongValue
                : (fXor ? RegionHelper.xorDecodeSigned(entry.rawValue, fXorKey, fType)
                : rawToSignedLong(entry.rawValue, fType));
        final double fVal = entry.freezeValue;
        liveFrozenTypeByAddr.put(fAddr, fType);

        boolean submitted = executeSafe(ioExecutor, () -> {
            int rc = 0;
            int cnt = -1;
            try {
                rc = fIsInt
                        ? nativeFreezeExInt(fAddr, fType, fLongVal, fMode, fXor, fXorKey)
                        : nativeFreezeExFloat(fAddr, fType, fVal, fMode);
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
            probePausedFreezeMode = frozenEntry.freezeMode;
            probePausedFreezeXor = frozenEntry.xorActive;
            probePausedFreezeXorKey = frozenEntry.xorKey;
            probePausedFreezeLongVal = frozenEntry.freezeIsInt
                    ? frozenEntry.freezeLongValue
                    : (frozenEntry.xorActive ? RegionHelper.xorDecodeSigned(frozenEntry.rawValue, frozenEntry.xorKey, probePausedFreezeType)
                    : rawToSignedLong(frozenEntry.rawValue, probePausedFreezeType));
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
            final AddressEntry existingForProbe = findAddressEntry(addr);
            final int probeFreezeMode = (existingForProbe != null) ? existingForProbe.freezeMode : Native.FREEZE_EQ;
            final boolean entryHasXor = (existingForProbe != null) && existingForProbe.xorActive && freezeIsInt;
            final long entryXorKey = (existingForProbe != null) ? existingForProbe.xorKey : 0L;
            final boolean tryLookupSessionXor = !entryHasXor
                    && (existingForProbe == null)
                    && freezeIsInt
                    && activeScanXor
                    && activeScanXorRound >= 1
                    && activeScanType == type;
            boolean submitted = executeSafe(ioExecutor, () -> {
                int rc = 0;
                boolean resolvedXorAct = entryHasXor;
                long resolvedXorKey = entryXorKey;
                long freshRaw = result.orig;
                long freezeLongVal = 0L;
                double freezeVal = rawToDouble(result.orig, type);
                int countAfter = -1;
                String err = null;
                try {
                    if (tryLookupSessionXor) {
                        try {
                            if (Native.scanXorActive() && Native.scanXorRound() >= 1) {
                                resolvedXorKey = Native.scanXorKeyForAddr(addr);
                                resolvedXorAct = true;
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                    freezeLongVal = freezeIsInt
                            ? (resolvedXorAct ? RegionHelper.xorDecodeSigned(result.orig, resolvedXorKey, type)
                            : rawToSignedLong(result.orig, type))
                            : 0L;
                    try {
                        if (Native.isMapped(addr)) {
                            freshRaw = Native.readRaw(addr, type);
                            if (freezeIsInt) {
                                freezeLongVal = resolvedXorAct
                                        ? RegionHelper.xorDecodeSigned(freshRaw, resolvedXorKey, type)
                                        : rawToSignedLong(freshRaw, type);
                                freezeVal = (double) freezeLongVal;
                            } else {
                                freezeVal = rawToDouble(freshRaw, type);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    rc = freezeIsInt
                            ? nativeFreezeExInt(addr, type, freezeLongVal, probeFreezeMode, resolvedXorAct, resolvedXorKey)
                            : nativeFreezeExFloat(addr, type, freezeVal, probeFreezeMode);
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
                final boolean finalXorAct = resolvedXorAct;
                final long finalXorKey = resolvedXorKey;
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
                        long dispRaw = finalXorAct
                                ? RegionHelper.xorDecodeSigned(finalRaw, finalXorKey, type)
                                : finalRaw;
                        String valDisp = formatRawForDisplay(dispRaw, type, effectiveHexMode(type));
                        AddressEntry targetEntry = null;
                        for (AddressEntry e : addressEntries) {
                            if (e.address == addr) {
                                targetEntry = e;
                                break;
                            }
                        }
                        if (targetEntry == null) {
                            targetEntry = new AddressEntry(
                                    (finalXorAct ? "探针XOR#" : "探针#") + (nextAddrLabelSeq++),
                                    addr,
                                    safeTypeName(type),
                                    valDisp,
                                    true
                            );
                            targetEntry.xorActive = finalXorAct;
                            targetEntry.xorKey = finalXorKey;
                            targetEntry.freezeMode = probeFreezeMode;
                            addressEntries.add(targetEntry);
                            captureAnchorForEntryAsync(targetEntry);
                        } else if (finalXorAct && !targetEntry.xorActive) {
                            targetEntry.xorActive = true;
                            targetEntry.xorKey = finalXorKey;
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
                                + " type=" + safeTypeName(type) + " xor=" + finalXorAct + " val=" + valDisp + " rc=1");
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
            xorSearchEnabled = false;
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
        settingScope.setText(activeScopeShortLabel + " ▾");
        settingScope.setTextColor(activeScopeMode != Native.SCOPE_ALL ? UiStyle.SCOPE_EMERALD : UiStyle.ACCENT);
        if (settingBigEndian != null) {
            settingBigEndian.setText(bigEndianMode ? "开启 [BE]" : "关闭 [LE]");
            settingBigEndian.setTextColor(bigEndianMode ? UiStyle.HEX_AMBER : UiStyle.TEXT_SECONDARY);
        }
        if (settingOverflowMode != null) {
            settingOverflowMode.setText(overflowModeLabel(overflowMode));
            settingOverflowMode.setTextColor(overflowMode == ValueFormat.OVERFLOW_STRICT
                    ? UiStyle.ACCENT : UiStyle.HEX_AMBER);
        }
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
            hexMode = !isFloatType(currentSelectedType()) && currentSelectedType() != Native.T_ALL && sp.getBoolean("hex_mode", false);
            unsignedMode = sp.getBoolean("unsigned_mode", false);
            floatApproxMode = sp.getBoolean("float_approx_mode", false);
            bigEndianMode = sp.getBoolean("big_endian_mode", false);
            overflowMode = normalizeOverflowMode(sp.getInt(PREF_OVERFLOW_MODE, ValueFormat.OVERFLOW_STRICT));
            probeDurationIdx = clampIdx(sp.getInt("probe_duration_idx", 1), PROBE_DURATIONS_MS.length);
            autoCollapseEnabled = sp.getBoolean("auto_collapse", true);
            refreshIdx = clampIdx(sp.getInt("refresh_idx", 2), REFRESH_MS.length);
            scopePickerFullMode = sp.getBoolean(PREF_SCOPE_PICKER_FULL_MODE, false);
            // 启动时扫描范围始终默认 SCOPE_ALL（避免普通单机漏扫），仅持久化精简/完全视图模式
            activeScopeMode = Native.SCOPE_ALL;
            activeScopeStart = 0L;
            activeScopeEnd = 0L;
            activeScopeShortLabel = "全进程";
            activeScopeDetailLabel = "全进程（默认·普通单机）";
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
                    .putBoolean("unsigned_mode", unsignedMode)
                    .putBoolean("float_approx_mode", floatApproxMode)
                    .putBoolean("big_endian_mode", bigEndianMode)
                    .putInt(PREF_OVERFLOW_MODE, normalizeOverflowMode(overflowMode))
                    .putInt("probe_duration_idx", probeDurationIdx)
                    .putInt("probe_duration_ms", getProbeDurationMs())
                    .putBoolean("auto_collapse", autoCollapseEnabled)
                    .putInt("refresh_idx", refreshIdx)
                    .putBoolean(PREF_SCOPE_PICKER_FULL_MODE, scopePickerFullMode)
                    .putInt("opacity_idx", opacityIdx)
                    .putBoolean("auto_retract", autoRetractSetting)
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    /* =========================================================================
       ValueFormat & Formatting / Validation Helpers
       ========================================================================= */

    private static int normalizeOverflowMode(int mode) {
        if (mode == ValueFormat.OVERFLOW_CLAMP
                || mode == ValueFormat.OVERFLOW_TRUNCATE
                || mode == ValueFormat.OVERFLOW_AUTO_WIDEN) {
            return mode;
        }
        return ValueFormat.OVERFLOW_STRICT;
    }

    private static String overflowModeLabel(int mode) {
        switch (mode) {
            case ValueFormat.OVERFLOW_CLAMP:
                return "钳制上限";
            case ValueFormat.OVERFLOW_TRUNCATE:
                return "低位截断";
            case ValueFormat.OVERFLOW_AUTO_WIDEN:
                return "自由扩宽";
            case ValueFormat.OVERFLOW_STRICT:
            default:
                return "严格拦截";
        }
    }

    private static String overflowModeDesc(int mode) {
        switch (mode) {
            case ValueFormat.OVERFLOW_CLAMP:
                return "钳制上限（金山安全版：超界按最大/最小值写入）";
            case ValueFormat.OVERFLOW_TRUNCATE:
                return "低位截断（CE 风格：取低 N 位写入，不踩邻字节）";
            case ValueFormat.OVERFLOW_AUTO_WIDEN:
                return "自由扩宽（金山自由模式：整数超界自动扩宽位宽，注意邻字节）";
            case ValueFormat.OVERFLOW_STRICT:
            default:
                return "严格拦截（超界拒绝，安全默认）";
        }
    }

    private int effectiveOverflowModeForWrite(boolean isXor) {
        int m = normalizeOverflowMode(overflowMode);
        if (isXor && m == ValueFormat.OVERFLOW_AUTO_WIDEN) {
            return ValueFormat.OVERFLOW_CLAMP;
        }
        return m;
    }

    private String formatWriteParseError(String text, int type, boolean useUnsigned) {
        if (text == null || text.trim().isEmpty()) {
            return "请先用自绘键盘输入数值";
        }
        return "数值格式错误或超出" + (useUnsigned ? "无符号 " : " ") + safeTypeName(type) + " 范围";
    }

    private String formatOverflowWriteToast(
            int origType,
            ValueFormat.WriteParseResult res,
            int usedOverflowMode,
            boolean isXor,
            String formattedVal
    ) {
        if (res == null) {
            return null;
        }
        if (res.widened) {
            return "已自由扩宽 " + safeTypeName(origType) + "→" + safeTypeName(res.actualType)
                    + " 写入: " + formattedVal + "（注意邻字节已覆写）";
        }
        if (res.adjusted) {
            if (usedOverflowMode == ValueFormat.OVERFLOW_TRUNCATE && res.isInt) {
                String hexSuffix = "";
                if (!effectiveHexMode(res.actualType)) {
                    hexSuffix = " (" + ValueFormat.format(res.intVal, res.actualType, true) + ")";
                }
                return (isXor ? "已截断写入(XOR明文): " : "已截断写入: ") + formattedVal + hexSuffix;
            }
            return (isXor ? "已钳制写入(XOR明文): " : "已钳制写入: ") + formattedVal;
        }
        return null;
    }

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

    private String formatRawForDisplay(long raw, int type, boolean effHex) {
        try {
            String s = (unsignedMode && isUnsignedEligibleType(type))
                    ? ValueFormat.formatUnsigned(raw, type, effHex)
                    : ValueFormat.format(raw, type, effHex);
            return s != null ? s : "—";
        } catch (UnsupportedOperationException uoe) {
            return "(ValueFormat 桩)";
        } catch (Throwable t) {
            return "(格式化错误)";
        }
    }

    private static String safeTypeName(int type) {
        if (type == Native.T_ALL) {
            return "All";
        }
        if (type == T_BYTES) {
            return "Bytes";
        }
        if (type == T_GROUP) {
            return "Group";
        }
        if (type == T_STRING) {
            return "Str";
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

    private static boolean isBytePatternType(int type) {
        return type == T_BYTES || type == T_GROUP || type == T_STRING;
    }

    private boolean isBytePatternSelected() {
        return isBytePatternType(currentSelectedType());
    }

    private boolean isBytesSelected() {
        return currentSelectedType() == T_BYTES;
    }

    private static boolean isUnsignedEligibleType(int type) {
        return type == Native.T_I8 || type == Native.T_I16 || type == Native.T_I32;
    }

    private static boolean isUnsignedSafeScanMode(int mode) {
        return mode == Native.M_EXACT
                || mode == Native.M_CHANGED
                || mode == Native.M_SAME
                || mode == Native.M_XOR_EXACT;
    }

    private Long parseIntForMode(String text, int type, boolean effHex) {
        if (unsignedMode && isUnsignedEligibleType(type)) {
            return ValueFormat.parseUnsignedIntToSignedLong(text, type, effHex);
        }
        return parseIntLong(text, type, effHex);
    }

    private static String charsetLabel(int charset) {
        if (charset == GroupPattern.CHARSET_UTF16LE) return "UTF-16LE";
        if (charset == GroupPattern.CHARSET_UTF16BE) return "UTF-16BE";
        return "UTF-8";
    }

    private static void stripNegativeSign(StringBuilder sb) {
        if (sb != null && sb.length() > 0 && sb.charAt(0) == '-') {
            sb.deleteCharAt(0);
        }
    }

    private boolean searchNeedsValue1() {
        return isBytePatternSelected() || modeNeedsValue1(selectedMode);
    }

    private boolean searchNeedsValue2() {
        return !isBytePatternSelected() && modeNeedsValue2(selectedMode);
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
        return !isBytePatternType(type) && type != Native.T_ALL && !isFloatType(type) && hexMode;
    }

    private static boolean isFloatType(int type) {
        return type == Native.T_F32 || type == Native.T_F64;
    }

    private static boolean isFirstScanMode(int mode) {
        return mode == Native.M_EXACT
                || mode == Native.M_GT
                || mode == Native.M_LT
                || mode == Native.M_BETWEEN
                || mode == Native.M_UNKNOWN
                || mode == Native.M_XOR_EXACT;
    }

    private static boolean isNextScanMode(int mode) {
        return mode == Native.M_EXACT
                || mode == Native.M_CHANGED
                || mode == Native.M_SAME
                || mode == Native.M_UP
                || mode == Native.M_DOWN
                || mode == Native.M_INC_BY
                || mode == Native.M_DEC_BY
                || mode == Native.M_BETWEEN
                || mode == Native.M_XOR_EXACT;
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
                || mode == Native.M_DEC_BY
                || mode == Native.M_XOR_EXACT;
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
            case Native.M_XOR_EXACT:
                return "加密精确";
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
        enqueueOrDispatchStep(
                target.addr,
                target.type,
                target.resultPosition,
                target.xorActive,
                target.xorKey,
                stepSessionGen,
                intDelta,
                floatDelta
        );
    }

    private void enqueueOrDispatchStep(
            final long addr,
            final int type,
            final int resultPosition,
            final boolean xorActive,
            final long xorKey,
            final int reqSessionGen,
            final long intDelta,
            final BigDecimal floatDelta
    ) {
        if (stepInFlightAddrs.contains(addr)) {
            PendingStep prev = pendingSteps.get(addr);
            if (prev != null && prev.type == type && prev.xorActive == xorActive && prev.xorKey == xorKey
                    && prev.sessionGen == reqSessionGen) {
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
                pendingSteps.put(addr, new PendingStep(addr, type, resultPosition, xorActive, xorKey,
                        reqSessionGen, intDelta, floatDelta));
            }
            return;
        }

        stepInFlightAddrs.add(addr);
        final int gen = scanGeneration;
        final boolean effHex = effectiveHexMode(type);
        final boolean effectiveXor = xorActive && isIntType(type);
        final AddressEntry matchedEntry = findAddressEntry(addr);
        final int freezeModeSnap = (matchedEntry != null) ? matchedEntry.freezeMode : Native.FREEZE_EQ;
        final boolean hasMatchedFreezeLong = (matchedEntry != null && matchedEntry.frozen && matchedEntry.freezeIsInt);
        final long matchedFreezeLong = hasMatchedFreezeLong ? matchedEntry.freezeLongValue : 0L;
        final boolean hasMatchedFreezeDouble = (matchedEntry != null && matchedEntry.frozen);
        final double matchedFreezeDouble = hasMatchedFreezeDouble ? matchedEntry.freezeValue : 0.0;
        final int elemSize = typeByteSize(type);
        final byte[] snapPre = (matchedEntry != null) ? matchedEntry.anchorPre : null;
        final byte[] snapPost = (matchedEntry != null) ? matchedEntry.anchorPost : null;
        final boolean hasAnchor = (matchedEntry != null) && hasValidAnchorBytes(snapPre, snapPost);
        final long snapExpectedRaw = (matchedEntry != null) ? matchedEntry.rawValue : 0L;
        final boolean snapHasExpected = (matchedEntry != null) && matchedEntry.hasRawValue;
        final long snapRegStart = (matchedEntry != null) ? matchedEntry.anchorRegionStart : 0L;
        final long snapRegEnd = (matchedEntry != null) ? matchedEntry.anchorRegionEnd : 0L;
        final boolean snapPtrBound = (matchedEntry != null) && matchedEntry.pointerBound;
        final long snapPtrAddr = (matchedEntry != null) ? matchedEntry.pointerAddr : 0L;
        final long snapPtrOffset = (matchedEntry != null) ? matchedEntry.pointerOffset : 0L;
        final boolean useUnsignedStep = unsignedMode && isUnsignedEligibleType(type);
        final int usedOverflow = effectiveOverflowModeForWrite(effectiveXor);

        boolean submitted = executeSafe(ioExecutor, () -> {
            int writeRc = 0;
            long freshRaw = 0L;
            double freezeVal = 0.0;
            long freezeLongVal = 0L;
            boolean freezeIsInt = isIntType(type);
            int writeType = type;
            ValueFormat.WriteParseResult stepRes = null;
            boolean updatedFreeze = false;
            long effAddr = addr;
            boolean autoRelocated = false;
            boolean driftDetected = false;
            AnchorCapture freshAnchor = null;
            String deltaLabel = "";
            String err = null;
            boolean outOfRange = false;

            try {
                // v0.8.6: Pre-step anti-relocation fallback for address table entries
                if (matchedEntry != null) {
                    boolean ptrResolvedValid = false;
                    if (snapPtrBound) {
                        long ptrTarget = resolvePointerTargetOnIo(snapPtrAddr, snapPtrOffset);
                        if (ptrTarget != 0L) {
                            ptrResolvedValid = true;
                            if (ptrTarget != addr) {
                                effAddr = ptrTarget;
                                autoRelocated = true;
                            }
                        }
                    }
                    if (!autoRelocated && !ptrResolvedValid && hasAnchor) {
                        boolean ok = safeVerifyAnchorOnIo(addr, elemSize, snapPre, snapPost);
                        if (!ok) {
                            long reloc = safeRelocateByAnchorOnIo(
                                    addr, elemSize, snapPre, snapPost,
                                    snapExpectedRaw, snapHasExpected, snapRegStart, snapRegEnd
                            );
                            if (reloc != 0L && reloc != addr) {
                                effAddr = reloc;
                                autoRelocated = true;
                            } else if (reloc == 0L) {
                                driftDetected = true;
                            }
                        }
                    }
                }

                boolean mapped = true;
                try {
                    mapped = Native.isMapped(effAddr);
                } catch (UnsatisfiedLinkError ignored) {
                    mapped = true;
                }
                if (!mapped) {
                    err = "地址未映射，无法步进";
                } else {
                    Integer liveFrozenType = liveFrozenTypeByAddr.get(addr);
                    boolean shouldFreeze = (liveFrozenType != null && liveFrozenType == type);
                    long curRaw = Native.readRaw(effAddr, type);
                    long stepInputRaw = effectiveXor
                            ? RegionHelper.xorDecodeSigned(curRaw, xorKey, type)
                            : curRaw;
                    if (freezeIsInt) {
                        deltaLabel = intDelta >= 0L ? ("+" + intDelta) : Long.toString(intDelta);
                    } else {
                        BigDecimal bd = floatDelta != null ? floatDelta : BigDecimal.ZERO;
                        deltaLabel = (bd.signum() >= 0 ? "+" : "") + bd.toPlainString();
                    }
                    stepRes = ValueFormat.stepForWrite(
                            stepInputRaw, type, intDelta, floatDelta, useUnsignedStep, usedOverflow);
                    if (stepRes == null || !stepRes.ok) {
                        outOfRange = true;
                        err = freezeIsInt
                                ? ("超出 " + (useUnsignedStep ? "无符号 " : "") + safeTypeName(type) + " 范围，未写入")
                                : ("超出 " + safeTypeName(type) + " 范围或当前值为 NaN/无穷大，未写入");
                    } else {
                        writeType = stepRes.actualType;
                        freezeIsInt = stepRes.isInt;
                        freezeLongVal = stepRes.intVal;
                        freezeVal = stepRes.floatVal;
                        if (shouldFreeze) {
                            if (stepRes.widened) {
                                try {
                                    Native.unfreeze(effAddr);
                                } catch (Throwable ignored) {
                                }
                            }
                            if (stepRes.isInt) {
                                long origTarget = hasMatchedFreezeLong
                                        ? matchedFreezeLong
                                        : rawToSignedLong(stepInputRaw, type);
                                writeRc = nativeWriteAndRefreezeInt(
                                        effAddr, writeType, stepRes.intVal, origTarget, freezeModeSnap, effectiveXor, xorKey);
                            } else {
                                double origTarget = hasMatchedFreezeDouble
                                        ? matchedFreezeDouble
                                        : rawToDouble(curRaw, type);
                                writeRc = nativeWriteAndRefreezeFloat(
                                        effAddr, writeType, stepRes.floatVal, origTarget, freezeModeSnap);
                            }
                            updatedFreeze = (writeRc == 1);
                            if (autoRelocated && updatedFreeze) {
                                try {
                                    Native.unfreeze(addr);
                                } catch (Throwable ignored) {
                                }
                            }
                        } else if (stepRes.isInt) {
                            if (effectiveXor) {
                                long encodedSigned = rawToSignedLong(RegionHelper.xorEncode(stepRes.intVal, xorKey, writeType), writeType);
                                writeRc = nativeWriteInt(effAddr, writeType, encodedSigned);
                            } else {
                                writeRc = nativeWriteInt(effAddr, writeType, stepRes.intVal);
                            }
                        } else {
                            writeRc = Native.write(effAddr, writeType, stepRes.floatVal);
                        }
                        if (writeRc == 1) {
                            freshRaw = Native.readRaw(effAddr, writeType);
                            if (matchedEntry != null && !driftDetected) {
                                freshAnchor = readAnchorBytesOnIo(effAddr, typeByteSize(writeType));
                            }
                        } else {
                            err = "步进写入失败（地址不可写或被拒）";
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
                final int finalWriteType = writeType;
                final ValueFormat.WriteParseResult finalStepRes = stepRes;
                final boolean finalUpdatedFreeze = updatedFreeze;
                final long finalEffAddr = effAddr;
                final boolean finalAutoRelocated = autoRelocated;
                final boolean finalDriftDetected = driftDetected;
                final AnchorCapture finalFreshAnchor = freshAnchor;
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
                        Log.w(Boot.TAG, "[ui] step_rejected addr=" + formatAddr(finalEffAddr)
                                + " type=" + safeTypeName(type) + " delta=" + finalDelta + " err=" + finalErr);
                        showFeedback(finalErr);
                        return;
                    }
                    boolean widened = (finalStepRes != null && finalStepRes.widened);
                    if (matchedEntry != null && addressEntries.contains(matchedEntry) && matchedEntry.address == addr) {
                        if (widened) {
                            matchedEntry.type = safeTypeName(finalWriteType);
                        }
                        if (finalAutoRelocated) {
                            boolean effectiveRebound = finalUpdatedFreeze;
                            if (finalUpdatedFreeze && !matchedEntry.frozen) {
                                unfreezeOrphanAsync(finalEffAddr);
                                effectiveRebound = false;
                            }
                            applyRelocatedEntryOnMain(
                                    matchedEntry, addr, finalEffAddr, finalWriteType,
                                    matchedEntry.frozen, effectiveRebound,
                                    finalRaw, true, finalFreshAnchor
                            );
                            renderAddressTable();
                            showFeedback("检测到搬家，已自动追回并步进 " + formatCompactAddr(finalEffAddr)
                                    + " (" + formatSignedHexDelta(addr, finalEffAddr) + ")");
                        } else if (finalFreshAnchor != null && finalFreshAnchor.hasValidContext()) {
                            if (finalUpdatedFreeze) {
                                if (matchedEntry.frozen) {
                                    liveFrozenTypeByAddr.put(finalEffAddr, finalWriteType);
                                } else {
                                    unfreezeOrphanAsync(finalEffAddr);
                                }
                            }
                            matchedEntry.anchorPre = finalFreshAnchor.pre;
                            matchedEntry.anchorPost = finalFreshAnchor.post;
                            matchedEntry.anchorRegionStart = finalFreshAnchor.regionStart;
                            matchedEntry.anchorRegionEnd = finalFreshAnchor.regionEnd;
                            matchedEntry.anchorDrifted = false;
                            if (widened) {
                                renderAddressTable();
                            }
                        } else if (finalDriftDetected) {
                            if (finalUpdatedFreeze) {
                                if (matchedEntry.frozen) {
                                    liveFrozenTypeByAddr.put(finalEffAddr, finalWriteType);
                                } else {
                                    unfreezeOrphanAsync(finalEffAddr);
                                }
                            }
                            matchedEntry.anchorDrifted = true;
                            renderAddressTable();
                        } else if (finalUpdatedFreeze) {
                            if (matchedEntry.frozen) {
                                liveFrozenTypeByAddr.put(finalEffAddr, finalWriteType);
                            } else {
                                unfreezeOrphanAsync(finalEffAddr);
                            }
                            if (widened) {
                                renderAddressTable();
                            }
                        } else if (widened) {
                            renderAddressTable();
                        }
                    } else if (finalUpdatedFreeze) {
                        unfreezeOrphanAsync(finalEffAddr);
                    }
                    long displayRaw = effectiveXor
                            ? RegionHelper.xorDecodeSigned(finalRaw, xorKey, finalWriteType)
                            : finalRaw;
                    String formatted = formatRawForDisplay(displayRaw, finalWriteType, effectiveHexMode(finalWriteType));
                    if (gen == scanGeneration) {
                        if (widened && resultPosition >= 0) {
                            int pIdx = resultPosition / PAGE_SIZE;
                            int pOff = resultPosition % PAGE_SIZE;
                            ResultPage pg = pageCache.get(pIdx);
                            if (pg != null && pg.types != null && pOff >= 0 && pOff < pg.types.length
                                    && pg.addrs != null && pOff < pg.addrs.length && pg.addrs[pOff] == finalEffAddr) {
                                pg.types[pOff] = finalWriteType;
                            }
                        }
                        updateSearchRowInPlace(finalEffAddr, finalWriteType, finalRaw, formatted, resultPosition);
                        if (widened && resultAdapter != null) {
                            resultAdapter.notifyDataSetChanged();
                        }
                    }
                    updateAddressRowInPlace(finalEffAddr, type, finalWriteType, finalRaw, formatted,
                            finalUpdatedFreeze, finalFreezeVal, finalFreezeLongVal, finalFreezeIsInt);
                    // Sync inline edit banner if this address is currently open for editing
                    if (inputTarget == InputTarget.RESULT_VALUE && editingResultAddress == finalEffAddr) {
                        editingResultType = finalWriteType;
                        editingResultOldDisplay = formatted;
                        refreshInputDisplay();
                    }
                    String ovToast = formatOverflowWriteToast(type, finalStepRes, usedOverflow, effectiveXor, formatted);
                    if (ovToast != null) {
                        showFeedback(ovToast);
                    }
                    setStatusText("步进 " + formatAddr(finalEffAddr) + " (" + finalDelta + ") = " + formatted);
                    Log.i(Boot.TAG, "[ui] step addr=" + formatAddr(finalEffAddr)
                            + " type=" + safeTypeName(finalWriteType)
                            + " delta=" + finalDelta
                            + " val=" + formatted + " rc=1");

                    // Dispatch coalesced pending step ONLY if session is still active (user hasn't released)
                    if (next != null
                            && next.sessionGen == stepSessionGen
                            && !scanning
                            && !isAddrProbing(finalEffAddr)) {
                        enqueueOrDispatchStep(finalEffAddr, widened ? finalWriteType : next.type, next.resultPosition,
                                next.xorActive, next.xorKey,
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
        if (!hasActiveScan || activeScanIsBytes
                || (activeScanType != type && activeScanType != Native.T_ALL)) {
            return;
        }
        if (hintPosition >= 0) {
            int pageIdx = hintPosition / PAGE_SIZE;
            int offset = hintPosition % PAGE_SIZE;
            ResultPage page = pageCache.get(pageIdx);
            if (page != null && offset >= 0 && offset < page.addrs.length && page.addrs[offset] == addr
                    && (activeScanType != Native.T_ALL || page.types == null || offset >= page.types.length || page.types[offset] == type)) {
                page.raws[offset] = freshRaw;
            }
        } else {
            Map<Integer, ResultPage> snap = pageCache.snapshot();
            for (ResultPage page : snap.values()) {
                if (page == null || page.addrs == null) {
                    continue;
                }
                for (int i = 0; i < page.addrs.length; i++) {
                    if (page.addrs[i] == addr
                            && (activeScanType != Native.T_ALL || page.types == null || i >= page.types.length || page.types[i] == type)) {
                        page.raws[i] = freshRaw;
                    }
                }
            }
        }
        if (resultsListView != null) {
            int childCount = resultsListView.getChildCount();
            for (int i = 0; i < childCount; i++) {
                View child = resultsListView.getChildAt(i);
                Object tag = child != null ? child.getTag() : null;
                if (tag instanceof SearchResultAdapter.ViewHolder) {
                    SearchResultAdapter.ViewHolder h = (SearchResultAdapter.ViewHolder) tag;
                    if (h.boundValid && !h.boundIsBytes && h.boundAddr == addr && h.boundRowType == type) {
                        long dispRaw = (h.boundXorActive && isIntType(type))
                                ? RegionHelper.xorDecodeSigned(freshRaw, h.boundXorKey, type)
                                : freshRaw;
                        String dispStr = formatRawForDisplay(dispRaw, type, effectiveHexMode(type));
                        boolean smallInt = isSmallIntHighlight(dispRaw, type);
                        h.boundRaw = freshRaw;
                        h.boundValStr = dispStr;
                        h.valTv.setText(dispStr);
                        h.valTv.setTextColor(h.boundXorActive
                                ? UiStyle.XOR_CYAN
                                : (smallInt ? UiStyle.SMALL_INT_HIGHLIGHT : UiStyle.TEXT_PRIMARY));
                    }
                }
            }
        }
    }

    private void updateAddressRowInPlace(
            long addr,
            int origType,
            int actualType,
            long freshRaw,
            String formatted,
            boolean updateFreezeVal,
            double freezeVal,
            long freezeLongVal,
            boolean freezeIsInt
    ) {
        boolean matchedAny = false;
        boolean typeChanged = false;
        Map<Long, String> formattedByAddr = null;
        for (int i = 0; i < addressEntries.size(); i++) {
            AddressEntry e = addressEntries.get(i);
            int curType = typeCodeFromName(e.type);
            if (e.address == addr && (curType == origType || curType == actualType)) {
                if (actualType != curType) {
                    e.type = safeTypeName(actualType);
                    typeChanged = true;
                }
                e.rawValue = freshRaw;
                e.hasRawValue = true;
                e.mapped = true;
                e.value = formatEntryRawForDisplay(e, freshRaw, actualType);
                if (updateFreezeVal && e.frozen) {
                    e.freezeValue = freezeVal;
                    e.freezeLongValue = freezeLongVal;
                    e.freezeIsInt = freezeIsInt;
                    liveFrozenTypeByAddr.put(addr, actualType);
                }
                if (formattedByAddr == null) {
                    formattedByAddr = new HashMap<>(4);
                }
                formattedByAddr.put(e.address, e.value);
                matchedAny = true;
            }
        }
        if (typeChanged) {
            renderAddressTable();
        } else if (matchedAny && addressListView != null && formattedByAddr != null) {
            int childCount = addressListView.getChildCount();
            for (int i = 0; i < childCount; i++) {
                View child = addressListView.getChildAt(i);
                Object tag = child != null ? child.getTag() : null;
                if (tag instanceof AddressTableAdapter.AddressViewHolder) {
                    AddressTableAdapter.AddressViewHolder h = (AddressTableAdapter.AddressViewHolder) tag;
                    if (h.boundValid && h.boundAddr == addr && h.boundTypeCode == actualType) {
                        String val = formattedByAddr.get(addr);
                        h.valBtn.setText(val != null ? val : formatted);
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
     * Explicit write/step on a frozen integer address:
     * - FREEZE_EQ: atomic write + target update via nativeFreezeExInt.
     * - FREEZE_GTE / FREEZE_LTE: unfreeze first to avoid stale-threshold race, write the explicit
     *   new value (plain or XOR-encoded), then re-arm freeze with the new target & original mode.
     *   If the write fails or throws, restores the previous freeze target before returning 0 / rethrowing.
     */
    private static int nativeWriteAndRefreezeInt(
            long addr,
            int type,
            long newPlainValue,
            long origPlainValue,
            int mode,
            boolean xorActive,
            long xorKey
    ) {
        if (mode == Native.FREEZE_EQ) {
            return nativeFreezeExInt(addr, type, newPlainValue, mode, xorActive, xorKey);
        }
        Native.unfreeze(addr);
        int writeRc = 0;
        try {
            if (xorActive) {
                long encodedSigned = rawToSignedLong(RegionHelper.xorEncode(newPlainValue, xorKey, type), type);
                writeRc = nativeWriteInt(addr, type, encodedSigned);
            } else {
                writeRc = nativeWriteInt(addr, type, newPlainValue);
            }
        } catch (Throwable t) {
            try {
                nativeFreezeExInt(addr, type, origPlainValue, mode, xorActive, xorKey);
            } catch (Throwable ignored) {
            }
            throw t;
        }
        if (writeRc == 1) {
            int reFreezeRc = nativeFreezeExInt(addr, type, newPlainValue, mode, xorActive, xorKey);
            if (reFreezeRc == 1) {
                return 1;
            }
            try {
                nativeFreezeExInt(addr, type, origPlainValue, mode, xorActive, xorKey);
            } catch (Throwable ignored) {
            }
            return 0;
        }
        try {
            nativeFreezeExInt(addr, type, origPlainValue, mode, xorActive, xorKey);
        } catch (Throwable ignored) {
        }
        return 0;
    }

    /**
     * Explicit write/step on a frozen floating-point address (same unfreeze -> write -> refreeze
     * flow for FREEZE_GTE / FREEZE_LTE, with rollback on failure).
     */
    private static int nativeWriteAndRefreezeFloat(
            long addr,
            int type,
            double newValue,
            double origValue,
            int mode
    ) {
        if (mode == Native.FREEZE_EQ) {
            return nativeFreezeExFloat(addr, type, newValue, mode);
        }
        Native.unfreeze(addr);
        int writeRc = 0;
        try {
            writeRc = Native.write(addr, type, newValue);
        } catch (Throwable t) {
            try {
                nativeFreezeExFloat(addr, type, origValue, mode);
            } catch (Throwable ignored) {
            }
            throw t;
        }
        if (writeRc == 1) {
            int reFreezeRc = nativeFreezeExFloat(addr, type, newValue, mode);
            if (reFreezeRc == 1) {
                return 1;
            }
            try {
                nativeFreezeExFloat(addr, type, origValue, mode);
            } catch (Throwable ignored) {
            }
            return 0;
        }
        try {
            nativeFreezeExFloat(addr, type, origValue, mode);
        } catch (Throwable ignored) {
        }
        return 0;
    }

    private static int nativeFreezeExInt(long addr, int type, long plainValue, int mode, boolean xorActive, long xorKey) {
        try {
            return Native.freezeExLong(addr, type, plainValue, mode, xorActive, xorKey);
        } catch (UnsatisfiedLinkError ule) {
            if (!xorActive && mode == Native.FREEZE_EQ) {
                Log.w(Boot.TAG, "[ui] freezeExLong unavailable in current .so, falling back to freezeLong/freeze");
                return nativeFreezeInt(addr, type, plainValue);
            }
            throw ule;
        }
    }

    private static int nativeFreezeExFloat(long addr, int type, double value, int mode) {
        try {
            return Native.freezeExDouble(addr, type, value, mode);
        } catch (UnsatisfiedLinkError ule) {
            if (mode == Native.FREEZE_EQ) {
                Log.w(Boot.TAG, "[ui] freezeExDouble unavailable in current .so, falling back to freeze");
                return Native.freeze(addr, type, value);
            }
            throw ule;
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
