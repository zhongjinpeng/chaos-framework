#!/usr/bin/env bash
# 把示例服务部署到 Kubernetes，失败时自动回滚；CI 的 release 工作流与本地手工发布共用本脚本。
#
# 用法：
#   scripts/deploy-k8s.sh deploy <镜像 tag>     应用 deploy/k8s 清单并把五个 Deployment 切到指定镜像，等待滚动完成；
#                                              任一步骤失败（含 kubectl apply 失败）或任一服务未在超时内就绪时，
#                                              全部恢复到本次部署前的版本并以非 0 退出
#   scripts/deploy-k8s.sh rollback              回到最近一次 deploy 之前的版本（Deployment 与 ConfigMap），执行后清除回滚点，
#                                              重复执行不会再"回滚回滚"
#
# 公共 ConfigMap 的内容摘要写入 Pod 模板注解 chaos.io/config-checksum：只改 ConfigMap、不换镜像 tag 时也会滚动。
# deploy 开始前把各 Deployment 的当前 revision 和 ConfigMap 内容记录到集群内的 ConfigMap chaos-deploy-rollback（回滚点）；
# 回滚只对 revision 发生变化的 Deployment 执行 rollout undo --to-revision=<部署前 revision>，并恢复 ConfigMap。
# 回滚未全部成功时回滚点会被标记为"待完成"（标签 chaos.io/rollback-pending=true），此后 deploy 拒绝执行，
# 必须先成功执行一次 rollback，避免新的部署用半回滚状态覆盖回滚点。
# namespace.yaml（命名空间与 ResourceQuota）在写入回滚点之前应用，不在回滚范围内。
#
# 前置：kubectl 已指向目标集群；每个服务各有一个 Secret（chaos-<清单文件基名>-secrets，如 chaos-gateway-secrets），
# 由 ExternalSecrets / Vault 等单独管理。本脚本不会应用 deploy/k8s/secret.yaml，避免把占位密码覆盖到集群；
# 部署前会检查这些 Secret 是否存在，缺少时直接退出，而不是让 Pod 卡在 CreateContainerConfigError。
# 可调参数（环境变量）：
#   IMAGE_REGISTRY      镜像仓库前缀，默认 ghcr.io/<仓库 owner>，例如 ghcr.io/acme
#   K8S_NAMESPACE       命名空间，默认 chaos-system
#   ROLLOUT_TIMEOUT     每个 Deployment 的就绪超时，默认 300s
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
K8S_NAMESPACE="${K8S_NAMESPACE:-chaos-system}"
ROLLOUT_TIMEOUT="${ROLLOUT_TIMEOUT:-300s}"
# Deployment 名 / 容器名 / 镜像名 / 清单文件基名
SERVICES=(
  "example-auth-server auth-server chaos-example-auth-server auth-server"
  "example-order-service order-service chaos-example-order-service order-service"
  "example-mall-service mall-service chaos-example-mall-service mall-service"
  "example-crm-service crm-service chaos-example-crm-service crm-service"
  "example-gateway gateway chaos-example-gateway gateway"
)

usage() {
  # 打印文件头部注释（第 2 行起到第一行非注释为止）。
  awk 'NR > 1 && /^#/ { sub(/^# ?/, ""); print; next } NR > 1 { exit }' "${BASH_SOURCE[0]}"
  exit 1
}

ROLLBACK_STATE="chaos-deploy-rollback"
ROLLBACK_PENDING_LABEL="chaos.io/rollback-pending"
# deploy 使用的临时目录；EXIT trap 在函数返回后才执行，不能引用函数内的 local 变量（set -u 下会报未绑定并把退出码改成 1）。
DEPLOY_WORKDIR=""

kube() {
  kubectl -n "${K8S_NAMESPACE}" "$@"
}

# Deployment 不存在时输出空串并返回 0；连接失败等其他错误返回非 0，不能被当成"部署前不存在"。
current_revision() {
  kube get "deployment/$1" --ignore-not-found \
    -o jsonpath='{.metadata.annotations.deployment\.kubernetes\.io/revision}'
}

# 跨平台 sha256：Linux 用 sha256sum，macOS 用 shasum -a 256。
sha256_of() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | cut -c1-16
  else
    shasum -a 256 "$1" | cut -c1-16
  fi
}

