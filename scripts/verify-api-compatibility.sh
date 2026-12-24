#!/usr/bin/env bash
#
# 校验 API 兼容检查确实执行过，而不是被静默跳过。
#
# japicmp 被跳过时不输出任何内容：skip=true、基线制品不在仓库里（ignoreMissingOldVersion=true）
# 都会让它安静地什么都不做，发布日志和真跑过一遍长得一模一样。发布到 Maven Central 不可撤销，
# 所以发布前要能确认"检查真的跑了"，而不是"构建没报错"。
#
# 用法：先跑一次发布验证，再跑本脚本
#   ./mvnw -B -Pchaos-release -Dchaos.api.check.skip=false \
#          -Dchaos.release.compareVersion=<上一个已发布版本> -Dgpg.skip=true verify
#   scripts/verify-api-compatibility.sh <上一个已发布版本>
#
# 基线制品从哪里来：japicmp 通过 Maven 解析 com.chaos:<模块>:<基线版本>，先查本地仓库，再查 settings 里配置的远程仓库。
# 基线没有发布到任何可访问的仓库时（当前 4.2.0 就不在 Maven Central 上），先执行
#   scripts/install-api-baseline.sh <基线版本>
# 它会从 git 标签 v<基线版本> 构建并安装到本地仓库。
#
# 判定"被静默跳过"：仓库里存在标签 v<基线版本> 时，脚本读取该标签下的模块列表；
# 基线里本就存在、这次却没有产出报告的模块视为检查被跳过，直接失败。
# 没有该标签（浅克隆、未打标签）时无法判定，只能列出缺报告的模块并告警；加 --strict 时同样失败。
set -euo pipefail

cd "$(dirname "$0")/.."

readonly REPORT_NAME="api-compatibility-check.xml"

strict=false
baseline=""
for arg in "$@"; do
    case "${arg}" in
        --strict) strict=true ;;
        -*) echo "未知参数: ${arg}" >&2; exit 2 ;;
        *) baseline="${arg}" ;;
    esac
done
readonly BASELINE="${baseline}"

if [[ -z "${BASELINE}" ]]; then
    echo "用法: $0 [--strict] <基线版本>   例如: $0 1.0.0" >&2
    exit 2
fi

revision="$(sed -n 's/^-Drevision=//p' .mvn/maven.config | tr -d '[:space:]')"
if [[ -z "${revision}" ]]; then
    echo "无法从 .mvn/maven.config 读取 revision" >&2
    exit 2
fi
if [[ "${revision}" == "${BASELINE}" ]]; then
    echo "基线版本与当前 revision 都是 ${revision}，japicmp 会拿自己和自己比，结果没有意义" >&2
    exit 1
fi

checked=0
missing=()

# 只看真正参与发布的 jar 模块：产出了主 jar，且模块没有把 chaos.api.check.skip 设为 true
# （chaos-examples / chaos-docs / chaos-architecture-tests 不发布，自行跳过）。
while IFS= read -r jar; do
    module_target="$(dirname "${jar}")"
    module_dir="$(dirname "${module_target}")"
    if grep -q '<chaos.api.check.skip>true</chaos.api.check.skip>' "${module_dir}/pom.xml" 2>/dev/null; then
        continue
    fi
    # archetype 也产出 jar，但里面只有模板资源，没有 Java API。
    if grep -q '<packaging>maven-archetype</packaging>' "${module_dir}/pom.xml" 2>/dev/null; then
        continue
    fi
    # 父目录声明跳过的（如 chaos-examples 下的子模块）一并排除。
    parent_pom="$(dirname "${module_dir}")/pom.xml"
    if grep -q '<chaos.api.check.skip>true</chaos.api.check.skip>' "${parent_pom}" 2>/dev/null; then
        continue
    fi
    if [[ -f "${module_target}/japicmp/${REPORT_NAME}" ]]; then
        checked=$((checked + 1))
    else
        missing+=("$(basename "${module_dir}")")
    fi
done < <(find . -type f -name "*-${revision}.jar" -path "*/target/*" -not -path "*/target/classes/*" | sort)

echo "API 兼容检查：${checked} 个模块对比了基线 ${BASELINE}"

if [[ ${checked} -eq 0 ]]; then
    cat >&2 <<EOF
没有任何模块产出兼容性报告，API 兼容检查整体空转了。

常见原因：
  - chaos.api.check.skip 仍为 true；
  - 没有加 -Pchaos-release（japicmp 只绑定在这个 profile 的 verify 阶段）；
  - 基线 ${BASELINE} 的制品在仓库中完全不存在，被 ignoreMissingOldVersion 全部跳过；
  - 只跑到 package 就结束了，没有执行到 verify。
EOF
    exit 1
fi

if [[ ${#missing[@]} -eq 0 ]]; then
    exit 0
fi

# 用基线标签下的模块列表区分"新模块（基线里没有，跳过是对的）"和"基线里有却没比（检查被静默跳过）"。
baseline_modules=""
if git rev-parse -q --verify "refs/tags/v${BASELINE}" >/dev/null 2>&1; then
    baseline_modules="$(git ls-tree -r --name-only "v${BASELINE}" | grep -E '(^|/)pom\.xml$' || true)"
fi

skipped=()
new_modules=()
for module in "${missing[@]}"; do
    if [[ -z "${baseline_modules}" ]]; then
        skipped+=("${module}")
    elif grep -Eq "(^|/)${module}/pom\.xml$" <<<"${baseline_modules}"; then
        skipped+=("${module}")
    else
        new_modules+=("${module}")
    fi
done

if [[ ${#new_modules[@]} -gt 0 ]]; then
    echo ""
    echo "以下 ${#new_modules[@]} 个模块在基线 ${BASELINE} 中不存在（新模块），没有可比基线："
    printf '  %s\n' "${new_modules[@]}"
fi

if [[ ${#skipped[@]} -eq 0 ]]; then
    exit 0
fi

echo "" >&2
if [[ -n "${baseline_modules}" ]]; then
    echo "::error::以下 ${#skipped[@]} 个模块在基线 v${BASELINE} 中存在，却没有产出兼容性报告：基线制品没有解析到，检查被静默跳过了。" >&2
    printf '  %s\n' "${skipped[@]}" >&2
    echo "先执行 scripts/install-api-baseline.sh ${BASELINE}，或确认远程仓库里有 com.chaos:<模块>:${BASELINE}。" >&2
    exit 1
fi

echo "::warning::以下 ${#skipped[@]} 个模块没有产出报告，且仓库里没有标签 v${BASELINE}，无法判断它们是新模块还是基线没解析到：" >&2
printf '  %s\n' "${skipped[@]}" >&2
echo "CI 中 checkout 需要 fetch-depth: 0 才有标签；确认后再发布。" >&2
if [[ "${strict}" == "true" ]]; then
    exit 1
fi
