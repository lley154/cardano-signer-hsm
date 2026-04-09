//! CIP-1852 Icarus-style BIP32-Ed25519 key derivation for Cardano.
//!
//! Derivation path: m / 1852' / 1815' / 0' / 0 / 0
//!
//! Reference: https://cips.cardano.org/cip/CIP-1852

use blake2::digest::consts::U28;
use blake2::digest::Digest;
use blake2::Blake2b;
use hmac::{Hmac, Mac as HmacMac};
use pbkdf2::pbkdf2_hmac;
use sha2::Sha512;
use zeroize::{Zeroize, Zeroizing};

use crate::error::SignerError;

/// Convert a BIP39 mnemonic sentence to its raw entropy bytes.
fn mnemonic_to_entropy(mnemonic: &str) -> Result<Vec<u8>, SignerError> {
    let parsed = bip39::Mnemonic::parse_normalized(mnemonic)
        .map_err(|e| SignerError::InvalidMnemonic(format!("{e}")))?;
    Ok(parsed.to_entropy())
}

/// 96-byte extended master key: kL(32) || kR(32) || chainCode(32)
const MASTER_KEY_LEN: usize = 96;
const KEY_LEN: usize = 32;
const EXTENDED_KEY_LEN: usize = 64;

/// Hardened index offset
const HARDENED: u32 = 0x80000000;

/// CIP-1852 derivation path: m / 1852' / 1815' / 0' / 0 / 0
const DERIVATION_PATH: [u32; 5] = [
    1852 + HARDENED, // purpose
    1815 + HARDENED, // coin_type (Cardano)
    0 + HARDENED,    // account
    0,               // chain (external)
    0,               // address_index
];

/// Extended key material: private key (kL || kR) + chain code
#[derive(Zeroize)]
#[zeroize(drop)]
pub struct ExtendedKey {
    /// kL (32 bytes) - Ed25519 private scalar (clamped)
    pub k_left: [u8; KEY_LEN],
    /// kR (32 bytes) - right half used in child derivation
    pub k_right: [u8; KEY_LEN],
    /// Chain code (32 bytes)
    pub chain_code: [u8; KEY_LEN],
}

impl ExtendedKey {
    /// Returns the 64-byte extended signing key (kL || kR) for the Shelley envelope.
    pub fn extended_private_key(&self) -> Zeroizing<[u8; EXTENDED_KEY_LEN]> {
        let mut key = Zeroizing::new([0u8; EXTENDED_KEY_LEN]);
        key[..KEY_LEN].copy_from_slice(&self.k_left);
        key[KEY_LEN..].copy_from_slice(&self.k_right);
        key
    }

    /// Derive the Ed25519 public key from the private scalar.
    pub fn public_key(&self) -> [u8; KEY_LEN] {
        use curve25519_dalek::scalar::Scalar;
        use curve25519_dalek::constants::ED25519_BASEPOINT_TABLE;

        let scalar = Scalar::from_bytes_mod_order(self.k_left);
        let point = &scalar * ED25519_BASEPOINT_TABLE;
        point.compress().to_bytes()
    }
}

/// Derive the Cardano payment key from a BIP39 mnemonic + passphrase.
///
/// Uses the Icarus V2 method:
/// 1. PBKDF2-HMAC-SHA512(password=mnemonic_utf8, salt=passphrase_utf8, iter=4096, dkLen=96)
/// 2. Ed25519 scalar clamping on first 32 bytes
/// 3. BIP32-Ed25519 child derivation along CIP-1852 path
pub fn derive_payment_key(
    mnemonic: &str,
    passphrase: &str,
) -> Result<ExtendedKey, SignerError> {
    let master = derive_master_key(mnemonic, passphrase)?;
    derive_child_key(master)
}

/// Step 1: Derive the 96-byte master key from mnemonic + passphrase via PBKDF2.
///
/// Icarus derivation (as implemented by pycardano, Yoroi, Eternl):
///   password = passphrase UTF-8 bytes (empty string if no passphrase)
///   salt     = raw entropy bytes (from mnemonic)
///   iterations = 4096, dkLen = 96
fn derive_master_key(
    mnemonic: &str,
    passphrase: &str,
) -> Result<ExtendedKey, SignerError> {
    let entropy = mnemonic_to_entropy(mnemonic)?;
    let mut master = Zeroizing::new([0u8; MASTER_KEY_LEN]);

    pbkdf2_hmac::<Sha512>(
        passphrase.as_bytes(),
        &entropy,
        4096,
        master.as_mut(),
    );

    let mut key = ExtendedKey {
        k_left: [0u8; KEY_LEN],
        k_right: [0u8; KEY_LEN],
        chain_code: [0u8; KEY_LEN],
    };

    key.k_left.copy_from_slice(&master[..KEY_LEN]);
    key.k_right.copy_from_slice(&master[KEY_LEN..2 * KEY_LEN]);
    key.chain_code.copy_from_slice(&master[2 * KEY_LEN..]);

    // Ed25519 scalar clamping
    clamp_scalar(&mut key.k_left);

    Ok(key)
}

