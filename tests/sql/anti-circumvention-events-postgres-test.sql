-- Isolated PostgreSQL test for server-side anti-circumvention signal metadata.
-- Runs only in disposable CI; never targets Production.
\set ON_ERROR_STOP on
do $roles$
begin
  if not exists (select 1 from pg_roles where rolname='authenticated') then create role authenticated nologin; end if;
  if not exists (select 1 from pg_roles where rolname='anon') then create role anon nologin; end if;
end
$roles$;
create schema auth;
create table auth.users(id uuid primary key);
create or replace function auth.uid() returns uuid language sql stable
as $uid$ select nullif(current_setting('request.jwt.claim.sub',true),'')::uuid $uid$;
grant usage on schema auth to authenticated;
grant execute on function auth.uid() to authenticated;
create table public.app_admins(user_id uuid not null, role text not null, is_active boolean not null default true);
create table public.jobs(id uuid primary key, owner_id uuid not null);
create table public.contracts(id uuid primary key, client_id uuid not null references auth.users(id));
create table public.work_submissions(id uuid primary key default gen_random_uuid(), contract_id uuid not null references public.contracts(id), freelancer_id uuid not null references auth.users(id));
create table public.notifications(id uuid primary key default gen_random_uuid(), user_id uuid not null references auth.users(id), notification_type text not null, title text not null, body text not null, target_type text, target_id uuid);
create table public.conversations(id uuid primary key, job_id uuid, client_id uuid not null, freelancer_id uuid not null);
create table public.messages(
 id uuid primary key, conversation_id uuid not null references public.conversations(id),
 sender_id uuid not null references auth.users(id), body text not null,
 created_at timestamptz not null default now(), read_at timestamptz,
 reply_to_message_id uuid, deleted_at timestamptz
);
insert into auth.users values
 ('10000000-0000-0000-0000-000000000001'),
 ('10000000-0000-0000-0000-000000000002'),
 ('10000000-0000-0000-0000-000000000003');
insert into public.app_admins values ('10000000-0000-0000-0000-000000000001','owner',true);
insert into public.conversations values
 ('30000000-0000-0000-0000-000000000001',null,
  '10000000-0000-0000-0000-000000000001','10000000-0000-0000-0000-000000000002');
\i supabase/migrations/20261206130000_owner_controlled_moderation_permissions.sql
\i supabase/migrations/20261206140000_protection_reports_moderation_appeals.sql
\i supabase/migrations/20261217100000_server_side_anti_circumvention_events.sql

-- Email and payment/work requests are detected server-side, without persisting message text.
insert into public.messages(id,conversation_id,sender_id,body) values
 ('40000000-0000-0000-0000-000000000001','30000000-0000-0000-0000-000000000001',
  '10000000-0000-0000-0000-000000000001','Please email me at freelancer@example.com'),
 ('40000000-0000-0000-0000-000000000002','30000000-0000-0000-0000-000000000001',
  '10000000-0000-0000-0000-000000000001','Please pay outside the platform using PayPal'),
 ('40000000-0000-0000-0000-000000000003','30000000-0000-0000-0000-000000000001',
  '10000000-0000-0000-0000-000000000001','Can we discuss the project scope tomorrow?');
do $$
begin
 if (select count(*) from public.anti_circumvention_events) <> 2 then
   raise exception 'Expected exactly two server-side signal events';
 end if;
 if not exists(select 1 from public.anti_circumvention_events
   where message_id='40000000-0000-0000-0000-000000000002'
     and severity='review_suggested'
     and 'external_payment_request'=any(signal_codes)) then
   raise exception 'Off-platform payment request was not marked for human review';
 end if;
 if exists(select 1 from information_schema.columns
   where table_schema='public' and table_name='anti_circumvention_events' and column_name in ('body','message_text','raw_message')) then
   raise exception 'Raw message content must not be stored in event table';
 end if;
end $$;

-- Re-editing a message refreshes the same event, never duplicates it.
update public.messages set body='Please contact me at new-address@example.org'
where id='40000000-0000-0000-0000-000000000001';
do $$
begin
 if (select count(*) from public.anti_circumvention_events
     where message_id='40000000-0000-0000-0000-000000000001') <> 1 then
   raise exception 'Message edit duplicated or lost its signal event';
 end if;
end $$;

-- Editing to benign content clears the current signal.
update public.messages set body='Thanks, I will send the files here.'
where id='40000000-0000-0000-0000-000000000001';
do $$
begin
 if exists(select 1 from public.anti_circumvention_events
   where message_id='40000000-0000-0000-0000-000000000001') then
   raise exception 'Benign edited message retained stale signal';
 end if;
end $$;

-- Soft deletion clears the signal record.
update public.messages set deleted_at=now()
where id='40000000-0000-0000-0000-000000000002';
do $$
begin
 if exists(select 1 from public.anti_circumvention_events
   where message_id='40000000-0000-0000-0000-000000000002') then
   raise exception 'Deleted message retained a signal event';
 end if;
end $$;

-- Create a fresh signal after deletion cleanup for the access-control assertions.
insert into public.messages(id,conversation_id,sender_id,body) values
 ('40000000-0000-0000-0000-000000000004','30000000-0000-0000-0000-000000000001',
  '10000000-0000-0000-0000-000000000001','Message me on Telegram @freelancehub_test');

-- Only an Owner/authorized moderator can read event metadata.
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000002',false);
set role authenticated;
do $$
begin
 if (select count(*) from public.anti_circumvention_events) <> 0 then
   raise exception 'Ordinary participant read moderator-only events';
 end if;
end $$;
reset role;
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000001',false);
set role authenticated;
do $$
begin
 if auth.uid() <> '10000000-0000-0000-0000-000000000001'::uuid then
   raise exception 'Owner test identity mismatch: auth.uid() did not resolve to the seeded Owner';
 end if;
 if not public.can_moderate_protection_reports() then
   raise exception 'Owner capability check returned false before RLS metadata read';
 end if;
 if (select count(*) from public.anti_circumvention_events) <> 1 then
   raise exception 'Owner cannot read moderation signal metadata';
 end if;
end $$;
reset role;
select 'PASS: server-side detection, metadata-only storage, edit refresh, deletion cleanup, moderator-only access' as result;
