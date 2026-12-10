#!/usr/bin/env bash
# 端到端验证生成的工程：3 个 Maven archetype 与 11 套 chaos-cli 工程模板，生成后逐个执行 mvn verify，
# 并断言每个可执行应用模块产出的 JAR 均包含 Spring Boot 可执行引导目录 BOOT-INF/，保证“生成即可用、打包即可跑”。
#
# 默认先把全部模块安装到本地仓库（~/.m2/repository，跳过测试）：生成的独立工程只能从本地仓库解析 chaos 坐标。
#
# 环境变量：
#   SKIP_INSTALL=true           本地仓库已是当前代码时跳过安装
#   OFFLINE=true                生成与验证时使用 -o
#   USE_CENTRAL_SETTINGS=true   当 .mvn/settings-central.xml 存在时透传 -gs/-s（CI 环境默认开启）
#   MAVEN_CLI_OPTS              透传附加 Maven 命令行参数
#   ONLY=archetypes|cli         只验证一类
#   ARCHETYPES                  要验证的 archetype（空格分隔），默认 web-service gateway auth-server
#   CLI_TEMPLATES               要验证的 CLI 模板（空格分隔），默认全部 11 套
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "${ROOT_DIR}"

REVISION="$(sed -n 's/^-Drevision=\(.*\)$/\1/p' .mvn/maven.config)"
if [[ -z "${REVISION}" ]]; then
  echo "无法从 .mvn/maven.config 读取 revision" >&2
  exit 2
fi

ARCHETYPES="${ARCHETYPES:-web-service gateway auth-server}"
CLI_TEMPLATES="${CLI_TEMPLATES:-monolith microservice gateway auth-server api-service reactive-service job-worker mq-consumer ddd layered multi-tenant}"

MAVEN_FLAGS=()
if [[ "${OFFLINE:-false}" == "true" ]]; then
  MAVEN_FLAGS+=(-o)
fi

CENTRAL_SETTINGS="${ROOT_DIR}/.mvn/settings-central.xml"
USE_CENTRAL="${USE_CENTRAL_SETTINGS:-${CI:-false}}"
if [[ "${USE_CENTRAL}" == "true" && -f "${CENTRAL_SETTINGS}" ]]; then
  MAVEN_FLAGS+=(-gs "${CENTRAL_SETTINGS}" -s "${CENTRAL_SETTINGS}")
fi

if [[ -n "${MAVEN_CLI_OPTS:-}" ]]; then
  read -r -a EXTRA_MAVEN_OPTS <<< "${MAVEN_CLI_OPTS}"
  MAVEN_FLAGS+=("${EXTRA_MAVEN_OPTS[@]}")
fi

JAR_BIN="jar"
if [[ -n "${JAVA_HOME:-}" && -x "${JAVA_HOME}/bin/jar" ]]; then
  JAR_BIN="${JAVA_HOME}/bin/jar"
fi

if [[ "${SKIP_INSTALL:-false}" != "true" ]]; then
  echo "安装 chaos ${REVISION} 到本地仓库（~/.m2/repository），跳过测试"
  # clean：增量构建会把已删除/搬走的 archetype-resources 旧文件残留在 target/classes 并打进 archetype jar
  ./mvnw -B -q ${MAVEN_FLAGS[@]+"${MAVEN_FLAGS[@]}"} clean install -DskipTests
fi

failed=()

