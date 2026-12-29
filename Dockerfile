# Dedicated Maven build image — Amazon Corretto JDK 25 (same distribution and major
# version as every runtime image, so build-time and run-time JVMs are identical).
#
# Base image is pinned by digest so the builder and every runtime image use
# byte-identical JDK layers. CORRETTO_IMAGE is defined once per Dockerfile and is
# the single place to update when rolling the base forward — the runtime
# Dockerfile (atm-gateway/Dockerfile) must be updated to the SAME digest:
#   docker pull amazoncorretto:25-alpine
#   docker image inspect amazoncorretto:25-alpine --format '{{.RepoDigests}}'
# then replace the digest below (and in atm-gateway/Dockerfile) in one commit.
#
# Build this image FIRST; runtime images consume its artifacts:
#   docker build -f Dockerfile -t api-gateway-build:25 .
#   docker build -f atm-gateway/Dockerfile -t atm-gateway:25 .
ARG CORRETTO_IMAGE=amazoncorretto:25-alpine@sha256:1124f698f69d2185828dbd1a1ebeb9aee21884ac64bed7af3deeafd20b21a9dc
FROM ${CORRETTO_IMAGE}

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

# POMs first so source-only changes reuse the cached dependency layer.
# The BuildKit cache mount keeps the Maven repository warm across builds and
# `--no-cache` rebuilds without baking it into an image layer. Reproducibility is
# unaffected: every dependency version is pinned by the POMs.
COPY pom.xml ./
COPY cor-gateway/pom.xml cor-gateway/pom.xml
COPY atm-gateway/pom.xml atm-gateway/pom.xml
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -ntp dependency:go-offline -pl atm-gateway -am

COPY cor-gateway/src cor-gateway/src
COPY atm-gateway/src atm-gateway/src

# Full reactor build from the root: packages cor-gateway, runs
# spring-boot:process-aot for atm-gateway, repackages the AOT-processed jar,
# and emits a CycloneDX SBOM of the whole dependency tree (target/bom.xml)
# for the runtime image to ship. The plugin is invoked directly (pinned
# version) — it is build-time only and adds no dependency to any artifact.
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -ntp clean package org.cyclonedx:cyclonedx-maven-plugin:2.9.1:makeAggregateBom