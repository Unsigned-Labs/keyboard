//! Nostr kind 30078 (NIP-78) BIP-340 Schnorr signature verification for static registry catalogs.
//! Pure Rust (zero external crypto dependencies beyond `sha2`), shared by `packtool`, Linux, and core.

use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};

/// Pinned Unsigned Labs x-only secp256k1 public key (`npub12ucpp6c0g070cffu9z2c9rfsha5nnvzk8p8ze3ny3aqqj6k2aa8q0c52sm`).
pub const UNSIGNED_REGISTRY_PUBKEY: &str =
    "573010eb0f43fcfc253c2895828d30bf6939b056384e2cc6648f40096acaef4e";

/// NIP-78 Application-Specific Data event kind used for signed registry catalog manifests.
pub const REGISTRY_EVENT_KIND: u32 = 30078;

/// Parameterized replaceable `d` tag identifying Keyboard by Unsigned's static pack catalog.
pub const REGISTRY_EVENT_D_TAG: &str = "unsigned-keyboard-registry-catalog";

#[derive(Debug, Clone, Deserialize, Serialize)]
pub struct NostrEvent {
    pub id: String,
    pub pubkey: String,
    pub created_at: u64,
    pub kind: u32,
    pub tags: Vec<Vec<String>>,
    pub content: String,
    pub sig: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct VerifiedCatalogSignature {
    pub event_id: String,
    pub pubkey: String,
    pub created_at: u64,
    pub catalog_sha256: String,
}

/// Verifies that `sig_json` is a valid Nostr kind 30078 event signed by `expected_pubkey_hex`
/// attesting to the exact SHA-256 digest of `catalog_bytes`, with `created_at >= min_created_at`.
pub fn verify_catalog_signature(
    catalog_bytes: &[u8],
    sig_json: &str,
    expected_pubkey_hex: &str,
    min_created_at: u64,
) -> Result<VerifiedCatalogSignature, String> {
    let expected_pubkey = expected_pubkey_hex.trim().to_ascii_lowercase();
    let pubkey_bytes = decode_hex_32(&expected_pubkey).ok_or("invalid expected pubkey hex")?;

    let event: NostrEvent =
        serde_json::from_str(sig_json).map_err(|e| format!("invalid catalog signature JSON: {e}"))?;

    if event.kind != REGISTRY_EVENT_KIND {
        return Err(format!(
            "unexpected signature event kind {} (expected {})",
            event.kind, REGISTRY_EVENT_KIND
        ));
    }
    if event.pubkey.to_ascii_lowercase() != expected_pubkey {
        return Err("catalog signature pubkey does not match Unsigned Labs key".into());
    }
    if event.created_at < min_created_at {
        return Err(format!(
            "catalog signature rollback rejected (created_at {} < {})",
            event.created_at, min_created_at
        ));
    }

    let catalog_sha256 = sha256_hex(catalog_bytes);
    let has_d_tag = event
        .tags
        .iter()
        .any(|t| t.len() >= 2 && t[0] == "d" && t[1] == REGISTRY_EVENT_D_TAG);
    if !has_d_tag {
        return Err(format!("catalog signature missing [\"d\", \"{REGISTRY_EVENT_D_TAG}\"] tag"));
    }
    let has_x_tag = event
        .tags
        .iter()
        .any(|t| t.len() >= 2 && t[0] == "x" && t[1].eq_ignore_ascii_case(&catalog_sha256));
    if !has_x_tag {
        return Err("catalog SHA-256 does not match signature event x tag".into());
    }

    let content_json: serde_json::Value = serde_json::from_str(&event.content)
        .map_err(|e| format!("invalid signature event content JSON: {e}"))?;
    let content_sha = content_json
        .get("catalog_sha256")
        .and_then(|v| v.as_str())
        .ok_or("signature content missing catalog_sha256")?;
    if !content_sha.eq_ignore_ascii_case(&catalog_sha256) {
        return Err("catalog SHA-256 does not match signature content".into());
    }

    // Recompute canonical NIP-01 event id: sha256([0, pubkey, created_at, kind, tags, content]).
    let canonical = serde_json::to_string(&(
        0u8,
        &event.pubkey,
        event.created_at,
        event.kind,
        &event.tags,
        &event.content,
    ))
    .map_err(|e| format!("failed to serialize NIP-01 commitment: {e}"))?;
    let computed_id = sha256_bytes(canonical.as_bytes());
    let claimed_id = decode_hex_32(&event.id).ok_or("invalid signature event id hex")?;
    if computed_id != claimed_id {
        return Err("catalog signature event id mismatch".into());
    }

    let sig_bytes = decode_hex_64(&event.sig).ok_or("invalid BIP-340 signature hex")?;
    if !bip340_verify(&pubkey_bytes, &computed_id, &sig_bytes) {
        return Err("invalid BIP-340 Schnorr signature on catalog".into());
    }

    Ok(VerifiedCatalogSignature {
        event_id: encode_hex(&computed_id),
        pubkey: expected_pubkey,
        created_at: event.created_at,
        catalog_sha256,
    })
}

pub fn sha256_bytes(data: &[u8]) -> [u8; 32] {
    let mut h = Sha256::new();
    h.update(data);
    h.finalize().into()
}

pub fn sha256_hex(data: &[u8]) -> String {
    encode_hex(&sha256_bytes(data))
}

fn encode_hex(bytes: &[u8]) -> String {
    let mut out = String::with_capacity(bytes.len() * 2);
    for b in bytes {
        use std::fmt::Write;
        let _ = write!(out, "{b:02x}");
    }
    out
}

fn decode_hex_n<const N: usize>(s: &str) -> Option<[u8; N]> {
    if s.len() != N * 2 {
        return None;
    }
    let bytes = s.as_bytes();
    let mut out = [0u8; N];
    for i in 0..N {
        let hi = hex_val(bytes[2 * i])?;
        let lo = hex_val(bytes[2 * i + 1])?;
        out[i] = (hi << 4) | lo;
    }
    Some(out)
}

fn decode_hex_32(s: &str) -> Option<[u8; 32]> {
    decode_hex_n::<32>(s)
}

fn decode_hex_64(s: &str) -> Option<[u8; 64]> {
    decode_hex_n::<64>(s)
}

fn hex_val(b: u8) -> Option<u8> {
    match b {
        b'0'..=b'9' => Some(b - b'0'),
        b'a'..=b'f' => Some(b - b'a' + 10),
        b'A'..=b'F' => Some(b - b'A' + 10),
        _ => None,
    }
}

// ---------------------------------------------------------------------------
// Pure-Rust BIP-340 Schnorr signature verification over secp256k1
// ---------------------------------------------------------------------------

/// 256-bit unsigned integer stored as 4 little-endian 64-bit limbs.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
struct U256([u64; 4]);

// secp256k1 prime p = 2^256 - 2^32 - 977
const P: U256 = U256([
    0xFFFF_FFFE_FFFF_FC2F,
    0xFFFF_FFFF_FFFF_FFFF,
    0xFFFF_FFFF_FFFF_FFFF,
    0xFFFF_FFFF_FFFF_FFFF,
]);

// (p + 1) / 4 for square root mod p
const P_PLUS_1_DIV_4: U256 = U256([
    0xFFFF_FFFF_BFFF_FF0C,
    0xFFFF_FFFF_FFFF_FFFF,
    0xFFFF_FFFF_FFFF_FFFF,
    0x3FFF_FFFF_FFFF_FFFF,
]);

// secp256k1 group order n
const N: U256 = U256([
    0xBFD2_5E8C_D036_4141,
    0xBAAE_DCE6_AF48_A03B,
    0xFFFF_FFFF_FFFF_FFFE,
    0xFFFF_FFFF_FFFF_FFFF,
]);

// Generator G = (GX, GY)
const GX: U256 = U256([
    0x59F2_815B_16F8_1798,
    0x029B_FCDB_2DCE_28D9,
    0x55A0_6295_CE87_0B07,
    0x79BE_667E_F9DC_BBAC,
]);

const GY: U256 = U256([
    0x9C47_D08F_FB10_D4B8,
    0xFD17_B448_A685_5419,
    0x5DA4_FBFC_0E11_08A8,
    0x483A_DA77_26A3_C465,
]);

const ZERO: U256 = U256([0, 0, 0, 0]);
const ONE: U256 = U256([1, 0, 0, 0]);
const SEVEN: U256 = U256([7, 0, 0, 0]);

impl U256 {
    fn from_be_bytes(b: &[u8; 32]) -> Self {
        let mut limbs = [0u64; 4];
        for (i, limb) in limbs.iter_mut().enumerate() {
            let off = (3 - i) * 8;
            *limb = u64::from_be_bytes([
                b[off], b[off + 1], b[off + 2], b[off + 3], b[off + 4], b[off + 5], b[off + 6],
                b[off + 7],
            ]);
        }
        Self(limbs)
    }

