-- A user can participate in only one ringing/accepted call at a time.
create index if not exists call_sessions_active_caller
  on public.call_sessions(caller_id)
  where status in ('ringing','accepted');
create index if not exists call_sessions_active_recipient
  on public.call_sessions(recipient_id)
  where status in ('ringing','accepted');

create or replace function private.start_in_app_call(p_contract_id uuid, p_media_type text)
returns public.call_sessions
language plpgsql security definer set search_path = ''
as $body$
declare
  v_user uuid := auth.uid();
  v_contract public.contracts%rowtype;
  v_recipient uuid;
  v_lock_first uuid;
  v_lock_second uuid;
  v_call public.call_sessions%rowtype;
begin
  if v_user is null then raise exception 'Authentication required' using errcode='28000'; end if;
  if p_media_type is null or p_media_type not in ('audio','video') then
    raise exception 'Unsupported media type' using errcode='22023';
  end if;
  select c.* into v_contract from public.contracts c
   where c.id=p_contract_id and c.status='active'
   for update;
  if not found then raise exception 'Active contract required' using errcode='P0002'; end if;
  if v_user = v_contract.client_id then
    v_recipient := v_contract.freelancer_id;
  elsif v_user = v_contract.freelancer_id then
    v_recipient := v_contract.client_id;
  else
    raise exception 'Only contract participants can call' using errcode='42501';
  end if;

  -- Lock both participants in stable UUID order to prevent cross-contract races.
  if v_user < v_recipient then
    v_lock_first := v_user;
    v_lock_second := v_recipient;
  else
    v_lock_first := v_recipient;
    v_lock_second := v_user;
  end if;
  perform pg_catalog.pg_advisory_xact_lock(
    pg_catalog.hashtextextended(v_lock_first::text, 0)
  );
  perform pg_catalog.pg_advisory_xact_lock(
    pg_catalog.hashtextextended(v_lock_second::text, 0)
  );

  -- Reclaim expired/stale calls for either participant before checking availability.
  update public.call_sessions
     set status='missed', ended_at=now()
   where status='ringing'
     and expires_at <= now()
     and (caller_id in (v_user,v_recipient) or recipient_id in (v_user,v_recipient));

  update public.call_sessions
     set status='ended', ended_at=now()
   where status='accepted'
     and last_activity_at <= now()-interval '90 seconds'
     and (caller_id in (v_user,v_recipient) or recipient_id in (v_user,v_recipient));

  if exists(
    select 1 from public.call_sessions s
     where s.status in ('ringing','accepted')
       and (s.caller_id in (v_user,v_recipient) or s.recipient_id in (v_user,v_recipient))
  ) then
    raise exception 'One of the participants is already in another call' using errcode='55P03';
  end if;

  insert into public.call_sessions(contract_id,caller_id,recipient_id,media_type,status)
  values(p_contract_id,v_user,v_recipient,p_media_type,'ringing')
  returning * into v_call;
  return v_call;
end;
$body$;
