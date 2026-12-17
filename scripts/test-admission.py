import json
import re
import subprocess
import sys
import tempfile
import uuid
from pathlib import Path

from decision_fixture import exercise_decisions
from lifecycle_fixture import ROOT, run


def exercise(cluster, folder):
    if not re.fullmatch(r"[a-z0-9][a-z0-9-]{0,58}", cluster):
        raise ValueError("Expected a disposable kind cluster name")
    namespace = "admission-" + uuid.uuid4().hex[:10]
    tag = "grantlapse-admission:" + namespace
    ctx = "kind-" + cluster
    config_file = folder / "cluster.yaml"
    config_file.write_text(
        run("kubectl", "--context", ctx, "config", "view", "--raw", "--minify", "--flatten")
    )
    kube = ["kubectl", "--kubeconfig", str(config_file), "-n", namespace]
    base = "eclipse-temurin:21-jre@sha256:29a28010cbba870b62ada5c495c258393aef8476c9ba886059de4901024bbd6b"
    recipe = (
        f'FROM {base}\nCOPY . /app/\nUSER 10001:10001\nENTRYPOINT ["java","-jar","/app/quarkus-run.jar"]\n'
    )
    try:
        run(
            "docker",
            "build",
            "-t",
            tag,
            "-f",
            "-",
            str(ROOT / "operator/target/quarkus-app"),
            data=recipe,
            timeout=300,
        )
        run("kind", "load", "docker-image", "--name", cluster, tag, timeout=300)
        run(*kube, "apply", "-f", str(ROOT / "operator/src/main/resources/crd"))
        run(*kube, "create", "namespace", namespace)
        with tempfile.TemporaryDirectory() as directory:
            crt, key = Path(directory) / "server.crt", Path(directory) / "server.key"
            host = f"grantlapse.{namespace}.svc"
            run(
                "openssl",
                "req",
                "-x509",
                "-newkey",
                "rsa:2048",
                "-nodes",
                "-days",
                "1",
                "-subj",
                f"/CN={host}",
                "-addext",
                f"subjectAltName=DNS:{host},IP:127.0.0.1",
                "-keyout",
                str(key),
                "-out",
                str(crt),
            )
            run(*kube, "create", "secret", "tls", "webhook-tls", "--cert", str(crt), "--key", str(key))
            run(*kube, "create", "serviceaccount", "grantlapse-operator")
            run(
                *kube,
                "create",
                "role",
                "watch-requests",
                "--verb=get,list,watch,patch,update",
                "--resource=accessrequests.grantlapse.ahmershah.dev,accessrequests.grantlapse.ahmershah.dev/status",
            )
            run(
                *kube,
                "create",
                "rolebinding",
                "operator",
                "--role=watch-requests",
                "--serviceaccount",
                namespace + ":grantlapse-operator",
            )
            run(
                *kube,
                "create",
                "role",
                "requester",
                "--verb=create,get,patch",
                "--resource=accessrequests.grantlapse.ahmershah.dev",
            )
            run(*kube, "create", "rolebinding", "requester", "--role=requester", "--user=fixture-analyst")
            pod = {
                "serviceAccountName": "grantlapse-operator",
                "containers": [
                    {
                        "name": "operator",
                        "image": tag,
                        "imagePullPolicy": "Never",
                        "env": [
                            {"name": "QUARKUS_HTTP_SSL_CERTIFICATE_FILES", "value": "/tls/tls.crt"},
                            {"name": "QUARKUS_HTTP_SSL_CERTIFICATE_KEY_FILES", "value": "/tls/tls.key"},
                            {"name": "QUARKUS_HTTP_INSECURE_REQUESTS", "value": "disabled"},
                            {"name": "GRANTLAPSE_AUTH_PEER_LIMIT", "value": "16"},
                            {"name": "QUARKUS_OPERATOR_SDK_NAMESPACES", "value": namespace},
                        ],
                        "readinessProbe": {"tcpSocket": {"port": 8443}},
                        "volumeMounts": [{"name": "tls", "mountPath": "/tls", "readOnly": True}],
                    }
                ],
                "volumes": [{"name": "tls", "secret": {"secretName": "webhook-tls"}}],
            }
            deployment = {
                "apiVersion": "apps/v1",
                "kind": "Deployment",
                "metadata": {"name": "grantlapse"},
                "spec": {
                    "selector": {"matchLabels": {"app": "grantlapse"}},
                    "template": {"metadata": {"labels": {"app": "grantlapse"}}, "spec": pod},
                },
            }
            run(*kube, "create", "-f", "-", data=json.dumps(deployment))
            run(*kube, "expose", "deployment", "grantlapse", "--port=443", "--target-port=8443")
            run(*kube, "rollout", "status", "deployment/grantlapse", "--timeout=80s")
            config = run(
                sys.executable,
                str(ROOT / "scripts/render-admission.py"),
                namespace,
                "grantlapse",
                data=crt.read_text(),
            )
            run(*kube, "apply", "-f", "-", data=config)
            resource = {
                "apiVersion": "grantlapse.ahmershah.dev/v1alpha1",
                "kind": "AccessRequest",
                "metadata": {"name": "review"},
                "spec": {
                    "policyRef": "reader",
                    "durationMinutes": 1,
                    "reason": "Fixture",
                    "requester": "typed-name",
                },
            }
            run(*kube, "--as=fixture-analyst", "create", "-f", "-", data=json.dumps(resource))
            stored = json.loads(run(*kube, "get", "accessrequest", "review", "-o", "json"))
            assert stored["spec"]["requester"] == "fixture-analyst"
            edit = subprocess.run(
                [
                    *kube,
                    "--as=fixture-analyst",
                    "patch",
                    "accessrequest",
                    "review",
                    "--type=merge",
                    "-p",
                    '{"spec":{"requester":"another-user"}}',
                ],
                capture_output=True,
                text=True,
                check=False,
            )
            assert edit.returncode and "immutable" in edit.stderr
            run(
                *kube,
                "wait",
                "--for=jsonpath={.status.phase}=Requested",
                "accessrequest/review",
                "--timeout=45s",
            )
            protected = json.loads(run(*kube, "get", "accessrequest", "review", "-o", "json"))
            assert "grantlapse.ahmershah.dev/remove-access" in protected["metadata"]["finalizers"]
            change = subprocess.run(
                [
                    *kube,
                    "--as=fixture-analyst",
                    "patch",
                    "accessrequest",
                    "review",
                    "--type=merge",
                    "-p",
                    '{"metadata":{"finalizers":[]}}',
                ],
                capture_output=True,
                text=True,
                check=False,
            )
            assert change.returncode and "cleanup metadata is protected" in change.stderr
            resource["metadata"] = {
                "name": "owned",
                "ownerReferences": [
                    {"apiVersion": "v1", "kind": "ConfigMap", "name": "fixture", "uid": "fixture"}
                ],
            }
            owned = subprocess.run(
                [*kube, "--as=fixture-analyst", "create", "-f", "-"],
                input=json.dumps(resource),
                capture_output=True,
                text=True,
                check=False,
            )
            assert owned.returncode and "owner references" in owned.stderr
            exercise_decisions(kube, namespace, crt)
    finally:
        subprocess.run(
            [
                *kube,
                "delete",
                "mutatingwebhookconfiguration",
                "grantlapse-" + namespace,
                "--ignore-not-found",
            ],
            check=False,
            capture_output=True,
        )
        subprocess.run(
            [*kube, "delete", "accessrequests", "--all", "--ignore-not-found", "--timeout=30s"],
            check=False,
            capture_output=True,
            timeout=40,
        )
        subprocess.run(
            [*kube, "delete", "namespace", namespace, "--ignore-not-found", "--wait=false"],
            check=False,
            capture_output=True,
        )
        subprocess.run(["docker", "image", "rm", tag], check=False, capture_output=True)


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as workspace:
        exercise(sys.argv[1], Path(workspace))
    print("Verified requester identity and policy decisions through Kubernetes and HTTPS.")
