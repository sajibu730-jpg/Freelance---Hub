\set ON_ERROR_STOP on
create schema if not exists cron;
create table cron.job(jobid bigserial primary key, jobname text, schedule text, command text);
create or replace function cron.unschedule(bigint) returns boolean language sql as $$ delete from cron.job where jobid=$1 returning true $$;
create or replace function cron.schedule(text,text,text) returns bigint language plpgsql as $$
declare x bigint;
begin insert into cron.job(jobname,schedule,command) values($1,$2,$3) returning jobid into x; return x; end $$;
create table public.jobs(
 id uuid primary key, owner_id uuid not null, title text not null, status text not null default 'open',
 deadline_at timestamptz, deadline_reminder_sent_at timestamptz
);
create table public.proposals(job_id uuid not null, freelancer_id uuid not null, status text not null);
create table public.notifications(
 id bigint generated always as identity primary key, user_id uuid not null, notification_type text not null,
 title text not null, body text not null, target_type text, target_id uuid
);
\i supabase/migrations/20261206120000_job_deadline_pause_closed.sql
create trigger trg_notify_job_status after update of status on public.jobs for each row execute function public.create_job_status_notifications();
insert into public.jobs(id,owner_id,title,status) values
('10000000-0000-0000-0000-000000000001','20000000-0000-0000-0000-000000000001','Test job','open');
insert into public.proposals values
('10000000-0000-0000-0000-000000000001','30000000-0000-0000-0000-000000000001','accepted'),
('10000000-0000-0000-0000-000000000001','40000000-0000-0000-0000-000000000001','pending');
-- Pause and Closed are valid lifecycle states and notify each relevant proposal participant.
update public.jobs set status='paused' where id='10000000-0000-0000-0000-000000000001';
update public.jobs set status='closed' where id='10000000-0000-0000-0000-000000000001';
do $$ begin
 if (select count(*) from public.notifications where notification_type='job_paused') <> 2 then raise exception 'pause notifications missing'; end if;
 if (select count(*) from public.notifications where notification_type='job_closed') <> 2 then raise exception 'closed notifications missing'; end if;
end $$;
-- Deadline change notifies relevant freelancers.
update public.jobs set status='open', deadline_at=now()+interval '12 hours' where id='10000000-0000-0000-0000-000000000001';
do $$ begin
 if (select count(*) from public.notifications where notification_type='job_deadline_changed') <> 2 then raise exception 'deadline changed notifications missing'; end if;
end $$;
-- Reminder is sent once to accepted freelancers only, then idempotently suppressed.
update public.jobs set deadline_reminder_sent_at=null, deadline_at=now()+interval '12 hours' where id='10000000-0000-0000-0000-000000000001';
select public.send_job_deadline_reminders();
do $$ begin
 if (select count(*) from public.notifications where notification_type='job_deadline_reminder') <> 1 then raise exception 'deadline reminder should notify accepted freelancer once'; end if;
end $$;
select public.send_job_deadline_reminders();
do $$ begin
 if (select count(*) from public.notifications where notification_type='job_deadline_reminder') <> 1 then raise exception 'duplicate deadline reminder'; end if;
end $$;
-- Changing the deadline after a reminder resets the marker for the new deadline.
update public.jobs
   set deadline_at = now() + interval '18 hours'
 where id='10000000-0000-0000-0000-000000000001';
do $$ begin
 if (select deadline_reminder_sent_at from public.jobs where id='10000000-0000-0000-0000-000000000001') is not null then
   raise exception 'deadline change did not reset reminder marker';
 end if;
 if (select count(*) from public.notifications where notification_type='job_deadline_changed') <> 4 then
   raise exception 'second deadline change notification missing';
 end if;
end $$;
select public.send_job_deadline_reminders();
do $$ begin
 if (select count(*) from public.notifications where notification_type='job_deadline_reminder') <> 2 then
   raise exception 'new deadline reminder cycle did not run';
 end if;
end $$;
select 'PASS: pause/close, deadline change, reminder reset, and one-time reminders' as result;
