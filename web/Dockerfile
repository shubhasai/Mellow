# Web app image, built from source. The build context is the repository root:
#   docker build -f web/Dockerfile -t mellow-web .
# web/Dockerfile.dockerignore replaces the root .dockerignore for this build (the root one leaves
# out composeApp, which the sync server does not need and this image is made of).
# Keep the Gradle version in step with gradle/wrapper/gradle-wrapper.properties.
FROM gradle:8.11.1-jdk21 AS build
# The Node.js that the Kotlin plugin downloads for the Wasm build links against libatomic, which
# the Gradle image does not include (the build stops at kotlinWasmNpmInstall on arm64 without it).
RUN apt-get update \
    && apt-get install -y --no-install-recommends libatomic1 \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /src
COPY settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle ./gradle
COPY shared ./shared
COPY server ./server
COPY composeApp ./composeApp
RUN gradle --no-daemon :composeApp:wasmJsBrowserDistribution

FROM nginx:1.27-alpine
COPY web/nginx.conf /etc/nginx/conf.d/default.conf
COPY web/40-firebase-config.sh /docker-entrypoint.d/40-firebase-config.sh
RUN chmod +x /docker-entrypoint.d/40-firebase-config.sh
COPY --from=build /src/composeApp/build/dist/wasmJs/productionExecutable /usr/share/nginx/html
# The source map is 1.7 MB and exposes the build's file layout; the example config is a template.
RUN rm -f /usr/share/nginx/html/composeApp.js.map /usr/share/nginx/html/firebase-config.js.example
EXPOSE 80
HEALTHCHECK --interval=15s --timeout=5s --start-period=10s --retries=3 \
  CMD wget -q -O /dev/null http://127.0.0.1/health || exit 1
