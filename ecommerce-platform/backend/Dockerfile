# syntax=docker/dockerfile:1

# ----- Stage 1: build -----
# A fat builder image with Maven + JDK. None of this ends up in the final image.
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /app

# Copy the POM first and pre-fetch dependencies. Because this layer only changes
# when pom.xml changes, Docker caches the (slow) dependency download across
# rebuilds where only source changed.
COPY pom.xml .
RUN mvn -B -q dependency:go-offline

# Now the source. Skip tests in the image build — tests run in CI, and they need
# Testcontainers (a Docker daemon) which isn't available inside this build.
COPY src ./src
RUN mvn -B -q clean package -DskipTests

# ----- Stage 2: runtime -----
# A slim JRE-only base — no Maven, no JDK, no build tooling. Smaller image =
# smaller attack surface and faster pulls when Kubernetes schedules new pods.
FROM eclipse-temurin:17-jre-jammy AS runtime
WORKDIR /app

# Run as a non-root user. If the container is ever compromised, the blast radius
# is limited to an unprivileged account.
RUN useradd --system --uid 1001 --create-home appuser
USER appuser

COPY --from=build /app/target/*.jar app.jar

# Document the port the app listens on (informational; k8s maps it explicitly).
EXPOSE 8080

# Container-aware JVM flags: honor cgroup memory limits set by Kubernetes so the
# heap sizes to the pod's limit instead of the host's total RAM.
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75.0"

ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -jar app.jar"]
