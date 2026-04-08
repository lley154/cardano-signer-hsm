pub mod derivation;
pub mod error;
pub mod handlers;
pub mod policy;
pub mod signer;
pub mod state;

use axum::routing::{get, post};
use axum::Router;

use policy::Policy;
use state::AppState;

/// Build the application router with the given policy.
pub fn build_router(policy: Policy) -> (Router, AppState) {
    let state = AppState::new(policy);

    let app = Router::new()
        .route("/health", get(handlers::health))
        .route("/provision", post(handlers::provision))
        .route("/address", get(handlers::address))
        .route("/sign", post(handlers::sign))
        .with_state(state.clone());

    (app, state)
}
