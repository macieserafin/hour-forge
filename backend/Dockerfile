# syntax=docker/dockerfile:1
# Backend image: built from this directory (docker build -t hourforge-backend backend).
# Tests are not run here; they run before the image is built (locally or in CI).

FROM eclipse-temurin:21-jdk-noble@sha256:43151467884a80872f6b3683c08969a8d07188ce3d0c357da52bb7e931c350c1 AS build
WORKDIR /src
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
# A Windows checkout may give the wrapper CRLF line endings.
RUN sed -i 's/\r$//' mvnw && chmod +x mvnw
# The dependencies go into a layer, not a cache mount: CI keeps the layers between runs (cache of type gha), so the
# build fetches nothing from Maven Central until pom.xml or the wrapper changes.
RUN ./mvnw -B -q dependency:go-offline
COPY src/ src/
RUN ./mvnw -B -q -DskipTests package \
    && cp target/hour-forge-*.jar /app.jar
# Layers ordered from the least to the most often changed, so an update of the code alone reuses the dependency layers.
RUN java -Djarmode=tools -jar /app.jar extract --layers --destination /extracted

FROM eclipse-temurin:21-jre-noble@sha256:d8c4be3c3bfbb003cf84ce7ad32dd73533cee8f21bd8a0a1f9a38eaddcdfd443
RUN groupadd --system --gid 10001 hourforge \
    && useradd --system --uid 10001 --gid hourforge --home-dir /app --shell /usr/sbin/nologin hourforge
WORKDIR /app
COPY --from=build /extracted/dependencies/ ./
COPY --from=build /extracted/spring-boot-loader/ ./
COPY --from=build /extracted/snapshot-dependencies/ ./
COPY --from=build /extracted/application/ ./
USER 10001:10001
ENV TZ=UTC \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError -Djava.security.egd=file:/dev/urandom"
# 8080: the API (behind the proxy). 9090: health and metrics (Actuator), never published or routed by the proxy.
EXPOSE 8080 9090
# Ready = the application has started and the database answers.
HEALTHCHECK --interval=15s --timeout=5s --start-period=60s --retries=4 \
    CMD curl -fsS -o /dev/null http://127.0.0.1:9090/actuator/health/readiness || exit 1
# Configuration comes only from environment variables (see .env.example); no .env file is copied into the image.
# "docker run <image> migrate" applies the database migrations and exits (the deployment step before the application).
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
