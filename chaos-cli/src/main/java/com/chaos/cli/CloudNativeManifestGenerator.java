package com.chaos.cli;

/**
 * 容器化 Dockerfile 与云原生 Kubernetes 部署清单生成器（供 {@code chaos generate docker|k8s} 调用）。
 *
 * @author Michael
 * @since 1.0.0
 */
public final class CloudNativeManifestGenerator {

    private CloudNativeManifestGenerator() {
    }

    /**
     * 生成与框架标准一致的二阶段 {@code jarmode=tools extract --layers} 分层构建、非 root 用户运行、
     * JDK 21 分代 ZGC 调优及 {@code /actuator/health/readiness} 就绪探针的 {@code Dockerfile}。
     *
     * @param appName 应用服务名称
     * @param port 服务监听端口
     * @return Dockerfile 文本
     */
    public static String renderDockerfile(String appName, int port) {
        return """
                # syntax=docker/dockerfile:1
                # %s 多阶段分层构建生产镜像（非特权用户 + 分代 ZGC + 就绪健康探针）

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
                EXPOSE %d

                HEALTHCHECK --interval=15s --timeout=3s --start-period=20s --retries=3 \\
                  CMD wget -qO- http://127.0.0.1:%d/actuator/health/readiness || exit 1

                ENTRYPOINT ["sh", "-c", "exec java ${JAVA_OPTS} -Djava.security.egd=file:/dev/./urandom -jar application.jar"]
                """.formatted(appName, port, port);
    }

    /**
     * 生成包含 Deployment（三级探针 + preStop 优雅下线 + 资源配额 + 安全上下文）、Service、HPA 与 PDB 的完整 K8s 清单。
     *
     * @param appName 应用服务名称
     * @param namespace K8s 命名空间
     * @param image 容器镜像地址
     * @param port 服务端口
     * @return Kubernetes 多文档 YAML 清单
     */
    public static String renderKubernetesManifest(String appName, String namespace, String image, int port) {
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
                  replicas: 2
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
                      terminationGracePeriodSeconds: 45
                      securityContext:
                        runAsNonRoot: true
                        runAsUser: 10001
                        runAsGroup: 10001
                      containers:
                        - name: %s
                          image: %s
                          imagePullPolicy: IfNotPresent
                          ports:
                            - name: http
                              containerPort: %d
                          env:
                            - name: SPRING_PROFILES_ACTIVE
                              value: "prod"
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
                              port: http
                            failureThreshold: 30
                            periodSeconds: 5
                          readinessProbe:
                            httpGet:
                              path: /actuator/health/readiness
                              port: http
                            periodSeconds: 10
                            timeoutSeconds: 3
                            failureThreshold: 3
                          livenessProbe:
                            httpGet:
                              path: /actuator/health/liveness
                              port: http
                            periodSeconds: 15
                            timeoutSeconds: 3
                            failureThreshold: 3
                          lifecycle:
                            preStop:
                              exec:
                                # 预留负载均衡端点摘除窗口，配合 server.shutdown=graceful 实现零丢包滚动发布
                                command: ["sh", "-c", "sleep 5"]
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
                appName, appName, namespace, appName, appName, appName, port, appName, image, port,
                appName, namespace, appName, port,
                appName, namespace, appName,
                appName, namespace, appName);
    }
}
