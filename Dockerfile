# syntax=docker/dockerfile:1
# SES Manager Pro production app image (offline AWS / local ECS-like simulation).
# Build: pwsh infra/ecs/build-image.ps1
# Does NOT push ECR. LOCAL_IMAGE_ID is not an ECR registry digest.
# ECS container HEALTHCHECK = liveness; ALB TG must use /actuator/health/readiness.
ARG JRE_BASE=eclipse-temurin:21-jre-jammy@sha256:eebd356ad7358b7094758e5787a6726f332917cfd56feab6457c56dab895cdbf
FROM ${JRE_BASE}

# 入れるのは release の JAR（mvn -Prelease。開発用の資産を持たず、prod だけの profile でしか起動しない）。名前に -release が付き、
# .dockerignore はその名前の JAR だけを context に入れるため、既定の package の JAR は COPY できない。既定は開発の版の名前で、
# release の job は版を -Drevision で、JAR の名前を --build-arg APP_JAR で渡す。
ARG APP_JAR=ses-manager-pro-1.0.0-SNAPSHOT-release.jar

RUN groupadd --gid 10001 ses \
 && useradd --uid 10001 --gid ses --shell /usr/sbin/nologin --create-home ses \
 && apt-get update \
 && apt-get install -y --no-install-recommends curl \
 && rm -rf /var/lib/apt/lists/*

WORKDIR /app
COPY target/${APP_JAR} /app/app.jar
RUN chown ses:ses /app/app.jar

# 書込み先は /tmp だけ（root filesystem は読取り専用。upload と trust 文書は EFS の mount なので VOLUME にしない）。
# Fargate の bind volume は既定で root 所有・0755 で、image が同じ絶対 path を VOLUME で宣言し、その前に owner を付けている時だけ
# その owner になる（AWS の文書 bind-mounts）。宣言が無いと uid 10001 は /tmp に書けず、Tomcat の作業 directory を作れない。
# この RUN は VOLUME より前に置く（VOLUME の後の変更は volume に残らない）。
RUN chown ses:ses /tmp && chmod 1777 /tmp
VOLUME ["/tmp"]

USER ses:ses
EXPOSE 8080

# JVM のタイムゾーンを Asia/Tokyo に固定する（deploy-runbook §1.0・§4。必須）。account lock の期限と監査等の日時は
# JVM 既定のタイムゾーンで作られ、UTC のままだと30分の lock が約9時間30分続き、時刻も9時間ずれる。
# task definition で JAVA_TOOL_OPTIONS を上書きする場合も -Duser.timezone=Asia/Tokyo を残す。
ENV TZ=Asia/Tokyo
ENV JAVA_TOOL_OPTIONS="-XX:+UseContainerSupport -XX:MaxRAMPercentage=75.0 -Duser.timezone=Asia/Tokyo"

# ALB/ECS liveness equivalent. Healthy only on HTTP 200: curl -f treats 302 as success, and
# X-Forwarded-Proto from loopback is never trusted, so the health paths answer over plain HTTP (FWD-SANITIZE P2-1).
HEALTHCHECK --interval=15s --timeout=5s --start-period=180s --retries=5 \
  CMD test "$(curl -sS -o /dev/null -m 4 -w '%{http_code}' http://127.0.0.1:8080/actuator/health/liveness)" = 200 || exit 1

# -Dserver.shutdown=graceful: YAML 以外でも確実に排水モードを強制（REV-ECS-P2-003）
ENTRYPOINT ["java", "-Dserver.shutdown=graceful", "-jar", "/app/app.jar"]