# 检查可执行模块构建产物是否包含 Spring Boot BOOT-INF/ 目录（排除聚合 pom 与 *-api/*-domain 纯契约模块）。
verify_boot_fat_jars() {
  local project_dir="$1" label="$2"
  local executable_modules=0
  while IFS= read -r pom_file; do
    local module_dir module_name
    module_dir="$(dirname "${pom_file}")"
    module_name="$(basename "${module_dir}")"
    if grep -q '<packaging>pom</packaging>' "${pom_file}"; then
      continue
    fi
    if [[ "${module_name}" == *-api || "${module_name}" == *-domain ]]; then
      continue
    fi
    executable_modules=$((executable_modules + 1))
    local app_jar
    app_jar="$(find "${module_dir}/target" -maxdepth 1 -type f -name '*.jar' \
      ! -name '*.original' ! -name '*-sources.jar' ! -name '*-javadoc.jar' ! -name '*-tests.jar' \
      | head -n 1)"
    if [[ -z "${app_jar}" ]]; then
      echo "    ${label} (${module_name}) 未产出应用 JAR" >&2
      return 1
    fi
    if ! "${JAR_BIN}" tf "${app_jar}" | grep -q '^BOOT-INF/'; then
      echo "    ${label} (${module_name}) 产出的 ${app_jar} 缺少 BOOT-INF/（未执行 spring-boot repackage）" >&2
      return 1
    fi
  done < <(find "${project_dir}" -name pom.xml | sort)

  if (( executable_modules == 0 )); then
    echo "    ${label} 未找到任何可执行应用模块" >&2
    return 1
  fi
  return 0
}

# 在生成的工程中执行 mvn verify；工程内放置空 .mvn，避免向上找到本仓库的 .mvn/maven.config。
verify_project() {
  local project_dir="$1" label="$2"
  mkdir -p "${project_dir}/.mvn"
  echo "==> 验证 ${label}（mvn verify + BOOT-INF 检查）"
  if ! (cd "${project_dir}" && "${ROOT_DIR}/mvnw" -B ${MAVEN_FLAGS[@]+"${MAVEN_FLAGS[@]}"} verify \
      > "${project_dir}.log" 2>&1); then
    echo "    失败，日志：${project_dir}.log" >&2
    failed+=("${label}")
    return
  fi
  if ! verify_boot_fat_jars "${project_dir}" "${label}"; then
    failed+=("${label}")
  fi
}

if [[ -z "${ONLY:-}" || "${ONLY}" == "archetypes" ]]; then
  archetype_dir="${ROOT_DIR}/target/archetype-it"
  rm -rf "${archetype_dir}" && mkdir -p "${archetype_dir}"
  for archetype in ${ARCHETYPES}; do
    artifact_id="demo-${archetype}"
    echo "==> 生成 chaos-archetype-${archetype}"
    (
      cd "${archetype_dir}"
      "${ROOT_DIR}/mvnw" -B -q ${MAVEN_FLAGS[@]+"${MAVEN_FLAGS[@]}"} \
        org.apache.maven.plugins:maven-archetype-plugin:3.4.1:generate \
        -DinteractiveMode=false \
        -DarchetypeCatalog=local \
        -DarchetypeGroupId=com.chaos \
        -DarchetypeArtifactId="chaos-archetype-${archetype}" \
        -DarchetypeVersion="${REVISION}" \
        -DgroupId=com.acme.demo \
        -DartifactId="${artifact_id}" \
        -Dversion=0.1.0-SNAPSHOT \
        -Dpackage="com.acme.demo.$(echo "${archetype}" | tr -d '-')"
    )
    if ! grep -q "<version>${REVISION}</version>" "${archetype_dir}/${artifact_id}/pom.xml"; then
      echo "生成工程的 chaos-boot-parent 版本不是 ${REVISION}：${artifact_id}" >&2
      failed+=("archetype:${archetype}")
      continue
    fi
    verify_project "${archetype_dir}/${artifact_id}" "archetype:${archetype}"
  done
fi

if [[ -z "${ONLY:-}" || "${ONLY}" == "cli" ]]; then
  cli_dir="${ROOT_DIR}/target/cli-template-it"
  rm -rf "${cli_dir}" && mkdir -p "${cli_dir}"
  for template in ${CLI_TEMPLATES}; do
    echo "==> 生成 CLI 模板 ${template}"
    "${ROOT_DIR}/scripts/chaos" create project "demo-${template}" \
      --template "${template}" --group-id com.acme.demo --output "${cli_dir}" > /dev/null
    verify_project "${cli_dir}/demo-${template}" "cli:${template}"
  done
fi

if (( ${#failed[@]} > 0 )); then
  echo "生成工程验证失败：${failed[*]}" >&2
  exit 1
fi
echo "生成工程验证通过"
