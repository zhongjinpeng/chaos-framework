#!/usr/bin/env python3
"""校验发布相关的版本号彼此一致。

为什么需要：
    框架版本散落在四处——.mvn/maven.config 的 -Drevision、CHANGELOG.md 顶部的版本标题、
    chaos-python/chaos-tracing/pyproject.toml，以及 pom.xml 里 japicmp 的对比基线 chaos.release.compareVersion。
    任何一处漏改，下游按 CHANGELOG 声明的版本依赖时，就会解析到本机仓库里来历不明的旧 jar。

校验内容：
    1. revision == CHANGELOG 顶部版本 == pyproject 版本（不一致直接失败）；
    2. chaos.release.compareVersion 必须小于 revision，且等于“小于 revision 的最高 git 标签”（不一致直接失败）；
       首发版本 1.0.0 没有基线：此时要求 chaos.api.check.skip 为 true，不核对 compareVersion；之后的版本要求它为 false；
    3. CHANGELOG 里已经写了发布日期、却没有对应 git 标签的版本：默认只告警，--strict-tags 时失败。
       之所以默认不失败：补打历史标签需要维护者确认对应的提交，脚本无法代劳。

用法：
    python3 scripts/check-release-versions.py                 # 校验
    python3 scripts/check-release-versions.py --strict-tags   # 缺标签也视为失败（发布流水线使用）
    python3 scripts/check-release-versions.py --expect 1.0.0  # 额外要求 revision 等于给定版本（标签触发的发布使用）

需要完整的标签信息：CI 中 checkout 要设置 fetch-depth: 0。
"""

import argparse
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MAVEN_CONFIG = ROOT / ".mvn/maven.config"
CHANGELOG = ROOT / "CHANGELOG.md"
PYPROJECT = ROOT / "chaos-python/chaos-tracing/pyproject.toml"
ROOT_POM = ROOT / "pom.xml"

# 首个发布版本，没有可以对比的 API 基线。
FIRST_RELEASE = (1, 0, 0)

VERSION = re.compile(r"^(\d+)\.(\d+)\.(\d+)$")


def parse(version: str) -> tuple[int, int, int] | None:
    """解析正式版本号；快照、里程碑等非正式版本返回 None。"""
    match = VERSION.match(version)
    return (int(match.group(1)), int(match.group(2)), int(match.group(3))) if match else None


def base(version: str) -> str:
    """去掉 -SNAPSHOT 等后缀，得到用于比较的基础版本。"""
    return version.split("-", 1)[0]


def revision() -> str:
    match = re.search(r"-Drevision=(\S+)", MAVEN_CONFIG.read_text(encoding="utf-8"))
    if not match:
        raise SystemExit(f"在 {MAVEN_CONFIG} 中找不到 -Drevision")
    return match.group(1)


def changelog_versions() -> list[str]:
    """CHANGELOG 中带发布日期的版本标题，按出现顺序（最新在前）。"未发布"小节不计入。"""
    return re.findall(r"^## (\d+\.\d+\.\d+)\b", CHANGELOG.read_text(encoding="utf-8"), re.MULTILINE)


def pyproject_version() -> str:
    match = re.search(r'^version\s*=\s*"([^"]+)"', PYPROJECT.read_text(encoding="utf-8"), re.MULTILINE)
    if not match:
        raise SystemExit(f"在 {PYPROJECT} 中找不到 version")
    return match.group(1)


def compare_version() -> str:
    match = re.search(
        r"<chaos\.release\.compareVersion>([^<]+)</chaos\.release\.compareVersion>",
        ROOT_POM.read_text(encoding="utf-8"),
    )
    if not match:
        raise SystemExit(f"在 {ROOT_POM} 中找不到 chaos.release.compareVersion")
    return match.group(1).strip()


def api_check_skipped() -> bool:
    """根 pom.xml 里 chaos.api.check.skip 的默认值。"""
    match = re.search(r"<chaos\.api\.check\.skip>(true|false)</chaos\.api\.check\.skip>", ROOT_POM.read_text(encoding="utf-8"))
    if not match:
        raise SystemExit(f"在 {ROOT_POM} 中找不到 chaos.api.check.skip")
    return match.group(1) == "true"


