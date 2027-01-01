# DVMV2 portable secure bundle

## Codec contract

The optional password-protected DVMV2 export packages one captured portable
snapshot into exactly one STOCKS JSON and one DIVIEW_EXTRAS JSON.
The existing portable data contract is reused: holdings (including mixed
taxable/NISA quantities, explicit historical JPY acquisition amount and review
flag), watchlist, shareholder benefits, stock-climate overrides, yield
exclusions and dividend-history overrides. Device settings, market caches,
notification history and other data that were not in the legacy portable
export are not newly included. The old DVMV1 import/export remains available
and compatible; its fixed key is not equivalent to personal passphrase
protection. DVMV2 never uses this key.

DVMV2 is binary, not a zip archive. Maximum entire file is 50 MiB, including header
and tag. Big-endian header is exactly 37 bytes:

| Bytes | Contents |
| --- | --- |
| 0–4 | ASCII DVMV2 |
| 5–8 | int32 PBKDF2 iteration count, exactly 600000 |
| 9–24 | independent random 16-byte salt |
| 25–36 | independent random 12-byte nonce |
| 37–end | AES-256-GCM ciphertext and 16-byte authentication tag |

Key derivation is PBKDF2-HMAC-SHA256, 256-bit key, using the exact user's
passphrase (not trimmed) and that file's salt. The entire header is GCM AAD.
The fixed work factor prevents malformed files from forcing unbounded KDF work.
Version changes, including work-factor changes, require a new recognizable
format. No automatic fallback to legacy decryption for unsupported new files.

The authenticated plaintext body is:
- int64 exporter-device UTC epoch milliseconds (a timestamp, not proof of real time);
- 16-byte random generation UUID (two int64 words);
- tag byte 1, int32 positive STOCKS length, UTF-8 JSON bytes;
- tag byte 2, int32 positive DIVIEW_EXTRAS length, UTF-8 JSON bytes;
- no other data.

Exactly these two parts in this order are required. Both must pass GCM
authentication, size/shape/required fields and existing semantic parser validation
before any preview is returned. Duplicate/missing/wrong tags and trailing bytes
are rejected. Previous V1 payloads continue existing parser behavior.

## Privacy and failure behavior

The passphrase is mandatory only for DVMV2, 1–1024 UTF-16 code units with a
non-whitespace character. Users should use a long unique passphrase and keep it
offline; forgotten passwords cannot be recovered. Callers must clear their
temporary passphrase arrays in finally and must not save/log the password.
The codec has no disk/network/preferences API; transient decrypted byte buffers
are cleared on best-effort basis after use except the two payload buffers
required by the existing import preview. JVM strings/provider internals cannot
be reliably zeroed. A password is never uploaded as metadata.
Wrong passwords/tampered data fail without returning either part; errors are
sanitized. A cheap envelope shape check is not authentication.

A complete authenticated file represents one source generation and can be kept
with earlier generations. Drive immutable creation and retrieval verification,
user-confirmed restore and local interrupted-write recovery are separate
layers. Codec success alone does not prove upload, remote availability or
transactional local restore. No actual user data, Drive, Worker/R2 or S20 used
for codec testing. Actual Android API26/35 provider compatibility should be
verified by the synthetic fixture instrumentation test before release.
