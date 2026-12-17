import http.client
import json
import re
import ssl
from pathlib import Path

from lifecycle_fixture import run, wait_for


def serve_revocation(runtime, files, namespace):
    runtime.update(
        {
            "QUARKUS_HTTP_SSL_PORT": "0",
            "QUARKUS_HTTP_SSL_CERTIFICATE_FILES": (files / "tls.crt").as_posix(),
            "QUARKUS_HTTP_SSL_CERTIFICATE_KEY_FILES": (files / "tls.key").as_posix(),
            "GRANTLAPSE_AUTH_ADMIN_GROUP": "system:serviceaccounts:" + namespace,
        }
    )


def revoke(kube, log, certificate):
    def port():
        match = re.search(
            r"https://127\.0\.0\.1:(\d+)", Path(log).read_text(encoding="utf-8", errors="replace")
        )
        return int(match.group(1)) if match else None

    run(*kube, "create", "serviceaccount", "revoker")
    token = run(*kube, "create", "token", "revoker", "--audience=grantlapse.ahmershah.dev", "--duration=10m")
    meta = json.loads(run(*kube, "get", "accessrequest", "review", "-o", "json"))["metadata"]
    trust = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    trust.verify_mode = ssl.CERT_REQUIRED
    trust.check_hostname = True
    trust.load_verify_locations(cafile=str(certificate))
    conn = http.client.HTTPSConnection(
        "127.0.0.1",
        wait_for(port, 15),
        context=trust,
        timeout=12,
    )
    try:
        conn.request(
            "POST",
            "/v1/requests/review/decision",
            json.dumps({"action": "revoke", "uid": meta["uid"], "resourceVersion": meta["resourceVersion"]}),
            {"Authorization": "Bearer " + token, "Content-Type": "application/json"},
        )
        status = conn.getresponse().status
        assert status == 204, f"Expected a recorded revocation, received HTTP {status}"
    finally:
        conn.close()
