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


@case("ci.yml：产物文件名由 CHANGELOG version 拼接（与 release.sh 同模板），并同步 stage/SHA256SUMS.txt")
def _(c):
    doc = ci_doc()
    steps = doc["jobs"]["build-apk"]["steps"]
    prep = [s for s in steps if "准备产物" in str(s.get("name") or "")]
    c.ok(len(prep) == 1, "build-apk 应有「准备产物」步骤")
    script = str(prep[0].get("run") or "") if prep else ""
    c.ok("CHANGELOG.json" in script and '"version"' in script, "版本号必须从 CHANGELOG.json 读")
    c.ok('PATCHER="CE2APK-Patcher-v${VER}.apk"' in script, "Patcher 产物名 = CE2APK-Patcher-v<VER>.apk")
    c.ok('GAME="CE2APK-Game-v${VER}-arm64-test.apk"' in script, "Game 产物名 = CE2APK-Game-v<VER>-arm64-test.apk")
    c.ok('"stage/$PATCHER"' in script, "应把 app-debug.apk 复制成带版本号的名字到 stage/")
    c.ok('cp "dist/$GAME" "stage/$GAME"' in script, "应从 dist/ 取带版本号的测试游戏包")
    c.ok('sha256sum "$PATCHER" "$GAME"' in script, "SHA256SUMS 覆盖两个产物")
    c.ok("uploads stage/" in script or "mkdir -p stage" in script, "应建 stage 目录")
    # 与 release.sh 模板一致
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
    c.ok("ASSETS=(stage/*.apk stage/SHA256SUMS.txt)" in txt, "Release 资产应从 stage/*.apk 取（通配覆盖带版本号文件名）")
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


@case("dist/ 一致：产物的名字与当前 CHANGELOG version 一致、SHA256SUMS 对得上、无旧版本号残留")
def _(c):
    data = version_and_changelog()
    ver = data["version"]
    patcher = "CE2APK-Patcher-v%s.apk" % ver
    game = "CE2APK-Game-v%s-arm64-test.apk" % ver
    dist = os.path.join(ROOT, "dist")
    names = sorted(os.listdir(dist))
    c.ok(patcher in names, "dist/ 应有 %s（CI 会 cp dist/$GAME 与发布 Release 用）" % patcher)
    c.ok(game in names, "dist/ 应有 %s" % game)
    apks = [n for n in names if n.endswith(".apk")]
    stale = [n for n in apks if n not in (patcher, game)]
    c.eq(stale, [], "dist/ 里不应残留旧版本号的 APK（release.sh 会清理，CI 也按当前版本命名）")

    sums = os.path.join(dist, "SHA256SUMS.txt")
    c.ok(os.path.isfile(sums), "dist/SHA256SUMS.txt 应存在")
    with open(sums, encoding="utf-8") as f:
        lines = [ln.strip() for ln in f if ln.strip()]
    listed = {}
    for ln in lines:
        m = re.match(r"^([0-9a-f]{64})\s+\*?(.+)$", ln)
        c.ok(m is not None, "SHA256SUMS 行格式应为 '<sha256>  <文件名>'：%r" % ln)
        if m:
            listed[m.group(2)] = m.group(1)
    c.eq(sorted(listed.keys()), sorted([patcher, game]), "SHA256SUMS.txt 应恰好列这两个产物")
    for name in (patcher, game):
        if name in listed and name in names:
            with open(os.path.join(dist, name), "rb") as f:
                got = hashlib.sha256(f.read()).hexdigest()
            c.eq(listed[name], got, "%s 的 SHA256 与 dist/SHA256SUMS.txt 一致" % name)


@case("跨文件一致：release_notes.py 写的下载文件名 == CI stage/ 里的资产名 == dist/ 里的文件名")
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
    ):
        c.ok(tmpl_ci in ci, "CI 命名模板缺失：%s" % tmpl_ci)
        c.ok(tmpl_sh in sh, "release.sh 命名模板缺失：%s" % tmpl_sh)
        c.eq(tmpl_ci.replace("${VER}", ver), name, "CI 模板展开 = 当前版本产物名")
        c.eq(tmpl_sh.replace("${VERSION}", ver).split("/")[-1], name, "release.sh 模板展开 = 当前版本产物名")
        c.ok(("`%s`" % name) in out, "release 说明应指向 %s" % name)
        c.ok(os.path.isfile(os.path.join(ROOT, "dist", name)), "dist/ 应有 %s" % name)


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
