-- Add the Client-managed paused and closed states to the remote jobs lifecycle.
-- Existing statuses and rows are preserved.

alter table public.jobs
  drop constraint if exists jobs_status_check;

alter table public.jobs
  add constraint jobs_status_check
  check (status = any (array[
    'draft'::text,
    'open'::text,
    'paused'::text,
    'closed'::text,
    'in_progress'::text,
    'completed'::text,
    'cancelled'::text
  ]));

create or replace function public.create_job_status_notifications()
returns trigger
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
declare
  v_title text;
  v_body text;
begin
  if old.status is distinct from new.status
     and new.status in ('in_progress', 'completed', 'cancelled', 'paused', 'closed') then
    if new.status = 'in_progress' then
      v_title := 'Job started';
      v_body := 'The job "' || new.title || '" has moved to in progress.';
    elsif new.status = 'completed' then
      v_title := 'Job completed';
      v_body := 'The job "' || new.title || '" has been marked completed.';
    elsif new.status = 'paused' then
      v_title := 'Job paused';
      v_body := 'The job "' || new.title || '" has been paused by the Client.';
    elsif new.status = 'closed' then
      v_title := 'Job closed';
      v_body := 'The job "' || new.title || '" has been closed by the Client.';
    else
      v_title := 'Job cancelled';
      v_body := 'The job "' || new.title || '" has been cancelled by the Client.';
    end if;

    insert into public.notifications(user_id, notification_type, title, body, target_type, target_id)
    select distinct p.freelancer_id, 'job_' || new.status, v_title, v_body, 'job', new.id
    from public.proposals p
    where p.job_id = new.id
      and (
        (new.status in ('in_progress', 'completed') and p.status = 'accepted')
        or (new.status in ('paused', 'closed', 'cancelled') and p.status in ('pending', 'accepted'))
      )
      and p.freelancer_id <> new.owner_id;
  end if;
  return new;
end;
$$;

revoke all on function public.create_job_status_notifications() from public, anon, authenticated;
