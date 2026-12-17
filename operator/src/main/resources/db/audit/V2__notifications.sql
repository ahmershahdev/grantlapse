CREATE TABLE grantlapse_notification (
    event_id uuid NOT NULL REFERENCES grantlapse_audit (id),
    channel varchar(10) NOT NULL CHECK (channel IN ('webhook', 'email')),
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt timestamptz NOT NULL DEFAULT now(),
    lease_until timestamptz,
    delivered_at timestamptz,
    PRIMARY KEY (event_id, channel)
);

CREATE INDEX grantlapse_notification_due ON grantlapse_notification (channel, next_attempt)
WHERE delivered_at IS NULL;
