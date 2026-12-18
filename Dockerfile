FROM eclipse-temurin:21-jdk AS build
WORKDIR /workspace
# Keep the wrapper on its checksum-pinned ZIP distribution.
RUN apt-get update && apt-get install -y --no-install-recommends unzip \
    && rm -rf /var/lib/apt/lists/*
COPY mvnw pom.xml ./
COPY .mvn/wrapper/maven-wrapper.properties .mvn/wrapper/
RUN sh mvnw -B --version
COPY src/main/ src/main/
RUN sh mvnw -B -DskipTests package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /workspace/target/claim-coverage-validator-*.jar /app/service.jar
USER 10001:10001
ENV CLAIM_REVIEW_MODE=off
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/service.jar", "--server.address=0.0.0.0"]
