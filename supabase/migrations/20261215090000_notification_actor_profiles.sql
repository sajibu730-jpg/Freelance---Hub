-- Store the account responsible for each user-facing event notification.
alter table public.notifications
  add column if not exists actor_id uuid references auth.users(id) on delete set null;

create or replace function public.set_notification_actor()
returns trigger
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
declare
  v_actor_id uuid;
begin
  if new.actor_id is not null then
    return new;
  end if;

  if new.notification_type = 'new_message' and new.target_type = 'conversation' then
    select m.sender_id into v_actor_id
    from public.messages m
    where m.conversation_id = new.target_id
    order by m.created_at desc, m.id desc
    limit 1;
  elsif new.notification_type = 'proposal_submitted' and new.target_type = 'proposal' then
    select p.freelancer_id into v_actor_id
    from public.proposals p where p.id = new.target_id;
  elsif new.notification_type in ('proposal_accepted', 'proposal_rejected')
        and new.target_type = 'proposal' then
    select j.owner_id into v_actor_id
    from public.proposals p
    join public.jobs j on j.id = p.job_id
    where p.id = new.target_id;
  elsif new.notification_type = 'job_posted' and new.target_type = 'job' then
    select j.owner_id into v_actor_id
    from public.jobs j where j.id = new.target_id;
  elsif new.notification_type like 'contract_%' and new.target_type = 'contract' then
    select case when new.user_id = c.client_id then c.freelancer_id else c.client_id end
      into v_actor_id
    from public.contracts c where c.id = new.target_id;
  elsif new.notification_type = 'review_received' and new.target_type = 'contract' then
    select c.client_id into v_actor_id
    from public.contracts c where c.id = new.target_id;
  elsif new.notification_type in ('submission_approved', 'submission_revision_requested')
        and new.target_type = 'submission' then
    select r.client_id into v_actor_id
    from public.work_submission_client_reviews r
    where r.submission_id = new.target_id
    order by r.created_at desc
    limit 1;
  end if;

  new.actor_id := v_actor_id;
  return new;
end;
$$;

drop trigger if exists trg_set_notification_actor on public.notifications;
create trigger trg_set_notification_actor
before insert on public.notifications
for each row execute function public.set_notification_actor();

revoke all on function public.set_notification_actor() from public, anon, authenticated;
