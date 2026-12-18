<!-- markdownlint-disable MD033 -->
<p align="center">
  <img src="web/logo.svg" width="112" height="112" alt="GrantLapse logo">
</p>
<h1 align="center">GrantLapse</h1>
<p align="center">Temporary database access, independently approved and automatically removed.</p>
<p align="center">
  <a href="https://grantlapse.ahmershah.dev">Website</a> ·
  <a href="https://github.com/ahmershahdev/grantlapse/wiki">Documentation</a> ·
  <a href="https://artifacthub.io/packages/helm/grantlapse/grantlapse">Artifact Hub</a> ·
  <a href="https://github.com/ahmershahdev/grantlapse/releases/tag/v1.0.1">Stable release</a>
</p>
<!-- markdownlint-enable MD033 -->

[![CI][ci-badge]][ci] [![Release][release-badge]][release] [![Apache 2.0][license-badge]](LICENSE)
[![Artifact Hub][artifacthub-badge]][artifacthub]

GrantLapse is an open-source Kubernetes operator that issues a unique database login for each approved access request.
At expiry or revocation, it ends sessions, removes the login and deletes its credential Secret. It reconciles overdue
grants after restarts, so temporary accounts do not silently become permanent.

## Screenshots

The authenticated workspace screenshots use synthetic test identities and records.

| Project overview | Resource guide |
| :---: | :---: |
| ![GrantLapse homepage](docs/screenshots/overview.png) | ![Kubernetes resource guide](docs/screenshots/resource-guide.png) |
| **Access dashboard** | **Audit history and approvals** |
| ![Authenticated request workspace](docs/screenshots/dashboard.png) | ![Audit events and review actions](docs/screenshots/audit-history.png) |

## Capabilities

- Declarative `DatabaseServer`, `AccessPolicy` and `AccessRequest` resources with separate requester and approver identities.
- OIDC/PKCE dashboard for requesting, approval, revocation and time-limited credential retrieval.
- PostgreSQL, MySQL and SQL Server adapters with engine-specific login and session cleanup.
- Append-only audit history, filtered CSV exports, HMAC-signed webhook and email notifications with bounded retries.
- Signed AMD64 and ARM64 images, SPDX SBOMs, provenance, and a signed OCI Helm chart with TLS and scoped RBAC.

## Quick start

Use Kubernetes 1.34 or later and Helm to install the signed OCI chart (1.0.1).

```bash
helm upgrade --install grantlapse oci://ghcr.io/ahmershahdev/charts/grantlapse \
  --version 1.0.1 \
  --namespace grantlapse --create-namespace --wait --timeout 15m
```

Configure your database endpoint, predefined role, admin Secret and OIDC issuer before issuing real grants.
Use the dedicated [database administrator permissions](docs/database-permissions.md) for each engine.
The public website includes the guide and dashboard shell. A configured installation provides the authenticated workspace.
Read the [installation guide][install], [access workflow][workflow] and [Helm chart](charts/grantlapse/README.md).
See the [changelog](CHANGELOG.md) and chart reference for signature verification and offline installation.
The [Artifact Hub package][artifacthub] includes installation metadata, screenshots, Cosign signing and verified
publisher status.
The [OLM bundle](olm/README.md) provides an own-namespace installation of the headless operator.

## Architecture

```mermaid
flowchart LR
    User["Requester / approver"] --> UI["Angular workspace"]
    UI -->|OIDC PKCE| IdP["Identity provider"]
    UI -->|HTTPS bearer| API["Quarkus API"]
    API -->|TokenReview and requests| K8s["Kubernetes API: server, policy, request"]
    K8s -->|Admission review| API
    K8s -->|Watch| Controller["Grant reconciler"]
    Controller -->|Create, disable, drop login| DB[("PostgreSQL / MySQL / SQL Server")]
    Controller -->|Owned credential Secret| K8s
    Controller -->|Project lifecycle events| Audit[("PostgreSQL audit ledger")]
    Audit -->|Delivery outbox| Notify["Webhook / SMTP worker"]
    API -->|Authorized history| Audit
```

### Audit database schema

The Kubernetes resources hold grant state. PostgreSQL persists audit entries and notification delivery state.

```mermaid
erDiagram
    GRANTLAPSE_AUDIT ||--o{ GRANTLAPSE_NOTIFICATION : queues
    GRANTLAPSE_AUDIT {
        uuid id PK
        string namespace
        uuid request_uid
        string request_name
        string actor
        string phase
        timestamptz occurred_at
    }
    GRANTLAPSE_NOTIFICATION {
        uuid event_id PK, FK
        string channel PK
        integer attempts
        timestamptz next_attempt
        timestamptz lease_until
        timestamptz delivered_at
    }
```

