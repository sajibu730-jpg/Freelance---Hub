-- Isolated PostgreSQL tests for complaints, moderation decisions, warnings, and appeals.
-- Run only in a disposable CI database. No Production data or credentials are used.
\set ON_ERROR_STOP on

do $roles$
begin
  if not exists (select 1 from pg_roles where rolname = 'authenticated') then
    create role authenticated nologin;
  end if;
  if not exists (select 1 from pg_roles where rolname = 'anon') then
    create role anon nologin;
  end if;
end
$roles$;

create schema auth;
create table auth.users(id uuid primary key);
create or replace function auth.uid()
returns uuid language sql stable
as $$ select nullif(current_setting('request.jwt.claim.sub', true), '')::uuid $$;

create table public.app_admins(
  user_id uuid not null,
  role text not null,
  is_active boolean not null default true
);
create table public.jobs(
  id uuid primary key,
  owner_id uuid not null
);
create table public.contracts(
  id uuid primary key,
  client_id uuid not null
);
create table public.conversations(
  id uuid primary key,
  job_id uuid not null,
  client_id uuid not null,
  freelancer_id uuid not null
);
create table public.work_submissions(
  id uuid primary key,
  contract_id uuid not null,
  freelancer_id uuid not null
);
create table public.notifications(
  id bigint generated always as identity primary key,
  user_id uuid not null,
  notification_type text not null,
  title text not null,
  body text not null,
  target_type text,
  target_id uuid
);

insert into auth.users(id) values
('10000000-0000-0000-0000-000000000001'), -- reporter
('10000000-0000-0000-0000-000000000002'), -- reported freelancer
('10000000-0000-0000-0000-000000000003'), -- Owner
('10000000-0000-0000-0000-000000000004'), -- Admin
('10000000-0000-0000-0000-000000000005'); -- unrelated user
insert into public.app_admins(user_id,role,is_active) values
('10000000-0000-0000-0000-000000000003','owner',true),
('10000000-0000-0000-0000-000000000004','admin',true);
insert into public.jobs(id,owner_id) values
('20000000-0000-0000-0000-000000000001','10000000-0000-0000-0000-000000000001');
insert into public.conversations(id,job_id,client_id,freelancer_id) values
('30000000-0000-0000-0000-000000000001',
 '20000000-0000-0000-0000-000000000001',
 '10000000-0000-0000-0000-000000000001',
 '10000000-0000-0000-0000-000000000002');

\i supabase/migrations/20261206130000_owner_controlled_moderation_permissions.sql
\i supabase/migrations/20261206140000_protection_reports_moderation_appeals.sql

-- Anonymous callers cannot submit complaints.
select set_config('request.jwt.claim.sub','',false);
do $$
begin
  begin
    perform public.submit_protection_report(
      '10000000-0000-0000-0000-000000000002','other',
      'This is a sufficiently detailed report for testing.',null,null
    );
    raise exception 'anonymous report submission unexpectedly succeeded';
  exception when sqlstate '28000' then null;
  end;
end $$;

-- Authenticated reporter can submit a complaint about another account.
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000001',false);
create temporary table test_ids(label text primary key, id uuid not null);
insert into test_ids values ('first', public.submit_protection_report(
  '10000000-0000-0000-0000-000000000002','fraud',
  'The freelancer misrepresented the completed work and supplied false evidence.',
  '20000000-0000-0000-0000-000000000001',null
));

-- A user who is not a participant in the conversation cannot file a report
-- merely by guessing a job id or another account's UUID.
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000005',false);
do $block$
begin
  begin
    perform public.submit_protection_report(
      '10000000-0000-0000-0000-000000000002','fraud',
      'This report attempts to target an account outside the reporter conversation.',
      '20000000-0000-0000-0000-000000000001',null
    );
    raise exception 'non-participant report unexpectedly succeeded';
  exception when sqlstate '22023' then null;
  end;
end $block$;
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000001',false);

