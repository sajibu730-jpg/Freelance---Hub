-- Job deadline, pause/close lifecycle, and reminder notifications.
-- Draft migration: apply only after review/approval; never run against production from CI.

alter table public.jobs
  add column if not exists deadline_at timestamptz,
  add column if not exists deadline_reminder_sent_at timestamptz;

alter table public.jobs drop constraint if exists jobs_status_check;
alter table public.jobs add constraint jobs_status_check
  check (status = any (array['draft','open','paused','closed','in_progress','completed','cancelled']));

create or replace function public.create_job_status_notifications()
returns trigger
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
declare
  v_title text;
  v_body text;
  v_type text;
begin
  if old.status is distinct from new.status then
    if new.status = 'in_progress' then
      v_title := 'Job started'; v_body := 'The job "' || left(new.title,180) || '" has moved to in progress.'; v_type := 'job_in_progress';
    elsif new.status = 'completed' then
      v_title := 'Job completed'; v_body := 'The job "' || left(new.title,180) || '" has been marked completed.'; v_type := 'job_completed';
    elsif new.status = 'cancelled' then
      v_title := 'Job cancelled'; v_body := 'The job "' || left(new.title,180) || '" has been cancelled by the Client.'; v_type := 'job_cancelled';
    elsif new.status = 'paused' then
      v_title := 'Job paused'; v_body := 'The job "' || left(new.title,180) || '" has been temporarily paused by the Client.'; v_type := 'job_paused';
    elsif new.status = 'closed' then
      v_title := 'Job closed'; v_body := 'The job "' || left(new.title,180) || '" is now closed and is no longer accepting proposals.'; v_type := 'job_closed';
    end if;

    if v_type is not null then
      insert into public.notifications(user_id, notification_type, title, body, target_type, target_id)
      select distinct p.freelancer_id, v_type, v_title, v_body, 'job', new.id
      from public.proposals p
      where p.job_id = new.id
        and p.status in ('pending','accepted')
        and p.freelancer_id <> new.owner_id;
    end if;
  end if;
  return new;
end;
$$;

create or replace function public.notify_job_deadline_changed()
returns trigger
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
declare
  v_body text;
begin
  if old.deadline_at is distinct from new.deadline_at then
    -- A changed deadline starts a new reminder cycle. Do not leave the previous
    -- deadline's sent marker attached to the new date.
    update public.jobs
       set deadline_reminder_sent_at = null
     where id = new.id
       and deadline_reminder_sent_at is not null;
  end if;

  if old.deadline_at is distinct from new.deadline_at
     and new.deadline_at is not null
     and new.status in ('open','paused','in_progress') then
    v_body := case
      when old.deadline_at is null then 'A deadline has been set for "' || left(new.title,180) || '".'
      else 'The deadline for "' || left(new.title,180) || '" has changed to ' ||
        to_char(new.deadline_at at time zone 'UTC','YYYY-MM-DD HH24:MI') || ' UTC.'
    end;
    insert into public.notifications(user_id, notification_type, title, body, target_type, target_id)
    select distinct p.freelancer_id, 'job_deadline_changed', 'Job deadline changed', v_body, 'job', new.id
    from public.proposals p
    where p.job_id = new.id
      and p.status in ('pending','accepted')
      and p.freelancer_id <> new.owner_id;
  end if;
  return new;
end;
$$;

drop trigger if exists trg_notify_job_deadline_changed on public.jobs;
create trigger trg_notify_job_deadline_changed
after update of deadline_at on public.jobs
for each row execute function public.notify_job_deadline_changed();

create or replace function public.send_job_deadline_reminders()
returns integer
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
declare
  v_count integer;
begin
  with due_jobs as (
    update public.jobs j
       set deadline_reminder_sent_at = now()
     where j.deadline_at > now()
       and j.deadline_at <= now() + interval '24 hours'
       and j.deadline_reminder_sent_at is null
       and j.status in ('open','in_progress')
       and exists (
         select 1 from public.proposals p
         where p.job_id = j.id and p.status = 'accepted'
       )
     returning j.id, j.title
  ), recipients as (
    select distinct d.id as job_id, d.title, p.freelancer_id
    from due_jobs d
    join public.proposals p on p.job_id = d.id
    where p.status = 'accepted'
  ), inserted as (
    insert into public.notifications(user_id, notification_type, title, body, target_type, target_id)
    select r.freelancer_id, 'job_deadline_reminder', 'Job deadline reminder',
           'The deadline for "' || left(r.title,180) || '" is within 24 hours.',
           'job', r.job_id
    from recipients r
    where r.freelancer_id is not null
    returning id
  )
  select count(*) into v_count from inserted;
  return v_count;
end;
$$;

revoke all on function public.send_job_deadline_reminders() from public, anon, authenticated;
revoke all on function public.notify_job_deadline_changed() from public, anon, authenticated;
revoke all on function public.create_job_status_notifications() from public, anon, authenticated;

-- Hourly scheduler: a job enters the 24-hour window once; reminder_sent_at makes it idempotent.
-- pg_cron is optional in some Supabase projects. If unavailable, this migration
-- remains safe and the function can be invoked by an approved external scheduler.
do $$
begin
  if to_regclass('cron.job') is not null
     and to_regprocedure('cron.schedule(text,text,text)') is not null
     and to_regprocedure('cron.unschedule(bigint)') is not null then
    execute $sql$
      select cron.unschedule(jobid)
      from cron.job
      where jobname = 'freelance-hub-job-deadline-reminders'
    $sql$;
    execute $sql$
      select cron.schedule(
        'freelance-hub-job-deadline-reminders',
        '0 * * * *',
        'select public.send_job_deadline_reminders();'
      )
    $sql$;
  end if;
end;
$$;

-- Attach the lifecycle notification function to the real jobs table.
-- The isolated SQL test used to create this trigger itself, which masked the
-- missing production trigger in this migration.
drop trigger if exists trg_notify_job_status on public.jobs;
create trigger trg_notify_job_status
after update of status on public.jobs
for each row
when (old.status is distinct from new.status)
execute function public.create_job_status_notifications();
