# DocFetcher server edition. Builds the program from source, so nothing but
# Docker is needed on the host:
#
#   docker build -t docfetcher-server .
#   docker run -p 28835:28835 \
#       -v /srv/docfetcher-data:/data \
#       -v /srv/documents:/documents:ro \
#       -e DOCFETCHER_AUTO_INDEX=/documents \
#       docfetcher-server
#
# /data holds the Lucene indexes (the same ".../DocFetcher" data directory the
# desktop app uses) and, optionally, conf/program-conf.txt. See
# docker-compose.yml for the environment variables.

FROM eclipse-temurin:21-jdk AS build
RUN apt-get update \
 && apt-get install -y --no-install-recommends python3 \
 && rm -rf /var/lib/apt/lists/*
WORKDIR /src
COPY build.py build_lib.py current-version.txt ./
COPY lib/ lib/
COPY dist/ dist/
COPY src/ src/
# The build script doesn't fail on every compiler error, hence the check.
RUN python3 build.py server \
 && test -f build/classes/net/sourceforge/docfetcher/server/Main.class \
 && printf 'WebServerHost = 0.0.0.0\n' > build/docfetcher-server/server-conf.txt

FROM eclipse-temurin:21-jre

LABEL org.opencontainers.image.title="DocFetcher Server" \
      org.opencontainers.image.source="https://docfetcher.sourceforge.io"

# AppUtil.getAppDataDir() honours DOCFETCHER_HOME; indexes live directly under it.
# The UTF-8 locale lets the JVM read non-ASCII file/folder names (sun.jnu.encoding).
ENV DOCFETCHER_HOME=/data \
    LANG=C.UTF-8 \
    LC_ALL=C.UTF-8

WORKDIR /opt/docfetcher
COPY --from=build /src/build/docfetcher-server/ ./

EXPOSE 28835
VOLUME ["/data"]

HEALTHCHECK --interval=30s --timeout=5s --start-period=60s \
    CMD curl -fsS http://127.0.0.1:28835/api/health || exit 1

ENTRYPOINT ["sh", "/opt/docfetcher/docfetcher-server.sh"]
