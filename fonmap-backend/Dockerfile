# Stage 1: Dependency cache & build
FROM maven:3.9.6-eclipse-temurin-21-alpine AS builder

WORKDIR /build

COPY pom.xml .
COPY fonmap-domain/pom.xml fonmap-domain/
COPY fonmap-infrastructure/pom.xml fonmap-infrastructure/
COPY fonmap-application/pom.xml fonmap-application/
COPY fonmap-api/pom.xml fonmap-api/

RUN mvn dependency:go-offline -B

COPY fonmap-domain/src fonmap-domain/src
COPY fonmap-infrastructure/src fonmap-infrastructure/src
COPY fonmap-application/src fonmap-application/src
COPY fonmap-api/src fonmap-api/src

RUN mvn clean package -DskipTests -B

# Stage 2: Minimal non-root runtime
FROM eclipse-temurin:21-jre-alpine

WORKDIR /app

RUN addgroup -S fonmap && adduser -S fonmap -G fonmap

COPY --from=builder /build/fonmap-api/target/fonmap-api-1.0.0-SNAPSHOT.jar /app/app.jar
RUN chown fonmap:fonmap /app/app.jar

USER fonmap

EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --start-period=40s --retries=3 \
  CMD wget -qO- http://localhost:8080/actuator/health || exit 1

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