def release_tags() -> list[str] | None:
    """返回形如 vX.Y.Z 的标签对应的版本号；不是 git 工作区或 git 不可用时返回 None。"""
    try:
        result = subprocess.run(
            ["git", "tag", "--list", "v*"], cwd=ROOT, capture_output=True, text=True, check=True
        )
    except (OSError, subprocess.CalledProcessError):
        return None
    return [tag[1:] for tag in result.stdout.split() if parse(tag[1:])]


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--strict-tags", action="store_true", help="缺少发布标签或读不到标签时失败，而不是告警")
    parser.add_argument("--expect", metavar="VERSION", help="额外要求 revision 等于该版本（可带 v 前缀）")
    args = parser.parse_args()

    errors: list[str] = []
    warnings: list[str] = []

    current = revision()
    current_base = base(current)
    current_key = parse(current_base)
    if current_key is None:
        raise SystemExit(f"revision {current} 不是 MAJOR.MINOR.PATCH[-后缀] 形式")

    if args.expect and args.expect.removeprefix("v") != current:
        errors.append(f"期望发布版本 {args.expect.removeprefix('v')}，但 .mvn/maven.config 的 revision 是 {current}")

    released = changelog_versions()
    if not released:
        errors.append("CHANGELOG.md 中找不到 '## X.Y.Z' 形式的版本标题")
    elif released[0] != current_base:
        errors.append(
            f"CHANGELOG.md 顶部版本是 {released[0]}，.mvn/maven.config 的 revision 是 {current}；"
            "发布新版本时两处要一起改"
        )

    python_version = pyproject_version()
    if python_version != current:
        errors.append(
            f"chaos-tracing 版本 {python_version} 与 revision {current} 不一致；"
            "执行 python3 scripts/check-python-version.py --fix 修正"
        )

    baseline = compare_version()
    baseline_key = parse(baseline)
    first_release = current_key == FIRST_RELEASE
    if first_release != api_check_skipped():
        errors.append(
            "首发版本 1.0.0 没有 API 基线，chaos.api.check.skip 应为 true"
            if first_release
            else f"revision {current} 已有可比基线，请把 pom.xml 中的 chaos.api.check.skip 改为 false"
        )
    if baseline_key is None:
        errors.append(f"chaos.release.compareVersion={baseline} 不是 MAJOR.MINOR.PATCH 形式")
    elif not first_release and baseline_key >= current_key:
        errors.append(f"chaos.release.compareVersion={baseline} 必须小于 revision {current}")

    tags = release_tags()
    if first_release:
        newer = [f"v{tag}" for tag in tags or [] if (parse(tag) or FIRST_RELEASE) > current_key]
        if newer:
            warnings.append(
                f"仓库里存在高于 {current} 的旧标签：" + "、".join(newer) + "。它们不属于当前版本线，请由维护者确认后删除"
            )
    elif tags is None or not tags:
        message = (
            "读不到任何 vX.Y.Z 标签，无法核对 chaos.release.compareVersion 是否指向上一个已发布版本"
            "（CI 中 checkout 需要 fetch-depth: 0）"
        )
        (errors if args.strict_tags else warnings).append(message)
    else:
        earlier = sorted(key for key in (parse(tag) for tag in tags) if key and key < current_key)
        if not earlier:
            warnings.append(f"没有早于 {current} 的发布标签，无法核对 chaos.release.compareVersion")
        elif baseline_key is not None:
            expected = ".".join(str(part) for part in earlier[-1])
            if baseline != expected:
                errors.append(
                    f"chaos.release.compareVersion={baseline}，但早于 {current} 的最高标签是 v{expected}；"
                    f"请把 pom.xml 中的 chaos.release.compareVersion 改为 {expected}"
                )
        untagged = [
            version
            for version in released
            if version not in tags and parse(version) is not None and parse(version) < current_key
            # 只关心基线之后的版本：更早的历史标签缺失不影响 API 对比基线的选择
            and (baseline_key is None or parse(version) > baseline_key)
        ]
        if untagged:
            message = (
                "CHANGELOG.md 记录了以下已发布版本，但仓库里没有对应标签："
                + "、".join(f"v{version}" for version in untagged)
                + f"。API 兼容检查因此只能对比更早的 {baseline}，这些版本引入的 API 不受保护。"
                "请由维护者在对应提交上补打标签，再把 chaos.release.compareVersion 改为其中最高的版本"
            )
            (errors if args.strict_tags else warnings).append(message)

    for warning in warnings:
        # GitHub Actions 会把 ::warning:: 渲染成显眼的批注；本地运行时也只是一行普通输出。
        print(f"::warning::{warning}")
    if errors:
        for error in errors:
            print(f"::error::{error}", file=sys.stderr)
        return 1
    print(
        f"版本一致：revision={current}，CHANGELOG 顶部={released[0]}，chaos-tracing={python_version}，"
        f"API 对比基线={'无（首发版本）' if first_release else baseline}"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
