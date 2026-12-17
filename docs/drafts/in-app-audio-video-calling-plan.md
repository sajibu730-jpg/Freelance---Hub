# In-app Audio/Video Calling — implementation plan

Status: draft implementation in PR #65. No production database migration has been applied and the feature is not release-verified.

## Scope

- One-to-one audio and video calls only between the two participants of an existing active contract.
- No call initiation from a public profile, job listing, or pre-contract conversation.
- No phone-number exposure.
- Call history stores metadata only: contract, participants, media type, outcome, and timestamps.
- Incoming call invitations expire after 45 seconds using database time.
- Call notification rows are marked read and the matching Android notification is dismissed when the call is opened, declined, accepted, or expires.
- No hidden recording. The initial call feature does not record audio or video.
- Calls are not transcribed or monitored. Spoken sharing of off-platform contact/payment details cannot be detected automatically; anti-circumvention checks remain limited to supported in-app text, reports, and human review.
- The call screen explicitly tells users calls are not recorded and reminds them to keep work and payments on Freelance Hub.
- The AI detector may create a review suggestion; it must never automatically suspend an account or decide a violation.

## Authorization and signaling

1. The authenticated user must be either `contracts.client_id` or `contracts.freelancer_id`.
2. A new call can be created only while `contracts.status = 'active'`.
3. The other participant is derived server-side from the contract; clients cannot nominate arbitrary recipients.
4. Only the invited participant can accept or reject a ringing call.
5. Either participant can end an accepted call.
6. Only the two contract participants can read call metadata or exchange signaling messages.
7. A contract can have at most one ringing/accepted call at a time.
8. Public RPCs are SECURITY INVOKER wrappers; privileged handlers are in the non-exposed `private` schema.
9. SDP/ICE signaling is limited to 16 KB per payload, addressed server-side to the other participant, and expires after five minutes.
10. Incoming invitation expiry is enforced using database time, not a device clock.

## Media transport

- The Android app uses the system WebView's WebRTC implementation to avoid bundling a large native codec library and to keep the APK smaller.
- The WebView loads only the bundled call page through AndroidX WebViewAssetLoader; external navigation is blocked.
- JavaScript bridge access is limited to the local call page. Native code validates signaling before sending it to Supabase.
- Camera/microphone runtime permissions are requested only after the user starts or accepts a call.
- Current ICE configuration uses two free STUN endpoints only. Some mobile carrier NATs require TURN; STUN-only peer connections can also expose network addresses to the other participant. Do not claim broad reliability or privacy until a TURN relay is available and tested.
- No service-role key is included in the Android app.

## Notifications

- A call-session insert creates an `incoming_call` notification row for the invited participant.
- The Android push handler routes `target_type = call` notifications to the incoming call screen.
- SQL tests verify the notification row. Actual FCM delivery and notification tap behavior still require physical-device testing.

## Recording and privacy

- Recording is not part of the initial calling release.
- Do not record microphone/camera streams silently or in the background.
- Any future recording must be separately reviewed, explicitly disclosed before it starts, show a persistent in-call indicator, support stopping, and define access, encryption, retention, deletion, and complaint/evidence export rules.
- Obtain jurisdiction-specific legal review before enabling recording, including for users in the UAE.

## Current verification

- [x] PostgreSQL CI tests for contract authorization, participant RLS, private RPC boundaries, duplicate-call prevention, signaling delivery/limits, invitation expiry, and notification-row creation.
- [x] Android unit tests for call lifecycle rules and microphone/camera permission policy.
- [x] CI debug APK build and static checks pass on the WebView-based implementation.
- [x] APK size measured: ARMv7 33.3 MB; ARM64 38.5 MB.
- [ ] Two physical Android devices: audio, video, mute, camera toggle, speaker, accept, decline, end, missed call, app background/foreground, network switch, and denied permissions.
- [ ] Verify incoming FCM delivery and notification tap on real devices.
- [ ] Test Wi-Fi and mobile data, including restrictive NAT; TURN fallback remains unresolved.
- [ ] Full app regression test; verify existing inbox and messaging behavior remains unchanged.
- [ ] No release PASS until the APK is installed and exercised on physical devices.

## Repository and production state

- Call UI controls are in `RemoteCommunicationScreen` and appear only for an active contract participant.
- Call lifecycle and signaling APIs are in `InAppCallRepository`.
- Draft SQL migrations add call sessions, private RPC handlers, signaling, 45-second invitation expiry, incoming-call listing, and notification creation.
- PR #65 remains Draft and open. No production Supabase migration has been applied.
