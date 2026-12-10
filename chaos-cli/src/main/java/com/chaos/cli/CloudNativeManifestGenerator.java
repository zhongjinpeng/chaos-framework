package com.chaos.cli;

/**
 * 容器化 Dockerfile 与云原生 Kubernetes 部署清单生成器（供 {@code chaos generate docker|k8s} 调用）。
 *
 * @author Michael
 * @since 1.0.0
 */
public final class CloudNativeManifestGenerator {

    /**
     * 生产环境统一内部 Actuator 管理与指标端口（不经外部 Ingress 暴露）。
     */
    public static final int DEFAULT_MANAGEMENT_PORT = 9090;

    private CloudNativeManifestGenerator() {
    }

    /**
     * 生成 Web 服务标准二阶段 {@code jarmode=tools extract --layers} 分层构建、固定 UID/GID {@code 10001} 非 root 用户运行、
     * JDK 21 分代 ZGC 调优及内部管理端口（默认 {@code 9090}，回退兼容开发态应用端口）{@code /actuator/health/readiness} 探针的 {@code Dockerfile}。
     *
     * @param appName 应用服务名称
     * @param port 业务监听端口
     * @return Dockerfile 文本
     */
    public static String renderDockerfile(String appName, int port) {
        return renderDockerfile(appName, port, DEFAULT_MANAGEMENT_PORT);
    }

    /**
     * 生成指定业务端口与内部管理端口的 Web 服务 {@code Dockerfile}。
     *
     * @param appName 应用服务名称
     * @param port 业务监听端口
     * @param managementPort Actuator 内部管理端口
     * @return Dockerfile 文本
     */
    public static String renderDockerfile(String appName, int port, int managementPort) {
        CliInputValidator.requireDnsLabel(appName, "应用名称");
        String exposePorts = port == managementPort ? String.valueOf(port) : port + " " + managementPort;
        String healthcheckCmd = port == managementPort
                ? "wget -qO- http://127.0.0.1:%d/actuator/health/readiness || exit 1".formatted(managementPort)
                : "wget -qO- http://127.0.0.1:${MANAGEMENT_PORT:-%d}/actuator/health/readiness || wget -qO- http://127.0.0.1:%d/actuator/health/readiness || exit 1"
                        .formatted(managementPort, port);
        return """
                # syntax=docker/dockerfile:1
                # %s 多阶段分层构建生产镜像（非特权用户 + 分代 ZGC + 独立管理端口就绪探针）

                FROM eclipse-temurin:21-jre-alpine AS builder
                WORKDIR /workspace
                ARG JAR_FILE=target/*.jar
                COPY ${JAR_FILE} application.jar
                RUN java -Djarmode=tools -jar application.jar extract --layers --destination extracted

                FROM eclipse-temurin:21-jre-alpine
                WORKDIR /app

                RUN addgroup -S -g 10001 chaos && adduser -S -u 10001 -G chaos chaos
                USER chaos:chaos

                COPY --from=builder /workspace/extracted/dependencies/ ./
                COPY --from=builder /workspace/extracted/spring-boot-loader/ ./
                COPY --from=builder /workspace/extracted/snapshot-dependencies/ ./
                COPY --from=builder /workspace/extracted/application/ ./

                ENV TZ=UTC \\
                    MANAGEMENT_PORT=%d \\
                    JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -XX:+UseZGC -XX:+ZGenerational -XX:+ExitOnOutOfMemoryError"
                EXPOSE %s

                HEALTHCHECK --interval=15s --timeout=3s --start-period=20s --retries=3 \\
                  CMD %s

                ENTRYPOINT ["sh", "-c", "exec java ${JAVA_OPTS} -Djava.security.egd=file:/dev/./urandom -jar application.jar"]
                """.formatted(appName, managementPort, exposePorts, healthcheckCmd);
    }

