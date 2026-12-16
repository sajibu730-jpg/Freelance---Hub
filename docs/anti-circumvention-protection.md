# Freelance Hub Anti-Circumvention Protection

## Goals
Protect marketplace transactions without preventing legitimate communication, exposing private call content, or automatically punishing users based on weak signals.

## Enforcement principles
- Keep all job discovery, proposals, contracts, messaging, delivery, review, dispute, and payment flows usable inside Freelance Hub.
- Do not claim that the app can prevent users from exchanging information through another device or an external service.
- Treat detected contact/payment details as risk signals, not proof of misconduct.
- Use progressive, explainable warnings and human review. AI may summarize evidence or recommend a review; it must not issue a final penalty.
- Never permanently suspend or close an account automatically from a message classifier.

## Message protection
- Inspect text submitted through Inbox for likely phone numbers, email addresses, external messaging handles, payment identifiers, and explicit requests to move a marketplace transaction off-platform.
- Normalize Unicode digits and common separators before matching. Preserve the original message unless the user edits it.
- Avoid broad blocking of ordinary words such as "WhatsApp" when used in a support or policy discussion. Prefer a warning prompt with the matched reason and a user choice to edit or continue where policy permits.
- Record only the minimum moderation event metadata needed: message/conversation reference, signal category, timestamp, detector version, and review status. Do not copy full private message content into a separate analytics log by default.
- Provide an appeal path and allow moderators to dismiss false positives.

## Calling eligibility
- Audio/video calling is a separate future feature and is not implemented by this specification.
- Initial eligibility recommendation: only the two participants in an accepted proposal with an active contract can start or receive a call for that contract.
- Validate eligibility on the server for every call invitation and join request; hiding a button in the app is not security.
- Do not expose personal phone numbers. Use an in-app calling provider with short-lived room credentials.
- Do not record audio/video by default. Keep call metadata (participants, contract, start/end, duration, outcome) only as required for support and security.
- Provide in-call report/block controls and a clear reminder that contracts and payments remain on-platform.

## Moderation workflow
1. Low-confidence signal: show a neutral reminder, no report or penalty.
2. Repeated or higher-confidence signals: create a restricted moderation review event.
3. Authorized human reviewer evaluates context and evidence.
4. Reviewer may dismiss, warn, or apply an explicitly authorized proportionate action.
5. Notify the affected user and provide an appeal route.
6. Keep an auditable record of reviewer, reason, policy category, and outcome.

## Security and privacy requirements
- Enforce participant and role checks in database/server functions, not only in Android UI.
- Apply RLS to all new event tables; users may see only their own notices/appeals, while authorized moderators may access review records.
- Do not store call recordings, contact lists, or device address books.
- Do not scrape clipboard contents or inspect activity in other apps.
- Do not use undisclosed recording, microphone, or camera access.
- Minimize retention and restrict access to moderation evidence.

## Delivery and verification gates
- Phase 1: design and text-signal unit tests; no production schema changes.
- Phase 2: server-side moderation signal recording and RLS tests, after code review.
- Phase 3: Android warning UX and false-positive tests.
- Phase 4: call-provider feasibility and free-tier/cost review before selecting a provider.
- Phase 5: contract-scoped call authorization, call UI, and integration tests.
- Final release requires CI success plus testing with both Client and Freelancer accounts on a real device. CI success alone is not device verification.

## Explicit non-goals
- Guaranteeing that users cannot communicate outside the app.
- Automatically blocking every phone number, URL, email, or mention of another service.
- Recording or transcribing calls.
- Charging for a paid calling provider without explicit owner approval.
