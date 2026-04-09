//! HTTP request handlers for the signing API.

use axum::extract::State;
use axum::Json;
use serde::{Deserialize, Serialize};
use zeroize::Zeroize;

use crate::derivation::{decode_address_bech32, derive_address, derive_payment_key};
use crate::error::SignerError;
use crate::signer::{extract_outputs, sign_transaction, validate_outputs};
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
    /// Bech32 addresses (in addition to the wallet's own derived address) that
    /// signed transactions are permitted to send funds to. Empty by default —
    /// only self-transfers are allowed unless extras are listed here.
    #[serde(default)]
    pub additional_recipients: Vec<String>,
}

fn default_network() -> String {
    "preprod".to_string()
}

#[derive(Serialize)]
pub struct ProvisionResponse {
    pub status: String,
    pub address: String,
    pub allowed_recipients: Vec<String>,
}

pub async fn provision(
    State(state): State<AppState>,
    Json(mut req): Json<ProvisionRequest>,
) -> Result<Json<ProvisionResponse>, SignerError> {
    if state.is_provisioned() {
        return Err(SignerError::AlreadyProvisioned);
    }

    // Validate the mnemonic before doing the expensive derivation work.
    let _parsed = bip39::Mnemonic::parse_normalized(&req.mnemonic)
        .map_err(|e| SignerError::InvalidMnemonic(format!("{e}")))?;

    // Derive the payment key
    let key = derive_payment_key(&req.mnemonic, &req.passphrase)?;

    // Derive the wallet's own address
    let pub_key = key.public_key();
    let address = derive_address(&pub_key, &req.network)?;
    let own_address_bytes = decode_address_bech32(&address, &req.network)?;

    // Build the recipient allowlist: own address is always permitted, plus any
    // bech32 addresses provided in the request. Each extra is validated against
    // the network so a mainnet address can't sneak into a preprod provision.
    let mut allowed_recipients: Vec<Vec<u8>> = Vec::with_capacity(1 + req.additional_recipients.len());
    allowed_recipients.push(own_address_bytes.clone());

    let mut allowed_bech32: Vec<String> = Vec::with_capacity(1 + req.additional_recipients.len());
    allowed_bech32.push(address.clone());

    for extra in &req.additional_recipients {
        let bytes = decode_address_bech32(extra, &req.network).map_err(|e| {
            SignerError::InvalidRecipient(format!("'{extra}': {e}"))
        })?;
        // Avoid storing duplicates (e.g. caller listed the wallet's own address)
        if !allowed_recipients.iter().any(|a| a == &bytes) {
            allowed_recipients.push(bytes);
            allowed_bech32.push(extra.clone());
        }
    }

    let response_address = address.clone();
    let response_allowed = allowed_bech32;

    // Store the key — zeroize the request data first
    let provisioned = ProvisionedKey {
        key,
        address,
        network: req.network.clone(),
        own_address_bytes,
        allowed_recipients,
    };

    // Zeroize sensitive request data
    req.mnemonic.zeroize();
    req.passphrase.zeroize();

    state
        .provision(provisioned)
        .map_err(|_| SignerError::AlreadyProvisioned)?;

    tracing::info!(
        "Key provisioned successfully — {} allowed recipient(s)",
        response_allowed.len()
    );

    Ok(Json(ProvisionResponse {
        status: "provisioned".to_string(),
        address: response_address,
        allowed_recipients: response_allowed,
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
    // Check rate limit before doing any work
    state.policy().check_rate_limit()?;

    // Decode and validate the transaction *before* signing it. The validation
    // (allowlist + lovelace cap) and the signing both need access to the
    // provisioned key, so do them inside a single with_key() call.
    let max_lovelace = state.policy().max_lovelace_per_transaction();
    let signed_cbor = state
        .with_key(|pk| -> Result<String, SignerError> {
            let tx_bytes = hex::decode(&req.tx_body_cbor)
                .map_err(|e| SignerError::CborError(format!("invalid hex: {e}")))?;

            // Pull the body out of the (possibly full) tx, then enforce policy
            // on the outputs encoded inside the body.
            let (body_cbor, _aux) = crate::signer::extract_tx_parts(&tx_bytes)?;
            let outputs = extract_outputs(&body_cbor)?;
            validate_outputs(
                &outputs,
                &pk.own_address_bytes,
                &pk.allowed_recipients,
                max_lovelace,
            )?;

            sign_transaction(&pk.key, &req.tx_body_cbor)
        })
        .ok_or(SignerError::NotProvisioned)??;

    Ok(Json(SignResponse {
        signed_tx_cbor: signed_cbor,
    }))
}
