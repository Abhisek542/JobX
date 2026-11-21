# Jobx backend — production image (Render, see production-deployment.md PR 3).
#
#   docker build -t jobx-backend jobx-backend
#   docker run -p 8080:8080 -e JOBX_DB_URL=... -e JOBX_DB_USERNAME=... ... jobx-backend

# ---- build ------------------------------------------------------------------
# The Maven image rather than ./mvnw: mvnw is checked in with CRLF line endings
# and would not run under a Linux shell.
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /src

# Dependencies first, so source-only changes reuse this layer.
COPY pom.xml .
RUN mvn -B -q dependency:go-offline

COPY src ./src
RUN mvn -B -q -DskipTests package \
 && cp target/jobx-backend-*.jar /app.jar

# ---- run --------------------------------------------------------------------
# Playwright's Java image ships a JRE plus Chromium and its system libraries.
# Its tag MUST match the `playwright` version in pom.xml — bump both together.
# Rendering is off in prod (JOBX_CRAWLER_RENDER=false) but the browser stays in
# the image so a bigger tier can switch it back on without a rebuild.
FROM mcr.microsoft.com/playwright/java:v1.63.0-noble

# Memory budget for Render Free's 512 MB, measured with `docker run --memory=512m
# --cpus=1` and Native Memory Tracking over a first fetch cycle (empty DB) of all
# 28 featured boards:
#   - native is ~210 MB and mostly fixed: metaspace ~80, C2 compiler arena ~29,
#     code cache ~28, symbols ~19, class space ~15, CDS ~14;
#   - the live heap is ~140 MB after a full GC, but a long cycle grows the heap
#     to its cap.
# With -Xmx256m and C2 on, that summed past 512 MB and the container was
# OOM-killed at board 19. Hence:
#   - TieredStopAtLevel=1: C1 only, no C2 arena, roughly half the code cache.
#     The app is IO-bound on a fraction of a CPU, so peak JIT speed doesn't matter;
#   - Xmx224m: ~1.6x the live set;
#   - MALLOC_ARENA_MAX=2: glibc otherwise keeps up to 8 malloc arenas per core;
#   - ExitOnOutOfMemoryError: a heap OOM exits, so Render restarts the service
#     instead of leaving a wedged JVM serving errors.
# Re-measure the same way before changing any of these.
ENV SPRING_PROFILES_ACTIVE=prod \
    PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=1 \
    MALLOC_ARENA_MAX=2 \
    JAVA_TOOL_OPTIONS="-Xmx224m -Xss512k -XX:MaxMetaspaceSize=128m -XX:ReservedCodeCacheSize=48m -XX:MaxDirectMemorySize=64m -XX:TieredStopAtLevel=1 -XX:+UseSerialGC -XX:+ExitOnOutOfMemoryError"

WORKDIR /app
COPY --from=build --chown=pwuser:pwuser /app.jar /app/app.jar

# pwuser is the image's built-in non-root user.
USER pwuser

EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
