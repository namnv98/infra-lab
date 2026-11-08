# Multi-stage: test → build → image chạy (distroless, non-root).
# CI build target "test" trước (fail thì dừng), rồi build image cuối.
FROM golang:1.24-alpine AS test
WORKDIR /src
COPY go.mod ./
COPY *.go ./
RUN CGO_ENABLED=0 go vet ./... && CGO_ENABLED=0 go test -v ./...

FROM test AS build
ARG VERSION=dev
RUN CGO_ENABLED=0 go build -trimpath -ldflags "-s -w -X main.version=${VERSION}" -o /out/demo-app .

FROM gcr.io/distroless/static-debian12:nonroot
COPY --from=build /out/demo-app /demo-app
EXPOSE 8080
USER nonroot:nonroot
ENTRYPOINT ["/demo-app"]
