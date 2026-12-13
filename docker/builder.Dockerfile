# Builder worker: provisions worktrees, calls the model, applies patches. Holds the model key (at runtime, via env).
# Deliberately has NO holdout sources, NO docker CLI, and cannot launch sandboxes.
#   docker build -f docker/builder.Dockerfile -t factory/builder:local .

FROM eclipse-temurin:27-jdk AS build
WORKDIR /src
COPY . .
# Only factory-core is installed; the holdout module is configured by settings.gradle.kts but never packaged.
RUN ./gradlew --no-daemon --console=plain :factory-core:installDist

FROM eclipse-temurin:27-jre
RUN apt-get update \
 && apt-get install -y --no-install-recommends git ca-certificates curl \
 && rm -rf /var/lib/apt/lists/*
ARG OTEL_AGENT_VERSION=2.11.0
RUN mkdir -p /opt/otel \
 && curl -fsSL -o /opt/otel/opentelemetry-javaagent.jar \
      "https://github.com/open-telemetry/opentelemetry-java-instrumentation/releases/download/v${OTEL_AGENT_VERSION}/opentelemetry-javaagent.jar"
COPY --from=build /src/factory-core/build/install/factory-core /opt/factory

# Runs as the host user (compose passes --user); give git and the JVM a writable home.
ENV HOME=/tmp \
    FACTORY_ROLE=builder \
    JAVA_OPTS="-javaagent:/opt/otel/opentelemetry-javaagent.jar -Dotel.service.name=factory-builder"
ENTRYPOINT ["/opt/factory/bin/factory-core"]
