# syntax=docker/dockerfile:1.7

FROM eclipse-temurin:25-jdk-jammy AS build

ARG BAZELISK_VERSION=v1.25.0
ARG BAZEL_TARGET=//projects/allinone:allinone_main_deploy.jar

WORKDIR /src

RUN apt-get update \
 && apt-get install -y --no-install-recommends \
    bash \
    ca-certificates \
    build-essential \
    curl \
    git \
    python3 \
    unzip \
    zip \
 && rm -rf /var/lib/apt/lists/*

RUN curl -fsSL \
    -o /usr/local/bin/bazelisk \
    https://github.com/bazelbuild/bazelisk/releases/download/${BAZELISK_VERSION}/bazelisk-linux-amd64 \
 && chmod 0755 /usr/local/bin/bazelisk

COPY . .

RUN --mount=type=cache,target=/root/.cache \
    --mount=type=cache,target=/root/.cache/bazelisk \
    bazelisk build "${BAZEL_TARGET}"

FROM eclipse-temurin:25-jre-jammy AS runtime

ARG APP_UID=1000
ARG APP_GID=1000

WORKDIR /opt/batfish

RUN groupadd --gid "${APP_GID}" batfish \
 && useradd --uid "${APP_UID}" --gid "${APP_GID}" --create-home --home-dir /data --shell /usr/sbin/nologin batfish \
 && mkdir -p /data/containers \
 && chown -R batfish:batfish /data /opt/batfish

COPY --from=build --chown=batfish:batfish /src/bazel-bin/projects/allinone/allinone_main_deploy.jar /opt/batfish/allinone_main_deploy.jar
COPY --from=build --chown=batfish:batfish /src/questions /opt/batfish/questions
COPY --from=build --chown=batfish:batfish /src/tools/log4j2.yaml /opt/batfish/log4j2.yaml

USER batfish

EXPOSE 9996

ENTRYPOINT ["java", "-XX:+UseContainerSupport", "-XX:MaxRAMPercentage=80", "-Dlog4j2.configurationFile=/opt/batfish/log4j2.yaml", "-jar", "/opt/batfish/allinone_main_deploy.jar"]

CMD ["-runclient", "false", "-loglevel", "warn", "-coordinatorargs", "-templatedirs /opt/batfish/questions -containerslocation /data/containers"]
