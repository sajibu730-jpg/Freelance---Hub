\set ON_ERROR_STOP on
create schema if not exists auth;
create or replace function auth.uid()
returns uuid language sql stable
as $$ select nullif(current_setting('request.jwt.claim.sub', true), '')::uuid $$;

do $$ begin
  if not exists (select 1 from pg_roles where rolname = 'anon') then create role anon nologin; end if;
  if not exists (select 1 from pg_roles where rolname = 'authenticated') then create role authenticated nologin; end if;
end $$;

create table auth.users (id uuid primary key);
create table public.profiles (id uuid primary key references auth.users(id), display_name text, photo_url text);
create table public.conversations (
  id uuid primary key,
  client_id uuid not null references auth.users(id),
  freelancer_id uuid not null references auth.users(id),
  job_id uuid
);
create table public.messages (
  id uuid primary key,
  conversation_id uuid not null references public.conversations(id),
  sender_id uuid not null references auth.users(id),
  body text,
  created_at timestamptz not null default now(),
  deleted_at timestamptz
);

insert into auth.users(id) values
 ('00000000-0000-0000-0000-000000000001'),
 ('00000000-0000-0000-0000-000000000002'),
 ('00000000-0000-0000-0000-000000000003');
insert into public.profiles(id, display_name, photo_url) values
 ('00000000-0000-0000-0000-000000000001','Client One',null),
 ('00000000-0000-0000-0000-000000000002','Freelancer Two','profiles/two.jpg'),
 ('00000000-0000-0000-0000-000000000003','Freelancer Three',null);
insert into public.conversations(id, client_id, freelancer_id) values
 ('10000000-0000-0000-0000-000000000001','00000000-0000-0000-0000-000000000001','00000000-0000-0000-0000-000000000002'),
 ('10000000-0000-0000-0000-000000000002','00000000-0000-0000-0000-000000000002','00000000-0000-0000-0000-000000000003');
insert into public.messages(id,conversation_id,sender_id,body) values
 ('20000000-0000-0000-0000-000000000001','10000000-0000-0000-0000-000000000001','00000000-0000-0000-0000-000000000002','historical invoice discussion'),
 ('20000000-0000-0000-0000-000000000002','10000000-0000-0000-0000-000000000002','00000000-0000-0000-0000-000000000003','private phrase for another user'),
 ('20000000-0000-0000-0000-000000000003','10000000-0000-0000-0000-000000000001','00000000-0000-0000-0000-000000000002','deleted invoice discussion');
update public.messages set deleted_at = now()
where id = '20000000-0000-0000-0000-000000000003';

\i supabase/migrations/20261215110000_inbox_user_preferences.sql
\i supabase/migrations/20261216100000_add_inbox_archive.sql
\i supabase/migrations/20261216110000_add_secure_inbox_message_search.sql
\i supabase/migrations/20261216120000_expand_inbox_search_conversation_context.sql

set role authenticated;
select set_config('request.jwt.claim.sub','00000000-0000-0000-0000-000000000001',false);

do $$
declare n integer; participant uuid; participant_name text; photo_path text;
begin
  select count(*) into n from public.search_my_inbox_messages('invoice',100);
  if n <> 1 then raise exception 'Expected one historical non-deleted message, got %', n; end if;
  select client_id, search_my_inbox_messages.participant_name, participant_photo_path
    into participant, participant_name, photo_path
    from public.search_my_inbox_messages('invoice',100);
  if participant <> '00000000-0000-0000-0000-000000000001' then
    raise exception 'Search result did not include the authorized conversation context';
  end if;
  if participant_name <> 'Freelancer Two' or photo_path <> 'profiles/two.jpg' then
    raise exception 'Search result did not include participant profile details';
  end if;

  select count(*) into n from public.search_my_inbox_messages('private phrase',100);
  if n <> 0 then raise exception 'Search leaked a message from another conversation'; end if;

  perform public.set_my_conversation_preference(
    '10000000-0000-0000-0000-000000000001', true, true
  );
  perform public.set_my_conversation_archived(
    '10000000-0000-0000-0000-000000000001', true
  );
  select count(*) into n from public.list_my_archived_conversations()
    where conversation_id = '10000000-0000-0000-0000-000000000001';
  if n <> 1 then raise exception 'Archive listing did not return archived conversation'; end if;

  perform public.set_my_conversation_archived(
    '10000000-0000-0000-0000-000000000001', false
  );
  select count(*) into n from public.list_my_archived_conversations()
    where conversation_id = '10000000-0000-0000-0000-000000000001';
  if n <> 0 then raise exception 'Unarchive did not remove conversation from archive'; end if;

  select count(*) into n from public.list_my_conversation_preferences()
    where conversation_id = '10000000-0000-0000-0000-000000000001'
      and is_favorite and manually_unread;
  if n <> 1 then raise exception 'Archive toggle changed favorite/unread preferences'; end if;
end $$;
reset role;
\echo 'PASS: Inbox history search, deleted-message exclusion, participant privacy, archive/unarchive, and preference preservation'
