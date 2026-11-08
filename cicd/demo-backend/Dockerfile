# syntax=docker/dockerfile:1
# test → build → runtime. settings.xml (Nexus) truyền qua BuildKit secret "maven_settings", không nằm trong image.
FROM maven:3.9-eclipse-temurin-21 AS test
WORKDIR /src
COPY pom.xml .
COPY src ./src
RUN --mount=type=secret,id=maven_settings,target=/root/.m2/settings.xml \
    --mount=type=cache,target=/root/.m2/repository \
    mvn -B -ntp -U verify

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=test /src/target/demo-backend.jar app.jar
ARG VERSION=dev
ENV APP_VERSION=${VERSION}
EXPOSE 8080
USER 10001:10001
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
