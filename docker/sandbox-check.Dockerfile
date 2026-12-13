# Throwaway sandbox for the project's own checks. Runs builder-authored build scripts and tests, so it is the most
# hostile environment in the factory: started with no network, a read-only root filesystem, no capabilities, and
# only the worktree mounted. Contains NO holdout sources.
#   docker build -f docker/sandbox-check.Dockerfile -t factory/sandbox-check:local .
FROM eclipse-temurin:27-jdk
ARG GRADLE_VERSION=9.9.3
RUN apt-get update \
 && apt-get install -y --no-install-recommends curl unzip ca-certificates \
 && rm -rf /var/lib/apt/lists/* \
 && curl -fsSL "https://services.gradle.org/distributions/gradle-${GRADLE_VERSION}-bin.zip" -o /tmp/gradle.zip \
 && unzip -q /tmp/gradle.zip -d /opt \
 && ln -s "/opt/gradle-${GRADLE_VERSION}/bin/gradle" /usr/local/bin/gradle \
 && rm /tmp/gradle.zip \
 && apt-get purge -y curl unzip && apt-get autoremove -y

# Gradle is baked in (the wrapper would need the network to download a distribution). The runner mounts a tmpfs here.
ENV GRADLE_USER_HOME=/gradle-home
WORKDIR /workspace
ENTRYPOINT ["gradle"]
