# Server images (D-0046, D-0128, D-0139): one stage per platform, and Geyser's (D-0286), over a shared base.
# images/docker-bake.json, generated from contracts/runtime-profiles.yaml, picks the stage and passes the pinned jar and
# JVM flags.

# Temurin's JRE on Ubuntu; its shell runs the entrypoint (D-0128). Ubuntu's fixes come sooner than a new base image does.
FROM eclipse-temurin:25.0.5.1_2-jre-noble@sha256:e1f573688f5faf6da5726c0edc3a52bfd8b160f512532ba3aa5a37a79d5c9ffb AS java
RUN apt-get update && apt-get upgrade --yes --no-install-recommends && rm -rf /var/lib/apt/lists/*

# The pinned jar. Servers that are installed from it get a stage of their own, so no image carries what is only needed for that.
FROM java AS download
ARG SERVER_URL
ARG SERVER_SHA256
# WORKDIR creates the directory; ADD would give it the jar's mode, leaving it unreadable for the server's user.
WORKDIR /opt/ogcloud/server
ADD --chmod=0644 --checksum=sha256:${SERVER_SHA256} ${SERVER_URL} server.jar
ARG SERVER_NAME
ARG SERVER_VERSION
ARG SERVER_SOURCE
ARG SERVER_LICENSE

# Lists the software in a server's folder with its licences, and fails when one is missing (D-0360).
FROM scratch AS notices
ARG TARGETARCH
COPY --from=artifacts linux-${TARGETARCH}/notices /notices

FROM java AS base
ARG SERVER_SOURCE
ARG SERVER_LICENSE
ARG JVM_FLAGS
COPY --chmod=0755 start.sh /opt/ogcloud/start.sh
COPY --from=artifacts LICENSE /licenses/
# The image says where the platform's exact source is, under the license the catalog names (D-0046). /data belongs
# to the server's user (uid 1000, as the controller's pods run) for runs without a mounted volume.
RUN printf '%s\n' \
      "This image contains a server built from ${SERVER_SOURCE}," \
      "licensed under ${SERVER_LICENSE}. Its complete corresponding source is at that address, and that of the" \
      "other software in this image where THIRD-PARTY.txt says; if any ever becomes unavailable there, ask the" \
      "OgCloud maintainers for a copy at https://github.com/Jevzo/ogcloud/issues." > /licenses/SOURCE.txt \
 && install -d -o 1000 -g 1000 /data
ENV DEFAULT_JVM_FLAGS="${JVM_FLAGS}"
# Netty takes its buffers from malloc; without a fixed threshold glibc raises it and keeps what Netty frees (D-0282).
ENV MALLOC_MMAP_THRESHOLD_=131072
WORKDIR /data
EXPOSE 25565
ENTRYPOINT ["/opt/ogcloud/start.sh"]

FROM download AS paper-server
# Paperclip fetches Mojang's server and patches it here, once, so pods never reach Mojang (D-0139).
RUN java -Dpaperclip.patchonly=true -DbundlerRepoDir=/opt/ogcloud/server -jar server.jar
# Mojang's server stays in cache/, since Paperclip does not start without it.
RUN --mount=from=notices,target=/tools /tools/notices -separate -jars . \
      -software "${SERVER_NAME}|${SERVER_VERSION}|${SERVER_LICENSE}|${SERVER_SOURCE}|server.jar,versions/*/*.jar" \
      -software "Minecraft|${SERVER_VERSION}|Minecraft-EULA||cache/*.jar" /THIRD-PARTY.txt

FROM base AS paper
COPY --from=paper-server /THIRD-PARTY.txt /licenses/
COPY --from=paper-server /opt/ogcloud/server /opt/ogcloud/server
ENV SERVER_ARGS="-DbundlerRepoDir=/opt/ogcloud/server -jar /opt/ogcloud/server/server.jar --nogui"
USER 1000:1000

# A server that is one jar.
FROM download AS single-server
RUN --mount=from=notices,target=/tools /tools/notices -separate -jars . \
      -software "${SERVER_NAME}|${SERVER_VERSION}|${SERVER_LICENSE}|${SERVER_SOURCE}|server.jar" /THIRD-PARTY.txt

FROM download AS pandaspigot-server
# PandaSpigot's older paperclip patches into cache/; the patched jar runs on its own, so only it is kept.
RUN java -Dpaperclip.patchonly=true -jar server.jar \
 && mv cache/patched_*.jar server.jar \
 && rm -r cache
RUN --mount=from=notices,target=/tools /tools/notices -separate -jars . \
      -software "${SERVER_NAME}|${SERVER_VERSION}|${SERVER_LICENSE}|${SERVER_SOURCE}|server.jar" /THIRD-PARTY.txt

FROM base AS pandaspigot
COPY --from=pandaspigot-server /THIRD-PARTY.txt /licenses/
COPY --from=pandaspigot-server /opt/ogcloud/server /opt/ogcloud/server
ENV SERVER_ARGS="-jar /opt/ogcloud/server/server.jar nogui"
USER 1000:1000

FROM base AS velocity
COPY --from=single-server /THIRD-PARTY.txt /licenses/
COPY --from=single-server /opt/ogcloud/server /opt/ogcloud/server
ENV SERVER_ARGS="-jar /opt/ogcloud/server/server.jar"
USER 1000:1000

FROM download AS fabric-server
ARG LOADER_VERSION
ARG MINECRAFT_VERSION
# Fabric's installer fetches Mojang's server and the loader's libraries here, and the server's bundler unpacks its
# own libraries next to them, once, so pods never download (D-0139). The pinned download is the installer.
RUN mv server.jar fabric-installer.jar \
 && java -jar fabric-installer.jar server -mcversion "${MINECRAFT_VERSION}" -loader "${LOADER_VERSION}" \
      -downloadMinecraft -dir /opt/ogcloud/server \
 && rm fabric-installer.jar \
 && java -DbundlerRepoDir=/opt/ogcloud/server -jar server.jar --help > /dev/null
RUN --mount=from=notices,target=/tools /tools/notices -separate -jars . \
      -software "${SERVER_NAME}|${LOADER_VERSION}|${SERVER_LICENSE}|${SERVER_SOURCE}|fabric-server-launch.jar" \
      -software "Minecraft|${MINECRAFT_VERSION}|Minecraft-EULA||server.jar,versions/*/*.jar" /THIRD-PARTY.txt

