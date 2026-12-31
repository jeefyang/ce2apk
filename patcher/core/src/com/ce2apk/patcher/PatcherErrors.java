package com.ce2apk.patcher;

/**
 * 错误码 → 可读提示 + 建议动作（M6 契约）。所有 code 常量在这里定，pipeline 只返回这些 code。
 */
public final class PatcherErrors {
    private PatcherErrors() {}

    public static final String OK                     = "OK";
    public static final String ERR_NOT_APK            = "ERR_NOT_APK";
    public static final String ERR_NO_MANIFEST        = "ERR_NO_MANIFEST";
    public static final String ERR_AXML_UNSUPPORTED = "ERR_AXML_UNSUPPORTED";
    public static final String ERR_AXML_MALFORMED     = "ERR_AXML_MALFORMED";
    public static final String ERR_FINAL_CLASS        = "ERR_FINAL_CLASS";
    public static final String ERR_SPLIT              = "ERR_SPLIT";
    public static final String ERR_NO_DEX             = "ERR_NO_DEX";
    public static final String ERR_MIN_SDK_TOO_LOW    = "ERR_MIN_SDK_TOO_LOW";
    public static final String ERR_ZIP_FAILED         = "ERR_ZIP_FAILED";
    public static final String ERR_ALIGN_FAILED       = "ERR_ALIGN_FAILED";
    public static final String ERR_SIGN_FAILED        = "ERR_SIGN_FAILED";
    public static final String ERR_SELFCHECK_FAILED   = "ERR_SELFCHECK_FAILED";
    public static final String ERR_NO_PAYLOAD         = "ERR_NO_PAYLOAD";
    public static final String ERR_ABI_MISMATCH = "ERR_ABI_MISMATCH";
    public static final String ERR_LIB_COLLISION = "ERR_LIB_COLLISION";
    public static final String ERR_ZIP_LIMIT = "ERR_ZIP_LIMIT";
    public static final String ERR_IO                 = "ERR_IO";

    /** 未知错误码的统一建议动作 */
    private static final String ADVICE_UNKNOWN = "请把错误码反馈给开发者";

    /** 中文短句：发生了什么（不要空） */
    public static String message(String code) {
        if (code == null) return "未知错误";
        switch (code) {
            case OK:                    return "可以注入";
            case ERR_NOT_APK:           return "这不是一个 APK 文件";
            case ERR_NO_MANIFEST:       return "APK 里找不到 AndroidManifest.xml";
            case ERR_AXML_UNSUPPORTED: return "暂不支持此清单的样式、预览版 SDK 或字符串池容量";
            case ERR_AXML_MALFORMED:    return "AndroidManifest.xml 解析失败（AXML 结构坏了）";
            case ERR_FINAL_CLASS:       return "目标的 Application 是 final 类，无法继承";
            case ERR_SPLIT:             return "这是 split / 多 APK 包，暂不支持";
            case ERR_NO_DEX:            return "APK 里没有 classes*.dex";
            case ERR_MIN_SDK_TOO_LOW:   return "minSdk 太低（低于 21）";
            case ERR_ZIP_FAILED:        return "重写 APK（ZIP）失败";
            case ERR_ALIGN_FAILED:      return "APK 对齐失败";
            case ERR_SIGN_FAILED:       return "APK 签名失败";
            case ERR_SELFCHECK_FAILED:  return "产物自检没通过";
            case ERR_NO_PAYLOAD:        return "缺少载荷（dex 或 so）";
            case ERR_ABI_MISMATCH: return "载荷架构与原包不匹配";
            case ERR_LIB_COLLISION: return "原包已包含同名 libutil.so";
            case ERR_ZIP_LIMIT: return "APK 或载荷超过资源限制";
            case ERR_IO:                return "读写文件出错";
            default:                    return "未知错误：" + code;
        }
    }

    /** 中文短句：用户下一步该做什么（未知 code 返回 "请把错误码反馈给开发者" 之类） */
    public static String advice(String code) {
        if (code == null) return ADVICE_UNKNOWN;
        switch (code) {
            case OK:
                return "直接开始注入打包即可";
            case ERR_NOT_APK:
                return "请换一个官方渠道下载的完整 APK 文件";
            case ERR_NO_MANIFEST:
                return "请确认文件是完整的 APK（不是被精简/改名的安装包），重新下载后再试";
            case ERR_AXML_UNSUPPORTED: return "请使用数字 minSdk、无样式且字符串池有剩余空间的清单";
            case ERR_AXML_MALFORMED:
                return "该包的 AndroidManifest.xml 已损坏或被加固篡改，请换一个原版 APK，或放弃这个包";
            case ERR_FINAL_CLASS:
                return "该应用的 Application 类被声明为 final，无法继承注入，请放弃这个包";
            case ERR_SPLIT:
                return "请改用该应用的 standalone（单 APK 完整包）版本，不要用 split/App Bundle 拆分包";
            case ERR_NO_DEX:
                return "包内没有可执行 dex（可能是资源包或加固壳），请换一个完整的原版 APK";
            case ERR_MIN_SDK_TOO_LOW:
                return "本工具要求 minSdk ≥ 21（Android 5.0），这个包版本太老，请放弃该包或换一个更新的版本";
            case ERR_ZIP_FAILED:
                return "请检查磁盘剩余空间与输出目录写权限，或换一个输出路径后重试";
            case ERR_ALIGN_FAILED:
                return "请确认输出目录可写、磁盘空间充足，重试一次；仍失败请反馈错误码给开发者";
            case ERR_SIGN_FAILED:
                return "请检查 keystore 是否可读写、是否损坏；可在设置里重建 keystore 后重试";
            case ERR_SELFCHECK_FAILED:
                return "产物未通过静态自检，请删除输出文件后重试；反复失败请把错误码反馈给开发者";
            case ERR_NO_PAYLOAD:
                return "请确认载荷文件（payload dex 与 so）已正确打包进本应用，缺失时重新安装本工具";
            case ERR_ABI_MISMATCH: return "请确认载荷已包含该原包所需的全部 CPU 架构";
            case ERR_LIB_COLLISION: return "请选择没有同名库冲突的原包";
            case ERR_ZIP_LIMIT: return "请检查压缩包条目数、解压大小及声明大小是否正常";
            case ERR_IO:
                return "请检查文件路径是否存在、是否有读写权限、磁盘空间是否充足后重试";
            default:
                return ADVICE_UNKNOWN;
        }
    }
}
