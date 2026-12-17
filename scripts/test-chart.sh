#!/usr/bin/env bash
set -euo pipefail
cluster="${1:?Provide a disposable kind cluster name}"
namespace=grantlapse-chart-test
kube=(kubectl --context "kind-$cluster" --namespace "$namespace")
helm=(helm --kube-context "kind-$cluster" --namespace "$namespace")
chart=charts/grantlapse
image=grantlapse-operator:chart-test

python3 scripts/check-chart-crds.py
helm lint "$chart" --kube-version 1.35.0
if helm template fixture "$chart" --kube-version 1.35.0 --set operator.pullPolicy=invalid >/dev/null 2>&1; then
  echo "Invalid values accepted" >&2
  exit 1
fi
docker build -t "$image" operator
kind load docker-image --name "$cluster" "$image"
"${kube[@]}" create namespace "$namespace"
trap '"${kube[@]}" delete namespace "$namespace" --wait=false' EXIT
values=(--set operator.image="$image" --set operator.pullPolicy=Never)
"${helm[@]}" upgrade --install fixture "$chart" "${values[@]}" --wait --timeout 3m
"${kube[@]}" rollout status deployment/fixture-operator --timeout=90s
ca=$("${kube[@]}" get secret fixture-operator-tls -o 'jsonpath={.data.ca\.crt}')
"${helm[@]}" upgrade fixture "$chart" "${values[@]}" --wait --timeout 3m
[[ "$ca" == "$("${kube[@]}" get secret fixture-operator-tls -o 'jsonpath={.data.ca\.crt}')" ]]
"${kube[@]}" create rolebinding requester --role=fixture-requester --user=fixture-analyst
[[ "$("${kube[@]}" auth can-i get secrets --as=fixture-analyst)" == no ]]
"${kube[@]}" --as=fixture-analyst create -f - <<'YAML'
apiVersion: grantlapse.ahmershah.dev/v1alpha1
kind: AccessRequest
metadata: {name: review}
spec: {policyRef: reader, durationMinutes: 1, reason: Fixture, requester: forged}
YAML
[[ "$("${kube[@]}" get accessrequest review -o 'jsonpath={.spec.requester}')" == fixture-analyst ]]
"${kube[@]}" wait --for=jsonpath='{.status.phase}'=Requested accessrequest/review --timeout=45s
if "${helm[@]}" uninstall fixture --timeout 150s; then
  echo "Uninstall unexpectedly accepted an outstanding request" >&2
  exit 1
fi
"${kube[@]}" logs job/fixture-check-requests | grep -q 'timed out waiting'
"${kube[@]}" delete accessrequest review --timeout=60s
"${helm[@]}" uninstall fixture --timeout 150s