    /**
     * 生成非 Web 后台服务（如 {@code job-worker}、{@code mq-consumer}）的容器镜像构建文件，
     * 不暴露业务 HTTP 端口，采用 JVM 进程存活探针。
     *
     * @param appName 后台服务名称
     * @return 非 Web 服务 Dockerfile 文本
     */
    public static String renderWorkerDockerfile(String appName) {
        CliInputValidator.requireDnsLabel(appName, "应用名称");
        return """
                # syntax=docker/dockerfile:1
                # %s 非 Web 后台任务/消费服务多阶段分层构建生产镜像（非特权用户 + 分代 ZGC + 进程存活探针）

                FROM eclipse-temurin:21-jre-alpine AS builder
                WORKDIR /workspace
                ARG JAR_FILE=target/*.jar
                COPY ${JAR_FILE} application.jar
                RUN java -Djarmode=tools -jar application.jar extract --layers --destination extracted

                FROM eclipse-temurin:21-jre-alpine
                WORKDIR /app

                RUN addgroup -S -g 10001 chaos && adduser -S -u 10001 -G chaos chaos
                USER chaos:chaos

                COPY --from=builder /workspace/extracted/dependencies/ ./
                COPY --from=builder /workspace/extracted/spring-boot-loader/ ./
                COPY --from=builder /workspace/extracted/snapshot-dependencies/ ./
                COPY --from=builder /workspace/extracted/application/ ./

                ENV TZ=UTC \\
                    JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -XX:+UseZGC -XX:+ZGenerational -XX:+ExitOnOutOfMemoryError"

                HEALTHCHECK --interval=30s --timeout=3s --start-period=20s --retries=3 \\
                  CMD pgrep -f "application.jar" >/dev/null || exit 1

                ENTRYPOINT ["sh", "-c", "exec java ${JAVA_OPTS} -Djava.security.egd=file:/dev/./urandom -jar application.jar"]
                """.formatted(appName);
    }

    /**
     * 生成符合 Kubernetes {@code restricted} PodSecurity 标准的完整 K8s 清单（业务端口 + 独立内部 {@code management: 9090} 端口）。
     *
     * @param appName 应用服务名称
     * @param namespace K8s 命名空间
     * @param image 容器镜像地址
     * @param port 业务服务端口
     * @return Kubernetes 多文档 YAML 清单
     */
    public static String renderKubernetesManifest(String appName, String namespace, String image, int port) {
        return renderKubernetesManifest(appName, namespace, image, port, DEFAULT_MANAGEMENT_PORT);
    }

