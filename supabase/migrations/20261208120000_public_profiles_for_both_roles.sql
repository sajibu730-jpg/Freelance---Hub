-- Authenticated public profile lookup for both Client and Freelancer accounts.
-- Returns only profile fields intended for public display; never email or phone.
create or replace function public.get_public_profile(p_profile_id uuid)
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

    if p_profile_id = (select auth.uid()) then
        raise exception 'USE_OWN_PROFILE_SCREEN';
    end if;

    select jsonb_build_object(
        'id', p.id,
        'display_name', p.display_name,
        'photo_url', p.photo_url,
        'cover_photo_url', p.cover_photo_url,
        'country', p.country,
        'bio', p.bio,
        'capabilities', p.capabilities,
        'skills', p.skills
    )
    into result
    from public.profiles p
    where p.id = p_profile_id
      and p.display_name is not null
      and btrim(p.display_name) <> '';

    if result is null then
        raise exception 'PUBLIC_PROFILE_NOT_FOUND';
    end if;

    return result;
end;
$function$;

revoke all on function public.get_public_profile(uuid) from public, anon;
grant execute on function public.get_public_profile(uuid) to authenticated;

comment on function public.get_public_profile(uuid) is
    'Authenticated lookup for another account profile. Exposes display name, photos, country, bio, capabilities and skills only; never email or mobile.';
notify pgrst, 'reload schema';
