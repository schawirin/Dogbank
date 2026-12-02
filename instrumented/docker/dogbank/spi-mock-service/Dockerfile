# Mock da rede PIX: SPI e DICT (Banco Central) e um PSP recebedor.
# A mesma imagem roda em papéis diferentes no compose; o papel é dado pela URL chamada
# e pelo nome do serviço (DD_SERVICE / OTEL_SERVICE_NAME).
FROM maven:3.9-eclipse-temurin-21 AS builder

WORKDIR /app
COPY pom.xml .
COPY src ./src

RUN mvn clean package -DskipTests

# Runtime stage
FROM eclipse-temurin:21-jre-alpine

WORKDIR /app

# Dois agentes, com versões fixas. A variável TRACER escolhe qual carregar:
#   TRACER=datadog (padrão)  → SDK do Datadog (mesma versão montada nos outros serviços)
#   TRACER=otel              → agente Java do OpenTelemetry (spans vão para o Collector)
ADD https://repo1.maven.org/maven2/com/datadoghq/dd-java-agent/1.49.0/dd-java-agent-1.49.0.jar /app/dd-java-agent.jar
ADD https://repo1.maven.org/maven2/io/opentelemetry/javaagent/opentelemetry-javaagent/2.10.0/opentelemetry-javaagent-2.10.0.jar /app/opentelemetry-javaagent.jar

COPY --from=builder /app/target/*.jar app.jar

EXPOSE 8090

ENV TRACER=datadog
ENTRYPOINT ["sh", "-c", "if [ \"$TRACER\" = \"otel\" ]; then AGENTE=/app/opentelemetry-javaagent.jar; else AGENTE=/app/dd-java-agent.jar; fi; exec java -javaagent:$AGENTE $JAVA_OPTS -jar app.jar"]
