# Windows contacts snapshot: Ruve Media 0.1.35 candidate

Base: Windows Ruve Media 0.1.34 source. Windows bridge changes, not installed.

- The optional opening field is `syncV:1`. Older Android clients omit it and continue to receive exact legacy responses and query-only behavior. The new capability is advertised only in a ready response for an approved snapshot-mode nonce.
- Local permission and explicit per-session approval are required. The approval text distinguishes a snapshot of all eligible personal contact projections from legacy individual lookup. The scope is the existing authenticated IP pair and live lease. Bluetooth is not supported by the snapshot endpoint.
- `POST /contacts/sync`: exact version 1, lease ID, row offset, last boolean, and a bounded array of `{name,mask}` rows; mask is null or two masked prefix characters and two digits. Never transmit contact IDs, full numbers, photos, addresses, or account identities.
- Maximum 100 rows per frame and 5,000 rows in one complete snapshot. Ordered indices, no retries/replays within a lease, no pending results exposed. Final chunk makes the projection available atomically. Zero-row complete snapshots are valid.
- Maximum preparation time 20 seconds after approval. First accepted chunk arms a six-second heartbeat, extended only by valid frames and polls from the same paired peer. Absolute lease remains 60 seconds. Snapshot memory is retired on heartbeat lapse, close, permission withdrawal, pair revoke, or expiry. No export or file/clipboard persistence.
- Windows search uses the committed temporary snapshot and retains the existing three-letter minimum, request rate bound and ten-result limit. There is no query-only fallback while another snapshot is pending.
- Synthetic core and localhost paired TLS tests only. No live phone, real contact address book, production YASB helper, or remote account was involved.
