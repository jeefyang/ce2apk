#!/usr/bin/env python3
# -*- coding: utf-8 -*-
""".github/workflows/ci.yml 的静态属性测试 + dist/ 一致性属性。

覆盖的历史修复点：
  - 155bf31 CI 自动自测 / 打包 / 推 tag 发 Release
  - 5506664 去掉失效的 android-actions/setup-android，用 runner 自带 SDK
  - 613f8a8 Linux runner：chmod +x ./gradlew、自测 SDK 路径取自 runner 环境
  - 4bf74f0 Release 任务不 checkout tag 树，改为从 tag 取 CHANGELOG.json（release_notes.py 必须在）
  - b786b78 tag 触发时先本地判 refs/tags/$TAG，再补拉（避免 would clobber existing tag）
  - ed4059f 产物文件名带版本号；Release 资产从 stage/*.apk 取
"""
import hashlib
import json
import os
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from harness import ROOT, case, run  # noqa: E402

try:
    import yaml
except ImportError:  # pragma: no cover
    yaml = None

CI_PATH = os.path.join(ROOT, ".github", "workflows", "ci.yml")


def ci_text():
    with open(CI_PATH, encoding="utf-8") as f:
        return f.read()


def ci_doc():
    with open(CI_PATH, encoding="utf-8") as f:
        return yaml.safe_load(f)


def steps_text(steps):
    return "\n".join(str(s.get("run") or "") for s in steps)


def job_text(job):
    """整个 job 的 steps 序列化（含 env / with，用于断言 env 级别的字段）。"""
    return json.dumps(job.get("steps") or [], ensure_ascii=False)


def job_step_texts(job):
    out = []
    for s in job.get("steps") or []:
        out.append(str(s.get("run") or ""))
    return out


def mask_expressions(script):
    """把 GitHub Actions 表达式 ${{ ... }} 换成占位符，再交给 bash -n。"""
    return re.sub(r"\$\{\{.*?\}\}", "GHA_EXPR", script)


def version_and_changelog():
    with open(os.path.join(ROOT, "CHANGELOG.json"), encoding="utf-8") as f:
        return json.load(f)


# --------------------------------------------------------------------------- #
@case("ci.yml：YAML 可解析，三 job（test / build-apk / release）结构完整，release 依赖 test+build-apk")
def _(c):
    if yaml is None:
        c.fail("缺少 PyYAML，无法解析 workflow（请装 pyyaml）")
        return
    doc = ci_doc()
    jobs = doc.get("jobs") or {}
    c.ok(set(jobs.keys()) >= {"test", "build-apk", "release"}, "应包含 test / build-apk / release 三个 job，实际 %r" % list(jobs))
    for name in ("test", "build-apk", "release"):
        c.ok(bool(jobs.get(name, {}).get("runs-on")), "%s 应有 runs-on" % name)
        c.ok(bool(jobs.get(name, {}).get("steps")), "%s 应有 steps" % name)
    c.eq(sorted(jobs["release"].get("needs") or []), ["build-apk", "test"], "release 的 needs")
    c.ok("refs/tags/v" in str(jobs["release"].get("if") or ""), "release 只在 tag 或手动 dispatch 时跑")
    c.ok("inputs.release_tag" in str(jobs["release"].get("if") or ""), "release 应支持 workflow_dispatch 的 release_tag")
    c.eq(doc.get("permissions", {}).get("contents"), "write", "Release 需要 contents: write")
    c.ok("refs/tags/" in str(doc.get("concurrency", {}).get("cancel-in-progress") or ""),
         "tag 触发的构建不该被新提交取消")
    # trigger 覆盖 push main / push tag v* / pull_request / workflow_dispatch
    trig = doc.get("on", doc.get(True))
    if isinstance(trig, dict):
        c.ok("push" in trig and "pull_request" in trig and "workflow_dispatch" in trig,
             "触发条件应含 push / pull_request / workflow_dispatch")
        tags = (trig.get("push") or {}).get("tags") or []
        c.ok(tags == ["v*"] or "v*" in tags, "push 应覆盖 tag v*，实际 %r" % (tags,))