    fn is_zero(self) -> bool {
        self.0 == [0, 0, 0, 0]
    }

    fn is_odd(self) -> bool {
        (self.0[0] & 1) == 1
    }

    fn bit(self, idx: usize) -> bool {
        ((self.0[idx / 64] >> (idx % 64)) & 1) == 1
    }

    fn cmp_val(self, other: Self) -> std::cmp::Ordering {
        for i in (0..4).rev() {
            match self.0[i].cmp(&other.0[i]) {
                std::cmp::Ordering::Equal => continue,
                ord => return ord,
            }
        }
        std::cmp::Ordering::Equal
    }

    fn gte(self, other: Self) -> bool {
        self.cmp_val(other) != std::cmp::Ordering::Less
    }

    fn add_with_carry(self, other: Self) -> (Self, bool) {
        let mut out = [0u64; 4];
        let mut carry = 0u128;
        for i in 0..4 {
            let sum = self.0[i] as u128 + other.0[i] as u128 + carry;
            out[i] = sum as u64;
            carry = sum >> 64;
        }
        (Self(out), carry != 0)
    }

    fn sub_with_borrow(self, other: Self) -> (Self, bool) {
        let mut out = [0u64; 4];
        let mut borrow = 0u128;
        for i in 0..4 {
            let a = self.0[i] as u128;
            let b = other.0[i] as u128 + borrow;
            if a >= b {
                out[i] = (a - b) as u64;
                borrow = 0;
            } else {
                out[i] = ((1u128 << 64) + a - b) as u64;
                borrow = 1;
            }
        }
        (Self(out), borrow != 0)
    }
}

fn mod_add(a: U256, b: U256, m: U256) -> U256 {
    let (sum, carry) = a.add_with_carry(b);
    if carry || sum.gte(m) {
        sum.sub_with_borrow(m).0
    } else {
        sum
    }
}

fn mod_sub(a: U256, b: U256, m: U256) -> U256 {
    let (diff, borrow) = a.sub_with_borrow(b);
    if borrow {
        diff.add_with_carry(m).0
    } else {
        diff
    }
}

/// Fast reduction modulo secp256k1 prime p = 2^256 - (2^32 + 977).
fn fe_mul(a: U256, b: U256) -> U256 {
    let mut t = [0u64; 8];
    for i in 0..4 {
        let mut carry = 0u128;
        for j in 0..4 {
            let prod = (a.0[i] as u128) * (b.0[j] as u128) + (t[i + j] as u128) + carry;
            t[i + j] = prod as u64;
            carry = prod >> 64;
        }
        t[i + 4] = carry as u64;
    }
    // 2^256 ≡ c (mod p), where c = 2^32 + 977 = 0x1000003D1.
    const C: u128 = 0x1_0000_03D1;
    let mut r = [0u64; 5];
    let mut carry = 0u128;
    for i in 0..4 {
        let v = (t[i] as u128) + (t[i + 4] as u128) * C + carry;
        r[i] = v as u64;
        carry = v >> 64;
    }
    r[4] = carry as u64;

    // Reduce r[4] * 2^256 ≡ r[4] * C (mod p).
    let mut out = [0u64; 4];
    let mut c2 = (r[4] as u128) * C;
    for i in 0..4 {
        let v = (r[i] as u128) + c2;
        out[i] = v as u64;
        c2 = v >> 64;
    }
    let mut res = U256(out);
    if c2 != 0 {
        // One more tiny carry * C
        let extra = U256([(c2 * C) as u64, ((c2 * C) >> 64) as u64, 0, 0]);
        let (s, ov) = res.add_with_carry(extra);
        res = if ov || s.gte(P) { s.sub_with_borrow(P).0 } else { s };
    }
    while res.gte(P) {
        res = res.sub_with_borrow(P).0;
    }
    res
}

fn fe_sq(a: U256) -> U256 {
    fe_mul(a, a)
}

fn fe_pow(mut base: U256, exp: U256) -> U256 {
    let mut acc = ONE;
    for bit in 0..256 {
        if exp.bit(bit) {
            acc = fe_mul(acc, base);
        }
        base = fe_sq(base);
    }
    acc
}

fn fe_inv(a: U256) -> U256 {
    // a^(p - 2) mod p
    let p_minus_2 = P.sub_with_borrow(U256([2, 0, 0, 0])).0;
    fe_pow(a, p_minus_2)
}

/// Jacobian projective point (X, Y, Z) representing affine (X/Z^2, Y/Z^3); Z=0 is infinity.
#[derive(Clone, Copy)]
struct JacPoint {
    x: U256,
    y: U256,
    z: U256,
}

impl JacPoint {
    const INFINITY: Self = Self { x: ZERO, y: ONE, z: ZERO };

