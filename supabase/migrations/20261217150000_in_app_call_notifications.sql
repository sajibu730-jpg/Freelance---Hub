-- Create an in-app notification for each incoming call invitation.
-- The existing notifications webhook/FCM pipeline can deliver this to registered devices.
create or replace function private.create_call_invitation_notification()
returns trigger
language plpgsql
security definer
set search_path = ''
as $body$
begin
  insert into public.notifications(
    user_id, notification_type, title, body, target_type, target_id
  ) values (
    new.recipient_id,
    'incoming_call',
    'Incoming ' || new.media_type || ' call',
    'A Freelance Hub contract participant is calling you.',
    'call',
    new.id
  );
  return new;
end;
$body$;

drop trigger if exists trg_notify_incoming_call on public.call_sessions;
create trigger trg_notify_incoming_call
after insert on public.call_sessions
for each row execute function private.create_call_invitation_notification();

revoke all on function private.create_call_invitation_notification() from public, anon, authenticated;