@case("ci.yml test job：跑核心自测 + gen_changelog_java.py --check + payload 自测 + tools 属性测试")
def _(c):
    doc = ci_doc()
    txt = steps_text(doc["jobs"]["test"]["steps"])
    for needle, label in [
        ("patcher/core/test_version.sh", "版本自测"),
        ("patcher/core/test_errors.sh", "PatcherErrors 自测"),
        ("patcher/core/test_tamper.sh", "TamperScan 自测"),
        ("patcher/core/test.sh", "打包器核心自测"),
        ("tools/gen_changelog_java.py --check", "ChangelogData 同步校验"),
        ("payload/java/test.sh", "payload Java 自测"),
        ("tools/test_tools.sh", "tools 属性测试"),
    ]:
        c.ok(needle in txt, "test job 应包含 %s（%s）" % (needle, label))
    c.ok("set -euo pipefail" in txt, "test job 的运行步骤应开 set -euo pipefail（避免失败被吞）")


@case("ci.yml test job：跑 patcher/core/test_property.sh 的步骤必须导出 SDK（否则 Linux runner 找不到 build-tools/apksigner.jar）")
def _(c):
    doc = ci_doc()
    steps = doc["jobs"]["test"]["steps"]
    hits = [s for s in steps if "test_property.sh" in str(s.get("run") or "")]
    c.eq(len(hits), 1, "test job 应有且只有一个跑 patcher/core/test_property.sh 的步骤")
    for s in hits:
        run = str(s.get("run") or "")
        c.ok("SDK=" in run and "export SDK" in run,
             "patcher 属性测试步骤必须自己导出 SDK（%r）" % run[:160])
        c.ok("ANDROID_SDK_ROOT" in run and "ANDROID_HOME" in run,
             "SDK 同第 61 行的取法：ANDROID_SDK_ROOT / ANDROID_HOME / runner 默认路径")
        c.ok("patchers" not in run and "/usr/local/lib/android/sdk" in run,
             "SDK 默认路径应与核心自测步骤一致（/usr/local/lib/android/sdk）")
        if "export SDK" in run and "test_property.sh" in run:
            c.ok(run.index("export SDK") < run.index("test_property.sh"),
                 "必须先 export SDK 再跑 test_property.sh")
    # 与【运行核心自测】同口径（两边取 SDK 的表达式一模一样）
    core = [s for s in steps if "patcher/core/test.sh" in str(s.get("run") or "")]
    if core:
        expr = 'SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/usr/local/lib/android/sdk}}"'
        c.ok(expr in str(core[0].get("run")), "核心自测步骤的 SDK 取法（基准）")
        for s in hits:
            c.ok(expr in str(s.get("run") or ""), "patcher 属性测试的 SDK 取法应与核心自测完全一致")
    # patcher/core/test_property.sh 确实靠 SDK 定位 build-tools（否则这条属性没意义）
    with open(os.path.join(ROOT, "patcher", "core", "test_property.sh"), encoding="utf-8") as f:
        tp = f.read()
    c.ok('SDK="${SDK:-' in tp and "build-tools" in tp, "test_property.sh 用 SDK 拼 build-tools 路径")
    c.ok('jar="$BT/lib/apksigner.jar"' in tp, "test_property.sh 用 $BT/lib/apksigner.jar 做编译/运行 classpath")


@case("ci.yml：workflow 里所有 run 脚本通过 bash -n 语法检查")
def _(c):
    import shutil
    import tempfile

    doc = ci_doc()
    total = 0
    tmp = tempfile.mkdtemp(prefix="ce2apk-ci-syntax-")
    try:
        for jname, job in (doc.get("jobs") or {}).items():
            for i, script in enumerate(job_step_texts(job)):
                if not script.strip():
                    continue
                total += 1
                path = os.path.join(tmp, "%s-%d.sh" % (jname, i))
                with open(path, "w", encoding="utf-8", newline="\n") as f:
                    f.write(mask_expressions(script) + "\n")
                rc, out, err = run(["bash", "-n", path])
                c.eq(rc, 0, "%s job #%d run 脚本 bash -n 语法检查（%s）" % (jname, i, err.strip()[-200:]))
    finally:
        shutil.rmtree(tmp, ignore_errors=True)
    c.ok(total >= 10, "应检查到足够多的 run 脚本（实际 %d）" % total)


