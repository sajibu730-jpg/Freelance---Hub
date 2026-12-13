alter table public.messages
  add column if not exists edited_at timestamptz;

create policy "Participants can edit own messages"
on public.messages
for update to authenticated
using (
  sender_id = (select auth.uid()) and deleted_at is null
  and exists (select 1 from public.conversations c where c.id = messages.conversation_id
    and ((select auth.uid()) = c.client_id or (select auth.uid()) = c.freelancer_id))
)
with check (
  sender_id = (select auth.uid()) and deleted_at is null
  and exists (select 1 from public.conversations c where c.id = messages.conversation_id
    and ((select auth.uid()) = c.client_id or (select auth.uid()) = c.freelancer_id))
);

create or replace function public.guard_message_update()
returns trigger language plpgsql set search_path = ''
as $$
begin
  if old.deleted_at is not null then raise exception 'Deleted messages cannot be changed'; end if;
  if new.id is distinct from old.id
     or new.conversation_id is distinct from old.conversation_id
     or new.sender_id is distinct from old.sender_id
     or new.created_at is distinct from old.created_at
     or new.read_at is distinct from old.read_at
     or new.reply_to_message_id is distinct from old.reply_to_message_id then
    raise exception 'Message metadata cannot be changed';
  end if;
  if new.deleted_at is distinct from old.deleted_at then
    if new.deleted_at is null or new.body is distinct from old.body then
      raise exception 'Invalid message deletion';
    end if;
    new.edited_at := old.edited_at;
    return new;
  end if;
  if new.body is distinct from old.body then
    if length(btrim(new.body)) = 0 or length(new.body) > 10000 then
      raise exception 'Message text must be between 1 and 10000 characters';
    end if;
    new.edited_at := now();
    return new;
  end if;
  raise exception 'No supported message change';
end;
$$;

drop trigger if exists trg_guard_message_update on public.messages;
create trigger trg_guard_message_update before update on public.messages
for each row execute function public.guard_message_update();

create table if not exists public.message_attachments (
  id uuid primary key default gen_random_uuid(),
  message_id uuid not null references public.messages(id) on delete cascade,
  conversation_id uuid not null references public.conversations(id) on delete cascade,
  uploaded_by uuid not null references auth.users(id) on delete cascade,
  storage_path text not null unique,
  file_name text not null check (char_length(file_name) between 1 and 255),
  mime_type text not null check (mime_type in (
    'image/jpeg','image/png','image/webp','image/gif','application/pdf','text/plain',
    'application/msword',
    'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
    'application/vnd.ms-excel',
    'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
    'application/vnd.ms-powerpoint',
    'application/vnd.openxmlformats-officedocument.presentationml.presentation',
    'application/zip'
  )),
  size_bytes bigint not null check (size_bytes between 1 and 20971520),
  created_at timestamptz not null default now()
);

create index if not exists message_attachments_message_idx on public.message_attachments(message_id, created_at);
alter table public.message_attachments enable row level security;
grant select, insert on public.message_attachments to authenticated;

create policy "Conversation participants read message attachments"
on public.message_attachments for select to authenticated
using (exists (select 1 from public.conversations c where c.id = message_attachments.conversation_id
  and ((select auth.uid()) = c.client_id or (select auth.uid()) = c.freelancer_id)));

create policy "Message senders attach files to their messages"
on public.message_attachments for insert to authenticated
with check (
  uploaded_by = (select auth.uid())
  and exists (
    select 1 from public.messages m join public.conversations c on c.id = m.conversation_id
    where m.id = message_attachments.message_id
      and m.conversation_id = message_attachments.conversation_id
      and m.sender_id = (select auth.uid()) and m.deleted_at is null
      and ((select auth.uid()) = c.client_id or (select auth.uid()) = c.freelancer_id)
  )
);

insert into storage.buckets (id,name,public,file_size_limit,allowed_mime_types)
values ('message-attachments','message-attachments',false,20971520,array[
  'image/jpeg','image/png','image/webp','image/gif','application/pdf','text/plain',
  'application/msword',
  'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
  'application/vnd.ms-excel',
  'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
  'application/vnd.ms-powerpoint',
  'application/vnd.openxmlformats-officedocument.presentationml.presentation',
  'application/zip'
])
on conflict (id) do update set public=false,file_size_limit=excluded.file_size_limit,allowed_mime_types=excluded.allowed_mime_types;

create policy "Conversation participants upload message attachments"
on storage.objects for insert to authenticated
with check (
  bucket_id='message-attachments'
  and (storage.foldername(name))[1] ~* '^[0-9a-f-]{36}$'
  and (storage.foldername(name))[2]=(select auth.uid())::text
  and exists (select 1 from public.conversations c where c.id::text=(storage.foldername(name))[1]
    and ((select auth.uid())=c.client_id or (select auth.uid())=c.freelancer_id))
);

create policy "Conversation participants read message attachments"
on storage.objects for select to authenticated
using (
  bucket_id='message-attachments'
  and exists (select 1 from public.conversations c where c.id::text=(storage.foldername(name))[1]
    and ((select auth.uid())=c.client_id or (select auth.uid())=c.freelancer_id))
);

create policy "Users remove own message attachments"
on storage.objects for delete to authenticated
using (bucket_id='message-attachments' and (storage.foldername(name))[2]=(select auth.uid())::text);

alter table public.message_reactions drop constraint if exists message_reactions_emoji_check;
alter table public.message_reactions add constraint message_reactions_emoji_check
check (emoji = any (array['👍','❤️','😂','😮','😢','🙏','🔥','🎉','👏','🥰','💯','🤔']::text[]));