# 回滚点存在且被标记为"上次回滚未完成"时返回 0。
rollback_pending() {
  local pending
  pending="$(kube get configmap "${ROLLBACK_STATE}" --ignore-not-found \
    -o jsonpath="{.metadata.labels.chaos\.io/rollback-pending}")"
  [[ "${pending}" == "true" ]]
}

# 记录回滚点：各 Deployment 的当前 revision（不存在记为空）与 ConfigMap chaos-common-config 的当前内容。
save_rollback_point() {
  local workdir="$1"
  : >"${workdir}/revisions"
  local revision
  for entry in "${SERVICES[@]}"; do
    read -r deployment _ _ _ <<<"${entry}"
    revision="$(current_revision "${deployment}")" || return 1
    echo "${deployment}=${revision}" >>"${workdir}/revisions"
  done
  kube get configmap chaos-common-config -o yaml >"${workdir}/config.yaml" 2>/dev/null || : >"${workdir}/config.yaml"
  kube create configmap "${ROLLBACK_STATE}" \
    --from-file=revisions="${workdir}/revisions" \
    --from-file=chaos-common-config.yaml="${workdir}/config.yaml" \
    --dry-run=client -o yaml | kube apply -f -
}

# 按回滚点恢复；回滚点不存在时拒绝执行，避免对没有本脚本部署记录的集群做盲目的 rollout undo。
rollback_all() {
  local workdir
  workdir="$(mktemp -d)"
  if ! kube get configmap "${ROLLBACK_STATE}" -o jsonpath='{.data.revisions}' >"${workdir}/revisions" 2>/dev/null; then
    rm -rf "${workdir}"
    echo "!! 未找到回滚点 ConfigMap ${ROLLBACK_STATE}（尚未用本脚本部署过，或已回滚过），不执行回滚。" >&2
    echo "   如确需回退，请用 kubectl rollout history / rollout undo --to-revision 手工指定版本。" >&2
    return 1
  fi
  kube get configmap "${ROLLBACK_STATE}" -o go-template='{{index .data "chaos-common-config.yaml"}}' \
    >"${workdir}/config.yaml" 2>/dev/null || : >"${workdir}/config.yaml"

  local failed=0
  if [[ -s "${workdir}/config.yaml" ]]; then
    echo "==> 恢复部署前的 ConfigMap chaos-common-config"
    # 去掉版本元数据后整体替换，不受本次 apply 产生的新 resourceVersion 影响。
    sed -E '/^[[:space:]]+(resourceVersion|uid|creationTimestamp|generation):/d' "${workdir}/config.yaml" \
      | kube replace -f - || failed=1
  fi
  local undone=()
  while IFS='=' read -r deployment previous; do
    [[ -n "${deployment}" ]] || continue
    local current
    current="$(current_revision "${deployment}")" || current="unknown"
    if [[ -z "${previous}" ]]; then
      echo "==> ${deployment} 在部署前不存在，保留现状（如需移除请手工 kubectl delete）"
    elif [[ "${current}" == "${previous}" ]]; then
      echo "==> ${deployment} 未变化（revision ${current}），跳过"
    else
      echo "==> 回滚 ${deployment}: revision ${current} -> ${previous}"
      if kube rollout undo "deployment/${deployment}" --to-revision="${previous}"; then
        undone+=("${deployment}")
      else
        failed=1
      fi
    fi
  done <"${workdir}/revisions"
  for deployment in ${undone[@]+"${undone[@]}"}; do
    kube rollout status "deployment/${deployment}" --timeout="${ROLLOUT_TIMEOUT}" || failed=1
  done
  rm -rf "${workdir}"
  if [[ "${failed}" -ne 0 ]]; then
    echo "!! 回滚未全部成功，保留回滚点 ${ROLLBACK_STATE} 并标记为待完成；修复后重新执行 rollback，完成前 deploy 会拒绝执行" >&2
    kube label configmap "${ROLLBACK_STATE}" "${ROLLBACK_PENDING_LABEL}=true" --overwrite >/dev/null || true
    return 1
  fi
  # 回滚完成后清除回滚点：再次执行 rollback 不会把服务又切回失败的版本。
  kube delete configmap "${ROLLBACK_STATE}" --ignore-not-found
}

