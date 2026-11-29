FROM maven:3.9.12-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src ./src
RUN mvn -B -q -DskipTests package

FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S dispatch && adduser -S -G dispatch dispatch
WORKDIR /app
COPY --from=build /build/target/dispatch-0.1.0.jar /app/dispatch.jar
USER dispatch
EXPOSE 8080 9091
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-Djava.awt.headless=true", "-jar", "/app/dispatch.jar"]
