FROM maven:3.9-eclipse-temurin-21 AS participant-build
WORKDIR /workspace
COPY contracts/ contracts/
COPY distributed/participants/java/pom.xml distributed/participants/java/pom.xml
COPY distributed/participants/java/src/ distributed/participants/java/src/
RUN mvn -B -ntp -f distributed/participants/java/pom.xml package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=participant-build /workspace/distributed/participants/java/target/participant.jar /app/participant.jar
ENTRYPOINT ["java", "-jar", "/app/participant.jar"]
