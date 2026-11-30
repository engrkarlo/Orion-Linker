# Compatibility and live acceptance

[Documentation index](README.md) · [Load-test runbook](load-testing.md)

This development preview includes implementation and regression tests, not production certification. Test matching OrionBot and OrionBridge builds in a disposable environment.

## Live acceptance checklist

- Verify private credential migration from a matched alpha.8 backup, conflict rejection, preserved keys and missing-private-file rejection. Verify offline Java with AuthMe, existing explicit realm preservation, realm isolation between servers, and Floodgate authenticated XUID on the same offline server.

- New install: pair without copying permanent credentials, reject wrong/expired codes and conflicting scopes, test cancel/retry, restart each process before code submission, after staging, after approval and after a lost receipt, and compare the console requester and feature. Test private channel creation and group/role selection.
- Test WebSocket and HTTP fallback through the actual proxy; reject unsigned, replayed and oversized requests; interrupt a mutation after send and reconcile its receipt without duplicate application.
- Test optional linking (ordinary gameplay remains available), unlinked public chat, then explicitly activate forced linking after the linked test account is ready. Forced verification must still restrict OPs, expired sessions, unauthenticated Java and Bedrock players. Staff chat remains linked/authorized.


- Upgrade from custom config v5/v9/v12 with preserved token, menus and data. Verify migration to v15, category values, backup, restart and matched restore. Test interrupted migration, conflict rejection, missing v15 category, fresh install, and existing menu theme preservation.
- Link Java online, offline Java after AuthMe and Floodgate Bedrock. Test disconnect before claim, offline Discord claim, reconnect before/after expiry, Java and Bedrock client crashes, Minecraft/bot restart, explicit regeneration, wrong account, replay and session replacement. Confirm AuthMe login alone cannot unlock movement.
- Test optional lobby with valid and unavailable spawn, reconnect, return to safe loaded location, cancelled teleport, missing world and no inventory changes. Leave disabled unless accepted.
- Exercise explicit temporary edit command allowlists, resolved EssentialsX/WorldGuard/CoreProtect/AdvancedBan/LiteBans/LuckPerms/PlugMan commands, hanging entities and bucket filling, strict command allowlist, protected cuboids, biome cell boundaries, concurrent FAWE edits, staff task world/operation/local region/total quota, restart after a partial quota reservation, approval replacement, revocation, sanction and expiry. Test missing/disabled hook and supported direct entity commands. Do not claim coverage for arbitrary direct writes.
- Verify independent lockdown/containment expiry and recovery after restart, corrupt/unwritable state and console recovery.
- Test each moderation action, platform hierarchy, offline/overlap/revision/revoke/expiry, uncertain delivery, appeal screenshot, independent review, five information requests, replies and sanction unchanged after a decision.
- Test rank reconciliation for manual and inherited groups, role permission changes, canonical Java, local Floodgate linked/unlinked/remapped and provider timeout/global-only; observed AuthMe/noncanonical 24h age and contradictory mapping. Unknown results do not revoke ranks.
- Verify chat/mentions/loop prevention, private channel permissions, identity correlation false positives, actor/target attribution, evidence export and CoreProtect preview/rollback on disposable data.
- Run [matched load benchmarking](load-testing.md) and record baseline/feature-on measurements.

## Boundaries and outstanding validation

No Bukkit plugin can guarantee interception of arbitrary privileged plugin or console code, NMS direct writes, or every FAWE implementation path. The WorldEdit extent supports block, biome and entity creation; direct entity removal commands are denied, not generally intercepted. External account remapping without authoritative provider data remains unknown. AuthMe name-based identity reuse needs staff recovery. The optional lobby refuses unsafe or unloaded return locations rather than changing inventory or guessing a safe destination. Minecraft dashboard theme covers headings, body templates, input prompts, common notices and action labels; Discord administrative interface text remains partially fixed. Actual server benchmarks, full Java 25 Paper and Node integration test results and live plugin/Discord acceptance must be verified before a stable release.

Guard protection is a policy layer, not a replacement for permissions, backups and tested recovery. Never use production worlds for destructive tests.

- Saturate Discord background work across multiple guilds, exercise global and route rate-limit events, confirm the queue stays bounded, verify no stale leases are extended, and ensure moderation is not dispatched or reported as uncertain merely because a queued request expires. Verify that an updated private-channel permission blocks queued sensitive messages and that chat/evidence retries do not duplicate messages within Discord's nonce deduplication window. Verify the periodic storage cleanup is off-thread, and validate that task budget reservations persist through restart.

- Run /ob reload after each category/menu/message edit. Test malformed types, failed bind, failed rollback, busy signed request and pending kick, unchanged cosmetic reload with active verification, pending linking code preservation, fresh staff leases, retained Guard budgets, and stale Java/Bedrock form callbacks. Verify help and tab completions for ordinary verified/unverified users, trusted staff, console and players with/without reload permission. Confirm private request IDs are visible only to their owner.

- Register a fresh AuthMe player using `/register` and `/reg`; test `/login`, `/l`, namespaced commands, conflicts and logout during a verification prompt. Check that a command owned by another plugin cannot bypass the gate.
- Enable self-service unlinking in matching OrionBot and republish. Test Java and Bedrock online and offline, mandatory and optional modes, manual vs managed ranks, active moderation cases, repeat confirmation, stale leases, temporary trust, restart mid-cleanup, disconnected bridge and relink cooldown. Verify the bot reports pending cleanup rather than assuming enforcement.

- Check alpha.12 forced linking after AuthMe registration/login, namespaced commands, logout, Floodgate login, refresh and regeneration, and already linked joins. Compare request-to-code timing with optional linking; test bursts and proxy fallback. Check direct persistent multi-group observations, transient grant loop prevention and unknown-group behavior.

- Alpha.13: test both linking modes with rank sync on and empty staff/rank fields; submit code during a renewal failure, close and reopen the UI, and verify the identity confirmation appears. Check fresh AuthMe registration and login, reconnect and unlink cleanup.

- Alpha.14: confirm local code appears with the bot offline, but cannot authorize until Discord claim and Minecraft confirmation succeed. Test fresh AuthMe registration/login, regenerate, collision rotation, reconnect, old code rejection and HTTPS fallback. Never log codes.

- Alpha.15: returning linked AuthMe player never sees a code before authorization; optional explicit link waits for status; unknown status during outage never authorizes or generates a code; unlinked status is bound to current authenticated session; reconnect/reload rechecks status.

- Alpha.16: local privileged group opt-in + Discord approval, graph change rejects old lease, no wildcard/OP/LuckPerms admin grants, role removal and logout revoke transient grants, event-driven rank changes and polling fallback, no AuthMe regression.

- Alpha.17: after AuthMe, show checking once; signed linked response gives green confirmation without a dialog; signed unlinked response gives red feedback and a code dialog; required mode stays restricted; optional mode releases on result or 15-second outage timeout; no stale-session feedback.
