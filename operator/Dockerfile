FROM eclipse-temurin:21-jre@sha256:29a28010cbba870b62ada5c495c258393aef8476c9ba886059de4901024bbd6b
LABEL org.opencontainers.image.source="https://github.com/ahmershahdev/grantlapse"
WORKDIR /app
COPY --chown=10001:10001 target/quarkus-app/ ./
USER 10001:10001
EXPOSE 8443 9000
ENTRYPOINT ["java", "-jar", "quarkus-run.jar"]
