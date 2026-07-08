# T12: ephemeral runner image for the pgjdbc compat suite.
#
# Packages the whole harness plus its host tools -- a JDK (pgjdbc's ./gradlew needs
# it), git (to clone the ref), python3 (the harness scripts), and the Docker CLI +
# compose plugin -- so a run's only real inputs are the pgjdbc ref and the compat
# uber-jar.
#
# Database provisioning is REUSED from pgjdbc's own docker/postgres-server compose
# stack, driven through a mounted host Docker socket. The one subtlety: that stack
# bind-mounts paths from the checkout, and those are resolved by the HOST daemon, so
# the harness work dir (which holds the checkout) must be a host-mounted volume --
# then the compose bind-mounts point at real host paths. run-in-container.sh wires
# all of that up; see it and README.md.
#
# Build/run: use run-in-container.sh (it builds this image and mounts the socket,
# a host work dir, and the uber-jar).

FROM eclipse-temurin:21-jdk

ARG DOCKER_CLI_VERSION=27.3.1
ARG COMPOSE_VERSION=v2.29.7

RUN apt-get update \
    && apt-get install -y --no-install-recommends git python3 ca-certificates curl \
    && rm -rf /var/lib/apt/lists/* \
    # Docker CLI (client only) + compose plugin as static binaries -- no daemon; all
    # docker commands talk to the mounted host socket.
    && curl -fsSL "https://download.docker.com/linux/static/stable/x86_64/docker-${DOCKER_CLI_VERSION}.tgz" \
        | tar -xz -C /usr/local/bin --strip-components=1 docker/docker \
    && mkdir -p /usr/local/lib/docker/cli-plugins \
    && curl -fsSL "https://github.com/docker/compose/releases/download/${COMPOSE_VERSION}/docker-compose-linux-x86_64" \
        -o /usr/local/lib/docker/cli-plugins/docker-compose \
    && chmod +x /usr/local/lib/docker/cli-plugins/docker-compose

# The harness scripts. The compat uber-jar is mounted at run time, not baked in.
WORKDIR /harness
COPY . /harness/

# Persist Gradle/plugin downloads across runs by mounting a cache at this path.
ENV GRADLE_USER_HOME=/work/.gradle

# Args are passed straight through to run.sh, e.g.
#   <ref> --uber-jar /work/compat-uber.jar --work-dir /work
ENTRYPOINT ["/harness/run.sh"]
