#!/usr/bin/env bash
#
# 把 API 兼容检查的基线版本装进本地 Maven 仓库。
#
# japicmp 需要 com.chaos:<模块>:<基线版本> 的 jar。基线没有发布到任何可访问的仓库时，
# ignoreMissingOldVersion=true 会让所有模块安静地跳过检查——构建是绿的，但什么都没比。
# 本脚本先看本地仓库里是否已有基线；没有就从 git 标签 v<基线版本> 检出一份干净的工作区，
# 不跑测试地 install 到本地仓库，之后的 -Pchaos-release verify 就能真正对比。
#
# 用法：
#   scripts/install-api-baseline.sh <基线版本>     例如 scripts/install-api-baseline.sh 4.2.0
#
# 环境变量：
#   CHAOS_MAVEN_SETTINGS  传给 Maven 的 settings 参数（CI 中为 "-gs .mvn/settings-central.xml -s .mvn/settings-central.xml"）
#   MAVEN_REPO_LOCAL      本地仓库路径，默认 ~/.m2/repository
#
# 前置：仓库里要有标签 v<基线版本>（CI 中 checkout 设置 fetch-depth: 0）。
set -euo pipefail

cd "$(dirname "$0")/.."

readonly BASELINE="${1:-}"
if [[ ! "${BASELINE}" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
    echo "用法: $0 <基线版本>   例如: $0 4.2.0" >&2
    exit 2
fi

readonly REPO_LOCAL="${MAVEN_REPO_LOCAL:-${HOME}/.m2/repository}"
# chaos-core 从 1.0.0 起就存在，用它判断基线是否已经装好。
readonly PROBE="${REPO_LOCAL}/com/chaos/chaos-core/${BASELINE}/chaos-core-${BASELINE}.jar"

if [[ -f "${PROBE}" ]]; then
    echo "基线 ${BASELINE} 已在本地仓库中：${PROBE}"
    exit 0
fi

if ! git rev-parse -q --verify "refs/tags/v${BASELINE}" >/dev/null; then
    echo "::error::本地仓库里没有基线 ${BASELINE}，仓库里也没有标签 v${BASELINE}，无法构建基线。" >&2
    echo "请确认 checkout 时拉取了标签（fetch-depth: 0），或把基线发布到 settings 中配置的 Maven 仓库。" >&2
    exit 1
fi

worktree="$(mktemp -d "${TMPDIR:-/tmp}/chaos-api-baseline.XXXXXX")"
cleanup() {
    git worktree remove --force "${worktree}" >/dev/null 2>&1 || rm -rf "${worktree}"
}
trap cleanup EXIT

echo "从标签 v${BASELINE} 构建 API 对比基线……"
git worktree add --detach "${worktree}" "v${BASELINE}" >/dev/null

# settings 路径在命令行里是相对当前仓库的，换成绝对路径后才能在基线工作区里使用。
settings_args=()
if [[ -n "${CHAOS_MAVEN_SETTINGS:-}" ]]; then
    read -r -a raw_args <<<"${CHAOS_MAVEN_SETTINGS}"
    for arg in "${raw_args[@]}"; do
        if [[ -f "${arg}" ]]; then
            settings_args+=("$(cd "$(dirname "${arg}")" && pwd)/$(basename "${arg}")")
        else
            settings_args+=("${arg}")
        fi
    done
fi

# 显式指定 revision：基线工作区的 .mvn/maven.config 理应就是该版本，这里再钉一次，避免标签打在了版本号没改的提交上。
(
    cd "${worktree}"
    ./mvnw -B "${settings_args[@]}" -Drevision="${BASELINE}" -DskipTests -Dmaven.javadoc.skip=true install
)

if [[ ! -f "${PROBE}" ]]; then
    echo "::error::基线构建结束，但本地仓库里仍然没有 ${PROBE}" >&2
    exit 1
fi
echo "基线 ${BASELINE} 已安装到本地仓库"
