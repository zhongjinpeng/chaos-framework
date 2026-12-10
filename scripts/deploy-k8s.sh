#!/usr/bin/env bash
# 把示例服务部署到 Kubernetes，失败时自动回滚；CI 的 release 工作流与本地手工发布共用本脚本。
#
# 用法：
#   scripts/deploy-k8s.sh deploy <镜像 tag>     应用 deploy/k8s 清单并把五个 Deployment 切到指定镜像，等待滚动完成；
#                                              任一服务未在超时内就绪时，全部回滚到上一个版本并以非 0 退出
#   scripts/deploy-k8s.sh rollback              五个 Deployment 回滚到上一个版本
#
# 公共 ConfigMap 的内容摘要写入 Pod 模板注解 chaos.io/config-checksum：只改 ConfigMap、不换镜像 tag 时也会滚动；
# deploy 失败回滚时 ConfigMap 一并恢复为部署前的内容。
#
# 前置：kubectl 已指向目标集群；Secret（chaos-platform-secrets）由 ExternalSecrets / Vault 等单独管理，
# 本脚本不会应用 deploy/k8s/secret.yaml，避免把占位密码覆盖到集群。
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
  sed -n '2,17p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'
  exit 1
}

CONFIG_BACKUP=""

restore_config() {
  if [[ -n "${CONFIG_BACKUP}" && -s "${CONFIG_BACKUP}" ]]; then
    echo "==> 恢复部署前的 ConfigMap chaos-common-config"
    # 去掉版本元数据后整体替换，不受本次 apply 产生的新 resourceVersion 影响。
    sed -E '/^[[:space:]]+(resourceVersion|uid|creationTimestamp|generation):/d' "${CONFIG_BACKUP}" \
      | kubectl -n "${K8S_NAMESPACE}" replace -f - || true
  fi
}

rollback_all() {
  restore_config
  for entry in "${SERVICES[@]}"; do
    read -r deployment _ _ _ <<<"${entry}"
    echo "==> 回滚 ${deployment}"
    kubectl -n "${K8S_NAMESPACE}" rollout undo "deployment/${deployment}" || true
  done
  for entry in "${SERVICES[@]}"; do
    read -r deployment _ _ _ <<<"${entry}"
    kubectl -n "${K8S_NAMESPACE}" rollout status "deployment/${deployment}" --timeout="${ROLLOUT_TIMEOUT}" || true
  done
}

deploy() {
  local tag="$1"
  local registry="${IMAGE_REGISTRY:?请设置 IMAGE_REGISTRY，例如 ghcr.io/acme}"
  CONFIG_BACKUP="$(mktemp)"
  trap 'rm -f "${CONFIG_BACKUP}"' EXIT
  kubectl -n "${K8S_NAMESPACE}" get configmap chaos-common-config -o yaml >"${CONFIG_BACKUP}" 2>/dev/null \
    || : >"${CONFIG_BACKUP}"
  local config_checksum
  config_checksum="$(sha256sum "${ROOT_DIR}/deploy/k8s/configmap.yaml" | cut -c1-16)"
  echo "==> 应用基础清单（跳过 secret.yaml）"
  for manifest in namespace configmap networkpolicy ingress; do
    kubectl apply -f "${ROOT_DIR}/deploy/k8s/${manifest}.yaml"
  done
  # ServiceMonitor 需要 Prometheus Operator 的 CRD，集群没有时跳过。
  if kubectl get crd servicemonitors.monitoring.coreos.com >/dev/null 2>&1; then
    kubectl apply -f "${ROOT_DIR}/deploy/k8s/servicemonitor.yaml"
  fi

  # 内存中替换目标镜像并写入配置摘要后一次性 kubectl apply，避免先写入清单里的占位 tag 再 set image 产生双次滚动导致 rollout undo 回滚错版本。
  for entry in "${SERVICES[@]}"; do
    read -r deployment _ image manifest <<<"${entry}"
    echo "==> 应用 ${deployment} -> ${registry}/${image}:${tag}"
    sed -E -e "s|(image:[[:space:]]*)[^[:space:]]*/${image}:[^[:space:]]+|\\1${registry}/${image}:${tag}|g" \
      -e "s|^(        )prometheus.io/scrape: \"true\"$|&\\n\\1chaos.io/config-checksum: \"${config_checksum}\"|" \
      "${ROOT_DIR}/deploy/k8s/${manifest}.yaml" | kubectl apply -f -
    kubectl -n "${K8S_NAMESPACE}" annotate "deployment/${deployment}" \
      kubernetes.io/change-cause="deploy ${tag}" --overwrite
  done

  for entry in "${SERVICES[@]}"; do
    read -r deployment _ _ _ <<<"${entry}"
    echo "==> 等待 ${deployment} 就绪（超时 ${ROLLOUT_TIMEOUT}）"
    if ! kubectl -n "${K8S_NAMESPACE}" rollout status "deployment/${deployment}" --timeout="${ROLLOUT_TIMEOUT}"; then
      echo "!! ${deployment} 未在超时内就绪，回滚全部服务" >&2
      kubectl -n "${K8S_NAMESPACE}" describe "deployment/${deployment}" | tail -30 >&2 || true
      rollback_all
      exit 1
    fi
  done
  echo "部署完成：${tag}"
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
