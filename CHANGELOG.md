# Changelog

## 2.0.0-alpha.20 — Large glyphs and useful hook diagnostics

- Fix tall custom header glyph bounds, legacy reset rendering and translucent gray tablist panels.
- Add Steve/default head fallback and reuse observed saved skins in chat.
- Report renderer and pack provider hooks in startup banner, with state-change asset diagnostics and rate-limited missing glyph warnings.


## 2.0.0-alpha.19 — Live tablist reconstruction

- Read active TAB header/footer, tracked player names, sorting and compatible layout slots, with Bukkit fallback.
- Discover Oraxen registered glyph metadata independently of generation events; accept both export key spellings, report provider state and missing source assets.
- Compact, measured Minecraft-style compositor; omit unresolved private-use glyph squares. Retain shaded transport for compatibility.


## 2.0.0-alpha.18 — OrionRender preview

- Signed on-demand tablist image endpoint, private selective bitmap font indexing, Oraxen/Nexo generation hooks and ItemsAdder local export discovery. No pack protection settings are modified.
- Bounded isolated render worker, texture cache, privacy-filtered roster, font/PNG limits and vanilla-style fallback. Custom font provider support initially covers bitmap and space; no item model renderer.


## 2.0.0-alpha.17 — Discord-managed ranks

- Discover eligible LuckPerms group graphs automatically for signed, Discord-managed mappings. Legacy local allowlists remain compatible; dangerous wildcard and control permissions are still refused.
- Show checking, authorized and unlinked chat feedback after authentication. Required linking remains restricted; optional checks release the temporary restriction after a signed unlinked result or a bounded outage wait.


## 2.0.0-alpha.16 — privileged rank leases and rank events

- Add locally approved, exact-permission privileged groups with graph fingerprints in signed leases. Ordinary grants remain restricted; no wildcard, OP or permission administration grants.
- Expose validated applied player texture IDs through authenticated verification snapshots, using saved skin telemetry as a fallback.
- Return bounded direct memberships alongside primary groups in authenticated offline rank queries.
- Subscribe to LuckPerms user recalculation and group node changes, coalesce on the main thread, and keep polling as a fallback. Revalidate owned grants when group permissions change.


## 2.0.0-alpha.15 — confirmed link status

- Require a signed session-bound UNLINKED response before displaying or locally generating a verification code. Returning linked accounts receive a silent lease instead of a false linking dialog. AuthMe command checks are unchanged.


## 2.0.0-alpha.14 — local verification codes

- Generate short codes immediately on authenticated request, preserving cooldowns, expiry and two-sided confirmation. Report live codes only through the existing authenticated signed verification route; support signed collision rotation and legacy host offers.


## 2.0.0-alpha.13 — verification delivery hotfix

- Decode bounded base64url-framed signed verification batches without confusing empty profile/group fields with record separators. Preserve legacy format support.
- Reopen identity confirmation on a valid claim in both linking modes, even if the prior UI was closed. Shorten initial forced dialog delay while preserving fresh authentication checks.


## 2.0.0-alpha.12 — interactive linking and rank observations

- Automatically request forced-mode codes only after authenticated identity is available; rate-limit refresh hints and wake the bot on identity changes.
- Accept signed bounded interactive challenge batches with existing identity/session/expiry checks. Publish persistent direct LuckPerms groups without bridge-owned transient grants; unknown observations are omitted.


## 2.0.0-alpha.11 — authentication, unlinking and presentation

- Clear managed Minecraft grants and trust when authorization expires; signed RESTRICT removes the session lease and returns forced-mode players to verification. Do not display a verification modal when AuthMe identity has changed.
- Add rate-limited command ownership diagnostics without logging passwords or command arguments.

- Resolve AuthMe commands consistently through the server command map in verification and Guard, allowing authentication aliases only when the actual command owner is the enabled AuthMe plugin. Add authentication command regression coverage.

- Publish sampled live skin texture IDs and authenticated player names for compatible OrionBot versions. Skin sampling runs on the main thread every five seconds, with no network lookup.
- Migrate the legacy broken Bedrock link button texture to no icon; custom images are retained and the previous theme is backed up.


## 2.0.0-alpha.10 — linking experience fixes

- Six-character mixed alphanumeric player and console codes, with legacy in-flight code compatibility and bounded guessing attempts.
- Reopen Java dialogs, Bedrock forms and inventory screens after a click; refresh checks the current authenticated session rather than stale request details. Regenerate and confirm retain strict request checks and display success/error feedback.
- Display a configured Discord invite throughout linking, with clickable chat link; no repeated linking for an already linked account.
- Console approval no longer needs a long copied ID after inspecting the pending request. Add connection, successful link and authorization logs without printing private player codes or signing keys.
- Add action feedback to account/staff dashboards and short-code regression checks.


