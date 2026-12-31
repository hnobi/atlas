# The release image: the browser app and the server in one jar, on a Java runtime. It holds no sample data and no
# settings. Build it from the repository folder: docker build -f infra/Dockerfile -t atlas .
# The first two stages make files that are the same for every processor, so they run on that of the builder.
FROM --platform=$BUILDPLATFORM node:22.22.0-alpine@sha256:e4bf2a82ad0a4037d28035ae71529873c069b13eb0455466ae0bc13363826e34 AS web
WORKDIR /src/frontend
COPY frontend/package.json frontend/package-lock.json ./
RUN --mount=type=cache,target=/root/.npm npm ci --no-audit --no-fund
COPY frontend/ ./
RUN npm run build

FROM --platform=$BUILDPLATFORM eclipse-temurin:21-jdk-alpine@sha256:c07bb82e004a166b5d3d63b84ad70e2e822f228505e2e0c0b8dfdc2890d22f13 AS jar
WORKDIR /src/backend
COPY backend/ ./
COPY --from=web /src/frontend/dist /src/frontend/dist
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -q package -Dmaven.test.skip=true

FROM eclipse-temurin:21-jre-alpine@sha256:5d7689f47d670aca766b9503a70bccc2d73b4eb9221ae8f714ae958313c4ce70
# Fixes reach Alpine before they reach the image above. That one also brings tools for its own making.
RUN apk upgrade --no-cache && apk del --no-cache gnupg openssl
COPY --from=jar /src/backend/target/atlas.jar /opt/atlas.jar
COPY infra/atlas.sh /usr/local/bin/atlas
USER 10001:10001
ENTRYPOINT ["atlas"]
CMD ["serve"]