-- Self-report and malformed text are rejected.
do $block$
begin
  begin
    perform public.submit_protection_report(
      '10000000-0000-0000-0000-000000000001','other',
      'This description is long enough to pass validation.',null,null
    );
    raise exception 'self-report unexpectedly succeeded';
  exception when sqlstate '22023' then null;
  end;
  begin
    perform public.submit_protection_report(
      '10000000-0000-0000-0000-000000000002','other','too short',null,null
    );
    raise exception 'short report unexpectedly succeeded';
  exception when sqlstate '22023' then null;
  end;
end $block$;

-- A report emits a neutral receipt notification, but never a warning or enforcement record.
do $$
begin
  if (select count(*) from public.notifications where notification_type='protection_report_received') <> 1 then
    raise exception 'reported user did not receive exactly one neutral report notification';
  end if;
  if (select user_id from public.notifications where notification_type='protection_report_received')
       <> '10000000-0000-0000-0000-000000000002'::uuid then
    raise exception 'complaint notification was not sent only to the reported user';
  end if;
  if exists(select 1 from public.notifications where notification_type='protection_warning') then
    raise exception 'complaint submission incorrectly emitted a warning';
  end if;
  if exists(select 1 from public.protection_enforcement) then
    raise exception 'complaint submission unexpectedly created enforcement';
  end if;
end $$;

-- Reporter may read their own report; the reported user and unrelated user may not.
set role authenticated;
do $$
begin
  if (select count(*) from public.protection_reports) <> 1 then
    raise exception 'reporter cannot read their own complaint';
  end if;
end $$;
reset role;
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000002',false);
set role authenticated;
do $$
begin
  if (select count(*) from public.protection_reports) <> 0 then
    raise exception 'reported user was exposed the complaint or reporter identity';
  end if;
end $$;
reset role;
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000005',false);
set role authenticated;
do $$
begin
  if (select count(*) from public.protection_reports) <> 0 then
    raise exception 'unrelated user read a complaint';
  end if;
end $$;
reset role;

-- Non-admin cannot make a moderation decision.
do $$
begin
  begin
    perform public.decide_protection_report(
      (select id from test_ids where label='first'),'warning',
      'A valid reason for a moderation decision.','fraud'
    );
    raise exception 'ordinary user unexpectedly moderated a complaint';
  exception when insufficient_privilege then null;
  end;
end $$;

-- Active Owner grants moderation permission to an active Admin.
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000003',false);
select public.set_admin_moderation_permission(
  '10000000-0000-0000-0000-000000000004',true
);

-- Null decisions and unknown warning policy categories must be rejected.
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000003',false);
do $block$
begin
  begin
    perform public.decide_protection_report(
      (select id from test_ids where label='first'),null,
      'A valid length reason for a decision.',null
    );
    raise exception 'null moderation decision unexpectedly succeeded';
  exception when sqlstate '22023' then null;
  end;
  begin
    perform public.decide_protection_report(
      (select id from test_ids where label='first'),'warning',
      'A valid length reason for a decision.','unknown_policy'
    );
    raise exception 'unknown warning policy category unexpectedly succeeded';
  exception when sqlstate '22023' then null;
  end;
end $block$;

-- Owner records a warning. Exactly one warning notification is emitted.
insert into test_ids values ('enforcement', public.decide_protection_report(
  (select id from test_ids where label='first'),'warning',
  'The evidence confirms a violation of the platform policy.','fraud'
));

do $$
begin
  if (select count(*) from public.protection_enforcement where decision='warning') <> 1 then
    raise exception 'warning decision was not audited exactly once';
  end if;
  if (select count(*) from public.notifications where notification_type='protection_warning') <> 1 then
    raise exception 'warning notification was not created exactly once';
  end if;
  if (select user_id from public.notifications where notification_type='protection_warning')
       <> '10000000-0000-0000-0000-000000000002'::uuid then
    raise exception 'warning notification was not sent to the reported user';
  end if;
end $$;

-- A repeated decision is rejected and cannot duplicate the warning.
do $$
begin
  begin
    perform public.decide_protection_report(
      (select id from test_ids where label='first'),'warning',
      'Duplicate decision should not be accepted.','fraud'
    );
    raise exception 'duplicate moderation decision unexpectedly succeeded';
  exception when sqlstate '55000' then null;
  end;
  if (select count(*) from public.notifications where notification_type='protection_warning') <> 1 then
    raise exception 'duplicate warning notification was created';
  end if;