/// Apply Ed25519 scalar clamping to the left 32 bytes.
fn clamp_scalar(k: &mut [u8; KEY_LEN]) {
    k[0] &= 0xF8;
    k[31] &= 0x1F;
    k[31] |= 0x40;
}

/// Step 2: Derive child key along the CIP-1852 path.
fn derive_child_key(mut parent: ExtendedKey) -> Result<ExtendedKey, SignerError> {
    for &index in &DERIVATION_PATH {
        parent = derive_child(&parent, index)?;
    }
    Ok(parent)
}

/// BIP32-Ed25519 child key derivation for a single level.
///
/// Hardened (index >= 2^31): HMAC-SHA512(chain_code, 0x00 || kL || kR || index_le)
/// Non-hardened (index < 2^31): HMAC-SHA512(chain_code, 0x02 || public_key || index_le)
fn derive_child(parent: &ExtendedKey, index: u32) -> Result<ExtendedKey, SignerError> {
    let index_bytes = index.to_le_bytes();
    let is_hardened = index >= HARDENED;

    // Compute Z and chain code using HMAC-SHA512
    let (z, child_chain_code) = if is_hardened {
        // Z: HMAC-SHA512(cc, 0x00 || kL || kR || index_le)
        let mut z_mac = <Hmac<Sha512> as HmacMac>::new_from_slice(&parent.chain_code)
            .map_err(|e| SignerError::DerivationError(format!("HMAC init: {e}")))?;
        HmacMac::update(&mut z_mac, &[0x00]);
        HmacMac::update(&mut z_mac, &parent.k_left);
        HmacMac::update(&mut z_mac, &parent.k_right);
        HmacMac::update(&mut z_mac, &index_bytes);
        let z_result = z_mac.finalize().into_bytes();

        // Chain code: HMAC-SHA512(cc, 0x01 || kL || kR || index_le)
        let mut cc_mac = <Hmac<Sha512> as HmacMac>::new_from_slice(&parent.chain_code)
            .map_err(|e| SignerError::DerivationError(format!("HMAC init: {e}")))?;
        HmacMac::update(&mut cc_mac, &[0x01]);
        HmacMac::update(&mut cc_mac, &parent.k_left);
        HmacMac::update(&mut cc_mac, &parent.k_right);
        HmacMac::update(&mut cc_mac, &index_bytes);
        let cc_result = cc_mac.finalize().into_bytes();

        (z_result, cc_result)
    } else {
        let pub_key = parent.public_key();

        // Z: HMAC-SHA512(cc, 0x02 || pub_key || index_le)
        let mut z_mac = <Hmac<Sha512> as HmacMac>::new_from_slice(&parent.chain_code)
            .map_err(|e| SignerError::DerivationError(format!("HMAC init: {e}")))?;
        HmacMac::update(&mut z_mac, &[0x02]);
        HmacMac::update(&mut z_mac, &pub_key);
        HmacMac::update(&mut z_mac, &index_bytes);
        let z_result = z_mac.finalize().into_bytes();

        // Chain code: HMAC-SHA512(cc, 0x03 || pub_key || index_le)
        let mut cc_mac = <Hmac<Sha512> as HmacMac>::new_from_slice(&parent.chain_code)
            .map_err(|e| SignerError::DerivationError(format!("HMAC init: {e}")))?;
        HmacMac::update(&mut cc_mac, &[0x03]);
        HmacMac::update(&mut cc_mac, &pub_key);
        HmacMac::update(&mut cc_mac, &index_bytes);
        let cc_result = cc_mac.finalize().into_bytes();

        (z_result, cc_result)
    };

    // Derive child kL: parent_kL + 8 * zL (mod 2^256)
    // zL is the first 28 bytes of Z, padded to 32
    let z_left = &z[..28];
    let child_k_left = add_scalar_28(&parent.k_left, z_left);

    // Derive child kR: parent_kR + zR (mod 2^256)
    // zR is the last 32 bytes of Z
    let z_right = &z[32..64];
    let child_k_right = add_256(&parent.k_right, z_right);

    // Child chain code is the last 32 bytes of the cc HMAC result
    let mut child_cc = [0u8; KEY_LEN];
    child_cc.copy_from_slice(&child_chain_code[32..64]);

    // No re-clamping needed for child keys — clamping is only on the master
    // But verify the child key is valid
    if child_k_left == [0u8; KEY_LEN] {
        return Err(SignerError::DerivationError(
            "derived zero child key".into(),
        ));
    }

    Ok(ExtendedKey {
        k_left: child_k_left,
        k_right: child_k_right,
        chain_code: child_cc,
    })
}

