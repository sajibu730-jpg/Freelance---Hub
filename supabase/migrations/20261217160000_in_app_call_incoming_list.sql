-- Expire stale ringing invitations using database time, not the device clock.
create or replace function private.list_my_incoming_calls()
returns setof public.call_sessions
language plpgsql security definer set search_path = ''
as $body$
declare v_user uuid := auth.uid();
begin
  if v_user is null then raise exception 'Authentication required' using errcode='28000'; end if;

  update public.call_sessions
     set status='missed', ended_at=now()
   where recipient_id=v_user
     and status='ringing'
     and expires_at <= now();

  return query
    select s.* from public.call_sessions s
     where s.recipient_id=v_user
       and s.status='ringing'
       and s.expires_at > now()
     order by s.created_at desc
     limit 10;
end;
$body$;

create function public.list_my_incoming_calls()
returns setof public.call_sessions
language sql security invoker set search_path = ''
as $body$
  select * from private.list_my_incoming_calls();
$body$;

revoke all on function private.list_my_incoming_calls() from public, anon;
grant execute on function private.list_my_incoming_calls() to authenticated;
revoke all on function public.list_my_incoming_calls() from public, anon;
grant execute on function public.list_my_incoming_calls() to authenticated;
