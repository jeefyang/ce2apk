#!/usr/bin/env bash
# CE2APK 一键发版脚本（v0.8.0 起：产物文件名带版本号 + 同步注入端版本记录）
#
# 干的事：
#   1) 改根 CHANGELOG.json：version / versionCode+1 / 在 releases 顶部加一条（日期=今天）
#      （同时同步 README.md 的「当前版本」）
#   2) 重新生成注入端 ChangelogData.java，跑 VersionHistory / payload 自测
#   3) 构建注入载荷 payload.dex 与测试小游戏 APK → dist/CE2APK-Game-v<VER>-arm64-test.apk
#      （同时同步 payload.dex 到 Patcher App 的 assets/payload/）
#   4) 构建 Patcher App（gradle assembleDebug）→ dist/CE2APK-Patcher-v<VER>.apk
#      + tools/pack_pc_tool.py → dist/ce2apk-pc-v<VER>.zip（PC 端打包工具） + SHA256SUMS.txt
#      + （Windows 上）tools/pc-gui/build.sh --no-selftest → dist/ce2apk-pc-gui-v<VER>-win64.zip
#        （非 Windows / 无 JDK 21 jpackage / --no-pc-gui / SKIP_PC_GUI=1 时自动跳过，不报错）
#   5) git commit + 打 tag vX.Y.Z —— 默认 push main 与 tag（CI 随后自动出 Release）
#   任一步失败自动回滚 CHANGELOG.json，不留半截版本。
#
# 注：dist/*.apk、dist/ce2apk-pc-v*.zip 与 dist/SHA256SUMS.txt 只作本地验证产物，已进 .gitignore 不再入库；
#     CI 在 build-apk job 里现场构建两个 APK（Patcher 走 assembleDebug、Game 走 tools/m0），
#     tag 时挂到 GitHub Release，平时作为 Actions artifact `ce2apk-apk` 上传。
#     所以 git add -A 不会把本地产物提进去，也没有「本地没构建就发不了版」的问题。
#
# 用法：
#   bash tools/release.sh <version> --title "标题" --note "更新描述1" [--note "更新描述2"] [选项]
#
# 选项：
#   --title TEXT    版本标题（必填）
#   --note TEXT     更新描述，可多次传入
#   --dry-run       只校验并打印将要写入的版本记录，不改文件、不构建
#   --no-build      跳过构建与 dist 同步（只改版本记录 + 提交打 tag）
#   --no-pc-gui     不构建 PC 桌面版 GUI（Windows 上默认会建；也可用 SKIP_PC_GUI=1）
#   --no-push       只提交并打 tag，不推送
#   -h, --help      帮助
#
# 示例：
#   bash tools/release.sh 0.8.0 --title "在线更新与注入端版本记录" \
#     --note "Patcher 支持检查 GitHub Release 并直接下载安装新版本"
#
# 可用环境变量覆盖：GRADLE（默认 /d/tools/gradle-8.11.1/bin/gradle）、
#   JAVA_HOME（默认 D:\Program Files\Eclipse Adoptium\jdk-21.0.6.7-hotspot）、SDK（默认 /d/android_sdk）、PY（默认 python）
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

usage() {
    sed -n '2,/^set -euo/p' "$0" | grep '^#' | sed 's/^# \{0,1\}//'
}

VERSION="${1:-}"
if [[ -z "$VERSION" || "$VERSION" == "-h" || "$VERSION" == "--help" ]]; then
    usage
    exit 0
fi
shift

TITLE=""
NOTES=()
DRY_RUN=0
NO_BUILD=0
NO_PC_GUI=0
NO_PUSH=0

while [[ $# -gt 0 ]]; do
    case "$1" in
        --title) TITLE="${2:-}"; shift 2 ;;
        --note) NOTES+=("${2:-}"); shift 2 ;;
        --dry-run) DRY_RUN=1; shift ;;
        --no-build) NO_BUILD=1; shift ;;
        --no-pc-gui) NO_PC_GUI=1; shift ;;
        --no-push) NO_PUSH=1; shift ;;
        -h|--help) usage; exit 0 ;;
        *) echo "未知参数：$1（用 --help 看用法）" >&2; exit 2 ;;
    esac
