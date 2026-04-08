//! Application state holding the provisioned key material.

use std::sync::{Arc, RwLock};
use std::time::Instant;

use zeroize::Zeroize;

use crate::derivation::ExtendedKey;
use crate::policy::Policy;

/// Thread-safe application state.
#[derive(Clone)]
pub struct AppState {
    inner: Arc<Inner>,
}

struct Inner {
    key: RwLock<Option<ProvisionedKey>>,
    policy: Policy,
    start_time: Instant,
}

/// The provisioned key and derived address.
pub struct ProvisionedKey {
    pub key: ExtendedKey,
    pub address: String,
    pub network: String,
}

impl Drop for ProvisionedKey {
    fn drop(&mut self) {
        // ExtendedKey already implements Zeroize via derive
        // Address is not sensitive (it's public), but clear it anyway
        self.address.zeroize();
        self.network.zeroize();
    }
}

impl AppState {
    pub fn new(policy: Policy) -> Self {
        Self {
            inner: Arc::new(Inner {
                key: RwLock::new(None),
                policy,
                start_time: Instant::now(),
            }),
        }
    }

    pub fn is_provisioned(&self) -> bool {
        self.inner.key.read().unwrap().is_some()
    }

    pub fn uptime_seconds(&self) -> u64 {
        self.inner.start_time.elapsed().as_secs()
    }

    pub fn policy(&self) -> &Policy {
        &self.inner.policy
    }

    /// Provision the key. Returns Err if already provisioned.
    pub fn provision(&self, key: ProvisionedKey) -> Result<(), ()> {
        let mut guard = self.inner.key.write().unwrap();
        if guard.is_some() {
            return Err(());
        }
        *guard = Some(key);
        Ok(())
    }

    /// Read access to the provisioned key.
    /// The callback receives a reference; the key never leaves the lock.
    pub fn with_key<F, R>(&self, f: F) -> Option<R>
    where
        F: FnOnce(&ProvisionedKey) -> R,
    {
        let guard = self.inner.key.read().unwrap();
        guard.as_ref().map(f)
    }
}
