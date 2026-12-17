"""Generate the OLM bundle from the same deployment, RBAC and CRDs as Helm."""

import argparse
import base64
import json
import re
import shutil
import sys
import tempfile
from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parents[1]
CHART = ROOT / "charts/grantlapse"
CRDS = ROOT / "operator/src/main/resources/crd"
OUTPUT = ROOT / "olm/generated/grantlapse"
SERVICE_ACCOUNT = "grantlapse-operator"
GROUP = "grantlapse.ahmershah.dev"
SCORECARD = "quay.io/operator-framework/scorecard-test:v1.42.3"


def write_yaml(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(yaml.safe_dump(value, sort_keys=False), encoding="utf-8", newline="\n")


def deployment_and_permissions(rendered, image):
    resources = {(doc["kind"], doc["metadata"]["name"]): doc for doc in yaml.safe_load_all(rendered) if doc}
    deployment = resources["Deployment", SERVICE_ACCOUNT]["spec"]
    pod = deployment["template"]["spec"]
    container = pod["containers"][0]
    container["image"] = image
    namespace = {"name": "POD_NAMESPACE", "valueFrom": {"fieldRef": {"fieldPath": "metadata.namespace"}}}
    replacements = {
        "QUARKUS_HTTP_SSL_CERTIFICATE_FILES": "/apiserver.local.config/certificates/apiserver.crt",
        "QUARKUS_HTTP_SSL_CERTIFICATE_KEY_FILES": "/apiserver.local.config/certificates/apiserver.key",
        "QUARKUS_OPERATOR_SDK_NAMESPACES": "$(POD_NAMESPACE)",
        "QUARKUS_KUBERNETES_CLIENT_NAMESPACE": "$(POD_NAMESPACE)",
        "GRANTLAPSE_AUTH_OPERATOR_IDENTITY": f"system:serviceaccount:$(POD_NAMESPACE):{SERVICE_ACCOUNT}",
    }
    container["env"] = [namespace, *[
        {**env, "value": replacements[env["name"]]} if env["name"] in replacements else env
        for env in container["env"]
    ]]
    # OLM provisions and rotates its own webhook certificate and mounts it into the deployment.
    container["volumeMounts"] = [mount for mount in container["volumeMounts"] if mount["name"] != "tls"]
    pod["volumes"] = [volume for volume in pod["volumes"] if volume["name"] != "tls"]
    return {
        "strategy": "deployment",
        "spec": {
            "deployments": [{"name": SERVICE_ACCOUNT, "spec": deployment}],
            "permissions": [{"serviceAccountName": SERVICE_ACCOUNT, "rules": resources["Role", SERVICE_ACCOUNT]["rules"]}],
            "clusterPermissions": [{
                "serviceAccountName": SERVICE_ACCOUNT,
                "rules": resources["ClusterRole", "grantlapse-grantlapse-tokenreview"]["rules"],
            }],
        },
    }


def descriptors(properties):
    return [
        {"path": name, "displayName": name, "description": schema.get("description", name)}
        for name, schema in properties.items()
    ]


def generate(destination, rendered, image, version):
    chart = yaml.safe_load((CHART / "Chart.yaml").read_text(encoding="utf-8"))
    examples = {
        "DatabaseServer": {"engine": "PostgreSQL", "host": "database.example.test", "port": 5432,
                           "database": "reports", "adminSecretRef": "database-admin"},
        "AccessPolicy": {"serverRef": "example-database", "role": "report_reader", "maxDurationMinutes": 30,
                         "requesters": ["analyst"], "approvers": ["manager"]},
        "AccessRequest": {"policyRef": "example-policy", "durationMinutes": 15, "reason": "Review reports"},
    }
    descriptions = {"DatabaseServer": "Database endpoint and administrator Secret reference.",
                    "AccessPolicy": "Predefined role, eligible users, independent approvers and duration.",
                    "AccessRequest": "An expiring database access request and lifecycle."}
    names = {"DatabaseServer": "example-database", "AccessPolicy": "example-policy", "AccessRequest": "example-request"}
    manifests = destination / "manifests"
    manifests.mkdir(parents=True, exist_ok=True)
    owned, samples = [], []
    for path in sorted(CRDS.glob("*.yaml")):
        shutil.copyfile(path, manifests / path.name)
        crd = yaml.safe_load(path.read_text(encoding="utf-8"))
        kind = crd["spec"]["names"]["kind"]
        schema = crd["spec"]["versions"][0]["schema"]["openAPIV3Schema"]["properties"]
        same_api = [{"kind": item, "version": "v1alpha1", "name": item.lower() + "s"} for item in examples]
        owned.append({"name": crd["metadata"]["name"], "version": "v1alpha1", "kind": kind,
                      "displayName": kind, "description": descriptions[kind],
                      "specDescriptors": descriptors(schema["spec"]["properties"]),
                      "statusDescriptors": descriptors(schema.get("status", {}).get("properties", {})),
                      "resources": [*same_api, {"kind": "Secret", "version": "v1", "name": "secrets"}]})
        samples.append({"apiVersion": f"{GROUP}/v1alpha1", "kind": kind,
                        "metadata": {"name": names[kind]}, "spec": examples[kind]})
    name = f"grantlapse.v{version}"
    annotations = {
        "alm-examples": json.dumps(samples), "capabilities": "Basic Install", "categories": "Security",
        "containerImage": image, "repository": chart["sources"][0], "support": "Ahmer Shah",
        "artifacthub.io/category": "security", "artifacthub.io/license": "Apache-2.0",
        "artifacthub.io/prerelease": str(version.startswith("0.")).lower(),
        "artifacthub.io/install": (
            "Create a namespace with an OwnNamespace OperatorGroup and install the signed bundle.\n\n"
            f"```bash\noperator-sdk run bundle ghcr.io/ahmershahdev/grantlapse-olm-bundle:{version} "
            "--namespace grantlapse\n```\n"
        ),
        "artifacthub.io/changes": "- kind: added\n  description: OLM installation with scoped RBAC and managed admission TLS.\n",
        "artifacthub.io/screenshots": chart["annotations"]["artifacthub.io/screenshots"],
    }
    csv = {"apiVersion": "operators.coreos.com/v1alpha1", "kind": "ClusterServiceVersion",
           "metadata": {"name": name, "annotations": annotations},
           "spec": {
               "displayName": "GrantLapse", "version": version, "minKubeVersion": "1.34.0",
               "description": (ROOT / "olm/README.md").read_text(encoding="utf-8"),
               "maturity": "alpha" if version.startswith("0.") else "stable",
               "provider": {"name": "Ahmer Shah", "url": "https://ahmershah.dev"},
               "maintainers": [{"name": "Ahmer Shah", "email": "support@ahmershah.dev"}],
               "links": [{"name": "Website", "url": chart["home"]}, {"name": "Source", "url": chart["sources"][0]}],
               "keywords": chart["keywords"],
               "icon": [{"base64data": base64.b64encode((ROOT / "web/logo.svg").read_text(encoding="utf-8").encode()).decode(),
                         "mediatype": "image/svg+xml"}],
               "installModes": [{"type": mode, "supported": mode == "OwnNamespace"} for mode in
                                ("OwnNamespace", "SingleNamespace", "MultiNamespace", "AllNamespaces")],
               "install": deployment_and_permissions(rendered, image),
               "customresourcedefinitions": {"owned": owned},
               "relatedImages": [{"name": "operator", "image": image}],
               "webhookdefinitions": [{"type": "MutatingAdmissionWebhook", "generateName": f"accessrequests.{GROUP}",
                                       "deploymentName": SERVICE_ACCOUNT, "containerPort": 443, "targetPort": 8443,
                                       "webhookPath": "/admission/accessrequests", "admissionReviewVersions": ["v1"],
                                       "sideEffects": "None", "failurePolicy": "Fail", "timeoutSeconds": 5,
                                       "rules": [{"apiGroups": [GROUP], "apiVersions": ["v1alpha1"],
                                                  "operations": ["CREATE", "UPDATE"], "resources": ["accessrequests"],
                                                  "scope": "Namespaced"}]}],
           }}
    current = tuple(map(int, version.split(".")))
    previous = max(
        (path.name for path in OUTPUT.iterdir() if path.is_dir()
         and re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", path.name)
         and path.name.startswith("0.") == version.startswith("0.")
         and tuple(map(int, path.name.split("."))) < current),
        key=lambda value: tuple(map(int, value.split("."))), default=None)
    if previous is not None:
        csv["spec"]["replaces"] = f"grantlapse.v{previous}"
    write_yaml(manifests / f"{name}.clusterserviceversion.yaml", csv)
    channel = "preview" if version.startswith("0.") else "stable"
    write_yaml(destination / "metadata/annotations.yaml", {"annotations": {
        "operators.operatorframework.io.bundle.mediatype.v1": "registry+v1",
        "operators.operatorframework.io.bundle.manifests.v1": "manifests/",
        "operators.operatorframework.io.bundle.metadata.v1": "metadata/",
        "operators.operatorframework.io.bundle.package.v1": "grantlapse",
        "operators.operatorframework.io.bundle.channels.v1": channel,
        "operators.operatorframework.io.bundle.channel.default.v1": channel,
    }})
    tests = ["basic-check-spec", "olm-bundle-validation", "olm-crds-have-validation", "olm-crds-have-resources",
             "olm-spec-descriptors", "olm-status-descriptors"]
    write_yaml(destination / "tests/scorecard/config.yaml", {
        "kind": "Configuration", "apiVersion": "scorecard.operatorframework.io/v1alpha3",
        "metadata": {"name": "config"}, "stages": [{"parallel": False, "tests": [
            {"image": SCORECARD, "entrypoint": ["scorecard-test", test],
             "labels": {"suite": "basic" if test.startswith("basic") else "olm", "test": test + "-test"}}
            for test in tests]}],
    })


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--check", action="store_true")
    parser.add_argument("--image")
    parser.add_argument("--version")
    args = parser.parse_args()
    rendered = sys.stdin.read()
    version = args.version or str(yaml.safe_load((CHART / "Chart.yaml").read_text(encoding="utf-8"))["appVersion"])
    if not re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", version):
        parser.error("Expected a numeric major.minor.patch version")
    image = args.image or yaml.safe_load((CHART / "values.yaml").read_text(encoding="utf-8"))["operator"]["image"]
    destination = OUTPUT / version
    if args.check:
        with tempfile.TemporaryDirectory() as folder:
            reference = Path(folder)
            generate(reference, rendered, image, version)
            def files(path):
                return {p.relative_to(path): p.read_text(encoding="utf-8") for p in path.rglob("*") if p.is_file()}

            if files(reference) != files(destination):
                raise SystemExit("OLM bundle differs from generated source")
    else:
        generate(destination, rendered, image, version)


if __name__ == "__main__":
    main()
