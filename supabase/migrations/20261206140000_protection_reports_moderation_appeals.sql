-- Complaint submission, Owner-authorized moderation decisions, warnings, and appeals.
-- Draft migration for PR review only. Never apply to Production without explicit Owner approval.

create table if not exists public.protection_reports (
  id uuid primary key default gen_random_uuid(),
  reporter_id uuid not null references auth.users(id) on delete restrict,
  reported_user_id uuid not null references auth.users(id) on delete restrict,
  job_id uuid null references public.jobs(id) on delete restrict,
  contract_id uuid null references public.contracts(id) on delete restrict,
  category text not null check (category in (
    'fraud', 'harassment', 'spam', 'non_delivery',
    'misrepresentation', 'policy_violation', 'other'
  )),
  description text not null check (char_length(btrim(description)) between 20 and 5000),
  status text not null default 'submitted'
    check (status in ('submitted', 'under_review', 'resolved', 'dismissed')),
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  constraint protection_reports_distinct_users check (reporter_id <> reported_user_id),
  constraint protection_reports_related_context check (job_id is not null or contract_id is not null or category in ('harassment','spam','misrepresentation','policy_violation','other'))
);

create index if not exists protection_reports_status_created_idx
  on public.protection_reports(status, created_at desc);
create index if not exists protection_reports_reporter_created_idx
  on public.protection_reports(reporter_id, created_at desc);
create index if not exists protection_reports_target_created_idx
  on public.protection_reports(reported_user_id, created_at desc);

create table if not exists public.protection_enforcement (
  id uuid primary key default gen_random_uuid(),
  report_id uuid not null unique references public.protection_reports(id) on delete restrict,
  target_user_id uuid not null references auth.users(id) on delete restrict,
  decision text not null check (decision in ('warning', 'no_violation', 'dismissed')),
  policy_category text null,
  reason text not null check (char_length(btrim(reason)) between 10 and 2000),
  decided_by uuid not null references auth.users(id) on delete restrict,
  decided_at timestamptz not null default now(),
  appeal_status text not null default 'not_requested'
    check (appeal_status in ('not_requested', 'submitted', 'reviewed')),
  appeal_reason text null,
  appeal_submitted_at timestamptz null,
  appeal_reviewed_by uuid null references auth.users(id) on delete restrict,
  appeal_reviewed_at timestamptz null,
  constraint protection_enforcement_appeal_pair check (
    (appeal_status = 'not_requested' and appeal_reason is null and appeal_submitted_at is null)
    or (appeal_status in ('submitted', 'reviewed') and appeal_reason is not null and appeal_submitted_at is not null)
  )
);

create index if not exists protection_enforcement_target_idx
  on public.protection_enforcement(target_user_id, decided_at desc);

alter table public.protection_reports enable row level security;
alter table public.protection_enforcement enable row level security;
revoke all on table public.protection_reports, public.protection_enforcement from public, anon, authenticated;
grant select on table public.protection_reports, public.protection_enforcement to authenticated;

drop policy if exists protection_reports_reporter_read on public.protection_reports;
create policy protection_reports_reporter_read
  on public.protection_reports for select to authenticated
  using (reporter_id = auth.uid() or public.can_moderate_protection_reports());

drop policy if exists protection_enforcement_target_or_moderator_read on public.protection_enforcement;
create policy protection_enforcement_target_or_moderator_read
  on public.protection_enforcement for select to authenticated
  using (target_user_id = auth.uid() or public.can_moderate_protection_reports());

create or replace function public.submit_protection_report(
  p_reported_user_id uuid,
  p_category text,
  p_description text,
  p_job_id uuid default null,
  p_contract_id uuid default null
)
returns uuid
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
declare
  v_reporter uuid := auth.uid();
  v_report_id uuid;
  v_related boolean := false;
