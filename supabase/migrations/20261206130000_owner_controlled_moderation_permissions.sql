-- Owner-controlled moderation permission grants.
-- Draft migration for PR review only; do not apply to production without approval.

create schema if not exists private;
revoke all on schema private from public, anon, authenticated;

create table if not exists public.app_admin_permissions (
  id uuid primary key default gen_random_uuid(),
  admin_user_id uuid not null references auth.users(id) on delete restrict,
  permission_key text not null check (permission_key = 'moderation'),
  granted_by uuid not null references auth.users(id) on delete restrict,
  granted_at timestamptz not null default now(),
  revoked_by uuid null references auth.users(id) on delete restrict,
  revoked_at timestamptz null,
  created_at timestamptz not null default now(),
  constraint app_admin_permissions_revocation_pair_check
    check ((revoked_by is null) = (revoked_at is null))
);

create unique index if not exists app_admin_permissions_one_active_grant
  on public.app_admin_permissions(admin_user_id, permission_key)
  where revoked_at is null;

create index if not exists app_admin_permissions_admin_history
  on public.app_admin_permissions(admin_user_id, granted_at desc);

alter table public.app_admin_permissions enable row level security;
revoke all on table public.app_admin_permissions from public, anon, authenticated;

-- Owner-only RPC. Every call checks the current database role record;
-- no user-editable JWT/user_metadata claims are used for authorization.
create or replace function public.set_admin_moderation_permission(
  p_admin_user_id uuid,
  p_enabled boolean
)
returns jsonb
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
declare
  v_actor uuid := auth.uid();
  v_target_role text;
  v_actor_is_owner boolean;
  v_permission_id uuid;
begin
  if v_actor is null then
    raise exception 'Authentication required' using errcode = '28000';
  end if;
  if p_admin_user_id is null or p_enabled is null then
    raise exception 'Admin user and permission state are required' using errcode = '22004';
  end if;

  select exists (
    select 1 from public.app_admins a
    where a.user_id = v_actor and a.is_active = true and a.role = 'owner'
  ) into v_actor_is_owner;

  if not v_actor_is_owner then
    raise exception 'Only an active Owner can manage moderation permissions' using errcode = '42501';
  end if;

  if p_admin_user_id = v_actor then
    raise exception 'Owner permission is inherent and cannot be changed here' using errcode = '22023';
  end if;

  perform pg_advisory_xact_lock(hashtextextended(p_admin_user_id::text, 0));

  select a.role into v_target_role
  from public.app_admins a
  where a.user_id = p_admin_user_id and a.is_active = true
  order by case when a.role = 'owner' then 0 else 1 end
  limit 1;

  if v_target_role is distinct from 'admin' then
    raise exception 'Target must be an active Admin account' using errcode = '22023';
  end if;

  if p_enabled then
    select p.id into v_permission_id
    from public.app_admin_permissions p
    where p.admin_user_id = p_admin_user_id
      and p.permission_key = 'moderation'
      and p.revoked_at is null
    limit 1;

    if v_permission_id is null then
      insert into public.app_admin_permissions(admin_user_id, permission_key, granted_by)
      values (p_admin_user_id, 'moderation', v_actor)
      returning id into v_permission_id;
    end if;
  else
    update public.app_admin_permissions p
       set revoked_by = v_actor,
           revoked_at = now()
     where p.admin_user_id = p_admin_user_id
       and p.permission_key = 'moderation'
       and p.revoked_at is null
    returning p.id into v_permission_id;
  end if;

  return jsonb_build_object(
    'admin_user_id', p_admin_user_id,
    'permission', 'moderation',
    'enabled', p_enabled,
    'permission_record_id', v_permission_id
  );
end;
$$;

revoke all on function public.set_admin_moderation_permission(uuid, boolean) from public, anon;
grant execute on function public.set_admin_moderation_permission(uuid, boolean) to authenticated;

-- Read-only capability check for the authenticated app/dashboard UI.
-- The final moderation decision RPC must repeat this check server-side.
create or replace function public.can_moderate_protection_reports()
returns boolean
language sql
stable
security definer
set search_path = pg_catalog, public
as $$
  select exists (
    select 1
    from public.app_admins a
    where a.user_id = auth.uid()
      and a.is_active = true
      and (
        a.role = 'owner'
        or (
          a.role = 'admin'
          and exists (
            select 1
            from public.app_admin_permissions p
            where p.admin_user_id = a.user_id
              and p.permission_key = 'moderation'
              and p.revoked_at is null
          )
        )
      )
  );
$$;

revoke all on function public.can_moderate_protection_reports() from public, anon;
grant execute on function public.can_moderate_protection_reports() to authenticated;


-- Owner-only list for the Dashboard permission manager. The permission ledger
-- itself remains private; callers receive only active Admin identities and
-- the current moderation grant state.
create or replace function public.list_admin_moderation_permissions()
returns table (
  admin_user_id uuid,
  admin_email text,
  moderation_enabled boolean,
  granted_at timestamptz
)
language plpgsql
stable
security definer
set search_path = pg_catalog, public
as $$
declare
  v_actor uuid := auth.uid();
begin
  if v_actor is null then
    raise exception 'Authentication required' using errcode = '28000';
  end if;
  if not exists (
    select 1 from public.app_admins a
    where a.user_id = v_actor and a.is_active = true and a.role = 'owner'
  ) then
    raise exception 'Only an active Owner can view Admin moderation permissions' using errcode = '42501';
  end if;

  return query
    select a.user_id, u.email::text,
           (p.id is not null), p.granted_at
    from public.app_admins a
    join auth.users u on u.id = a.user_id
    left join lateral (
      select ap.id, ap.granted_at
      from public.app_admin_permissions ap
      where ap.admin_user_id = a.user_id
        and ap.permission_key = 'moderation'
        and ap.revoked_at is null
      order by ap.granted_at desc
      limit 1
    ) p on true
    where a.role = 'admin' and a.is_active = true
    order by coalesce(u.email, a.user_id::text);
end;
$$;

revoke all on function public.list_admin_moderation_permissions() from public, anon;
grant execute on function public.list_admin_moderation_permissions() to authenticated;
