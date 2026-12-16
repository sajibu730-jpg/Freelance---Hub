-- Per-user conversation archive state. Existing favorite/unread preferences remain unchanged.
alter table public.conversation_user_preferences
  add column if not exists is_archived boolean not null default false;

create or replace function public.set_my_conversation_archived(
  p_conversation_id uuid,
  p_is_archived boolean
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
    (conversation_id, user_id, is_archived)
  values (p_conversation_id, (select auth.uid()), p_is_archived)
  on conflict (conversation_id, user_id) do update
    set is_archived = excluded.is_archived, updated_at = now();
end;
$function$;

create or replace function public.list_my_archived_conversations()
returns table (conversation_id uuid)
language sql
stable
security definer
set search_path = ''
as $function$
  select p.conversation_id
  from public.conversation_user_preferences p
  join public.conversations c on c.id = p.conversation_id
  where p.user_id = (select auth.uid())
    and p.is_archived
    and (select auth.uid()) in (c.client_id, c.freelancer_id);
$function$;

revoke all on function public.set_my_conversation_archived(uuid, boolean) from public, anon;
revoke all on function public.list_my_archived_conversations() from public, anon;
grant execute on function public.set_my_conversation_archived(uuid, boolean) to authenticated;
grant execute on function public.list_my_archived_conversations() to authenticated;
notify pgrst, 'reload schema';
