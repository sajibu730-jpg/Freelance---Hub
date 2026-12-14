-- Permit a sender to edit their own message while retaining sender-only soft deletion.
-- The previous trigger rejected every UPDATE that was not a soft-delete operation.
create or replace function public.protect_message_soft_delete()
returns trigger
language plpgsql
security definer
set search_path to 'pg_catalog', 'public'
as $function$
begin
  if auth.uid() is distinct from old.sender_id
     or old.deleted_at is not null
     or new.conversation_id is distinct from old.conversation_id
     or new.sender_id is distinct from old.sender_id
     or new.created_at is distinct from old.created_at
     or new.reply_to_message_id is distinct from old.reply_to_message_id
     or new.read_at is distinct from old.read_at then
    raise exception 'Only the sender can change their own message';
  end if;

  -- Editing: body changes, but deletion state remains unchanged.
  if new.body is distinct from old.body
     and new.deleted_at is not distinct from old.deleted_at then
    return new;
  end if;

  -- Soft deletion: only deleted_at changes; message content remains intact.
  if new.deleted_at is distinct from old.deleted_at
     and new.deleted_at is not null
     and new.body is not distinct from old.body then
    return new;
  end if;

  raise exception 'Unsupported message update';
end;
$function$;
