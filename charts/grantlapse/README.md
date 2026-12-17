# GrantLapse Helm chart

Install one release per namespace on Kubernetes 1.34 or later. The chart registers the CRDs and a fail-closed
admission webhook scoped to that namespace. The operator can manage requests and their Secrets there, and create
TokenReviews across the cluster. It cannot read Secrets in other namespaces.

Build a local image after Maven verification with `docker build -t grantlapse-operator:local operator`.
Load the image into kind and install with `--set operator.image=grantlapse-operator:local`.
Use an administrator identity to install the release. Bind the release's `<release>-requester` Role to approved
requester identities. Configure AccessPolicies and DatabaseServers as described in the root README.

Use `operator.configurationSecret` to reference an existing Secret whose keys are the documented runtime environment
variable names for audit and notifications. For private database CAs, set `operator.trustSecret` to a Secret containing
`trust.p12`, a Java truststore of public certificates protected with the standard truststore password `changeit`.

The default admission CA and one-year serving certificate are generated at installation and reused on upgrade.
For managed certificate rotation supply `tls.existingSecret` (keys `tls.crt`, `tls.key`, `ca.crt`) and
`tls.caBundle` (base64-encoded CA PEM). The certificate must cover `<release>-operator.<namespace>.svc`.
Keep CA data and serving certificates synchronized when rotating them.

Before uninstalling, stop submissions and remove all AccessRequests, waiting for their cleanup finalizers.
The pre-delete hook refuses uninstallation while any requests remain. CRDs are retained so other releases can
continue using them. Upgrade CRDs explicitly from the operator source when their schemas change.
