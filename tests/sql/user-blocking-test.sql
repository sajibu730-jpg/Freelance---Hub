\set ON_ERROR_STOP on
begin;

do $$
begin
  if not exists (select 1 from pg_roles where rolname='authenticated') then create role authenticated; end if;
  if not exists (select 1 from pg_roles where rolname='anon') then create role anon; end if;
end $$;

create schema if not exists auth;
create or replace function auth.uid()
returns uuid language sql stable
as $$ select nullif(current_setting('request.jwt.claim.sub', true), '')::uuid $$;

create table auth.users(id uuid primary key);
create table public.profiles(id uuid primary key references auth.users(id));
create table public.contracts(
  id uuid primary key, job_id uuid not null, client_id uuid not null,
  freelancer_id uuid not null, status text not null,
  created_at timestamptz not null default now()
);
create table public.conversations(
  id uuid primary key default gen_random_uuid(), job_id uuid, contract_id uuid,
  client_id uuid not null, freelancer_id uuid not null,
  created_at timestamptz not null default now()
);
create table public.messages(
  id uuid primary key default gen_random_uuid(),
  conversation_id uuid not null references public.conversations(id),
  sender_id uuid not null, body text not null, created_at timestamptz not null default now()
);

\ir ../../supabase/migrations/20261206150000_client_first_messaging.sql
\ir ../../supabase/migrations/20261208150000_user_blocking.sql

insert into auth.users(id) values
('30000000-0000-0000-0000-000000000001'),
('40000000-0000-0000-0000-000000000001');
insert into public.profiles(id) select id from auth.users;
insert into public.contracts(id,job_id,client_id,freelancer_id,status)
values(
 '10000000-0000-0000-0000-000000000001',
 '20000000-0000-0000-0000-000000000001',
 '30000000-0000-0000-0000-000000000001',
 '40000000-0000-0000-0000-000000000001','active'
);

select set_config('request.jwt.claim.sub','30000000-0000-0000-0000-000000000001',true);
select public.start_client_conversation('20000000-0000-0000-0000-000000000001') as conversation_id \gset
create temporary table test_conversation(id uuid);
insert into test_conversation values (:'conversation_id');

-- Client blocks Freelancer: status reports it and both directions of messaging are stopped.
select public.block_user('40000000-0000-0000-0000-000000000001');

-- The Client who has blocked the Freelancer cannot start a new conversation.
do $$
begin
  begin
    perform public.start_client_conversation('20000000-0000-0000-0000-000000000001');
    raise exception 'Client unexpectedly started a conversation while block was active';
  exception when others then
    if sqlerrm='Client unexpectedly started a conversation while block was active' then raise; end if;
    if sqlerrm not like '%one user has blocked the other%' then raise; end if;
  end;
end $$;
do $$
declare s record;
begin
  select * into s from public.get_user_block_status('40000000-0000-0000-0000-000000000001');
  if not s.i_blocked_them or s.they_blocked_me then raise exception 'Client block status is incorrect'; end if;
end $$;

do $$
begin
  begin
    insert into public.messages(conversation_id,sender_id,body)
    values ((select id from test_conversation),auth.uid(),'blocked client message');
    raise exception 'Blocked Client unexpectedly sent a message';
  exception when others then
    if sqlerrm='Blocked Client unexpectedly sent a message' then raise; end if;
    if sqlerrm not like '%one user has blocked the other%' then raise; end if;
  end;
end $$;

select set_config('request.jwt.claim.sub','40000000-0000-0000-0000-000000000001',true);
do $$
begin
  begin
    insert into public.messages(conversation_id,sender_id,body)
    values ((select id from test_conversation),auth.uid(),'blocked freelancer message');
    raise exception 'Blocked Freelancer unexpectedly sent a message';
  exception when others then
    if sqlerrm='Blocked Freelancer unexpectedly sent a message' then raise; end if;
    if sqlerrm not like '%one user has blocked the other%' then raise; end if;
  end;
end $$;

-- Unblock restores messaging; Client can send first and Freelancer can reply.
select set_config('request.jwt.claim.sub','30000000-0000-0000-0000-000000000001',true);
select public.unblock_user('40000000-0000-0000-0000-000000000001');
do $$
declare s record;
begin
  select * into s from public.get_user_block_status('40000000-0000-0000-0000-000000000001');
  if s.i_blocked_them or s.they_blocked_me then raise exception 'Unblock did not clear status'; end if;
end $$;
insert into public.messages(conversation_id,sender_id,body)
values ((select id from test_conversation),auth.uid(),'Client message after unblock');

select set_config('request.jwt.claim.sub','40000000-0000-0000-0000-000000000001',true);
insert into public.messages(conversation_id,sender_id,body)
values ((select id from test_conversation),auth.uid(),'Freelancer reply after unblock');

-- Freelancer can also block Client; block status must be symmetric for messaging.
select public.block_user('30000000-0000-0000-0000-000000000001');
do $$
declare s record;
begin
  select * into s from public.get_user_block_status('30000000-0000-0000-0000-000000000001');
  if not s.i_blocked_them or s.they_blocked_me then raise exception 'Freelancer block status is incorrect'; end if;
end $$;

-- Freelancer blocks Client: both existing-conversation send directions must fail.
do $$
begin
  begin
    insert into public.messages(conversation_id,sender_id,body)
    values ((select id from test_conversation),auth.uid(),'blocked freelancer message');
    raise exception 'Blocked Freelancer unexpectedly sent a message';
  exception when others then
    if sqlerrm='Blocked Freelancer unexpectedly sent a message' then raise; end if;
    if sqlerrm not like '%one user has blocked the other%' then raise; end if;
  end;
end $$;

select set_config('request.jwt.claim.sub','30000000-0000-0000-0000-000000000001',true);
do $$
begin
  begin
    insert into public.messages(conversation_id,sender_id,body)
    values ((select id from test_conversation),auth.uid(),'blocked client message');
    raise exception 'Blocked Client unexpectedly sent a message';
  exception when others then
    if sqlerrm='Blocked Client unexpectedly sent a message' then raise; end if;
    if sqlerrm not like '%one user has blocked the other%' then raise; end if;
  end;
end $$;

-- Client cannot start another conversation while Freelancer's block is active.
do $$
begin
  begin
    perform public.start_client_conversation('20000000-0000-0000-0000-000000000001');
    raise exception 'Blocked parties unexpectedly started a conversation';
  exception when others then
    if sqlerrm='Blocked parties unexpectedly started a conversation' then raise; end if;
    if sqlerrm not like '%one user has blocked the other%' then raise; end if;
  end;
end $$;

rollback;
