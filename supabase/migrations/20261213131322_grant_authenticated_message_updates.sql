-- Allow signed-in conversation participants to issue UPDATE requests.
-- Row-level policies and guard_message_update() continue to restrict which
-- messages and columns can actually be changed.
grant update on table public.messages to authenticated;