    fn from_affine(x: U256, y: U256) -> Self {
        Self { x, y, z: ONE }
    }

    fn is_infinity(self) -> bool {
        self.z.is_zero()
    }

    fn double(self) -> Self {
        if self.is_infinity() || self.y.is_zero() {
            return Self::INFINITY;
        }
        // Standard a = 0 doubling formulas (2009-bl):
        let xx = fe_sq(self.x);
        let yy = fe_sq(self.y);
        let yyyy = fe_sq(yy);
        let xy2 = fe_mul(self.x, yy);
        let s = mod_add(xy2, xy2, P);
        let s = mod_add(s, s, P); // 4 * X * Y^2
        let m = mod_add(mod_add(xx, xx, P), xx, P); // 3 * X^2
        let x3 = mod_sub(fe_sq(m), mod_add(s, s, P), P);
        let eight_yyyy = {
            let two = mod_add(yyyy, yyyy, P);
            let four = mod_add(two, two, P);
            mod_add(four, four, P)
        };
        let y3 = mod_sub(fe_mul(m, mod_sub(s, x3, P)), eight_yyyy, P);
        let yz = fe_mul(self.y, self.z);
        let z3 = mod_add(yz, yz, P);
        Self { x: x3, y: y3, z: z3 }
    }

    fn add(self, other: Self) -> Self {
        if self.is_infinity() {
            return other;
        }
        if other.is_infinity() {
            return self;
        }
        let z1z1 = fe_sq(self.z);
        let z2z2 = fe_sq(other.z);
        let u1 = fe_mul(self.x, z2z2);
        let u2 = fe_mul(other.x, z1z1);
        let s1 = fe_mul(self.y, fe_mul(other.z, z2z2));
        let s2 = fe_mul(other.y, fe_mul(self.z, z1z1));
        if u1 == u2 {
            if s1 == s2 {
                return self.double();
            } else {
                return Self::INFINITY;
            }
        }
        let h = mod_sub(u2, u1, P);
        let hh = fe_sq(h);
        let hhh = fe_mul(h, hh);
        let r = mod_sub(s2, s1, P);
        let u1hh = fe_mul(u1, hh);
        let x3 = mod_sub(mod_sub(fe_sq(r), hhh, P), mod_add(u1hh, u1hh, P), P);
        let y3 = mod_sub(fe_mul(r, mod_sub(u1hh, x3, P)), fe_mul(s1, hhh), P);
        let z3 = fe_mul(fe_mul(self.z, other.z), h);
        Self { x: x3, y: y3, z: z3 }
    }

