-- Complete the missing lifecycle notification events for Freelance Hub.
create or replace function public.create_job_posted_notifications()
returns trigger
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
begin
  if new.status = 'open' then
    insert into public.notifications(user_id, notification_type, title, body, target_type, target_id)
    select p.id, 'job_posted', 'New job available',
           'A new job "' || left(new.title, 180) || '" is now available.',
           'job', new.id
    from public.profiles p
    join auth.users u on u.id = p.id
    where p.id <> new.owner_id
      and p.signup_completed_at is not null
      and upper(coalesce(u.raw_user_meta_data->>'role', '')) = 'FREELANCER';
  end if;
  return new;
end;
$$;

drop trigger if exists trg_notify_job_posted on public.jobs;
create trigger trg_notify_job_posted
after insert on public.jobs
for each row execute function public.create_job_posted_notifications();

create or replace function public.create_contract_notifications()
returns trigger
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
declare
  v_job_title text;
  v_title text;
  v_body text;
begin
  select j.title into v_job_title from public.jobs j where j.id = new.job_id;

  if tg_op = 'INSERT' then
    insert into public.notifications(user_id, notification_type, title, body, target_type, target_id)
    values (new.freelancer_id, 'contract_started', 'You have been hired',
            'A contract has started for "' || coalesce(v_job_title, 'your job') || '".',
            'contract', new.id);
    return new;
  end if;

  if old.status is distinct from new.status
     and new.status in ('completed', 'cancelled', 'disputed') then
    v_title := case new.status
      when 'completed' then 'Contract completed'
      when 'cancelled' then 'Contract cancelled'
      else 'Contract disputed'
    end;
    v_body := case new.status
      when 'completed' then 'The contract for "' || coalesce(v_job_title, 'your job') || '" has been completed.'
      when 'cancelled' then 'The contract for "' || coalesce(v_job_title, 'your job') || '" has been cancelled.'
      else 'A dispute was opened for the contract on "' || coalesce(v_job_title, 'your job') || '".'
    end;

    insert into public.notifications(user_id, notification_type, title, body, target_type, target_id)
    values
      (new.client_id, 'contract_' || new.status, v_title, v_body, 'contract', new.id),
      (new.freelancer_id, 'contract_' || new.status, v_title, v_body, 'contract', new.id);
  end if;
  return new;
end;
$$;

drop trigger if exists trg_notify_contract_insert on public.contracts;
create trigger trg_notify_contract_insert
after insert on public.contracts
for each row execute function public.create_contract_notifications();

drop trigger if exists trg_notify_contract_status on public.contracts;
create trigger trg_notify_contract_status
after update of status on public.contracts
for each row execute function public.create_contract_notifications();

create or replace function public.create_freelancer_review_notification()
returns trigger
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
declare
  v_job_title text;
begin
  select j.title into v_job_title
  from public.contracts c
  join public.jobs j on j.id = c.job_id
  where c.id = new.contract_id;

  insert into public.notifications(user_id, notification_type, title, body, target_type, target_id)
  values (new.freelancer_id, 'review_received', 'New client review',
          'Your client left a review for "' || coalesce(v_job_title, 'your completed job') || '".',
          'contract', new.contract_id);
  return new;
end;
$$;

drop trigger if exists trg_notify_freelancer_review on public.freelancer_reviews;
create trigger trg_notify_freelancer_review
after insert on public.freelancer_reviews
for each row execute function public.create_freelancer_review_notification();

create or replace function public.create_submission_client_review_notification()
returns trigger
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
declare
  v_job_title text;
  v_freelancer_id uuid;
  v_title text;
  v_body text;
begin
  select s.freelancer_id, j.title into v_freelancer_id, v_job_title
  from public.work_submissions s
  join public.jobs j on j.id = s.job_id
  where s.id = new.submission_id;

  if v_freelancer_id is null or v_freelancer_id = new.client_id then
    return new;
  end if;

  if new.decision = 'approved' then
    v_title := 'Work approved';
    v_body := 'Your submitted work for "' || coalesce(v_job_title, 'your job') || '" was approved by the client.';
  else
    v_title := 'Revision requested';
    v_body := 'The client requested a revision for "' || coalesce(v_job_title, 'your job') || '".';
  end if;

  insert into public.notifications(user_id, notification_type, title, body, target_type, target_id)
  values (v_freelancer_id, 'submission_' || new.decision, v_title, v_body, 'submission', new.submission_id);
  return new;
end;
$$;

drop trigger if exists trg_notify_submission_client_review on public.work_submission_client_reviews;
create trigger trg_notify_submission_client_review
after insert on public.work_submission_client_reviews
for each row execute function public.create_submission_client_review_notification();
