# syntax=docker/dockerfile:1
FROM node:22-bookworm-slim AS web-build
WORKDIR /build/web
COPY MyProjectManagerWeb/package.json MyProjectManagerWeb/package-lock.json ./
RUN --mount=type=cache,target=/root/.npm npm ci
COPY MyProjectManagerWeb/ ./
RUN npm run build

FROM maven:3.9.9-eclipse-temurin-21 AS backend-build
WORKDIR /build/backend
COPY MyProjectManagerService/pom.xml MyProjectManagerService/checkstyle.xml ./
COPY MyProjectManagerService/src/ ./src/
COPY --from=web-build /build/web/dist/ ./src/main/resources/static/
RUN --mount=type=cache,target=/root/.m2 mvn -B -ntp verify checkstyle:check

FROM eclipse-temurin:21-jre-jammy AS runtime
RUN apt-get update && apt-get install -y --no-install-recommends curl && apt-get clean \
    && groupadd --system --gid 10001 finance \
    && useradd --system --uid 10001 --gid finance --home /app finance \
    && mkdir -p /app /data && chown finance:finance /app /data
WORKDIR /app
COPY --from=backend-build --chown=finance:finance /build/backend/target/my-project-manager-service-1.0.0.jar ./application.jar
ENV APP_DATA_DIR=/data
USER 10001:10001
VOLUME ["/data"]
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --retries=3 CMD curl --fail --silent http://127.0.0.1:8080/api/auth/session > /dev/null || exit 1
ENTRYPOINT ["java","-XX:MaxRAMPercentage=75.0","-jar","/app/application.jar"]
