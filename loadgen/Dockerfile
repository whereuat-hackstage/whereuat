# syntax=docker/dockerfile:1

FROM eclipse-temurin:25-jdk AS build
WORKDIR /workspace
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
RUN --mount=type=cache,target=/root/.m2 sh ./mvnw -B -q dependency:go-offline
COPY src/ src/
RUN --mount=type=cache,target=/root/.m2 sh ./mvnw -B -q -DskipTests package && cp target/loadgen-*.jar loadgen.jar

FROM eclipse-temurin:25-jre
RUN useradd --system --uid 10001 --no-create-home whereuat
WORKDIR /app
COPY --from=build /workspace/loadgen.jar ./
USER 10001
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
ENTRYPOINT ["java", "-jar", "loadgen.jar"]
CMD ["seed"]
