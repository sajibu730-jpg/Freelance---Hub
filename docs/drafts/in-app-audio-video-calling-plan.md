# In-app Audio/Video Calling — implementation plan

Status: design draft only. No Production database changes and no user-facing calling controls are enabled by this document.

## Scope

- One-to-one audio and video calls between the two participants of an existing active contract.
- No call initiation from a public profile, job listing, or pre-contract conversation.
- No phone-number exposure.
- Call history stores only call metadata: contract, participants, type, outcome, and timestamps.
- No hidden recording. Recording is a separate feature and remains disabled until the applicable legal, privacy, notice, retention, and access requirements are reviewed and implemented.
- The AI detector may create a review suggestion; it must never automatically suspend an account or decide a violation.

## Authorization invariants

1. The authenticated user must be either `contracts.client_id` or `contracts.freelancer_id`.
2. A new call can be created only while `contracts.status = 'active'`.
3. The other participant is derived server-side from the contract; clients cannot nominate arbitrary recipients.
4. Only the invited participant can accept or reject a ringing call.
5. Either participant can end an accepted call.
6. Only the two contract participants can read call metadata or exchange signaling messages.
7. A contract may have at most one ringing/accepted call at a time.
8. All RPCs must reject missing authentication and validate UUIDs, call type, state transitions, and payload size.
9. Signaling payloads (SDP/ICE) are transient operational data, not a message archive; define short retention and cleanup before enabling persistence.
10. Calls must fail closed if the server cannot confirm active-contract authorization.

## Proposed call lifecycle

`ringing -> accepted -> ended`
`ringing -> rejected | missed | cancelled`

A caller creates a ringing call. The other participant receives an incoming-call notification and can accept or reject. If there is no answer before a server-controlled timeout, the call becomes missed. Either participant can end an accepted call.

## Transport

- Use WebRTC for encrypted peer-to-peer media.
- Use authenticated server-side signaling to exchange offer, answer, and ICE candidate data.
- STUN-only connectivity is not reliable on every mobile carrier or NAT. Do not advertise production-grade reliability until TURN relay availability, operating cost, and failure behavior are settled.
- Never expose a service-role key in the Android app.
- Do not add CAMERA or RECORD_AUDIO permissions until the calling UI and runtime permission flow are implemented together.

## Recording and privacy

- Recording is not part of the initial calling release.
- Do not record microphone/camera streams silently or in the background.
- Any future recording must be explicitly disclosed before it starts, show a persistent in-call recording indicator, support stopping, restrict access to the authorized contract participants, and define encryption, retention, deletion, and complaint/evidence export rules.
- Obtain a jurisdiction-specific legal review before enabling recording, including for users in the UAE.

## Release gates

- [ ] SQL authorization tests: non-participant, wrong contract, inactive contract, caller/recipient spoofing, duplicate active call, invalid state transition, oversized signaling payload.
- [ ] Android unit tests for state machine, permission denial, call timeout, disconnect/reconnect, and cleanup.
- [ ] CI debug APK build and static checks pass.
- [ ] Two physical Android devices: audio, video, mute, camera toggle, speaker, accept, decline, end, missed call, app background/foreground, network switch, and blocked permissions.
- [ ] Test Wi-Fi and mobile data, including restrictive NAT; verify TURN fallback before claiming broad reliability.
- [ ] Full app regression test; verify existing inbox and messaging behavior remains unchanged.
- [ ] No release PASS until the APK is installed and exercised on physical devices.

## Current repository findings

- Inbox is implemented in `RemoteCommunicationScreen`.
- `RemoteCommunicationRepository` currently handles messaging; it has no call lifecycle or signaling API.
- The Android manifest currently declares INTERNET and POST_NOTIFICATIONS only; camera and microphone permissions are absent.
- The app module has no WebRTC dependency.
- Accepted proposals create an active row in `public.contracts`; the job moves to `in_progress`.
- Therefore this is a new feature, not a repair to an existing call implementation.
