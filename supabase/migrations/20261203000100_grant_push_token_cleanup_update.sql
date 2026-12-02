-- Allow the trusted push Edge Function (service_role) to deactivate invalid FCM tokens.
-- Keep the permission column-scoped; authenticated users retain only their own-row policy.
grant update (is_active, updated_at, last_seen_at)
on table public.device_push_tokens
to service_role;
