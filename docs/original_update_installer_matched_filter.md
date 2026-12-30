# Original updater matched installer intent-filter witness

Narrow source correction after the actual StoveSide API34 observations-only
diagnostic (run 52187929720, job 161380585702): both exact
MATCH_SYSTEM_ONLY and MATCH_DEFAULT_ONLY queries returned one recipient but
ResolveInfo.isDefault was false; no system/permission/pair/product or
installer success was established in that run. InventoryLedger's previous
own QA stopped before emulator due a manifest-artifact test path assumption;
there is no actual Inventory resolver verdict yet.

Primary Android 14 AOSP sources at android-14.0.0_r1 explain a transport
difference: ResolveInfo.writeToParcel and its Parcel constructor omit
isDefault; the server IntentResolver defaultOnly filter checks
CATEGORY_DEFAULT, and ComponentResolver populates actual matched filter
when the public GET_RESOLVED_FILTER flag is set. As a positive evidence
correction, retain exact MATCH_SYSTEM_ONLY and MATCH_DEFAULT_ONLY for both
normal confirmation and ordinary package install queries, add exact public
GET_RESOLVED_FILTER, require actual nonnull matched filter with explicit
CATEGORY_DEFAULT and exact queried action. No generic fallback or broadened
package visibility, and no inferred authority from filter alone.

Every existing exact current user, other UID, enabled/exported system/
updated-system app, granted INSTALL_PACKAGES, fresh Activity/Application
observations, required Activity permission and independent ordinary same
package/UID/user checks remains unchanged. Known SDK24–34 range only.
Actual typed target recheck remains necessary; no production UI caller,
permission change, installer launch, actual native commit invocation,
signing or public release. Prior dormant native Phase5 safety/owner remains
unchanged. Actual API34 direct synthetic parser and actual resolver
acceptance still separate from system installer callback delivery or
signed original in-place upgrade.

Primary evidence:
- https://github.com/aosp-mirror/platform_frameworks_base/blob/android-14.0.0_r1/core/java/android/content/pm/ResolveInfo.java
- https://github.com/aosp-mirror/platform_frameworks_base/blob/android-14.0.0_r1/services/core/java/com/android/server/IntentResolver.java
- https://github.com/aosp-mirror/platform_frameworks_base/blob/android-14.0.0_r1/services/core/java/com/android/server/pm/resolution/ComponentResolver.java

This adapts the independently reviewed StoveSide matched filter correction,
but does not infer the Google API emulator is byte-identical to the AOSP
source or claim actual Inventory resolution until its own test.
