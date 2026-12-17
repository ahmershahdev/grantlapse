#!/usr/bin/env bash
set -euo pipefail
context="${1:?Provide a disposable kind context}"
bundle="${2:?Provide the generated bundle directory}"
[[ "$context" == kind-* ]]
namespace=grantlapse-olm-test
kube=(kubectl --context "$context")
"${kube[@]}" create namespace "$namespace"
cleanup() {
  local result=$?
  if ((result != 0)); then
    "${kube[@]}" -n "$namespace" get csv,deploy,pods,events -o wide || true
    "${kube[@]}" -n "$namespace" describe csv || true
    "${kube[@]}" -n "$namespace" logs deployment/grantlapse-operator --tail=100 || true
  fi
  "${kube[@]}" delete namespace "$namespace" --wait=false
}
trap cleanup EXIT

operator-sdk bundle validate "$bundle"
operator-sdk scorecard "$bundle" --namespace "$namespace" --wait-time 3m --output json > "$RUNNER_TEMP/olm-scorecard.json"
python3 - "$RUNNER_TEMP/olm-scorecard.json" <<'PY'
import json
import sys
from pathlib import Path

results = [result for item in json.loads(Path(sys.argv[1]).read_text())["items"] for result in item["status"]["results"]]
assert len(results) == 6 and all(result["state"] == "pass" for result in results), results
PY
operator-sdk olm install --version v0.46.0 --timeout 5m
"${kube[@]}" -n "$namespace" apply -f - <<YAML
apiVersion: operators.coreos.com/v1
kind: OperatorGroup
metadata:
  name: grantlapse
spec:
  targetNamespaces: [$namespace]
YAML
# A direct CSV installation lacks the RBAC resources normally created by an InstallPlan.
helm template grantlapse charts/grantlapse --namespace "$namespace" --show-only templates/rbac.yaml | \
  "${kube[@]}" -n "$namespace" apply -f -
"${kube[@]}" -n "$namespace" apply -f "$bundle/manifests"
csv=$("${kube[@]}" -n "$namespace" get csv -o jsonpath='{.items[0].metadata.name}')
"${kube[@]}" -n "$namespace" wait --for=jsonpath='{.status.phase}'=Succeeded "csv/$csv" --timeout=5m
"${kube[@]}" -n "$namespace" rollout status deployment/grantlapse-operator --timeout=90s
identity="system:serviceaccount:$namespace:grantlapse-operator"
[[ "$("${kube[@]}" -n "$namespace" auth can-i get secrets --as="$identity")" == yes ]]
[[ "$("${kube[@]}" -n default auth can-i get secrets --as="$identity")" == no ]]
"${kube[@]}" -n "$namespace" create role requester --verb=create --resource=accessrequests.grantlapse.ahmershah.dev
"${kube[@]}" -n "$namespace" create rolebinding requester --role=requester --user=fixture-analyst
"${kube[@]}" -n "$namespace" --as=fixture-analyst create -f - <<'YAML'
apiVersion: grantlapse.ahmershah.dev/v1alpha1
kind: AccessRequest
metadata: {name: review}
spec: {policyRef: reader, durationMinutes: 1, reason: Fixture, requester: forged}
YAML
[[ "$("${kube[@]}" -n "$namespace" get accessrequest review -o jsonpath='{.spec.requester}')" == fixture-analyst ]]
"${kube[@]}" -n "$namespace" wait --for=jsonpath='{.status.phase}'=Requested accessrequest/review --timeout=45s
"${kube[@]}" -n "$namespace" delete accessrequest review --timeout=60s
