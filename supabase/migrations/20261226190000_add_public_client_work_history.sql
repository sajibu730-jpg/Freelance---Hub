-- Public, authenticated-only client work history. Exposes only safe project title/status.
create or replace function public.get_public_client_work_history(p_client_id uuid)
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

revoke all on function public.get_public_client_work_history(uuid) from public, anon;
grant execute on function public.get_public_client_work_history(uuid) to authenticated;

comment on function public.get_public_client_work_history(uuid) is
    'Returns only active/completed job titles and statuses for the requested client profile. Never returns contract, freelancer, or client identifiers or private contact details.';

notify pgrst, 'reload schema';
