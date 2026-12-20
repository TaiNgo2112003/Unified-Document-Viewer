FROM maven:3.9.12-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml .
RUN mvn -B -ntp dependency:go-offline
COPY src ./src
RUN mvn -B -ntp -DskipTests package
RUN mvn -B -ntp dependency:copy -Dartifact=org.wiremock:wiremock-standalone:3.13.1 -DoutputDirectory=/mock

FROM eclipse-temurin:21-jre
WORKDIR /app
RUN apt-get update && apt-get install -y --no-install-recommends python3-minimal \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --system app && useradd --system --gid app app
COPY --from=build /app/target/unified-document-viewer-0.1.0.jar /app/app.jar
COPY --from=build /mock/wiremock-standalone-3.13.1.jar /app/wiremock.jar
COPY mocks /app/fixtures
COPY deploy/start.py /app/start.py
RUN chown -R app:app /app
USER app
ENV PORT=10000
EXPOSE 10000
ENTRYPOINT ["python3", "/app/start.py"]
