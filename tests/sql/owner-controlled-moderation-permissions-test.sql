-- Isolated PostgreSQL test for Owner-controlled moderation permissions.
-- Run only against a disposable database. No production data is used.
\set ON_ERROR_STOP on

do $roles$
begin
  if not exists (select 1 from pg_roles where rolname = 'authenticated') then
    create role authenticated nologin;
  end if;
  if not exists (select 1 from pg_roles where rolname = 'anon') then
    create role anon nologin;
  end if;
end $roles$;
create schema auth;
create table auth.users(id uuid primary key, email text);
create or replace function auth.uid()
returns uuid
language sql
stable
as $$
  select nullif(current_setting('request.jwt.claim.sub', true), '')::uuid;
$$;

create table public.app_admins(
  user_id uuid not null,
  role text not null default 'owner',
  is_active boolean not null default true
);

\i supabase/migrations/20261206130000_owner_controlled_moderation_permissions.sql

insert into auth.users(id) values
('10000000-0000-0000-0000-000000000001'),
('10000000-0000-0000-0000-000000000002'),
('10000000-0000-0000-0000-000000000003'),
('10000000-0000-0000-0000-000000000004'),
('10000000-0000-0000-0000-000000000005');

insert into public.app_admins(user_id,role,is_active) values
('10000000-0000-0000-0000-000000000001','owner',true),
('10000000-0000-0000-0000-000000000002','admin',true),
('10000000-0000-0000-0000-000000000003','admin',false),
('10000000-0000-0000-0000-000000000004','owner',false),
('10000000-0000-0000-0000-000000000005','user',true);

-- Owner can moderate without an extra grant.
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000001',false);
do $$
begin
  if public.can_moderate_protection_reports() is distinct from true then
    raise exception 'active Owner must have moderation authority';
  end if;
end $$;

-- Active Admin starts without moderation authority.
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000002',false);
do $$
begin
  if public.can_moderate_protection_reports() is distinct from false then
    raise exception 'Admin must not moderate before Owner grant';
  end if;
end $$;

-- Ordinary user cannot grant permission.
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000005',false);
do $$
begin
  begin
    perform public.set_admin_moderation_permission(
      '10000000-0000-0000-0000-000000000002', true
    );
    raise exception 'ordinary user unexpectedly granted moderation';
  exception when insufficient_privilege then
    null;
  end;
end $$;

-- Active Owner grants moderation permission to an active Admin.
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000001',false);
select public.set_admin_moderation_permission(
  '10000000-0000-0000-0000-000000000002', true
);
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000002',false);
do $block$
begin
  if public.can_moderate_protection_reports() is distinct from true then
    raise exception 'Owner-granted active Admin must be allowed to moderate';
  end if;
end $block$;

-- Admin can use the moderation capability but cannot enumerate the Owner's
-- permission ledger; the Owner receives a safe list for the Dashboard UI.
do $block$
begin
  begin
    perform * from public.list_admin_moderation_permissions();
    raise exception 'Admin unexpectedly listed Owner moderation permissions';
  exception when insufficient_privilege then null;
  end;
end $block$;
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000001',false);
do $block$
begin
  if (select count(*) from public.list_admin_moderation_permissions()
      where admin_user_id='10000000-0000-0000-0000-000000000002'
        and moderation_enabled) <> 1 then
    raise exception 'Owner permission list did not show the active Admin grant';
  end if;
end $block$;


-- Repeating grant is idempotent: only one active grant row remains.
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000001',false);
select public.set_admin_moderation_permission(
  '10000000-0000-0000-0000-000000000002', true
);
do $$
begin
  if (select count(*) from public.app_admin_permissions
      where admin_user_id='10000000-0000-0000-0000-000000000002'
        and permission_key='moderation' and revoked_at is null) <> 1 then
    raise exception 'repeated grant created duplicate active permission';
  end if;
end $$;

-- Owner revokes; Admin loses authority immediately.
select public.set_admin_moderation_permission(
  '10000000-0000-0000-0000-000000000002', false
);
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000002',false);
do $$
begin
  if public.can_moderate_protection_reports() is distinct from false then
    raise exception 'revoked Admin retained moderation authority';
  end if;
end $$;

-- Inactive Admin, inactive Owner, ordinary user, and Owner-as-target are rejected.
select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000001',false);
do $$
begin
  begin
    perform public.set_admin_moderation_permission('10000000-0000-0000-0000-000000000003',true);
    raise exception 'inactive Admin target unexpectedly accepted';
  exception when invalid_parameter_value then null;
  end;
  begin
    perform public.set_admin_moderation_permission('10000000-0000-0000-0000-000000000004',true);
    raise exception 'inactive Owner target unexpectedly accepted';
  exception when invalid_parameter_value then null;
  end;
  begin
    perform public.set_admin_moderation_permission('10000000-0000-0000-0000-000000000001',true);
    raise exception 'Owner target unexpectedly accepted';
  exception when invalid_parameter_value then null;
  end;
end $$;

select set_config('request.jwt.claim.sub','10000000-0000-0000-0000-000000000004',false);
do $$
begin
  if public.can_moderate_protection_reports() is distinct from false then
    raise exception 'inactive Owner must not moderate';
  end if;
  begin
    perform public.set_admin_moderation_permission('10000000-0000-0000-0000-000000000002',true);
    raise exception 'inactive Owner unexpectedly managed permissions';
  exception when insufficient_privilege then null;
  end;
end $$;

-- Authenticated users cannot directly read or write the permission ledger.
set role authenticated;
do $$
begin
  begin
    perform 1 from public.app_admin_permissions;
    raise exception 'authenticated user unexpectedly read permission ledger';
  exception when insufficient_privilege then null;
  end;
  begin
    insert into public.app_admin_permissions(admin_user_id,permission_key,granted_by)
    values ('10000000-0000-0000-0000-000000000002','moderation','10000000-0000-0000-0000-000000000001');
    raise exception 'authenticated user unexpectedly wrote permission ledger';
  exception when insufficient_privilege then null;
  end;
end $$;
reset role;

select 'PASS: Owner grant/revoke, active Admin gate, idempotency, and private permission ledger' as result;
