# ATM Gateway runtime image — Amazon Corretto JDK 25 (same distribution and major
# version as the build image; see the root Dockerfile).
#
# The Corretto base image is pinned by digest — the SAME digest as the root build
# Dockerfile — so builder and runtime run byte-identical Corretto 25 Alpine builds.
#
# Spring Boot layered image (official layout, see Spring Boot reference:
# packaging/container-images/dockerfiles). The executable JAR built by the build
# image is extracted with Spring Boot's tools jarmode and the four layers are
# copied as separate Docker layers:
#   1. dependencies          — third-party jars (change only with dependency updates)
#   2. spring-boot-loader    — loader layer (kept for the official four-layer layout)
#   3. snapshot-dependencies — SNAPSHOT jars (empty for releases)
#   4. application           — thin application.jar + project jars (changes per build)
# Separate layers let Docker reuse the dependency layers across image builds.
#
# The build image must be built first (build context = repository root):
#   docker build -f Dockerfile -t api-gateway-build:25 .
#   docker build -f atm-gateway/Dockerfile -t atm-gateway:25 .
ARG BUILD_IMAGE=api-gateway-build:25

# Expose the built artifacts of the build image.
FROM ${BUILD_IMAGE} AS artifacts

# Extraction stage: run Spring Boot's official tools jarmode against the
# executable JAR (renamed to application.jar, exactly as the Spring Boot
# documentation prescribes) and split it into the four layers.
FROM ${BUILD_IMAGE} AS extract
WORKDIR /builder
COPY --from=artifacts /workspace/atm-gateway/target/atm-gateway-*.jar application.jar
RUN java -Djarmode=tools -jar application.jar extract --layers --destination extracted

# Runtime stage: Corretto 25 only — no Maven, no sources, no compilation, and no
# original fat JAR. The thin application.jar references the extracted jars via
# its manifest Class-Path, so the app starts from the extracted layout.
FROM amazoncorretto:25-alpine@sha256:1124f698f69d2185828dbd1a1ebeb9aee21884ac64bed7af3deeafd20b21a9dc

# Non-root runtime user (busybox adduser/addgroup; no extra packages)
RUN addgroup -g 10001 appgroup \
    && adduser -D -u 10001 -G appgroup -h /app -s /sbin/nologin appuser

WORKDIR /app

# One COPY per extracted layer, in the official order. Each COPY is its own
# Docker layer; the trailing slash copies the layer CONTENTS into /app, so the
# application layer's lib/ merges with the dependencies layer's lib/ (the thin
# jar's Class-Path entries are lib/*.jar relative to the jar's location).
COPY --from=extract --chown=appuser:appgroup /builder/extracted/dependencies/ ./
COPY --from=extract --chown=appuser:appgroup /builder/extracted/spring-boot-loader/ ./
COPY --from=extract --chown=appuser:appgroup /builder/extracted/snapshot-dependencies/ ./
COPY --from=extract --chown=appuser:appgroup /builder/extracted/application/ ./

USER appuser
EXPOSE 8443

# Activate AOT-processed bean definitions at startup (override with -e SPRING_AOT_ENABLED=false)
ENV SPRING_AOT_ENABLED=true

# Exec form: JVM runs as PID 1 and receives SIGTERM directly for graceful shutdown.
# Launches the THIN application.jar (application code + Class-Path references to
# the extracted jars), not the original fat JAR — the official Spring Boot
# extracted-layout launcher.
ENTRYPOINT ["java", "-jar", "application.jar"]