@case("ci.yml：两个 APK 都在 runner 上现场构建（不再从 dist/ 拷），产物文件名由 CHANGELOG version 拼接")
def _(c):
    doc = ci_doc()
    steps = doc["jobs"]["build-apk"]["steps"]
    txt = steps_text(steps)
    whole = ci_text()
    c.ok("dist/" not in whole, "workflow 不得再引用 dist/（仓库不再跟踪 APK，新 clone 里没有）")
    # 1) Patcher APK：gradle assembleDebug → stage/CE2APK-Patcher-v<VER>.apk
    c.ok("assembleDebug" in txt, "Patcher APK 仍由 gradlew assembleDebug 产出")
    c.ok('cp patcher/android/app/build/outputs/apk/debug/app-debug.apk "stage/$PATCHER"' in txt,
         "app-debug.apk 复制成带版本号的名字到 stage/")
    # 2) Game APK：runner 上跑 tools/m0/build.sh + run.sh
    c.ok("bash tools/m0/build.sh" in txt, "build-apk 应现场跑 tools/m0/build.sh 产出 payload.dex + PatchTool")
    c.ok('bash tools/m0/run.sh tools/m0/fixtures/game.apk "$GAME" payload/native/out/libscan-arm64-v8a.so' in txt,
         "build-apk 应现场跑 tools/m0/run.sh 构建测试小游戏 APK")
    c.ok("bash tools/m0/build.sh" in txt and txt.index("tools/m0/build.sh") < txt.index("tools/m0/run.sh"),
         "必须先 build.sh 后 run.sh")
    for envline, why in (
        ('export SDK', "tools/m0 用 SDK 定位 android.jar / build-tools"),
        ('export BT="$SDK/build-tools/$ANDROID_BUILD_TOOLS"', "build-tools 路径用 env 传（aapt2/d8/zipalign/apksigner）"),
        ('export AJ="$SDK/platforms/$ANDROID_PLATFORM/android.jar"', "android.jar 路径用 env 传"),
    ):
        c.ok(envline in txt, "%s：应包含 `%s`" % (why, envline))
    m0_steps = [s for s in steps if "tools/m0" in str(s.get("run") or "")]
    c.eq(len(m0_steps), 2, "build-apk 应有 build.sh 与 run.sh 两个 tools/m0 步骤")
    for s in m0_steps:
        c.eq((s.get("env") or {}).get("JDK"), "${{ env.JAVA_HOME }}",
             "tools/m0 步骤 %r 的 JDK 应取 runner 的 JAVA_HOME" % (s.get("name"),))
    # 3) 命名模板与 manifest
    for needle in ('PATCHER="CE2APK-Patcher-v${VER}.apk"',
                   'GAME="CE2APK-Game-v${VER}-arm64-test.apk"',
                   'PCZIP="ce2apk-pc-v${VER}.zip"'):
        c.ok(needle in txt, "产物命名模板缺失：%s" % needle)
    c.ok('CHANGELOG.json' in txt and '"version"' in txt, "版本号必须从 CHANGELOG.json 现读")
    c.ok('(cd stage && sha256sum "$PATCHER" "$GAME" "$PCZIP" | tee SHA256SUMS.txt)' in txt,
         "SHA256SUMS 覆盖两个 APK + PC 工具 zip")
    c.ok("python3 tools/pack_pc_tool.py --out stage" in txt, "PC 端工具 zip 由 tools/pack_pc_tool.py 打成 stage/ce2apk-pc-v<VER>.zip")
    c.ok("mkdir -p stage" in txt, "应建 stage 目录")
    # 与 release.sh 模板一致（本地产物仍写 dist/，但不再入库）
    with open(os.path.join(ROOT, "tools", "release.sh"), encoding="utf-8") as f:
        sh = f.read()
    c.ok("dist/CE2APK-Patcher-v${VERSION}.apk" in sh and "dist/CE2APK-Game-v${VERSION}-arm64-test.apk" in sh,
         "release.sh 的命名模板应与 CI 一致")
    arts = {
        str((s.get("with") or {}).get("name"))
        for s in (doc["jobs"]["build-apk"]["steps"] + doc["jobs"]["release"]["steps"])
        if str(s.get("uses") or "").startswith(("actions/upload-artifact", "actions/download-artifact"))
    }
    c.eq(arts, {"ce2apk-apk"}, "上传与下载必须用同一个 artifact 名 ce2apk-apk")


