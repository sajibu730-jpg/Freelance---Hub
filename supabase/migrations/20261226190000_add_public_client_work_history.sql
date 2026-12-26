-- Public, authenticated-only client work history.
-- The privileged implementation stays in a non-exposed schema; the public RPC
-- is SECURITY INVOKER and returns only public project title/status fields.
create schema if not exists freelance_hub_private;
revoke all on schema freelance_hub_private from public, anon;
grant usage on schema freelance_hub_private to authenticated;

create or replace function freelance_hub_private.get_public_client_work_history(p_client_id uuid)
returns jsonb
language plpgsql
stable
security definer
set search_path = ''
as $function$
declare
    result jsonb;
begin
    if (select auth.uid()) is null then
        raise exception 'AUTHENTICATION_REQUIRED';
    end if;

    select coalesce(
        jsonb_agg(
            jsonb_build_object(
                'title', coalesce(j.title, 'Freelance project'),
                'status', c.status
            )
            order by c.updated_at desc, c.id desc
        ),
        '[]'::jsonb
    )
    into result
    from public.contracts c
    left join public.jobs j on j.id = c.job_id
    where c.client_id = p_client_id
      and c.status in ('active', 'completed');

    return result;
end;
$function$;

revoke all on function freelance_hub_private.get_public_client_work_history(uuid) from public, anon;
grant execute on function freelance_hub_private.get_public_client_work_history(uuid) to authenticated;

create or replace function public.get_public_client_work_history(p_client_id uuid)
returns jsonb
language sql
stable
security invoker
set search_path = ''
as $function$
    select freelance_hub_private.get_public_client_work_history(p_client_id);
$function$;

revoke all on function public.get_public_client_work_history(uuid) from public, anon;
grant execute on function public.get_public_client_work_history(uuid) to authenticated;

comment on function public.get_public_client_work_history(uuid) is
    'Authenticated public RPC. The non-exposed SECURITY DEFINER helper returns only active/completed project titles and statuses for the requested client; no identifiers or private contact details.';

notify pgrst, 'reload schema';
