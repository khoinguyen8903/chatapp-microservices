FROM golang:1.24-alpine@sha256:8bee1901f1e530bfb4a7850aa7a479d17ae3a18beb6e09064ed54cfd245b7191 AS build
RUN CGO_ENABLED=0 go install -trimpath github.com/minio/minio@RELEASE.2025-10-15T17-29-55Z
FROM alpine:3.23@sha256:469c9ea410b9215eaee7976ba6c0639039b444be8e5d638f7abbada189971eb2
COPY --from=build /go/bin/minio /usr/local/bin/minio
ENTRYPOINT ["minio"]
