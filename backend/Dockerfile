FROM eclipse-temurin:25-jdk-noble AS build

RUN apt-get update \
    && apt-get install -y --no-install-recommends unzip \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /workspace
COPY --chmod=755 mvnw ./
COPY .mvn .mvn
COPY pom.xml ./
COPY src src
RUN --mount=type=cache,target=/root/.m2 ./mvnw --batch-mode -DskipTests package

FROM eclipse-temurin:25-jre-noble

RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=build /workspace/target/creatorhub.jar ./creatorhub.jar

USER 10001:10001
EXPOSE 8080
HEALTHCHECK --interval=10s --timeout=3s --start-period=30s \
    CMD ["curl", "--fail", "--silent", "--max-time", "2", "http://127.0.0.1:8080/api/health"]
ENTRYPOINT ["java", "-jar", "/app/creatorhub.jar"]