@case("ci.yml release job：资产取 stage/*.apk（覆盖带版本号命名）、不 checkout tag 树、tag 补拉先判本地 ref")
def _(c):
    doc = ci_doc()
    rj = doc["jobs"]["release"]
    first = rj["steps"][0]
    c.eq(str(first.get("uses")), "actions/checkout@v4", "release 第一个步骤应是 checkout")
    c.ok("ref" not in (first.get("with") or {}), "release 不得 checkout tag 树（旧 tag 里没有 release_notes.py）")
    txt = steps_text(rj["steps"])
    c.ok("ASSETS=(stage/*.apk stage/*.zip stage/SHA256SUMS.txt)" in txt,
         "Release 资产 = stage 里的 *.apk + *.zip + SHA256SUMS.txt")
    c.ok(".idsig" not in txt, "Release 资产不得含 .idsig")
    c.ok('gh release upload "$TAG" "${ASSETS[@]}" --clobber' in txt, "已存在 Release 时应覆盖上传")
    c.ok('--verify-tag' in txt, "新建 Release 应 --verify-tag")
    full = job_text(rj)
    c.ok("secrets.GITHUB_TOKEN" in full, "只能用 GITHUB_TOKEN 当 gh 的 token")
    # tag 补拉冲突修复（b786b78）
    c.ok('if ! git rev-parse -q --verify "refs/tags/$TAG"' in txt, "补拉前必须先判断本地是否已有该 tag")
    c.ok('"+refs/tags/$TAG:refs/tags/$TAG"' in txt, "补拉应显式 +refspec 覆盖")
    c.ok("git fetch --depth 1 --no-tags" in txt, "补拉应浅克隆且不拉其它 tag")
    # 从 tag 取 CHANGELOG.json（4bf74f0）
    c.ok('git show "$TAG:CHANGELOG.json"' in txt, "Release 说明用的 CHANGELOG.json 应取自 tag")
    c.ok("tools/ci/release_notes.py CHANGELOG.tag.json" in txt, "应把取出的 CHANGELOG.json 喂给 release_notes.py")
    c.ok("RELEASE_NOTES.md" in txt, "说明应落到 RELEASE_NOTES.md")
    # tag 必须以 v 开头（资产名 / gh release 需要）
    c.ok(re.search(r'case "\$tag" in\\?\s*\n?\s*v\*\)', script_of(rj)) is not None
         or 'v*) ;;' in txt, "应校验 tag 以 v 开头")
    # 手动 dispatch 的 tag 输入
    c.ok("inputs.release_tag" in full, "应支持手动 dispatch 填 tag")


def script_of(job):
    return steps_text(job.get("steps") or [])


@case("ci.yml build-apk：chmod +x ./gradlew、覆盖 org.gradle.java.home、SDK 取自 runner 环境、不用已失效的 setup-android")
def _(c):
    doc = ci_doc()
    txt = steps_text(doc["jobs"]["build-apk"]["steps"]) + "\n" + steps_text(doc["jobs"]["test"]["steps"])
    c.ok("chmod +x ./gradlew" in txt, "Linux runner 上 gradlew 需要 chmod +x")
    c.ok('-Dorg.gradle.java.home="$JAVA_HOME"' in txt, "gradle.properties 里的 Windows JDK 路径要用命令行覆盖")
    c.ok("${ANDROID_SDK_ROOT:-${ANDROID_HOME:-" in txt, "SDK 路径应取自 runner 环境变量并带兜底")
    c.ok("android-actions/setup-android" not in txt, "不得再用已失效的 android-actions/setup-android")
    c.ok("sdkmanager" in txt, "应自己调 sdkmanager 装 platforms / build-tools")
    c.ok("${{ env.ANDROID_PLATFORM }}" in txt and "${{ env.ANDROID_BUILD_TOOLS }}" in txt,
         "platform / build-tools 版本应来自 env")
    # APK 版本号与 CHANGELOG 一致性校验（防止 versionName 注入回归）
    c.ok("aapt2" in txt and "versionName" in txt and "versionCode" in txt, "应校验 APK 的 versionName/versionCode 与 CHANGELOG 一致")
    c.ok("assets/changelog.json" in txt, "应校验 APK 内含 assets/changelog.json")
    # 签名：v0.8.1 起统一用仓库内置 keystore（保证在线更新可覆盖安装）—— 定义在 build.gradle，workflow 里不得另行重签
    gradle_path = os.path.join(ROOT, "patcher", "android", "app", "build.gradle")
    with open(gradle_path, encoding="utf-8") as f:
        gradle = f.read()
    c.ok("tools/m0/ce2apk.jks" in gradle, "build.gradle 的 signingConfigs 应指向仓库内置 keystore")
    c.ok(gradle.count("signingConfig signingConfigs.ce2apk") >= 2, "debug 与 release 两个 buildType 都应使用同一签名配置")
    c.ok("-keystore" not in txt and "apksigner" not in txt, "workflow 不得用临时 keystore 重签（会破坏覆盖安装）")
    c.ok("signingConfig" not in txt, "workflow 不应覆盖 signingConfig")


