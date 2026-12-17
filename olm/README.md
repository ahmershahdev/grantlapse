# GrantLapse operator

GrantLapse issues independently approved, temporary database logins and removes them at expiry or revocation.
It supports PostgreSQL, MySQL and SQL Server. The OLM bundle installs the headless operator in its own namespace
with bounded RBAC, three custom resource definitions and OLM-managed, fail-closed admission TLS.

Use Kubernetes 1.34 or newer with OLM installed. Verify the signed preview bundle before installation.

```bash
cosign verify --certificate-identity \
  https://github.com/ahmershahdev/grantlapse/.github/workflows/publish-olm.yml@refs/heads/main \
  --certificate-oidc-issuer https://token.actions.githubusercontent.com \
  ghcr.io/ahmershahdev/grantlapse-olm-bundle:1.0.0
```

Create the namespace and an OperatorGroup targeting its own namespace, then install the bundle using Operator SDK.

```bash
kubectl create namespace grantlapse
kubectl apply -f - <<'YAML'
apiVersion: operators.coreos.com/v1
kind: OperatorGroup
metadata: {name: grantlapse, namespace: grantlapse}
spec: {targetNamespaces: [grantlapse]}
YAML
operator-sdk run bundle ghcr.io/ahmershahdev/grantlapse-olm-bundle:1.0.0 --namespace grantlapse
```

Configure database endpoints, predefined roles and administrator Secrets before creating requests. The operator
does not create database instances. Bind a namespaced Role with `create` permission
on `accessrequests.grantlapse.ahmershah.dev` to authorized Kubernetes users. Approvers authenticate through
the configured Kubernetes identity provider and use the decision endpoint.

See the [installation guide](https://github.com/ahmershahdev/grantlapse/wiki/Installation-and-configuration)
and [access workflow](https://github.com/ahmershahdev/grantlapse/wiki/Access-workflow) for resource examples.
The [Helm distribution](https://artifacthub.io/packages/helm/grantlapse/grantlapse) includes the browser dashboard.
Install one distribution in a namespace to avoid overlapping controllers.

Before removing the operator, delete all AccessRequests and wait for their cleanup finalizers. Keep the operator
running until database logins and credentials are removed.
