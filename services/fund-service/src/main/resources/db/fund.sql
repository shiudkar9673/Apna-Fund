--liquibase formatted sql

--changeset mangesh:fund-001
CREATE TABLE funds (
    id uuid PRIMARY KEY,
    name text NOT NULL,
    status text NOT NULL,
    roster_version bigint NOT NULL CHECK (roster_version > 0)
);
CREATE TABLE memberships (
    id uuid PRIMARY KEY,
    fund_id uuid NOT NULL REFERENCES funds(id),
    user_id uuid NOT NULL,
    role text NOT NULL CHECK (role IN ('MEMBER', 'ADMIN', 'VICE_ADMIN')),
    active_from date NOT NULL,
    ended_on date CHECK (ended_on > active_from),
    UNIQUE (fund_id, user_id)
);
GRANT SELECT ON funds, memberships TO fund_runtime;

--changeset mangesh:fund-002 context:@local
INSERT INTO funds VALUES ('00000000-0000-0000-0000-000000000001', 'Demo Fund', 'LIVE', 1);
INSERT INTO memberships (id, fund_id, user_id, role, active_from) VALUES
('00000000-0000-0000-0000-000000000012', '00000000-0000-0000-0000-000000000001',
 '00000000-0000-0000-0000-000000000002', 'MEMBER', '2026-12-01'),
('00000000-0000-0000-0000-000000000013', '00000000-0000-0000-0000-000000000001',
 '00000000-0000-0000-0000-000000000003', 'ADMIN', '2026-12-01');

--changeset shiudkar9673:fund-003
-- The request reserves the key before creating the fund in the same transaction.
CREATE TABLE setup_requests (
    actor_id uuid NOT NULL,
    request_key uuid NOT NULL,
    fund_id uuid NOT NULL UNIQUE REFERENCES funds(id) DEFERRABLE INITIALLY DEFERRED,
    payload jsonb NOT NULL,
    PRIMARY KEY (actor_id, request_key)
);
GRANT SELECT, INSERT ON setup_requests TO fund_runtime;
GRANT INSERT ON funds, memberships TO fund_runtime;

--changeset shiudkar9673:fund-004
ALTER TABLE memberships ALTER COLUMN active_from DROP NOT NULL;
ALTER TABLE memberships ADD COLUMN joined_on date;
ALTER TABLE memberships ADD COLUMN status text NOT NULL DEFAULT 'ACTIVE';
ALTER TABLE memberships ADD CONSTRAINT membership_activation CHECK (
    (status = 'ACTIVE' AND active_from IS NOT NULL) OR
    (status = 'CATCH_UP_DUE' AND active_from IS NULL AND joined_on IS NOT NULL AND role = 'MEMBER')
);

CREATE TABLE invitations (
    id uuid PRIMARY KEY,
    fund_id uuid NOT NULL REFERENCES funds(id),
    issuer_id uuid NOT NULL,
    issue_key uuid NOT NULL,
    email_hash bytea NOT NULL,
    code_hash bytea NOT NULL UNIQUE,
    created_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL DEFAULT (now() + interval '7 days'),
    accepted_by uuid,
    accept_key uuid,
    accepted_at timestamptz,
    membership_id uuid REFERENCES memberships(id),
    UNIQUE (issuer_id, issue_key),
    UNIQUE (accepted_by, accept_key),
    CHECK (num_nonnulls(accepted_by, accept_key, accepted_at, membership_id) IN (0, 4))
);
CREATE TABLE invitation_limits (
    actor_id uuid PRIMARY KEY,
    window_start timestamptz NOT NULL,
    attempts integer NOT NULL CHECK (attempts BETWEEN 1 AND 10)
);
GRANT SELECT, INSERT, UPDATE (accepted_by, accept_key, accepted_at, membership_id) ON invitations TO fund_runtime;
GRANT SELECT, INSERT, UPDATE (window_start, attempts) ON invitation_limits TO fund_runtime;

