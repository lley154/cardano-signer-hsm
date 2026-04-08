# Build stage
FROM rust:1.82-alpine AS builder
RUN apk add --no-cache musl-dev
WORKDIR /build
COPY Cargo.toml Cargo.lock ./
COPY src/ src/
RUN cargo build --release --target x86_64-unknown-linux-musl

# Runtime stage — literally nothing but the binary
FROM scratch
COPY --from=builder /build/target/x86_64-unknown-linux-musl/release/cardano-signer /signer
EXPOSE 8932
ENTRYPOINT ["/signer"]
