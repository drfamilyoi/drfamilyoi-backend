# Render has no native Java runtime, so the service deploys from this file.
FROM eclipse-temurin:21-jdk AS build
WORKDIR /app
COPY . .
# mvnw is checked in without the exec bit.
RUN sh mvnw -q -B -DskipTests package

FROM eclipse-temurin:21-jre
COPY --from=build /app/target/drfamilyoi-1.0.0.jar /app.jar
# Render free has 512 MB. The JVM's default heap cap is 25% of that.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app.jar"]
