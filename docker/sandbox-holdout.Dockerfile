# Throwaway sandbox for the holdout suite. The holdout sources exist ONLY in this image. The builder's worktree is
# mounted read-only; there is no network. Needs git because criteria inspect the committed patch.
#   docker build -f docker/sandbox-holdout.Dockerfile -t factory/sandbox-holdout:local .

FROM eclipse-temurin:27-jdk AS build
WORKDIR /src
COPY . .
RUN ./gradlew --no-daemon --console=plain :holdout:installDist

FROM eclipse-temurin:27-jre
RUN apt-get update \
 && apt-get install -y --no-install-recommends git \
 && rm -rf /var/lib/apt/lists/*
COPY --from=build /src/holdout/build/install/holdout /opt/holdout
ENV HOME=/tmp
# Usage: <image> <patchRef>; FACTORY_SANDBOX_PATH is set by the runner.
ENTRYPOINT ["/opt/holdout/bin/holdout"]
