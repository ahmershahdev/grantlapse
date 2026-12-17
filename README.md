# GrantLapse

Temporary database access that is requested, approved, and removed on time.

## The problem

Someone needs production data for an hour, so they get an account. A year later the account still works. Shared admin
passwords are worse, because the audit log cannot say who ran the query. Full access platforms solve this, but they
are a large product to run when all a team needs is access that ends.

## PostgreSQL access

- A namespaced Kubernetes request identifies the policy, duration and reason for access.
- Each approved request gets its own database login and an immutable Kubernetes Secret.
- At expiry the operator disables the login, ends its sessions and drops the role.
- After an outage, the operator reconciles existing requests and cleans up expired access.

## Public guide

Run `npm start` in `web/` to read the public guide at `http://127.0.0.1:4173`. Set `PUBLIC_ORIGIN` to configure
the canonical HTTPS origin. Pages, structured data, the sitemap and crawler files default to
`https://grantlapse.ahmershah.dev`.

After the first successful visit, the public site's service worker caches its offline fallback and versioned assets.
The page checks server reachability and restores navigation when the connection returns. Live pages remain uncached.
Crawler files and the worker script revalidate using content-derived ETags. The public site applies per-address
and total request limits per minute, configurable with `PUBLIC_RATE_LIMIT_PEER` and `PUBLIC_RATE_LIMIT_TOTAL`.

The public guide also supports Cloudflare Workers hosting. From `web/`, run `npm ci`,
`npm run build:worker` and `npx wrangler@4.175.0 deploy` using the project maintainer's
authorized Cloudflare account. The custom domain is `grantlapse.ahmershah.dev`. The Worker
uses the same server-rendered HTML, security headers and offline fallback, with a per-location
edge rate limit in addition to the server's per-replica quota.

## Access dashboard

Use Node 24.15 or newer from the Node 24 LTS line. In `web/`, run `npm ci`, `npm run build:dashboard` and
`npm start`. The Angular workspace is served at `/dashboard/`. Its sign-in configuration comes from
`OIDC_AUTHORITY`, `OIDC_CLIENT_ID` and `OPERATOR_ORIGIN`. Use an HTTPS issuer, a public authorization-code
client with PKCE and a redirect URI of `https://grantlapse.ahmershah.dev/dashboard/`. The operator origin must
use HTTPS with a trusted certificate. Add its CA through `NODE_EXTRA_CA_CERTS` when necessary.

Configure Kubernetes JWT authentication to accept the provider's ID token and map its username claim to the
same names used in AccessPolicy. The OIDC client ID must match the operator's `grantlapse.auth.audience`.
Give authorized requesters namespace-scoped create permission on AccessRequest. Submissions use the
requester's own token so admission stamps the authenticated identity. Review actions use the operator's
TokenReview and policy checks. The public guide is available without identity configuration.

## Audit history

Configure a dedicated PostgreSQL database with `QUARKUS_DATASOURCE__AUDIT__JDBC_URL`,
`QUARKUS_DATASOURCE__AUDIT__USERNAME` and `QUARKUS_DATASOURCE__AUDIT__PASSWORD` from runtime configuration.
Use a TLS-verified JDBC URL. Flyway creates the append-only ledger and projects Kubernetes lifecycle
events into it every ten seconds. The dashboard supports phase, request name and time filters with CSV
export. Requesters and decision actors see their records, while configured administrators can review
the namespace. Audit records contain identity and lifecycle data without database credentials.

With the audit database enabled, configure `GRANTLAPSE_NOTIFICATIONS_WEBHOOK_URL` and
`GRANTLAPSE_NOTIFICATIONS_WEBHOOK_SECRET` (at least 32 characters) for signed HTTPS notifications, or
`GRANTLAPSE_NOTIFICATIONS_EMAIL` for email. Set the standard Quarkus SMTP host, port, sender, username and
password through runtime configuration. SMTP uses required STARTTLS by default. New requests, expirations
and revocations are queued transactionally, retried up to eight times and identified by an event UUID.
Webhook consumers can verify the HMAC and deduplicate retries using the event ID. Emails contain no credentials.