begin
  if v_reporter is null then
    raise exception 'Authentication required' using errcode = '28000';
  end if;
  if p_reported_user_id is null or p_reported_user_id = v_reporter then
    raise exception 'You cannot report your own account' using errcode = '22023';
  end if;
  if p_category not in ('fraud', 'harassment', 'spam', 'non_delivery', 'misrepresentation', 'policy_violation', 'other') then
    raise exception 'Invalid complaint category' using errcode = '22023';
  end if;
  if p_description is null or char_length(btrim(p_description)) not between 20 and 5000 then
    raise exception 'Description must contain 20 to 5000 characters' using errcode = '22023';
  end if;
  if not exists (select 1 from auth.users u where u.id = p_reported_user_id) then
    raise exception 'Reported account does not exist' using errcode = '22023';
  end if;

  if p_job_id is not null then
    -- The reporter and reported account must be the actual participants in a
    -- conversation for this job; knowing a job id alone is not sufficient.
    select exists (
      select 1 from public.conversations c
      where c.job_id = p_job_id
        and (
          (c.client_id = v_reporter and c.freelancer_id = p_reported_user_id)
          or (c.client_id = p_reported_user_id and c.freelancer_id = v_reporter)
        )
    ) into v_related;
    if not v_related then
      raise exception 'The selected job is not a shared conversation between these accounts' using errcode = '22023';
    end if;
  elsif p_contract_id is null then
    -- Context-free report categories are still limited to accounts that have
    -- actually communicated with the reporter.
    select exists (
      select 1 from public.conversations c
      where (c.client_id = v_reporter and c.freelancer_id = p_reported_user_id)
         or (c.client_id = p_reported_user_id and c.freelancer_id = v_reporter)
    ) into v_related;
    if not v_related then
      raise exception 'You can report only an account you have interacted with' using errcode = '22023';
    end if;
  end if;

  if p_contract_id is not null then
    select exists (
      select 1
      from public.contracts c
      where c.id = p_contract_id
        and (
          c.client_id in (v_reporter, p_reported_user_id)
          or exists (
            select 1 from public.work_submissions ws
            where ws.contract_id = c.id
              and ws.freelancer_id in (v_reporter, p_reported_user_id)
          )
        )
    ) into v_related;
    if not v_related then
      raise exception 'The selected contract is not related to this report' using errcode = '22023';
    end if;
  end if;

  insert into public.protection_reports(
    reporter_id, reported_user_id, job_id, contract_id, category, description
  ) values (
    v_reporter, p_reported_user_id, p_job_id, p_contract_id, p_category, btrim(p_description)
  ) returning id into v_report_id;

  -- Notify only the reported account with neutral wording. This is not a warning,
  -- does not disclose the reporter or description, and creates no enforcement row.
  insert into public.notifications(
    user_id, notification_type, title, body, target_type, target_id
  ) values (
    p_reported_user_id,
    'protection_report_received',
    'A report has been submitted',
    'A concern about your account has been submitted and is under review. No decision has been made.',
    'protection_report',
    v_report_id
  );

  return v_report_id;
end;
$$;

create or replace function public.list_protection_reports(p_status text default null)
returns table (
  id uuid,
  reporter_id uuid,
  reported_user_id uuid,
  job_id uuid,
  contract_id uuid,
  category text,
  description text,
  status text,
  created_at timestamptz
)
language plpgsql
stable
security definer
set search_path = pg_catalog, public
as $$
begin
  if not public.can_moderate_protection_reports() then
    raise exception 'Moderation permission required' using errcode = '42501';
  end if;
  if p_status is not null and p_status not in ('submitted', 'under_review', 'resolved', 'dismissed') then
    raise exception 'Invalid report status filter' using errcode = '22023';
  end if;
  return query
    select r.id, r.reporter_id, r.reported_user_id, r.job_id, r.contract_id,
           r.category, r.description, r.status, r.created_at
    from public.protection_reports r
    where (p_status is null and r.status in ('submitted', 'under_review'))
       or r.status = p_status
    order by r.created_at asc;
end;
$$;

