-- Isolated PostgreSQL test for completed work-analysis notifications.
-- Run only against a disposable local PostgreSQL database.
\set ON_ERROR_STOP on

create table public.jobs (
  id uuid primary key,
  title text not null
);
create table public.contracts (
  id uuid primary key,
  job_id uuid not null,
  client_id uuid not null
);
create table public.work_submissions (
  id uuid primary key,
  contract_id uuid not null,
  job_id uuid not null,
  freelancer_id uuid not null
);
create table public.work_analyses (
  id uuid primary key,
  submission_id uuid not null,
  status text not null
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

\i supabase/migrations/20261206100000_work_analysis_completed_notifications.sql

insert into public.jobs(id,title) values
('20000000-0000-0000-0000-000000000001','Sample job');
insert into public.contracts(id,job_id,client_id) values
('30000000-0000-0000-0000-000000000001',
 '20000000-0000-0000-0000-000000000001',
 '40000000-0000-0000-0000-000000000001');
insert into public.work_submissions(id,contract_id,job_id,freelancer_id) values
('50000000-0000-0000-0000-000000000001',
 '30000000-0000-0000-0000-000000000001',
 '20000000-0000-0000-0000-000000000001',
 '60000000-0000-0000-0000-000000000001');
insert into public.work_analyses(id,submission_id,status) values
('70000000-0000-0000-0000-000000000001',
 '50000000-0000-0000-0000-000000000001','processing');

-- Processing is not completion and must not notify.
do $$
begin
  if exists(select 1 from public.notifications) then
    raise exception 'analysis notified before completion';
  end if;
end
$$;

update public.work_analyses set status='completed'
where id='70000000-0000-0000-0000-000000000001';

-- Both contract participants must receive exactly one notification.
do $$
begin
  if (select count(*) from public.notifications
      where notification_type='work_analysis_completed') <> 2 then
    raise exception 'expected notifications for both contract participants';
  end if;
  if not exists(select 1 from public.notifications
      where user_id='40000000-0000-0000-0000-000000000001') then
    raise exception 'client notification missing';
  end if;
  if not exists(select 1 from public.notifications
      where user_id='60000000-0000-0000-0000-000000000001') then
    raise exception 'freelancer notification missing';
  end if;
end
$$;

-- A later status update must not duplicate the completion event.
update public.work_analyses set status='completed'
where id='70000000-0000-0000-0000-000000000001';

do $$
begin
  if (select count(*) from public.notifications
      where notification_type='work_analysis_completed') <> 2 then
    raise exception 'duplicate work-analysis completion notifications created';
  end if;
end
$$;

select 'PASS: work-analysis completion notifies both participants once' as result;