## 2.0.0-alpha.9 — crossplay and setup recovery

- Automatically assign a stable per-server AuthMe realm for offline Java linking; preserve custom realms and resolve Floodgate identities by authenticated API, not name prefix.
- Persist short-lived pairing requests and hashed claim receipts across restarts, with idempotent retry and original expiry.
- Migrate legacy pairing credentials into private internal storage, retain protected backups, reject conflicts or missing private credentials, and persist additive defaults.
- Add AuthMe namespace and durable pairing smoke checks, extend provisioning recovery checks, and build only the matching shaded plugin artifact.


## 2.0.0-alpha.8 — simple setup preview

- Add private, console-approved pairing with short-lived codes and scoped credentials; no manual key exchange on matching builds.
- Add journaled credential and feature provisioning with conflict rejection and backup.
- Separate optional account linking from forced verification; preserve required linking on upgrades and maintain signed leases, no OP bypass, and local sanctions.
- Permit explicitly unlinked public chat without granting staff privileges.
- Add a same-allocation WebSocket listener with authenticated HTTP compatibility, shared signed handlers, bounded buffers/workers, event hints and replay protection.
- Add guided feature activation, rank discovery and signed readiness status; keep advanced safety rules and recovery controls.
- Simplify setup documentation and add provisioning, framing and localhost transport checks.

The full Java 25 build and matched live acceptance remain release gates.

## 2.0.0-alpha.7
- Add a complete step-by-step configuration setup guide with every feature file, credential origins, Discord mapping examples, troubleshooting and safe rollout order; correct token rotation and reload documentation.
- Full guarded /ob reload for connection, all feature files, messages and menus; retain live sessions for cosmetic changes and preserve Guard state/challenges across compatible runtime rebuilds. Reject busy signed work and roll back failed initialization.
- Add configurable styled /ob help [command], permission-aware completion, private confirmation ID suggestions, and YAML-driven player messages, chat, menu presentation and startup console colors.
- Configuration v15: separate eight feature categories into config/, retain legacy settings and private backup, verify output before atomic replacement, reject migration conflicts and missing category files.
- Human-friendly feature comments and menu theme v2 guidance; preserve custom menu values, create all menus even while verification is disabled. Update operator documentation and setup instructions.
- Final source inspection: restore missing immutable edit authorization type, reduce redundant LuckPerms transient node replacements, move bounded storage pruning off the main thread, optimize replay nonce expiry and enlarge the bounded verification batch payload. Large task quotas reserve up to 1024 attempts per durable write.
- Redesign the colored startup diagnostics, distinguish local readiness from remote connection, and expose requested-but-unavailable integrations.
- Expand Minecraft dashboard themes, enforce explicit task command allowlists, and recognize sensitive resolved commands for common administration plugins.
- Recheck signed offline rank mappings against current verification sessions before returning ranks.
- Add signed task-specific edit grants with cumulative durable quota, immutable asynchronous authorization, exact world and operation scope.
- Add local Floodgate linking-provider validation, opt-in strict resolved-command allowlist and expanded event enforcement.
- Add opt-in verification lobby with authenticated return records; all Java and Bedrock clients retain reconnect-safe linking.
- Reorganize the documentation into installation, player, commands, administration, configuration, troubleshooting and acceptance guides. Config v14 is additive.
- Add configurable Minecraft dashboard rows, button slots, Java dialog width/columns and Bedrock button images with safe layout fallback.
- Config v12 adds opt-in bounded observed offline AuthMe/noncanonical Bedrock rank queries, and rechecks authenticated identity before local profile/account authorization.
- Config v11 adds local world/region/operation/command restrictions for named task profiles, non-player edit budgets and direct entity command denial.
- Persist individual automatic containment by authenticated identity with independent deadlines and bounded storage.
- Preserve unexpired linking challenges across client reconnects; discard stale session IDs, confirmations and authorization leases. Avoid opening verification menus before AuthMe authentication and recheck identity on player actions.
- Deny resolved WorldEdit/FAWE commands when required edit hooks are unavailable; add configurable dashboard heading/icon keys and route formal appeals through the native Discord panel.
- Document matched live load benchmark procedure and acceptance gates.
- Persist bounded manual and automatic lockdown deadlines across normal restarts; add smoke coverage and explicit storage failure handling.
- Add bounded offline rank lookup for matching authenticated Floodgate observations with the native bot; unsupported mappings remain unknown.
- Extend ordinary Guard event coverage to bucket filling and inventory opening, and add a player linking guide. This does not guarantee third-party bypass protection.

