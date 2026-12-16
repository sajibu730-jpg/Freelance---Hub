-- Server-side anti-circumvention signals. Draft only; do not apply to Production without Owner approval.
-- Stores signal metadata only; never copies message text into the event table.
create table if not exists public.anti_circumvention_events (
  id uuid primary key default gen_random_uuid(),
  message_id uuid not null unique references public.messages(id) on delete cascade,
  conversation_id uuid not null references public.conversations(id) on delete cascade,
  sender_id uuid not null references auth.users(id) on delete restrict,
  signal_codes text[] not null check (cardinality(signal_codes) > 0),
  severity text not null check (severity in ('reminder', 'review_suggested')),
  detector_version text not null default 'sql-v1',
  detected_at timestamptz not null default now()
);
create index if not exists anti_circumvention_events_detected_idx
  on public.anti_circumvention_events(detected_at desc);
create index if not exists anti_circumvention_events_sender_idx
  on public.anti_circumvention_events(sender_id, detected_at desc);

alter table public.anti_circumvention_events enable row level security;
revoke all on public.anti_circumvention_events from public, anon, authenticated;
grant select on public.anti_circumvention_events to authenticated;
drop policy if exists anti_circumvention_events_moderator_read on public.anti_circumvention_events;
create policy anti_circumvention_events_moderator_read
  on public.anti_circumvention_events for select to authenticated
  using (public.can_moderate_protection_reports());

create or replace function public.detect_anti_circumvention_message()
returns trigger
language plpgsql
security definer
set search_path = pg_catalog, public
as $$
declare
  v_text text := lower(coalesce(new.body, ''));
  v_codes text[] := array[]::text[];
  v_severity text := 'reminder';
begin
  if new.deleted_at is not null or length(btrim(v_text)) = 0 then
    delete from public.anti_circumvention_events where message_id = new.id;
    return new;
  end if;

  if v_text ~ '[a-z0-9._%+-]+@[a-z0-9.-]+\.[a-z]{2,}' then
    v_codes := array_append(v_codes, 'email_address');
  end if;
  if v_text ~ '(^|[^[:alnum:]])\+?[0-9][0-9 ()-]{5,}[0-9]([^[:alnum:]]|$)' then
    v_codes := array_append(v_codes, 'phone_number');
  end if;
  if v_text ~ '(telegram|whatsapp|signal|wechat|discord|skype)[[:space:]]*:[[:space:]]*@?[a-z0-9_.+-]{3,}' then
    v_codes := array_append(v_codes, 'external_contact_handle');
  end if;
  if v_text ~ '(pay|payment|send|transfer)[[:space:][:alnum:]]{0,35}(outside|off[- ]platform|directly|paypal|wise|western union)' then
    v_codes := array_append(v_codes, 'external_payment_request');
  end if;
  if v_text ~ '(continue|move|do|work|project|hire)[[:space:][:alnum:]]{0,35}(outside|off[- ]platform|whatsapp|telegram|email)' then
    v_codes := array_append(v_codes, 'off_platform_work_request');
  end if;

  if 'external_payment_request' = any(v_codes)
     or 'off_platform_work_request' = any(v_codes) then
    v_severity := 'review_suggested';
  end if;

  if cardinality(v_codes) = 0 then
    delete from public.anti_circumvention_events where message_id = new.id;
  else
    insert into public.anti_circumvention_events(
      message_id, conversation_id, sender_id, signal_codes, severity, detector_version, detected_at
    ) values (
      new.id, new.conversation_id, new.sender_id, v_codes, v_severity, 'sql-v1', now()
    )
    on conflict (message_id) do update set
      conversation_id = excluded.conversation_id,
      sender_id = excluded.sender_id,
      signal_codes = excluded.signal_codes,
      severity = excluded.severity,
      detector_version = excluded.detector_version,
      detected_at = excluded.detected_at;
  end if;
  return new;
end;
$$;

drop trigger if exists trg_detect_anti_circumvention_message on public.messages;
create trigger trg_detect_anti_circumvention_message
after insert or update of body, deleted_at on public.messages
for each row execute function public.detect_anti_circumvention_message();
revoke all on function public.detect_anti_circumvention_message() from public, anon, authenticated;