done

PY="${PY:-}"
if [[ -z "$PY" ]]; then
    if command -v python >/dev/null 2>&1; then PY=python
    elif command -v python3 >/dev/null 2>&1; then PY=python3
    else echo "找不到 python（用于改 CHANGELOG.json）" >&2; exit 2; fi
fi

if [[ ! "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+(-[0-9A-Za-z.-]+)?$ ]]; then
    echo "版本号格式不对：$VERSION（应为 X.Y.Z，如 0.8.0）" >&2
    exit 2
fi
if [[ -z "$TITLE" ]]; then
    echo "缺少 --title（版本标题）" >&2
    exit 2
fi
if [[ ${#NOTES[@]} -eq 0 ]]; then
    echo "至少传一条 --note（更新描述）" >&2
    exit 2
fi
for n in "${NOTES[@]}"; do
    if [[ -z "${n//[[:space:]]/}" ]]; then
        echo "--note 不能为空" >&2
        exit 2
    fi
done

TODAY="$(date +%F)"

# 先备份原始 CHANGELOG.json（在写入之前），任何一步失败都回滚
if [[ "$DRY_RUN" != "1" ]]; then
    BACKUP="$(mktemp)"
    cp "$ROOT/CHANGELOG.json" "$BACKUP"
    # README.md 的「当前版本」一行也会跟着改，失败时一并回滚
    README_BACKUP=""
    if [[ -f "$ROOT/README.md" ]]; then
        README_BACKUP="$(mktemp)"
        cp "$ROOT/README.md" "$README_BACKUP"
    fi
    DONE=0
    cleanup() {
        local rc=$?
        if [[ "$DONE" != "1" && -f "$BACKUP" ]]; then
            cp "$BACKUP" "$ROOT/CHANGELOG.json"
            if [[ -n "$README_BACKUP" && -f "$README_BACKUP" ]]; then
                cp "$README_BACKUP" "$ROOT/README.md"
            fi
            # [2/5] 之后失败时 ChangelogData.java 已经被改成新版本了，光还原 JSON 会留下一份脏的生成文件
            PYTHONIOENCODING=utf-8 "$PY" "$ROOT/tools/gen_changelog_java.py" >/dev/null 2>&1 || true
            echo "失败（rc=$rc）：已回滚 CHANGELOG.json 与 ChangelogData.java" >&2
        fi
        rm -f "$BACKUP"
        if [[ -n "$README_BACKUP" ]]; then rm -f "$README_BACKUP"; fi
    }
    trap cleanup EXIT
fi

echo "== [1/5] 校验并写入 CHANGELOG.json（v$VERSION）"
PYTHONIOENCODING=utf-8 "$PY" - "$ROOT/CHANGELOG.json" "$VERSION" "$TITLE" "$TODAY" "$DRY_RUN" "${NOTES[@]}" <<'PY'
import json, re, sys

path, version, title, today, dry_run = sys.argv[1:6]
notes = sys.argv[6:]

def key(v):
    # 与 Patcher VersionHistory / ChangelogDataTest 同口径：同核心号时 正式版 > 预发布版
    s = v[1:] if v[:1] in ("v", "V") else v
    m = re.split(r"[-+]", s, maxsplit=1)
    core = [int(x) if x.isdigit() else 0 for x in m[0].split(".")]
    pre = m[1] if len(m) > 1 else ""
    return (core, 0 if pre else 1, pre)

with open(path, encoding="utf-8") as f:
    data = json.load(f)

releases = data.get("releases") or []
cur = str(data.get("version") or "")
if any(r.get("version") == version for r in releases):
    sys.exit(f"版本 v{version} 已存在于 CHANGELOG.json")
if cur and key(version) <= key(cur):
    sys.exit(f"新版本 v{version} 必须大于当前版本 v{cur}")

new_code = int(data.get("versionCode") or 1) + 1
entry = {"version": version, "date": today, "title": title, "notes": notes}
merged = [entry] + releases
merged.sort(key=lambda r: key(str(r.get("version", ""))), reverse=True)
out = {"version": version, "versionCode": new_code, "releases": merged}

if dry_run == "1":
    print("[dry-run] 不会修改文件。将写入：")
    print(json.dumps(entry, ensure_ascii=False, indent=2))
    print(f"[dry-run] version={version} versionCode={new_code}（原 v{cur} → code {data.get('versionCode')}）")
    sys.exit(0)

with open(path, "w", encoding="utf-8", newline="\n") as f:
    json.dump(out, f, ensure_ascii=False, indent=2)
    f.write("\n")
print(f"CHANGELOG.json 已更新：v{version}（versionCode={new_code}，共 {len(merged)} 个版本）")
PY

if [[ "$DRY_RUN" == "1" ]]; then
    echo "[dry-run] 校验项通过（版本格式 / 未重复 / 大于当前版本）。未做任何修改。"
    exit 0
fi

# README.md 的「当前版本：**vX.Y.Z**」也跟着走，否则每次发版它都会过期
if [[ -f "$ROOT/README.md" ]] && grep -q '当前版本：\*\*v' "$ROOT/README.md"; then
    TMP_README="$(mktemp)"
    sed -E "s/(当前版本：\*\*v)[0-9A-Za-z._-]+(\*\*)/\1${VERSION}\2/" "$ROOT/README.md" > "$TMP_README"
    cat "$TMP_README" > "$ROOT/README.md"
    rm -f "$TMP_README"
    echo "README.md 当前版本 → v$VERSION"
fi

echo "== [2/5] 生成注入端 ChangelogData 并跑自测"
PYTHONIOENCODING=utf-8 "$PY" "$ROOT/tools/gen_changelog_java.py"
PYTHONIOENCODING=utf-8 "$PY" "$ROOT/tools/gen_changelog_java.py" --check
bash "$ROOT/patcher/core/test_version.sh"
bash "$ROOT/payload/java/test.sh" | tail -2

PATCHER_OUT="dist/CE2APK-Patcher-v${VERSION}.apk"
GAME_OUT="dist/CE2APK-Game-v${VERSION}-arm64-test.apk"
PCZIP_OUT="dist/ce2apk-pc-v${VERSION}.zip"
PCGZIP_OUT="dist/ce2apk-pc-gui-v${VERSION}-win64.zip"
# Android SDK 根： [3/5] 的 tools/m0/build.sh、[4/5] 的 gradle、[4c/5] 的 pc-gui 都用它
SDK_DIR="${SDK:-/d/android_sdk}"
# 本次真的构出了 PC GUI zip 才置 1（SHA256SUMS 只收本次产出的那个，不吃同版本号残留旧 zip）
BUILT_PC_GUI=0

if [[ "$NO_BUILD" == "1" ]]; then
    echo "== [3/5] 跳过构建（--no-build）"
    echo "== [4/5] 跳过 dist 同步（--no-build）"
else
    echo "== [3/5] 构建注入载荷 payload.dex 与测试小游戏 APK"
    SDK="$SDK_DIR" bash "$ROOT/tools/m0/build.sh" | tail -3
    cp "$ROOT/tools/m0/build/payload.dex" "$ROOT/patcher/android/app/src/main/assets/payload/payload.dex"
    cp "$ROOT"/payload/native/out/libscan-*.so "$ROOT/patcher/android/app/src/main/assets/payload/"
    mkdir -p "$ROOT/out"
    bash "$ROOT/tools/m0/run.sh" "$ROOT/tools/m0/fixtures/game.apk" "$ROOT/$GAME_OUT" \
        "$ROOT/payload/native/out/libscan-arm64-v8a.so" | tail -3
    shopt -s nullglob
    for f in "$ROOT"/dist/CE2APK-Game-*.apk; do
        [[ "$f" == "$ROOT/$GAME_OUT" ]] || rm -f "$f"
    done
    shopt -u nullglob

    echo "== [4/5] 构建 Patcher App 并同步 dist/"
    GRADLE_BIN="${GRADLE:-/d/tools/gradle-8.11.1/bin/gradle}"
    if [[ ! -x "$GRADLE_BIN" ]]; then
        echo "找不到 gradle：$GRADLE_BIN（用 GRADLE=... 指定）" >&2
        exit 1
    fi
    export JAVA_HOME="${JAVA_HOME:-D:\\Program Files\\Eclipse Adoptium\\jdk-21.0.6.7-hotspot}"
    if [[ ! -f "$ROOT/patcher/android/local.properties" ]]; then
        SDK_WIN="$SDK_DIR"
        if command -v cygpath >/dev/null 2>&1; then
            SDK_WIN="$(cygpath -m "$SDK_DIR" | sed 's#/#\\\\#g; s#:#\\:#')"
        fi
        printf 'sdk.dir=%s\n' "$SDK_WIN" > "$ROOT/patcher/android/local.properties"
        echo "已生成 patcher/android/local.properties（sdk.dir=$SDK_WIN）"
    fi
    (cd "$ROOT/patcher/android" && "$GRADLE_BIN" --no-daemon assembleDebug --console=plain | tail -4)

    APK="$ROOT/patcher/android/app/build/outputs/apk/debug/app-debug.apk"
    if [[ ! -f "$APK" ]]; then
        echo "构建产物不存在：$APK" >&2
        exit 1
    fi
    cp "$APK" "$ROOT/$PATCHER_OUT"
    shopt -s nullglob
    for f in "$ROOT"/dist/CE2APK-Patcher-*.apk; do
        [[ "$f" == "$ROOT/$PATCHER_OUT" ]] || rm -f "$f"
    done
    shopt -u nullglob
    echo "== [4b/5] 打包 PC 端工具 zip（给手机 APK 打补丁的 PC 工具，Release 附件）"
    PYTHONIOENCODING=utf-8 "$PY" "$ROOT/tools/pack_pc_tool.py" --out "$ROOT/dist" | tail -3
    shopt -s nullglob
    for f in "$ROOT"/dist/ce2apk-pc-v*.zip; do
        [[ "$f" == "$ROOT/$PCZIP_OUT" ]] || rm -f "$f"
    done
    shopt -u nullglob

    echo "== [4c/5] 构建 PC 桌面版 GUI（Windows exe + win64 zip；非 Windows 自动跳过）"
    PC_GUI_SKIP_REASON=""
    if [[ "$NO_PC_GUI" == "1" || "${SKIP_PC_GUI:-0}" == "1" ]]; then
        PC_GUI_SKIP_REASON="--no-pc-gui / SKIP_PC_GUI=1"
    elif [[ "${OSTYPE:-}" != msys* && "${OSTYPE:-}" != cygwin* ]]; then
        PC_GUI_SKIP_REASON="非 Windows 环境（OSTYPE=${OSTYPE:-unknown}）"
    elif [[ ! -f "$ROOT/tools/pc-gui/build.sh" ]]; then
        PC_GUI_SKIP_REASON="缺 tools/pc-gui/build.sh"
    else
        # JDK 用 unix 风格路径（pc-gui/build.sh 里用 [[ -f "$JDK/bin/java" ]] 探测）：
        # 优先 JDK，其次把 JAVA_HOME（可能是 Windows 路径）用 cygpath -u 转成可用路径。
        PCG_JDK="${JDK:-}"
        if [[ -z "$PCG_JDK" && -n "${JAVA_HOME:-}" ]]; then
            if command -v cygpath >/dev/null 2>&1; then
                PCG_JDK="$(cygpath -u "$JAVA_HOME" 2>/dev/null || true)"
            fi
            [[ -n "$PCG_JDK" ]] || PCG_JDK="$JAVA_HOME"
        fi
        [[ -n "$PCG_JDK" ]] || PCG_JDK="/d/Program Files/Eclipse Adoptium/jdk-21.0.6.7-hotspot"
        [[ -f "$PCG_JDK/bin/jpackage" ]] || PC_GUI_SKIP_REASON="找不到 JDK 21 的 jpackage（JDK=$PCG_JDK）"
    fi
    if [[ -n "$PC_GUI_SKIP_REASON" ]]; then
        echo "  跳过 PC 桌面版 GUI 构建：$PC_GUI_SKIP_REASON"
    else
        # [3/5] 刚编过 payload.dex → PC_GUI_SKIP_M0_BUILD=1 避免重编；JDK / SDK / PY 透传给 build.sh
        PC_GUI_SKIP_M0_BUILD=1 JDK="$PCG_JDK" SDK="$SDK_DIR" PY="$PY" \
            bash "$ROOT/tools/pc-gui/build.sh" --no-selftest | tail -4
        PCG_ZIP="$ROOT/tools/pc-gui/dist/ce2apk-pc-gui-v${VERSION}-win64.zip"
        if [[ ! -f "$PCG_ZIP" ]]; then
            echo "PC GUI 构建没有产出：$PCG_ZIP" >&2
            exit 1
        fi
        cp "$PCG_ZIP" "$ROOT/$PCGZIP_OUT"
        shopt -s nullglob
        for f in "$ROOT"/dist/ce2apk-pc-gui-v*.zip; do
            [[ "$f" == "$ROOT/$PCGZIP_OUT" ]] || rm -f "$f"
        done
        shopt -u nullglob
        BUILT_PC_GUI=1
        echo "  PC 桌面版 GUI zip → $PCGZIP_OUT"
    fi

    (cd "$ROOT/dist" && sha256sum "$(basename "$PATCHER_OUT")" "$(basename "$GAME_OUT")" "$(basename "$PCZIP_OUT")" > SHA256SUMS.txt)
    if [[ "$BUILT_PC_GUI" == "1" && -f "$ROOT/$PCGZIP_OUT" ]]; then
        (cd "$ROOT/dist" && sha256sum "$(basename "$PCGZIP_OUT")" >> SHA256SUMS.txt)
    fi
    cat "$ROOT/dist/SHA256SUMS.txt"
fi

echo "== [5/5] 提交并打 tag"
if [[ -z "$(git status --porcelain)" ]]; then
    echo "工作区没有任何变化，跳过提交" >&2
    DONE=1
    exit 0
fi
BRANCH="$(git rev-parse --abbrev-ref HEAD)"
git add -A
# 兜底：dist/ 里的本地产物（两个 APK + PC 工具 zip + PC GUI win64 zip + SHA256SUMS）只是本地验证用，绝不入库。
# .gitignore 已经 ignore 它们；万一哪天规则被删了，这里把它们从索引里踢掉（工作区文件保留）。
for f in "$PATCHER_OUT" "$GAME_OUT" "$PCZIP_OUT" "$PCGZIP_OUT" "dist/SHA256SUMS.txt"; do
    git rm --cached --quiet --ignore-unmatch -- "$f" >/dev/null 2>&1 || true
done
MSG="release: v${VERSION} ${TITLE}"
FULL_NOTES="$(printf '%s\n' "${NOTES[@]}")"
git commit -q -m "$MSG" -m "$FULL_NOTES"
git tag -a "v${VERSION}" -m "v${VERSION} ${TITLE}"
echo "已提交 $(git log --oneline -1) 并打标签 v${VERSION}"

if [[ "$NO_PUSH" == "1" ]]; then
    echo "--no-push：未推送。稍后手动执行：git push origin $BRANCH && git push origin v$VERSION"
else
    git push origin "$BRANCH"
    git push origin "v${VERSION}"
    echo "已推送 $BRANCH 与 tag v${VERSION}；GitHub Actions 会自动跑自测并创建 Release v${VERSION}"
fi
DONE=1
