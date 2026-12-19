-- Secure per-account online presence for authenticated message participants.
-- Presence is persisted only as last activity; no device, IP, or location data is stored.

create schema if not exists freelance_hub_private;

create table if not exists freelance_hub_private.user_presence (
  user_id uuid primary key references auth.users(id) on delete cascade,
  is_online boolean not null default false,
  last_seen_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);

alter table freelance_hub_private.user_presence enable row level security;
create policy "No direct access to private presence"
on freelance_hub_private.user_presence for all to public
using (false) with check (false);
revoke all on freelance_hub_private.user_presence from public, anon, authenticated;
grant usage on schema freelance_hub_private to authenticated;

create or replace function freelance_hub_private.heartbeat_presence()
returns boolean
language plpgsql
security definer
set search_path = ''
as $function$
declare
  v_user_id uuid := auth.uid();
begin
  if v_user_id is null then
    raise exception 'Authentication required' using errcode = '28000';
  end if;

  insert into freelance_hub_private.user_presence(user_id, is_online, last_seen_at, updated_at)
  values (v_user_id, true, clock_timestamp(), clock_timestamp())
  on conflict (user_id) do update
    set is_online = true,
        last_seen_at = excluded.last_seen_at,
        updated_at = excluded.updated_at;

  return true;
end;
$function$;

create or replace function freelance_hub_private.mark_presence_offline()
returns boolean
language plpgsql
security definer
set search_path = ''
as $function$
declare
  v_user_id uuid := auth.uid();
begin
  if v_user_id is null then
    raise exception 'Authentication required' using errcode = '28000';
  end if;

  update freelance_hub_private.user_presence
     set is_online = false,
         last_seen_at = clock_timestamp(),
         updated_at = clock_timestamp()
   where user_id = v_user_id;

  return true;
end;
$function$;

create or replace function freelance_hub_private.get_conversation_presence(p_conversation_id uuid)
returns table(is_online boolean, last_seen_at timestamptz)
language plpgsql
stable
security definer
set search_path = ''
as $function$
declare
  v_user_id uuid := auth.uid();
  v_other_user_id uuid;
begin
  if v_user_id is null then
    raise exception 'Authentication required' using errcode = '28000';
  end if;

  select case
           when c.client_id = v_user_id then c.freelancer_id
           else c.client_id
         end
    into v_other_user_id
  from public.conversations c
  where c.id = p_conversation_id
    and v_user_id in (c.client_id, c.freelancer_id);

  if v_other_user_id is null then
    raise exception 'Conversation not found or access denied' using errcode = '42501';
  end if;

  return query
  select
    coalesce(p.is_online, false)
      and p.last_seen_at >= (statement_timestamp() - interval '90 seconds'),
    p.last_seen_at
  from (select v_other_user_id as user_id) target
  left join freelance_hub_private.user_presence p on p.user_id = target.user_id;
end;
$function$;

revoke all on function freelance_hub_private.heartbeat_presence() from public, anon;
revoke all on function freelance_hub_private.mark_presence_offline() from public, anon;
revoke all on function freelance_hub_private.get_conversation_presence(uuid) from public, anon;
grant execute on function freelance_hub_private.heartbeat_presence() to authenticated;
grant execute on function freelance_hub_private.mark_presence_offline() to authenticated;
grant execute on function freelance_hub_private.get_conversation_presence(uuid) to authenticated;

-- Public API wrappers are SECURITY INVOKER; privileged checks stay in the unexposed schema.
create or replace function public.heartbeat_presence()
returns boolean
language sql
security invoker
set search_path = ''
as $function$
  select freelance_hub_private.heartbeat_presence();
$function$;

create or replace function public.mark_presence_offline()
returns boolean
language sql
security invoker
set search_path = ''
as $function$
  select freelance_hub_private.mark_presence_offline();
$function$;

create or replace function public.get_conversation_presence(p_conversation_id uuid)
returns table(is_online boolean, last_seen_at timestamptz)
language sql
stable
security invoker
set search_path = ''
as $function$
  select * from freelance_hub_private.get_conversation_presence(p_conversation_id);
$function$;

revoke all on function public.heartbeat_presence() from public, anon;
revoke all on function public.mark_presence_offline() from public, anon;
revoke all on function public.get_conversation_presence(uuid) from public, anon;
grant execute on function public.heartbeat_presence() to authenticated;
grant execute on function public.mark_presence_offline() to authenticated;
grant execute on function public.get_conversation_presence(uuid) to authenticated;

comment on table freelance_hub_private.user_presence is
  'Private online state. Only authenticated participants in an existing conversation can read the other participant presence via public.get_conversation_presence.';
notify pgrst, 'reload schema';
