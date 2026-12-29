# Build context: repository root (see .dockerignore at the root).
# Build from the repository root:
#   docker build -f atm-gateway/Dockerfile -t atm-gateway:1.0.0 .

FROM maven:3.9-eclipse-temurin-25 AS build
WORKDIR /workspace

# Resolve dependencies first so source-only changes reuse the cached layer
COPY pom.xml ./
COPY cor-gateway/pom.xml cor-gateway/pom.xml
COPY atm-gateway/pom.xml atm-gateway/pom.xml
RUN mvn -B -ntp dependency:go-offline -pl atm-gateway -am || true

COPY cor-gateway/src cor-gateway/src
COPY atm-gateway/src atm-gateway/src
# Runs spring-boot:process-aot (prepare-package) and repackages the AOT-processed jar
RUN mvn -B -ntp -pl atm-gateway -am package

FROM amazoncorretto:25-alpine

# Non-root runtime user (busybox adduser/addgroup; no extra packages)
RUN addgroup -g 10001 appgroup \
    && adduser -D -u 10001 -G appgroup -h /app -s /sbin/nologin appuser

WORKDIR /app
COPY --from=build --chown=appuser:appgroup /workspace/atm-gateway/target/atm-gateway-*.jar app.jar

USER appuser
EXPOSE 8443

# Activate AOT-processed bean definitions at startup (override with -e SPRING_AOT_ENABLED=false)
ENV SPRING_AOT_ENABLED=true

# Exec form: JVM runs as PID 1 and receives SIGTERM directly for graceful shutdown
ENTRYPOINT ["java", "-jar", "app.jar"]