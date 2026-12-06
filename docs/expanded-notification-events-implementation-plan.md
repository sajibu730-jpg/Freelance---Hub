# Expanded Notification Events — Implementation Plan

## Status
Planning and implementation boundary only. This document does not deploy SQL, Edge Functions, email providers, or change Production data. Runtime work must be added in reviewed migrations/functions and pass isolated tests before any deployment.

## Existing event coverage found in the default branch
Existing database trigger migrations cover:
- Proposal submitted and proposal accepted/rejected.
- New message.
- Job lifecycle updates (in progress/completed/cancelled).
- New job posted.
- Contract created/completed/cancelled/disputed.
- Freelancer review received.
- Client work review decision (approved/revision requested).

The current Android repository also contains local-only notification calls. These are not proof of cross-device push delivery. Existing Notifications UI and Android icon are user-confirmed as correct and must not be redesigned as part of this work.

## Additional approved events

### A. Account welcome
- Trigger only after the mandatory signup flow is fully completed (not merely after an Auth user is created).
- Recipient: the new account owner, whether Client or Freelancer.
- Channels: in-app notification and Android push.
- Idempotency: one welcome event per completed account.

### B. Complaint submitted
- Trigger when a Client submits a complaint/report about a Freelancer.
- Recipient: the reported Freelancer.
- Message must be neutral: a complaint has been submitted and is under review. Do not expose reporter private data or imply guilt.
- Channels: in-app and Android push.
- Do not notify on draft/failed submissions.

### C. Rules violation warning
- Trigger only after an authorized moderation/Owner decision records a warning; never infer a violation from an unreviewed complaint.
- Recipient: the affected Client or Freelancer.
- Include the policy category and a concise explanation; do not expose reporter identity.
- Channels: in-app and Android push.
- Record the warning actor, reason/category, and timestamp in an auditable moderation record.

### D. Support email acknowledgement
- Trigger when a user's inbound support email is successfully received and associated with a verified account email.
- Send an acknowledgement email: “We have received your email. Freelance Hub is reviewing your issue carefully.”
- This requires a verified inbound-email mechanism/webhook and a configured sending provider. Do not pretend a normal outbound-only Resend key can receive mail.
- Prevent spoofing: associate the sender only with a verified account email; unmatched senders receive a generic acknowledgement or manual review, not account data.

### E. Support reply notification
- Trigger only after a Support/Owner reply email has been successfully accepted by the sending provider.
- Recipient: the user who opened the support conversation.
- Channels: in-app and Android push.
- Tapping the notification opens an authenticated support-reply detail view showing the actual sent message.
- Store message metadata and content with strict participant/Owner authorization. Never put the full email body or sensitive details in the Android push payload; push should say a reply is available.
- Keep inbound user messages and outbound Support replies in a distinct support conversation, separate from Messages/chat.

## Required engineering gates
1. Inspect the actual current notifications, profiles, reports/complaints, moderation, and support schemas before writing migrations.
2. Reuse existing tables where safe; do not create duplicate report/support systems.
3. Use narrowly scoped trigger functions and idempotency protections. Any SECURITY DEFINER function must use a fixed search_path, validate trusted identities, and have EXECUTE revoked from public/anon/authenticated unless a reviewed caller path requires it.
4. Verify RLS for every new exposed table. Users can read only their own support conversations/replies and their own notifications; only authorized Owner/Support roles can create official warnings/replies.
5. Ensure notification inserts reach the existing push delivery path without leaking support content.
6. Add isolated PostgreSQL/RLS/trigger tests and Edge Function tests. Build Android and verify deep-link/detail routing.
7. No Production schema/function deployment, provider configuration, email send, or merge without explicit Owner approval.
8. Final VERIFIED requires CI plus physical APK installation and real-device tests for both Client and Freelancer accounts.

## Acceptance criteria
- Exactly one Welcome notification per fully completed signup.
- Complaint event notifies only the reported Freelancer, with neutral wording.
- Only an authorized, recorded moderation warning generates a rules-violation notification.
- A received support email produces the acknowledgement only after receipt is confirmed.
- A successfully sent Support reply produces a notification; opening it displays the exact sent reply to the correct account only.
- Existing notification card UI, read/unread behavior, date/time formatting, delete behavior, and app icon remain unchanged.