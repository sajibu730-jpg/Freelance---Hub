-- Disposable PostgreSQL tests for server-authoritative call session authorization.
\set ON_ERROR_STOP on
do $$ begin
 if not exists(select 1 from pg_roles where rolname='authenticated') then create role authenticated nologin; end if;
 if not exists(select 1 from pg_roles where rolname='anon') then create role anon nologin; end if;
end $$;
create schema auth;
create table auth.users(id uuid primary key);
create or replace function auth.uid() returns uuid language sql stable
as $$ select nullif(current_setting('request.jwt.claim.sub',true),'')::uuid $$;
create table public.contracts(
 id uuid primary key, client_id uuid not null references auth.users(id),
 freelancer_id uuid not null references auth.users(id), status text not null
);
insert into auth.users values
 ('10000000-0000-0000-0000-000000000001'),
 ('10000000-0000-0000-0000-000000000002'),
 ('10000000-0000-0000-0000-000000000003');
insert into public.contracts values
 ('20000000-0000-0000-0000-000000000001',
  '10000000-0000-0000-0000-000000000001',
  '10000000-0000-0000-0000-000000000002','active'),
 ('20000000-0000-0000-0000-000000000002',
  '10000000-0000-0000-0000-000000000001',
  '10000000-0000-0000-0000-000000000002','closed');
\i supabase/migrations/20261217120000_in_app_call_session_authorization.sql

-- Client can initiate; recipient is derived from contract, not supplied by client.
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000001',false);
select public.start_in_app_call('20000000-0000-0000-0000-000000000001','video') as call_id \gset
do $$ begin
 if not exists(select 1 from public.call_sessions
   where id=(select id from created_call) and caller_id='10000000-0000-0000-0000-000000000001'
   and recipient_id='10000000-0000-0000-0000-000000000002' and status='ringing') then
   raise exception 'Call recipient was not derived from the active contract';
 end if;
end $$;

-- Cannot create calls for a closed contract or as an unrelated user.
do $$ begin
 begin
  perform public.start_in_app_call('20000000-0000-0000-0000-000000000002','audio');
  raise exception 'Closed contract unexpectedly allowed a call';
 exception when others then
  if sqlerrm='Closed contract unexpectedly allowed a call' then raise; end if;
 end;
end $$;
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000003',false);
do $$ begin
 begin
  perform public.start_in_app_call('20000000-0000-0000-0000-000000000001','audio');
  raise exception 'Non-participant unexpectedly started a call';
 exception when others then
  if sqlerrm='Non-participant unexpectedly started a call' then raise; end if;
 end;
end $$;

-- Only the invitee can accept. Once accepted, either participant can end.
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000002',false);
select public.respond_to_in_app_call((select id from created_call),'accept');
do $$ begin
 if (select status from public.call_sessions where id=:'call_id') <> 'accepted' then
  raise exception 'Invitee acceptance did not transition call';
 end if;
end $$;
select public.end_in_app_call((select id from created_call));
do $$ begin
 if (select status from public.call_sessions where id=:'call_id') <> 'ended' then
  raise exception 'Participant could not end accepted call';
 end if;
end $$;

-- The other party cannot respond to a terminal call.
do $$ begin
 begin
  perform public.respond_to_in_app_call((select id from created_call),'accept');
  raise exception 'Terminal call unexpectedly accepted';
 exception when others then
  if sqlerrm='Terminal call unexpectedly accepted' then raise; end if;
 end;
end $$;

select 'PASS: active contract, participant-only start, derived recipient, invitee-only accept, terminal state and end authorization' as result;
