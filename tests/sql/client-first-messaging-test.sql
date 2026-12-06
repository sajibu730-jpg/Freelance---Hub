\\set ON_ERROR_STOP on
begin;

do $$
begin
  if not exists (select 1 from pg_roles where rolname = 'authenticated') then
    create role authenticated;
  end if;
  if not exists (select 1 from pg_roles where rolname = 'anon') then
    create role anon;
  end if;
end
$$;

create schema if not exists auth;
create or replace function auth.uid()
returns uuid language sql stable
as $$ select nullif(current_setting('request.jwt.claim.sub', true), '')::uuid $$;

create table public.contracts (
  id uuid primary key,
  job_id uuid not null,
  client_id uuid not null,
  freelancer_id uuid not null,
  status text not null,
  created_at timestamptz not null default now()
);
create table public.conversations (
  id uuid primary key default gen_random_uuid(),
  job_id uuid,
  contract_id uuid,
  client_id uuid not null,
  freelancer_id uuid not null,
  created_at timestamptz not null default now()
);
create table public.messages (
  id uuid primary key default gen_random_uuid(),
  conversation_id uuid not null references public.conversations(id),
  sender_id uuid not null,
  body text not null,
  created_at timestamptz not null default now()
);

\\ir ../../supabase/migrations/20261206150000_client_first_messaging.sql

insert into public.contracts(id, job_id, client_id, freelancer_id, status)
values (
  '10000000-0000-0000-0000-000000000001',
  '20000000-0000-0000-0000-000000000001',
  '30000000-0000-0000-0000-000000000001',
  '40000000-0000-0000-0000-000000000001',
  'active'
);

select set_config('request.jwt.claim.sub','40000000-0000-0000-0000-000000000001',true);
do $$
begin
  begin
    perform public.start_client_conversation('20000000-0000-0000-0000-000000000001');
    raise exception 'Freelancer unexpectedly created a conversation';
  exception when others then
    if sqlerrm = 'Freelancer unexpectedly created a conversation' then raise; end if;
    if sqlerrm not like '%Only the Client on an active contract%' then raise; end if;
  end;
end
$$;

select set_config('request.jwt.claim.sub','30000000-0000-0000-0000-000000000001',true);
select public.start_client_conversation('20000000-0000-0000-0000-000000000001') as conversation_id \\gset
create temporary table test_conversation_ids(conversation_id uuid);
insert into test_conversation_ids values (:'conversation_id');

select set_config('request.jwt.claim.sub','40000000-0000-0000-0000-000000000001',true);
do $$
begin
  begin
    insert into public.messages(conversation_id, sender_id, body)
    values ((select conversation_id from test_conversation_ids), auth.uid(), 'Freelancer tries to start the chat');
    raise exception 'Freelancer unexpectedly sent the first message';
  exception when others then
    if sqlerrm = 'Freelancer unexpectedly sent the first message' then raise; end if;
    if sqlerrm not like '%Client must send the first message%' then raise; end if;
  end;
end
$$;

select set_config('request.jwt.claim.sub','30000000-0000-0000-0000-000000000001',true);
insert into public.messages(conversation_id, sender_id, body)
values ((select conversation_id from test_conversation_ids), auth.uid(), 'Hello, I would like to discuss the active contract.');

select set_config('request.jwt.claim.sub','40000000-0000-0000-0000-000000000001',true);
insert into public.messages(conversation_id, sender_id, body)
values ((select conversation_id from test_conversation_ids), auth.uid(), 'Thank you. I can reply now.');

do $$
begin
  if (select count(*) from public.messages) <> 2 then
    raise exception 'Expected the Client first message and Freelancer reply';
  end if;
  if (select count(*) from public.conversations) <> 1 then
    raise exception 'Expected exactly one conversation';
  end if;
  if not exists (
    select 1 from public.conversations
    where contract_id = '10000000-0000-0000-0000-000000000001'
  ) then
    raise exception 'Conversation must be linked to the active contract';
  end if;
end
$$;

rollback;
