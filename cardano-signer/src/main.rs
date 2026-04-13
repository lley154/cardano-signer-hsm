use std::os::unix::fs::PermissionsExt;
use std::path::PathBuf;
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

    let socket_path: PathBuf = std::env::var("CARDANO_SIGNER_SOCKET")
        .unwrap_or_else(|_| "/run/signer/signer.socket".to_string())
        .into();

    let policy = Policy::new(max_tx_per_hour, max_lovelace_per_tx);
    let (app, _state) = cardano_signer::build_router(policy);

    // Remove any stale socket file from a previous run.
    if socket_path.exists() {
        if let Err(e) = std::fs::remove_file(&socket_path) {
            tracing::error!("failed to remove stale socket {}: {}", socket_path.display(), e);
            std::process::exit(1);
        }
    }

    // Ensure the parent directory exists (it normally does via the Docker bind mount).
    if let Some(parent) = socket_path.parent() {
        if !parent.exists() {
            if let Err(e) = std::fs::create_dir_all(parent) {
                tracing::error!("failed to create socket dir {}: {}", parent.display(), e);
                std::process::exit(1);
            }
        }
    }

    let listener = match tokio::net::UnixListener::bind(&socket_path) {
        Ok(l) => l,
        Err(e) => {
            tracing::error!("failed to bind unix socket {}: {}", socket_path.display(), e);
            std::process::exit(1);
        }
    };

    // chmod 0666 so the host user running the provisioning script and the
    // agent container (typically running as root inside its own UID namespace)
    // can both read/write the socket. The bind-mounted directory's filesystem
    // permissions on the host are the real access boundary.
    if let Err(e) = std::fs::set_permissions(
        &socket_path,
        std::fs::Permissions::from_mode(0o666),
    ) {
        tracing::error!("failed to chmod socket {}: {}", socket_path.display(), e);
        std::process::exit(1);
    }

    tracing::info!("cardano-signer listening on unix:{}", socket_path.display());

    if let Err(e) = axum::serve(listener, app).await {
        tracing::error!("server error: {}", e);
        std::process::exit(1);
    }
}
