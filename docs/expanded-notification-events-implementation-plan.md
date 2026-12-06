# Expanded Notification Events — Implementation Plan

## Status
Work is being developed on `feat/expanded-notification-events` in draft PR #49. No Production schema/function has been deployed and the PR has not been merged.

## Verified live database facts (read-only inspection)
- `profiles.signup_completed_at` exists and is set by the Android signup flow only after all six mandatory pages succeed.
- `notifications` has `user_id`, `notification_type`, `title`, `body`, `target_type`, and `target_id`.
- An AFTER INSERT trigger on `notifications` calls the private push dispatcher; the dispatcher posts to the existing Firebase push Edge Function.
- The push webhook secret is present in Vault (presence only was checked; the value was not read).
- Existing notification RLS restricts users to their own rows.
- `work_analyses` has a `completed` status; it links through `work_submissions` and `contracts` to both Client and Freelancer.
- `jobs` has `duration_days`, but no explicit deadline column. Its status constraint currently allows draft/open/in_progress/completed/cancelled only; Pause/Closed cannot safely be assumed to exist as statuses.
- Live schema has no `protection_reports`, `protection_enforcement`, `support_conversations`, or `support_messages` tables. No parallel replacement system has been created.

## Existing event coverage found in live triggers
- Proposal submitted and proposal accepted/rejected.
- New job posted and job status changes to in_progress/completed/cancelled.
- Contract created/completed/cancelled/disputed.
- Freelancer review received.
- Client work review decision (approved/revision requested).
- Notification inserts are wired to the existing Firebase push dispatch trigger.

## Implemented in this draft PR (not deployed)
### A. Account welcome
- Migration `20261206090000_completed_signup_welcome_notification.sql` creates one Welcome notification on the NULL-to-non-NULL `signup_completed_at` transition.
- Duplicate guard prevents repeat Welcome notifications.
- The notification insert uses the existing notification-to-push trigger path.
- Isolated test: `tests/sql/completed-signup-welcome-test.sql` (passed in GitHub Actions run #1141).

### B. Work analysis completed
- Migration `20261206100000_work_analysis_completed_notifications.sql` sends one notification to both Client and Freelancer when an analysis first transitions to `completed`.
- It links the notification to the submission and uses the existing push dispatch path.
- Isolated test: `tests/sql/work-analysis-completed-notifications-test.sql` (passed in GitHub Actions run #1141).

## Additional approved events still pending schema/handler design
### C. Complaint submitted — draft backend implemented
- Migration `20261206140000_protection_reports_moderation_appeals.sql` creates the report record and authenticated submission RPC.
- Notify only the reported account with neutral wording that a concern is under review; never expose reporter identity or complaint description.
- A report creates no enforcement record and no warning.
- Reporter read access is limited to their own reports; the reported user cannot read reporter details. Moderators list reports through an Owner-permission-checked RPC.

### D. Rules violation warning — draft backend implemented
- The decision RPC rechecks active Owner or active Admin + active Owner grant, locks the report, and stores the decision, reason, actor, and timestamp.
- Only an authorized `warning` decision emits one `protection_warning` notification. `no_violation` and `dismissed` do not.
- The warned user can read their enforcement detail and submit one appeal without erasing the original decision.
- Isolated PostgreSQL coverage is wired into CI; CI is pending. No production migration or Android UI is deployed.
 
### E. Support email acknowledgement
- Required acknowledgement: “We have received your email. Freelance Hub is reviewing your issue carefully.”
- Requires verified inbound email receiving/webhook and a configured sending provider. An outbound Resend API key alone does not receive email.
- No support inbox/conversation tables or inbound webhook were found in the inspected live schema.

### F. Support reply notification
- After a Support/Owner reply is successfully accepted by the email provider, notify the correct user in-app and by Android push.
- Tapping opens an authenticated detail view with the complete reply.
- Store message content securely; never put full email body in push payload.
- Keep Support separate from chat Messages.
- No support conversation/reply backend was found in the inspected live schema.

### G. Job deadline changes/reminders and Pause/Closed
- Current live jobs schema has duration_days but no deadline column; derive or add a canonical deadline only after product semantics are agreed.
- Existing status constraint does not include paused/closed. Do not map these to cancelled/completed or change status constraints without a reviewed product migration.
- Reminder scheduling needs a verified scheduler/cron path; not implemented in this draft.

### H. Job deadline and lifecycle support (draft implementation)
- Added nullable `jobs.deadline_at` and `deadline_reminder_sent_at`; existing `duration_days` remains unchanged.
- Added `paused` and `closed` to the status constraint. Pause means temporary suspension; Closed means no longer accepting proposals.
- Status changes notify users with pending/accepted proposals.
- First setting or changing a deadline notifies pending/accepted proposal owners.
- Hourly pg_cron task sends a single reminder within 24 hours to accepted freelancers; the sent timestamp prevents duplicates.
- The migration uses the existing notification insert → Firebase push dispatch path; notification UI is unchanged.
- Android job creation/edit must send `deadline_at` as an ISO-8601 UTC timestamp. The backend does not infer a date from `duration_days`.
- SQL test: `tests/sql/job-deadline-pause-closed-test.sql`; CI coverage added.

## Verification update
- GitHub Actions run #1141 for commit `17d35f3b8c28a29c8274fb3e50549ec3ef873592` completed successfully.
- `Build APK` job: success (debug APK and Owner Dashboard APK artifacts uploaded by CI).
- `Isolated PostgreSQL draft tests` job: success (existing freelancer review test plus both new Notification SQL tests).
- CI success is not physical-device verification; no APK has yet been installed and tested on Client and Freelancer phones for this change.

## Required engineering gates
1. Reuse real report/support schema and handlers; do not create duplicate systems.
2. Use narrowly scoped trigger functions, fixed search_path, idempotency, and least privilege.
3. Verify RLS for every new exposed table.
4. Confirm push dispatch and Android deep-link/detail routing without exposing sensitive content.
5. Run isolated PostgreSQL tests and CI, build APK, and verify on physical Client and Freelancer devices.
6. No Production schema/function deployment, provider configuration, email send, or merge without explicit Owner approval.
7. Final VERIFIED requires CI plus physical APK installation and real-device tests.

## Acceptance criteria
- Exactly one Welcome notification per fully completed signup.
- Work-analysis completion notifies both contract participants once.
- Complaint event notifies only the reported Freelancer, with neutral wording.
- Only an authorized, recorded moderation warning generates a rules-violation notification.
- A received support email produces the acknowledgement only after receipt is confirmed.
- A successfully sent Support reply produces a notification; opening it displays the exact sent reply to the correct account only.
- Existing notification UI, read/unread behavior, date/time formatting, delete behavior, and app icon remain unchanged.

## Android/API route audit (2026-12-06)
- The Android `ApiContract` declares `/v1/protection-reports`, `/v1/protection-appeals`, and `/v1/protection-enforcement/{enforcementId}` path constants. These are declarations only; they do not prove that a server route, database table, or handler exists.
- The inspected `AppRepository` contains local SharedPreferences-backed proposal/work-submission flows and local notification helpers. Those local helpers are not a safe substitute for authoritative server-side complaint, moderation, or Support events.
- No actual inbound Support email receiver, Support conversation/reply API, or authenticated Support reply detail route was found in the inspected Android/backend files.
- Therefore complaint/moderation/support events remain blocked on locating or approving the authoritative server workflow. Do not wire notification events to client-side-only state or route constants.
