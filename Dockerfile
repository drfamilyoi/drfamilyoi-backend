# Render has no native Java runtime, so the service deploys from this file.
# Maven comes from the image, not mvnw, and dependencies from Google's mirror of
# Maven Central: from 23/11/2026 Render's builders fail to fetch from
# repo.maven.apache.org (mvnw's wget dies in 0.2 s; same commit built on 21/11).
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /app
COPY . .
RUN printf '<settings><mirrors><mirror><id>google</id><mirrorOf>central</mirrorOf><url>https://maven-central-asia.storage-download.googleapis.com/maven2/</url></mirror></mirrors></settings>' > /tmp/settings.xml \
 && mvn -q -B -s /tmp/settings.xml -DskipTests package

FROM eclipse-temurin:21-jre
COPY --from=build /app/target/drfamilyoi-1.0.0.jar /app.jar
# Render free has 512 MB. The JVM's default heap cap is 25% of that.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app.jar"]
