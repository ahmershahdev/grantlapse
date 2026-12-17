# AGENTS.md: GrantLapse

Brief for coding agents and contributors. Read it before any work. The README is the public summary and
`docs/roadmap.md` holds the tasks.

## What we are building

Temporary database access that is requested, approved, and removed on time.

Someone needs production data for an hour, so they get an account. A year later the account still works. Shared admin
passwords are worse, because the audit log cannot say who ran the query. Full access platforms solve this, but they
are a large product to run when all a team needs is access that ends.

## Design

- API group `grantlapse.ahmershah.dev`, version `v1alpha1`
- `DatabaseServer`: engine, address, admin Secret. `AccessPolicy`: who may ask, for which role, for how long, who
  approves. `AccessRequest`: one request and its state
- States: `Requested`, `Approved`, `Active`, `Expired`, `Revoked`, `Denied`, `Failed`. Illegal transitions are
  rejected
- An admission webhook stamps the requester from the authenticated user. Never trust a name typed in the resource
- Nobody approves their own request. Enforce it in the operator, not only in the web page
- Grants use predefined roles from the policy. Never build SQL from request text; quote identifiers per engine
- Set native expiry where the engine has it, but treat the reconciler as the authority and sweep on every start
- Passwords go to a Secret owned by the request and never to logs, events or the store
- Modules: `core` (policy and state rules, no framework imports), `engines`, `operator` (including HTTP API), `web`

## Stack

Java 21, Quarkus 4, Quarkus Operator SDK, PostgreSQL, Flyway, Angular, TypeScript, Testcontainers, Helm, kind, GitHub
Actions.

Out of scope: proxying or recording queries, permanent accounts, creating database servers, secrets management for
applications.

## How to work

1. Take the first open item in the current milestone in `docs/roadmap.md`. Do not start a later milestone early.
2. Check the current docs and stable versions of every library and Kubernetes API you touch. Do not rely on memory.
3. Create a branch from an up-to-date `main`: `feat/`, `fix/`, `docs/`, `test/`, `ci/` or `chore/` plus a short name.
4. Write the change and its tests, then run `./mvnw verify` and, in `web/`, `npm run lint` and `npm test`.
5. Open a pull request, tick the roadmap item in it, and update the README if behaviour changed.

## Rules

- Every commit reaches `main` through a pull request. Never push to `main`. Squash merge only, linear history, threads
  resolved.
- Keep pull requests small to medium: one roadmap item, at most 400 changed lines. Keep each commit to one coherent
  change of at most 250 lines. Lock files and generated files do not count. CI enforces both limits.
- Split a larger item into several pull requests that each leave `main` working.
- Commit subjects are short and imperative, at most 72 characters, with no full stop. No `Co-Authored-By` lines and no
  tool attribution lines.
- No redundant comments. Comment only a non-obvious reason or constraint, never what the code already says. No
  commented-out code, banner comments or TODO notes; use an issue.
- Every behaviour change ships with tests. A bug fix starts with a test that fails.
- Tests never call a real external service. Use containers, kind or small fixtures.
- Add a dependency only when it saves real work, and say why in the pull request.
- Grant the least permission that works, and explain each new permission in the pull request.
- No secrets, tokens, real customer data or personal notes in the repository.
- Claim only what works. Do not describe a planned feature as finished.
- Do not open issues, pull requests or comments on any upstream project unless the owner asks for that exact action.
