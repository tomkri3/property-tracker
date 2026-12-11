# FROZEN after wave 0 (package 0A). Changes go through a CCR, see docs/CONTRACTS.md.

# --- build: the local Gradle image (no wrapper download inside Docker) ----------------------
FROM gradle:9.8.0-jdk25-alpine AS build
ENV GRADLE_USER_HOME=/home/gradle/.gradle
WORKDIR /workspace
COPY settings.gradle.kts build.gradle.kts gradle.properties ./
COPY src/main ./src/main
RUN --mount=type=cache,id=property-tracker-gradle,target=/home/gradle/.gradle \
    gradle bootJar -x test --no-daemon --console=plain

# --- runtime ----------------------------------------------------------------------------------
FROM eclipse-temurin:25-jre
RUN groupadd --system --gid 10001 tracker \
 && useradd --system --uid 10001 --gid tracker --home-dir /app --shell /usr/sbin/nologin tracker
WORKDIR /app
COPY --from=build /workspace/build/libs/property-tracker.jar /app/property-tracker.jar
USER tracker
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-XX:+ExitOnOutOfMemoryError", "-jar", "/app/property-tracker.jar"]
