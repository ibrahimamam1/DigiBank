FROM maven:3.9-eclipse-temurin-21-alpine AS builder
WORKDIR /app

COPY pom.xml checkstyle.xml ./
COPY src ./src
RUN mvn -B -q package -DskipTests -Dhttp.keepAlive=false -Dmaven.wagon.http.pool=false

FROM eclipse-temurin:21-jre-noble
WORKDIR /app

RUN apt-get update \
    && apt-get install -y --no-install-recommends wget ca-certificates \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd -r digibank \
    && useradd -r -g digibank digibank

COPY --from=builder /app/target/*.jar /app/app.jar
RUN chown -R digibank:digibank /app

USER digibank
EXPOSE 8080

ENV JAVA_TOOL_OPTIONS="-Xmx200m -Xms64m -XX:MaxMetaspaceSize=176m -XX:+UseSerialGC -XX:ReservedCodeCacheSize=40m"
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
