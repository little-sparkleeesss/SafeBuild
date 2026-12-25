# syntax=docker/dockerfile:1
FROM quay.io/fedora/fedora:45 AS build
RUN dnf install -y --setopt=install_weak_deps=False java-25-openjdk-devel maven && dnf clean all
WORKDIR /build
COPY pom.xml .
COPY src ./src
RUN --mount=type=cache,id=platform-m2,target=/root/.m2 \
    mvn -B -q -Dmaven.test.skip=true -Dmaven.artifact.threads=10 package

FROM quay.io/fedora/fedora:45
RUN dnf install -y --setopt=install_weak_deps=False java-25-openjdk-headless curl-minimal && dnf clean all \
    && useradd -u 1001 -m -s /sbin/nologin appuser
WORKDIR /app
COPY --from=build /build/target/platform-server-0.1.0.jar /app/app.jar
USER 1001
EXPOSE 8080 9099
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=65", "-Dsun.net.inetaddr.ttl=5", "-Dsun.net.inetaddr.negative.ttl=1", "-Djava.security.egd=file:/dev/./urandom", "-jar", "/app/app.jar"]
