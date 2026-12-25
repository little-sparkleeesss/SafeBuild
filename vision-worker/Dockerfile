# syntax=docker/dockerfile:1

# --- Build stage: Fedora 45 with JDK 25 + Maven; artifacts are compiled targeting Java 21 ---
FROM quay.io/fedora/fedora:45 AS builder

RUN dnf install -y --setopt=install_weak_deps=False \
        java-25-openjdk-devel \
        maven \
    && dnf clean all

WORKDIR /build

COPY pom.xml ./
COPY src ./src

# Local Maven repository stays inside the build stage; runtime image contains only jars.
RUN --mount=type=cache,id=worker-m2,target=/build/.m2 \
    mvn -B -q -Dmaven.test.skip=true -Dmaven.artifact.threads=10 -Dmaven.repo.local=/build/.m2 package \
    && mkdir -p /out \
    && cp target/vision-worker.jar /out/vision-worker.jar \
    && cp -r target/lib /out/lib

# --- Runtime stage: JRE only (+ fontconfig for optional Java2D label text) ---
FROM quay.io/fedora/fedora:45

RUN dnf install -y --setopt=install_weak_deps=False \
        java-25-openjdk-headless \
        fontconfig \
    && dnf clean all

WORKDIR /app

COPY --from=builder /out/vision-worker.jar /app/vision-worker.jar
COPY --from=builder /out/lib /app/lib

# Headless Java2D; JavaCPP extracts the bundled FFmpeg native libraries to /tmp/javacpp.
ENV JAVA_TOOL_OPTIONS="--enable-native-access=ALL-UNNAMED -Djava.awt.headless=true -Dorg.bytedeco.javacpp.cachedir=/tmp/javacpp -Dsun.net.inetaddr.ttl=5 -Dsun.net.inetaddr.negative.ttl=1" \
    SNAPSHOT_DIR=/snapshots

RUN mkdir -p /snapshots
VOLUME ["/snapshots"]

ENTRYPOINT ["java", "-jar", "/app/vision-worker.jar"]
