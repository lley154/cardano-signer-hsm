//! Ed25519 transaction signing for Cardano.
//!
//! Signs a transaction body hash using the extended Ed25519 private key
//! and constructs the witness set.

use blake2::digest::consts::U32;
use blake2::Blake2b;
use curve25519_dalek::edwards::EdwardsPoint;
use curve25519_dalek::scalar::Scalar;
use sha2::{Digest as ShaDigest, Sha512};

use crate::derivation::ExtendedKey;
use crate::error::SignerError;

/// Sign a raw 32-byte hash with the extended Ed25519 key.
/// Returns the 64-byte signature. Exposed for testing.
pub fn sign_raw_hash(
    key: &ExtendedKey,
    hash: &[u8; 32],
) -> Result<[u8; 64], SignerError> {
    ed25519_sign(key, hash)
}

/// Sign a Cardano transaction.
///
/// Takes the raw unsigned transaction CBOR (hex-encoded) and returns
/// the signed transaction CBOR (hex-encoded) with the vkey witness attached.
pub fn sign_transaction(
    key: &ExtendedKey,
    tx_body_cbor_hex: &str,
) -> Result<String, SignerError> {
    let tx_body_bytes = hex::decode(tx_body_cbor_hex)
        .map_err(|e| SignerError::CborError(format!("invalid hex: {e}")))?;

    // Parse the transaction to extract the body for hashing
    // Cardano transaction CBOR is: [body, witness_set, is_valid, auxiliary_data]
    // We need to hash just the body part and build a new witness set
    let (body_cbor, auxiliary_data) = extract_tx_parts(&tx_body_bytes)?;

    // Hash the transaction body with Blake2b-256
    let tx_hash = blake2b_256(&body_cbor);

    // Sign the hash with the extended Ed25519 key
    let signature = ed25519_sign(key, &tx_hash)?;

    // Get the public key for the witness
    let pub_key = key.public_key();

    // Build the signed transaction CBOR
    let signed_tx = build_signed_tx(&body_cbor, &pub_key, &signature, &auxiliary_data)?;

    Ok(hex::encode(signed_tx))
}

/// Extract the body CBOR and auxiliary data from a transaction.
///
/// A Cardano transaction is encoded as a CBOR array:
///   [body, witness_set, is_valid, auxiliary_data]
///
/// We may receive either:
/// 1. A full transaction array (from `cardano-cli transaction build`)
/// 2. Just the transaction body (raw body CBOR)
pub fn extract_tx_parts(tx_bytes: &[u8]) -> Result<(Vec<u8>, Option<Vec<u8>>), SignerError> {
    use minicbor::Decoder;

    let mut decoder = Decoder::new(tx_bytes);

    // Check if it's an array (full transaction) or a map (just the body)
    match decoder.datatype() {
        Ok(minicbor::data::Type::Array) => {
            let len = decoder.array()
                .map_err(|e| SignerError::CborError(format!("array decode: {e}")))?;

            if len != Some(4) {
                return Err(SignerError::CborError(
                    format!("expected 4-element array, got {:?}", len),
                ));
            }

            // Element 0: transaction body — capture raw CBOR bytes
            let body_start = decoder.position();
            skip_cbor_value(&mut decoder)?;
            let body_end = decoder.position();
            let body_cbor = tx_bytes[body_start..body_end].to_vec();

            // Element 1: witness set — skip it (we'll build our own)
            skip_cbor_value(&mut decoder)?;

            // Element 2: is_valid — skip
            skip_cbor_value(&mut decoder)?;

            // Element 3: auxiliary_data — capture if present
            let aux_start = decoder.position();
            skip_cbor_value(&mut decoder)?;
            let aux_end = decoder.position();
            let aux_data = if aux_end > aux_start {
                Some(tx_bytes[aux_start..aux_end].to_vec())
            } else {
                None
            };

            Ok((body_cbor, aux_data))
        }
        Ok(minicbor::data::Type::Map) => {
            // It's just the body
            Ok((tx_bytes.to_vec(), None))
        }
        Ok(other) => Err(SignerError::CborError(
            format!("unexpected CBOR type: {:?}", other),
        )),
        Err(e) => Err(SignerError::CborError(format!("CBOR decode: {e}"))),
    }
}

/// A single transaction output extracted from a Cardano tx body.
///
/// `address` holds the raw address bytes (header + payload) exactly as they
/// appear in the CBOR — directly comparable to `decode_address_bech32` output.
/// `lovelace` is the ADA amount; native tokens are intentionally ignored
/// because the configured value cap is denominated in lovelace.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TxOutput {
    pub address: Vec<u8>,
    pub lovelace: u64,
}

