-- Disposable PostgreSQL tests for server-authoritative call session authorization.
\set ON_ERROR_STOP on

do $body$ begin
 if not exists(select 1 from pg_roles where rolname='authenticated') then create role authenticated nologin; end if;
 if not exists(select 1 from pg_roles where rolname='anon') then create role anon nologin; end if;
end $body$;

create schema auth;
create table auth.users(id uuid primary key);
create or replace function auth.uid() returns uuid language sql stable
as $body$ select nullif(current_setting('request.jwt.claim.sub',true),'')::uuid $body$;
grant usage on schema auth to authenticated;
grant execute on function auth.uid() to authenticated;

create table public.profiles(id uuid primary key, display_name text not null);
create table public.notifications(
 id uuid primary key default gen_random_uuid(),
 user_id uuid not null,
 notification_type text not null,
 title text not null,
 body text not null,
 target_type text,
 target_id uuid,
 actor_id uuid,
 is_read boolean not null default false,
 created_at timestamptz not null default now()
);
create table public.contracts(
 id uuid primary key, client_id uuid not null references auth.users(id),
 freelancer_id uuid not null references auth.users(id), status text not null
);
insert into auth.users values
 ('10000000-0000-0000-0000-000000000001'),
 ('10000000-0000-0000-0000-000000000002'),
 ('10000000-0000-0000-0000-000000000003');
insert into public.profiles values
 ('10000000-0000-0000-0000-000000000001','Client One'),
 ('10000000-0000-0000-0000-000000000002','Freelancer Two'),
 ('10000000-0000-0000-0000-000000000003','Outsider Three');
insert into public.contracts values
 ('20000000-0000-0000-0000-000000000001','10000000-0000-0000-0000-000000000001','10000000-0000-0000-0000-000000000002','active'),
 ('20000000-0000-0000-0000-000000000002','10000000-0000-0000-0000-000000000001','10000000-0000-0000-0000-000000000002','closed'),
 ('20000000-0000-0000-0000-000000000003','10000000-0000-0000-0000-000000000001','10000000-0000-0000-0000-000000000003','active');

\i supabase/migrations/20261217120000_in_app_call_session_authorization.sql
\i supabase/migrations/20261217130000_in_app_call_private_rpc_helpers.sql
\i supabase/migrations/20261217140000_in_app_call_invitation_timeout.sql
\i supabase/migrations/20261217150000_in_app_call_notifications.sql
\i supabase/migrations/20261217160000_in_app_call_incoming_list.sql
\i supabase/migrations/20261217170000_in_app_call_heartbeat.sql
\i supabase/migrations/20261217180000_in_app_call_notification_read.sql
\i supabase/migrations/20261217190000_one_active_call_per_user.sql