/// Add 8 * z_left_28 to kL (mod 2^256).
/// z_left_28 is 28 bytes; we multiply by 8 then add to the 32-byte scalar.
fn add_scalar_28(k_left: &[u8; KEY_LEN], z_left_28: &[u8]) -> [u8; KEY_LEN] {
    // Multiply z_left by 8: shift left 3 bits
    let mut z_times_8 = [0u8; KEY_LEN];
    let mut carry: u16 = 0;
    for i in 0..28 {
        let val = (z_left_28[i] as u16) * 8 + carry;
        z_times_8[i] = val as u8;
        carry = val >> 8;
    }
    if carry > 0 && 28 < KEY_LEN {
        z_times_8[28] = carry as u8;
    }

    // Add to kL mod 2^256
    add_256(k_left, &z_times_8)
}

/// Add two 32-byte little-endian integers mod 2^256.
fn add_256(a: &[u8; KEY_LEN], b: &[u8]) -> [u8; KEY_LEN] {
    let mut result = [0u8; KEY_LEN];
    let mut carry: u16 = 0;
    for i in 0..KEY_LEN {
        let bi = if i < b.len() { b[i] as u16 } else { 0 };
        let sum = a[i] as u16 + bi + carry;
        result[i] = sum as u8;
        carry = sum >> 8;
    }
    result
}

/// Derive a Cardano Shelley enterprise address (payment only, no staking).
///
/// Header byte: type (4 bits) || network_tag (4 bits)
///   type = 0b0110 (enterprise)
///   network: 0b0001 (mainnet) = 0x61, 0b0000 (testnet) = 0x60
pub fn derive_address(pub_key: &[u8; KEY_LEN], network: &str) -> Result<String, SignerError> {
    // Blake2b-224 hash of the public key
    let key_hash = blake2b_224(pub_key);

    // Enterprise address: type=6, network tag
    let network_tag: u8 = match network {
        "mainnet" => 1,
        _ => 0, // testnet/preprod/devnet all use 0
    };
    let header = 0x60 | network_tag;

    let mut address_bytes = Vec::with_capacity(29);
    address_bytes.push(header);
    address_bytes.extend_from_slice(&key_hash);

    // Bech32 encode
    let hrp = match network {
        "mainnet" => "addr",
        _ => "addr_test",
    };

    let hrp = bech32::Hrp::parse(hrp)
        .map_err(|e| SignerError::AddressError(format!("invalid HRP: {e}")))?;
    let encoded = bech32::encode::<bech32::Bech32>(hrp, &address_bytes)
        .map_err(|e| SignerError::AddressError(format!("bech32 encode: {e}")))?;

    Ok(encoded)
}

/// Decode a bech32-encoded Cardano address into its raw bytes (header + payload).
///
/// Validates that the HRP matches the expected network:
///   - `network = "mainnet"` requires HRP `addr`
///   - any other network requires HRP `addr_test`
///
/// Returns the raw address bytes suitable for direct comparison against the
/// address bytes encoded in a Cardano transaction output.
pub fn decode_address_bech32(s: &str, network: &str) -> Result<Vec<u8>, SignerError> {
    let (hrp, data) = bech32::decode(s)
        .map_err(|e| SignerError::AddressError(format!("invalid bech32 address: {e}")))?;

    let expected_hrp = match network {
        "mainnet" => "addr",
        _ => "addr_test",
    };

    if hrp.as_str() != expected_hrp {
        return Err(SignerError::AddressError(format!(
            "address HRP '{}' does not match network '{}' (expected '{}')",
            hrp.as_str(),
            network,
            expected_hrp
        )));
    }

    Ok(data)
}

