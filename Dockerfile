FROM eclipse-temurin:17-jdk AS builder
WORKDIR /app

COPY gradlew build.gradle settings.gradle ./
COPY gradle/wrapper/ gradle/wrapper/
COPY src/main/ src/main/

RUN chmod +x gradlew \
    && ./gradlew bootJar --no-daemon \
    && cp build/libs/*.jar /app/app.jar

FROM eclipse-temurin:17-jre
WORKDIR /app

RUN useradd --create-home --shell /usr/sbin/nologin spring
COPY --from=builder --chown=spring:spring /app/app.jar app.jar
USER spring

ENV SERVER_PORT=8080
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
