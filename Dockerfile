# Dedicated Maven build image — Amazon Corretto JDK 25 (same distribution and major
# version as every runtime image, so build-time and run-time JVMs are identical).
#
# The Corretto base image is pinned by digest so the builder and every runtime image
# use byte-identical JDK layers (exact same Corretto 25 Alpine build).
#
# Build this image FIRST; runtime images consume its artifacts:
#   docker build -f Dockerfile -t api-gateway-build:25 .
#   docker build -f atm-gateway/Dockerfile -t atm-gateway:25 .
FROM amazoncorretto:25-alpine@sha256:1124f698f69d2185828dbd1a1ebeb9aee21884ac64bed7af3deeafd20b21a9dc

ARG MAVEN_VERSION=3.9.16
ARG MAVEN_SHA512=831a8591fe20c8243b1dbe7d71e3244f31d1665b0804b2e825e38cbbe5ce0cafb8338851f90780735568773e0a6cd07bbec107cda0b896b008b861075358b6f6

# Install Maven from the official Apache distribution (pinned + SHA-512 verified).
# No apk maven package: it would pull a second JDK into the image.
# archive.apache.org is the permanent mirror; dlcdn.apache.org is the fallback
# (some build networks reset archive.apache.org connections). The SHA-512 check
# below fails the build loudly if no mirror delivers the exact pinned artifact.
RUN set -eux; \
    for url in \
      "https://archive.apache.org/dist/maven/maven-3/${MAVEN_VERSION}/binaries/apache-maven-${MAVEN_VERSION}-bin.tar.gz" \
      "https://dlcdn.apache.org/maven/maven-3/${MAVEN_VERSION}/binaries/apache-maven-${MAVEN_VERSION}-bin.tar.gz"; \
    do \
      wget -q "$url" -O /tmp/maven.tar.gz && break; \
      rm -f /tmp/maven.tar.gz; \
    done; \
    echo "${MAVEN_SHA512}  /tmp/maven.tar.gz" | sha512sum -c -; \
    tar -xzf /tmp/maven.tar.gz -C /opt; \
    ln -s "/opt/apache-maven-${MAVEN_VERSION}" /opt/maven; \
    rm -f /tmp/maven.tar.gz

ENV MAVEN_HOME=/opt/maven
ENV PATH="${MAVEN_HOME}/bin:${PATH}"

# Fail the image build unless Maven is installed and runs on Corretto 25
RUN mvn -version

WORKDIR /workspace

# POMs first so source-only changes reuse the cached dependency layer
COPY pom.xml ./
COPY cor-gateway/pom.xml cor-gateway/pom.xml
COPY atm-gateway/pom.xml atm-gateway/pom.xml
RUN mvn -B -ntp dependency:go-offline -pl atm-gateway -am

COPY cor-gateway/src cor-gateway/src
COPY atm-gateway/src atm-gateway/src

# Full reactor build from the root: packages cor-gateway, runs
# spring-boot:process-aot for atm-gateway, and repackages the AOT-processed jar
RUN mvn -B -ntp clean package