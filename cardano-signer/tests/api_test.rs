//! Integration tests for the cardano-signer HTTP API.

use axum::body::Body;
use axum::http::{Request, StatusCode};
use http_body_util::BodyExt;
use serde_json::{json, Value};
use tower::ServiceExt;

use cardano_signer::policy::Policy;

const TEST_MNEMONIC: &str = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon art";

fn test_app() -> axum::Router {
    let policy = Policy::new(10, 50_000_000);
    let (app, _) = cardano_signer::build_router(policy);
    app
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