    fn to_affine(self) -> Option<(U256, U256)> {
        if self.is_infinity() {
            return None;
        }
        let z_inv = fe_inv(self.z);
        let z_inv2 = fe_sq(z_inv);
        let z_inv3 = fe_mul(z_inv2, z_inv);
        Some((fe_mul(self.x, z_inv2), fe_mul(self.y, z_inv3)))
    }
}

fn scalar_mul(point: JacPoint, scalar: U256) -> JacPoint {
    let mut acc = JacPoint::INFINITY;
    for bit in (0..256).rev() {
        acc = acc.double();
        if scalar.bit(bit) {
            acc = acc.add(point);
        }
    }
    acc
}

fn lift_x(x: U256) -> Option<(U256, U256)> {
    if x.gte(P) {
        return None;
    }
    let c = mod_add(fe_mul(fe_sq(x), x), SEVEN, P);
    let y = fe_pow(c, P_PLUS_1_DIV_4);
    if fe_sq(y) != c {
        return None;
    }
    let even_y = if y.is_odd() { mod_sub(P, y, P) } else { y };
    Some((x, even_y))
}

fn tagged_hash(tag: &[u8], parts: &[&[u8]]) -> [u8; 32] {
    let tag_hash = sha256_bytes(tag);
    let mut h = Sha256::new();
    h.update(tag_hash);
    h.update(tag_hash);
    for p in parts {
        h.update(p);
    }
    h.finalize().into()
}

/// Verifies a BIP-340 Schnorr signature (`sig` = 64 bytes) for 32-byte `msg` under 32-byte x-only `pubkey`.
pub fn bip340_verify(pubkey: &[u8; 32], msg: &[u8; 32], sig: &[u8; 64]) -> bool {
    let px = U256::from_be_bytes(pubkey);
    let Some((px, py)) = lift_x(px) else {
        return false;
    };
    let r_bytes: [u8; 32] = sig[..32].try_into().unwrap();
    let s_bytes: [u8; 32] = sig[32..].try_into().unwrap();
    let r = U256::from_be_bytes(&r_bytes);
    let s = U256::from_be_bytes(&s_bytes);
    if r.gte(P) || s.gte(N) {
        return false;
    }
    let e_hash = tagged_hash(b"BIP0340/challenge", &[&r_bytes, pubkey, msg]);
    let mut e = U256::from_be_bytes(&e_hash);
    if e.gte(N) {
        e = e.sub_with_borrow(N).0;
    }
    let neg_e = if e.is_zero() { ZERO } else { mod_sub(N, e, N) };

    let g = JacPoint::from_affine(GX, GY);
    let p = JacPoint::from_affine(px, py);
    let r_point = scalar_mul(g, s).add(scalar_mul(p, neg_e));
    let Some((rx, ry)) = r_point.to_affine() else {
        return false;
    };
    !ry.is_odd() && rx == r
}

#[cfg(test)]
mod tests {
    use super::*;

