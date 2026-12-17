-- Disposable PostgreSQL tests for server-authoritative call session authorization.
\set ON_ERROR_STOP on
do $body$ begin
 if not exists(select 1 from pg_roles where rolname='authenticated') then create role authenticated nologin; end if;
 if not exists(select 1 from pg_roles where rolname='anon') then create role anon nologin; end if;
end $body$;
create schema auth;
create table auth.users(id uuid primary key);
create or replace function auth.uid() returns uuid language sql stable
as $ select nullif(current_setting('request.jwt.claim.sub',true),'')::uuid $;
grant usage on schema auth to authenticated;
grant execute on function auth.uid() to authenticated;
create table public.contracts(
 id uuid primary key, client_id uuid not null references auth.users(id),
 freelancer_id uuid not null references auth.users(id), status text not null
);
insert into auth.users values
 ('10000000-0000-0000-0000-000000000001'),
 ('10000000-0000-0000-0000-000000000002'),
 ('10000000-0000-0000-0000-000000000003');
insert into public.contracts values
 ('20000000-0000-0000-0000-000000000001','10000000-0000-0000-0000-000000000001','10000000-0000-0000-0000-000000000002','active'),
 ('20000000-0000-0000-0000-000000000002','10000000-0000-0000-0000-000000000001','10000000-0000-0000-0000-000000000002','closed');
\i supabase/migrations/20261217120000_in_app_call_session_authorization.sql
\i supabase/migrations/20261217130000_in_app_call_private_rpc_helpers.sql

-- Public RPCs must be invoker wrappers; privileged implementations stay private.
do $call_security$ declare v_name text; begin
 foreach v_name in array array[
   'start_in_app_call','respond_to_in_app_call','end_in_app_call',
   'send_in_app_call_signal','receive_in_app_call_signals'
 ] loop
   if (select prosecdef from pg_proc p join pg_namespace n on n.oid=p.pronamespace
       where n.nspname='public' and p.proname=v_name) then
     raise exception 'Public RPC % must not be SECURITY DEFINER', v_name;
   end if;
   if not (select prosecdef from pg_proc p join pg_namespace n on n.oid=p.pronamespace
       where n.nspname='private' and p.proname=v_name) then
     raise exception 'Private handler % must be SECURITY DEFINER', v_name;
   end if;
 end loop;
 if has_function_privilege('anon','public.start_in_app_call(uuid,text)','EXECUTE') then
   raise exception 'Anonymous role must not execute public call RPCs';
 end if;
 if not has_function_privilege('authenticated','public.start_in_app_call(uuid,text)','EXECUTE') then
   raise exception 'Authenticated role must execute public call RPCs';
 end if;
end $call_security$;

set role authenticated;
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000001',false);
select public.start_in_app_call('20000000-0000-0000-0000-000000000001','video');
do $body$ declare v_id uuid; begin
 select id into v_id from public.call_sessions where contract_id='20000000-0000-0000-0000-000000000001';
 if not exists(select 1 from public.call_sessions where id=v_id
   and caller_id='10000000-0000-0000-0000-000000000001'
   and recipient_id='10000000-0000-0000-0000-000000000002' and status='ringing') then
   raise exception 'Call recipient was not derived from active contract';
 end if;
 begin
  perform public.start_in_app_call('20000000-0000-0000-0000-000000000002','audio');
  raise exception 'Closed contract unexpectedly allowed a call';
 exception when others then
  if sqlerrm='Closed contract unexpectedly allowed a call' then raise; end if;
 end;
end $body$;

select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000003',false);
do $visibility_check$ begin
 if exists(select 1 from public.call_sessions) then
   raise exception 'Non-participant can read another users call session';
 end if;
end $visibility_check$;
do $ begin
 begin
  perform public.start_in_app_call('20000000-0000-0000-0000-000000000001','audio');
  raise exception 'Non-participant unexpectedly started a call';
 exception when others then
  if sqlerrm='Non-participant unexpectedly started a call' then raise; end if;
 end;
end $body$;

select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000002',false);
select public.respond_to_in_app_call((select id from public.call_sessions where contract_id='20000000-0000-0000-0000-000000000001'),'accept');
do $body$ declare v_id uuid; begin
 select id into v_id from public.call_sessions where contract_id='20000000-0000-0000-0000-000000000001';
 if (select status from public.call_sessions where id=v_id) <> 'accepted' then raise exception 'Invitee acceptance failed'; end if;
 -- Recipient-only signal delivery: invitee sends, caller consumes the queued offer.
 perform public.send_in_app_call_signal(v_id,'offer','{"sdp":"test-offer"}'::jsonb);
 perform set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000001',false);
 if not exists(select 1 from public.receive_in_app_call_signals(v_id)
   where signal_kind='offer' and sender_id='10000000-0000-0000-0000-000000000002') then
   raise exception 'Signal was not delivered to the intended participant';
 end if;
 perform set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000002',false);
 perform public.end_in_app_call(v_id);
 if (select status from public.call_sessions where id=v_id) <> 'ended' then raise exception 'Participant could not end accepted call'; end if;
 begin
  perform public.respond_to_in_app_call(v_id,'accept');
  raise exception 'Terminal call unexpectedly accepted';
 exception when others then
  if sqlerrm='Terminal call unexpectedly accepted' then raise; end if;
 end;
end $body$;

select 'PASS: active contract, participant-only start, derived recipient, invitee-only accept, terminal state and end authorization' as result;
