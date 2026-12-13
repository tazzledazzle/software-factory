# Verifier worker: decides whether a patch passes. Launches throwaway sandbox containers for the dangerous part.
# Deliberately has NO model key, NO git credentials, and NO holdout sources (those live only in the holdout image).
#   docker build -f docker/verifier.Dockerfile -t factory/verifier:local .

FROM eclipse-temurin:27-jdk AS build
WORKDIR /src
COPY . .
RUN ./gradlew --no-daemon --console=plain :factory-core:installDist

FROM docker:27-cli AS docker-cli

FROM eclipse-temurin:27-jre
RUN apt-get update \
 && apt-get install -y --no-install-recommends ca-certificates curl \
 && rm -rf /var/lib/apt/lists/*
ARG OTEL_AGENT_VERSION=2.11.0
RUN mkdir -p /opt/otel \
 && curl -fsSL -o /opt/otel/opentelemetry-javaagent.jar \
      "https://github.com/open-telemetry/opentelemetry-java-instrumentation/releases/download/v${OTEL_AGENT_VERSION}/opentelemetry-javaagent.jar"
# Only the client: it talks to a filtered Docker API (see docker-compose.yml: docker-proxy), never the raw socket.
COPY --from=docker-cli /usr/local/bin/docker /usr/local/bin/docker
COPY --from=build /src/factory-core/build/install/factory-core /opt/factory

ENV HOME=/tmp \
    FACTORY_ROLE=verifier \
    FACTORY_SANDBOX=docker \
    JAVA_OPTS="-javaagent:/opt/otel/opentelemetry-javaagent.jar -Dotel.service.name=factory-verifier"
ENTRYPOINT ["/opt/factory/bin/factory-core"]