FROM base AS fabric
COPY --from=fabric-server /THIRD-PARTY.txt /licenses/
COPY --from=fabric-server /opt/ogcloud/server /opt/ogcloud/server
ENV SERVER_ARGS="-DbundlerRepoDir=/opt/ogcloud/server -Dfabric.gameJarPath=/opt/ogcloud/server/server.jar -jar /opt/ogcloud/server/fabric-server-launch.jar nogui"
USER 1000:1000

FROM download AS neoforge-server
ARG LOADER_VERSION
ARG MINECRAFT_SERVER_URL
ARG MINECRAFT_SERVER_SHA256
# NeoForge's installer gets Mojang's pinned server jar (its own download times out on slow links) and installs Minecraft
# and its libraries here, once, so pods never download (D-0139). Its argument file names them relative to this
# directory, so it is rewritten for a server running in /data.
ADD --checksum=sha256:${MINECRAFT_SERVER_SHA256} ${MINECRAFT_SERVER_URL} minecraft-server.jar
RUN mv server.jar neoforge-installer.jar \
 && java -jar neoforge-installer.jar --install-server /opt/ogcloud/server --server-jar minecraft-server.jar \
 && rm -f neoforge-installer.jar neoforge-installer.jar.log minecraft-server.jar server.jar run.sh run.bat user_jvm_args.txt \
 && sed -e 's#-DlibraryDirectory=libraries#-DlibraryDirectory=/opt/ogcloud/server/libraries#' \
        -e 's#\(^\|[ :]\)libraries/#\1/opt/ogcloud/server/libraries/#g' \
        "libraries/net/neoforged/neoforge/${LOADER_VERSION}/unix_args.txt" > unix_args.txt
RUN --mount=from=notices,target=/tools /tools/notices -separate -jars . \
      -software "${SERVER_NAME}|${LOADER_VERSION}|${SERVER_LICENSE}|${SERVER_SOURCE}|libraries/net/neoforged/neoforge/*/*.jar" \
      /THIRD-PARTY.txt

FROM base AS neoforge
COPY --from=neoforge-server /THIRD-PARTY.txt /licenses/
COPY --from=neoforge-server /opt/ogcloud/server /opt/ogcloud/server
ENV SERVER_ARGS="@/opt/ogcloud/server/unix_args.txt nogui"
USER 1000:1000

# The way in for Bedrock players (D-0286); the chart starts it, not the controller, and mounts a network's own Geyser build
# over the server directory (D-0284). Below 2 GB the JVM would choose the serial collector and its long pauses.
FROM base AS geyser
COPY --from=single-server /THIRD-PARTY.txt /licenses/
COPY --from=single-server /opt/ogcloud/server /opt/ogcloud/server
# Out of heap, Geyser would run on with some of its threads gone; the pod's restart is faster.
ENV DEFAULT_JVM_FLAGS="-XX:+UseG1GC -XX:MaxGCPauseMillis=50 -XX:+ExitOnOutOfMemoryError --enable-native-access=ALL-UNNAMED"
ENV SERVER_ARGS="-jar /opt/ogcloud/server/server.jar --nogui"
EXPOSE 19132/tcp 19133/udp
USER 1000:1000
