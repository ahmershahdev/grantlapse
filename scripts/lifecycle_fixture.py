import secrets
import subprocess
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def run(*args, data=None, env=None, timeout=90):
    return subprocess.run(
        args, input=data, capture_output=True, text=True, check=True, timeout=timeout, env=env
    ).stdout.strip()


def wait_for(check, seconds=90):
    until = time.monotonic() + seconds
    while time.monotonic() < until:
        value = check()
        if value:
            return value
        time.sleep(0.5)
    raise TimeoutError("Timed out waiting for " + check.__name__)


def database_credentials(folder):
    trust = folder / "trust.p12"
    password = secrets.token_urlsafe(32)
    database_files = folder / "postgres"
    database_files.mkdir()
    (database_files / "password").write_text(password)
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
        "/CN=localhost",
        "-addext",
        "subjectAltName=DNS:localhost,IP:127.0.0.1",
        "-keyout",
        str(database_files / "tls.key"),
        "-out",
        str(database_files / "tls.crt"),
    )
    run(
        "keytool",
        "-importcert",
        "-noprompt",
        "-alias",
        "fixture",
        "-file",
        str(database_files / "tls.crt"),
        "-keystore",
        str(trust),
        "-storepass",
        "changeit",
    )
    return trust, password, database_files


def start_operator(trust, runtime, log):
    return subprocess.Popen(
        [
            "java",
            "-Djavax.net.ssl.trustStore=" + str(trust),
            "-Djavax.net.ssl.trustStorePassword=changeit",
            "-jar",
            str(ROOT / "operator/target/quarkus-app/quarkus-run.jar"),
        ],
        env=runtime,
        stdout=log,
        stderr=log,
    )


def stop(process):
    if process is not None and process.poll() is None:
        process.terminate()
        try:
            process.wait(12)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait(5)


def start_database(name, database_files):
    run(
        "docker",
        "run",
        "-d",
        "--rm",
        "--name",
        name,
        "-p",
        "127.0.0.1::5432",
        "-v",
        str(database_files) + ":/fixture:ro",
        "-e",
        "POSTGRES_PASSWORD_FILE=/fixture/password",
        "--entrypoint",
        "sh",
        "postgres:17-alpine",
        "-ec",
        "cp /fixture/tls.key /tmp/server.key && chmod 600 /tmp/server.key && chown postgres /tmp/server.key && exec docker-entrypoint.sh postgres -c ssl=on -c ssl_cert_file=/fixture/tls.crt -c ssl_key_file=/tmp/server.key",
    )
    port = int(run("docker", "port", name, "5432/tcp").split(":")[-1])

    def database_ready():
        return (
            subprocess.run(
                ["docker", "exec", name, "pg_isready", "-h", "127.0.0.1"], check=False, capture_output=True
            ).returncode
            == 0
        )

    wait_for(database_ready)
    return port
