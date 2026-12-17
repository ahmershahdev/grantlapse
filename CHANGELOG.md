# Changelog

## 1.0.1

- Hide credential retrieval for requests pending deletion, matching the credential API's protection.
- Expand approval, credential, dashboard, audit and database failure-path coverage and publish reproducible coverage reports.

## 1.0.0

- Add the OLM operator bundle, scorecard and signed OCI bundle workflow.
- Document and exercise restricted database administrators for all three engines.
- Add a reproducible kind demo with five separate identities and approval, revocation and expiry scenarios.
- Improve social previews, offline recovery testing, proxy security tests and admission coverage.

## Chart 0.1.1 — application 0.1.0

- Added an OCI Helm distribution with Artifact Hub package metadata, screenshots, changelog and installation guide.
- Pin the signed v0.1.0 operator and dashboard image digests and verify the OCI chart with Sigstore Cosign.

## 0.1.0 — preview release

- Kubernetes-managed temporary PostgreSQL, MySQL and SQL Server access with independent approval and expiry.
- Angular dashboard with OIDC, credential retrieval, audit filtering and CSV export.
- Append-only PostgreSQL audit ledger, signed webhook notifications, email delivery and removal metrics.
- Public digest-pinned Helm chart, signed AMD64 and ARM64 images with SPDX SBOMs, and signed offline archives.

See the [v0.1.0 release](https://github.com/ahmershahdev/grantlapse/releases/tag/v0.1.0).
