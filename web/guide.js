export const repository = "https://github.com/ahmershahdev/grantlapse";
export const maintainer = {
  name: "Ahmer Shah",
  website: "https://ahmershah.dev",
  email: "support@ahmershah.dev",
};
export const summary =
  "Request, approve and automatically remove temporary PostgreSQL, MySQL and SQL Server access with GrantLapse, an open-source Kubernetes operator.";
export const resources = [
  [
    "DatabaseServer",
    "Where access lives",
    "Identifies a PostgreSQL, MySQL or SQL Server endpoint. The administrator credential is referenced by the name of a Secret in the same namespace.",
  ],
  [
    "AccessPolicy",
    "Who can ask",
    "Names the requesters, approvers, existing database role and maximum grant duration. A request refers to this policy by name.",
  ],
  [
    "AccessRequest",
    "Why and for how long",
    "Records the policy, duration and reason for one request. Its status tracks the access lifecycle.",
  ],
];
export const lifecycle = [
  [
    "Confirm the request",
    "Submit a policy, duration and reason. Kubernetes stamps the requester. Confirm the request using your own identity.",
  ],
  [
    "Approve the grant",
    "A different approver named in the policy reviews the request. Approval creates a temporary database login and stores its password in an owned Secret.",
  ],
  [
    "End access",
    "At expiry, the operator disconnects sessions and removes the login and Secret. The requester, an approver or a configured administrator can revoke access early.",
  ],
];
export const emergency =
  "For urgent access, set spec.emergency to true and explain the incident. A confirmed request raises a Kubernetes Warning Event. It still needs independent approval.";
export const example = `apiVersion: grantlapse.ahmershah.dev/v1alpha1
kind: AccessRequest
metadata:
  name: quarterly-review
spec:
  policyRef: reporting-reader
  durationMinutes: 60
  reason: Verify the quarterly report`;

export function llmsIndex(origin) {
  const path = new URL(repository).pathname;
  const source = "https://raw.githubusercontent.com" + path + "/main";
  const wiki = "https://raw.githubusercontent.com/wiki" + path;
  return `# GrantLapse

> ${summary}

Base URL: ${origin}/

GrantLapse v1.0.0 is the stable release. Managing real access requires a configured Kubernetes operator, database endpoints and an identity provider.

## Documentation

- [Resource guide](${origin}/guide): Overview of the three Kubernetes custom resources and request lifecycle.
- [Full text guide](${origin}/llms-full.txt): Machine-readable deployment, access, security and audit documentation.
- [Project README](${source}/README.md): Screenshots, architecture, data model and technology stack.
- [Installation](${wiki}/Installation-and-configuration.md): Helm, TLS, Kubernetes identities and OIDC.
- [Access workflow](${wiki}/Access-workflow.md): Request, approval, credentials and expiry.
- [Architecture](${wiki}/Architecture-and-data-model.md): Resource model, grant state machine and audit database ERD.
- [Audit and notifications](${wiki}/Audit-and-notifications.md): Ledger, filters, delivery settings and metrics.
- [Security model](${source}/docs/threat-model.md): Trust boundaries and executable abuse checks.
- [Three-engine demo](${source}/docs/demo.md): Five independent clients exercise the combined deployment.
- [Database administrator permissions](${source}/docs/database-permissions.md): Tested dedicated-account privileges for each engine.

## Optional

- [Artifact Hub Helm chart](https://artifacthub.io/packages/helm/grantlapse/grantlapse): Signed OCI package and verified publisher.
- [Artifact Hub OLM operator](https://artifacthub.io/packages/olm/grantlapse-olm/grantlapse): Verified publisher and bundle metadata.
- [OLM bundle](${source}/olm/README.md): Own-namespace operator installation.
- [Stable release](${repository}/releases/tag/v1.0.0): Signed images, Helm chart, archives and checksums.
- [Roadmap](${source}/docs/roadmap.md): Implemented milestones and release status.
- [Contributing](${source}/CONTRIBUTING.md): Build, testing and contribution workflow.
`;
}