-- Exposed public RPCs must be invoker wrappers; definer implementations stay private.
do $call_security$ declare v_name text; begin
 foreach v_name in array array[
   'start_in_app_call','respond_to_in_app_call','end_in_app_call',
   'send_in_app_call_signal','receive_in_app_call_signals','list_my_incoming_calls','touch_in_app_call','mark_call_notification_read'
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
 if has_function_privilege('anon','public.list_my_incoming_calls()','EXECUTE') then
   raise exception 'Anonymous role must not list incoming calls';
 end if;
 if not has_function_privilege('authenticated','public.list_my_incoming_calls()','EXECUTE') then
   raise exception 'Authenticated role must list incoming calls';
 end if;
 if has_function_privilege('anon','public.touch_in_app_call(uuid)','EXECUTE') then
   raise exception 'Anonymous role must not touch call sessions';
 end if;
 if not has_function_privilege('authenticated','public.touch_in_app_call(uuid)','EXECUTE') then
   raise exception 'Authenticated role must touch own call sessions';
 end if;
 if has_function_privilege('anon','public.mark_call_notification_read(uuid)','EXECUTE') then
   raise exception 'Anonymous role must not mark call notifications read';
 end if;
 if not has_function_privilege('authenticated','public.mark_call_notification_read(uuid)','EXECUTE') then
   raise exception 'Authenticated role must mark own call notification read';
 end if;
end $call_security$;

set role authenticated;
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000001',false);
select public.start_in_app_call('20000000-0000-0000-0000-000000000001','video');

reset role;
do $call_notification$ begin
 if not exists(
   select 1 from public.notifications n
   where n.user_id='10000000-0000-0000-0000-000000000002'
     and n.notification_type='incoming_call'
     and n.target_type='call'
     and n.actor_id='10000000-0000-0000-0000-000000000001'
     and n.body='Client One is calling you.'
     and n.is_read=false
     and n.target_id=(select id from public.call_sessions
       where contract_id='20000000-0000-0000-0000-000000000001'
       order by created_at desc limit 1)
 ) then
   raise exception 'Incoming call notification was not created for the invitee';
 end if;
end $call_notification$;
set role authenticated;
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000002',false);
do $incoming_list$ begin
 if not exists(select 1 from public.list_my_incoming_calls()
   where recipient_id='10000000-0000-0000-0000-000000000002'
     and media_type='video' and status='ringing') then
   raise exception 'Invitee did not receive its active incoming call list';
 end if;
end $incoming_list$;
select public.mark_call_notification_read(
 (select id from public.call_sessions
  where contract_id='20000000-0000-0000-0000-000000000001'
  order by created_at desc limit 1)
);
reset role;
do $call_notification_read$ begin
 if not exists(select 1 from public.notifications
   where target_type='call'
     and target_id=(select id from public.call_sessions
       where contract_id='20000000-0000-0000-0000-000000000001'
       order by created_at desc limit 1)
     and user_id='10000000-0000-0000-0000-000000000002'
     and is_read=true) then
   raise exception 'Incoming call notification was not marked read';
 end if;
end $call_notification_read$;
set role authenticated;
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000001',false);

do $caller_checks$ declare v_id uuid; begin
 select id into v_id from public.call_sessions
  where contract_id='20000000-0000-0000-0000-000000000001';
 if not exists(select 1 from public.call_sessions where id=v_id
   and caller_id='10000000-0000-0000-0000-000000000001'
   and recipient_id='10000000-0000-0000-0000-000000000002' and status='ringing') then
   raise exception 'Recipient was not derived from the active contract';
 end if;
 begin
  perform public.start_in_app_call('20000000-0000-0000-0000-000000000002','audio');
  raise exception 'Closed contract unexpectedly allowed a call';
 exception when others then
  if sqlerrm='Closed contract unexpectedly allowed a call' then raise; end if;
 end;
 begin
  perform public.start_in_app_call('20000000-0000-0000-0000-000000000001','audio');
  raise exception 'Duplicate active call unexpectedly allowed';
 exception when others then
  if sqlerrm='Duplicate active call unexpectedly allowed' then raise; end if;
 end;
 begin
  perform public.respond_to_in_app_call(v_id,'accept');
  raise exception 'Caller unexpectedly accepted own outgoing call';
 exception when others then
  if sqlerrm='Caller unexpectedly accepted own outgoing call' then raise; end if;
 end;
 begin
  insert into public.call_sessions(contract_id,caller_id,recipient_id,media_type)
  values('20000000-0000-0000-0000-000000000001',
         '10000000-0000-0000-0000-000000000001',
         '10000000-0000-0000-0000-000000000002','audio');
  raise exception 'Direct call session write unexpectedly allowed';
 exception when insufficient_privilege then
  null;
 end;
end $caller_checks$;

select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000003',false);
do $nonparticipant_checks$ begin
 if exists(select 1 from public.call_sessions) then
   raise exception 'Non-participant can read another users call session';
 end if;
 begin
  perform public.start_in_app_call('20000000-0000-0000-0000-000000000001','audio');
  raise exception 'Non-participant unexpectedly started a call';
 exception when others then
  if sqlerrm='Non-participant unexpectedly started a call' then raise; end if;
 end;
end $nonparticipant_checks$;

select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000002',false);
select public.respond_to_in_app_call(
 (select id from public.call_sessions where contract_id='20000000-0000-0000-0000-000000000001'),
 'accept'
);

do $signaling_checks$ declare v_id uuid; begin
 select id into v_id from public.call_sessions
  where contract_id='20000000-0000-0000-0000-000000000001';
 if (select status from public.call_sessions where id=v_id) <> 'accepted' then
   raise exception 'Invitee acceptance failed';
 end if;

 -- Oversized payloads and non-participant signaling must be rejected.
 begin
  perform public.send_in_app_call_signal(v_id,'offer',jsonb_build_object('sdp',repeat('x',17000)));
  raise exception 'Oversized signaling payload unexpectedly accepted';
 exception when others then
  if sqlerrm='Oversized signaling payload unexpectedly accepted' then raise; end if;
 end;

 perform public.send_in_app_call_signal(v_id,'offer','{"sdp":"test-offer"}'::jsonb);
 perform set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000001',false);
 if not exists(select 1 from public.receive_in_app_call_signals(v_id)
   where signal_kind='offer' and sender_id='10000000-0000-0000-0000-000000000002') then
   raise exception 'Signal was not delivered to the intended participant';
 end if;
 perform set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000003',false);
 begin
  perform public.receive_in_app_call_signals(v_id);
  raise exception 'Non-participant unexpectedly received call signaling';
 exception when others then
  if sqlerrm='Non-participant unexpectedly received call signaling' then raise; end if;
 end;
 perform set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000002',false);
 perform public.end_in_app_call(v_id);
 if (select status from public.call_sessions where id=v_id) <> 'ended' then
   raise exception 'Participant could not end accepted call';
 end if;
 begin
  perform public.respond_to_in_app_call(v_id,'accept');
  raise exception 'Terminal call unexpectedly accepted';
 exception when others then
  if sqlerrm='Terminal call unexpectedly accepted' then raise; end if;
 end;
end $signaling_checks$;

-- A late answer becomes missed, and a later call cleans expired ringing rows.
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000001',false);
select public.start_in_app_call('20000000-0000-0000-0000-000000000001','audio');
reset role;
update public.call_sessions
   set expires_at=now()-interval '1 second'
 where id=(select id from public.call_sessions
           where contract_id='20000000-0000-0000-0000-000000000001'
             and status='ringing' order by created_at desc limit 1);
set role authenticated;
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000002',false);
do $expired_answer$ begin
 if exists(select 1 from public.list_my_incoming_calls()) then
   raise exception 'Expired call invitation was still listed as incoming';
 end if;
 if (select status from public.call_sessions
     where contract_id='20000000-0000-0000-0000-000000000001'
     order by created_at desc limit 1) <> 'missed' then
   raise exception 'Server did not mark expired call as missed';
 end if;
end $expired_answer$;

select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000001',false);
select public.start_in_app_call('20000000-0000-0000-0000-000000000001','video');
reset role;
update public.call_sessions
   set expires_at=now()-interval '1 second'
 where id=(select id from public.call_sessions
           where contract_id='20000000-0000-0000-0000-000000000001'
             and status='ringing' order by created_at desc limit 1);
set role authenticated;
select public.start_in_app_call('20000000-0000-0000-0000-000000000001','audio');
do $expired_cleanup$ begin
 if (select count(*) from public.call_sessions
     where contract_id='20000000-0000-0000-0000-000000000001' and status='missed') < 2 then
   raise exception 'New call did not clean up expired ringing invitations';
 end if;
 if (select count(*) from public.call_sessions
     where contract_id='20000000-0000-0000-0000-000000000001' and status='ringing') <> 1 then
   raise exception 'Expected exactly one fresh ringing call after expiry cleanup';
 end if;
end $expired_cleanup$;

-- Accepted sessions require participant heartbeats; stale sessions are reclaimed on the next call.
select public.end_in_app_call(
 (select id from public.call_sessions
  where contract_id='20000000-0000-0000-0000-000000000001'
    and status='ringing' order by created_at desc limit 1)
);
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000001',false);
select public.start_in_app_call('20000000-0000-0000-0000-000000000001','audio');
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000002',false);
select public.respond_to_in_app_call(
 (select id from public.call_sessions
  where contract_id='20000000-0000-0000-0000-000000000001'
    and status='ringing' order by created_at desc limit 1),
 'accept'
);
select public.touch_in_app_call(
 (select id from public.call_sessions
  where contract_id='20000000-0000-0000-0000-000000000001'
    and status='accepted' order by created_at desc limit 1)
);
do $heartbeat_test$ begin
 if (select last_activity_at < now()-interval '1 minute'
     from public.call_sessions where status='accepted'
     order by created_at desc limit 1) then
   raise exception 'Participant heartbeat did not refresh call activity';
 end if;
end $heartbeat_test$;

select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000003',false);
do $nonparticipant_heartbeat$ declare v_id uuid; begin
 select id into v_id from public.call_sessions
  where contract_id='20000000-0000-0000-0000-000000000001'
    and status='accepted' order by created_at desc limit 1;
 begin
  perform public.touch_in_app_call(v_id);
  raise exception 'Non-participant unexpectedly refreshed a call';
 exception when others then
  if sqlerrm='Non-participant unexpectedly refreshed a call' then raise; end if;
 end;
end $nonparticipant_heartbeat$;

reset role;
update public.call_sessions
   set last_activity_at=now()-interval '2 minutes'
 where contract_id='20000000-0000-0000-0000-000000000001' and status='accepted';
set role authenticated;
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000001',false);
select public.start_in_app_call('20000000-0000-0000-0000-000000000001','video');
do $stale_call_cleanup$ begin
 if not exists(select 1 from public.call_sessions
     where contract_id='20000000-0000-0000-0000-000000000001'
       and status='ended' and last_activity_at <= now()-interval '1 minute') then
   raise exception 'Stale accepted call was not closed before the next call';
 end if;
 if (select count(*) from public.call_sessions
     where contract_id='20000000-0000-0000-0000-000000000001' and status='ringing') <> 1 then
   raise exception 'New call was not created after stale call cleanup';
 end if;
end $stale_call_cleanup$;

do $global_call_lock$ begin
 begin
  perform public.start_in_app_call('20000000-0000-0000-0000-000000000003','audio');
  raise exception 'TEST_SECOND_CALL_ALLOWED';
 exception when others then
  if sqlerrm='TEST_SECOND_CALL_ALLOWED' then raise; end if;
 end;
end $global_call_lock$;

select public.end_in_app_call(
 (select id from public.call_sessions
  where contract_id='20000000-0000-0000-0000-000000000001'
    and status='ringing' order by created_at desc limit 1)
);
select public.start_in_app_call('20000000-0000-0000-0000-000000000003','audio');
do $global_call_lock_release$ begin
 if (select count(*) from public.call_sessions
     where contract_id='20000000-0000-0000-0000-000000000003'
       and status='ringing') <> 1 then
   raise exception 'A new call could not start after the previous call ended';
 end if;
end $global_call_lock_release$;

select 'PASS: private RPC security, authenticated access, RLS, contract authorization, one-call-per-user, signaling, notifications, expiry and heartbeat cleanup' as result;