/// Blake2b-224 hash (28 bytes), unkeyed.
fn blake2b_224(data: &[u8]) -> [u8; 28] {
    let mut hasher = Blake2b::<U28>::new();
    Digest::update(&mut hasher, data);
    let result = hasher.finalize();
    let mut out = [0u8; 28];
    out.copy_from_slice(&result);
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_clamp_scalar() {
        let mut k = [0xFF; KEY_LEN];
        clamp_scalar(&mut k);
        assert_eq!(k[0] & 0x07, 0, "low 3 bits should be cleared");
        assert_eq!(k[31] & 0xE0, 0x40, "high bits should be 010xxxxx");
    }

    #[test]
    fn test_add_256_basic() {
        let a = [1u8; KEY_LEN];
        let b = [2u8; KEY_LEN];
        let result = add_256(&a, &b);
        assert_eq!(result[0], 3);
    }

    #[test]
    fn test_add_256_carry() {
        let mut a = [0u8; KEY_LEN];
        a[0] = 0xFF;
        let mut b = [0u8; KEY_LEN];
        b[0] = 0x01;
        let result = add_256(&a, &b);
        assert_eq!(result[0], 0x00);
        assert_eq!(result[1], 0x01);
    }

    #[test]
    fn test_derive_master_key_deterministic() {
        let mnemonic = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon art";
        let passphrase = "";

        let key1 = derive_master_key(mnemonic, passphrase).unwrap();
        let key2 = derive_master_key(mnemonic, passphrase).unwrap();

        assert_eq!(key1.k_left, key2.k_left);
        assert_eq!(key1.k_right, key2.k_right);
        assert_eq!(key1.chain_code, key2.chain_code);
    }

    #[test]
    fn test_different_passphrase_different_key() {
        let mnemonic = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon art";

        let key1 = derive_payment_key(mnemonic, "").unwrap();
        let key2 = derive_payment_key(mnemonic, "secret").unwrap();

        assert_ne!(key1.k_left, key2.k_left);
    }

    #[test]
    fn test_public_key_derivation() {
        let mnemonic = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon art";
        let key = derive_payment_key(mnemonic, "").unwrap();
        let pub_key = key.public_key();

        // Public key should be 32 bytes and non-zero
        assert_ne!(pub_key, [0u8; KEY_LEN]);
    }

    #[test]
    fn test_address_format() {
        let mnemonic = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon art";
        let key = derive_payment_key(mnemonic, "").unwrap();
        let pub_key = key.public_key();

        let addr = derive_address(&pub_key, "preprod").unwrap();
        assert!(addr.starts_with("addr_test1"));

        let addr_main = derive_address(&pub_key, "mainnet").unwrap();
        assert!(addr_main.starts_with("addr1"));
    }

    #[test]
    fn test_child_derivation_step_by_step() {
        let mnemonic = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon art";
        let master = derive_master_key(mnemonic, "").unwrap();

        let expected_pubkeys = [
            "91311c1b45eb4673a732b413f54f2109796fefe8988b7e257f6d1ccf93e868c8", // m/1852'
            "d49c870a42d179d79669d1f51d4baf2aaa1d27ea832f617cf5a72aa5ae9f515a", // m/1852'/1815'
            "b3f8aad750c8f498d2882d1ecd74bf550e81870e89acaed82e8e10ef58718870", // m/1852'/1815'/0'
            "b18cd66579f62b2c41837b9d030cc4975a04ebe48849ed6f59ae645803022570", // m/1852'/1815'/0'/0
            "63c5d69570349e4233a0575811464f0e8a3fd329abe76e9bdc3d3f1b95982179", // m/1852'/1815'/0'/0/0
        ];

        let mut current = master;
        for (i, &index) in DERIVATION_PATH.iter().enumerate() {
            current = derive_child(&current, index).unwrap();
            let pub_key = hex::encode(current.public_key());
            assert_eq!(
                pub_key, expected_pubkeys[i],
                "public key mismatch at derivation step {i}"
            );
        }
    }

    #[test]
    fn test_master_key_matches_pycardano() {
        let mnemonic = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon art";
        let key = derive_master_key(mnemonic, "").unwrap();
        // Before clamping, kL from pycardano: b47ff3e63c17cd2e0504e4bfd52a98c47abde183ccd0738efc385e764fd91d4b
        // After clamping: b[0] &= 0xF8 → b0, b[31] &= 0x1F | 0x40 → 4b & 0x1F = 0b → 0b | 0x40 = 4b
        // Actually: 0xb4 & 0xF8 = 0xb0; 0x4b & 0x1F = 0x0b; 0x0b | 0x40 = 0x4b
        let expected_kl_clamped = "b07ff3e63c17cd2e0504e4bfd52a98c47abde183ccd0738efc385e764fd91d4b";
        assert_eq!(
            hex::encode(key.k_left), expected_kl_clamped,
            "kL mismatch after clamping"
        );
    }

    #[test]
    fn test_entropy_matches_pycardano() {
        let mnemonic = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon art";
        let entropy = mnemonic_to_entropy(mnemonic).unwrap();
        // pycardano produces all zeros for this mnemonic
        assert_eq!(hex::encode(&entropy), "0000000000000000000000000000000000000000000000000000000000000000");
    }

    /// Cross-validation against pycardano reference implementation.
    /// These addresses were derived using pycardano 0.12.x with:
    ///   HDWallet.from_mnemonic(mnemonic) → derive_from_path("m/1852'/1815'/0'/0/0")
    ///   → PaymentVerificationKey → Address(network=TESTNET)
    #[test]
    fn test_cross_validate_pycardano_no_passphrase() {
        let mnemonic = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon art";

        let key = derive_payment_key(mnemonic, "").unwrap();
        let pub_key = key.public_key();

        // Expected public key from pycardano
        let expected_pub_key = "63c5d69570349e4233a0575811464f0e8a3fd329abe76e9bdc3d3f1b95982179";
        assert_eq!(
            hex::encode(pub_key),
            expected_pub_key,
            "public key mismatch vs pycardano"
        );

        // Expected address from pycardano
        let addr = derive_address(&pub_key, "preprod").unwrap();
        let expected_addr = "addr_test1vqqt0pru382hy9vjlsxv3ye02z50sfvt8xunscg5pgden7cetfzyu";
        assert_eq!(
            addr, expected_addr,
            "address mismatch vs pycardano (no passphrase)"
        );
    }

    #[test]
    fn test_decode_address_bech32_roundtrip() {
        let mnemonic = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon art";
        let key = derive_payment_key(mnemonic, "").unwrap();
        let pub_key = key.public_key();

        let addr = derive_address(&pub_key, "preprod").unwrap();
        let bytes = decode_address_bech32(&addr, "preprod").unwrap();

        // 29 bytes for an enterprise address (1 header + 28 keyhash)
        assert_eq!(bytes.len(), 29);
        // Header byte: type=6 (enterprise), network=0 (testnet) → 0x60
        assert_eq!(bytes[0], 0x60);
    }

    #[test]
    fn test_decode_address_bech32_wrong_network() {
        let mnemonic = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon art";
        let key = derive_payment_key(mnemonic, "").unwrap();
        let pub_key = key.public_key();

        let testnet_addr = derive_address(&pub_key, "preprod").unwrap();
        // Decoding a testnet address as mainnet should fail
        assert!(decode_address_bech32(&testnet_addr, "mainnet").is_err());

        let mainnet_addr = derive_address(&pub_key, "mainnet").unwrap();
        // Decoding a mainnet address as preprod should fail
        assert!(decode_address_bech32(&mainnet_addr, "preprod").is_err());
    }

    #[test]
    fn test_decode_address_bech32_invalid() {
        assert!(decode_address_bech32("not_a_real_address", "preprod").is_err());
        assert!(decode_address_bech32("addr_test1invalid", "preprod").is_err());
    }

    #[test]
    fn test_cross_validate_pycardano_with_passphrase() {
        let mnemonic = "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon art";

        let key = derive_payment_key(mnemonic, "my-secret-passphrase").unwrap();
        let pub_key = key.public_key();

        // Expected public key from pycardano
        let expected_pub_key = "955c280de1df1faea13b5f55941292d4e2809fea35c8c2e432c298472804db5f";
        assert_eq!(
            hex::encode(pub_key),
            expected_pub_key,
            "public key mismatch vs pycardano (with passphrase)"
        );

        // Expected address from pycardano
        let addr = derive_address(&pub_key, "preprod").unwrap();
        let expected_addr = "addr_test1vzjg5mfyue3yzgw5yzx9ezlhuh5mn66zfs9cqwl5tj47ansv3tda2";
        assert_eq!(
            addr, expected_addr,
            "address mismatch vs pycardano (with passphrase)"
        );
    }
}
