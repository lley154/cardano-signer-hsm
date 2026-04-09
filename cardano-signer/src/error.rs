use axum::http::StatusCode;
use axum::response::{IntoResponse, Response};
use serde_json::json;

#[derive(Debug, thiserror::Error)]
pub enum SignerError {
    #[error("invalid master key: {0}")]
    InvalidMasterKey(String),

    #[error("key derivation error: {0}")]
    DerivationError(String),

    #[error("address error: {0}")]
    AddressError(String),

    #[error("not provisioned")]
    NotProvisioned,

    #[error("already provisioned")]
    AlreadyProvisioned,

    #[error("invalid mnemonic: {0}")]
    InvalidMnemonic(String),

    #[error("invalid recipient: {0}")]
    InvalidRecipient(String),

    #[error("signing error: {0}")]
    SigningError(String),

    #[error("CBOR error: {0}")]
    CborError(String),

    #[error("rate limit exceeded")]
    RateLimitExceeded,

    #[error("policy violation: {0}")]
    PolicyViolation(String),
}

impl IntoResponse for SignerError {
    fn into_response(self) -> Response {
        let (status, msg) = match &self {
            SignerError::NotProvisioned => (StatusCode::SERVICE_UNAVAILABLE, self.to_string()),
            SignerError::AlreadyProvisioned => (StatusCode::CONFLICT, self.to_string()),
            SignerError::InvalidMnemonic(_) => (StatusCode::BAD_REQUEST, self.to_string()),
            SignerError::InvalidRecipient(_) => (StatusCode::BAD_REQUEST, self.to_string()),
            SignerError::RateLimitExceeded => (StatusCode::TOO_MANY_REQUESTS, self.to_string()),
            SignerError::PolicyViolation(_) => (StatusCode::FORBIDDEN, self.to_string()),
            _ => (StatusCode::INTERNAL_SERVER_ERROR, self.to_string()),
        };

        let body = json!({ "error": msg });
        (status, axum::Json(body)).into_response()
    }
}
