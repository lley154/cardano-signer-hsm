//! HTTP request handlers for the signing API.

use axum::extract::State;
use axum::Json;
use serde::{Deserialize, Serialize};
use zeroize::Zeroize;

use crate::derivation::{derive_address, derive_payment_key};
use crate::error::SignerError;
use crate::signer::sign_transaction;
use crate::state::{AppState, ProvisionedKey};

// --- Health ---

#[derive(Serialize)]
pub struct HealthResponse {
    pub provisioned: bool,
    pub uptime_seconds: u64,
}

pub async fn health(State(state): State<AppState>) -> Json<HealthResponse> {
    Json(HealthResponse {
        provisioned: state.is_provisioned(),
        uptime_seconds: state.uptime_seconds(),
    })
}

// --- Provision ---

#[derive(Deserialize)]
pub struct ProvisionRequest {
    pub mnemonic: String,
    pub passphrase: String,
    #[serde(default = "default_network")]
    pub network: String,
}

fn default_network() -> String {
    "preprod".to_string()
}

#[derive(Serialize)]
pub struct ProvisionResponse {
    pub status: String,
    pub address: String,
}

pub async fn provision(
    State(state): State<AppState>,
    Json(mut req): Json<ProvisionRequest>,
) -> Result<Json<ProvisionResponse>, SignerError> {
    if state.is_provisioned() {
        return Err(SignerError::AlreadyProvisioned);
    }

    // Validate the mnemonic
    let _parsed = bip39::Mnemonic::parse_normalized(&req.mnemonic)
        .map_err(|e| SignerError::InvalidMnemonic(format!("{e}")))?;

    // Derive the payment key
    let key = derive_payment_key(&req.mnemonic, &req.passphrase)?;

    // Derive the address
    let pub_key = key.public_key();
    let address = derive_address(&pub_key, &req.network)?;

    let response_address = address.clone();

    // Store the key — zeroize the request data first
    let provisioned = ProvisionedKey {
        key,
        address,
        network: req.network.clone(),
    };

    // Zeroize sensitive request data
    req.mnemonic.zeroize();
    req.passphrase.zeroize();

    state.provision(provisioned).map_err(|_| SignerError::AlreadyProvisioned)?;

    tracing::info!("Key provisioned successfully for network");

    Ok(Json(ProvisionResponse {
        status: "provisioned".to_string(),
        address: response_address,
    }))
}

// --- Address ---

#[derive(Serialize)]
pub struct AddressResponse {
    pub address: String,
}

pub async fn address(
    State(state): State<AppState>,
) -> Result<Json<AddressResponse>, SignerError> {
    state
        .with_key(|pk| {
            Json(AddressResponse {
                address: pk.address.clone(),
            })
        })
        .ok_or(SignerError::NotProvisioned)
}

// --- Sign ---

#[derive(Deserialize)]
pub struct SignRequest {
    pub tx_body_cbor: String,
}

#[derive(Serialize)]
pub struct SignResponse {
    pub signed_tx_cbor: String,
}

pub async fn sign(
    State(state): State<AppState>,
    Json(req): Json<SignRequest>,
) -> Result<Json<SignResponse>, SignerError> {
    // Check rate limit
    state.policy().check_rate_limit()?;

    // Sign the transaction
    let signed_cbor = state
        .with_key(|pk| sign_transaction(&pk.key, &req.tx_body_cbor))
        .ok_or(SignerError::NotProvisioned)??;

    Ok(Json(SignResponse {
        signed_tx_cbor: signed_cbor,
    }))
}
