# Dormant Android installer callback envelope and resolver

This source-only slice follows accepted dormant native precommit Phase 3. It
does not call `Session.commit`, expose an IntentSender to a caller, launch
an Activity, request unknown-app permission, activate the updater, change
inventory, create a release or reconcile a durable marker.

The sole production registry can only obtain the exact once owner callback
gate from the live current grant and exact permit. Actual PackageManager
installed original package/UID/signer/nondebug/single-base identity must
still equal the accepted C1 observation. Each registered explicit
PendingIntent uses a secure random 32-byte nonce in a fixed app-private
scheme URI, exact action/component (component pins package; redundant package field absent), API31+ MUTABLE only for
system status fill-in, no one-shot/update/cancel-current or fill-in
replacement flags. The manifest declares a nonexported receiver without
any intent filter, and narrow package visibility for the two normal confirmation actions and the
ordinary package install MIME/content resolver query only. No QUERY_ALL_PACKAGES or new permission.

The receiver ignores stale nonce URI without decoding arbitrary extras.
Matching current envelope checks exact action/component and absent
redundant package, no selector/clip/source bounds/categories/type or flags,
closed bounded extras with explicit typed casts before comparison, exact
session/status, no preapproval (API34 false or absent only). Normal terminal
requires exact original package and only known bounded status fields. Unexpected matching
malformed status before or during the call holds the exact callback gate,
including malformed content after a first terminal before physical drain.
Exact duplicate status is inert; conflicting pre-drain status holds.
A conflicting repeat pending result after drain but before foreground
consumption also holds; exact repeat remains inert. Fatal/cancellation from
the exact matched callback parser or resolver poisons before the original
throwable propagates. Stale
and already-reported events cannot revive it. A normal pending
Intent must be scoped to a package, exact expected SDK24–28
CONFIRM_PERMISSIONS or SDK29–34 CONFIRM_INSTALL, same Session ID and no
explicit component/URI/selector/clip/grant/preapproval. The actual resolver
queries the authoritative system/default normal action, exactly one result
with matching nested package, independently re-reads enabled exported
Activity and actual enabled system/updated-system app, positive different UID
and current UserHandle, actual granted INSTALL_PACKAGES and any required
Activity permission. An independent ordinary install MIME/content query must
resolve the same package/UID/user. The inert query URI is never opened,
granted or launched.
No nested Intent or callback extras escape, only typed target metadata.
No raw logs. Android Framework Binder/package-manager latency is not
claimed independently bounded; receiver handles only synchronous bounded
status fields and finite resolver queries/readbacks, no network/storage/Session/launch.

Registry-owned PI is never exposed. Acquisition-to-wrapper handoff failure
latches unknown and only attempts exact PI cancellation if synchronized
no-call retirement wins against beginCommit; ordinary detach alone is not
proof. Exact PI cancellation is once, no generic retry, any uncertainty
sticky. The next actual native commit
boundary must consume exact registration, recheck current owner/marker/
Session and signer, propagate registry cleanup uncertainty into the
process-wide owner, and ensure no active source/Session handle leaks.
It must not launch pending UI until actual call and handle drain is
known, must freshly re-resolve exact privileged target and require
explicit resumed foreground owner action, and preserve durable marker
through uncertainty/death. This dormant component alone cannot prove
actual installer callback delivery (outer flags deliberately require zero;
unobserved delivery flags HOLD), trusted system resolution on any
device, complete commit/installation or success. Actual synthetic
Android envelope and resolver fixture is a distinct gate; no fake
production signer or actual installation in that fixture.

Primary platform evidence: Android PackageInstaller API reference
EXTRA_SESSION_ID and EXTRA_STATUS API21, EXTRA_PRE_APPROVAL API34
(constant wire value intentionally checked without hidden API); Android
PackageManager MATCH_SYSTEM_ONLY and MATCH_DEFAULT_ONLY public flags;
AOSP API24 and API34 normal confirmation actions and installer privilege
as recorded in the prior dormant native integration design. API35+ and
unknown variants are fail-closed, not inferred from earlier source.