/// Extract the outputs (key 1) from a Cardano transaction body CBOR map.
///
/// Cardano tx bodies are encoded as `{0: inputs, 1: outputs, 2: fee, ...}`.
/// Each output is one of two formats:
///
/// - **Legacy** (Mary and earlier): `[address_bytes, value]` where value is
///   either `u64` (lovelace only) or `[u64, multiasset_map]` (multi-asset).
/// - **Babbage and later**: `{0: address_bytes, 1: value, 2: datum_option, 3: script_ref}`.
///
/// Both formats are accepted. Multi-asset values decode to just the lovelace
/// component; tokens are ignored for cap-enforcement purposes.
pub fn extract_outputs(body_cbor: &[u8]) -> Result<Vec<TxOutput>, SignerError> {
    use minicbor::Decoder;

    let mut decoder = Decoder::new(body_cbor);

    let map_len = decoder
        .map()
        .map_err(|e| SignerError::CborError(format!("tx body is not a CBOR map: {e}")))?;

    let n = map_len.ok_or_else(|| {
        SignerError::CborError("indefinite-length tx body maps are not supported".to_string())
    })?;

    let mut outputs: Option<Vec<TxOutput>> = None;

    for _ in 0..n {
        let key = decoder
            .u64()
            .map_err(|e| SignerError::CborError(format!("tx body map key: {e}")))?;
        if key == 1 {
            outputs = Some(parse_outputs_array(&mut decoder)?);
        } else {
            skip_cbor_value(&mut decoder)?;
        }
    }

    outputs.ok_or_else(|| SignerError::CborError("tx body has no outputs (key 1)".to_string()))
}

/// Parse a CBOR array of transaction outputs.
fn parse_outputs_array(decoder: &mut minicbor::Decoder<'_>) -> Result<Vec<TxOutput>, SignerError> {
    let len = decoder
        .array()
        .map_err(|e| SignerError::CborError(format!("outputs is not an array: {e}")))?;
    let n = len.ok_or_else(|| {
        SignerError::CborError("indefinite-length outputs arrays are not supported".to_string())
    })?;

    let mut outs = Vec::with_capacity(n as usize);
    for _ in 0..n {
        outs.push(parse_single_output(decoder)?);
    }
    Ok(outs)
}

/// Parse a single transaction output (handles both legacy and Babbage formats).
fn parse_single_output(decoder: &mut minicbor::Decoder<'_>) -> Result<TxOutput, SignerError> {
    use minicbor::data::Type;

    let dt = decoder
        .datatype()
        .map_err(|e| SignerError::CborError(format!("output datatype: {e}")))?;

    match dt {
        Type::Array | Type::ArrayIndef => {
            // Legacy format: [address, value, ?datum_hash]
            let len = decoder
                .array()
                .map_err(|e| SignerError::CborError(format!("legacy output array: {e}")))?;
            let n = len.unwrap_or(0);
            if n < 2 {
                return Err(SignerError::CborError(format!(
                    "legacy output must have at least 2 elements, got {n}"
                )));
            }

            let address = decoder
                .bytes()
                .map_err(|e| SignerError::CborError(format!("legacy output address: {e}")))?
                .to_vec();
            let lovelace = parse_value(decoder)?;

            // Skip any remaining trailing fields (e.g. legacy datum_hash)
            for _ in 2..n {
                skip_cbor_value(decoder)?;
            }

            Ok(TxOutput { address, lovelace })
        }
        Type::Map | Type::MapIndef => {
            // Babbage format: {0: address, 1: value, 2: datum_option, 3: script_ref}
            let len = decoder
                .map()
                .map_err(|e| SignerError::CborError(format!("babbage output map: {e}")))?;
            let n = len.ok_or_else(|| {
                SignerError::CborError("indefinite-length output maps are not supported".to_string())
            })?;

            let mut address: Option<Vec<u8>> = None;
            let mut lovelace: Option<u64> = None;

            for _ in 0..n {
                let key = decoder
                    .u64()
                    .map_err(|e| SignerError::CborError(format!("babbage output key: {e}")))?;
                match key {
                    0 => {
                        address = Some(
                            decoder
                                .bytes()
                                .map_err(|e| {
                                    SignerError::CborError(format!("babbage output address: {e}"))
                                })?
                                .to_vec(),
                        );
                    }
                    1 => {
                        lovelace = Some(parse_value(decoder)?);
                    }
                    _ => skip_cbor_value(decoder)?,
                }
            }

            let address = address.ok_or_else(|| {
                SignerError::CborError("babbage output missing address (key 0)".to_string())
            })?;
            let lovelace = lovelace.ok_or_else(|| {
                SignerError::CborError("babbage output missing value (key 1)".to_string())
            })?;

            Ok(TxOutput { address, lovelace })
        }
        other => Err(SignerError::CborError(format!(
            "unexpected output datatype: {other:?}"
        ))),
    }
}

