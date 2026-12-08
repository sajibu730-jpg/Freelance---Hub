-- Message actions: soft deletion, durable reactions, and threaded replies.
alter table public.messages
  add column if not exists deleted_at timestamptz,
  add column if not exists reply_to_message_id uuid;

do $$
begin
  if not exists (
    select 1 from pg_constraint
    where conrelid = 'public.messages'::regclass
      and conname = 'messages_reply_to_message_id_fkey'
  ) then
    alter table public.messages
      add constraint messages_reply_to_message_id_fkey
      foreign key (reply_to_message_id) references public.messages(id) on delete set null;
  end if;
end
$$;

create index if not exists messages_reply_to_message_id_idx
  on public.messages(reply_to_message_id);

create table if not exists public.message_reactions (
  id uuid primary key default gen_random_uuid(),
  message_id uuid not null references public.messages(id) on delete cascade,
  user_id uuid not null references auth.users(id) on delete cascade,
  emoji text not null check (emoji in ('👍', '❤️', '😂', '😮', '😢', '🙏')),
  created_at timestamptz not null default now(),
  unique (message_id, user_id)
);

alter table public.message_reactions enable row level security;

drop policy if exists message_reactions_participant_read on public.message_reactions;
create policy message_reactions_participant_read
on public.message_reactions for select to authenticated
using (
  exists (
    select 1
    from public.messages m
    join public.conversations c on c.id = m.conversation_id
    where m.id = message_reactions.message_id
      and auth.uid() in (c.client_id, c.freelancer_id)
  )
);

drop policy if exists message_reactions_own_insert on public.message_reactions;
create policy message_reactions_own_insert
on public.message_reactions for insert to authenticated
with check (
  user_id = auth.uid()
  and exists (
    select 1
    from public.messages m
    join public.conversations c on c.id = m.conversation_id
    where m.id = message_reactions.message_id
      and m.deleted_at is null
      and auth.uid() in (c.client_id, c.freelancer_id)
  )
);

drop policy if exists message_reactions_own_update on public.message_reactions;
create policy message_reactions_own_update
on public.message_reactions for update to authenticated
using (user_id = auth.uid())
with check (
  user_id = auth.uid()
  and exists (
    select 1
    from public.messages m
    join public.conversations c on c.id = m.conversation_id
    where m.id = message_reactions.message_id
      and m.deleted_at is null
      and auth.uid() in (c.client_id, c.freelancer_id)
  )
);

drop policy if exists message_reactions_own_delete on public.message_reactions;
create policy message_reactions_own_delete
on public.message_reactions for delete to authenticated
using (user_id = auth.uid());

drop policy if exists messages_sender_soft_delete on public.messages;
create policy messages_sender_soft_delete
on public.messages for update to authenticated
using (
  sender_id = auth.uid()
  and deleted_at is null
  and exists (
    select 1 from public.conversations c
    where c.id = messages.conversation_id
      and auth.uid() in (c.client_id, c.freelancer_id)
  )
)
with check (
  sender_id = auth.uid()
  and deleted_at is not null
  and exists (
    select 1 from public.conversations c
    where c.id = messages.conversation_id
      and auth.uid() in (c.client_id, c.freelancer_id)
  )
);

grant update (deleted_at) on public.messages to authenticated;

create or replace function public.protect_message_soft_delete()
returns trigger
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
begin
  if auth.uid() is distinct from old.sender_id
     or old.deleted_at is not null
     or new.deleted_at is null
     or new.body is distinct from old.body
     or new.conversation_id is distinct from old.conversation_id
     or new.sender_id is distinct from old.sender_id
     or new.created_at is distinct from old.created_at
     or new.reply_to_message_id is distinct from old.reply_to_message_id
     or new.read_at is distinct from old.read_at then
    raise exception 'Only the sender can soft-delete their own message';
  end if;
  return new;
end;
$$;

drop trigger if exists trg_protect_message_soft_delete on public.messages;
create trigger trg_protect_message_soft_delete
before update on public.messages
for each row execute function public.protect_message_soft_delete();

revoke all on function public.protect_message_soft_delete() from public, anon, authenticated;
grant select, insert, update, delete on public.message_reactions to authenticated;
