# syntax=docker/dockerfile:1
# SES Manager Pro production app image (offline AWS / local ECS-like simulation).
# Build: pwsh infra/ecs/build-image.ps1
# Does NOT push ECR. LOCAL_IMAGE_ID is not an ECR registry digest.
# ECS container HEALTHCHECK = liveness; ALB TG must use /actuator/health/readiness.
ARG JRE_BASE=eclipse-temurin:21-jre-jammy@sha256:eebd356ad7358b7094758e5787a6726f332917cfd56feab6457c56dab895cdbf

# ==== 段: rds-ca（RDS の証明書の束から、両方の image が使う truststore を作る。infra/rds-ca/README.md）====
# password の changeit は秘密ではない（公開されている認証局の証明書だけを入れ、秘密鍵を入れない）。束の SHA-256 と枚数が違えば build を止める。
FROM ${JRE_BASE} AS rds-ca
COPY infra/rds-ca/global-bundle.pem /work/global-bundle.pem
RUN set -eu; \
    cd /work; \
    echo '90a6f1a7978a1b1b096dca6c57511ca48d3b8cf052f8e704baf358f34ea2f21b  global-bundle.pem' | sha256sum -c -; \
    csplit -s -z -f cert- -b '%03d.pem' global-bundle.pem '/^-----BEGIN CERTIFICATE-----$/' '{*}'; \
    for file in cert-*.pem; do \
      keytool -importcert -noprompt -alias "rds-${file%.pem}" -file "$file" -keystore rds-ca.p12 -storetype PKCS12 -storepass changeit; \
    done; \
    test "$(keytool -list -keystore rds-ca.p12 -storetype PKCS12 -storepass changeit | grep -c trustedCertEntry)" = 114; \
    chmod 0444 rds-ca.p12

# ==== target: migrator（移行用の image。DB の作成・更新・事後の確認を ECS の one-off task で行う。ops/migrator/README.md）====
# docker build --target migrator で作る。既定の target は最後の app。app と同じ release の JAR を、専用の main で起動する。
# app の段と層を共有しない（app の image の中身を変えない。curl も入れない）。
FROM ${JRE_BASE} AS migrator
ARG APP_JAR=ses-manager-pro-1.0.0-SNAPSHOT-release.jar

RUN groupadd --gid 10001 ses \
 && useradd --uid 10001 --gid ses --shell /usr/sbin/nologin --no-create-home ses

WORKDIR /app
COPY target/${APP_JAR} /app/app.jar
RUN chmod 0444 /app/app.jar
COPY --from=rds-ca /work/rds-ca.p12 /app/rds-ca/rds-ca.p12

# 書込み先は /tmp だけ（app と同じ。VOLUME の宣言の前に owner を付ける）。
RUN chown ses:ses /tmp && chmod 1777 /tmp
VOLUME ["/tmp"]

USER ses:ses
ENV TZ=Asia/Tokyo

# JVM の設定は ENTRYPOINT だけに書く（JAVA_TOOL_OPTIONS 等の環境変数が在れば migrator は拒む。命令の引数からは JVM の設定を渡せない）。
# 常駐しないので HEALTHCHECK は付けない。port も開けない。
ENTRYPOINT ["java", "-XX:+UseContainerSupport", "-XX:MaxRAMPercentage=75.0", "-Duser.timezone=Asia/Tokyo", "-Dfile.encoding=UTF-8", "-Dloader.main=com.ses.migrator.MigratorMain", "-cp", "/app/app.jar", "org.springframework.boot.loader.launch.PropertiesLauncher"]
CMD ["help"]

# ==== target: app（既定。最後の段のまま動かさない）====
FROM ${JRE_BASE} AS app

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
COPY --from=rds-ca /work/rds-ca.p12 /app/rds-ca/rds-ca.p12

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
