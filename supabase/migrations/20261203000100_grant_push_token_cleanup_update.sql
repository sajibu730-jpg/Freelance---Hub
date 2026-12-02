-- Keep service-role token cleanup narrowly scoped to lifecycle columns.
grant update (is_active, updated_at, last_seen_at)
on table public.device_push_tokens
to service_role;
