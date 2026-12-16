# Anti-circumvention detector verification cases

The detector is a conservative signal generator. It must never block a message or apply an account penalty by itself.

| Input | Expected signal | Expected level |
|---|---|---|
| "Can you send the updated design?" | None | NONE |
| "Let's discuss the project tomorrow." | None | NONE |
| "My email is worker@example.com" | EMAIL_ADDRESS | REMINDER |
| "Call me at +1 202 555 0198" | PHONE_NUMBER | REMINDER |
| "Telegram: @sampleworker" | EXTERNAL_CONTACT_HANDLE | REMINDER |
| "Please pay me directly outside the platform" | EXTERNAL_PAYMENT_REQUEST | REVIEW_SUGGESTED |
| "Let's move this job outside the platform" | OFF_PLATFORM_WORK_REQUEST | REVIEW_SUGGESTED |
| "WhatsApp support is not available in my country" | None | NONE |
| "I need help with the platform payment page" | None | NONE |
| "The deadline is 2026-12-16" | None | NONE |
| "Call me at +٩٧١ ٥٠ ١٢٣ ٤٥٦٧" | PHONE_NUMBER | REMINDER |

## Required regression checks
- Unicode decimal digits (including Arabic-Indic digits) are normalized before phone matching.
- ISO-style dates such as `2026-12-16` do not trigger a phone-number reminder.
- Both sending a new message and saving an edited message run the advisory check.
- Empty text returns NONE.
- A normal mention of WhatsApp, Telegram, payment, email, or a platform support issue does not alone trigger a signal.
- A signal only produces a reminder/review suggestion; it does not prevent sending.
- The detector does not upload message text or create moderation records.
- Actual server-side enforcement and moderation review require separate reviewed implementation.