create or replace function public.decide_protection_report(
  p_report_id uuid,
  p_decision text,
  p_reason text,
  p_policy_category text default null
)
returns uuid
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
declare
  v_actor uuid := auth.uid();
  v_report public.protection_reports%rowtype;
  v_enforcement_id uuid;
begin
  if v_actor is null then
    raise exception 'Authentication required' using errcode = '28000';
  end if;
  if not public.can_moderate_protection_reports() then
    raise exception 'Moderation permission required' using errcode = '42501';
  end if;
  if p_decision is null or p_decision not in ('warning', 'no_violation', 'dismissed') then
    raise exception 'Invalid moderation decision' using errcode = '22023';
  end if;
  if p_reason is null or char_length(btrim(p_reason)) not between 10 and 2000 then
    raise exception 'Decision reason must contain 10 to 2000 characters' using errcode = '22023';
  end if;
  if p_decision = 'warning' and coalesce(nullif(btrim(p_policy_category), ''), '') not in
      ('fraud', 'harassment', 'spam', 'non_delivery', 'misrepresentation', 'policy_violation', 'other') then
    raise exception 'A valid policy category is required for a warning' using errcode = '22023';
  end if;

  select * into v_report
  from public.protection_reports r
  where r.id = p_report_id
  for update;

  if not found then
    raise exception 'Complaint not found' using errcode = 'P0002';
  end if;
  if v_report.status not in ('submitted', 'under_review') then
    raise exception 'Complaint has already been decided' using errcode = '55000';
  end if;

  insert into public.protection_enforcement(
    report_id, target_user_id, decision, policy_category, reason, decided_by
  ) values (
    v_report.id, v_report.reported_user_id, p_decision,
    nullif(btrim(p_policy_category), ''), btrim(p_reason), v_actor
  ) returning id into v_enforcement_id;

  update public.protection_reports
     set status = case when p_decision = 'dismissed' then 'dismissed' else 'resolved' end,
         updated_at = now()
   where id = v_report.id;

  if p_decision = 'warning' then
    insert into public.notifications(
      user_id, notification_type, title, body, target_type, target_id
    ) values (
      v_report.reported_user_id,
      'protection_warning',
      'Account policy warning',
      'A moderation decision has been made for your account. Open Freelance Hub to review the policy category and details.',
      'protection_enforcement',
      v_enforcement_id
    );
  end if;

  return v_enforcement_id;
end;
$$;

create or replace function public.submit_protection_appeal(
  p_enforcement_id uuid,
  p_appeal_reason text
)
returns uuid
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
declare
  v_user uuid := auth.uid();
  v_target uuid;
  v_decision text;
  v_status text;
begin
  if v_user is null then
    raise exception 'Authentication required' using errcode = '28000';
  end if;
  if p_appeal_reason is null or char_length(btrim(p_appeal_reason)) not between 20 and 3000 then
    raise exception 'Appeal must contain 20 to 3000 characters' using errcode = '22023';
  end if;

  select e.target_user_id, e.decision, e.appeal_status
    into v_target, v_decision, v_status
  from public.protection_enforcement e
  where e.id = p_enforcement_id
  for update;

  if not found or v_target <> v_user then
    raise exception 'Enforcement record not found' using errcode = '42501';
  end if;
  if v_decision <> 'warning' then
    raise exception 'Only a warning can be appealed' using errcode = '22023';
  end if;
  if v_status <> 'not_requested' then
    raise exception 'An appeal has already been submitted' using errcode = '55000';
  end if;

  update public.protection_enforcement
     set appeal_status = 'submitted',
         appeal_reason = btrim(p_appeal_reason),
         appeal_submitted_at = now()
   where id = p_enforcement_id;

  return p_enforcement_id;
end;
$$;

