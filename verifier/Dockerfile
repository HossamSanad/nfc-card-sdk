# Build from the repository root:  docker build -f verifier/Dockerfile -t cardkit-verifier .

FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY . .
RUN ./gradlew --no-daemon :verifier:installDist

FROM eclipse-temurin:21-jre
# The service needs no privileges and writes no files.
RUN useradd --system --no-create-home verifier
COPY --from=build /src/verifier/build/install/verifier /opt/verifier
USER verifier
ENV PORT=8080
EXPOSE 8080
ENTRYPOINT ["/opt/verifier/bin/verifier"]
