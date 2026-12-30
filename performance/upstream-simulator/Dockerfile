# syntax=docker/dockerfile:1

# Build stage: pure-stdlib Go binary, no external modules.
FROM golang:1.25-alpine AS build
WORKDIR /src
COPY go.mod ./
COPY *.go ./
RUN CGO_ENABLED=0 go test ./... && \
    CGO_ENABLED=0 go build -trimpath -ldflags="-s -w" -o /out/upstream-simulator .

# Runtime stage: minimal Alpine, non-root user. busybox wget (present in
# Alpine) is used by the Compose health check.
FROM alpine:3.21
RUN adduser -D -u 10001 sim
COPY --from=build /out/upstream-simulator /usr/local/bin/upstream-simulator
USER sim
EXPOSE 8080
ENTRYPOINT ["upstream-simulator"]