-- Create an incoming-call notification with the caller's profile identity.
-- The existing notifications webhook/FCM pipeline can deliver this to registered devices.
create or replace function private.create_call_invitation_notification()
returns trigger
language plpgsql
security definer
set search_path = ''
as $body$
declare
  v_caller_name text;
begin
  select nullif(btrim(p.display_name),'')
    into v_caller_name
    from public.profiles p
   where p.id = new.caller_id;
  v_caller_name := coalesce(v_caller_name, 'A contract participant');

  insert into public.notifications(
    user_id, notification_type, title, body, target_type, target_id, actor_id
  ) values (
    new.recipient_id,
    'incoming_call',
    'Incoming ' || new.media_type || ' call',
    v_caller_name || ' is calling you.',
    'call',
    new.id,
    new.caller_id
  );
  return new;
end;
$body$;

drop trigger if exists trg_notify_incoming_call on public.call_sessions;
create trigger trg_notify_incoming_call
after insert on public.call_sessions
for each row execute function private.create_call_invitation_notification();

revoke all on function private.create_call_invitation_notification() from public, anon, authenticated;
