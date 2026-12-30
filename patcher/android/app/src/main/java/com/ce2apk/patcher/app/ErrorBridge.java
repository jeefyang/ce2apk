package com.ce2apk.patcher.app;

import com.ce2apk.patcher.PatcherErrors;

/**
 * Safe bridge to PatcherErrors and docs/02 F-116 pm install error mapping.
 * Tolerates PatcherErrors stub methods throwing UnsupportedOperationException.
 */
public final class ErrorBridge {
    private ErrorBridge() {}

    public static final class MappedError {
        public final String code;
        public final String message;
        public final String advice;

        public MappedError(String code, String message, String advice) {
            this.code = code;
            this.message = message;
            this.advice = advice;
        }
    }

    public static String safeMessage(String code) {
        try {
            String msg = PatcherErrors.message(code);
            if (msg != null && !msg.trim().isEmpty()) {
                return msg;
            }
        } catch (UnsupportedOperationException ignored) {
        } catch (Throwable ignored) {
        }
        return fallbackMessage(code);
    }

    public static String safeAdvice(String code) {
        try {
            String adv = PatcherErrors.advice(code);
            if (adv != null && !adv.trim().isEmpty()) {
                return adv;
            }
        } catch (UnsupportedOperationException ignored) {
        } catch (Throwable ignored) {
        }
        return fallbackAdvice(code);
    }

    /**
     * Maps pm install output against docs/02 §3.7 F-116 error table and PatcherErrors.
     */
    public static MappedError mapPmInstallFailure(String rawOutput) {
        String text = rawOutput == null ? "" : rawOutput;
        if (text.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE")) {
            return new MappedError(
                    "INSTALL_FAILED_UPDATE_INCOMPATIBLE",
                    "原包还在且签名不同",
                    "先卸载原版（会清数据）"
            );
        }
        if (text.contains("INSTALL_FAILED_UID_CHANGED")) {
            return new MappedError(
                    "INSTALL_FAILED_UID_CHANGED",
                    "应用使用了 sharedUserId",
                    "无解，放弃该包"
            );
        }
        if (text.contains("INSTALL_PARSE_FAILED_MANIFEST_MALFORMED")) {
            return new MappedError(
                    PatcherErrors.ERR_AXML_MALFORMED,
                    "manifest 写坏了（" + safeMessage(PatcherErrors.ERR_AXML_MALFORMED) + "）",
                    "回到 AXML 自检；" + safeAdvice(PatcherErrors.ERR_AXML_MALFORMED)
            );
        }
        if (text.contains("INSTALL_FAILED_NO_MATCHING_ABIS")) {
            return new MappedError(
                    PatcherErrors.ERR_SELFCHECK_FAILED,
                    ".so ABI 不匹配（" + safeMessage(PatcherErrors.ERR_SELFCHECK_FAILED) + "）",
                    "检查 ABI 覆盖；确保只注入目标包已有 ABI 的 .so"
            );
        }
        if (text.contains("INSTALL_FAILED_INSUFFICIENT_STORAGE")) {
            return new MappedError(
                    PatcherErrors.ERR_IO,
                    "存储不足（" + safeMessage(PatcherErrors.ERR_IO) + "）",
                    "清理后重试"
            );
        }
        if (text.contains("INSTALL_PARSE_FAILED_NO_CERTIFICATES")
                || text.contains("INSTALL_PARSE_FAILED_INCONSISTENT_CERTIFICATES")
                || text.contains("INSTALL_FAILED_VERIFICATION_FAILURE")) {
            return new MappedError(
                    PatcherErrors.ERR_SIGN_FAILED,
                    safeMessage(PatcherErrors.ERR_SIGN_FAILED),
                    safeAdvice(PatcherErrors.ERR_SIGN_FAILED)
            );
        }
        if (text.contains("INSTALL_FAILED_OLDER_SDK")) {
            return new MappedError(
                    PatcherErrors.ERR_MIN_SDK_TOO_LOW,
                    safeMessage(PatcherErrors.ERR_MIN_SDK_TOO_LOW),
                    safeAdvice(PatcherErrors.ERR_MIN_SDK_TOO_LOW)
            );
        }
        return new MappedError(
                "INSTALL_FAILED",
                "安装失败：" + firstNonEmptyLine(text),
                "检查 Shizuku 日志或尝试手动安装输出路径中的 APK"
        );
    }

    private static String firstNonEmptyLine(String text) {
        if (text == null) return "未知原因";
        String[] lines = text.split("\\r?\\n");
        for (String line : lines) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) {
                return trimmed;
            }
        }
        return "未知原因";
    }

    private static String fallbackMessage(String code) {
        if (code == null) return "未知错误";
        switch (code) {
            case PatcherErrors.OK: return "可以注入";
            case PatcherErrors.ERR_NOT_APK: return "这不是一个 APK 文件";
            case PatcherErrors.ERR_NO_MANIFEST: return "APK 里找不到 AndroidManifest.xml";
            case PatcherErrors.ERR_AXML_MALFORMED: return "AndroidManifest.xml 解析失败";
            case PatcherErrors.ERR_FINAL_CLASS: return "目标的 Application 是 final 类，无法继承";
            case PatcherErrors.ERR_SPLIT: return "这是 split / 多 APK 包，暂不支持";
            case PatcherErrors.ERR_NO_DEX: return "APK 里没有 classes*.dex";
            case PatcherErrors.ERR_MIN_SDK_TOO_LOW: return "minSdk 太低（< 24）";
            case PatcherErrors.ERR_ZIP_FAILED: return "重写 APK（ZIP）失败";
            case PatcherErrors.ERR_ALIGN_FAILED: return "对齐失败";
            case PatcherErrors.ERR_SIGN_FAILED: return "签名失败";
            case PatcherErrors.ERR_SELFCHECK_FAILED: return "产物自检没通过";
            case PatcherErrors.ERR_NO_PAYLOAD: return "缺少载荷（dex 或 so）";
            case PatcherErrors.ERR_ABI_MISMATCH: return "载荷架构与原包不匹配";
            case PatcherErrors.ERR_LIB_COLLISION: return "原包已包含同名 libutil.so";
            case PatcherErrors.ERR_ZIP_LIMIT: return "APK 或载荷超过资源限制";
            case PatcherErrors.ERR_AXML_UNSUPPORTED: return "暂不支持此清单的样式、预览版 SDK 或字符串池容量";
            case PatcherErrors.ERR_IO: return "读写文件出错";
            default: return "未知错误：" + code;
        }
    }

    private static String fallbackAdvice(String code) {
        if (code == null) return "请把错误码反馈给开发者";
        switch (code) {
            case PatcherErrors.ERR_NO_PAYLOAD:
                return "请把 payload.dex 和 libscan-<abi>.so 放入 assets/payload/ 或应用外部 payload 目录";
            default:
                return "请检查输入 APK 或把错误码反馈给开发者";
        }
    }
}
