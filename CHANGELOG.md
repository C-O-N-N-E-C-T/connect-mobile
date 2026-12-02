# Changelog

All notable changes to this project are documented here. Format: [Keep a Changelog](https://keepachangelog.com/en/1.1.0/); versions follow [Semantic Versioning](https://semver.org/).

## [0.4.0] - 2026-12-03

First tagged release (Jira OSP-94, VCTL-2). The same version is tagged in connect-backend and connect-web.

### Added
- OSP-94: GitHub Actions CI on every PR to `main` (JVM unit tests, `testDebugUnitTest`).
- OSP-74: Android app scaffold and Field Rescuer pre-deployment login (debug fake backend, Supabase gateway).
- OSP-75: session store encrypted with Tink + Android Keystore, and `DbKeyProvider`.
- OSP-76: reconnection sync gate (refresh before sync, queue preservation, lock on revoke).
- OSP-73: `OfflineGrantPolicy` (monotonic 72 h window) and biometric / PIN app lock.
- OSP-84: 18-byte BLE SOS codec v2.3, shared test vectors, `SosController` interfaces, mode selection.
- OSP-85: encrypted Room + SQLCipher local DB, victim observations outbox, automatic 30-day purge.
- OSP-92: SOS screens, mode selection, rescuer login redesign and UI polish.
- OSP-86: victim readiness checklist and standby start gate.
- OSP-87: standby foreground service, SOS state machine and `StandbySosController`, periodic self-check.

### Changed
- `local.properties` keys can also come from environment variables of the same name (`local.properties` wins). `CONNECT_FAKE_BACKEND` is parsed strictly: only `true` or `false`.
- `versionName` 0.1.0 → 0.4.0, `versionCode` 1 → 400.

[0.4.0]: https://github.com/C-O-N-N-E-C-T/connect-mobile/releases/tag/v0.4.0
