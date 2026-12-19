-- Isolated PostgreSQL test for the completed-signup Welcome notification trigger.
-- Run against a disposable local PostgreSQL database; never points at Production.
\set ON_ERROR_STOP on

create table public.profiles (
  id uuid primary key,
  signup_completed_at timestamptz
);

create table public.notifications (
  id bigint generated always as identity primary key,
  user_id uuid not null,
  notification_type text not null,
  title text not null,
  body text not null,
  target_type text,
  target_id uuid
);

\i supabase/migrations/20261206090000_completed_signup_welcome_notification.sql

insert into public.profiles (id, signup_completed_at)
values ('10000000-0000-0000-0000-000000000001', null);

-- Incomplete signup must not receive a Welcome notification.
do $$
begin
  if exists (select 1 from public.notifications) then
    raise exception 'incomplete signup unexpectedly received a notification';
  end if;
end
$$;

-- Completing signup emits exactly one Welcome notification.
update public.profiles
set signup_completed_at = now()
where id = '10000000-0000-0000-0000-000000000001';

do $$
begin
  if (select count(*) from public.notifications
      where user_id = '10000000-0000-0000-0000-000000000001'
        and notification_type = 'welcome') <> 1 then
    raise exception 'completed signup did not create exactly one Welcome notification';
  end if;
end
$$;

-- Updating unrelated profile data must not emit a second Welcome.
update public.profiles
set signup_completed_at = signup_completed_at + interval '1 second'
where id = '10000000-0000-0000-0000-000000000001';

do $$
begin
  if (select count(*) from public.notifications
      where user_id = '10000000-0000-0000-0000-000000000001'
        and notification_type = 'welcome') <> 1 then
    raise exception 'duplicate Welcome notification was created';
  end if;
end
$$;

select 'PASS: completed-signup Welcome notification is idempotent' as result;
