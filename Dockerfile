FROM eclipse-temurin:25-jdk AS build
WORKDIR /app
COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN ./mvnw -q dependency:go-offline
COPY src src
RUN ./mvnw -q -DskipTests package
# Run from the extracted layout, not the fat jar: liquibase-mongodb reads its own version file through a jar URL,
# which Boot's nested-jar loader rejects ("nestedEntryName must not be empty") → migrations fail at startup.
# Extracted, every library is a plain jar on the Class-Path. --layers splits it so stable layers cache.
RUN mv target/*.jar app.jar \
    && java -Djarmode=tools -jar app.jar extract --layers --destination extracted

FROM eclipse-temurin:25-jre
RUN useradd --system --uid 1001 app
USER 1001
WORKDIR /app
# Least to most often changed, so a code-only change rebuilds just the last layer.
COPY --from=build /app/extracted/dependencies/ ./
COPY --from=build /app/extracted/spring-boot-loader/ ./
COPY --from=build /app/extracted/snapshot-dependencies/ ./
COPY --from=build /app/extracted/application/ ./
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
