import argparse
import base64
import json
import re
import ssl
from pathlib import Path


def webhook(namespace, service, certificate):
    for label in (namespace, service):
        if not re.fullmatch(r"[a-z0-9](?:[-a-z0-9]{0,61}[a-z0-9])?", label):
            raise ValueError("Namespace and service must be valid Kubernetes labels")
    ssl.PEM_cert_to_DER_cert(certificate)
    return {
        "apiVersion": "admissionregistration.k8s.io/v1",
        "kind": "MutatingWebhookConfiguration",
        "metadata": {"name": f"grantlapse-{namespace}"},
        "webhooks": [
            {
                "name": "accessrequests.grantlapse.ahmershah.dev",
                "admissionReviewVersions": ["v1"],
                "sideEffects": "None",
                "failurePolicy": "Fail",
                "timeoutSeconds": 5,
                "namespaceSelector": {"matchLabels": {"kubernetes.io/metadata.name": namespace}},
                "clientConfig": {
                    "service": {
                        "namespace": namespace,
                        "name": service,
                        "port": 443,
                        "path": "/admission/accessrequests",
                    },
                    "caBundle": base64.b64encode(certificate.encode()).decode(),
                },
                "rules": [
                    {
                        "operations": ["CREATE", "UPDATE"],
                        "apiGroups": ["grantlapse.ahmershah.dev"],
                        "apiVersions": ["v1alpha1"],
                        "resources": ["accessrequests"],
                        "scope": "Namespaced",
                    }
                ],
            }
        ],
    }


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("namespace")
    parser.add_argument("service")
    parser.add_argument("ca_certificate", type=Path)
    args = parser.parse_args()
    print(json.dumps(webhook(args.namespace, args.service, args.ca_certificate.read_text()), indent=2))
