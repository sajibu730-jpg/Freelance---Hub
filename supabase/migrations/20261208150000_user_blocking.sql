-- User blocking for public profiles and direct messaging.
create table if not exists public.user_blocks (
  blocker_id uuid not null references auth.users(id) on delete cascade,
  blocked_id uuid not null references auth.users(id) on delete cascade,
  created_at timestamptz not null default now(),
  constraint user_blocks_pk primary key (blocker_id, blocked_id),
  constraint user_blocks_no_self check (blocker_id <> blocked_id)
);

alter table public.user_blocks enable row level security;
revoke all on table public.user_blocks from anon, authenticated;

create or replace function public.get_user_block_status(p_other_user_id uuid)
returns table (i_blocked_them boolean, they_blocked_me boolean)
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
declare v_me uuid := auth.uid();
begin
  if v_me is null then raise exception 'Authentication required'; end if;
  if p_other_user_id is null or p_other_user_id = v_me then
    raise exception 'Invalid user';
  end if;
  return query
    select exists(select 1 from public.user_blocks b where b.blocker_id=v_me and b.blocked_id=p_other_user_id),
           exists(select 1 from public.user_blocks b where b.blocker_id=p_other_user_id and b.blocked_id=v_me);
end;
$$;

create or replace function public.block_user(p_other_user_id uuid)
returns void
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
declare v_me uuid := auth.uid();
begin
  if v_me is null then raise exception 'Authentication required'; end if;
  if p_other_user_id is null or p_other_user_id = v_me then raise exception 'Invalid user'; end if;
  if not exists(select 1 from public.profiles p where p.id=p_other_user_id) then
    raise exception 'User not found';
  end if;
  insert into public.user_blocks(blocker_id, blocked_id)
  values(v_me, p_other_user_id)
  on conflict (blocker_id, blocked_id) do nothing;
end;
$$;

create or replace function public.unblock_user(p_other_user_id uuid)
returns void
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
declare v_me uuid := auth.uid();
begin
  if v_me is null then raise exception 'Authentication required'; end if;
  if p_other_user_id is null or p_other_user_id = v_me then raise exception 'Invalid user'; end if;
  delete from public.user_blocks
   where blocker_id=v_me and blocked_id=p_other_user_id;
end;
$$;

create or replace function public.is_user_blocked(p_first_user_id uuid, p_second_user_id uuid)
returns boolean
language sql
stable
security definer
set search_path = pg_catalog, public
as $$
  select exists (
    select 1 from public.user_blocks b
    where (b.blocker_id=p_first_user_id and b.blocked_id=p_second_user_id)
       or (b.blocker_id=p_second_user_id and b.blocked_id=p_first_user_id)
  );
$$;

revoke all on function public.get_user_block_status(uuid) from public, anon;
revoke all on function public.block_user(uuid) from public, anon;
revoke all on function public.unblock_user(uuid) from public, anon;
revoke all on function public.is_user_blocked(uuid,uuid) from public, anon, authenticated;
grant execute on function public.get_user_block_status(uuid) to authenticated;
grant execute on function public.block_user(uuid) to authenticated;
grant execute on function public.unblock_user(uuid) to authenticated;

-- A blocked relationship also prevents creating a new client-first conversation.
create or replace function public.start_client_conversation(p_job_id uuid)
returns uuid
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
declare
  v_client_id uuid := auth.uid();
  v_contract_id uuid;
  v_freelancer_id uuid;
  v_conversation_id uuid;
begin
  if v_client_id is null then raise exception 'Authentication required'; end if;

  select c.id, c.freelancer_id into v_contract_id, v_freelancer_id
  from public.contracts c
  where c.job_id=p_job_id and c.client_id=v_client_id and lower(c.status)='active'
  order by c.created_at desc limit 1 for update;

  if v_contract_id is null or v_freelancer_id is null then
    raise exception 'Only the Client on an active contract can start this conversation';
  end if;
  if public.is_user_blocked(v_client_id, v_freelancer_id) then
    raise exception 'Messaging is unavailable because one user has blocked the other';
  end if;

  select c.id into v_conversation_id
  from public.conversations c
  where c.contract_id=v_contract_id
     or (c.contract_id is null and c.job_id=p_job_id and c.client_id=v_client_id and c.freelancer_id=v_freelancer_id)
  order by c.created_at desc limit 1;

  if v_conversation_id is null then
    insert into public.conversations(contract_id,job_id,client_id,freelancer_id)
    values(v_contract_id,p_job_id,v_client_id,v_freelancer_id)
    returning id into v_conversation_id;
  else
    update public.conversations set contract_id=v_contract_id
    where id=v_conversation_id and contract_id is null;
  end if;
  return v_conversation_id;
end;
$$;

revoke all on function public.start_client_conversation(uuid) from public, anon;
grant execute on function public.start_client_conversation(uuid) to authenticated;

-- Enforce blocks for every message insert, regardless of app version or API path.
create or replace function public.enforce_client_first_message()
returns trigger
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
declare
  v_client_id uuid;
  v_freelancer_id uuid;
  v_client_started boolean;
begin
  if auth.uid() is distinct from new.sender_id then
    raise exception 'Message sender must match the authenticated user';
  end if;
  select c.client_id,c.freelancer_id into v_client_id,v_freelancer_id
  from public.conversations c where c.id=new.conversation_id;
  if v_client_id is null or new.sender_id not in (v_client_id,v_freelancer_id) then
    raise exception 'Message sender must be a conversation participant';
  end if;
  if public.is_user_blocked(v_client_id,v_freelancer_id) then
    raise exception 'Messaging is unavailable because one user has blocked the other';
  end if;
  if new.sender_id=v_freelancer_id then
    select exists(select 1 from public.messages m
      where m.conversation_id=new.conversation_id and m.sender_id=v_client_id)
      into v_client_started;
    if not v_client_started then raise exception 'The Client must send the first message'; end if;
  end if;
  return new;
end;
$$;
drop trigger if exists trg_enforce_client_first_message on public.messages;
create trigger trg_enforce_client_first_message
before insert on public.messages
for each row execute function public.enforce_client_first_message();
revoke all on function public.enforce_client_first_message() from public, anon, authenticated;
