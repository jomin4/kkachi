# Kkachi image for the Docker two-domain test. Build context: the repo root (see compose.yaml).
# Needs kkachi-server/build/libs/kkachi-server.jar (./gradlew :kkachi-server:jar), a self-contained runnable jar.
FROM eclipse-temurin:25-jre

RUN groupadd --system kkachi \
    && useradd --system --gid kkachi --no-create-home --shell /usr/sbin/nologin kkachi \
    && mkdir -p /app /etc/kkachi /data \
    && chown kkachi:kkachi /data

COPY kkachi-server/build/libs/kkachi-server.jar /app/kkachi-server.jar

# Not root. Port 25 is allowed by the net.ipv4.ip_unprivileged_port_start=0 sysctl in compose.yaml.
USER kkachi
WORKDIR /data
EXPOSE 25 110

ENTRYPOINT ["java","-jar","/app/kkachi-server.jar","--config","/etc/kkachi/kkachi.conf"]
