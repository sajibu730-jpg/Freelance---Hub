# Server-authoritative in-app call session draft

This is a draft implementation in PR #65. It has not been applied to Production Supabase.

## Guarantees implemented and covered by isolated PostgreSQL CI

- Calls can be created only by a participant in an active contract.
- The recipient is derived from the stored contract, never accepted from the client.
- Only the invited recipient can accept or reject a ringing call.
- Either participant can end an accepted call; the caller can cancel a ringing call.
- A partial unique index prevents more than one ringing/accepted call per contract.
- Ordered advisory locks and participant checks prevent a user from joining simultaneous calls across different contracts.
- Direct table writes are revoked; authenticated users can read only sessions where they are a participant.
- Public RPCs are SECURITY INVOKER wrappers; privileged SECURITY DEFINER handlers are placed in the non-exposed `private` schema.
- Signaling is addressed server-side to the other participant, restricted to active calls, limited to 16 KB per payload, and given a five-minute expiry.
- Ringing invitations expire after 45 seconds using database time. Expired invitations are marked missed when incoming calls are listed, answered late, ended, or a new call is started.
- Accepted calls refresh a server heartbeat every 30 seconds; sessions without activity for 90 seconds are reclaimed when a new call starts.
- Incoming call notification rows are marked read for the authenticated recipient when the call is opened, declined, accepted, or expires.
- A new call creates an incoming-call notification row for the invitee.
- No phone/email fields, message bodies, audio/video bytes, or recording data are stored.

## Android implementation status

- Outgoing audio/video call controls appear only for active-contract participants.
- Incoming invitations are polled while the inbox is open; the notification handler can open the call screen from an incoming-call push.
- Runtime microphone and camera permissions are requested only after the user starts or accepts a call.
- Media uses the system WebView WebRTC API with a local, bundled call page; external WebView navigation is blocked.
- Calls are not recorded.
- Current ICE setup uses two STUN endpoints only; restrictive NATs may require TURN, and STUN-only can expose network addresses to the other participant.

## Remaining before release

1. Verify the incoming-call push pipeline on two physical devices.
2. Complete two-device audio/video tests, including camera/mic denial, call timeout, network changes, and app background/foreground.
3. Test mobile-carrier NAT behavior and decide on a TURN relay before claiming broad connectivity.
4. Run the full app regression test and install the final APK on the user's device.
5. Keep recording disabled unless separately reviewed for applicable privacy/telecom law and disclosed in-app.
