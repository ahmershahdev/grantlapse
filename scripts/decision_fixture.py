import http.client
import json
import re
import ssl
import subprocess
import uuid

from lifecycle_fixture import ROOT, run, stop, wait_for


def exercise_decisions(kube, namespace, certificate):
    rbac_name = "grantlapse-" + namespace
    operator = namespace + ":grantlapse-operator"
    role = json.loads(
        run(
            *kube,
            "create",
            "--dry-run=client",
            "-o",
            "json",
            "-f",
            str(ROOT / "operator/src/main/resources/rbac/decision-authenticator.yaml"),
        )
    )
    role["metadata"]["name"] = rbac_name
    run(*kube, "create", "-f", "-", data=json.dumps(role))
    forward = None
    try:
        run(
            *kube,
            "create",
            "clusterrolebinding",
            rbac_name,
            "--clusterrole",
            rbac_name,
            "--serviceaccount",
            operator,
        )
        run(
            *kube,
            "create",
            "role",
            "policy-reader",
            "--resource=accesspolicies.grantlapse.ahmershah.dev",
            "--verb=get,list",
        )
        run(
            *kube,
            "create",
            "rolebinding",
            "policy-reader",
            "--role=policy-reader",
            "--serviceaccount",
            operator,
        )
        run(*kube, "create", "role", "urgent-events", "--verb=get,create", "--resource=events.events.k8s.io")
        run(
            *kube,
            "create",
            "rolebinding",
            "urgent-events",
            "--role=urgent-events",
            "--serviceaccount",
            operator,
        )
        tokens = {}
        accounts = {}
        audience = json.loads(run(*kube, "get", "--raw", "/.well-known/openid-configuration"))["issuer"]
        for name in ["analyst", "manager", "outsider"]:
            run(*kube, "create", "serviceaccount", name)
            accounts[name] = f"system:serviceaccount:{namespace}:{name}"
            tokens[name] = run(
                *kube,
                "create",
                "token",
                name,
                "--audience=grantlapse.ahmershah.dev",
                "--audience=" + audience,
                "--duration=10m",
            )
        run(
            *kube,
            "create",
            "rolebinding",
            "analyst",
            "--role=requester",
            "--serviceaccount",
            namespace + ":analyst",
        )
        policy = {
            "apiVersion": "grantlapse.ahmershah.dev/v1alpha1",
            "kind": "AccessPolicy",
            "metadata": {"name": "reports"},
            "spec": {
                "serverRef": "reports",
                "role": "reader",
                "maxDurationMinutes": 5,
                "requesters": [accounts["analyst"]],
                "approvers": [accounts["analyst"], accounts["manager"]],
            },
        }
        run(*kube, "create", "-f", "-", data=json.dumps(policy))
        request = {
            "apiVersion": policy["apiVersion"],
            "kind": "AccessRequest",
            "metadata": {"name": "decision"},
            "spec": {
                "policyRef": "reports",
                "durationMinutes": 1,
                "reason": "Integration test",
                "emergency": True,
            },
        }
        run(*kube, "--as=" + accounts["analyst"], "create", "-f", "-", data=json.dumps(request))

        def stored():
            return json.loads(run(*kube, "get", "accessrequest", "decision", "-o", "json"))

        wait_for(lambda: stored().get("status", {}).get("phase") == "Requested")
        forward = subprocess.Popen(
            [*kube, "port-forward", "--address=127.0.0.1", "service/grantlapse", ":443"],
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
        )
        line = forward.stdout.readline()
        port = int(re.search(r"127\.0\.0\.1:(\d+)", line).group(1))
        trust = ssl.create_default_context(cafile=str(certificate))

        def post(token, action, metadata, extra_headers=None):
            conn = http.client.HTTPSConnection("127.0.0.1", port, context=trust, timeout=10)
            try:
                data = json.dumps(
                    {"uid": metadata["uid"], "resourceVersion": metadata["resourceVersion"], "action": action}
                )
                headers = {"Content-Type": "application/json", **(extra_headers or {})}
                if token:
                    headers["Authorization"] = "Bearer " + token
                conn.request(
                    "POST",
                    "/v1/requests/decision/decision",
                    data,
                    headers,
                )
                response = conn.getresponse()
                assert response.getheader("Cache-Control") == "no-store"
                assert response.getheader("X-Content-Type-Options") == "nosniff"
                return response.status
            finally:
                conn.close()

        initial = stored()["metadata"]

        def dashboard(token):
            conn = http.client.HTTPSConnection("127.0.0.1", port, context=trust, timeout=10)
            try:
                conn.request("GET", "/v1/dashboard", headers={"Authorization": "Bearer " + token})
                response = conn.getresponse()
                assert response.status == 200 and response.getheader("Cache-Control") == "no-store"
                return json.loads(response.read())
            finally:
                conn.close()

        assert dashboard(tokens["outsider"])["requests"] == []
        assert dashboard(tokens["analyst"])["policies"][0]["name"] == "reports"
        assert dashboard(tokens["manager"])["requests"][0]["actions"] == ["revoke"]

        identifier = str(uuid.uuid4())
        submission = {"id": identifier, "policy": "reports", "durationMinutes": 1, "reason": "Dashboard test"}

        def submit(token, body, expected):
            conn = http.client.HTTPSConnection("127.0.0.1", port, context=trust, timeout=10)
            try:
                conn.request(
                    "POST",
                    "/v1/dashboard/requests",
                    json.dumps(body),
                    {"Authorization": "Bearer " + token, "Content-Type": "application/json"},
                )
                response = conn.getresponse()
                assert response.getheader("Cache-Control") == "no-store"
                assert response.status == expected, (response.status, response.read().decode())
            finally:
                conn.close()

        submit(tokens["outsider"], submission, 403)
        submit(tokens["analyst"], {**submission, "durationMinutes": 6}, 400)
        submit(tokens["analyst"], submission, 201)
        submit(tokens["analyst"], submission, 200)
        submit(tokens["analyst"], {**submission, "reason": "Changed"}, 409)
        submitted = json.loads(run(*kube, "get", "accessrequest", "request-" + identifier, "-o", "json"))
        assert submitted["spec"]["requester"] == accounts["analyst"]
        assert post(None, "confirm", initial, {"Cookie": "session=fixture"}) == 401
        assert post(tokens["analyst"], "confirm", initial, {"Sec-Fetch-Site": "cross-site"}) == 403
        assert post(tokens["analyst"], "confirm", initial, {"Origin": "https://elsewhere.test"}) == 403
        assert post(tokens["analyst"], "confirm", initial, {"Origin": "null"}) == 403
        wrong = run(*kube, "create", "token", "analyst", "--audience=unrelated-service", "--duration=10m")
        assert post(wrong, "confirm", initial) == 401
        assert post(tokens["manager"], "approve", initial) == 409
        assert post(tokens["outsider"], "confirm", initial) == 403
        assert post(tokens["analyst"], "confirm", initial, {"Origin": f"https://127.0.0.1:{port}"}) == 204
        notice = json.loads(
            run(*kube, "get", "events.events.k8s.io", "grantlapse-emergency-" + initial["uid"], "-o", "json")
        )
        assert notice["type"] == "Warning" and notice["reason"] == "EmergencyAccessRequested"
        assert notice["regarding"]["uid"] == initial["uid"] and "Integration test" not in notice["note"]
        confirmed = stored()["metadata"]
        assert post(tokens["analyst"], "approve", confirmed) == 403
        assert post(tokens["outsider"], "approve", confirmed) == 403
        assert post(tokens["manager"], "deny", initial) == 409
        assert post(tokens["manager"], "deny", confirmed) == 204
        assert stored()["status"]["phase"] == "Denied"
        assert any(post(None, "deny", confirmed) == 429 for _ in range(40))
    finally:
        stop(forward)
        for kind in ["clusterrolebinding", "clusterrole"]:
            subprocess.run(
                [*kube, "delete", kind, rbac_name, "--ignore-not-found"], check=False, capture_output=True
            )
