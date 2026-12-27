# Service diagnostics (1.3.4 candidate)

Open the overflow menu on the phone or Android TV main screen or strategy
test screen and choose **YouTube and Discord diagnostics**. Both service
buttons request 15 fixed public YouTube endpoints (14 distinct domains)
or 13 Discord endpoints (12 distinct domains). Neither changes VPN,
native engine strategies, DNS, lists, or accounts.
See [expanded target list and interpretation](EXPANDED-DIAGNOSTICS-1.3.4.md).
The separate validated WebSocket Upgrade (HTTP 101 + RFC6455 challenge)
is retained.

Every target has a seven-second total deadline. At most two workers
operate at a time; a bounded executor prevents unbounded queue growth
if a DNS resolver does not terminate. Cancellation closes an active
socket and discards incomplete results. Only public resolved addresses
are used. TLS hostname/certificate verification remains enabled; no
cookie store, credentials, redirects, or response bodies are used. The
gateway connection is disposed after headers, without sending IDENTIFY,
heartbeat, or application frames.

The app itself is excluded from its own VPN. By default, a known ready
engine may be tested only via its actual local SOCKS endpoint (from the
configuration that was sent to the running native engine, not editable
preferences). An unknown/recovered endpoint is never guessed. The direct
baseline is explicitly selectable and labelled. The diagnostic uses
application DNS and does not prove routing of other apps. No fallback
to direct after a proxy failure. An engine change during a SOCKS diagnostic
discards results; no strategy test is started by the diagnostic.

HTTP redirects and error responses are only response evidence. Timing is
to headers, not throughput. See [Discord Gateway](https://docs.discord.com/developers/events/gateway)
and [Discord Voice](https://docs.discord.com/developers/topics/voice-connections).
Voice endpoints/UDP and authenticated chat are separate. No startup,
video playback, buffering, voice or stream functionality is asserted.
Manual checks in the user's own authorized client are described in the
UI; no login, recording, or manual test result storage.

## QA before release

- Run NoirServiceDiagnosticsTest / existing unit tests and lint.
- Emulator phone + TV: open menu via touch and D-pad, choose direct
  baseline, check the two result panels, cancel and leave activity,
  verify no VPN/provider change; exercise the known running endpoint and
  unknown-session refusal. Use test transport fixtures for deterministic
  classifying, timeouts and cancellation; real public endpoints can fail
  for provider reasons and should not be required for a CI success.
- Physical phone/TV: user-authorized checks of the local routing path,
  optional manual actual media tests in the user's own clients.

## Local history and comparison

Select comparison label A or B before pressing either service button. Each
label is a user-assigned recording slot, not a confirmed profile name.
If comparing different profiles, select them yourself through the normal
app controls before each full run. The diagnostic never switches profiles.
The selected route category (application-direct or confirmed local SOCKS)
and time are shown for each result. A/B compares original full measurements
only; it does not rank profiles or claim actual media functionality.

After a complete run, the retry button is available for that service and
label only while the same activity, confirmed local route and active Android
network are still known. Retry checks only fixed endpoints that returned
no HTTP code, excluding nonpublic-address refusals. HTTP 4xx/5xx and rejected
WebSocket upgrades have already returned a response and are not retried.
A retry preserves the prior responses and each observation's timestamp; the
result explicitly indicates mixed times. Leaving/recreating the screen
requires a new full check before retrying. No incomplete/cancelled or
changed-route run overwrites the preceding result.

Only bounded local snapshots are saved: four latest records, four original
full records and four last fully responding **full checks** (every HTTP
target produced a response, and Discord WSS was verified). They remain
after reopening the screen; the stored result is historical, not a current
reachability guarantee. The clear-history control removes these records only.

The local report export creates a redacted text file in Downloads / KINQ NOIR
using MediaStore (no additional storage permission). It includes fixed target
IDs, slot labels, route categories, full/retry flag, status categories, HTTP
codes and time to headers in milliseconds. It contains no IP addresses,
profile arguments, raw network/exception strings, URLs or observation dates.
Export is user-initiated only; no telemetry or network submission.