    fn hex32(s: &str) -> [u8; 32] {
        decode_hex_32(s).expect("valid 32-byte hex")
    }

    fn hex64(s: &str) -> [u8; 64] {
        decode_hex_64(s).expect("valid 64-byte hex")
    }

    #[test]
    fn bip340_official_valid_vectors_pass() {
        // BIP-340 test vector 0
        assert!(bip340_verify(
            &hex32("F9308A019258C31049344F85F89D5229B531C845836F99B08601F113BCE036F9"),
            &hex32("0000000000000000000000000000000000000000000000000000000000000000"),
            &hex64("E907831F80848D1069A5371B402410364BDF1C5F8307B0084C55F1CE2DCA821525F66A4A85EA8B71E482A74F382D2CE5EBEEE8FDB2172F477DF4900D310536C0"),
        ));
        // BIP-340 test vector 1
        assert!(bip340_verify(
            &hex32("DFF1D77F2A671C5F36183726DB2341BE58FEAE1DA2DECED843240F7B502BA659"),
            &hex32("243F6A8885A308D313198A2E03707344A4093822299F31D0082EFA98EC4E6C89"),
            &hex64("6896BD60EEAE296DB48A229FF71DFE071BDE413E6D43F917DC8DCF8C78DE33418906D11AC976ABCCB20B091292BFF4EA897EFCB639EA871CFA95F6DE339E4B0A"),
        ));
        // BIP-340 test vector 2
        assert!(bip340_verify(
            &hex32("DD308AFEC5777E13121FA72B9CC1B7CC0139715309B086C960E18FD969774EB8"),
            &hex32("7E2D58D8B3BCDF1ABADEC7829054F90DDA9805AAB56C77333024B9D0A508B75C"),
            &hex64("5831AAEED7B44BB74E5EAB94BA9D4294C49BCF2A60728D8B4C200F50DD313C1BAB745879A5AD954A72C45A91C3A51D3C7ADEA98D82F8481E0E1E03674A6F3FB7"),
        ));
    }

