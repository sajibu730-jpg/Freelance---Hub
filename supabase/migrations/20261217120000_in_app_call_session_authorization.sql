-- Draft server-authoritative call session authorization.
-- Apply only after review and explicit Owner approval; never run against Production from CI.
create table if not exists public.call_sessions (
  id uuid primary key default gen_random_uuid(),
  contract_id uuid not null references public.contracts(id) on delete cascade,
  caller_id uuid not null references auth.users(id) on delete restrict,
  recipient_id uuid not null references auth.users(id) on delete restrict,
  media_type text not null check (media_type in ('audio','video')),
  status text not null default 'ringing'
    check (status in ('ringing','accepted','rejected','missed','cancelled','ended')),
  created_at timestamptz not null default now(),
  accepted_at timestamptz,
  ended_at timestamptz,
  check (caller_id <> recipient_id),
  check ((status in ('ringing','accepted') and ended_at is null)
      or (status in ('rejected','missed','cancelled','ended') and ended_at is not null))
);
create unique index if not exists call_sessions_one_live_per_contract
  on public.call_sessions(contract_id)
  where status in ('ringing','accepted');
create index if not exists call_sessions_participant_history
  on public.call_sessions(caller_id, recipient_id, created_at desc);

alter table public.call_sessions enable row level security;
revoke all on public.call_sessions from public, anon, authenticated;
grant select on public.call_sessions to authenticated;
drop policy if exists call_sessions_participant_read on public.call_sessions;
create policy call_sessions_participant_read on public.call_sessions
for select to authenticated
using (auth.uid() = caller_id or auth.uid() = recipient_id);

create or replace function public.start_in_app_call(p_contract_id uuid, p_media_type text)
returns public.call_sessions
language plpgsql security definer set search_path = ''
as $$
declare
  v_user uuid := auth.uid();
  v_contract public.contracts%rowtype;
  v_recipient uuid;
  v_call public.call_sessions%rowtype;
begin
  if v_user is null then raise exception 'Authentication required' using errcode='28000'; end if;
  if p_media_type not in ('audio','video') then raise exception 'Unsupported media type' using errcode='22023'; end if;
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
  insert into public.call_sessions(contract_id,caller_id,recipient_id,media_type,status)
  values(p_contract_id,v_user,v_recipient,p_media_type,'ringing')
  returning * into v_call;
  return v_call;
end;
$$;

create or replace function public.respond_to_in_app_call(p_call_id uuid, p_response text)
returns public.call_sessions
language plpgsql security definer set search_path = ''
as $$
declare v_user uuid := auth.uid(); v_call public.call_sessions%rowtype;
begin
  if v_user is null then raise exception 'Authentication required' using errcode='28000'; end if;
  if p_response not in ('accept','reject') then raise exception 'Invalid response' using errcode='22023'; end if;
  select * into v_call from public.call_sessions where id=p_call_id for update;
  if not found or v_call.recipient_id <> v_user or v_call.status <> 'ringing' then
    raise exception 'Call is not actionable by this user' using errcode='42501';
  end if;
  update public.call_sessions set
    status=case when p_response='accept' then 'accepted' else 'rejected' end,
    accepted_at=case when p_response='accept' then now() else null end,
    ended_at=case when p_response='reject' then now() else null end
  where id=p_call_id returning * into v_call;
  return v_call;
end;
$$;

create or replace function public.end_in_app_call(p_call_id uuid)
returns public.call_sessions
language plpgsql security definer set search_path = ''
as $$
declare v_user uuid := auth.uid(); v_call public.call_sessions%rowtype;
begin
  if v_user is null then raise exception 'Authentication required' using errcode='28000'; end if;
  select * into v_call from public.call_sessions where id=p_call_id for update;
  if not found or v_user not in (v_call.caller_id,v_call.recipient_id)
     or v_call.status not in ('ringing','accepted') then
    raise exception 'Call cannot be ended by this user' using errcode='42501';
  end if;
  update public.call_sessions set
    status=case when status='ringing' and caller_id=v_user then 'cancelled'
                when status='ringing' then 'missed' else 'ended' end,
    ended_at=now()
  where id=p_call_id returning * into v_call;
  return v_call;