# 每个服务只挂载自己的 Secret（chaos-<清单文件基名>-secrets）；缺少时 Pod 无法创建容器，提前给出明确提示。
require_service_secrets() {
  local entry manifest name missing=()
  for entry in "${SERVICES[@]}"; do
    read -r _ _ _ manifest <<<"${entry}"
    name="chaos-${manifest}-secrets"
    if [[ -z "$(kube get secret "${name}" --ignore-not-found -o name)" ]]; then
      missing+=("${name}")
    fi
  done
  if [[ ${#missing[@]} -gt 0 ]]; then
    echo "!! 命名空间 ${K8S_NAMESPACE} 中缺少 Secret：${missing[*]}" >&2
    echo "   键名见 deploy/k8s/secret.yaml；请通过 ExternalSecrets / Vault 等注入真实值后再部署。" >&2
    exit 1
  fi
}

# 应用清单。函数在 if 条件里调用时 set -e 不生效，因此每一步显式检查返回值。
apply_release() {
  local tag="$1" registry="$2" config_checksum="$3"
  echo "==> 应用基础清单（跳过 secret.yaml）"
  for manifest in configmap networkpolicy ingress; do
    kubectl apply -f "${ROOT_DIR}/deploy/k8s/${manifest}.yaml" || return 1
  done
  # ServiceMonitor 需要 Prometheus Operator 的 CRD，集群没有时跳过。
  if kubectl get crd servicemonitors.monitoring.coreos.com >/dev/null 2>&1; then
    kubectl apply -f "${ROOT_DIR}/deploy/k8s/servicemonitor.yaml" || return 1
  fi

  # 内存中替换目标镜像并写入配置摘要后一次性 kubectl apply，避免先写入清单里的占位 tag 再 set image 产生双次滚动。
  for entry in "${SERVICES[@]}"; do
    read -r deployment _ image manifest <<<"${entry}"
    echo "==> 应用 ${deployment} -> ${registry}/${image}:${tag}"
    # 注解行用 awk 插入：BSD sed（macOS）的替换串不支持 \n。
    sed -E -e "s|(image:[[:space:]]*)[^[:space:]]*/${image}:[^[:space:]]+|\\1${registry}/${image}:${tag}|g" \
      "${ROOT_DIR}/deploy/k8s/${manifest}.yaml" \
      | awk -v checksum="${config_checksum}" '{ print } /^        prometheus\.io\/scrape: "true"$/ { print "        chaos.io/config-checksum: \"" checksum "\"" }' \
      | kubectl apply -f - || return 1
    kube annotate "deployment/${deployment}" kubernetes.io/change-cause="deploy ${tag}" --overwrite || return 1
  done

  for entry in "${SERVICES[@]}"; do
    read -r deployment _ _ _ <<<"${entry}"
    echo "==> 等待 ${deployment} 就绪（超时 ${ROLLOUT_TIMEOUT}）"
    if ! kube rollout status "deployment/${deployment}" --timeout="${ROLLOUT_TIMEOUT}"; then
      echo "!! ${deployment} 未在超时内就绪" >&2
      kube describe "deployment/${deployment}" | tail -30 >&2 || true
      return 1
    fi
  done
}

deploy() {
  local tag="$1"
  local registry="${IMAGE_REGISTRY:?请设置 IMAGE_REGISTRY，例如 ghcr.io/acme}"
  DEPLOY_WORKDIR="$(mktemp -d)"
  trap 'rm -rf "${DEPLOY_WORKDIR:-}"' EXIT
  local config_checksum
  config_checksum="$(sha256_of "${ROOT_DIR}/deploy/k8s/configmap.yaml")"
  kubectl apply -f "${ROOT_DIR}/deploy/k8s/namespace.yaml"
  if rollback_pending; then
    echo "!! 回滚点 ${ROLLBACK_STATE} 标记为上次回滚未完成，先执行 scripts/deploy-k8s.sh rollback 再部署" >&2
    exit 1
  fi
  require_service_secrets
  # 回滚点在 Deployment 与 ConfigMap 变更之前写入（namespace.yaml 已应用，不在回滚范围内）；写入失败直接退出。
  save_rollback_point "${DEPLOY_WORKDIR}"

  if ! apply_release "${tag}" "${registry}" "${config_checksum}"; then
    echo "!! 部署 ${tag} 失败，恢复到部署前的版本" >&2
    rollback_all || true
    exit 1
  fi
  echo "部署完成：${tag}（回滚点保留在 ConfigMap ${ROLLBACK_STATE}，可用 rollback 命令回到部署前版本）"
}

case "${1:-}" in
  deploy)
    [[ -n "${2:-}" ]] || usage
    deploy "$2"
    ;;
  rollback)
    rollback_all
    ;;
  *)
    usage
    ;;
esac
