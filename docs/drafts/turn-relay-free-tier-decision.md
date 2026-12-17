# TURN relay decision for Freelance Hub calling

## Current state

The Android WebRTC client currently uses public STUN servers only. STUN helps peers discover candidate network addresses; it does not relay media. Calls can therefore fail on carrier-grade NAT, symmetric NAT, and restrictive Wi-Fi/firewalls. A successful APK build or SQL test does not prove that calls work on those networks.

## No-cost option assessed

Metered Open Relay currently advertises a free allowance of 20 GB of TURN relay traffic per month and supports UDP/TCP plus TLS-capable endpoints on ports 80/443. Its API returns an ICE server array with a credential-scoped API key. Official docs:
- https://www.metered.ca/tools/openrelay/
- https://www.metered.ca/docs/turn-rest-api/get-credential/
- https://www.metered.ca/docs/turn-server-service/quickstart/

This is a trial/usage allowance, not a guaranteed unlimited production service. Relay traffic consumes the allowance; video can use it much faster than audio. The provider handles encrypted WebRTC media packets, but can observe relay metadata such as endpoint IPs, timing, and traffic volume. Review its current terms, privacy policy, retention, and quota behavior before production use.

## Security requirements before integration

1. Never embed an account-wide Metered Secret Key in the APK, source code, or client-side JavaScript.
2. Use only a credential-scoped TURN API key, or preferably fetch ICE configuration through an authenticated backend endpoint.
3. Confirm the caller is authenticated and is a participant in the active call session before returning ICE configuration.
4. Do not log TURN usernames, passwords, API keys, SDP, ICE candidates, or media.
5. Keep the existing STUN-only fallback if no TURN provider is configured; clearly label it as limited connectivity, not production-ready.
6. Do not use anonymous/public relay credentials from random lists. They can be abused, throttled, or disappear without notice.
7. Set an explicit quota/usage alert where the provider supports it. Do not silently switch to a paid tier or permit overage.

## Implementation gate

The provider account, domain, and credential-scoped API key must be created by the project owner. No account has been created and no key is available in this repository. Until the owner supplies/configures those values through an approved secret/configuration channel, TURN must remain disabled. No third-party account has been created and no paid service has been enabled by this change.

## Required verification after configuration

- Fetch ICE servers only for an authenticated active call participant.
- Verify the returned configuration contains at least one `turn:` or `turns:` URL without exposing credentials in logs.
- Run Trickle ICE and verify a relay candidate is gathered.
- Force relay-only mode in a test build and complete audio and video calls between two physical phones.
- Test Wi-Fi-to-mobile, mobile-to-mobile, restrictive NAT/firewall, and port 443/TLS fallback.
- Verify quota exhaustion fails safely without billing or unexpected paid fallback.
- Repeat each successful scenario twice. Do not mark release-ready until device tests pass.

## Decision

Keep the current STUN implementation as a development fallback. Prepare integration only after the project owner has a free Metered account and provides the app domain plus a credential-scoped API key (or configures equivalent backend secrets). Do not deploy secrets or change production Supabase settings automatically.
