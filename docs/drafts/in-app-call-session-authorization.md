# Server-authoritative in-app call session draft

This migration is an authorization foundation only. It does not add media transport, notifications, UI, recording, or signaling.

## Guarantees
- Calls can be created only by a participant in an active contract.
- The recipient is derived from the stored contract, never accepted from the client.
- Only the invited recipient can accept or reject a ringing call.
- Either participant can end an accepted call; the caller can cancel a ringing call.
- A partial unique index prevents more than one ringing/accepted call per contract.
- Direct table writes are revoked; authenticated users can read only sessions where they are a participant.
- No phone/email fields, message bodies, audio/video bytes, or recording data are stored.

## Remaining before a usable call feature
1. Validate this SQL against the exact Production schema in disposable PostgreSQL CI.
2. Add short-lived authenticated signaling for SDP/ICE with strict participant checks and payload limits.
3. Choose a TURN relay. STUN-only cannot guarantee connectivity across mobile carrier NATs; a truly free, reliable TURN service cannot be assumed.
4. Add Android incoming/outgoing call UI and runtime camera/microphone permissions.
5. Test two physical devices on Wi-Fi and mobile data, including denied permissions and dropped network.
6. Keep recording disabled unless separately reviewed for applicable privacy/telecom law and disclosed in-app.

No production migration has been applied.
