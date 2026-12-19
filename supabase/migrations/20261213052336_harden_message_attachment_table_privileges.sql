revoke all on table public.message_attachments from anon, authenticated, public;
grant select, insert on table public.message_attachments to authenticated;
