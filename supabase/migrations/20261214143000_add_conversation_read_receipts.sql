create or replace function public.mark_conversation_messages_read(p_conversation_id uuid)
returns integer
language plpgsql
security definer
set search_path to ''
as $function$
declare
  affected_count integer;
begin
  if (select auth.uid()) is null then
    raise exception 'Authentication required';
  end if;

  if not exists (
    select 1
    from public.conversations c
    where c.id = p_conversation_id
      and ((select auth.uid()) = c.client_id or (select auth.uid()) = c.freelancer_id)
  ) then
    raise exception 'Conversation not found';
  end if;

  update public.messages m
  set read_at = now()
  where m.conversation_id = p_conversation_id
    and m.sender_id <> (select auth.uid())
    and m.read_at is null
    and m.deleted_at is null;

  get diagnostics affected_count = row_count;
  return affected_count;
end;
$function$;

revoke all on function public.mark_conversation_messages_read(uuid) from public;
grant execute on function public.mark_conversation_messages_read(uuid) to authenticated;