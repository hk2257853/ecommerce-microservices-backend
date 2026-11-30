# Build from repo root so :common and Gradle wrapper are included:
#   docker build -f orders-service/Dockerfile -t orders-service:latest .

FROM eclipse-temurin:17-jdk-alpine AS builder
WORKDIR /workspace

COPY gradlew settings.gradle ./
COPY gradle gradle
COPY common/build.gradle common/build.gradle
COPY orders-service/build.gradle orders-service/build.gradle
COPY notification-service/build.gradle notification-service/build.gradle

# Normalize CRLF line endings and cache Gradle wrapper distro before copying source
RUN sed -i 's/\r$//' gradlew && chmod +x gradlew && ./gradlew --version --no-daemon

COPY common/src common/src
COPY orders-service/src orders-service/src

RUN ./gradlew :orders-service:bootJar --no-daemon -x test \
    && rm -f orders-service/build/libs/*-plain.jar \
    && cp orders-service/build/libs/*.jar /workspace/app.jar

FROM eclipse-temurin:17-jre-alpine AS runtime
WORKDIR /app

RUN addgroup -g 10001 -S app && adduser -u 10001 -S app -G app \
    && mkdir -p /app/logs && chown -R 10001:10001 /app
COPY --from=builder --chown=10001:10001 /workspace/app.jar /app/app.jar

USER 10001:10001
EXPOSE 8080

# Cap JVM heap to container limits and use exec so PID 1 receives SIGTERM directly
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -XX:InitialRAMPercentage=50.0 -Djava.security.egd=file:/dev/./urandom"
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
