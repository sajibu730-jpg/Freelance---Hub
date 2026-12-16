-- Per-user inbox preferences. A member can only change preferences for conversations they participate in.
create table if not exists public.conversation_user_preferences (
  conversation_id uuid not null references public.conversations(id) on delete cascade,
  user_id uuid not null references auth.users(id) on delete cascade,
  is_favorite boolean not null default false,
  manually_unread boolean not null default false,
  updated_at timestamptz not null default now(),
  primary key (conversation_id, user_id)
);

alter table public.conversation_user_preferences enable row level security;

drop policy if exists conversation_user_preferences_select_own on public.conversation_user_preferences;
create policy conversation_user_preferences_select_own
on public.conversation_user_preferences for select to authenticated
using (user_id = (select auth.uid()));

drop policy if exists conversation_user_preferences_insert_own on public.conversation_user_preferences;
create policy conversation_user_preferences_insert_own
on public.conversation_user_preferences for insert to authenticated
with check (
  user_id = (select auth.uid())
  and exists (
    select 1 from public.conversations c
    where c.id = conversation_id
      and (select auth.uid()) in (c.client_id, c.freelancer_id)
  )
);

drop policy if exists conversation_user_preferences_update_own on public.conversation_user_preferences;
create policy conversation_user_preferences_update_own
on public.conversation_user_preferences for update to authenticated
using (user_id = (select auth.uid()))
with check (
  user_id = (select auth.uid())
  and exists (
    select 1 from public.conversations c
    where c.id = conversation_id
      and (select auth.uid()) in (c.client_id, c.freelancer_id)
  )
);

create or replace function public.set_my_conversation_preference(
  p_conversation_id uuid,
  p_is_favorite boolean default null,
  p_manually_unread boolean default null
)
returns void
language plpgsql
security definer
set search_path = ''
as $function$
begin
  if (select auth.uid()) is null then
    raise exception 'Authentication required';
  end if;
  if not exists (
    select 1 from public.conversations c
    where c.id = p_conversation_id
      and (select auth.uid()) in (c.client_id, c.freelancer_id)
  ) then
    raise exception 'Conversation not found';
  end if;
  insert into public.conversation_user_preferences
    (conversation_id, user_id, is_favorite, manually_unread)
  values
    (p_conversation_id, (select auth.uid()), coalesce(p_is_favorite, false), coalesce(p_manually_unread, false))
  on conflict (conversation_id, user_id) do update
  set is_favorite = coalesce(p_is_favorite, public.conversation_user_preferences.is_favorite),
      manually_unread = coalesce(p_manually_unread, public.conversation_user_preferences.manually_unread),
      updated_at = now();
end;
$function$;

create or replace function public.list_my_conversation_preferences()
returns table (conversation_id uuid, is_favorite boolean, manually_unread boolean)
language sql
stable
security definer
set search_path = ''
as $function$
  select p.conversation_id, p.is_favorite, p.manually_unread
  from public.conversation_user_preferences p
  join public.conversations c on c.id = p.conversation_id
  where p.user_id = (select auth.uid())
    and (select auth.uid()) in (c.client_id, c.freelancer_id);
$function$;

revoke all on function public.set_my_conversation_preference(uuid, boolean, boolean) from public, anon;
revoke all on function public.list_my_conversation_preferences() from public, anon;
grant execute on function public.set_my_conversation_preference(uuid, boolean, boolean) to authenticated;
grant execute on function public.list_my_conversation_preferences() to authenticated;
notify pgrst, 'reload schema';