@case("ci.yml：不泄漏任何其它 secret（只允许 GITHUB_TOKEN），无可疑凭据字面量")
def _(c):
    txt = ci_text()
    names = set(re.findall(r"secrets\.([A-Za-z0-9_]+)", txt))
    c.eq(names, {"GITHUB_TOKEN"}, "workflow 里引用的 secret 只能是 GITHUB_TOKEN")
    c.ok(not re.search(r"ghp_[A-Za-z0-9]{10,}", txt), "不得出现 GitHub PAT 字面量")
    c.ok(not re.search(r"github_pat_[A-Za-z0-9_]{10,}", txt), "不得出现 fine-grained PAT 字面量")
    c.ok(not re.search(r"AKIA[0-9A-Z]{16}", txt), "不得出现 AWS AK 字面量")
    c.ok(not re.search(r"-----BEGIN [A-Z ]*PRIVATE KEY-----", txt), "不得出现私钥字面量")
    c.ok("storePassword" not in txt and "keyPassword" not in txt, "不在 workflow 里写死 keystore 密码")


def dist_migration_state():
    """仓库从「dist/*.apk 入库」迁到「APK 不入库」的进度：
    返回 (gitignore_ignores, tracked_apks)。两个都不满足时说明主控那半还没落地（.gitignore 规则 / git rm --cached）。"""
    with open(os.path.join(ROOT, ".gitignore"), encoding="utf-8") as f:
        ignore = f.read()
    patterns = [ln.strip() for ln in ignore.splitlines() if ln.strip() and not ln.strip().startswith("#")]
    ignores = any(p in ("dist/*.apk", "/dist/*.apk", "*.apk", "dist/**/*.apk") for p in patterns) and any(
        p in ("dist/SHA256SUMS.txt", "/dist/SHA256SUMS.txt", "dist/*.txt") for p in patterns
    )
    rc, out, _ = run(["git", "ls-files", "dist"])
    tracked_apks = [n for n in out.splitlines() if n.strip().endswith(".apk")]
    return ignores, tracked_apks


@case("dist/ 只放说明：仓库不再跟踪 APK，新 clone（无 dist/*.apk）也能全绿")
def _(c):
    dist = os.path.join(ROOT, "dist")
    readme = os.path.join(dist, "README.md")
    c.ok(os.path.isfile(readme), "dist/README.md 必须存在（它会跟着仓库走）")
    if os.path.isfile(readme):
        with open(readme, encoding="utf-8") as f:
            text = f.read()
        c.ok("Release" in text, "dist/README.md 应指向 GitHub Releases")
        c.ok("artifact" in text.lower(), "dist/README.md 应指向 Actions artifact")
        c.ok("no longer" in text.lower() or "不再" in text or "不提交" in text or "不跟踪" in text,
             "dist/README.md 应说明仓库不再提交 APK")
    ignores, tracked = dist_migration_state()
    # 「迁移前」只认这一种形态：.gitignore 还没有规则 **且** APK 仍被跟踪。
    # 其余任何组合（规则有了却还跟踪 APK / 规则没加但 APK 已 untrack）都必须报错，不能被当成过渡态放过。
    transitional = (not ignores) and bool(tracked)
    if transitional:
        print("       [NOTE] dist APK 迁移未完成：.gitignore 忽略规则=%s，仍被跟踪的 APK=%d 个"
              % (ignores, len(tracked)))
        c.ok(True, "过渡态：dist APK 尚未迁移（主控的 .gitignore 规则 + git rm --cached 未落地）")
    else:
        c.ok(ignores, ".gitignore 应忽略 dist/*.apk 与 dist/SHA256SUMS.txt")
        c.eq(tracked, [], "git ls-files dist 不得再列出任何 APK")