end;
$$;

revoke all on function public.start_in_app_call(uuid,text) from public,anon;
revoke all on function public.respond_to_in_app_call(uuid,text) from public,anon;
revoke all on function public.end_in_app_call(uuid) from public,anon;
grant execute on function public.start_in_app_call(uuid,text) to authenticated;
grant execute on function public.respond_to_in_app_call(uuid,text) to authenticated;
grant execute on function public.end_in_app_call(uuid) to authenticated;


-- Short-lived WebRTC signaling envelopes. Media never passes through this table.
create table if not exists public.call_signals (
  id uuid primary key default gen_random_uuid(),
  call_id uuid not null references public.call_sessions(id) on delete cascade,
  sender_id uuid not null references auth.users(id) on delete cascade,
  recipient_id uuid not null references auth.users(id) on delete cascade,
  signal_kind text not null check (signal_kind in ('offer','answer','ice')),
  payload jsonb not null,
  created_at timestamptz not null default now(),
  expires_at timestamptz not null default (now() + interval '5 minutes'),
  check (sender_id <> recipient_id),
  check (expires_at > created_at)
);
create index if not exists call_signals_recipient_queue
  on public.call_signals(recipient_id, created_at, id);
alter table public.call_signals enable row level security;
revoke all on public.call_signals from public, anon, authenticated;

create or replace function public.send_in_app_call_signal(
  p_call_id uuid, p_signal_kind text, p_payload jsonb
) returns uuid
language plpgsql security definer set search_path = ''
as $$
declare
  v_user uuid := auth.uid();
  v_call public.call_sessions%rowtype;
  v_recipient uuid;
  v_signal_id uuid;
begin
  if v_user is null then raise exception 'Authentication required' using errcode='28000'; end if;
  if p_signal_kind not in ('offer','answer','ice') then raise exception 'Invalid signal kind' using errcode='22023'; end if;
  if p_payload is null or pg_catalog.octet_length(p_payload::text) > 16384 then
    raise exception 'Signal payload must be at most 16 KB' using errcode='22023';
  end if;
  select * into v_call from public.call_sessions where id=p_call_id for update;
  if not found or v_call.status <> 'accepted'
     or v_user not in (v_call.caller_id,v_call.recipient_id) then
    raise exception 'Active call participant required' using errcode='42501';
  end if;
  v_recipient := case when v_user=v_call.caller_id then v_call.recipient_id else v_call.caller_id end;
  delete from public.call_signals where expires_at <= now();
  insert into public.call_signals(call_id,sender_id,recipient_id,signal_kind,payload)
  values(p_call_id,v_user,v_recipient,p_signal_kind,p_payload)
  returning id into v_signal_id;
  return v_signal_id;
end;
$$;

create or replace function public.receive_in_app_call_signals(p_call_id uuid)
returns setof public.call_signals
language plpgsql security definer set search_path = ''
as $$
declare v_user uuid := auth.uid(); v_call public.call_sessions%rowtype;
begin
  if v_user is null then raise exception 'Authentication required' using errcode='28000'; end if;
  select * into v_call from public.call_sessions where id=p_call_id;
  if not found or v_call.status <> 'accepted'
     or v_user not in (v_call.caller_id,v_call.recipient_id) then
    raise exception 'Active call participant required' using errcode='42501';
  end if;
  return query
    delete from public.call_signals s
     where s.call_id=p_call_id and s.recipient_id=v_user and s.expires_at > now()
     returning s.*;
end;
$$;

revoke all on function public.send_in_app_call_signal(uuid,text,jsonb) from public,anon;
revoke all on function public.receive_in_app_call_signals(uuid) from public,anon;
grant execute on function public.send_in_app_call_signal(uuid,text,jsonb) to authenticated;
grant execute on function public.receive_in_app_call_signals(uuid) to authenticated;
