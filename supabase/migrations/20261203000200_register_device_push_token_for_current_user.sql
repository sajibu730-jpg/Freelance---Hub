-- Register the current authenticated user's FCM token.
-- This safely reassigns a device token when the same device signs into another account.
create or replace function public.register_device_push_token(
  p_fcm_token text,
  p_platform text default 'android',
  p_device_label text default null
)
returns void
language plpgsql
security definer
set search_path = pg_catalog, public, auth
as $$
declare
  v_user_id uuid := auth.uid();
begin
  if v_user_id is null then
    raise exception 'Authentication required';
  end if;
  if p_fcm_token is null or length(trim(p_fcm_token)) < 20 or length(p_fcm_token) > 4096 then
    raise exception 'Invalid FCM token';
  end if;
  if p_platform is distinct from 'android' then
    raise exception 'Unsupported push platform';
  end if;

  insert into public.device_push_tokens (
    user_id, fcm_token, platform, device_label, is_active, updated_at, last_seen_at
  )
  values (
    v_user_id, p_fcm_token, p_platform, left(p_device_label, 120), true, now(), now()
  )
  on conflict (fcm_token) do update
  set user_id = excluded.user_id,
      platform = excluded.platform,
      device_label = excluded.device_label,
      is_active = true,
      updated_at = now(),
      last_seen_at = now();
end;
$$;

revoke all on function public.register_device_push_token(text, text, text) from public;
revoke all on function public.register_device_push_token(text, text, text) from anon;
grant execute on function public.register_device_push_token(text, text, text) to authenticated;
