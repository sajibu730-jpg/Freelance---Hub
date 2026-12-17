-- Keep privileged call handlers outside the exposed public API schema.
-- Public RPCs remain SECURITY INVOKER wrappers for authenticated PostgREST clients.
create schema if not exists private;
revoke all on schema private from public, anon, authenticated;
grant usage on schema private to authenticated;

alter function public.start_in_app_call(uuid,text) set schema private;
alter function public.respond_to_in_app_call(uuid,text) set schema private;
alter function public.end_in_app_call(uuid) set schema private;
alter function public.send_in_app_call_signal(uuid,text,jsonb) set schema private;
alter function public.receive_in_app_call_signals(uuid) set schema private;

revoke all on function private.start_in_app_call(uuid,text) from public, anon;
revoke all on function private.respond_to_in_app_call(uuid,text) from public, anon;
revoke all on function private.end_in_app_call(uuid) from public, anon;
revoke all on function private.send_in_app_call_signal(uuid,text,jsonb) from public, anon;
revoke all on function private.receive_in_app_call_signals(uuid) from public, anon;
grant execute on function private.start_in_app_call(uuid,text) to authenticated;
grant execute on function private.respond_to_in_app_call(uuid,text) to authenticated;
grant execute on function private.end_in_app_call(uuid) to authenticated;
grant execute on function private.send_in_app_call_signal(uuid,text,jsonb) to authenticated;
grant execute on function private.receive_in_app_call_signals(uuid) to authenticated;

create function public.start_in_app_call(p_contract_id uuid, p_media_type text)
returns public.call_sessions
language sql security invoker set search_path = ''
as $$ select private.start_in_app_call(p_contract_id, p_media_type); $$;

create function public.respond_to_in_app_call(p_call_id uuid, p_response text)
returns public.call_sessions
language sql security invoker set search_path = ''
as $$ select private.respond_to_in_app_call(p_call_id, p_response); $$;

create function public.end_in_app_call(p_call_id uuid)
returns public.call_sessions
language sql security invoker set search_path = ''
as $$ select private.end_in_app_call(p_call_id); $$;

create function public.send_in_app_call_signal(
  p_call_id uuid, p_signal_kind text, p_payload jsonb
) returns uuid
language sql security invoker set search_path = ''
as $$ select private.send_in_app_call_signal(p_call_id, p_signal_kind, p_payload); $$;

create function public.receive_in_app_call_signals(p_call_id uuid)
returns setof public.call_signals
language sql security invoker set search_path = ''
as $$ select * from private.receive_in_app_call_signals(p_call_id); $$;

revoke all on function public.start_in_app_call(uuid,text) from public, anon;
revoke all on function public.respond_to_in_app_call(uuid,text) from public, anon;
revoke all on function public.end_in_app_call(uuid) from public, anon;
revoke all on function public.send_in_app_call_signal(uuid,text,jsonb) from public, anon;
revoke all on function public.receive_in_app_call_signals(uuid) from public, anon;
grant execute on function public.start_in_app_call(uuid,text) to authenticated;
grant execute on function public.respond_to_in_app_call(uuid,text) to authenticated;
grant execute on function public.end_in_app_call(uuid) to authenticated;
grant execute on function public.send_in_app_call_signal(uuid,text,jsonb) to authenticated;
grant execute on function public.receive_in_app_call_signals(uuid) to authenticated;