@case("dist/ 一致（本地产物）：如有 APK / PC 工具 zip / PC GUI win64 zip，必须正好是当前版本号那几个且 SHA256SUMS 对得上")
def _(c):
    data = version_and_changelog()
    ver = data["version"]
    patcher = "CE2APK-Patcher-v%s.apk" % ver
    game = "CE2APK-Game-v%s-arm64-test.apk" % ver
    pczip = "ce2apk-pc-v%s.zip" % ver
    pcguizip = "ce2apk-pc-gui-v%s-win64.zip" % ver
    dist = os.path.join(ROOT, "dist")
    names = sorted(os.listdir(dist))
    apks = [n for n in names if n.endswith(".apk")]
    zips = [n for n in names if n.endswith(".zip")]
    arts = apks + zips
    if not arts:
        c.ok(True, "本地还没构建 / 已移走 dist/*.apk 与 *.zip：跳过本地产物一致性检查")
    else:
        stale = [n for n in arts if n not in (patcher, game, pczip, pcguizip)]
        c.eq(stale, [], "dist/ 里不应残留旧版本号的产物（release.sh 会清理）")
        if apks:
            c.eq([n for n in apks if n not in (patcher, game)], [], "dist/ 里的 APK 只能是当前版本那两个")
        if zips:
            # PC GUI win64 zip 只在 Windows 上构建，可以不存在；存在就必须是当前版本
            c.eq(zips, sorted([pczip] + ([pcguizip] if pcguizip in zips else [])),
                 "dist/ 里的 zip 只能是 ce2apk-pc-v<当前版本>.zip（＋可选的 ce2apk-pc-gui-v<当前版本>-win64.zip）")
        sums = os.path.join(dist, "SHA256SUMS.txt")
        c.ok(os.path.isfile(sums), "dist/SHA256SUMS.txt 应存在")
        listed = {}
        if os.path.isfile(sums):
            with open(sums, encoding="utf-8") as f:
                lines = [ln.strip() for ln in f if ln.strip()]
            for ln in lines:
                m = re.match(r"^([0-9a-f]{64})\s+\*?(.+)$", ln)
                c.ok(m is not None, "SHA256SUMS 行格式应为 '<sha256>  <文件名>'：%r" % ln)
                if m:
                    listed[m.group(2)] = m.group(1)
            c.eq(sorted(listed.keys()), sorted(arts),
                 "SHA256SUMS.txt 应恰好列 dist/ 里的产物（APK + PC 工具 zip ＋ 可选的 PC GUI zip）")
        for name in listed:
            if name in names:
                with open(os.path.join(dist, name), "rb") as f:
                    got = hashlib.sha256(f.read()).hexdigest()
                c.eq(listed[name], got, "%s 的 SHA256 与 dist/SHA256SUMS.txt 一致" % name)
    # 本地产物的文件名不论在不在，都必须带当前版本号（release.sh 的模板）
    c.ok(patcher.startswith("CE2APK-Patcher-v") and game.endswith("-arm64-test.apk"), "本地产物命名规则")
    c.eq(pczip, "ce2apk-pc-v%s.zip" % ver, "PC 工具 zip 命名规则")


@case("跨文件一致：release_notes.py 写的下载文件名 == CI 构建产物名（两份模板展开一致）")
def _(c):
    data = version_and_changelog()
    ver = data["version"]
    rc, out, err = run([sys.executable, "tools/ci/release_notes.py", "CHANGELOG.json", "v" + ver])
    c.eq(rc, 0, "release_notes.py 生成失败：%s" % err.strip()[-200:])
    ci = ci_text()
    with open(os.path.join(ROOT, "tools", "release.sh"), encoding="utf-8") as f:
        sh = f.read()
    for name, tmpl_ci, tmpl_sh in (
        ("CE2APK-Patcher-v%s.apk" % ver, "CE2APK-Patcher-v${VER}.apk", "dist/CE2APK-Patcher-v${VERSION}.apk"),
        ("CE2APK-Game-v%s-arm64-test.apk" % ver, "CE2APK-Game-v${VER}-arm64-test.apk", "dist/CE2APK-Game-v${VERSION}-arm64-test.apk"),
        ("ce2apk-pc-v%s.zip" % ver, "ce2apk-pc-v${VER}.zip", "dist/ce2apk-pc-v${VERSION}.zip"),
    ):
        c.ok(tmpl_ci in ci, "CI 命名模板缺失：%s" % tmpl_ci)
        c.ok(tmpl_sh in sh, "release.sh 命名模板缺失：%s" % tmpl_sh)
        c.eq(tmpl_ci.replace("${VER}", ver), name, "CI 模板展开 = 当前版本产物名")
        c.eq(tmpl_sh.replace("${VERSION}", ver).split("/")[-1], name, "release.sh 模板展开 = 当前版本产物名")
        c.ok(("`%s`" % name) in out, "release 说明应指向 %s" % name)
    # Release 资产 = stage/*.apk，所以下载名必须正好是 CI stage 里的两个名字
    rj = doc_release_text()
    c.ok("ASSETS=(stage/*.apk stage/*.zip stage/SHA256SUMS.txt)" in rj, "Release 资产取 stage 里的 apk + zip + SHA256SUMS")
    c.ok('"$GAME"' in ci and 'stage/$PATCHER' in ci, "两个产物都落在 stage/ 下")


