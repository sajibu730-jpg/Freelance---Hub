-- Client-first messaging: only a Client can open a conversation for an active contract,
-- and a Freelancer cannot send the first message.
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
  if v_client_id is null then
    raise exception 'Authentication required';
  end if;

  select c.id, c.freelancer_id
    into v_contract_id, v_freelancer_id
  from public.contracts c
  where c.job_id = p_job_id
    and c.client_id = v_client_id
    and lower(c.status) = 'active'
  order by c.created_at desc
  limit 1
  for update;

  if v_contract_id is null or v_freelancer_id is null then
    raise exception 'Only the Client on an active contract can start this conversation';
  end if;

  select c.id
    into v_conversation_id
  from public.conversations c
  where c.contract_id = v_contract_id
     or (
       c.contract_id is null
       and c.job_id = p_job_id
       and c.client_id = v_client_id
       and c.freelancer_id = v_freelancer_id
     )
  order by c.created_at desc
  limit 1;

  if v_conversation_id is null then
    insert into public.conversations(contract_id, job_id, client_id, freelancer_id)
    values (v_contract_id, p_job_id, v_client_id, v_freelancer_id)
    returning id into v_conversation_id;
  else
    update public.conversations
       set contract_id = v_contract_id
     where id = v_conversation_id
       and contract_id is null;
  end if;

  return v_conversation_id;
end;
$$;

revoke all on function public.start_client_conversation(uuid) from public, anon;
grant execute on function public.start_client_conversation(uuid) to authenticated;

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

  select c.client_id, c.freelancer_id
    into v_client_id, v_freelancer_id
  from public.conversations c
  where c.id = new.conversation_id;

  if v_client_id is null or new.sender_id not in (v_client_id, v_freelancer_id) then
    raise exception 'Message sender must be a conversation participant';
  end if;

  if new.sender_id = v_freelancer_id then
    select exists (
      select 1
      from public.messages m
      where m.conversation_id = new.conversation_id
        and m.sender_id = v_client_id
    ) into v_client_started;

    if not v_client_started then
      raise exception 'The Client must send the first message';
    end if;
  end if;

  return new;
end;
$$;

drop trigger if exists trg_enforce_client_first_message on public.messages;
create trigger trg_enforce_client_first_message
before insert on public.messages
for each row execute function public.enforce_client_first_message();

revoke all on function public.enforce_client_first_message() from public, anon, authenticated;
