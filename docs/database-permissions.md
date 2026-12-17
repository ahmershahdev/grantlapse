# Database administrator permissions

Use a dedicated login per database endpoint. Store its credentials in the referenced Kubernetes Secret and
configure certificate verification with the operator's truststore. The adapter requires the privileges below
for its account lifecycle. Pre-create the `report_reader` role with only the data permissions users need.
Run setup as an authorized database administrator. Substitute a securely generated credential for the
placeholder through your database administration process.

## PostgreSQL 17–19

```sql
CREATE ROLE grantlapse_admin LOGIN CREATEROLE PASSWORD '<generated-password>';
GRANT CONNECT ON DATABASE reports TO grantlapse_admin;
GRANT pg_signal_backend TO grantlapse_admin;
GRANT report_reader TO grantlapse_admin WITH ADMIN TRUE, INHERIT FALSE, SET FALSE;
```

`CREATEROLE` and the policy role's admin option allow the adapter to create, mark, update and drop its own
logins. PostgreSQL grants the creator administration rights over newly created roles. `pg_signal_backend`
allows termination of non-superuser sessions; this is a broad server privilege. The adapter queries role
metadata and shared dependencies to identify owned objects before removal. The policy role must permit
connection and any required schema access. Keep privileged roles outside the policy set.

See [role attributes](https://www.postgresql.org/docs/17/role-attributes.html) and
[session termination functions](https://www.postgresql.org/docs/17/functions-admin.html).

## MySQL 8.4 and 9.7

```sql
CREATE USER 'grantlapse_admin'@'%' IDENTIFIED BY '<generated-password>' REQUIRE SSL;
GRANT CREATE USER, PROCESS, CONNECTION_ADMIN ON *.* TO 'grantlapse_admin'@'%';
GRANT SELECT (User, Host, User_attributes) ON mysql.user TO 'grantlapse_admin'@'%';
GRANT 'report_reader' TO 'grantlapse_admin'@'%' WITH ADMIN OPTION;
SET DEFAULT ROLE 'report_reader' TO 'grantlapse_admin'@'%';
```

Restrict the administrator account's host pattern to your actual operator network where possible.
`CREATE USER` covers account creation, modification, removal and default-role assignment. The specific
role grant permits delegation without global `ROLE_ADMIN`. Activate an allowed role that has access to the
configured database. `PROCESS` and `CONNECTION_ADMIN` permit inspecting and ending other user sessions.
The column-level grant enables the ownership-marker lookup without granting access to password hashes.
MySQL's definer checks also prevent removal of users referenced by protected database objects. If a user
owns a database object, keep the account locked and have an administrator resolve the ownership before retrying.

See [account privileges](https://dev.mysql.com/doc/refman/8.4/en/privileges-provided.html),
[USER_ATTRIBUTES](https://dev.mysql.com/doc/refman/8.4/en/information-schema-user-attributes-table.html), and
[default roles](https://dev.mysql.com/doc/refman/8.4/en/set-default-role.html).

## SQL Server 2022 and 2025

```sql
USE master;
CREATE LOGIN grantlapse_admin WITH PASSWORD = '<generated-password>';
GRANT ALTER ANY LOGIN, ALTER ANY CONNECTION, VIEW SERVER PERFORMANCE STATE TO grantlapse_admin;
USE reports;
CREATE USER grantlapse_admin FOR LOGIN grantlapse_admin;
GRANT ALTER ANY USER, VIEW DEFINITION TO grantlapse_admin;
GRANT ALTER ON ROLE::report_reader TO grantlapse_admin;
```

The server permissions allow creating and disabling logins, reviewing sessions and terminating them.
The database permissions allow user creation/removal and inspection of schema or object ownership.
The role-scoped `ALTER` permission allows membership changes for approved policy roles. Grant the
role permission for each policy role the operator must manage. Avoid `sysadmin` and broad database
owner membership. The account is still privileged at the instance level; isolate and protect its credential.

See [login permissions](https://learn.microsoft.com/sql/t-sql/statements/create-login-transact-sql),
[database permissions](https://learn.microsoft.com/sql/relational-databases/security/permissions-database-engine), and
[session visibility](https://learn.microsoft.com/sql/relational-databases/system-dynamic-management-views/sys-dm-exec-sessions-transact-sql).

## Verification

The shared integration tests exercise concurrent retries, data read/write permission boundaries,
termination of live sessions, and repeatable removal using dedicated administrator accounts for each engine.
Run `./mvnw verify` with the SQL Server container license accepted through `GRANTLAPSE_SQLSERVER_EULA=Y`.
