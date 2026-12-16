-- Include enough authorized conversation metadata for search results to open
-- conversations that are not present in the first paginated Inbox response.
drop function if exists public.search_my_inbox_messages(text, integer);

create function public.search_my_inbox_messages(
  p_query text,
  p_limit integer default 100
)
returns table (
  message_id uuid,
  conversation_id uuid,
  sender_id uuid,
  body text,
  created_at timestamptz,
  job_id uuid,
  client_id uuid,
  freelancer_id uuid,
  participant_name text,
  participant_photo_path text
)
language sql
stable
security definer
set search_path = ''
as $function$
  select
    m.id,
    m.conversation_id,
    m.sender_id,
    m.body,
    m.created_at,
    c.job_id,
    c.client_id,
    c.freelancer_id,
    coalesce(p.display_name, ''),
    p.photo_url
  from public.messages m
  join public.conversations c on c.id = m.conversation_id
  left join public.profiles p
    on p.id = case when c.client_id = (select auth.uid()) then c.freelancer_id else c.client_id end
  where (select auth.uid()) is not null
    and (select auth.uid()) in (c.client_id, c.freelancer_id)
    and m.deleted_at is null
    and nullif(btrim(p_query), '') is not null
    and length(btrim(p_query)) >= 2
    and position(lower(btrim(p_query)) in lower(coalesce(m.body, ''))) > 0
  order by m.created_at desc, m.id desc
  limit greatest(1, least(coalesce(p_limit, 100), 100));
$function$;

revoke all on function public.search_my_inbox_messages(text, integer) from public, anon;
grant execute on function public.search_my_inbox_messages(text, integer) to authenticated;
notify pgrst, 'reload schema';