Prometheus metrics are available on the operator's private management port 9000 at `/q/metrics`.
Use [the alert rules](docs/alerts.yml) to monitor failed removals, late cleanup and overdue grants.

## MySQL access

Register a `DatabaseServer` with engine `MySQL`, a TLS-verified MySQL 8.4 endpoint, and an admin Secret
in the same namespace. Use a predefined MySQL role with its default host `%` and at most 32 ASCII letters,
digits and underscores. Each approved request receives its own login and immutable Secret.
The operator locks the account, terminates sessions and drops it on expiry or revocation. MySQL has no
minute-level native login expiry, so a running reconciler is required to enforce the grant deadline.
Dependent views, routines, triggers and events are checked before dropping a MySQL account. If ownership
blocks removal, the login remains disabled, the objects remain intact and the reconciler reports the condition.

## SQL Server access

Register engine `SQLServer` with a TLS-verified SQL Server endpoint and a predefined database role.
The operator creates a login and a mapped database user, disables the login and ends sessions before removal.
SQL Server has no minute-level native login expiry. A running reconciler is required to enforce the deadline.
Its live container test is enabled only in environments where
`GRANTLAPSE_SQLSERVER_EULA=Y` indicates acceptance of the Microsoft SQL Server container license.
CI uses the repository variable of the same name.
The same container-backed grant contract runs against PostgreSQL and MySQL on every Maven verification.
The SQL Server fixture uses that contract when the license opt-in is set.
CI also checks PostgreSQL 18 and 19 and MySQL 9.7 using the engine fixtures. With the SQL Server opt-in,
CI checks its 2022 and 2025 container images.

## Status

The [Helm chart](charts/grantlapse) packages the namespaced operator, CRDs, HTTPS webhook and RBAC.
For a local installation, build the operator image and load it into a disposable kind cluster, then install with
`helm upgrade --install grantlapse charts/grantlapse -n grantlapse --create-namespace --set operator.image=IMAGE`.
See the [chart instructions](charts/grantlapse/README.md) for TLS, configuration and safe removal.

The Java 21 modules and web tooling build in CI. Run `./mvnw verify` from the repository root.
In `web/`, run `npm ci`, `npm run lint` and `npm test`.
PostgreSQL grants, authenticated policy review, emergency notices and early revocation are implemented.
Read the [security model](docs/threat-model.md) and track further engines and packaging in the [roadmap](docs/roadmap.md).

Install the namespaced `DatabaseServer`, `AccessPolicy` and `AccessRequest` schemas with
`kubectl apply -f operator/src/main/resources/crd`. The API validates request durations, policy fields and immutable
request specifications. Installing these definitions alone registers the resource types.

The core state machine checks every transition between request phases. Denied, expired, revoked and failed requests
are terminal.

The PostgreSQL adapter can create one login per request with a predefined role and native password expiry.
Its container tests exercise concurrent retries and check that an existing unrelated account is preserved.
The credential component creates one immutable Secret per request UID and verifies its ownership before reuse.
The grant issuer checks the requester, approver and duration before issuing access. Its integration test signs in to
PostgreSQL using the owned Secret, including after the Secret is recreated during a retry.
The removal adapter disables the login, ends existing sessions and drops the role. Owned objects block the drop
and leave the login disabled for a subsequent cleanup attempt.

Build the operator with `./mvnw verify` and start it with `java -jar operator/target/quarkus-app/quarkus-run.jar`.
It watches its current namespace, binds approved requests to a server UID, and schedules removal at the grant deadline.
Approval identities come from the protected status subresource. Restrict status writes to trusted controllers.
The PostgreSQL endpoint must present a certificate trusted by the operator JVM and valid for the registered host.

The admission endpoint binds `spec.requester` to the authenticated Kubernetes username on creation and checks it on
updates. Expose the operator's HTTPS listener through a Service on port 443 with a certificate for that Service.
Run `python scripts/render-admission.py NAMESPACE SERVICE < ca.crt | kubectl apply -f -` to register the fail-closed
webhook for requests in that namespace. The webhook protects the cleanup finalizer and rejects user-supplied owner
references. It recognizes the namespace's `grantlapse-operator` service account. Set
`GRANTLAPSE_AUTH_OPERATOR_IDENTITY` when deploying under a different service account.

