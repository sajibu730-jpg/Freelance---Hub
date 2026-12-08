-- Notify both contract participants when a work analysis first completes.
-- Notification inserts use the existing notifications -> private push-dispatch trigger.
create or replace function public.notify_work_analysis_completed()
returns trigger
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
declare
  v_job_title text;
  v_client_id uuid;
  v_freelancer_id uuid;
begin
  if old.status is distinct from new.status
     and new.status = 'completed' then
    select j.title, c.client_id, s.freelancer_id
      into v_job_title, v_client_id, v_freelancer_id
    from public.work_submissions s
    join public.contracts c on c.id = s.contract_id
    join public.jobs j on j.id = s.job_id
    where s.id = new.submission_id;

    if v_client_id is null or v_freelancer_id is null then
      return new;
    end if;

    insert into public.notifications
      (user_id, notification_type, title, body, target_type, target_id)
    select recipient.user_id,
           'work_analysis_completed',
           'Work analysis completed',
           'The work analysis for "' || coalesce(v_job_title, 'your job') || '" is ready.',
           'submission',
           new.submission_id
    from (values (v_client_id), (v_freelancer_id)) as recipient(user_id)
    where not exists (
      select 1
      from public.notifications n
      where n.user_id = recipient.user_id
        and n.notification_type = 'work_analysis_completed'
        and n.target_type = 'submission'
        and n.target_id = new.submission_id
    );
  end if;

  return new;
end;
$$;

drop trigger if exists trg_notify_work_analysis_completed on public.work_analyses;
create trigger trg_notify_work_analysis_completed
after update of status on public.work_analyses
for each row
execute function public.notify_work_analysis_completed();

revoke all on function public.notify_work_analysis_completed()
from public, anon, authenticated;
