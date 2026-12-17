# Security model

GrantLapse treats request authors, approvers and browser input as untrusted. Kubernetes authenticates users.
Namespace administrators choose policies, database endpoints, database roles and the operator service account.
The database administrator, Kubernetes control plane, operator runtime and their credential stores are trusted.
Give each operator namespace a separate service account and narrowly scoped database credential.

| Abuse | Enforcement | Executable check |
| --- | --- | --- |
| Submit another person's name or edit a pending request | Admission stamps the Kubernetes user. A separate audience-bound token confirms the identity before review. The specification is immutable. | `scripts/test-admission.py`, `DecisionEndpointTest`, `scripts/test-crds.sh` |
| Approve one's own request or approve outside the policy | The decision endpoint and the grant issuer both compare authenticated identities against the policy. | `DecisionEndpointTest`, `GrantIssuerTest`, `scripts/decision_fixture.py` |
| Replay a token from another service, a stale decision or an approval after a policy change | The operator checks the TokenReview audience, request UID, resource version and policy version. | `DecisionIdentityTest`, `DecisionEndpointTest` |
| Trigger browser mutations from another site or flood token verification | HTTPS decisions require an explicit bearer credential and JSON. The decision filter checks browser Origin and fetch metadata, and limits all requests per peer and replica. Decision responses use no-store. | `DecisionGuardTest`, `scripts/decision_fixture.py` |
| Remove the cleanup finalizer or arrange another owner to delete the request | Admission restricts lifecycle metadata. Requester roles need only create and get. | `scripts/test-admission.py` |
| Put SQL in the reason, a role name or a requested duration | Request reasons never enter SQL. Policy roles use validated identifiers, database quoting and bounded duration checks. | `PostgresGrantsTest`, `GrantIssuerTest`, `scripts/test-crds.sh` |
| Substitute a database, credential Secret or unrelated login | The controller binds the server UID. The Secret and database login have independent ownership checks. | `DatabaseTargetTest`, `RequestSecretsTest`, `PostgresGrantsTest`, `MysqlGrantsTest` |
| Retain an open session through expiry, revocation or a controller outage | The controller disables the login, ends its sessions, removes its Secret and retries unfinished cleanup on startup. | `scripts/test-lifecycle.py --restart`, `scripts/test-lifecycle.py --revoke` |
| Use emergency status to skip approval or disclose incident text in a warning | The event identifies the request. The reason stays on the request and the normal approval rules apply. | `EmergencyNoticeTest`, `scripts/decision_fixture.py` |

## Operating boundaries

Protect writes to policies, database servers, Secrets, the status subresource and webhook registrations.
Keep Kubernetes Secret reads and Kubernetes impersonation permissions restricted. Treat permission to change the
operator deployment as administrative access. Use grant roles that cannot create roles or grant their own access
to other identities.

PostgreSQL's native password expiry limits new password authentication during an outage. Existing sessions may
continue until the controller reconnects. Owned database objects can delay role removal. The login stays disabled
while cleanup is pending. Read the outstanding credential reference and operator health when investigating a delay.

Kubernetes Events are short-lived notifications. Restrict access to request reasons and credential Secrets
separately from access to Events. Keep authorization headers, TokenReview bodies and Secret bodies out of
reverse proxy logs and Kubernetes audit payloads.