## 2.0.0-alpha.7 (development preview)
- Config v10 preserves existing settings while adding independent rule response, severity, duration and cooldown settings.
- Local reversible containment covers guarded commands, building, edit budgets, movement, interactions and chat; overlapping restrictions expire independently. Rejoining does not reset the ordinary block budget.
- Read-only, bounded offline LuckPerms rank lookup for previously observed authenticated Java UUIDs.
- Matching OrionBot branch separates verification and delivery polling, isolates failed account challenges, rejects managed staff-role conflicts across guild servers and adds repeat-case duration suggestions.
- Player-triggered telemetry reload under Guard requires an explicit trusted profile command grant. Console recovery remains available.
- Development preview: follow acceptance checklist; live integration and remaining limitations are not certified.

## 2.0.0-alpha.6 (development preview)
- Config v9 migration preserves existing settings and credentials; new enforcement modules opt in.
- Bounded verification batches, shared identity resolution, mutable event counters, incremental sanction indexing and task timings.
- Linked staff profiles, temporary leases, command checks, WorldEdit operation/minute budgets, LuckPerms permission observations and local containment.
- Managed transient LuckPerms groups, public/private chat, privacy-aware activity events, and additional moderation types.
- Player and staff dashboards, report/appeal requests, CoreProtect preview and separately enabled recovery execution.
- Matching native OrionBot branch adds role mappings, identity recovery, incident grouping/notes, network match alerts, Discord sanctions and cross-platform receipts.
- This is not a security certification. See the acceptance checklist before use.

## 2.0.0-alpha.5
- Discord companion integrated directly into OrionBot's Minecraft Status Manager, preserving existing Pull pairing and interaction IDs. No extension package is required or built.
- OrionBot automatically migrates legacy extension SQLite data and credentials into its native data directory; original data retained. See OrionBot's native setup guide.
- Minecraft config v5 and protocol unchanged, preserving all current settings and local sanction data. Older config versions continue to migrate with backups.
- JAR and protocol regression builds remain here; native Discord regression checks run in OrionBot. Advanced security roadmap and live acceptance remain pending.

## 2.0.0-alpha.4
- Guild-scoped OrionBot extension with independent bounded Pull scheduler, private setup credentials, per-server channel and staff-role selectors, verification panel, evidence exports and case approval/revocation UI.
- Encrypted audit/control credentials per server and network correlation key per guild; existing telemetry pairing reused.
- Optional HMAC network fingerprints from authenticated player addresses, 90-day retention, manual comparison only. Raw IPs are not transmitted or stored by this feature.
- Historical link attribution, persistent Discord alert receipts, active server selection, config v5 migration and SQLite migrations.
- Standalone extension ZIP built by CI. No live Discord or Minecraft acceptance has been performed; security modules remain opt-in.

## 2.0.0-alpha.3
- Session-bound verification leases and two-party linking exchange; experimental gameplay gate and console-only recovery.
- Configurable Java native dialogs, inventory and Bedrock forms, chat fallback; no plaintext verification code in snapshots or database.
- Direct online Java, Floodgate and explicit AuthMe authentication realms; unsupported identities remain restricted when verification is enabled.
- Config v4 migration, Java and Node verification tests. Requires bot host integration; defaults remain disabled for prerelease safety.

## 2.0.0-alpha.2
- Separate signed control credential and typed local moderation endpoint; durable per-case revision records and overlap-safe expiry/revocation.
- Local experimental Java/Floodgate enforcement of mute, freeze, build restriction, quarantine and temporary/permanent ban; ordinary Paper event paths only. No unrestricted remote commands.
- Central approval and per-server delivery receipts; second actor required, stale actions rejected, expired pending cases not delivered.
- Config v3 migration and regression checks. Control is disabled by default; OrionBot dashboard and scheduler are not yet integrated.

## 2.0.0-alpha.1 — development foundation
- Imported OrionBridge 1.1.0 from OrionBot cd031ad; preserved telemetry and legacy transport.
- Standalone Java 25 Maven and Node 22 CI; original telemetry regression tests.
- Version 2 config migration with backups, preserving token, explicit values and legacy implicit Push mode.
- Opt-in signed, guild/server-scoped Pull audit endpoints and bounded persistent event spool; observation only, not raid prevention.
- Paper join/quit, observed OP changes, selected sensitive command attempts and aggregated uncancelled block activity.
- Central SQLite library for two-party link challenges, unique links, punishment case drafts, deduplicated evidence and fingerprint comparisons.
- Added regression tests. Full OrionBot adapter, verification gates, sanctions, UI, role/chat sync and third-party integrations are not yet implemented.

## 1.1.0
Imported telemetry baseline with Pull/Push, live player textures, performance metrics and startup reporting.
