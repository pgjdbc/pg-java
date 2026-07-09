# H9: ephemeral runner image for the Hibernate compat suite.
#
# Packages the whole harness plus its host tools -- a JDK (Hibernate's ./gradlew
# needs it), git (to clone the ref), python3 (the harness scripts), and the Docker
# CLI (to provision the database through the mounted host socket) -- so a run's
# only real inputs are the Hibernate ref and the compat uber-jar.
#
# Database provisioning here is a plain `docker run postgres:<ver>` (matching the
# stock pgsql profile's db/user/pass), driven through a mounted host Docker socket
# and reached over the shared host network. Unlike the pgjdbc image there is no
# compose stack to bind-mount, so the work dir does NOT need an identical in/out
# path -- but run-in-container.sh keeps it identical anyway for simplicity and so
# Gradle caches persist across runs.
#
# Build/run: use run-in-container.sh (it builds this image and mounts the socket,
# a host work dir, and the uber-jar).

FROM eclipse-temurin:21-jdk

ARG DOCKER_CLI_VERSION=27.3.1

RUN apt-get update \
    && apt-get install -y --no-install-recommends git python3 ca-certificates curl \
    && rm -rf /var/lib/apt/lists/* \
    # Docker CLI (client only) as a static binary -- no daemon; all docker commands
    # talk to the mounted host socket.
    && curl -fsSL "https://download.docker.com/linux/static/stable/x86_64/docker-${DOCKER_CLI_VERSION}.tgz" \
        | tar -xz -C /usr/local/bin --strip-components=1 docker/docker

# The harness scripts. The compat uber-jar is mounted at run time, not baked in.
WORKDIR /harness
COPY . /harness/

# Persist Gradle/plugin downloads across runs by mounting a cache at this path.
ENV GRADLE_USER_HOME=/work/.gradle

# Args are passed straight through to run.sh, e.g.
#   <ref> --uber-jar /work/compat-uber.jar --work-dir /work
ENTRYPOINT ["/harness/run.sh"]
