use std::net::SocketAddr;
use tracing_subscriber::EnvFilter;

use cardano_signer::policy::Policy;

#[tokio::main]
async fn main() {
    tracing_subscriber::fmt()
        .with_env_filter(
            EnvFilter::try_from_default_env().unwrap_or_else(|_| EnvFilter::new("info")),
        )
        .init();

    let max_tx_per_hour: u32 = std::env::var("MAX_TX_PER_HOUR")
        .ok()
        .and_then(|v| v.parse().ok())
        .unwrap_or(10);
    let max_lovelace_per_tx: u64 = std::env::var("MAX_LOVELACE_PER_TX")
        .ok()
        .and_then(|v| v.parse().ok())
        .unwrap_or(50_000_000);

    let policy = Policy::new(max_tx_per_hour, max_lovelace_per_tx);
    let (app, _state) = cardano_signer::build_router(policy);

    let addr = SocketAddr::from(([0, 0, 0, 0], 8932));
    tracing::info!("cardano-signer listening on {}", addr);

    let listener = tokio::net::TcpListener::bind(addr).await.unwrap();
    axum::serve(listener, app).await.unwrap();
}
