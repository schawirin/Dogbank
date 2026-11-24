FROM docker.io/library/maven:3.9.7-eclipse-temurin-21 AS build
ARG MODULE
WORKDIR /src
COPY instrumented/docker/dogbank/${MODULE}/pom.xml pom.xml
COPY instrumented/docker/dogbank/${MODULE}/src src
RUN mvn -B -q package -DskipTests

FROM docker.io/library/eclipse-temurin:21-jre-jammy
WORKDIR /app
RUN groupadd -r app && useradd -r -g app app
COPY --from=build /src/target/*.jar /app/app.jar
USER app
ENV JAVA_OPTS="-Xms512m -Xmx512m -XX:+UseG1GC --add-exports=java.base/sun.nio.ch=ALL-UNNAMED --add-opens=java.base/java.lang=ALL-UNNAMED --add-opens=java.base/java.lang.reflect=ALL-UNNAMED --add-opens=java.base/java.nio=ALL-UNNAMED --add-exports=java.base/jdk.internal.ref=ALL-UNNAMED"
ENTRYPOINT ["sh", "-c", "exec java ${JAVA_AGENT_OPT:-} $JAVA_OPTS -jar /app/app.jar"]
