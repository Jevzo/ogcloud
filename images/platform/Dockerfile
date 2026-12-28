# Platform images (D-0128): thin layers over the artifacts `mise run images:build` stages in build/images with the
# toolchains mise pins, so no build tool version lives here. images/docker-bake.hcl picks the stage per image.

# Spring Boot services, unpacked into Spring's layers so unchanged dependencies are shared between versions.
FROM gcr.io/distroless/java25-debian13@sha256:954d156a5bc4f3a7ccd53b2e07cb7b246f50a0ccd77713a7fb735e8d86432815 AS spring
ARG SERVICE
WORKDIR /app
COPY --from=artifacts ${SERVICE}/dependencies/ ./
COPY --from=artifacts ${SERVICE}/spring-boot-loader/ ./
COPY --from=artifacts ${SERVICE}/snapshot-dependencies/ ./
COPY --from=artifacts ${SERVICE}/application/ ./
# OgCloud's own licence, and those of all software of others in the image (D-0360).
COPY --from=artifacts LICENSE notices/${SERVICE}/ /licenses/
USER 1000:1000
# As in the server images: glibc hands the network buffers Netty frees back to the system (D-0282).
ENV MALLOC_MMAP_THRESHOLD_=131072
# Beside its heap a service takes 450 to 700 MB (measured on the test server), so half of its 1.5 GiB stays free of it.
# Out of heap, it would run on with some of its threads dead; Kubernetes starts a fresh one instead.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=50", "-XX:+ExitOnOutOfMemoryError", "org.springframework.boot.loader.launch.JarLauncher"]

FROM spring AS api
# The branded login pages the API serves (D-0212), built from apps/web.
COPY --from=artifacts login/ /app/login/

FROM spring AS controller
# OgCloud's own plugins, which the controller puts into the runtime bundles (D-0079).
COPY --from=artifacts plugins/ /opt/ogcloud/plugins/

FROM gcr.io/distroless/static-debian13@sha256:4c2cd1dee442c9a99924a378c7c126fac8fef14771579ef567c3f2bdd7a5122a AS static

# Go services: static binaries on distroless static (D-0128).
FROM static AS go
ARG BINARY
ARG TARGETARCH
COPY --from=artifacts linux-${TARGETARCH}/${BINARY} /app/service
COPY --from=artifacts LICENSE notices/${BINARY}/ /licenses/
USER 1000:1000
ENTRYPOINT ["/app/service"]

# Caddy's image grants its binary a file capability, which a pod that drops every capability cannot execute; a plain
# copy leaves the capability behind.
FROM caddy:2.11.9@sha256:0c2243efcf437ab7f7a978f1027fcf0d4f9be8a75df27b1b3fbc5dbe0ffa8cf0 AS caddy-image
RUN cp /usr/bin/caddy /tmp/caddy

FROM scratch AS caddy
COPY --from=caddy-image /tmp/caddy /caddy

# The dashboard (D-0214): Caddy's static binary on distroless static, serving the web app's build.
FROM static AS web
COPY --from=caddy /caddy /usr/bin/caddy
COPY web/Caddyfile /etc/caddy/Caddyfile
COPY --from=artifacts web/ /srv/
COPY --from=artifacts LICENSE notices/web/ /licenses/
# Caddy wants somewhere to write even with nothing to keep; the root filesystem is read-only, /tmp is not.
ENV XDG_CONFIG_HOME=/tmp/caddy XDG_DATA_HOME=/tmp/caddy
USER 1000:1000
ENTRYPOINT ["/usr/bin/caddy", "run", "--config", "/etc/caddy/Caddyfile", "--adapter", "caddyfile"]
