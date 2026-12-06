# Job deadline and lifecycle support

## Draft implementation
- `jobs.deadline_at` stores the actual UTC deadline; `duration_days` remains unchanged.
- `paused` temporarily suspends a job; `closed` stops new proposals. Existing pending/accepted proposal owners are notified when either state changes.
- Changing or first setting a deadline notifies pending and accepted proposal owners.
- An hourly pg_cron task sends one reminder in the 24-hour window to accepted freelancers only. `deadline_reminder_sent_at` makes delivery idempotent.
- Notification inserts use the existing notification push dispatcher. The existing notification UI is not changed.

## Important integration note
The Android job creation/edit flow must submit `deadline_at` (ISO-8601 UTC) for jobs that have a deadline. This backend migration makes the field available but does not silently infer a calendar deadline from `duration_days`.

## Verification gates
- SQL test covers pause, close, deadline change, accepted-only reminder, and duplicate suppression.
- CI must pass before considering the code verified.
- The migration is draft-only: do not deploy to Production, alter live status constraints, schedule production cron, or merge without explicit Owner approval.
- Physical Android tests are still required after an APK is built.
