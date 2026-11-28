//! AES-128-CBC segment decryption matching HLS EXT-X-KEY:METHOD=AES-128.
//!
//! Original Go implementation (dwl/crypto.Decrypt) used AES/CBC/PKCS5Padding with
//! IV = 16-byte big-endian index when EXT-X-KEY carries no IV attribute. We keep
//! that as a fallback but prefer the spec value (media sequence number), because
//! using the segment index breaks on playlists whose window does not start at 0.
use aes::cipher::{block_padding::Pkcs7, BlockDecryptMut, KeyIvInit};
use crate::error::{Error, Result};

type Aes128CbcDec = cbc::Decryptor<aes::Aes128>;

#[derive(Clone, Default)]
pub struct AesKey {
    pub key: Vec<u8>,
    pub iv: [u8; 16],
    pub method: String,
}

/// 16-byte big-endian representation of a number, used for the implicit IV.
pub fn iv_from_number(seq: u64) -> [u8; 16] {
    let mut iv = [0u8; 16];
    iv[8..16].copy_from_slice(&seq.to_be_bytes());
    iv
}

pub fn iv_from_bytes(b: &[u8]) -> [u8; 16] {
    let mut iv = [0u8; 16];
    let n = b.len().min(16);
    iv[16 - n..].copy_from_slice(&b[b.len() - n..]);
    iv
}

impl AesKey {
    pub fn new(key: Vec<u8>, iv: [u8; 16], method: &str) -> Self {
        Self { key, iv, method: method.to_string() }
    }

    pub fn is_none(&self) -> bool {
        self.method.eq_ignore_ascii_case("NONE") || self.key.is_empty()
    }

    /// Decrypt one segment. Tolerates missing / garbage padding like the original
    /// implementation did (it returned the decrypted buffer as-is on success and
    /// the caller wrote whatever came back).
    pub fn decrypt(&self, data: &[u8]) -> Result<Vec<u8>> {
        if self.is_none() {
            return Ok(data.to_vec());
        }
        if data.is_empty() {
            return Ok(Vec::new());
        }
        if data.len() % 16 != 0 {
            // Not a ciphertext block multiple: return as-is so a mis-detected
            // encryption does not destroy the segment.
            return Ok(data.to_vec());
        }
        let mut buf = data.to_vec();
        let dec = Aes128CbcDec::new_from_slices(&self.key, &self.iv)
            .map_err(|e| Error::Crypto(format!("bad key/iv: {e}")))?;
        match dec.decrypt_padded_mut::<Pkcs7>(&mut buf) {
            Ok(plain) => Ok(plain.to_vec()),
            Err(_) => {
                // Padding mismatch (common with a wrong implicit IV). Decrypt
                // without unpadding and let the merge step decide.
                let mut raw = data.to_vec();
                let dec = Aes128CbcDec::new_from_slices(&self.key, &self.iv)
                    .map_err(|e| Error::Crypto(format!("bad key/iv: {e}")))?;
                let out = dec
                    .decrypt_padded_mut::<aes::cipher::block_padding::NoPadding>(&mut raw)
                    .map_err(|e| Error::Crypto(format!("decrypt: {e}")))?;
                Ok(out.to_vec())
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use aes::cipher::{BlockEncryptMut, KeyIvInit};

    #[test]
    fn iv_is_big_endian() {
        let iv = iv_from_number(0x1234);
        assert_eq!(iv[14], 0x12);
        assert_eq!(iv[15], 0x34);
        assert_eq!(&iv[..14], &[0u8; 14]);
    }

    #[test]
    fn roundtrip_pkcs7() {
        type Enc = cbc::Encryptor<aes::Aes128>;
        let key = [7u8; 16];
        let iv = [3u8; 16];
        let plain = b"hello m3u8 segment payload".to_vec();
        let enc = Enc::new_from_slices(&key, &iv).unwrap();
        let ct = enc.encrypt_padded_vec_mut::<Pkcs7>(&plain);
        let k = AesKey::new(key.to_vec(), iv, "AES-128");
        assert_eq!(k.decrypt(&ct).unwrap(), plain);
    }

    #[test]
    fn none_method_passthrough() {
        let k = AesKey::new(vec![], [0u8; 16], "NONE");
        assert_eq!(k.decrypt(b"abc").unwrap(), b"abc".to_vec());
    }
}
