# Build stage — pinned by digest so a future tag re-tag doesn't quietly
# change the toolchain underneath us. Update with:
#   docker buildx imagetools inspect rust:1.82-alpine
# and replace both the tag (for human readability) and the digest below.
FROM rust:1.82-alpine@sha256:2f42ce0d00c0b14f7fd84453cdc93ff5efec5da7ce03ead6e0b41adb1fbe834e AS builder
RUN apk add --no-cache musl-dev
WORKDIR /build
COPY Cargo.toml Cargo.lock ./
COPY src/ src/
RUN cargo build --release --target x86_64-unknown-linux-musl

# Runtime stage — literally nothing but the binary. The signer talks over a
# Unix domain socket bind-mounted at /run/signer/, so no port is exposed.
FROM scratch
COPY --from=builder /build/target/x86_64-unknown-linux-musl/release/cardano-signer /signer
ENTRYPOINT ["/signer"]
