FROM maven:3.9-eclipse-temurin-17@sha256:1a352420f7aba21f5ad08df31bab55f74c013fb491f1ae8ab1dd7ff9ed698584 AS build
WORKDIR /src
COPY pom.xml .
COPY src/main src/main
RUN --mount=type=cache,target=/root/.m2,sharing=locked mvn -B -DskipTests package

FROM eclipse-temurin:17-jdk-alpine@sha256:c4ca466f9ff25bdb4d28ff87199655c027d37b00226469e61d53f5fa11aae873 AS runtime
RUN jlink --add-modules java.se,jdk.crypto.ec,jdk.unsupported,jdk.charsets,jdk.naming.dns,jdk.management,jdk.zipfs,jdk.security.auth \
    --strip-debug --no-man-pages --no-header-files --compress=2 --output /jre

FROM alpine:3.23@sha256:469c9ea410b9215eaee7976ba6c0639039b444be8e5d638f7abbada189971eb2
RUN apk add --no-cache libstdc++ ca-certificates tzdata && adduser -D -u 10001 chatify
COPY --from=runtime /jre /opt/jre
COPY --from=build /src/target/*.jar /app/app.jar
ARG REVISION
LABEL org.opencontainers.image.revision=$REVISION
USER chatify
ENTRYPOINT ["/opt/jre/bin/java","-jar","/app/app.jar"]
