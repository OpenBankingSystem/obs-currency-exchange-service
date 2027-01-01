# Build context: parent banking directory.
FROM maven:3.9.12-eclipse-temurin-25@sha256:4f82a03a7d6679281952d628131299b1be88d7030a49c6a2b7d2ba2642e44e3e AS maven
FROM eclipse-temurin:27.0.1.1_4-jdk@sha256:aa7488aba88894cbf34bd8f278353741e7382aaa8e53599a21b74dde45bf5351 AS build
COPY --from=maven /usr/share/maven /usr/share/maven
ENV PATH="/usr/share/maven/bin:${PATH}"
WORKDIR /workspace
COPY obs-tls/pom.xml obs-tls/pom.xml
COPY obs-tls/src obs-tls/src
RUN mvn -B -ntp -f obs-tls/pom.xml install -DskipTests
COPY obs-audit-service/pom.xml obs-audit-service/pom.xml
COPY obs-audit-service/api obs-audit-service/api
COPY obs-audit-service/app/pom.xml obs-audit-service/app/pom.xml
RUN mvn -B -ntp -f obs-audit-service/pom.xml -pl api -am install -DskipTests
COPY obs-messaging-contract/pom.xml obs-messaging-contract/pom.xml
COPY obs-messaging-contract/src obs-messaging-contract/src
RUN mvn -B -ntp -f obs-messaging-contract/pom.xml install -DskipTests
COPY obs-messaging/pom.xml obs-messaging/pom.xml
COPY obs-messaging/src obs-messaging/src
RUN mvn -B -ntp -f obs-messaging/pom.xml install -DskipTests
COPY obs-currency-exchange-service/pom.xml obs-currency-exchange-service/pom.xml
COPY obs-currency-exchange-service/api obs-currency-exchange-service/api
COPY obs-currency-exchange-service/app obs-currency-exchange-service/app
RUN mvn -B -ntp -f obs-currency-exchange-service/pom.xml package -DskipTests

FROM eclipse-temurin:27.0.1.1_4-jre@sha256:e75a6c838b4ae25e225bd1c3d9cec1e705a2f451ab766b14315b93882623267d
WORKDIR /app
COPY --from=build --chown=10001:10001 /workspace/obs-currency-exchange-service/app/target/obs-currency-exchange-app-0.1.0-SNAPSHOT.jar /app/exchange.jar
USER 10001:10001
EXPOSE 8103 9103
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", \
            "-Dio.netty.handler.ssl.noOpenSsl=true", \
            "-Dio.grpc.netty.shaded.io.netty.handler.ssl.noOpenSsl=true", \
            "-Djdk.tls.client.protocols=TLSv1.3", \
            "-Djdk.tls.server.protocols=TLSv1.3", \
            "-Djdk.tls.namedGroups=X25519MLKEM768", \
            "-jar", "/app/exchange.jar"]