    #[test]
    fn bip340_official_invalid_vectors_fail() {
        // Vector 5: public key not on curve
        assert!(!bip340_verify(
            &hex32("EEFDEA4CDB677750A420FEE807EACF21EB9898AE79B9768766E4FAA04A2D4A34"),
            &hex32("243F6A8885A308D313198A2E03707344A4093822299F31D0082EFA98EC4E6C89"),
            &hex64("6CFF5C3BA86C69EA4B7376F31A9BCB4F74C1976089B2D9963DA2E5543E17776969E89B4C5564D00349106B8497785DD7D1D713A8AE82B32FA79D5F7FC407D39B"),
        ));
        // Vector 6: has_even_y(R) is false
        assert!(!bip340_verify(
            &hex32("DFF1D77F2A671C5F36183726DB2341BE58FEAE1DA2DECED843240F7B502BA659"),
            &hex32("243F6A8885A308D313198A2E03707344A4093822299F31D0082EFA98EC4E6C89"),
            &hex64("FFF97BD5755EEEA420453A14355235D382F6472F8568A18B2F057A14602975563CC27944640AC607CD107AE10923D9EF7A73C643E166BE5EBEAFA34B1AC553E2"),
        ));
        // Vector 11: s == n (out of range)
        assert!(!bip340_verify(
            &hex32("DFF1D77F2A671C5F36183726DB2341BE58FEAE1DA2DECED843240F7B502BA659"),
            &hex32("243F6A8885A308D313198A2E03707344A4093822299F31D0082EFA98EC4E6C89"),
            &hex64("6896BD60EEAE296DB48A229FF71DFE071BDE413E6D43F917DC8DCF8C78DE3341FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEBAAEDCE6AF48A03BBFD25E8CD0364141"),
        ));
        // Bit flip in signature of vector 0
        assert!(!bip340_verify(
            &hex32("F9308A019258C31049344F85F89D5229B531C845836F99B08601F113BCE036F9"),
            &hex32("0000000000000000000000000000000000000000000000000000000000000000"),
            &hex64("E907831F80848D1069A5371B402410364BDF1C5F8307B0084C55F1CE2DCA821525F66A4A85EA8B71E482A74F382D2CE5EBEEE8FDB2172F477DF4900D310536C1"),
        ));
    }

