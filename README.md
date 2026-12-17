# GrantLapse

GrantLapse is an open-source Kubernetes operator for temporary, independently approved database access.
Every approved request receives a unique login. At expiry or revocation, the operator ends sessions,
removes that login and deletes its credential Secret.

- [Project website](https://grantlapse.ahmershah.dev)
- [Documentation](https://github.com/ahmershahdev/grantlapse/wiki)
- [Public v0.1.0 preview](https://github.com/ahmershahdev/grantlapse/releases/tag/v0.1.0)

## Features

- Kubernetes resources for database endpoints, access policies and access requests.
- PostgreSQL, MySQL and SQL Server grant adapters.
- OIDC dashboard, independent approval and early revocation.
- Append-only audit history, CSV export, signed webhooks and email notifications.
- Helm chart and signed AMD64 and ARM64 images with SBOMs.

## Installation

See the [Helm chart](charts/grantlapse/README.md) and [installation guide](https://github.com/ahmershahdev/grantlapse/wiki/Installation-and-configuration).
Configure Kubernetes, a database admin Secret and an OIDC issuer for an authenticated installation.

## Development

Run `./mvnw verify` and, in `web/`, `npm ci`, `npm run lint`, `npm test` and `npm run build:dashboard`.
Review the [roadmap](docs/roadmap.md), [threat model](docs/threat-model.md) and [contributing guide](CONTRIBUTING.md).

Maintained by [Ahmer Shah](https://ahmershah.dev) · [support@ahmershah.dev](mailto:support@ahmershah.dev).

[Apache-2.0](LICENSE).