For authenticated reviews, install `operator/src/main/resources/rbac/decision-authenticator.yaml` and bind its
ClusterRole to the operator service account. The permission lets the operator validate bearer tokens with Kubernetes.
Restrict ordinary users to creating and reading requests. Reserve policy, status, Secret and finalizer writes for
trusted administrators and controllers.

Send an HTTPS JSON POST to `/v1/requests/NAME/decision` on the operator serving the request's namespace. Include
the request's current `metadata.uid`, `metadata.resourceVersion` and an `action` as JSON fields named `uid`,
`resourceVersion` and `action`. Authenticate with an Authorization bearer token issued for
`grantlapse.ahmershah.dev`, configurable through `GRANTLAPSE_AUTH_AUDIENCE`.
The API accepts same-origin browser requests with explicit bearer authentication. It rejects foreign browser
origins and cross-site fetch metadata, has CORS disabled by default and sets decision responses to no-store.
Per-minute verification limits
default to 120 requests per peer and 1,200 per replica. Configure them with `GRANTLAPSE_AUTH_PEER_LIMIT` and
`GRANTLAPSE_AUTH_TOTAL_LIMIT`. HTTP 429 responses include a retry delay.
The requester first sends `confirm`. A different policy approver then sends `approve` or `deny` using
the refreshed resource version. A stale decision returns HTTP 409. Each actor needs their own token.

The requester, a current policy approver, or a member of the configured `GRANTLAPSE_AUTH_ADMIN_GROUP` can submit
`revoke` before expiry. The operator records the authenticated actor and time, disables the login, terminates its
sessions and removes the credential. An outstanding `status.credentialSecretRef` indicates cleanup is pending.

Set `spec.emergency` to `true` and supply the incident reason when requesting urgent access. After the requester
confirms, the operator publishes a namespaced Warning Event with reason `EmergencyAccessRequested`. Approvers can
watch these Events and read the reason on the AccessRequest. Emergency requests use the same approval rules and
expiry as ordinary access. Grant the operator `create` and `get` on `events.events.k8s.io` in its namespace.

To exercise the lifecycle, use a disposable kind cluster and run `python scripts/test-lifecycle.py kind-NAME --restart`
after building. The test provisions a TLS-enabled PostgreSQL container, opens a session using the request Secret,
stops the operator through expiry, and verifies that restart disconnects the session and removes the role and Secret.
It requires Docker, kubectl, Java 21 with keytool, OpenSSL and Python 3.11 or newer.

| Milestone | Target | Result |
| --- | --- | --- |
| M1 MVP: PostgreSQL grants that expire | 2027-06-06 | Request access with `kubectl`, approve it, and watch the user disappear on time. |
| M2 Identity and approval | 2027-06-20 | The rules hold even against a careful insider. |
| M3 MySQL and SQL Server | 2027-07-04 | Three engines, one behaviour. |
| M4 Web page and audit | 2027-07-18 | Usable by people who never touch kubectl. |
| M5 Packaging and v1.0.0 | 2027-08-01 | Someone else can install it from Artifact Hub. |

## Stack

Java 21, Quarkus 4, Quarkus Operator SDK, PostgreSQL, Flyway, Angular, TypeScript, Testcontainers, Helm, kind, GitHub
Actions.

Planned [Artifact Hub](https://artifacthub.io) listings: Helm chart, OLM operator.

## Out of scope

Proxying or recording queries, permanent accounts, creating database servers, secrets management for applications.

## Contributing

Read [CONTRIBUTING.md](CONTRIBUTING.md) first. Report security problems as described in [SECURITY.md](SECURITY.md).

## Maintainer

[Ahmer Shah](https://ahmershah.dev) ? [support@ahmershah.dev](mailto:support@ahmershah.dev)

## License

[Apache-2.0](LICENSE).
