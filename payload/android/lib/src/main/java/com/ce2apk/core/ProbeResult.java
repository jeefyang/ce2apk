package com.ce2apk.core;

/**
 * 探针结论（M3 契约）。
 * 数据来自 Native.probeResult() 的 key=value 串，例如：
 *   "verdict=REFILL_PERIODIC;periodMs=17;changes=118;samples=2001;orig=100;sentinel=101;elapsedMs=2000;restore=ok"
 *
 * verdict：
 *   STABLE             观测窗口内没被改回去（稳定，可用）
 *   REFILL_PER_FRAME   <20ms 内就被改回原值（每帧重算）
 *   REFILL_PERIODIC    周期性恢复（periodMs 给出周期）
 *   REFILL_OTHER       被改成无关值 / 非原值
 *   INSUFFICIENT       证据不足（采样太少）
 *   RESTORE_FAILED     探测结束没能把原值写回去（要明确告诉用户）
 */
public final class ProbeResult {
    public static final String V_STABLE = "STABLE";
    public static final String V_REFILL_PER_FRAME = "REFILL_PER_FRAME";
    public static final String V_REFILL_PERIODIC = "REFILL_PERIODIC";
    public static final String V_REFILL_OTHER = "REFILL_OTHER";
    public static final String V_INSUFFICIENT = "INSUFFICIENT";
    public static final String V_RESTORE_FAILED = "RESTORE_FAILED";

    public final String verdict;
    public final int periodMs, changes, samples, elapsedMs;
    public final long orig, sentinel;
    public final boolean restoreOk;

    private ProbeResult(String verdict, int periodMs, int changes, int samples,
                        long orig, long sentinel, int elapsedMs, boolean restoreOk) {
        this.verdict = verdict; this.periodMs = periodMs; this.changes = changes;
        this.samples = samples; this.orig = orig; this.sentinel = sentinel;
        this.elapsedMs = elapsedMs; this.restoreOk = restoreOk;
    }

    /** 是否是已知 verdict 枚举之一 */
    public static boolean isKnownVerdict(String v) {
        if (v == null) return false;
        switch (v) {
            case V_STABLE:
            case V_REFILL_PER_FRAME:
            case V_REFILL_PERIODIC:
            case V_REFILL_OTHER:
            case V_INSUFFICIENT:
            case V_RESTORE_FAILED:
                return true;
            default:
                return false;
        }
    }

    /** 解析 Native.probeResult() 的串；非法 / null / 空 → null */
    public static ProbeResult parse(String text) {
        if (text == null) return null;
        String s = text.trim();
        if (s.isEmpty()) return null;
        if (s.indexOf('=') < 0) return null;

        String verdict = null;
        String restore = null;
        int periodMs = 0, changes = 0, samples = 0, elapsedMs = 0;
        long orig = 0L, sentinel = 0L;

        for (String raw : s.split(";", -1)) {
            String tok = raw.trim();
            if (tok.isEmpty()) continue;
            int eq = tok.indexOf('=');
            if (eq < 0) continue; // 单个坏 token 忽略；整串没有 '=' 已在上面拦掉
            String key = tok.substring(0, eq).trim();
            String val = tok.substring(eq + 1).trim();
            try {
                switch (key) {
                    case "verdict":
                        verdict = val;
                        break;
                    case "periodMs":
                        periodMs = Integer.parseInt(val);
                        break;
                    case "changes":
                        changes = Integer.parseInt(val);
                        break;
                    case "samples":
                        samples = Integer.parseInt(val);
                        break;
                    case "elapsedMs":
                        elapsedMs = Integer.parseInt(val);
                        break;
                    case "orig":
                        orig = Long.parseLong(val);
                        break;
                    case "sentinel":
                        sentinel = Long.parseLong(val);
                        break;
                    case "restore":
                        restore = val;
                        break;
                    default:
                        break; // 未知键忽略
                }
            } catch (NumberFormatException e) {
                return null;
            }
        }

        if (!isKnownVerdict(verdict)) return null;
        boolean restoreOk = "ok".equals(restore);
        return new ProbeResult(verdict, periodMs, changes, samples,
                orig, sentinel, elapsedMs, restoreOk);
    }

    /** 中文一句话结论（给结果面板用） */
    public String describe() {
        if (!isKnownVerdict(verdict)) return "未知结论：" + verdict;
        switch (verdict) {
            case V_STABLE:
                return "稳定：观测窗口内没有被改写";
            case V_REFILL_PER_FRAME:
                return "每帧重算：不到 20ms 就被改回原值";
            case V_REFILL_PERIODIC:
                if (periodMs > 0) return "周期性恢复：约 " + periodMs + " ms";
                return "周期性恢复";
            case V_REFILL_OTHER:
                return "被改成无关值";
            case V_INSUFFICIENT:
                return "证据不足（采样太少）";
            case V_RESTORE_FAILED:
                return "原值没能写回去（请手动改回）";
            default:
                return "未知结论：" + verdict;
        }
    }

    /**
     * 建议的一键动作 id：
     *   "none"            不需要动作
     *   "freeze"          建议冻结（每帧重算 / 周期恢复）
     *   "search_restored" 建议用恢复值再搜一次（REFILL_OTHER）
     *   "remove"          建议从地址表移除（RESTORE_FAILED / 无关）
     */
    public String suggestedAction() {
        if (verdict == null) return "none";
        switch (verdict) {
            case V_REFILL_PER_FRAME:
            case V_REFILL_PERIODIC:
                return restoreOk ? "freeze" : "remove";
            case V_REFILL_OTHER:
                return "search_restored";
            case V_RESTORE_FAILED:
                return "remove";
            case V_STABLE:
            case V_INSUFFICIENT:
                return "none";
            default:
                return "none";
        }
    }
}