/// Parse a Cardano output value: either a CBOR uint (lovelace only) or
/// `[lovelace, multiasset_map]`. Returns just the lovelace amount.
fn parse_value(decoder: &mut minicbor::Decoder<'_>) -> Result<u64, SignerError> {
    use minicbor::data::Type;

    let dt = decoder
        .datatype()
        .map_err(|e| SignerError::CborError(format!("value datatype: {e}")))?;

    match dt {
        Type::U8 | Type::U16 | Type::U32 | Type::U64 => decoder
            .u64()
            .map_err(|e| SignerError::CborError(format!("value uint: {e}"))),
        Type::Array | Type::ArrayIndef => {
            let len = decoder
                .array()
                .map_err(|e| SignerError::CborError(format!("value array: {e}")))?;
            let n = len.unwrap_or(0);
            if n < 1 {
                return Err(SignerError::CborError(
                    "multi-asset value must have at least 1 element".to_string(),
                ));
            }
            let lovelace = decoder
                .u64()
                .map_err(|e| SignerError::CborError(format!("value lovelace: {e}")))?;
            // Skip the multi-asset map (and anything else trailing)
            for _ in 1..n {
                skip_cbor_value(decoder)?;
            }
            Ok(lovelace)
        }
        other => Err(SignerError::CborError(format!(
            "unexpected value datatype: {other:?}"
        ))),
    }
}

/// Validate transaction outputs against the recipient allowlist and lovelace cap.
///
/// Rules:
///   1. Every output address must be present in `allowed`.
///   2. The sum of `lovelace` for outputs whose address is **not** the wallet's
///      own (`own_address`) must not exceed `max_lovelace_per_tx`. Change
///      outputs to self do not count toward the cap.
pub fn validate_outputs(
    outputs: &[TxOutput],
    own_address: &[u8],
    allowed: &[Vec<u8>],
    max_lovelace_per_tx: u64,
) -> Result<(), SignerError> {
    let mut total_to_others: u64 = 0;

    for out in outputs {
        if !allowed.iter().any(|a| a.as_slice() == out.address.as_slice()) {
            return Err(SignerError::PolicyViolation(format!(
                "output address not in allowlist: {}",
                hex::encode(&out.address)
            )));
        }
        if out.address.as_slice() != own_address {
            total_to_others = total_to_others.saturating_add(out.lovelace);
        }
    }

    if total_to_others > max_lovelace_per_tx {
        return Err(SignerError::PolicyViolation(format!(
            "tx sends {total_to_others} lovelace to non-self addresses; cap is {max_lovelace_per_tx}"
        )));
    }

    Ok(())
}

/// Skip a single CBOR value (any type, including nested structures).
fn skip_cbor_value(decoder: &mut minicbor::Decoder<'_>) -> Result<(), SignerError> {
    use minicbor::data::Type;

    match decoder.datatype().map_err(|e| SignerError::CborError(format!("{e}")))? {
        Type::Bool => { decoder.bool().map_err(|e| SignerError::CborError(format!("{e}")))?; }
        Type::Null => { decoder.null().map_err(|e| SignerError::CborError(format!("{e}")))?; }
        Type::U8 | Type::U16 | Type::U32 | Type::U64 => {
            decoder.u64().map_err(|e| SignerError::CborError(format!("{e}")))?;
        }
        Type::I8 | Type::I16 | Type::I32 | Type::I64 => {
            decoder.i64().map_err(|e| SignerError::CborError(format!("{e}")))?;
        }
        Type::Bytes => {
            decoder.bytes().map_err(|e| SignerError::CborError(format!("{e}")))?;
        }
        Type::String => {
            decoder.str().map_err(|e| SignerError::CborError(format!("{e}")))?;
        }
        Type::Array => {
            let len = decoder.array().map_err(|e| SignerError::CborError(format!("{e}")))?;
            if let Some(n) = len {
                for _ in 0..n {
                    skip_cbor_value(decoder)?;
                }
            }
        }
        Type::Map => {
            let len = decoder.map().map_err(|e| SignerError::CborError(format!("{e}")))?;
            if let Some(n) = len {
                for _ in 0..n {
                    skip_cbor_value(decoder)?; // key
                    skip_cbor_value(decoder)?; // value
                }
            }
        }
        Type::Tag => {
            decoder.tag().map_err(|e| SignerError::CborError(format!("{e}")))?;
            skip_cbor_value(decoder)?;
        }
        other => {
            return Err(SignerError::CborError(format!("unsupported CBOR type: {:?}", other)));
        }
    }
    Ok(())
}