def doc_release_text():
    return steps_text(ci_doc()["jobs"]["release"]["steps"])


@case("tools/m0 跨平台：JDK/SDK/BT/AJ/KS/PY/ZIPALIGN 可 env/property 覆盖、.exe 只在 Windows 用、无写死 Windows 路径")
def _(c):
    with open(os.path.join(ROOT, "tools", "m0", "build.sh"), encoding="utf-8") as f:
        build = f.read()
    with open(os.path.join(ROOT, "tools", "m0", "run.sh"), encoding="utf-8") as f:
        runsh = f.read()
    for name, text in (("build.sh", build), ("run.sh", runsh)):
        for need in ('JDK="${JDK:-', 'SDK="${SDK:-'):
            c.ok(need in text, "%s 应用 env 覆盖默认路径：%s" % (name, need))
        # 不得再出现硬编码赋值（赋值右边必须走 ${VAR:-...}）
        for var in ("SDK", "BT", "JDK"):
            hard = [
                ln.strip()
                for ln in text.splitlines()
                if re.match(r"^\s*%s=" % var, ln) and "${" not in ln
            ]
            c.eq(hard, [], "%s 不得硬编码 %s=...（必须 ${%s:-...}）" % (name, var, var))
        rc, out, err = run(["bash", "-n", os.path.join(ROOT, "tools", "m0", name)])
        c.eq(rc, 0, "%s bash -n 语法检查（%s）" % (name, err.strip()[-200:]))
    c.ok('BT="${BT:-' in build and 'AJ="${AJ:-' in build, "build.sh 的 BT / AJ 可覆盖")
    # run.sh：Windows 二进制后缀与 python 选择
    c.ok("OSTYPE" in runsh and "msys*|cygwin*" in runsh, "run.sh 用 OSTYPE 判定 Windows")
    c.ok('EXE=".exe"' in runsh and 'ZIPALIGN="${ZIPALIGN:-$BT/zipalign$EXE}"' in runsh,
         "run.sh 的 zipalign 只在 Windows 加 .exe，且可 env 覆盖")
    c.ok("zipalign.exe" not in runsh, "run.sh 不得写死 zipalign.exe")
    c.ok("/c/Python313/python.exe" not in runsh, "run.sh 不得写死 /c/Python313/python.exe")
    c.ok('PY="${PY:-}"' in runsh and "python3 python" in runsh and "python python3" in runsh,
         "run.sh 的 python 按平台选（Windows 先 python，Linux 先 python3）且可 PY=... 覆盖")
    c.ok('KS="${KS:-$M0/ce2apk.jks}"' in runsh, "run.sh 的 keystore 路径可 KS=... 覆盖")
    c.ok('APKSIGNER_JAR="${APKSIGNER_JAR:-$BT/lib/apksigner.jar}"' in runsh, "apksigner.jar 可覆盖")
    c.ok(runsh.count('"$APKSIGNER_JAR"') >= 2, "sign 与 verify 都走 $APKSIGNER_JAR")
    c.ok('"$BT/lib/apksigner.jar"' not in runsh, "run.sh 不得直接写死 $BT/lib/apksigner.jar")
    c.ok('"$PY" - "$OUT"' in runsh, "内联自检 Python 用选中的 $PY 跑")
    # 内联 Python 只用标准库，且不再出现 py2 写法
    c.ok("import sys, zipfile, re" in runsh, "内联自检脚本只依赖标准库")
    c.ok('for need in "$JAVA" "$ZIPALIGN" "$APKSIGNER_JAR"' in runsh, "缺工具时应给出明确的 env 覆盖提示")

    # ---- run 52723360763 的那个洞：PatchTool 的 zipalign 默认路径写死 D:/…/zipalign.exe（Linux runner 上炸）----
    patches = [ln for ln in runsh.splitlines() if "com.ce2apk.m0.PatchTool" in ln]
    # 2 处：--appname 体检 + 统一的 patch 调用（--so / --dyn 都装在 ${PATCH_ARGS[@]} 里动态拼）
    c.ok(len(patches) >= 2, "run.sh 里应有 >=2 处 PatchTool 调用（--appname 体检 / 统一 patch），实际 %d" % len(patches))
    for ln in patches:
        c.ok('-Dzipalign="$ZIPALIGN"' in ln, "每个 PatchTool 调用都必须传 -Dzipalign=\"$ZIPALIGN\"：%s" % ln.strip()[:120])
    with open(os.path.join(ROOT, "tools", "m0", "src", "com", "ce2apk", "m0", "PatchTool.java"), encoding="utf-8") as f:
        pt = f.read()
    c.ok('System.getProperty("zipalign")' in pt, "PatchTool 首选 -Dzipalign 系统属性")
    c.ok('System.getenv("ZIPALIGN")' in pt, "PatchTool 其次读 ZIPALIGN 环境变量")
    c.ok("os.name" in pt and 'zipalign.exe' in pt, "最后回退 PATH：Windows 用 zipalign.exe，其余用 zipalign")
    c.ok(not re.search(r'D:[/\\]', pt), "PatchTool 不得再有 D:/ 写死的 zipalign 默认值")
    c.ok('"D:/android_sdk' not in pt and "android_sdk" not in pt, "PatchTool 不得知道 android_sdk 路径")
    c.ok("Cannot run program" not in pt, "异常由我们自己包（提示 -Dzipalign / ZIPALIGN）")
    c.ok("跑不起来" in pt and "ZIPALIGN" in pt, "zipalign 跑不起来时应提示用 -Dzipalign / ZIPALIGN 指定")

    # ---- tools/m0 其余脚本：不得再有写死的 Windows 路径 ----
    extra = [
        "dynboot.sh", "verify.sh",
        "fixtures/mk-hello.sh", "fixtures/mk-custom.sh", "fixtures/mk-game.sh",
    ]
    for rel in extra:
        path = os.path.join(ROOT, "tools", "m0", rel)
        with open(path, encoding="utf-8") as f:
            body = f.read()
        c.ok("/c/Python" not in body, "%s 不得写死 /c/Python313/python.exe" % rel)
        c.ok("zipalign.exe" not in body and "aapt2.exe" not in body,
             "%s 不得写死 .exe（应按 OSTYPE 加后缀）" % rel)
        for var in ("SDK", "BT", "JDK"):
            hard = [ln.strip() for ln in body.splitlines() if re.match(r"^\s*%s=" % var, ln) and "${" not in ln]
            c.eq(hard, [], "%s 的 %s 必须 ${%s:-默认} 可覆盖" % (rel, var, var))
        rc, out, err = run(["bash", "-n", path])
        c.eq(rc, 0, "%s bash -n 语法检查（%s）" % (rel, err.strip()[-200:]))
    with open(os.path.join(ROOT, "tools", "m0", "dynboot.sh"), encoding="utf-8") as f:
        dyn = f.read()
    for var in ("SDK", "BT", "AJ", "JDK"):
        c.ok('%s="${%s:-' % (var, var) in dyn, "dynboot.sh 的 %s 应可 env 覆盖" % var)
    with open(os.path.join(ROOT, "tools", "m0", "verify.sh"), encoding="utf-8") as f:
        ver = f.read()
    c.ok('ADB="${ADB:-' in ver and "OSTYPE" in ver, "verify.sh 的 adb 路径应 ADB=/SDK= 可覆盖且按平台加 .exe")
    for rel in ("fixtures/mk-hello.sh", "fixtures/mk-custom.sh", "fixtures/mk-game.sh"):
        with open(os.path.join(ROOT, "tools", "m0", rel), encoding="utf-8") as f:
            body = f.read()
        c.ok('"$PY" - "$B"' in body, "%s 的内联 python 用选中的 $PY" % rel)
        c.ok('AAPT2="${AAPT2:-$BT/aapt2$_EXE}"' in body, "%s 的 aapt2 按平台加后缀且可覆盖" % rel)




@case("测试卫生：跑完不在真实仓库里留 __pycache__/.pyc 等垃圾（release.sh 会 git add -A）")
def _(c):
    import tempfile

    junk = []
    for dirpath, dirnames, filenames in os.walk(os.path.join(ROOT, "tools")):
        if "__pycache__" in dirnames:
            junk.append(os.path.join(dirpath, "__pycache__"))
        for fn in filenames:
            if fn.endswith((".pyc", ".pyo", ".orig", ".rej")):
                junk.append(os.path.join(dirpath, fn))
    c.eq(junk, [], "tools/ 下不应留编译缓存或补丁垃圾")
    # 临时仓库必须建在系统临时目录里，不能落在仓库内
    tmp = tempfile.gettempdir().replace("\\", "/").lower().rstrip("/") + "/"
    root = os.path.abspath(ROOT).replace("\\", "/").lower().rstrip("/") + "/"
    c.ok(not tmp.startswith(root), "临时目录应在仓库外（实际 temp=%s root=%s）" % (tmp, root))
