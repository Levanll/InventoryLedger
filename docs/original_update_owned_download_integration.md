# Original updater: owned download worker (inactive)

This change extends the existing exact process owner instead of adding another
state owner. It does not activate the old updater or expose a new UI, installer
permit, user permission request, network request, APK release or migration.

The exact still-current admitted candidate receipt may reserve one LAZY physical
job after the previous check has actually completed. The same lock and typed
legacy preference snapshot gate every download boundary. A grant admits APK
once, and optionally the single APK_CDN boundary once; the already reviewed D1
protocol still owns canonical URL, response and redirect validation. The grant
cannot admit check or descriptor requests. It is intended for the trusted,
serialized current worker, not an arbitrary UI or callback thread. The worker
must independently own and verify its bytes; the owner does not infer actual
D3/D4 verification from a structurally valid synthetic receipt.

The native runtime creates a fresh wire through the exact bound factory, stages
the APK in the D4 private composite, closes and observes the exact wire before
publishing, independently verifies the same sealed private receipt with the
actual platform signature adapter, then binds its exact D3 token and C1 checked
observation to the original check completion/selection. The resulting
Downloaded state exposes only the exact selection for cancellation. It is not
an installer permit, nor a claim about release installation. The actual worker
retains the composite until explicit cancel/revocation; no path or generic
file capability is published. A new check, selection or re-enable cannot start
until the old physical job has finished, including owned cleanup. Explicit
disable still persists before join. Cancellation detaches authority immediately;
the blocking transport may require its existing bounded timeout/close to
return. This stage does not promise instant interruption or a kernel-level
socket drain. Any observed cleanup uncertainty quarantines the process owner.
An uncertain discard is never retried. A prior D3 recheck or copy may already
have performed the sole verified physical discard before the Inspector returns
null. The worker's finalization consumes only that exact referential terminal
witness once; a generic NotAdmitted result or matching file token is not proof.
Any sticky D3 or native store uncertainty still quarantines the owner. A process crash/kill can leave a private orphan; no enumeration or
automatic deletion of unowned paths is added.

The user-visible updater remains inactive. Before activation, finish exact
worker-owned installer staging / one-shot final permit / callback and pending
installer-action admission, process/UI lifecycle and explicit permission
handling, actual hosted adapter tests, original settings/update parity,
release-channel descriptor, and signed in-place upgrade evidence. No actual
network or installer commit is exercised here.

JVM synthetic cases cover one exact physical grant, APK/CDN sequence and
duplicate refusal, checked receipt binding, stale timestamp and late receipt
rejection, revocation and explicit cancel before physical drain, consent ABA,
no stale/new worker while cleanup is blocked. These are source-only planned
tests until actual CI runs; no Android storage/PM/network/installer claim.
