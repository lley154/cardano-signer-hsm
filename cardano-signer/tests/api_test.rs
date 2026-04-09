//! Integration tests for the cardano-signer HTTP API.

use axum::body::Body;
use axum::http::{Request, StatusCode};
use http_body_util::BodyExt;
use serde_json::{json, Value};
use tower::ServiceExt;

use cardano_signer::derivation::{decode_address_bech32, derive_address, derive_payment_key};
use cardano_signer::policy::Policy;

const TEST_MNEMONIC: &str = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon art";

fn test_app() -> axum::Router {
    let policy = Policy::new(10, 50_000_000);
    let (app, _) = cardano_signer::build_router(policy);
    app
}

fn test_app_with_cap(max_lovelace: u64) -> axum::Router {
    let policy = Policy::new(100, max_lovelace);
    let (app, _) = cardano_signer::build_router(policy);
    app
}

// ----------------------------------------------------------------------
// CBOR helpers (mirror of the helpers in signing_test.rs)
// ----------------------------------------------------------------------

fn encode_uint(buf: &mut Vec<u8>, n: u64) {
    if n <= 23 {
        buf.push(n as u8);
    } else if n <= 0xff {
        buf.push(0x18);
        buf.push(n as u8);
    } else if n <= 0xffff {
        buf.push(0x19);
        buf.extend_from_slice(&(n as u16).to_be_bytes());
    } else if n <= 0xffff_ffff {
        buf.push(0x1a);
        buf.extend_from_slice(&(n as u32).to_be_bytes());
    } else {
        buf.push(0x1b);
        buf.extend_from_slice(&n.to_be_bytes());
    }
}

fn encode_bytes(buf: &mut Vec<u8>, bytes: &[u8]) {
    let len = bytes.len();
    if len <= 23 {
        buf.push(0x40 + len as u8);
    } else if len <= 0xff {
        buf.push(0x58);
        buf.push(len as u8);
    } else {
        buf.push(0x59);
        buf.extend_from_slice(&(len as u16).to_be_bytes());
    }
    buf.extend_from_slice(bytes);
}

fn encode_array_len(buf: &mut Vec<u8>, len: u64) {
    if len <= 23 {
        buf.push(0x80 + len as u8);
    } else if len <= 0xff {
        buf.push(0x98);
        buf.push(len as u8);
    } else {
        buf.push(0x99);
        buf.extend_from_slice(&(len as u16).to_be_bytes());
    }
}

fn build_test_tx_body_legacy(outputs: &[(Vec<u8>, u64)]) -> Vec<u8> {
    let mut buf = Vec::new();
    buf.push(0xa3);
    buf.push(0x00);
    buf.push(0x81);
    buf.push(0x82);
    buf.push(0x58);
    buf.push(0x20);
    buf.extend_from_slice(&[0u8; 32]);
    buf.push(0x00);
    buf.push(0x01);
    encode_array_len(&mut buf, outputs.len() as u64);
    for (addr, value) in outputs {
        buf.push(0x82);
        encode_bytes(&mut buf, addr);
        encode_uint(&mut buf, *value);
    }
    buf.push(0x02);
    encode_uint(&mut buf, 200_000);
    buf
}

/// Compute the wallet's own preprod address bytes for the test mnemonic.
fn own_address_bytes(passphrase: &str) -> Vec<u8> {
    let key = derive_payment_key(TEST_MNEMONIC, passphrase).unwrap();
    let addr = derive_address(&key.public_key(), "preprod").unwrap();
    decode_address_bech32(&addr, "preprod").unwrap()
}

/// A second valid 29-byte testnet address (header byte 0x60 + arbitrary keyhash).
fn other_address_bytes() -> Vec<u8> {
    let mut bytes = vec![0x60];
    bytes.extend_from_slice(&[0xAB; 28]);
    bytes
}

/// Bech32-encode a raw 29-byte address as a preprod address (HRP `addr_test`).
fn encode_address_bech32_preprod(bytes: &[u8]) -> String {
    let hrp = bech32::Hrp::parse("addr_test").unwrap();
    bech32::encode::<bech32::Bech32>(hrp, bytes).unwrap()
}

