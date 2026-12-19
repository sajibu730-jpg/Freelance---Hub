-- Welcome notification after the mandatory signup flow is completed.
-- Existing accounts backfilled by the signup tracking migration are not retroactively notified.
create or replace function public.create_completed_signup_welcome_notification()
returns trigger
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
begin
  if old.signup_completed_at is null
     and new.signup_completed_at is not null
     and not exists (
       select 1
       from public.notifications n
       where n.user_id = new.id
         and n.notification_type = 'welcome'
     ) then
    insert into public.notifications (
      user_id, notification_type, title, body, target_type, target_id
    )
    values (
      new.id,
      'welcome',
      'Welcome to Freelance Hub',
      'Your account is ready. Welcome to Freelance Hub!',
      'account',
      new.id
    );
  end if;

  return new;
end;
$$;

drop trigger if exists trg_completed_signup_welcome_notification on public.profiles;
create trigger trg_completed_signup_welcome_notification
after update of signup_completed_at on public.profiles
for each row
execute function public.create_completed_signup_welcome_notification();

revoke all on function public.create_completed_signup_welcome_notification()
from public, anon, authenticated;
