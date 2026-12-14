drop function if exists public.list_my_conversations(integer);

create function public.list_my_conversations(p_limit integer default 50)
returns table(
  id uuid,
  job_id uuid,
  participant_id uuid,
  participant_name text,
  participant_photo_path text,
  last_message text,
  last_message_at timestamptz,
  unread_count integer,
  message_count integer
)
language sql
stable
security definer
set search_path to ''
as $function$
  select
    c.id,
    c.job_id,
    case when c.client_id = (select auth.uid()) then c.freelancer_id else c.client_id end,
    coalesce(p.display_name, ''),
    p.photo_url,
    coalesce(latest.body, ''),
    coalesce(latest.created_at, c.updated_at),
    coalesce(unread.total, 0)::integer,
    coalesce(total_messages.total, 0)::integer
  from public.conversations c
  left join public.profiles p
    on p.id = case when c.client_id = (select auth.uid()) then c.freelancer_id else c.client_id end
  left join lateral (
    select m.body, m.created_at
    from public.messages m
    where m.conversation_id = c.id
      and m.deleted_at is null
    order by m.created_at desc
    limit 1
  ) latest on true
  left join lateral (
    select count(*) as total
    from public.messages m
    where m.conversation_id = c.id
      and m.sender_id <> (select auth.uid())
      and m.read_at is null
      and m.deleted_at is null
  ) unread on true
  left join lateral (
    select count(*) as total
    from public.messages m
    where m.conversation_id = c.id
      and m.deleted_at is null
  ) total_messages on true
  where (select auth.uid()) is not null
    and (c.client_id = (select auth.uid()) or c.freelancer_id = (select auth.uid()))
  order by coalesce(latest.created_at, c.updated_at) desc
  limit greatest(1, least(coalesce(p_limit, 50), 50));
$function$;

revoke all on function public.list_my_conversations(integer) from public;
grant execute on function public.list_my_conversations(integer) to authenticated;
