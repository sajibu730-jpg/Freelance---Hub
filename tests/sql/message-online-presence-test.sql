\\set ON_ERROR_STOP on
begin;

do $$
begin
  if not exists (select 1 from pg_roles where rolname='authenticated') then create role authenticated; end if;
  if not exists (select 1 from pg_roles where rolname='anon') then create role anon; end if;
end $$;

create schema if not exists auth;
create or replace function auth.uid()
returns uuid language sql stable
as $$ select nullif(current_setting('request.jwt.claim.sub', true), '')::uuid $$;

create table auth.users(id uuid primary key);
create table public.conversations(
  id uuid primary key,
  client_id uuid not null,
  freelancer_id uuid not null
);

\\ir ../../supabase/migrations/20261211003000_secure_message_online_presence.sql

insert into auth.users(id) values
('10000000-0000-0000-0000-000000000001'),
('20000000-0000-0000-0000-000000000002'),
('30000000-0000-0000-0000-000000000003');

insert into public.conversations(id, client_id, freelancer_id) values
('40000000-0000-0000-0000-000000000004',
 '10000000-0000-0000-0000-000000000001',
 '20000000-0000-0000-0000-000000000002');

-- Client heartbeat is persisted, and only the other participant can read it.
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000001',true);
select public.heartbeat_presence();

select set_config('request.jwt.claim.sub','20000000-0000-0000-0000-000000000002',true);
do $$
declare v record;
begin
  select * into v from public.get_conversation_presence('40000000-0000-0000-0000-000000000004');
  if not v.is_online or v.last_seen_at is null then
    raise exception 'Online participant presence was not returned';
  end if;
end $$;

-- A non-participant cannot query presence by guessing a conversation ID.
select set_config('request.jwt.claim.sub','30000000-0000-0000-0000-000000000003',true);
do $$
begin
  begin
    perform * from public.get_conversation_presence('40000000-0000-0000-0000-000000000004');
    raise exception 'Non-participant unexpectedly read presence';
  exception when others then
    if sqlerrm='Non-participant unexpectedly read presence' then raise; end if;
    if sqlerrm not like '%access denied%' then raise; end if;
  end;
end $$;

-- Participant marks offline; last-seen remains available to the other participant.
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000001',true);
select public.mark_presence_offline();
select set_config('request.jwt.claim.sub','20000000-0000-0000-0000-000000000002',true);
do $$
declare v record;
begin
  select * into v from public.get_conversation_presence('40000000-0000-0000-0000-000000000004');
  if v.is_online or v.last_seen_at is null then
    raise exception 'Offline / last-seen state is incorrect';
  end if;
end $$;

-- A stale heartbeat is never shown as Active even if an old row still says online.
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000001',true);
update freelance_hub_private.user_presence
set is_online=true, last_seen_at=now()-interval '3 minutes'
where user_id=auth.uid();
select set_config('request.jwt.claim.sub','20000000-0000-0000-0000-000000000002',true);
do $$
declare v record;
begin
  select * into v from public.get_conversation_presence('40000000-0000-0000-0000-000000000004');
  if v.is_online then raise exception 'Stale heartbeat was incorrectly shown Active'; end if;
end $$;

-- No direct table access is granted to app roles.
do $$
begin
  if has_table_privilege('authenticated','freelance_hub_private.user_presence','SELECT') then
    raise exception 'Authenticated role must not read private presence table directly';
  end if;
  if has_table_privilege('anon','freelance_hub_private.user_presence','SELECT') then
    raise exception 'Anon role must not read private presence table';
  end if;
end $$;

rollback;
