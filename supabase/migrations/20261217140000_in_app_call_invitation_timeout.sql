-- Prevent unanswered call invitations from blocking a contract indefinitely.
alter table public.call_sessions
  add column if not exists expires_at timestamptz not null default (now() + interval '45 seconds');

create index if not exists call_sessions_ringing_expiry
  on public.call_sessions(expires_at)
  where status = 'ringing';

create or replace function private.start_in_app_call(p_contract_id uuid, p_media_type text)
returns public.call_sessions
language plpgsql security definer set search_path = ''
as $body$
declare
  v_user uuid := auth.uid();
  v_contract public.contracts%rowtype;
  v_recipient uuid;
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

  -- Expire unanswered invitations before creating a new call for this contract.
  update public.call_sessions
     set status='missed', ended_at=now()
   where contract_id=p_contract_id
     and status='ringing'
     and expires_at <= now();

  insert into public.call_sessions(contract_id,caller_id,recipient_id,media_type,status)
  values(p_contract_id,v_user,v_recipient,p_media_type,'ringing')
  returning * into v_call;
  return v_call;
end;
$body$;

create or replace function private.respond_to_in_app_call(p_call_id uuid, p_response text)
returns public.call_sessions
language plpgsql security definer set search_path = ''
as $body$
declare v_user uuid := auth.uid(); v_call public.call_sessions%rowtype;
begin
  if v_user is null then raise exception 'Authentication required' using errcode='28000'; end if;
  if p_response not in ('accept','reject') then raise exception 'Invalid response' using errcode='22023'; end if;
  select * into v_call from public.call_sessions where id=p_call_id for update;
  if not found or v_call.recipient_id <> v_user or v_call.status <> 'ringing' then
    raise exception 'Call is not actionable by this user' using errcode='42501';
  end if;
  if v_call.expires_at <= now() then
    update public.call_sessions
       set status='missed', ended_at=now()
     where id=p_call_id returning * into v_call;
    return v_call;
  end if;
  update public.call_sessions set
    status=case when p_response='accept' then 'accepted' else 'rejected' end,
    accepted_at=case when p_response='accept' then now() else null end,
    ended_at=case when p_response='reject' then now() else null end
  where id=p_call_id returning * into v_call;
  return v_call;
end;
$body$;

create or replace function private.end_in_app_call(p_call_id uuid)
returns public.call_sessions
language plpgsql security definer set search_path = ''
as $body$
declare v_user uuid := auth.uid(); v_call public.call_sessions%rowtype;
begin
  if v_user is null then raise exception 'Authentication required' using errcode='28000'; end if;
  select * into v_call from public.call_sessions where id=p_call_id for update;
  if not found or v_user not in (v_call.caller_id,v_call.recipient_id)
     or v_call.status not in ('ringing','accepted') then
    raise exception 'Call cannot be ended by this user' using errcode='42501';
  end if;
  update public.call_sessions set
    status=case when status='ringing' and expires_at <= now() then 'missed'
                when status='ringing' and caller_id=v_user then 'cancelled'
                when status='ringing' then 'missed' else 'ended' end,
    ended_at=now()
  where id=p_call_id returning * into v_call;
  return v_call;
end;
$body$;