See the [architecture and data model][architecture] for the CRD relationships and legal state transitions.

## Technology stack

| Layer | Technology |
| --- | --- |
| Backend | Java 21, Quarkus 4, Quarkus Operator SDK, Maven |
| Frontend | Angular 22, TypeScript 6, Node.js 24, OIDC/PKCE |
| Data | JDBC, PostgreSQL, MySQL, SQL Server, Flyway |
| Platform | Kubernetes, Helm, Docker, OCI, Cloudflare Workers |
| Quality | JUnit, Testcontainers, kind, Playwright, axe-core, SonarCloud, GitHub Actions |

The engine contract is tested against PostgreSQL 17–19, MySQL 8.4 and 9.7, and SQL Server 2022 and 2025.
SQL Server tests require the Microsoft container license opt-in.

## Documentation and development

- [Installation and configuration][install] · [Access workflow][workflow]
- [Architecture and data model][architecture] · [Audit and notifications][audit]
- [Security and operations][security] · [Development and release process][development]
- [Threat model](docs/threat-model.md) · [Roadmap](docs/roadmap.md) · [Contributing](CONTRIBUTING.md)
- [LLM documentation index](llms.txt) · [Full machine-readable guide](llms-full.txt)

Run `./mvnw verify` and, in `web/`, `npm ci`, `npm run lint`, `npm test` and `npm run build:dashboard`.
Regenerate the machine-readable guides with `npm run docs:llms` in `web/` when documentation changes.
The [v1.0.1 release][release] includes signed multi-architecture images, signed archives, a signed Helm chart and
a signed OLM bundle. Both [Helm][artifacthub] and [OLM][olm-artifacthub] are listed with verified publisher status.
The [three-engine demo](docs/demo.md) exercises five independent Docker clients and 100 concurrent dashboard reads.

## Project retrospective

- [Portfolio project page](https://ahmershah.dev/projects/grantlapse)
- [Narrated walkthrough](https://ahmershah.dev/projects/grantlapse/walkthrough-720.mp4)
- [Implementation case study](https://ahmershah.dev/blogs/grantlapse-case-study-temporary-database-access)
- [Technical article on password expiry and session cleanup](https://ahmershah.dev/blogs/database-password-expiry-is-only-the-start)

Version 1.0.1 is the final release. The source and published packages are retained for reference.
There is no active maintenance or planned future release.

Source mirrors of this repository are available on [GitLab](https://gitlab.com/ahmershahdev/grantlapse),
[Bitbucket](https://bitbucket.org/ahmershahdev/grantlapse) and [Codeberg](https://codeberg.org/ahmershahdev/grantlapse).

Maintained by [Ahmer Shah](https://ahmershah.dev) · [support@ahmershah.dev](mailto:support@ahmershah.dev)

[Apache-2.0 license](LICENSE) · [Security reporting](SECURITY.md)

[ci]: https://github.com/ahmershahdev/grantlapse/actions/workflows/ci.yml
[ci-badge]: https://github.com/ahmershahdev/grantlapse/actions/workflows/ci.yml/badge.svg?branch=main
[release]: https://github.com/ahmershahdev/grantlapse/releases/tag/v1.0.1
[release-badge]: https://img.shields.io/badge/release-v1.0.1-2b7256
[license-badge]: https://img.shields.io/badge/license-Apache--2.0-2b7256
[artifacthub]: https://artifacthub.io/packages/helm/grantlapse/grantlapse
[olm-artifacthub]: https://artifacthub.io/packages/olm/grantlapse-olm/grantlapse
[artifacthub-badge]: https://img.shields.io/endpoint?url=https%3A%2F%2Fartifacthub.io%2Fbadge%2Frepository%2Fgrantlapse
[install]: https://github.com/ahmershahdev/grantlapse/wiki/Installation-and-configuration
[workflow]: https://github.com/ahmershahdev/grantlapse/wiki/Access-workflow
[architecture]: https://github.com/ahmershahdev/grantlapse/wiki/Architecture-and-data-model
[audit]: https://github.com/ahmershahdev/grantlapse/wiki/Audit-and-notifications
[security]: https://github.com/ahmershahdev/grantlapse/wiki/Security-and-operations
[development]: https://github.com/ahmershahdev/grantlapse/wiki/Development-and-releases
