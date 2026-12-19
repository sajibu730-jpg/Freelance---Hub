# Protection Reports and Support — Secure Backend Design

## Scope and status

This document tracks the draft implementation in PR #49. It is not a deployed feature. No production schema or email provider is changed by this work.

## 1. Protection reports and moderation decisions

### Data model

Create `public.protection_reports` with:
- `id uuid primary key default gen_random_uuid()`
- `reporter_id uuid not null references auth.users(id)`
- `reported_user_id uuid not null references auth.users(id)`
- `job_id uuid null references public.jobs(id)`
- `contract_id uuid null references public.contracts(id)`
- `category text not null`
- `description text not null`
- `status text not null default 'submitted'` constrained to submitted, under_review, resolved, dismissed
- `created_at`, `updated_at`
- Check reporter and reported user differ; require at least one related job or contract only if the app's complaint entry point guarantees it. Do not invent a job link for general account reports.

Create `public.protection_enforcement` with:
- `id uuid primary key default gen_random_uuid()`
- `report_id uuid not null references public.protection_reports(id)`
- `target_user_id uuid not null references auth.users(id)`
- `decision text not null` constrained to warning, no_violation, dismissed
- `policy_category text null`
- `reason text not null`
- `decided_by uuid not null references auth.users(id)`
- `decided_at timestamptz not null default now()`
- `appeal_status text not null default 'not_requested'`
- `appeal_reason text null`
- `appeal_submitted_at timestamptz null`

The report row is evidence of a report only. Enforcement is a separate, auditable decision. A report submission must never create a warning.

### Authorization and notifications

- Enable RLS on both tables and revoke direct table writes from anon/authenticated.
- A report submission RPC must require `auth.uid()`, validate the reported user is not the caller, validate bounded text/category inputs, and insert only as the authenticated reporter.
- Reporters may read only their own reports. Reported users receive no reporter identity or report description.
- **Owner authority:** an active `public.app_admins` row with `role = 'owner'` may review reports and make moderation decisions, and may grant or revoke moderation permission for individual active Admin accounts.
- **Admin authority:** an active `public.app_admins` row with `role = 'admin'` may review reports and make moderation decisions only while the Owner-granted `moderation` permission is active for that user. Being an Admin alone does not grant moderation authority.
- Implemented in draft migration `20261206130000_owner_controlled_moderation_permissions.sql`: grants are stored as auditable rows in `public.app_admin_permissions` (Admin, permission key, granting Owner, grant/revoke timestamps and actors). Direct client table access is revoked and RLS is enabled without client policies.
- Owner grant/revoke is exposed through `public.set_admin_moderation_permission(uuid, boolean)`; it verifies `auth.uid()` against an active Owner row in `public.app_admins`, permits only active Admin targets, serializes concurrent changes per target, and makes repeated grants idempotent. It does not trust user-editable `user_metadata`.
- `public.can_moderate_protection_reports()` provides a read-only capability check: active Owner = allowed; active Admin = allowed only with an active Owner grant. The decision RPC repeats authorization server-side and does not rely on the UI check alone.
- Permission checks must be performed server-side on every moderation action. Inactive Admins, Admins without an active grant, and ordinary users must be rejected. Revoking a grant must take effect immediately for subsequent requests.
- The decision RPC locks the report row, validates current state and allowed policy categories, writes the decision/reason/actor/time atomically, and creates a warning notification only when decision = warning.
- The warning notification must use neutral, policy-specific wording and link to an authenticated enforcement detail/appeal screen. Never include reporter identity.
- Appeals are submitted by the target user and linked to the enforcement record. A moderator separately reviews the appeal, records `upheld` or `overturned` plus a reason and reviewer/time, and sends a result notification. The original warning record is retained.

### Required tests

1. Anonymous report submission is rejected.
2. Authenticated user can submit a report about another user.
3. User cannot report themselves.
4. Reporter can read their report; unrelated user cannot.
5. Report submission creates no warning notification.
6. Non-admin cannot create enforcement decisions.
7. Inactive admin cannot create enforcement decisions.
8. A warning decision creates exactly one notification for the target user.
9. no_violation/dismissed decisions create no warning notification.
10. Reporter identity and report description are not exposed to the reported user.
11. Target user can submit an appeal; another user cannot.
12. Repeated decision calls cannot duplicate warning notifications.\n13. Only an authorized moderator can review an appeal; a repeated appeal review is rejected.\n14. Null decisions/outcomes and unknown warning policy categories are rejected.\n15. Only the Owner can list and change Admin moderation grants.

### Complaint/moderation backend implementation status (draft, not deployed)

- Migration: `supabase/migrations/20261206140000_protection_reports_moderation_appeals.sql`.
- `submit_protection_report` authenticates the reporter, rejects self-reports, validates category/description and any supplied job/contract relationship, and records the report without creating enforcement.
- On successful receipt, only the reported account receives a neutral `protection_report_received` notification. It contains no reporter identity or complaint description and explicitly states that no decision has been made. This is distinct from a warning.
- Reporters can read only their own reports. Reported users cannot read the report row or reporter details. Moderators can list reports only through the permission-checked RPC.
- `decide_protection_report` rechecks active Owner or active Admin + active Owner grant on every call, locks the report, records the decision/reason/actor/time, and prevents a second decision. Only a `warning` decision creates `protection_warning`.
- The warned user can read their enforcement detail and submit one appeal. The appeal is retained on the enforcement record; it does not erase the original decision.
- Isolated PostgreSQL tests cover report privacy, Owner/Admin permission checks, warning decisions, appeal submission/review, result notifications, and invalid decision values. CI run #1212 passed before the latest null/invalid-input hardening; a fresh run is pending.
- Android now exposes **Report user** from a message conversation. The form submits through the authenticated `submit_protection_report` RPC, validates category and description locally, and uses the conversation participant ID plus linked job ID. The database independently verifies both accounts are participants in that conversation.
- Warning notification rows now include their type and target metadata in the Android model. Opening a `protection_warning` detail offers **Appeal this warning**; the appeal is submitted through the authenticated `submit_protection_appeal` RPC and the original warning remains in the audit record.
- The Owner Dashboard now includes a Moderation tab for authorized Owner/Moderator accounts: pending complaints, linked job/contract identifiers, decision reason/category controls, pending appeals, and appeal outcome controls. The Primary Owner also has a grant/revoke list for active Admin accounts. The browser UI checks capability before showing the queue, and every database RPC independently rechecks permission.\n- Evidence-file upload/preview is not implemented; moderators currently review written complaint details and linked job/contract references.\n- This work is still draft-only. Android physical-device tests, real backend deployment, actual notification delivery, and complete end-to-end tests remain pending. Do not merge PR #49 or deploy the migrations until the Owner explicitly approves.

