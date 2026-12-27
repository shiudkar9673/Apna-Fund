# Only for the isolated B2-M5 compose project after the standard local seed.
$env:COMPOSE_PROJECT_NAME='apna-b2m5-reversals'
@"
INSERT INTO memberships (id, fund_id, user_id, role, active_from)
VALUES ('00000000-0000-0000-0000-000000000014','00000000-0000-0000-0000-000000000001',
        '00000000-0000-0000-0000-000000000004','VICE_ADMIN','2026-12-01')
ON CONFLICT (id) DO NOTHING;
"@ | docker compose -p apna-b2m5-reversals exec -T postgres psql -U postgres -d fund_db -v ON_ERROR_STOP=1
if ($LASTEXITCODE) {throw 'Vice fixture failed'}
