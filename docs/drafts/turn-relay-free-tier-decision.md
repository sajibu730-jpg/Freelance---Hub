# TURN relay operating and paid-upgrade plan

## Current implementation state

- Android first attempts WebRTC direct peer-to-peer connectivity.
- STUN servers help peers discover direct network paths; STUN does not relay media.
- If the authenticated backend returns Metered ICE servers, WebRTC can use TURN as a relay fallback.
- If Metered credentials cannot be fetched, the Android call screen now continues with STUN-only ICE servers so a direct P2P call can still succeed. Networks that require TURN may still fail to connect.
- The account's current dashboard showed the Free Trial allowance as 500 MB per monthly billing cycle, with auto-reload disabled. Treat this as a provider quota, not a limit on all call traffic: only traffic relayed through TURN consumes it. Metered counts ingress + egress.
- The TURN provider Edge Function and Android integration are committed on the draft calling branch. They are not deployed to Production, and no production database migration has been applied.

## Paid plan readiness

The first paid-upgrade path is deliberately simple: stay with Metered and change the TURN plan in the Metered dashboard when the Owner explicitly approves spending.

- Metered's current public pricing page lists a Free Trial of 500 MB/month and a Growth plan of 150 GB/month at $99/month. Prices and plan limits can change; verify the dashboard before purchase.
- The existing credential-fetch endpoint and Android WebRTC client use the same ICE-server response shape on Free and paid Metered plans. A plan upgrade should therefore require no APK redesign or provider-specific Android change, provided the existing TURN credential remains active. If Metered requires a replacement credential, update only the backend secret METERED_TURN_API_KEY.
- Keep METERED_APP_DOMAIN and METERED_TURN_API_KEY in Supabase Edge Function secrets only. Never put provider API keys, TURN usernames/passwords, or account Secret Keys in the APK, JavaScript assets, Git history, logs, or client-visible settings.
- Do not enable a paid plan, auto-reload, auto-recharge, or paid overage without explicit Owner approval. Before any paid activation, review the current plan's overage behavior and turn overage/auto-reload off if a hard spending ceiling is required. The Free plan is hard-capped; paid overage rules differ by plan.
- No in-app purchase flow is needed for the first release. The Owner manages the provider subscription in the provider dashboard; the app receives temporary ICE server credentials from the backend.

## Provider portability

Keep the Android client provider-neutral: it accepts a standard WebRTC ICE server array and does not know which TURN company supplied it. The authenticated Edge Function is the provider adapter boundary.

For a future provider change:
1. Add and test a server-side adapter that returns the standard iceServers array.
2. Store that provider's credentials as backend secrets only.
3. Switch the adapter through server-side configuration after a test call.
4. Keep Metered credentials available until the replacement has passed two-device testing.
5. Never fall back to public anonymous TURN relays or silently enable a paid service.

The current Edge Function adapter is Metered-specific. An alternate provider adapter is not yet implemented; provider portability at the Android/WebRTC layer is ready, but changing companies still requires a backend adapter and testing.

## Safe failure and cost controls

1. Try direct P2P first; use STUN for candidate discovery.
2. Use TURN only when ICE negotiation needs a relay candidate.
3. If the provider is unavailable or the quota is exhausted, keep messaging and the app working and attempt direct P2P. Show a clear connection failure if the network requires TURN.
4. Never silently upgrade, top up, or allow unexpected paid overage.
5. Monitor the Metered dashboard's usage and billing-cycle renewal. The current implementation does not yet display live quota usage inside the Owner Dashboard.
6. Do not log ICE credentials, API keys, SDP, ICE candidates, or media.

## Security and release gates

- The backend must authenticate the caller and verify that the user is a participant in the active call before returning ICE configuration.
- The function must use the caller JWT and RLS; do not use a service-role key for this lookup.
- Verify the provider response contains a bounded, valid ICE server array.
- Run isolated SQL authorization tests and Android CI.
- Test audio and video between two physical phones on Wi-Fi/mobile networks, including a restrictive NAT scenario where TURN is actually selected.
- Repeat each physical scenario twice. CI success is not proof of real-world media connectivity.
- No Production function deployment, migration application, paid plan, or paid overage is authorized by this draft.

## Provider references

- Metered pricing: https://www.metered.ca/pricing
- Get TURN credentials: https://www.metered.ca/docs/turn-rest-api/get-credential/
- TURN usage API: https://www.metered.ca/docs/turn-rest-api/get-current-usage/
- Supabase Edge Function secrets: https://supabase.com/docs/guides/functions/secrets