## 2. Support conversations and replies

### Data model

Create `public.support_conversations` with:
- `id uuid primary key default gen_random_uuid()`
- `user_id uuid null references auth.users(id)` (null only for an unlinked inbound email awaiting safe identity verification)
- `email_address text not null`
- `subject text not null`
- `status text not null default 'open'` constrained to open, waiting_for_user, resolved
- `source text not null` constrained to in_app, inbound_email
- `provider_message_id text null unique`
- `created_at`, `updated_at`

Create `public.support_messages` with:
- `id uuid primary key default gen_random_uuid()`
- `conversation_id uuid not null references public.support_conversations(id)`
- `sender_type text not null` constrained to user, support, system
- `sender_user_id uuid null references auth.users(id)`
- `body text not null`
- `provider_message_id text null unique`
- `created_at timestamptz not null default now()`

Support data is private. Enable RLS; revoke direct writes. Authenticated users can read only conversations whose `user_id = auth.uid()` and messages in those conversations. Support staff access must be through an audited, server-side authorization path, not a public client policy.

### Inbound email and acknowledgement

- Resend outbound API credentials do not provide inbound receiving by themselves.
- Do not claim email intake is active until a receiving provider, verified inbound webhook, signature verification, and sender/domain configuration are supplied and tested.
- The inbound webhook must verify provider signatures, deduplicate on provider message ID, validate payload size/content type, normalize sender/subject/body, and store the message transactionally.
- Send exactly this acknowledgement after successful durable receipt: “We have received your email. Freelance Hub is reviewing your issue carefully.”
- The acknowledgement must be sent once per provider message ID. Never send it before persistence succeeds.
- Do not put API keys or webhook secrets in Android or the public dashboard.

### Support replies and app notifications

- Support replies are persisted before sending email or creating notification events.
- A reply notification contains only a generic title/preview-free body and the conversation/message target ID; never include the complete reply or email address in push payload.
- Tapping the notification opens an authenticated Support detail screen. The screen fetches the complete reply under the user's session and RLS.
- Email sending failures must be recorded and retryable without duplicating the in-app reply or notification.
- Separate Support from the existing user-to-user `messages` and `conversations` system.

### Required tests

1. User A cannot read User B's support conversation or messages.
2. Unauthenticated users cannot read support content.
3. Support reply is stored before notification is emitted.
4. Push notification payload contains no full message body or email address.
5. Duplicate inbound provider message ID is idempotently rejected/ignored.
6. Acknowledgement is emitted only after successful persistence and at most once.
7. Invalid provider signature is rejected.
8. User can open and read their own reply after authenticating.
9. User cannot open another user's support detail by changing an ID.
10. Support reply remains available in-app if outbound email delivery fails.

## 3. Job deadline edit audit

- The remote Job Post flow collects an explicit date and sends `deadline_at` as an ISO-8601 UTC timestamp.
- The remote Job Details screen displays `deadline_at` and provides owner-only Pause/Reopen/Close controls.
- The owner-only “Edit deadline” dialog is now implemented for the owner’s jobs in `open`, `paused`, or `in_progress` status. It accepts a date in `YYYY-MM-DD` format and maps it to 23:59:59 UTC, matching the Post Job rule.
- `RemoteMarketplaceRepository.updateJobDeadline` validates the job UUID and future timestamp, performs an authenticated PATCH, requests the server representation, and verifies that exactly one returned row has the requested deadline.
- CI Run #1163 built the Android APK successfully and passed the isolated PostgreSQL draft tests for commit `70524b207f076b55f1cd5f27d95851251161c03d`.
- This confirms compilation, not end-to-end production behavior. The migration is not deployed, no live Deadline Changed notification has been tested, and physical-device testing remains required.
- Do not mark Deadline Changed end-to-end complete until the migration is approved/deployed and an owner edits an existing job, saves a new deadline, and verifies the recipient notification.

## 4. Implementation gates

- Build and test the SQL migrations against isolated disposable PostgreSQL databases in CI.
- Run Supabase security advisors before any production deployment.
- Owner-controlled permission ledger and grant/revoke/capability RPCs are implemented as a draft migration and have an isolated PostgreSQL test wired into CI. This is not deployed. Next gates: confirm CI passes; then implement report submission, the moderation decision/appeal RPCs, their RLS and Android screens. The decision RPC must re-check active Owner or active Admin + active grant on every decision.
- Confirm the inbound email provider and verified webhook configuration before enabling inbound email or acknowledgement.
- Implement Android report submission, appeal, Support inbox, and authenticated detail screens only against the finalized API contract.
- Implement and test the existing-job deadline edit path before claiming Deadline Changed is end-to-end complete.
- Do not deploy migrations, merge PR #49, send external email, or alter production until explicitly approved.
