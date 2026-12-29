# ATM Gateway runtime image — Amazon Corretto JDK 25 (same distribution and major
# version as the build image; see the root Dockerfile).
#
# The build image must be built first (build context = repository root):
#   docker build -f Dockerfile -t api-gateway-build:25 .
#   docker build -f atm-gateway/Dockerfile -t atm-gateway:25 .
ARG BUILD_IMAGE=api-gateway-build:25

FROM ${BUILD_IMAGE} AS artifacts

FROM amazoncorretto:25-alpine

# Non-root runtime user (busybox adduser/addgroup; no extra packages)
RUN addgroup -g 10001 appgroup \
    && adduser -D -u 10001 -G appgroup -h /app -s /sbin/nologin appuser

WORKDIR /app

# Copy the already-built AOT-processed executable JAR from the build image.
# No Maven, no sources, no compilation happen in this image.
COPY --from=artifacts --chown=appuser:appgroup /workspace/atm-gateway/target/atm-gateway-*.jar app.jar

USER appuser
EXPOSE 8443

# Activate AOT-processed bean definitions at startup (override with -e SPRING_AOT_ENABLED=false)
ENV SPRING_AOT_ENABLED=true

# Exec form: JVM runs as PID 1 and receives SIGTERM directly for graceful shutdown
ENTRYPOINT ["java", "-jar", "app.jar"]