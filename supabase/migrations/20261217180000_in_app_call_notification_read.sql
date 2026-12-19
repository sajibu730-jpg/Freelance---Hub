-- Mark an incoming call's notification read without exposing notification writes.
create function private.mark_call_notification_read(p_call_id uuid)
returns void
language plpgsql security definer set search_path = ''
as $body$
declare v_user uuid := auth.uid();
begin
  if v_user is null then raise exception 'Authentication required' using errcode='28000'; end if;
  update public.notifications
     set is_read=true
   where user_id=v_user
     and target_type='call'
     and target_id=p_call_id;
end;
$body$;

create function public.mark_call_notification_read(p_call_id uuid)
returns void
language sql security invoker set search_path = ''
as $body$
  select private.mark_call_notification_read(p_call_id);
$body$;

revoke all on function private.mark_call_notification_read(uuid) from public, anon;
grant execute on function private.mark_call_notification_read(uuid) to authenticated;
revoke all on function public.mark_call_notification_read(uuid) from public, anon;
grant execute on function public.mark_call_notification_read(uuid) to authenticated;
