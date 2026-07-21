# syntax=docker/dockerfile:1.7

FROM eclipse-temurin:25-jre-jammy

ARG APP_UID=1000
ARG APP_GID=1000
ARG BATFISH_JAR=allinone_main_deploy.jar

WORKDIR /opt/batfish

RUN groupadd --gid "${APP_GID}" batfish \
 && useradd --uid "${APP_UID}" --gid "${APP_GID}" --create-home --home-dir /data --shell /usr/sbin/nologin batfish \
 && mkdir -p /data/containers \
 && chown -R batfish:batfish /data /opt/batfish

COPY --chown=batfish:batfish ${BATFISH_JAR} /opt/batfish/allinone_main_deploy.jar
COPY --chown=batfish:batfish questions /opt/batfish/questions
COPY --chown=batfish:batfish tools/log4j2.yaml /opt/batfish/log4j2.yaml

USER batfish

EXPOSE 9996

ENTRYPOINT ["java", "-XX:+UseContainerSupport", "-XX:MaxRAMPercentage=80", "-Dlog4j2.configurationFile=/opt/batfish/log4j2.yaml", "-jar", "/opt/batfish/allinone_main_deploy.jar"]

CMD ["-runclient", "false", "-loglevel", "warn", "-coordinatorargs", "-templatedirs /opt/batfish/questions -containerslocation /data/containers"]
