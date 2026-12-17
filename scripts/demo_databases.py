"""Disposable TLS-enabled database fixtures on the kind Docker network."""
import ipaddress
import json
import secrets
import subprocess
from pathlib import Path

from lifecycle_fixture import run, wait_for


class DemoDatabase:
    def __init__(self, prefix, engine, address, folder, trust):
        self.engine = engine
        self.name = f"{prefix}-{engine.lower()}"
        self.host = str(address)
        self.folder = folder / self.name
        self.folder.mkdir()
        self.admin_password = "Aa1!" + secrets.token_hex(24)
        self.password = "Aa1!" + secrets.token_hex(24)
        (self.folder / "password").write_text(self.password)
        (self.folder / "operator-password").write_text(self.admin_password)
        run("openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
            "-subj", f"/CN={self.host}", "-addext", f"subjectAltName=IP:{self.host}",
            "-keyout", str(self.folder / "tls.key"), "-out", str(self.folder / "tls.crt"))
        run("keytool", "-importcert", "-noprompt", "-alias", self.name, "-file", str(self.folder / "tls.crt"),
            "-keystore", str(trust), "-storepass", "changeit")
        self.port = {"PostgreSQL": 5432, "MySQL": 3306, "SQLServer": 1433}[engine]

    def start(self):
        args = ["docker", "run", "-d", "--rm", "--name", self.name, "--network", "kind", "--ip", self.host,
                "--mount", f"type=bind,source={self.folder},target=/fixture,readonly", "--entrypoint", "sh"]
        if self.engine == "PostgreSQL":
            args += ["-e", "POSTGRES_PASSWORD_FILE=/fixture/password", "-e", "POSTGRES_DB=reports", "postgres:17-alpine", "-ec",
                     "cp /fixture/tls.key /tmp/server.key && chmod 600 /tmp/server.key && chown postgres /tmp/server.key && exec docker-entrypoint.sh postgres -c ssl=on -c ssl_cert_file=/fixture/tls.crt -c ssl_key_file=/tmp/server.key"]
        elif self.engine == "MySQL":
            args += ["-e", "MYSQL_ROOT_PASSWORD_FILE=/fixture/password", "-e", "MYSQL_DATABASE=reports", "mysql:8.4.13", "-ec",
                     "cp /fixture/tls.key /tmp/mysql.key && chown mysql:mysql /tmp/mysql.key && chmod 600 /tmp/mysql.key && exec docker-entrypoint.sh mysqld --ssl-ca=/fixture/tls.crt --ssl-cert=/fixture/tls.crt --ssl-key=/tmp/mysql.key --require-secure-transport=ON --innodb-buffer-pool-size=64M --max-connections=50"]
        else:
            (self.folder / "mssql.conf").write_text("[network]\ntlscert=/var/opt/mssql/grantlapse.crt\ntlskey=/var/opt/mssql/grantlapse.key\ntlsprotocols=1.2\nforceencryption=1\n")
            args += ["--memory=2500m", "--user", "0:0", "-e", "MSSQL_MEMORY_LIMIT_MB=1024", "-e", "ACCEPT_EULA=Y", "-e", "MSSQL_PID=Developer", "mcr.microsoft.com/mssql/server:2022-CU20-ubuntu-22.04", "-ec",
                     'cp /fixture/mssql.conf /var/opt/mssql/mssql.conf; cp /fixture/tls.crt /var/opt/mssql/grantlapse.crt; cp /fixture/tls.key /var/opt/mssql/grantlapse.key; chown 10001:0 /var/opt/mssql/grantlapse.* /var/opt/mssql/mssql.conf; chmod 600 /var/opt/mssql/grantlapse.key; export MSSQL_SA_PASSWORD="$(cat /fixture/password)"; exec runuser -u mssql -- /opt/mssql/bin/sqlservr']
        run(*args, timeout=300)

    def admin_sql(self, query):
        commands = {
            "PostgreSQL": 'export PGPASSWORD="$(cat /fixture/password)" PGSSLMODE=require; exec psql -h 127.0.0.1 -U postgres -d reports -XAt -v ON_ERROR_STOP=1',
            "MySQL": 'export MYSQL_PWD="$(cat /fixture/password)"; exec mysql -h 127.0.0.1 --ssl-mode=REQUIRED -uroot -D reports -N -B',
            "SQLServer": 'export SQLCMDPASSWORD="$(cat /fixture/password)"; exec /opt/mssql-tools18/bin/sqlcmd -S localhost -U sa -C -b -i /dev/stdin',
        }
        return run("docker", "exec", "-i", self.name, "sh", "-ec", commands[self.engine], data=query, timeout=20)

    def initialize(self):
        def ready():
            try:
                return "1" in self.admin_sql("SELECT 1;\nGO\n" if self.engine == "SQLServer" else "SELECT 1;\n")
            except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
                return False
        wait_for(ready, seconds=240)
        password = self.admin_password
        if self.engine == "PostgreSQL":
            self.audit_password = "Aa1!" + secrets.token_hex(24)
            sql = f"""CREATE TABLE report (id int); INSERT INTO report VALUES (1);
CREATE ROLE report_reader NOLOGIN; GRANT SELECT ON report TO report_reader;
CREATE ROLE grantlapse_admin LOGIN CREATEROLE PASSWORD '{password}';
GRANT pg_signal_backend TO grantlapse_admin;
GRANT report_reader TO grantlapse_admin WITH ADMIN TRUE, INHERIT FALSE, SET FALSE;
CREATE ROLE grantlapse_audit LOGIN PASSWORD '{self.audit_password}';
CREATE DATABASE audit OWNER grantlapse_audit;
"""
        elif self.engine == "MySQL":
            sql = f"""CREATE TABLE report (id int); INSERT INTO report VALUES (1);
CREATE ROLE 'report_reader'; GRANT SELECT ON reports.report TO 'report_reader';
CREATE USER 'grantlapse_admin'@'%' IDENTIFIED BY '{password}' REQUIRE SSL;
GRANT CREATE USER, PROCESS, CONNECTION_ADMIN ON *.* TO 'grantlapse_admin'@'%';
GRANT SELECT (User, Host, User_attributes) ON mysql.user TO 'grantlapse_admin'@'%';
GRANT 'report_reader' TO 'grantlapse_admin'@'%' WITH ADMIN OPTION;
SET DEFAULT ROLE 'report_reader' TO 'grantlapse_admin'@'%';
"""
        else:
            sql = f"""CREATE DATABASE reports;
GO
USE master;
CREATE LOGIN grantlapse_admin WITH PASSWORD='{password}';
GRANT ALTER ANY LOGIN, ALTER ANY CONNECTION, VIEW SERVER PERFORMANCE STATE TO grantlapse_admin;
GO
USE reports;
CREATE TABLE report (id int); INSERT INTO report VALUES (1);
CREATE ROLE report_reader; GRANT SELECT ON report TO report_reader;
CREATE USER grantlapse_admin FOR LOGIN grantlapse_admin;
GRANT ALTER ANY USER, VIEW DEFINITION TO grantlapse_admin;
GRANT ALTER ON ROLE::report_reader TO grantlapse_admin;
GO
"""
        self.admin_sql(sql)

    def query(self, credential, query):
        commands = {
            "PostgreSQL": 'read -r PGPASSWORD; export PGPASSWORD PGSSLMODE=require; exec psql -h 127.0.0.1 -U "$1" -d reports -XAt -v ON_ERROR_STOP=1 -c "$2"',
            "MySQL": 'read -r MYSQL_PWD; export MYSQL_PWD; exec mysql -h 127.0.0.1 --ssl-mode=REQUIRED -u "$1" -D reports -N -B -e "$2"',
            "SQLServer": 'read -r SQLCMDPASSWORD; export SQLCMDPASSWORD; exec /opt/mssql-tools18/bin/sqlcmd -S localhost -U "$1" -d reports -C -b -h -1 -W -Q "$2"',
        }
        result = subprocess.run(["docker", "exec", "-i", self.name, "sh", "-ec", commands[self.engine], "query", credential["username"], query],
                                input=(credential["password"] + "\n").encode(), capture_output=True, check=True, timeout=20)
        return result.stdout.decode().strip()


def fixtures(prefix, folder):
    network = json.loads(run("docker", "network", "inspect", "kind"))[0]
    subnet = next(ipaddress.ip_network(c["Subnet"]) for c in network["IPAM"]["Config"] if ":" not in c["Subnet"])
    used = {str(ipaddress.ip_interface(c["IPv4Address"]).ip) for c in network["Containers"].values()}
    addresses = [ipaddress.ip_address(int(subnet.broadcast_address) - i) for i in range(10, 100)
                 if ipaddress.ip_address(int(subnet.broadcast_address) - i) in subnet and str(ipaddress.ip_address(int(subnet.broadcast_address) - i)) not in used]
    trust = folder / "trust.p12"
    return [DemoDatabase(prefix, engine, address, folder, trust) for engine, address in zip(("PostgreSQL", "MySQL", "SQLServer"), addresses)], trust