export function plainGuide(origin) {
  return `# GrantLapse

> ${summary}

## Project status

GrantLapse v1.0.0 is the stable release. The public website hosts the guide and dashboard shell. A configured Kubernetes installation and OIDC identity provider are needed for real grants.
The release includes a Helm chart, signed Linux AMD64 and ARM64 images, SPDX SBOMs, SLSA provenance and signed downloadable archives.

## Installation

Kubernetes 1.34 or later and Helm are required. Install the signed OCI chart:

\`\`\`bash
helm upgrade --install grantlapse oci://ghcr.io/ahmershahdev/charts/grantlapse \\
  --version 1.0.0 \\
  --namespace grantlapse --create-namespace
\`\`\`

Configure a TLS-verified database endpoint, admin Secret, predefined role and AccessPolicy. Use the tested [database administrator permissions](${repository}/blob/main/docs/database-permissions.md). For the Angular dashboard, configure the Kubernetes API server to trust the OIDC issuer and map usernames used by the policy. Set web.oidcAuthority, web.oidcClientId and operator.audience in Helm. Register the configured HTTPS origin plus /dashboard/ as the authorization-code redirect URI.

${resources.map(([kind, , body]) => "## " + kind + "\n\n" + body).join("\n\n")}

## Request lifecycle

${lifecycle.map(([title, body]) => "- **" + title + "** — " + body).join("\n")}

${emergency}

The legal phases are Requested, Approved, Active, Expired, Revoked, Denied and Failed. The controller reconciles overdue or unfinished removals after restarts.

## Request example

\`\`\`yaml
${example}
\`\`\`

## Supported database engines

CI verifies the shared grant contract on PostgreSQL 17–19, MySQL 8.4 and 9.7, and SQL Server 2022 and 2025.
PostgreSQL also sets native password expiry. MySQL and SQL Server depend on a running reconciler to enforce the grant deadline. If owned database objects prevent removal, the account stays disabled while cleanup is retried.

## Access API

- GET /v1/dashboard returns the actor's permitted policies and requests.
- POST /v1/dashboard/requests submits an access request using the actor's own token.
- POST /v1/requests/NAME/decision accepts an action, current uid and resourceVersion for confirmation, approval, denial or revocation.
- GET /v1/requests/NAME/credential?uid=UID reveals credentials only to the owner of an active grant.
- GET /v1/audit filters the actor's audit history by phase, request and time, and supports CSV export.

The REST API is served by the Quarkus operator and requires HTTPS and explicit bearer authentication. No database credentials or bearer tokens appear in the public guide.
Submission JSON contains id (UUID), policy, durationMinutes, reason and optional emergency. Decision JSON contains uid, resourceVersion and action. A stale decision returns HTTP 409.

## Audit and notifications

An optional TLS-verified PostgreSQL audit database is migrated with Flyway. Lifecycle history is projected into an append-only ledger, with authorized filtering and CSV export.
The notification outbox supports HMAC-signed HTTPS webhooks and SMTP email with required STARTTLS and up to eight attempts. Event UUIDs identify deliveries for deduplication. Prometheus metrics and alerts monitor failed and overdue removals.

Configure the dedicated audit database using QUARKUS_DATASOURCE__AUDIT__JDBC_URL, QUARKUS_DATASOURCE__AUDIT__USERNAME and QUARKUS_DATASOURCE__AUDIT__PASSWORD. Configure GRANTLAPSE_NOTIFICATIONS_WEBHOOK_URL, GRANTLAPSE_NOTIFICATIONS_WEBHOOK_SECRET and/or GRANTLAPSE_NOTIFICATIONS_EMAIL using a runtime Secret. The webhook signing secret must contain at least 32 characters. SMTP uses standard Quarkus mailer settings.

## Technology and verification

Java 21, Quarkus 4, Quarkus Operator SDK, JDBC, Flyway, PostgreSQL, Angular 22, TypeScript, Node.js 24, Kubernetes and Helm.
Build with ./mvnw verify and run npm ci, npm run lint, npm test and npm run build:dashboard in web/. Testcontainers, kind, Playwright, axe-core and GitHub Actions cover the engine contract, admissions, cleanup, browser workflow and chart installation. SQL Server Developer tests require the Microsoft container license opt-in.

## Security boundaries

Admission stamps the authenticated requester, and approval requires a different policy-authorized identity. SQL identifiers are validated and quoted per engine. Temporary passwords live in owned immutable Kubernetes Secrets. The dashboard uses OIDC with PKCE, origin and fetch metadata checks, nonce CSP, rate limiting, and no-store authenticated responses.
Namespace administrators must protect policy, status and Secret access. Never use the public documentation site as a production database access control endpoint.

## More documentation

- [Resource guide](${origin}/guide)
- [Documentation index](${origin}/llms.txt)
- [Source and README](${repository})
- [GitHub wiki](${repository}/wiki)
- [Helm chart](${repository}/blob/main/charts/grantlapse/README.md)
- [Security model](${repository}/blob/main/docs/threat-model.md)
- [Roadmap](${repository}/blob/main/docs/roadmap.md)

Maintainer: ${maintainer.name} — ${maintainer.website}
Contact: ${maintainer.email}
License: Apache-2.0
`;
}
