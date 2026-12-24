FROM eclipse-temurin:21-jre-alpine@sha256:5d7689f47d670aca766b9503a70bccc2d73b4eb9221ae8f714ae958313c4ce70
WORKDIR /app
COPY --chown=10001:10001 target/order-saga.jar /app/order-saga.jar
USER 10001:10001
ENTRYPOINT ["java", "-Xms64m", "-Xmx256m", "-XX:ActiveProcessorCount=2", "-XX:+ExitOnOutOfMemoryError", "-jar", "/app/order-saga.jar"]