    /// Minimal test-only BIP-340 signer (deterministic nonce, secret key = 3) for Nostr event tests.
    fn sign_test_event(catalog_bytes: &[u8], created_at: u64) -> (String, String) {
        let d_raw = U256([3, 0, 0, 0]); // BIP-340 vector 0 secret key = 3
        let g = JacPoint::from_affine(GX, GY);
        let (px, py) = scalar_mul(g, d_raw).to_affine().unwrap();
        let d = if py.is_odd() { mod_sub(N, d_raw, N) } else { d_raw };
        let pubkey_hex = encode_hex(&u256_to_be(px));

        let catalog_sha = sha256_hex(catalog_bytes);
        let tags = vec![
            vec!["d".to_string(), REGISTRY_EVENT_D_TAG.to_string()],
            vec!["x".to_string(), catalog_sha.clone()],
            vec!["v".to_string(), "1".to_string()],
        ];
        let content = serde_json::json!({
            "catalog_sha256": catalog_sha,
            "schema_version": 1,
            "packs": 1
        })
        .to_string();
        let canonical =
            serde_json::to_string(&(0u8, &pubkey_hex, created_at, REGISTRY_EVENT_KIND, &tags, &content))
                .unwrap();
        let msg = sha256_bytes(canonical.as_bytes());
        let id_hex = encode_hex(&msg);

        // Deterministic k0 = H("test-nonce", msg) mod n
        let k_hash = sha256_bytes(&msg);
        let mut k0 = U256::from_be_bytes(&k_hash);
        if k0.gte(N) {
            k0 = k0.sub_with_borrow(N).0;
        }
        let (rx, ry) = scalar_mul(g, k0).to_affine().unwrap();
        let k = if ry.is_odd() { mod_sub(N, k0, N) } else { k0 };
        let r_bytes = u256_to_be(rx);
        let p_bytes = u256_to_be(px);
        let e_hash = tagged_hash(b"BIP0340/challenge", &[&r_bytes, &p_bytes, &msg]);
        let mut e = U256::from_be_bytes(&e_hash);
        if e.gte(N) {
            e = e.sub_with_borrow(N).0;
        }
        let ed = scalar_mul_mod_n(e, d);
        let s = mod_add(k, ed, N);
        let mut sig = [0u8; 64];
        sig[..32].copy_from_slice(&r_bytes);
        sig[32..].copy_from_slice(&u256_to_be(s));

        let event = NostrEvent {
            id: id_hex,
            pubkey: pubkey_hex.clone(),
            created_at,
            kind: REGISTRY_EVENT_KIND,
            tags,
            content,
            sig: encode_hex(&sig),
        };
        (pubkey_hex, serde_json::to_string(&event).unwrap())
    }

    fn u256_to_be(v: U256) -> [u8; 32] {
        let mut out = [0u8; 32];
        for i in 0..4 {
            out[(3 - i) * 8..(4 - i) * 8].copy_from_slice(&v.0[i].to_be_bytes());
        }
        out
    }

    fn scalar_mul_mod_n(a: U256, b: U256) -> U256 {
        let mut acc = ZERO;
        let mut addend = a;
        for bit in 0..256 {
            if b.bit(bit) {
                acc = mod_add(acc, addend, N);
            }
            addend = mod_add(addend, addend, N);
        }
        acc
    }

    #[test]
    fn verifies_nostr_kind_30078_catalog_event_and_rejects_tampering_or_rollback() {
        let catalog = br#"{"schema_version":1,"packs":[]}"#;
        let (pubkey, sig_json) = sign_test_event(catalog, 1_765_000_000);
        let verified = verify_catalog_signature(catalog, &sig_json, &pubkey, 1_765_000_000).unwrap();
        assert_eq!(verified.pubkey, pubkey);
        assert_eq!(verified.created_at, 1_765_000_000);
        assert_eq!(verified.catalog_sha256, sha256_hex(catalog));

        // Tampered catalog fails
        assert!(verify_catalog_signature(br#"{"schema_version":1,"packs":[1]}"#, &sig_json, &pubkey, 0).is_err());
        // Wrong pubkey fails
        assert!(verify_catalog_signature(catalog, &sig_json, UNSIGNED_REGISTRY_PUBKEY, 0).is_err());
        // Rollback fails
        assert!(verify_catalog_signature(catalog, &sig_json, &pubkey, 1_765_000_001).is_err());
    }
}