revoke all on function public.submit_protection_report(uuid, text, text, uuid, uuid) from public, anon;
revoke all on function public.list_protection_reports(text) from public, anon;
revoke all on function public.decide_protection_report(uuid, text, text, text) from public, anon;
revoke all on function public.submit_protection_appeal(uuid, text) from public, anon;
grant execute on function public.submit_protection_report(uuid, text, text, uuid, uuid) to authenticated;
grant execute on function public.list_protection_reports(text) to authenticated;
grant execute on function public.decide_protection_report(uuid, text, text, text) to authenticated;
grant execute on function public.submit_protection_appeal(uuid, text) to authenticated;


-- Appeal review is a separate, permission-gated action. Keep the original warning
-- immutable and record whether the appeal upheld or overturned that warning.
alter table public.protection_enforcement
  add column if not exists appeal_outcome text
    check (appeal_outcome in ('upheld', 'overturned')),
  add column if not exists appeal_review_reason text;

create or replace function public.list_protection_appeals()
returns table (
  enforcement_id uuid,
  report_id uuid,
  target_user_id uuid,
  category text,
  original_reason text,
  appeal_reason text,
  appeal_submitted_at timestamptz
)
language plpgsql
stable
security definer
set search_path = pg_catalog, public
as $$
begin
  if not public.can_moderate_protection_reports() then
    raise exception 'Moderation permission required' using errcode = '42501';
  end if;
  return query
    select e.id, e.report_id, e.target_user_id, r.category,
           e.reason, e.appeal_reason, e.appeal_submitted_at
    from public.protection_enforcement e
    join public.protection_reports r on r.id = e.report_id
    where e.appeal_status = 'submitted'
    order by e.appeal_submitted_at asc;
end;
$$;

create or replace function public.review_protection_appeal(
  p_enforcement_id uuid,
  p_outcome text,
  p_review_reason text
)
returns uuid
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
declare
  v_actor uuid := auth.uid();
  v_target uuid;
  v_status text;
begin
  if v_actor is null then
    raise exception 'Authentication required' using errcode = '28000';
  end if;
  if not public.can_moderate_protection_reports() then
    raise exception 'Moderation permission required' using errcode = '42501';
  end if;
  if p_outcome is null or p_outcome not in ('upheld', 'overturned') then
    raise exception 'Invalid appeal outcome' using errcode = '22023';
  end if;
  if p_review_reason is null or char_length(btrim(p_review_reason)) not between 10 and 2000 then
    raise exception 'Review reason must contain 10 to 2000 characters' using errcode = '22023';
  end if;

  select e.target_user_id, e.appeal_status
    into v_target, v_status
  from public.protection_enforcement e
  where e.id = p_enforcement_id
  for update;

  if not found then
    raise exception 'Appeal record not found' using errcode = 'P0002';
  end if;
  if v_status <> 'submitted' then
    raise exception 'Appeal has already been reviewed or was not submitted' using errcode = '55000';
  end if;

  update public.protection_enforcement
     set appeal_status = 'reviewed',
         appeal_outcome = p_outcome,
         appeal_review_reason = btrim(p_review_reason),
         appeal_reviewed_by = v_actor,
         appeal_reviewed_at = now()
   where id = p_enforcement_id;

  insert into public.notifications(
    user_id, notification_type, title, body, target_type, target_id
  ) values (
    v_target,
    'protection_appeal_reviewed',
    case when p_outcome = 'overturned' then 'Your warning was withdrawn' else 'Your appeal was reviewed' end,
    case when p_outcome = 'overturned'
      then 'Your appeal was accepted. The previous warning has been overturned. Open Freelance Hub to review the decision.'
      else 'Your appeal was reviewed and the original warning remains in effect. Open Freelance Hub to review the decision.'
    end,
    'protection_enforcement',
    p_enforcement_id
  );

  return p_enforcement_id;
end;
$$;

revoke all on function public.list_protection_appeals() from public, anon;
revoke all on function public.review_protection_appeal(uuid, text, text) from public, anon;
grant execute on function public.list_protection_appeals() to authenticated;
grant execute on function public.review_protection_appeal(uuid, text, text) to authenticated;