async fn provision_helper(
    app: &axum::Router,
    additional_recipients: Vec<String>,
) -> StatusCode {
    let body = json!({
        "mnemonic": TEST_MNEMONIC,
        "passphrase": "",
        "network": "preprod",
        "additional_recipients": additional_recipients,
    });

    let resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method("POST")
                .uri("/provision")
                .header("content-type", "application/json")
                .body(Body::from(body.to_string()))
                .unwrap(),
        )
        .await
        .unwrap();
    resp.status()
}

async fn sign_helper(app: &axum::Router, body_cbor_hex: &str) -> (StatusCode, String) {
    let req_body = json!({ "tx_body_cbor": body_cbor_hex });
    let resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method("POST")
                .uri("/sign")
                .header("content-type", "application/json")
                .body(Body::from(req_body.to_string()))
                .unwrap(),
        )
        .await
        .unwrap();
    let status = resp.status();
    let body = resp.into_body().collect().await.unwrap().to_bytes();
    (status, String::from_utf8_lossy(&body).into_owned())
}

#[tokio::test]
async fn test_health_before_provision() {
    let app = test_app();

    let resp = app
        .oneshot(
            Request::builder()
                .uri("/health")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();

    assert_eq!(resp.status(), StatusCode::OK);

    let body = resp.into_body().collect().await.unwrap().to_bytes();
    let json: Value = serde_json::from_slice(&body).unwrap();
    assert_eq!(json["provisioned"], false);
}

#[tokio::test]
async fn test_address_before_provision() {
    let app = test_app();

    let resp = app
        .oneshot(
            Request::builder()
                .uri("/address")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();

    assert_eq!(resp.status(), StatusCode::SERVICE_UNAVAILABLE);
}

#[tokio::test]
async fn test_provision_and_address() {
    let policy = Policy::new(10, 50_000_000);
    let (app, _state) = cardano_signer::build_router(policy);

    // Provision
    let provision_body = json!({
        "mnemonic": TEST_MNEMONIC,
        "passphrase": "",
        "network": "preprod"
    });

    let resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method("POST")
                .uri("/provision")
                .header("content-type", "application/json")
                .body(Body::from(provision_body.to_string()))
                .unwrap(),
        )
        .await
        .unwrap();

    assert_eq!(resp.status(), StatusCode::OK);

    let body = resp.into_body().collect().await.unwrap().to_bytes();
    let json: Value = serde_json::from_slice(&body).unwrap();
    assert_eq!(json["status"], "provisioned");
    let address = json["address"].as_str().unwrap();
    assert!(address.starts_with("addr_test1"));

    // Health should show provisioned
    let resp = app
        .clone()
        .oneshot(
            Request::builder()
                .uri("/health")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();

    let body = resp.into_body().collect().await.unwrap().to_bytes();
    let json: Value = serde_json::from_slice(&body).unwrap();
    assert_eq!(json["provisioned"], true);

    // Address endpoint should return the same address
    let resp = app
        .clone()
        .oneshot(
            Request::builder()
                .uri("/address")
                .body(Body::empty())
                .unwrap(),
        )
        .await
        .unwrap();

    assert_eq!(resp.status(), StatusCode::OK);
    let body = resp.into_body().collect().await.unwrap().to_bytes();
    let json: Value = serde_json::from_slice(&body).unwrap();
    assert_eq!(json["address"].as_str().unwrap(), address);
}

#[tokio::test]
async fn test_double_provision_rejected() {
    let policy = Policy::new(10, 50_000_000);
    let (app, _) = cardano_signer::build_router(policy);

    let provision_body = json!({
        "mnemonic": TEST_MNEMONIC,
        "passphrase": "",
        "network": "preprod"
    });

    // First provision succeeds
    let resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method("POST")
                .uri("/provision")
                .header("content-type", "application/json")
                .body(Body::from(provision_body.to_string()))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(resp.status(), StatusCode::OK);

    // Second provision fails with 409
    let resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method("POST")
                .uri("/provision")
                .header("content-type", "application/json")
                .body(Body::from(provision_body.to_string()))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(resp.status(), StatusCode::CONFLICT);
}

#[tokio::test]
async fn test_invalid_mnemonic_rejected() {
    let app = test_app();

    let provision_body = json!({
        "mnemonic": "invalid words that are not a valid bip39 mnemonic phrase at all",
        "passphrase": "",
        "network": "preprod"
    });

    let resp = app
        .oneshot(
            Request::builder()
                .method("POST")
                .uri("/provision")
                .header("content-type", "application/json")
                .body(Body::from(provision_body.to_string()))
                .unwrap(),
        )
        .await
        .unwrap();

    assert_eq!(resp.status(), StatusCode::BAD_REQUEST);
}

#[tokio::test]
async fn test_passphrase_produces_different_address() {
    // Without passphrase
    let policy1 = Policy::new(10, 50_000_000);
    let (app1, _) = cardano_signer::build_router(policy1);

    let resp = app1
        .clone()
        .oneshot(
            Request::builder()
                .method("POST")
                .uri("/provision")
                .header("content-type", "application/json")
                .body(Body::from(
                    json!({
                        "mnemonic": TEST_MNEMONIC,
                        "passphrase": "",
                        "network": "preprod"
                    })
                    .to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    let body = resp.into_body().collect().await.unwrap().to_bytes();
    let addr_no_pass = serde_json::from_slice::<Value>(&body).unwrap()["address"]
        .as_str()
        .unwrap()
        .to_string();

    // With passphrase
    let policy2 = Policy::new(10, 50_000_000);
    let (app2, _) = cardano_signer::build_router(policy2);

    let resp = app2
        .clone()
        .oneshot(
            Request::builder()
                .method("POST")
                .uri("/provision")
                .header("content-type", "application/json")
                .body(Body::from(
                    json!({
                        "mnemonic": TEST_MNEMONIC,
                        "passphrase": "my-secret-passphrase",
                        "network": "preprod"
                    })
                    .to_string(),
                ))
                .unwrap(),
        )
        .await
        .unwrap();
    let body = resp.into_body().collect().await.unwrap().to_bytes();
    let addr_with_pass = serde_json::from_slice::<Value>(&body).unwrap()["address"]
        .as_str()
        .unwrap()
        .to_string();

    assert_ne!(addr_no_pass, addr_with_pass);
    assert!(addr_no_pass.starts_with("addr_test1"));
    assert!(addr_with_pass.starts_with("addr_test1"));
}

// ============================================================
// Allowlist + value cap integration tests
// ============================================================

#[tokio::test]
async fn test_provision_with_additional_recipients() {
    let app = test_app();

    let extra_addr = encode_address_bech32_preprod(&other_address_bytes());
    let body = json!({
        "mnemonic": TEST_MNEMONIC,
        "passphrase": "",
        "network": "preprod",
        "additional_recipients": [extra_addr.clone()],
    });

    let resp = app
        .clone()
        .oneshot(
            Request::builder()
                .method("POST")
                .uri("/provision")
                .header("content-type", "application/json")
                .body(Body::from(body.to_string()))
                .unwrap(),
        )
        .await
        .unwrap();
    assert_eq!(resp.status(), StatusCode::OK);

    let body = resp.into_body().collect().await.unwrap().to_bytes();
    let json: Value = serde_json::from_slice(&body).unwrap();
    let allowed = json["allowed_recipients"].as_array().unwrap();
    // Wallet's own address + the extra
    assert_eq!(allowed.len(), 2);
    assert!(allowed.iter().any(|v| v.as_str().unwrap() == extra_addr));
}

#[tokio::test]
async fn test_provision_rejects_wrong_network_recipient() {
    let app = test_app();

    // Generate a mainnet address — its HRP is `addr` not `addr_test`
    let key = derive_payment_key(TEST_MNEMONIC, "").unwrap();
    let mainnet_addr = derive_address(&key.public_key(), "mainnet").unwrap();

    let status = provision_helper(&app, vec![mainnet_addr]).await;
    assert_eq!(status, StatusCode::BAD_REQUEST);
}

#[tokio::test]
async fn test_provision_rejects_invalid_bech32_recipient() {
    let app = test_app();
    let status = provision_helper(&app, vec!["not_a_real_bech32_address".to_string()]).await;
    assert_eq!(status, StatusCode::BAD_REQUEST);
}

#[tokio::test]
async fn test_sign_rejects_unallowlisted_output() {
    let app = test_app();
    // Provision with no extras — only the wallet's own address is allowlisted
    assert_eq!(provision_helper(&app, vec![]).await, StatusCode::OK);

    // Build a tx whose output goes to a foreign address
    let body = build_test_tx_body_legacy(&[(other_address_bytes(), 1_000_000)]);
    let (status, msg) = sign_helper(&app, &hex::encode(&body)).await;
    assert_eq!(status, StatusCode::FORBIDDEN, "body: {msg}");
    assert!(msg.contains("not in allowlist"), "body: {msg}");
}

#[tokio::test]
async fn test_sign_allows_self_output_above_cap() {
    // Cap = 1 ADA, but the output goes to the wallet's own address (change),
    // which doesn't count toward the cap.
    let app = test_app_with_cap(1_000_000);
    assert_eq!(provision_helper(&app, vec![]).await, StatusCode::OK);

    let body = build_test_tx_body_legacy(&[(own_address_bytes(""), 100_000_000_000)]);
    let (status, msg) = sign_helper(&app, &hex::encode(&body)).await;
    assert_eq!(status, StatusCode::OK, "body: {msg}");
}

#[tokio::test]
async fn test_sign_rejects_value_cap_exceeded() {
    let app = test_app_with_cap(5_000_000);

    // Allowlist the external recipient so the failure is unambiguously the cap
    let extra = other_address_bytes();
    let extra_bech32 = encode_address_bech32_preprod(&extra);
    assert_eq!(
        provision_helper(&app, vec![extra_bech32]).await,
        StatusCode::OK
    );

    let body = build_test_tx_body_legacy(&[(extra, 5_000_001)]);
    let (status, msg) = sign_helper(&app, &hex::encode(&body)).await;
    assert_eq!(status, StatusCode::FORBIDDEN, "body: {msg}");
    assert!(msg.contains("cap is 5000000"), "body: {msg}");
}

#[tokio::test]
async fn test_sign_allows_self_change_alongside_under_cap_external() {
    let app = test_app_with_cap(5_000_000);

    let extra = other_address_bytes();
    let extra_bech32 = encode_address_bech32_preprod(&extra);
    assert_eq!(
        provision_helper(&app, vec![extra_bech32]).await,
        StatusCode::OK
    );

    // Big change to self + small spend to allowlisted external = OK
    let body = build_test_tx_body_legacy(&[
        (own_address_bytes(""), 999_000_000),
        (extra, 4_999_999),
    ]);
    let (status, msg) = sign_helper(&app, &hex::encode(&body)).await;
    assert_eq!(status, StatusCode::OK, "body: {msg}");
}

#[tokio::test]
async fn test_sign_rejects_invalid_cbor_body() {
    let app = test_app();
    assert_eq!(provision_helper(&app, vec![]).await, StatusCode::OK);

    let (status, _msg) = sign_helper(&app, "not_hex").await;
    // Hex decode failure surfaces as 5xx (CborError → INTERNAL_SERVER_ERROR)
    assert!(status.is_client_error() || status.is_server_error());
}

#[tokio::test]
async fn test_sign_before_provision() {
    let app = test_app();

    let sign_body = json!({
        "tx_body_cbor": "84a400818258200000000000000000000000000000000000000000000000000000000000000000000182a200583900000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000001821a001e8480a0a200583900000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000000001821a05f5e100a0021a00028a00031a00000000a0f5f6"
    });

    let resp = app
        .oneshot(
            Request::builder()
                .method("POST")
                .uri("/sign")
                .header("content-type", "application/json")
                .body(Body::from(sign_body.to_string()))
                .unwrap(),
        )
        .await
        .unwrap();

    assert_eq!(resp.status(), StatusCode::SERVICE_UNAVAILABLE);
}