--changeset shiudkar9673:fund-005
ALTER TABLE memberships ALTER COLUMN user_id DROP NOT NULL;
ALTER TABLE memberships ADD COLUMN display_name text;
ALTER TABLE memberships ADD COLUMN offline_creator uuid;
ALTER TABLE memberships ADD COLUMN offline_key uuid;
ALTER TABLE memberships ADD COLUMN link_invitation uuid REFERENCES invitations(id);
ALTER TABLE memberships ADD CONSTRAINT offline_request UNIQUE (offline_creator, offline_key);
ALTER TABLE memberships ADD CONSTRAINT offline_identity CHECK (
    (user_id IS NOT NULL AND offline_creator IS NULL AND offline_key IS NULL AND link_invitation IS NULL)
    OR (offline_creator IS NOT NULL AND offline_key IS NOT NULL AND display_name IS NOT NULL
        AND joined_on IS NOT NULL AND role = 'MEMBER')
);
ALTER TABLE invitations ADD COLUMN target_membership_id uuid REFERENCES memberships(id);
ALTER TABLE invitations ADD COLUMN accepted_status text;
GRANT UPDATE (user_id, link_invitation) ON memberships TO fund_runtime;
GRANT UPDATE (accepted_status) ON invitations TO fund_runtime;

--changeset shiudkar9673:fund-006
CREATE TABLE opening_requests (
    fund_id uuid PRIMARY KEY REFERENCES setup_requests(fund_id),
    actor_id uuid NOT NULL,
    roster_version bigint NOT NULL CHECK (roster_version > 0),
    request_key uuid UNIQUE NOT NULL DEFAULT gen_random_uuid()
);
GRANT SELECT, INSERT ON opening_requests TO fund_runtime;

--changeset shiudkar9673:fund-007
ALTER TABLE funds
    ADD COLUMN activation_key uuid,
    ADD COLUMN opening_seal uuid,
    ADD COLUMN opening_batch uuid,
    ADD COLUMN opening_version bigint,
    ADD COLUMN opening_roster bigint,
    ADD CONSTRAINT complete_activation CHECK (
        num_nonnulls(activation_key, opening_seal, opening_batch, opening_version, opening_roster) = 0
        OR (status = 'LIVE' AND num_nonnulls(activation_key, opening_seal, opening_batch, opening_version, opening_roster) = 5)
    );
GRANT UPDATE (status, activation_key, opening_seal, opening_batch, opening_version, opening_roster)
    ON funds TO fund_runtime;

--changeset shiudkar9673:fund-008
ALTER TABLE funds
    ADD COLUMN first_financial_date date,
    ADD COLUMN next_financial_date date,
    ADD COLUMN dispatch_version bigint CHECK (dispatch_version > 0),
    ADD CONSTRAINT valid_calendar CHECK (
        (first_financial_date IS NULL AND next_financial_date IS NULL AND dispatch_version IS NULL)
        OR (first_financial_date IS NOT NULL AND next_financial_date IS NOT NULL
            AND next_financial_date >= first_financial_date)
    );
GRANT UPDATE (first_financial_date, next_financial_date, dispatch_version) ON funds TO fund_runtime;

--changeset shiudkar9673:fund-009 context:@local
UPDATE funds SET first_financial_date = DATE '2026-12-01', next_financial_date = DATE '2026-12-01'
WHERE id = '00000000-0000-0000-0000-000000000001' AND status = 'LIVE' AND first_financial_date IS NULL;

--changeset shiudkar9673:fund-010
CREATE TABLE upi_recipients (
    fund_id uuid PRIMARY KEY REFERENCES funds(id),
    admin_membership uuid NOT NULL REFERENCES memberships(id),
    upi_id varchar(128) NOT NULL CHECK (upi_id ~ '^[a-zA-Z0-9._-]+@[a-zA-Z0-9.-]+$'),
    payee_name varchar(80) NOT NULL CHECK (btrim(payee_name) <> '' AND payee_name !~ '[[:cntrl:]]'),
    demo boolean NOT NULL DEFAULT false
);
GRANT SELECT ON upi_recipients TO fund_runtime;

--changeset shiudkar9673:fund-011 context:@local
INSERT INTO upi_recipients (fund_id, admin_membership, upi_id, payee_name, demo)
SELECT fund_id, id, 'apna.demo@invalid', 'Demo Admin', true FROM memberships
WHERE id = '00000000-0000-0000-0000-000000000013'
  AND fund_id = '00000000-0000-0000-0000-000000000001' AND role = 'ADMIN';
