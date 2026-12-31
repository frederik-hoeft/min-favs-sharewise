# Clean-checkout source build; no host-built target/ directory is required.
FROM maven:3.10.0-eclipse-temurin-25-noble AS builder
WORKDIR /build
COPY pom.xml ./
COPY shared ./shared
COPY test-support ./test-support
COPY iam-client ./iam-client
COPY iam ./iam
COPY groups-client ./groups-client
COPY groups ./groups
COPY finance ./finance
COPY hosts ./hosts
RUN mvn -B -ntp -Punit-tests -DskipUnitTests=true clean package \
    && cp hosts/modulith/target/sharewise-0.0.1-SNAPSHOT.jar /build/app.jar

# Debian 13 provides a JRE-only package through its security repository.
FROM debian:trixie-slim AS runtime
# Fail closed if the package mirror lacks the Java 25.0.5.1 security update
# (CVE-2026-114938). The runtime must also include the health probe executable.
RUN apt-get update \
    && apt-get install -y --no-install-recommends \
        ca-certificates curl openjdk-25-jre-headless \
    && dpkg --compare-versions \
        "$(dpkg-query -W -f='${Version}' openjdk-25-jre-headless)" \
        ge '25.0.5.1+2-1~deb13u1' \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /app
# Fail closed when the image runs without the production secret-backed profile.
ENV SPRING_PROFILES_ACTIVE=production
ARG BUILD_VERSION=dev
ARG VCS_REF=unknown
LABEL org.opencontainers.image.title="ShareWise backend" \
      org.opencontainers.image.version="${BUILD_VERSION}" \
      org.opencontainers.image.revision="${VCS_REF}"
COPY --from=builder --chown=10001:10001 /build/app.jar /app/app.jar
USER 10001:10001
EXPOSE 8080
# The readiness endpoint returns 503 when its datasource check fails.
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --retries=3 \
    CMD curl --fail --silent --show-error --max-time 5 http://127.0.0.1:8080/api/system/v1/health > /dev/null || exit 1
ENTRYPOINT ["java", "-Djdk.httpclient.disableRetryConnect=true", "-Djdk.httpclient.enableAllMethodRetry=false", "-jar", "/app/app.jar"]

# Only the explicit disposable smoke target contains the test fixture. It uses
# the same production app.jar and dependencies; no test framework is shipped.
FROM builder AS authorization-smoke-fixture
RUN mkdir -p /build/smoke-classes /build/bc \
    && cp -a hosts/modulith/target/test-classes/sharewise /build/smoke-classes/ \
    && cp -a test-support/target/classes/de /build/smoke-classes/ \
    && jar --create --file /build/authorization-smoke.jar -C /build/smoke-classes . \
    && for artifact in bcpkix-jdk18on bcprov-jdk18on bcutil-jdk18on; do \
         mvn -B -ntp org.apache.maven.plugins:maven-dependency-plugin:3.8.1:copy \
           -Dartifact=org.bouncycastle:${artifact}:1.80 \
           -DoutputDirectory=/build/bc; \
       done \
    && test "$(find /build/bc -name '*.jar' | wc -l)" -ge 3 \
    && jar tf /build/app.jar > /tmp/production-entries \
    && ! grep -q '^BOOT-INF/classes/sharewise/deploymentfixture/' /tmp/production-entries

FROM runtime AS authorization-smoke
COPY --from=authorization-smoke-fixture --chown=10001:10001 /build/authorization-smoke.jar /app/authorization-smoke.jar
COPY --from=authorization-smoke-fixture --chown=10001:10001 /build/bc/ /app/bc/
ENTRYPOINT ["java", "-Djdk.httpclient.disableRetryConnect=true", "-Djdk.httpclient.enableAllMethodRetry=false", "-Dloader.path=/app/authorization-smoke.jar,/app/bc", "-Dloader.main=sharewise.deploymentfixture.AuthorizationSmokeApplication", "-cp", "/app/app.jar", "org.springframework.boot.loader.launch.PropertiesLauncher"]

# Only the disposable smoke uses this build: Finance without its in-process Group listener, so
# that a projected fact can only have arrived through the broker (P93C-T16).
FROM builder AS broker-only-build
RUN rm finance/src/main/java/de/hsh/favs/sharewise/finance/internal/events/GroupEventListener.java \
    && mvn -B -ntp -o -pl hosts/modulith -am -Punit-tests -Dmaven.test.skip=true clean package \
    && cp hosts/modulith/target/sharewise-0.0.1-SNAPSHOT.jar /build/app.jar \
    && (cd /tmp && jar xf /build/app.jar BOOT-INF/lib/sharewise-finance-0.0.1-SNAPSHOT.jar) \
    && jar tf /tmp/BOOT-INF/lib/sharewise-finance-0.0.1-SNAPSHOT.jar > /tmp/finance-entries \
    && grep -q '/events/GroupProjectionController.class$' /tmp/finance-entries \
    && ! grep -q '/events/GroupEventListener' /tmp/finance-entries

FROM runtime AS broker-only-smoke
COPY --from=broker-only-build --chown=10001:10001 /build/app.jar /app/app.jar

# The normal/default image never copies the fixture jar or overrides its entrypoint.
FROM runtime AS production
