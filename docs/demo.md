# Three-database demo

Run in a disposable kind cluster with Docker, kubectl, Helm, Python 3, OpenSSL and Java 21.

```sh
kind create cluster --name grantlapse-demo
export GRANTLAPSE_SQLSERVER_EULA=Y
python3 scripts/test-demo.py kind-grantlapse-demo grantlapse-demo-control-plane
kind delete cluster --name grantlapse-demo
```

Set the license variable only after accepting the SQL Server Developer license for testing.
The demo starts PostgreSQL, MySQL and SQL Server with TLS and dedicated administrators,
installs the chart, and gives five independent clients separate Kubernetes identities.

The clients exercise submission retries, independent approvals and concurrent decisions,
denial, emergency requests, credential isolation, read-only SQL, early removal, expiry,
audit export and 100 concurrent dashboard reads. Containers and test namespaces are removed
at the end.
