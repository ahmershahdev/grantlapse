CREATE TABLE grantlapse_audit (
    id uuid PRIMARY KEY,
    namespace varchar(253) NOT NULL,
    request_uid uuid NOT NULL,
    request_name varchar(253) NOT NULL,
    policy varchar(253) NOT NULL,
    requester varchar(253) NOT NULL,
    event varchar(32) NOT NULL,
    phase varchar(16) NOT NULL,
    actor varchar(253) NOT NULL,
    occurred_at timestamptz NOT NULL
);

CREATE INDEX grantlapse_audit_history ON grantlapse_audit (namespace, occurred_at DESC, id DESC);
CREATE INDEX grantlapse_audit_request ON grantlapse_audit (namespace, request_uid);

CREATE FUNCTION grantlapse_audit_no_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Audit entries are append-only';
END;
$$;

CREATE TRIGGER grantlapse_audit_immutable BEFORE UPDATE OR DELETE OR TRUNCATE
ON grantlapse_audit FOR EACH STATEMENT EXECUTE FUNCTION grantlapse_audit_no_mutation();
