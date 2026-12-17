#!/usr/bin/env bash
set -euo pipefail

context=${1:?Pass the name of a disposable kind context}
[[ "$context" == kind-* ]] || { echo "Expected a kind cluster" >&2; exit 1; }
k=(kubectl --context "$context")
ns=grantlapse-crd-test-$RANDOM
"${k[@]}" apply -f operator/src/main/resources/crd
"${k[@]}" wait --for=condition=Established --timeout=60s \
  crd/{databaseservers,accesspolicies,accessrequests}.grantlapse.ahmershah.dev
"${k[@]}" create namespace "$ns"
trap '"${k[@]}" delete namespace "$ns" --wait=false' EXIT
k+=(-n "$ns")

"${k[@]}" create -f - <<'YAML'
apiVersion: grantlapse.ahmershah.dev/v1alpha1
kind: DatabaseServer
metadata: {name: reporting}
spec: {engine: PostgreSQL, host: reporting-db, port: 5432, database: reports, adminSecretRef: db-admin}
---
apiVersion: grantlapse.ahmershah.dev/v1alpha1
kind: DatabaseServer
metadata: {name: warehouse}
spec: {engine: SQLServer, host: warehouse-db, port: 1433, database: reports, adminSecretRef: db-admin}
---
apiVersion: grantlapse.ahmershah.dev/v1alpha1
kind: AccessPolicy
metadata: {name: reader}
spec:
  serverRef: reporting
  role: report_reader
  maxDurationMinutes: 60
  requesters: [analyst]
  approvers: [on-call]
---
apiVersion: grantlapse.ahmershah.dev/v1alpha1
kind: AccessRequest
metadata: {name: review}
spec: {policyRef: reader, durationMinutes: 30, reason: Quarterly review}
YAML

expect_invalid() {
  local message
  if message=$("${k[@]}" patch "$@" --type=merge --dry-run=server 2>&1); then
    echo "Expected validation to reject $*" >&2
    exit 1
  fi
  [[ "$message" == *invalid* ]] || { echo "$message" >&2; exit 1; }
}

expect_invalid databaseserver reporting -p '{"spec":{"port":65536}}'
expect_invalid accesspolicy reader -p '{"spec":{"approvers":[]}}'
expect_invalid accesspolicy reader -p '{"spec":{"maxDurationMinutes":0}}'
expect_invalid accessrequest review -p '{"spec":{"durationMinutes":0}}'
expect_invalid accessrequest review -p '{"spec":{"policyRef":"other"}}'
expect_invalid accessrequest review --subresource=status -p '{"status":{"phase":"Unknown"}}'
"${k[@]}" patch accessrequest review --subresource=status --type=merge -p '{"status":{"phase":"Requested"}}'
[[ $("${k[@]}" get accessrequest review -o jsonpath='{.status.phase}') == Requested ]]
"${k[@]}" patch accessrequest review --subresource=status --type=merge \
  -p '{"status":{"audit":[{"id":"00000000-0000-0000-0000-000000000001","event":"Requested","phase":"Requested","actor":"fixture","at":"2026-12-17T12:00:00Z"}]}}'
expect_invalid accessrequest review --subresource=status -p '{"status":{"audit":[]}}'

if "${k[@]}" create --dry-run=server -f - <<'YAML'
apiVersion: grantlapse.ahmershah.dev/v1alpha1
kind: AccessRequest
metadata: {name: no-reason}
spec: {policyRef: reader, durationMinutes: 1, emergency: true, reason: '   '}
YAML
then
  echo "An emergency request needs a reason" >&2
  exit 1
fi
