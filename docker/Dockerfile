# Kkachi image for the Docker two-domain test. Build context: the repo root (see compose.yaml).
# Needs kkachi-server/build/libs/kkachi-server.jar (./gradlew :kkachi-server:jar), a self-contained runnable jar.
FROM eclipse-temurin:25-jre

RUN groupadd --system kkachi \
    && useradd --system --gid kkachi --no-create-home --shell /usr/sbin/nologin kkachi \
    && mkdir -p /app /etc/kkachi /data \
    && chown kkachi:kkachi /data

COPY kkachi-server/build/libs/kkachi-server.jar /app/kkachi-server.jar

# Self-signed TLS keystore for the submission port (Docker test only, spec 10.1). a and b share this
# image, so the certificate names both hosts. It lives in /app/tls, not /etc/kkachi: /etc/kkachi is a
# read-only bind mount of docker/a or docker/b and would hide anything the image put there.
# The password kkachi-docker-test exists only in docker/ (this file and docker/a|b/kkachi.conf).
RUN mkdir -p /app/tls \
    && keytool -genkeypair -alias kkachi -keyalg EC -groupname secp256r1 -dname "CN=mx.a.test" \
        -ext san=dns:mx.a.test,dns:mx.b.test -validity 3650 -storetype PKCS12 \
        -keystore /app/tls/kkachi.p12 -storepass kkachi-docker-test -keypass kkachi-docker-test \
    && chown -R kkachi:kkachi /app/tls

# Not root. Port 25 is allowed by the net.ipv4.ip_unprivileged_port_start=0 sysctl in compose.yaml.
USER kkachi
WORKDIR /data
EXPOSE 25 110 587

ENTRYPOINT ["java","-jar","/app/kkachi-server.jar","--config","/etc/kkachi/kkachi.conf"]
