# Sync server image, built from source. The build context is the repository root:
#   docker build -f server/Dockerfile -t mellow-sync .
# The Gradle image already contains Gradle, so the build does not depend on downloading the
# wrapper distribution (that download timed out on the first deploy). Keep the version in step
# with gradle/wrapper/gradle-wrapper.properties.
FROM gradle:8.11.1-jdk21 AS build
WORKDIR /src
COPY settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle ./gradle
COPY shared ./shared
COPY server ./server
RUN gradle --no-daemon -Pmellow.serverOnly=true :server:buildFatJar

FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /src/server/build/libs/server-all.jar /app/server.jar
ENV PORT=8080 \
    MELLOW_DB=/data/mellow.db \
    FIREBASE_PROJECT_ID=mellow-by-olyxit
VOLUME /data
EXPOSE 8080
HEALTHCHECK --interval=15s --timeout=5s --start-period=20s --retries=3 \
  CMD curl -fsS http://127.0.0.1:8080/health || exit 1
CMD ["java", "-Xmx256m", "-jar", "/app/server.jar"]
