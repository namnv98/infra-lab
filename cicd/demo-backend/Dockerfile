# syntax=docker/dockerfile:1
# test → build → runtime. settings.xml (Nexus) truyền qua BuildKit secret "maven_settings", không nằm trong image.
FROM maven:3.9-eclipse-temurin-21 AS test
WORKDIR /src
COPY pom.xml .
COPY src ./src
RUN --mount=type=secret,id=maven_settings,target=/root/.m2/settings.xml \
    --mount=type=cache,target=/root/.m2/repository \
    mvn -B -ntp -U verify
# Tách jar theo layer (thư viện ít đổi / code hay đổi) → mỗi build chỉ đổi layer code nhỏ, push / kéo image nhanh
RUN java -Djarmode=tools -jar target/demo-backend.jar extract --layers --destination /extracted

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=test /extracted/dependencies/ ./
COPY --from=test /extracted/spring-boot-loader/ ./
COPY --from=test /extracted/snapshot-dependencies/ ./
COPY --from=test /extracted/application/ ./
# CDS: chạy thử tới lúc context sẵn sàng rồi thoát, lưu class đã nạp → khởi động thật nhanh hơn
RUN java -XX:ArchiveClassesAtExit=app.jsa -Dspring.context.exit=onRefresh -jar demo-backend.jar
ARG VERSION=dev
ENV APP_VERSION=${VERSION}
EXPOSE 8080
USER 10001:10001
ENTRYPOINT ["java", "-XX:SharedArchiveFile=app.jsa", "-XX:MaxRAMPercentage=75", "-jar", "/app/demo-backend.jar"]
