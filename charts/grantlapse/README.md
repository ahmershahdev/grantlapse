# GrantLapse Helm chart

GrantLapse provisions independently approved, temporary database logins for PostgreSQL, MySQL and SQL Server.
It ends sessions and removes the login and credential Secret at expiry or revocation.

[Website](https://grantlapse.ahmershah.dev) · [Documentation](https://github.com/ahmershahdev/grantlapse/wiki)
· [Changelog](https://github.com/ahmershahdev/grantlapse/blob/main/CHANGELOG.md)

| Access workspace | Audit history |
| --- | --- |
| ![Request dashboard](https://raw.githubusercontent.com/ahmershahdev/grantlapse/main/docs/screenshots/dashboard.png) | ![Audit events](https://raw.githubusercontent.com/ahmershahdev/grantlapse/main/docs/screenshots/audit-history.png) |

The screenshots use synthetic test records.

Install one release per namespace on Kubernetes 1.34 or later. The chart registers the CRDs and a fail-closed
admission webhook scoped to that namespace. The operator can manage requests and their Secrets there, and create
TokenReviews across the cluster. It cannot read Secrets in other namespaces.

Install the signed OCI preview chart, version 0.1.1, with the v0.1.0 application.

```bash
helm upgrade --install grantlapse oci://ghcr.io/ahmershahdev/charts/grantlapse \
  --version 0.1.1 --namespace grantlapse --create-namespace --wait --timeout 15m
```

Verify the chart's keyless signature using the publishing workflow's GitHub identity.

```bash
cosign verify --certificate-identity \
  https://github.com/ahmershahdev/grantlapse/.github/workflows/publish-helm.yml@refs/heads/main \
  --certificate-oidc-issuer https://token.actions.githubusercontent.com \
  ghcr.io/ahmershahdev/charts/grantlapse:0.1.1
```

The original preview package and signed checksums remain available through
[GitHub releases](https://github.com/ahmershahdev/grantlapse/releases).

```bash
helm upgrade --install grantlapse \
  https://github.com/ahmershahdev/grantlapse/releases/download/v0.1.0/grantlapse-0.1.0.tgz \
  --namespace grantlapse --create-namespace
```

For an installation without registry access, download the chart, the two image archives for your architecture and the
signed `SHA256SUMS` from the same release. Verify the checksums and load the archives with `docker load -i ARCHIVE.tar.gz`.
Load `grantlapse-operator:offline` and `grantlapse-web:offline` into kind, then install the downloaded chart with
`--set operator.image=grantlapse-operator:offline --set web.image=grantlapse-web:offline`.
For local builds, run Maven verification and `npm run build:dashboard` in `web/`, then build the images with
`docker build -t grantlapse-operator:local operator` and `docker build -t grantlapse-web:local web`.
Load both images into kind and set `operator.image` and `web.image` to their local tags.
Use an administrator identity to install the release. Bind the release's `<release>-requester` Role to approved
requester identities. Configure AccessPolicies and DatabaseServers as described in the root README.

The dashboard uses the operator through its internal HTTPS Service and mounts only the public admission CA.
Configure the Kubernetes API server to trust your OIDC issuer, then set `web.oidcAuthority`, `web.oidcClientId`
and `operator.audience` to the issuer and matching client ID. Register the public HTTPS origin plus
`/dashboard/` as the OIDC redirect URI. Enable `web.ingress` to expose the dashboard with an existing TLS
Secret and set `web.origin` to the corresponding HTTPS host. Set `web.enabled=false` for headless use.
The web request limits are configurable through `web.peerLimit` and `web.totalLimit`.

Use `operator.configurationSecret` to reference an existing Secret whose keys are the documented runtime environment
variable names for audit and notifications. For private database CAs, set `operator.trustSecret` to a Secret containing
`trust.p12`, a Java truststore of public certificates protected with the standard truststore password `changeit`.

The default admission CA and one-year serving certificate are generated at installation and reused on upgrade.
For managed certificate rotation supply `tls.existingSecret` (keys `tls.crt`, `tls.key`, `ca.crt`) and
`tls.caBundle` (base64-encoded CA PEM). The certificate must cover `<release>-operator.<namespace>.svc`.
Keep CA data and serving certificates synchronized when rotating them.

Release images are signed using the publishing workflow's GitHub OIDC identity and include build provenance
and an SBOM. The published chart pins both image digests. Verify the checksum file's signature and the downloaded files.

```bash
cosign verify-blob --bundle SHA256SUMS.bundle \
  --certificate-identity https://github.com/ahmershahdev/grantlapse/.github/workflows/publish.yml@refs/heads/main \
  --certificate-oidc-issuer https://token.actions.githubusercontent.com SHA256SUMS
sha256sum --ignore-missing -c SHA256SUMS
```

For application releases, update both chart and app versions and image tags, wait for CI on main, and create the
protected version tag at that commit. Dispatch the Publish release workflow. For chart-only updates, bump the chart
version, keep the signed application image digests, and dispatch Publish Helm chart after CI passes.

Before uninstalling, stop submissions and remove all AccessRequests, waiting for their cleanup finalizers.
The pre-delete hook refuses uninstallation while any requests remain. CRDs are retained so other releases can
continue using them. Upgrade CRDs explicitly from the operator source when their schemas change.
