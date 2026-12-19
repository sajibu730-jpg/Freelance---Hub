-- Only unanswered calls create a notification, after the server marks them missed.
-- Accepted/rejected/cancelled calls never produce a missed-call notification.
create or replace function private.create_missed_call_notification()
returns trigger
language plpgsql
security definer
set search_path = ''
as $body$
declare
  v_caller_name text;
begin
  if old.status is distinct from 'ringing'
     or new.status is distinct from 'missed'
     or new.accepted_at is not null then
    return new;
  end if;

  select nullif(btrim(p.display_name),'')
    into v_caller_name
    from public.profiles p
   where p.id = new.caller_id;
  v_caller_name := coalesce(v_caller_name, 'A contract participant');

  insert into public.notifications(
    user_id, notification_type, title, body, target_type, target_id, actor_id
  ) values (
    new.recipient_id,
    'missed_call',
    'Missed ' || new.media_type || ' call',
    'You missed a call from ' || v_caller_name || '.',
    'call',
    new.id,
    new.caller_id
  );
  return new;
end;
$body$;

drop trigger if exists trg_notify_incoming_call on public.call_sessions;
drop function if exists private.create_call_invitation_notification();

drop trigger if exists trg_notify_missed_call on public.call_sessions;
create trigger trg_notify_missed_call
after update of status on public.call_sessions
for each row
when (old.status is distinct from new.status)
execute function private.create_missed_call_notification();

revoke all on function private.create_missed_call_notification() from public, anon, authenticated;
