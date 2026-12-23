# syntax=docker/dockerfile:1
# --- Build stage --------------------------------------------------------------------------------------------
FROM maven:3.10-eclipse-temurin-21 AS build
WORKDIR /build
# Optional Maven profiles, e.g. MAVEN_PROFILES=gemini for the Google GenAI integration.
ARG MAVEN_PROFILES=
COPY pom.xml .
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -ntp dependency:go-offline ${MAVEN_PROFILES:+-P$MAVEN_PROFILES}
COPY src ./src
# Tests need Docker (Testcontainers) and run on the host with `mvn verify`; the image build only packages.
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -ntp package -DskipTests ${MAVEN_PROFILES:+-P$MAVEN_PROFILES} \
    && cp target/documind-backend-*.jar /build/app.jar

# --- Runtime stage ------------------------------------------------------------------------------------------
FROM eclipse-temurin:21-jre-noble
RUN groupadd --system documind \
    && useradd --system --gid documind --home-dir /app --shell /usr/sbin/nologin documind \
    && mkdir -p /app /data/documents \
    && chown -R documind:documind /app /data/documents
WORKDIR /app
COPY --from=build --chown=documind:documind /build/app.jar /app/app.jar
USER documind
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