/// Ed25519 signing using the extended key (kL || kR).
///
/// Implements the Ed25519 signing algorithm directly using curve25519-dalek,
/// matching pycardano's libsodium-based implementation:
///   r = scalar_reduce(SHA512(kR || message))
///   R = r * G
///   k = scalar_reduce(SHA512(R || public_key || message))
///   S = (k * kL + r) mod l
///   signature = R || S
fn ed25519_sign(key: &ExtendedKey, message: &[u8]) -> Result<[u8; 64], SignerError> {
    let pub_key = key.public_key();

    // r = SHA512(kR || message) reduced to a scalar mod l
    let r_hash = Sha512::new()
        .chain_update(&key.k_right)
        .chain_update(message)
        .finalize();
    let mut r_wide = [0u8; 64];
    r_wide.copy_from_slice(&r_hash);
    let r = Scalar::from_bytes_mod_order_wide(&r_wide);

    // R = r * G (basepoint multiplication)
    let big_r = EdwardsPoint::mul_base(&r).compress();

    // k = SHA512(R || public_key || message) reduced to a scalar mod l
    let k_hash = Sha512::new()
        .chain_update(big_r.as_bytes())
        .chain_update(&pub_key)
        .chain_update(message)
        .finalize();
    let mut k_wide = [0u8; 64];
    k_wide.copy_from_slice(&k_hash);
    let k = Scalar::from_bytes_mod_order_wide(&k_wide);

    // S = (k * kL + r) mod l
    // Use from_bytes_mod_order for kL — the mod-l reduction is mathematically correct
    // because scalar multiplication on the curve is inherently mod l
    let kl_scalar = Scalar::from_bytes_mod_order(key.k_left);
    let s = (k * kl_scalar) + r;

    // Signature = R || S
    let mut sig = [0u8; 64];
    sig[..32].copy_from_slice(big_r.as_bytes());
    sig[32..].copy_from_slice(s.as_bytes());

    Ok(sig)
}

/// Build a signed Cardano transaction CBOR.
///
/// Format: [body, witness_set, true, auxiliary_data]
/// witness_set: { 0: [[vkey, signature]] }
fn build_signed_tx(
    body_cbor: &[u8],
    pub_key: &[u8; 32],
    signature: &[u8; 64],
    auxiliary_data: &Option<Vec<u8>>,
) -> Result<Vec<u8>, SignerError> {
    let mut buf = Vec::with_capacity(body_cbor.len() + 200);

    // Array of 4 elements
    buf.push(0x84);

    // Element 0: transaction body (raw CBOR, pass through)
    buf.extend_from_slice(body_cbor);

    // Element 1: witness set — { 0: [[vkey, sig]] }
    buf.push(0xA1); // map(1)
    buf.push(0x00); // key: 0 (vkey witnesses)

    buf.push(0x81); // array(1) — one witness

    buf.push(0x82); // array(2) — [vkey, sig]

    // vkey: 32 bytes
    buf.push(0x58); // bytes, 1-byte length
    buf.push(0x20); // 32
    buf.extend_from_slice(pub_key);

    // signature: 64 bytes
    buf.push(0x58); // bytes, 1-byte length
    buf.push(0x40); // 64
    buf.extend_from_slice(signature);

    // Element 2: is_valid = true
    buf.push(0xF5);

    // Element 3: auxiliary_data (null if none)
    match auxiliary_data {
        Some(aux) => buf.extend_from_slice(aux),
        None => buf.push(0xF6), // null
    }

    Ok(buf)
}

/// Blake2b-256 hash (32 bytes).
fn blake2b_256(data: &[u8]) -> [u8; 32] {
    use blake2::Digest;
    let mut hasher = Blake2b::<U32>::new();
    Digest::update(&mut hasher, data);
    let result = hasher.finalize();
    let mut out = [0u8; 32];
    out.copy_from_slice(&result);
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_blake2b_256() {
        let hash = blake2b_256(b"hello");
        assert_eq!(hash.len(), 32);
        assert_ne!(hash, [0u8; 32]);
    }

    #[test]
    fn test_blake2b_256_deterministic() {
        let h1 = blake2b_256(b"test data");
        let h2 = blake2b_256(b"test data");
        assert_eq!(h1, h2);
    }
}
