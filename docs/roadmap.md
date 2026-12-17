# GrantLapse roadmap

GitHub milestones use the same names and dates. A milestone is done when every item is ticked, CI is green on `main`
and the README describes what now works. Each item is one pull request, or several if it would pass the size limit.

## M1 MVP: PostgreSQL grants that expire

Target: 2027-06-06. Request access with `kubectl`, approve it, and watch the user disappear on time.

- [x] Public project and resource guide with crawler metadata

- [x] Maven multi-module skeleton with the wrapper, formatting, unit tests and CI
- [x] `DatabaseServer`, `AccessPolicy` and `AccessRequest` resources with schema validation
- [x] State machine with a test for every allowed and rejected transition
- [x] Create a PostgreSQL user with the policy role and deliver the password in a Secret
  - [x] Provision the PostgreSQL login with native expiry and idempotent retries
  - [x] Create and reuse an immutable credential Secret owned by the request
- [x] Expiry that ends sessions and drops the user
  - [x] Disable logins, terminate sessions and drop the PostgreSQL role on removal
- [x] Startup sweep tested by stopping the operator through an expiry

## M2 Identity and approval

Target: 2027-06-20. The rules hold even against a careful insider.

- [x] Admission webhook that stamps the requester and makes it immutable
- [x] Approval limited to the approvers in the policy, with self-approval rejected
- [x] Early revoke by the requester, an approver or an administrator
- [x] Emergency access with a required reason and a louder notification
- [x] Threat model with a test for each listed abuse

## M3 MySQL and SQL Server

Target: 2027-07-04. Three engines, one behaviour.

- [x] MySQL engine: user, role, session end and drop
- [x] SQL Server engine: login, database user, role, session end and drop
- [x] Shared contract test suite that every engine must pass
- [x] Objects owned by a temporary user are reassigned or reported before the drop
- [x] Supported version matrix tested in CI (PostgreSQL 17–19, MySQL 8.4/9.7 and SQL Server 2022/2025)

## M4 Web page and audit

Target: 2027-07-18. Usable by people who never touch kubectl.

- [x] Angular app: request, approve, my access and countdown
- [x] OIDC sign-in mapped to the same policies
- [x] Append-only audit log with filters and export
- [x] Webhook and email notifications for requests and expiry
- [x] Metrics and alerts for failed or late removals
- [x] Keyboard, screen reader and contrast checks in the browser tests

## M5 Packaging and v1.0.0

Target: 2027-08-01. Someone else can install it from Artifact Hub.

- [x] Helm chart with a values schema and least-privilege RBAC
- [x] OLM bundle that passes the operator scorecard
- [x] Signed multi-arch images with an SBOM
- [x] Minimum admin permissions documented for each engine
- [x] kind demo with all three databases
- [x] Signed Helm listing and verified publisher on Artifact Hub
- [ ] OLM listing on Artifact Hub
- [ ] v1.0.0 release
