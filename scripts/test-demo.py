"""Exercise all three database engines and five separate clients in a disposable kind cluster."""
import argparse
import json
import os
import subprocess
import tempfile
import uuid
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

from demo_databases import fixtures
from lifecycle_fixture import ROOT, run, wait_for

AUDIENCE = "grantlapse.ahmershah.dev"
USERS = ("alice", "bob", "carol", "dana", "erin")


def run_demo(context, node, folder):
    prefix = "grantlapse-demo-" + uuid.uuid4().hex[:8]
    namespace = prefix
    admin_ns = prefix + "-admin"
    kube = ["kubectl", "--context", context]
    containers = []
    installed = False
    databases, trust = fixtures(prefix, folder)
    assert len(databases) == 3
    user_namespaces = {name: admin_ns if name == "erin" else namespace for name in USERS}
    identities = {name: f"system:serviceaccount:{user_namespaces[name]}:{name}" for name in USERS}

    def resource(kind, name, spec):
        run(*kube, "-n", namespace, "create", "-f", "-", data=json.dumps({
            "apiVersion": "grantlapse.ahmershah.dev/v1alpha1", "kind": kind,
            "metadata": {"name": name}, "spec": spec,
        }))

    def secret(name, values):
        payload = {"apiVersion": "v1", "kind": "Secret", "metadata": {"name": name}, "stringData": values}
        run(*kube, "-n", namespace, "create", "-f", "-", data=json.dumps(payload))

    def call(user, path, method="GET", body=None, **options):
        try:
            result = json.loads(run("docker", "exec", "-i", f"{prefix}-{user}", "python", "/fixture/client.py", data=json.dumps({
                "path": path, "method": method, "body": body, **options,
            }), timeout=40))
        except subprocess.CalledProcessError as error:
            raise RuntimeError(f"User {user} failed to reach the demo service: {error.stderr.strip()}") from None
        if path.startswith("/v1/"):
            assert result["cache"] == "no-store", "Sensitive response must not be stored"
        return result

    def expect(result, *codes):
        assert result["status"] in codes, f"Unexpected status {result['status']}; expected {codes}"
        return result["body"]

    def dashboard(user):
        return json.loads(expect(call(user, "/v1/dashboard"), 200))

    def view(user, name, phase=None):
        return next((item for item in dashboard(user)["requests"] if item["name"] == name and (phase is None or item["phase"] == phase)), None)

    def submit(user, policy, duration=2, emergency=False, identifier=None):
        body = {"id": identifier or str(uuid.uuid4()), "policy": policy, "durationMinutes": duration,
                "reason": "Synthetic integration review", "emergency": emergency}
        return json.loads(expect(call(user, "/v1/dashboard/requests", "POST", body), 200, 201))["name"]

    def decision(user, item, action):
        return call(user, f"/v1/requests/{item['name']}/decision", "POST", {"uid": item["uid"], "resourceVersion": item["resourceVersion"], "action": action})

    def read_credential(user, item):
        return call(user, f"/v1/requests/{item['name']}/credential?uid={item['uid']}")

    try:
        for ns in (namespace, admin_ns):
            run(*kube, "create", "namespace", ns)
        for database in databases:
            containers.append(database.name)
            database.start()
        for database in databases:
            database.initialize()
            print(f"{database.engine} initialized with TLS and a dedicated administrator", flush=True)
            engine = database.engine.lower()
            secret(engine + "-admin", {"username": "grantlapse_admin", "password": database.admin_password})
        postgres = databases[0]
        secret("operator-runtime", {"QUARKUS_DATASOURCE_AUDIT_JDBC_URL": f"jdbc:postgresql://{postgres.host}:5432/audit?sslmode=verify-full&sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory",
            "QUARKUS_DATASOURCE_AUDIT_USERNAME": "grantlapse_audit", "QUARKUS_DATASOURCE_AUDIT_PASSWORD": postgres.audit_password,
            "GRANTLAPSE_AUTH_PEER_LIMIT": "3000", "GRANTLAPSE_AUTH_TOTAL_LIMIT": "5000"})
        run(*kube, "-n", namespace, "create", "secret", "generic", "db-trust", "--from-file=trust.p12=" + str(trust))
        run("helm", "--kube-context", context, "-n", namespace, "upgrade", "--install", "demo", str(ROOT / "charts/grantlapse"),
            "--set", "operator.trustSecret=db-trust", "--set", "operator.configurationSecret=operator-runtime",
            "--set-string", "operator.adminGroup=system:serviceaccounts:" + admin_ns,
            "--set", "web.oidcAuthority=https://issuer.demo.test", "--set", "web.oidcClientId=" + AUDIENCE,
            "--set", "web.origin=https://grantlapse.demo.test", "--set", "web.peerLimit=3000", "--set", "web.totalLimit=5000",
            "--wait", "--timeout", "5m", timeout=330)
        installed = True
        print("Helm operator and web deployments ready", flush=True)
        for database in databases:
            name = database.engine.lower()
            resource("DatabaseServer", name, {"engine": database.engine, "host": database.host, "port": database.port,
                "database": "reports", "adminSecretRef": name + "-admin"})
            resource("AccessPolicy", name, {"serverRef": name, "role": "report_reader", "maxDurationMinutes": 5,
                "requesters": [identities[u] for u in USERS[:3]], "approvers": [identities["bob"], identities["dana"]]})
        run(*kube, "-n", namespace, "expose", "service", "demo-web", "--name=demo-client", "--type=NodePort", "--port=80", "--target-port=4173")
        port = run(*kube, "-n", namespace, "get", "service", "demo-client", "-o", "jsonpath={.spec.ports[0].nodePort}")
        issuer = json.loads(run(*kube, "get", "--raw", "/.well-known/openid-configuration"))["issuer"]
        for user in USERS:
            ns = user_namespaces[user]
            run(*kube, "-n", ns, "create", "serviceaccount", user)
            if user in USERS[:3]:
                run(*kube, "-n", namespace, "create", "rolebinding", user, "--role=demo-requester", f"--serviceaccount={ns}:{user}")
            token = run(*kube, "-n", ns, "create", "token", user, "--audience=" + AUDIENCE, "--audience=" + issuer, "--duration=30m")
            location = folder / user
            location.mkdir()
            (location / "token").write_text(token)
            name = f"{prefix}-{user}"
            containers.append(name)
            run("docker", "run", "-d", "--rm", "--name", name, "--network", "kind", "-e", f"DEMO_URL=http://{node}:{port}",
                "--mount", f"type=bind,source={location / 'token'},target=/fixture/token,readonly",
                "--mount", f"type=bind,source={ROOT / 'scripts/demo_user.py'},target=/fixture/client.py,readonly",
                "python:3.14-alpine", "python", "-c", "import time; time.sleep(1800)", timeout=180)
        print("Five independent Docker clients started", flush=True)
        for user in USERS:
            assert dashboard(user)["username"] == identities[user]
        expect(call("alice", "/v1/dashboard", authenticated=False), 401)
        expect(call("alice", "/v1/dashboard", origin="https://forbidden.example.test"), 403)
        expect(call("dana", "/v1/dashboard/requests", "POST", {"id": str(uuid.uuid4()), "policy": "postgresql", "durationMinutes": 1, "reason": "Denied"}), 403)
        identifier = str(uuid.uuid4())
        with ThreadPoolExecutor(max_workers=2) as pool:
            first, second = [future.result() for future in [pool.submit(submit, "alice", "postgresql", 3, False, identifier), pool.submit(submit, "alice", "postgresql", 3, False, identifier)]]
        assert first == second
        requests = {"alice": first, "bob": submit("bob", "mysql", 3), "carol": submit("carol", "sqlserver", 2, True)}
        for user, name in requests.items():
            item = wait_for(lambda: view(user, name, "Requested"))
            expect(decision(user, item, "confirm"), 204)
        bob_item = wait_for(lambda: view("bob", requests["bob"], "Requested"))
        expect(decision("bob", bob_item, "approve"), 403)
        alice_item = wait_for(lambda: view("dana", requests["alice"], "Requested"))
        with ThreadPoolExecutor(max_workers=2) as pool:
            outcomes = [future.result()["status"] for future in [pool.submit(decision, "bob", alice_item, "approve"), pool.submit(decision, "dana", alice_item, "approve")]]
        assert sorted(outcomes) == [204, 409]
        for user in ("bob", "carol"):
            expect(decision("dana", wait_for(lambda: view("dana", requests[user], "Requested")), "approve"), 204)
        credentials = {}
        for user, database in reversed(list(zip(USERS[:3], databases))):
            item = wait_for(lambda: view(user, requests[user], "Active"))
            expect(read_credential("dana", item), 404)
            credential = json.loads(wait_for(lambda: (result["body"] if (result := read_credential(user, item))["status"] == 200 else None)))
            credentials[user] = credential
            try:
                assert "1" in database.query(credential, "SELECT id FROM report")
            except subprocess.CalledProcessError as error:
                raise RuntimeError(f"{database.engine} login failed: {error.stderr.decode().replace(credential['password'], '<redacted>')}") from None
            try:
                database.query(credential, "DELETE FROM report")
            except subprocess.CalledProcessError:
                pass
            else:
                raise AssertionError("Read-only grant permitted a write")
        expect(decision("alice", view("alice", requests["alice"], "Active"), "revoke"), 204)
        expect(decision("erin", view("erin", requests["bob"], "Active"), "revoke"), 204)
        denied = submit("alice", "postgresql")
        expect(decision("alice", wait_for(lambda: view("alice", denied, "Requested")), "confirm"), 204)
        expect(decision("dana", wait_for(lambda: view("dana", denied, "Requested")), "deny"), 204)
        assert wait_for(lambda: view("alice", denied, "Denied"))
        for user, database in zip(USERS[:3], databases):
            terminal = "Expired" if user == "carol" else "Revoked"
            item = wait_for(lambda: view(user, requests[user], terminal), seconds=180)
            expect(read_credential(user, item), 409)
            def removed():
                try:
                    database.query(credentials[user], "SELECT 1")
                except subprocess.CalledProcessError:
                    return True
                return False
            wait_for(removed, seconds=90)
            audit = expect(call("erin", f"/v1/audit?request={requests[user]}&format=csv"), 200)
            assert credentials[user]["password"] not in audit
        assert view("carol", requests["alice"]) is None
        with ThreadPoolExecutor(max_workers=5) as pool:
            stats = list(pool.map(lambda user: all(dashboard(user)["username"] == identities[user] for _ in range(20)), USERS))
        assert all(stats)
        print("Five isolated users: three engines, approval races, denial, emergency, credentials, revocation, expiry, audit CSV, 100 reads passed")
    finally:
        if installed:
            subprocess.run([*kube, "-n", namespace, "delete", "accessrequests", "--all", "--timeout=120s"], check=False)
            subprocess.run(["helm", "--kube-context", context, "-n", namespace, "uninstall", "demo", "--timeout", "150s"], check=False)
        for container in reversed(containers):
            subprocess.run(["docker", "rm", "-f", container], capture_output=True, check=False)
        for ns in (namespace, admin_ns):
            subprocess.run([*kube, "delete", "namespace", ns, "--wait=false", "--ignore-not-found"], capture_output=True, check=False)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("context")
    parser.add_argument("node")
    args = parser.parse_args()
    if not args.context.startswith("kind-") or os.environ.get("GRANTLAPSE_SQLSERVER_EULA") != "Y":
        raise SystemExit("Use a disposable kind context and accept the SQL Server Developer license")
    with tempfile.TemporaryDirectory() as folder:
        run_demo(args.context, args.node, Path(folder))