    /**
     * 生成包含 Deployment（{@code restricted} 安全上下文、只读根文件系统、{@code /tmp} 与 {@code /app/logs} 临时卷、
     * 独立 {@code management} 端口三级探针 + preStop 优雅下线）、Service、HPA 与 PDB 的完整 K8s 清单。
     *
     * @param appName 应用服务名称
     * @param namespace K8s 命名空间
     * @param image 容器镜像地址
     * @param port 业务服务端口
     * @param managementPort 内部 Actuator 管理与 Prometheus 抓取端口
     * @return Kubernetes 多文档 YAML 清单
     */
    public static String renderKubernetesManifest(
            String appName, String namespace, String image, int port, int managementPort) {
        // 三者都原样写入 YAML，未校验时换行或引号可注入任意字段
        CliInputValidator.requireDnsLabel(appName, "应用名称");
        CliInputValidator.requireDnsLabel(namespace, "命名空间");
        CliInputValidator.requireImageReference(image);
        return """
                # Chaos Framework 云原生标准部署清单（%s）
                apiVersion: apps/v1
                kind: Deployment
                metadata:
                  name: %s
                  namespace: %s
                  labels:
                    app.kubernetes.io/name: %s
                    app.kubernetes.io/part-of: chaos-platform
                spec:
                  # 副本数交给下方 HPA（minReplicas: 2）管理，写死的话每次 kubectl apply 都会把扩出来的副本打回去。
                  revisionHistoryLimit: 5
                  selector:
                    matchLabels:
                      app.kubernetes.io/name: %s
                  template:
                    metadata:
                      labels:
                        app.kubernetes.io/name: %s
                      annotations:
                        prometheus.io/scrape: "true"
                        prometheus.io/port: "%d"
                        prometheus.io/path: "/actuator/prometheus"
                    spec:
                      automountServiceAccountToken: false
                      terminationGracePeriodSeconds: 45
                      securityContext:
                        runAsNonRoot: true
                        runAsUser: 10001
                        runAsGroup: 10001
                        fsGroup: 10001
                        seccompProfile:
                          type: RuntimeDefault
                      containers:
                        - name: %s
                          image: %s
                          imagePullPolicy: IfNotPresent
                          ports:
                            - name: http
                              containerPort: %d
                              protocol: TCP
                            - name: management
                              containerPort: %d
                              protocol: TCP
                          # application-prod.yml 中的 ${...} 变量（REDIS_HOST、CHAOS_AUTH_ISSUER_URI、数据库账号等）从同名 Secret 注入，
                          # 授权服务器另需 CHAOS_AUTHORIZATION_JWK_REDIS_ENCRYPTION_KEY（openssl rand -base64 32，所有实例相同）。
                          # 先创建：kubectl -n %s create secret generic %s-secrets --from-literal=REDIS_HOST=... ；缺少该 Secret 时 Pod 不会启动。
                          envFrom:
                            - secretRef:
                                name: %s-secrets
                          env:
                            - name: SPRING_PROFILES_ACTIVE
                              value: "prod"
                          securityContext:
                            allowPrivilegeEscalation: false
                            readOnlyRootFilesystem: true
                            capabilities:
                              drop: ["ALL"]
                          resources:
                            requests:
                              cpu: "250m"
                              memory: "512Mi"
                            limits:
                              cpu: "1000m"
                              memory: "1Gi"
                          startupProbe:
                            httpGet:
                              path: /actuator/health/liveness
                              port: management
                            failureThreshold: 30
                            periodSeconds: 5
                          readinessProbe:
                            httpGet:
                              path: /actuator/health/readiness
                              port: management
                            periodSeconds: 10
                            timeoutSeconds: 3
                            failureThreshold: 3
                          livenessProbe:
                            httpGet:
                              path: /actuator/health/liveness
                              port: management
                            periodSeconds: 15
                            timeoutSeconds: 3
                            failureThreshold: 3
                          lifecycle:
                            preStop:
                              exec:
                                # 预留负载均衡端点摘除窗口，配合 server.shutdown=graceful 实现零丢包滚动发布
                                command: ["sh", "-c", "sleep 5"]
                          volumeMounts:
                            - name: tmp-dir
                              mountPath: /tmp
                            - name: logs-dir
                              mountPath: /app/logs
                      volumes:
                        - name: tmp-dir
                          emptyDir: {}
                        - name: logs-dir
                          emptyDir: {}
                ---
                apiVersion: v1
                kind: Service
                metadata:
                  name: %s
                  namespace: %s
                spec:
                  selector:
                    app.kubernetes.io/name: %s
                  ports:
                    - name: http
                      port: %d
                      targetPort: http
                    - name: management
                      port: %d
                      targetPort: management
                ---
                apiVersion: autoscaling/v2
                kind: HorizontalPodAutoscaler
                metadata:
                  name: %s-hpa
                  namespace: %s
                spec:
                  scaleTargetRef:
                    apiVersion: apps/v1
                    kind: Deployment
                    name: %s
                  minReplicas: 2
                  maxReplicas: 10
                  metrics:
                    - type: Resource
                      resource:
                        name: cpu
                        target:
                          type: Utilization
                          averageUtilization: 70
                ---
                apiVersion: policy/v1
                kind: PodDisruptionBudget
                metadata:
                  name: %s-pdb
                  namespace: %s
                spec:
                  minAvailable: 1
                  selector:
                    matchLabels:
                      app.kubernetes.io/name: %s
                """.formatted(
                appName, appName, namespace, appName, appName, appName, managementPort, appName, image, port, managementPort,
                namespace, appName, appName,
                appName, namespace, appName, port, managementPort,
                appName, namespace, appName,
                appName, namespace, appName);
    }
}
