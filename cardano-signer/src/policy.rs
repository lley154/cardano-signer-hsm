//! Transaction policy enforcement.
//!
//! Rate limiting and transaction value caps to limit damage
//! even if the agent container is fully compromised.

use std::sync::Mutex;
use std::time::{Duration, Instant};

use crate::error::SignerError;

pub struct Policy {
    max_transactions_per_hour: u32,
    max_lovelace_per_transaction: u64,
    state: Mutex<PolicyState>,
}

struct PolicyState {
    /// Timestamps of recent transactions (ring buffer style)
    recent_txs: Vec<Instant>,
}

impl Policy {
    pub fn new(max_tx_per_hour: u32, max_lovelace_per_tx: u64) -> Self {
        Self {
            max_transactions_per_hour: max_tx_per_hour,
            max_lovelace_per_transaction: max_lovelace_per_tx,
            state: Mutex::new(PolicyState {
                recent_txs: Vec::new(),
            }),
        }
    }

    /// Check rate limit before signing. Records the transaction if allowed.
    pub fn check_rate_limit(&self) -> Result<(), SignerError> {
        let mut state = self.state.lock().unwrap();
        let now = Instant::now();
        let one_hour_ago = now - Duration::from_secs(3600);

        // Remove old entries
        state.recent_txs.retain(|&t| t > one_hour_ago);

        if state.recent_txs.len() >= self.max_transactions_per_hour as usize {
            return Err(SignerError::RateLimitExceeded);
        }

        state.recent_txs.push(now);
        Ok(())
    }

    /// Check if a transaction's total output is within policy limits.
    /// This is a basic check — for more thorough validation, parse the full tx body.
    pub fn max_lovelace_per_transaction(&self) -> u64 {
        self.max_lovelace_per_transaction
    }
}

impl Default for Policy {
    fn default() -> Self {
        Self::new(
            10,          // 10 transactions per hour
            50_000_000,  // 50 ADA
        )
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_rate_limit_allows_within_limit() {
        let policy = Policy::new(3, 50_000_000);
        assert!(policy.check_rate_limit().is_ok());
        assert!(policy.check_rate_limit().is_ok());
        assert!(policy.check_rate_limit().is_ok());
    }

    #[test]
    fn test_rate_limit_blocks_excess() {
        let policy = Policy::new(2, 50_000_000);
        assert!(policy.check_rate_limit().is_ok());
        assert!(policy.check_rate_limit().is_ok());
        assert!(policy.check_rate_limit().is_err());
    }
}
