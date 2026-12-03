FROM maven:3.9-eclipse-temurin-21 AS coordinator-build
WORKDIR /workspace
COPY contracts/ contracts/
COPY distributed/coordinator/pom.xml distributed/coordinator/pom.xml
COPY distributed/coordinator/src/ distributed/coordinator/src/
RUN mvn -B -ntp -f distributed/coordinator/pom.xml package

FROM eclipse-temurin:21-jre AS coordinator
WORKDIR /app
COPY --from=coordinator-build /workspace/distributed/coordinator/target/coordinator.jar /app/coordinator.jar
EXPOSE 50051
ENTRYPOINT ["java", "-jar", "/app/coordinator.jar"]