end $$;

-- The target can read their enforcement detail, but another user cannot.
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000002',false);
set role authenticated;
do $$
begin
  if (select count(*) from public.protection_enforcement) <> 1 then
    raise exception 'target cannot read their enforcement detail';
  end if;
end $$;
reset role;
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000005',false);
set role authenticated;
do $$
begin
  if (select count(*) from public.protection_enforcement) <> 0 then
    raise exception 'unrelated user read an enforcement detail';
  end if;
end $$;
reset role;

-- Only the warned user can appeal; only one appeal is accepted.
do $$
begin
  begin
    perform public.submit_protection_appeal(
      (select id from test_ids where label='enforcement'),
      'I respectfully disagree with the evidence and request a second review.'
    );
    raise exception 'unrelated user unexpectedly appealed';
  exception when insufficient_privilege then null;
  end;
end $$;
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000002',false);
select public.submit_protection_appeal(
  (select id from test_ids where label='enforcement'),
  'I respectfully disagree with the evidence and request a second review.'
);
do $$
begin
  if (select appeal_status from public.protection_enforcement
      where id = (select id from test_ids where label='enforcement')) <> 'submitted' then
    raise exception 'appeal status was not recorded';
  end if;
  begin
    perform public.submit_protection_appeal(
      (select id from test_ids where label='enforcement'),
      'A second appeal should not be accepted by the backend.'
    );
    raise exception 'duplicate appeal unexpectedly succeeded';
  exception when sqlstate '55000' then null;
  end;
end $$;


-- Only a moderator can review an appeal; an upheld or overturned result is
-- recorded once and the target receives a separate appeal-result notification.
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000005',false);
do $block$
begin
  begin
    perform public.review_protection_appeal(
      (select id from test_ids where label='enforcement'),
      'overturned',
      'The appeal review reason is long enough.'
    );
    raise exception 'unprivileged user unexpectedly reviewed an appeal';
  exception when insufficient_privilege then null;
  end;
end $block$;

select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000004',false);
do $block$
begin
  if (select count(*) from public.list_protection_appeals()) <> 1 then
    raise exception 'moderator appeal queue did not return the pending appeal';
  end if;
end $block$;
do $block$
begin
  begin
    perform public.review_protection_appeal(
      (select id from test_ids where label='enforcement'),
      null,
      'A valid length reason for an appeal decision.'
    );
    raise exception 'null appeal outcome unexpectedly succeeded';
  exception when sqlstate '22023' then null;
  end;
end $block$;
select public.review_protection_appeal(
  (select id from test_ids where label='enforcement'),
  'overturned',
  'The submitted evidence does not support the original warning.'
);
do $block$
begin
  if (select appeal_outcome from public.protection_enforcement
      where id = (select id from test_ids where label='enforcement')) <> 'overturned' then
    raise exception 'appeal outcome was not saved';
  end if;
  if (select count(*) from public.notifications where notification_type='protection_appeal_reviewed') <> 1 then
    raise exception 'appeal result notification was not created exactly once';
  end if;
  begin
    perform public.review_protection_appeal(
      (select id from test_ids where label='enforcement'),
      'upheld',
      'A duplicate appeal review should not be accepted.'
    );
    raise exception 'duplicate appeal review unexpectedly succeeded';
  exception when sqlstate '55000' then null;
  end;
end $block$;

-- A no-violation decision must not emit a warning notification.
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000001',false);
insert into test_ids values ('second', public.submit_protection_report(
  '10000000-0000-0000-0000-000000000002','other',
  'A separate complaint to test a no-violation outcome.'
));
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000004',false);
select public.decide_protection_report(
  (select id from test_ids where label='second'),'no_violation',
  'The available evidence does not establish a policy violation.',null
);
do $$
begin
  if (select count(*) from public.notifications where notification_type='protection_warning') <> 1 then
    raise exception 'no-violation decision incorrectly changed the existing warning count';
  end if;
end $$;

select 'PASS: complaint privacy, Owner/Admin permission gate, audited decisions, one-time warnings, and target-only appeals' as result;
