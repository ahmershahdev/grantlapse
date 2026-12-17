import argparse
import base64
import json
import os
import re
import subprocess
import tempfile
import time
import uuid
from datetime import UTC, datetime
from pathlib import Path

from lifecycle_fixture import (
    ROOT,
    database_credentials,
    run,
    start_database,
    start_operator,
    stop,
    wait_for,
)
from revocation_fixture import revoke, serve_revocation


def scenario(context, folder, restart, early_revoke):
    if not re.fullmatch(r"kind-[a-z0-9][a-z0-9-]{0,58}", context):
        raise ValueError("Pass the context of a disposable kind cluster")
    name = "grantlapse-test-" + uuid.uuid4().hex[:10]
    config = folder / "cluster.yaml"
    config.write_text(
        run("kubectl", "--context", context, "config", "view", "--raw", "--minify", "--flatten")
    )
    kube = ["kubectl", "--kubeconfig", str(config), "-n", name]
    runtime = {
        **os.environ,
        "KUBECONFIG": str(config),
        "QUARKUS_KUBERNETES_CLIENT_NAMESPACE": name,
        "QUARKUS_OPERATOR_SDK_NAMESPACES": name,
        "QUARKUS_HTTP_PORT": "0",
        "QUARKUS_HTTP_HOST": "127.0.0.1",
    }
    trust, password, database_files = database_credentials(folder)

    if early_revoke:
        serve_revocation(runtime, database_files, name)

    def resource(kind, resource_name, spec):
        run(
            *kube,
            "create",
            "-f",
            "-",
            data=json.dumps(
                {
                    "apiVersion": "grantlapse.ahmershah.dev/v1alpha1",
                    "kind": kind,
                    "metadata": {"name": resource_name, "namespace": name},
                    "spec": spec,
                }
            ),
        )

    def status():
        return json.loads(run(*kube, "get", "accessrequest", "review", "-o", "json")).get("status", {})

    def psql(query):
        return run(
            "docker", "exec", name, "psql", "-XAt", "-v", "ON_ERROR_STOP=1", "-U", "postgres", "-c", query
        )

    operator = session = None
    run(*kube, "apply", "-f", str(ROOT / "operator/src/main/resources/crd"))
    run(*kube, "wait", "--for=condition=Established", "crd/accessrequests.grantlapse.ahmershah.dev")
    run(*kube, "create", "namespace", name)
    log_path = folder / "operator.log"
    try:
        port = start_database(name, database_files)
        psql("CREATE ROLE report_reader NOLOGIN")
        run(
            *kube,
            "create",
            "secret",
            "generic",
            "admin",
            "--from-literal=username=postgres",
            "--from-file=password=" + str(database_files / "password"),
        )
        resource(
            "DatabaseServer",
            "reports",
            {
                "engine": "PostgreSQL",
                "host": "localhost",
                "port": port,
                "database": "postgres",
                "adminSecretRef": "admin",
            },
        )
        resource(
            "AccessPolicy",
            "reader",
            {
                "serverRef": "reports",
                "role": "report_reader",
                "maxDurationMinutes": 5,
                "requesters": ["analyst"],
                "approvers": ["manager"],
            },
        )
        resource(
            "AccessRequest",
            "review",
            {"policyRef": "reader", "durationMinutes": 5 if early_revoke else 1, "reason": "Fixture review"},
        )
        with log_path.open("w", encoding="utf-8") as log:
            operator = start_operator(trust, runtime, log)
            wait_for(lambda: status().get("phase") == "Requested")
            decision = {
                "status": {
                    "phase": "Approved",
                    "verifiedRequester": "analyst",
                    "approvedBy": "manager",
                    "approvedAt": datetime.now(UTC).isoformat(timespec="seconds"),
                }
            }
            run(
                *kube,
                "patch",
                "accessrequest",
                "review",
                "--subresource=status",
                "--type=merge",
                "-p",
                json.dumps(decision),
            )
            wait_for(lambda: status().get("phase") == "Active")
            receipt = status()
            secret = json.loads(run(*kube, "get", "secret", receipt["credentialSecretRef"], "-o", "json"))
            login, token = (base64.b64decode(secret["data"][k]).decode() for k in ("username", "password"))
            session = subprocess.Popen(
                [
                    "docker",
                    "exec",
                    "-e",
                    "PGPASSWORD",
                    name,
                    "psql",
                    "-h",
                    "127.0.0.1",
                    "-U",
                    login,
                    "-d",
                    "postgres",
                    "-c",
                    "SELECT pg_sleep(180)",
                ],
                env={**os.environ, "PGPASSWORD": token},
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
            )
            wait_for(
                lambda: psql("SELECT count(*) FROM pg_stat_activity WHERE usename LIKE 'gl\\_%'") == "1", 15
            )
            if restart:
                stop(operator)
                expiry = datetime.fromisoformat(receipt["expiresAt"])
                time.sleep(max(0, expiry.timestamp() - time.time()) + 1)
                assert session.poll() is None
                assert psql("SELECT count(*) FROM pg_roles WHERE rolname LIKE 'gl\\_%'") == "1"
                operator = start_operator(trust, runtime, log)
            if early_revoke:
                revoke(kube, log_path, database_files / "tls.crt")
                wait_for(
                    lambda: status().get("phase") == "Revoked" and not status().get("credentialSecretRef")
                )
                assert status()["revokedBy"] == f"system:serviceaccount:{name}:revoker"
                assert datetime.now(UTC) < datetime.fromisoformat(receipt["expiresAt"])
            else:
                wait_for(lambda: status().get("phase") == "Expired", 100)
            assert session.wait(10) != 0
            assert psql("SELECT count(*) FROM pg_roles WHERE rolname LIKE 'gl\\_%'") == "0"
            assert (
                run(
                    *kube, "get", "secret", receipt["credentialSecretRef"], "--ignore-not-found", "-o", "name"
                )
                == ""
            )
    except Exception:
        if log_path.exists():
            for line in log_path.read_text(encoding="utf-8", errors="replace").splitlines()[-60:]:
                print(line.replace(password, "[redacted]"))
        raise
    finally:
        stop(session)
        stop(operator)
        subprocess.run(["docker", "rm", "-f", name], check=False, capture_output=True)
        subprocess.run(
            [
                *kube,
                "patch",
                "accessrequest",
                "review",
                "--type=merge",
                "-p",
                '{"metadata":{"finalizers":[]}}',
            ],
            check=False,
            capture_output=True,
        )
        subprocess.run([*kube, "delete", "namespace", name, "--wait=false"], check=False, capture_output=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("context")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--restart", action="store_true")
    mode.add_argument("--revoke", action="store_true")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as directory:
        scenario(args.context, Path(directory), args.restart, args.revoke)
    print("Verified PostgreSQL access, session termination and credential removal.")
