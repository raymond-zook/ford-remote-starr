# Car Remote

Android + Wear OS app to remote-start / extend / stop / lock / unlock
your Fords (developed against a 2020 Escape Hybrid and 2020 Mustang GT) via Ford's cloud,
with live car state, animated UI, 4 home-screen widgets, dynamic Quick
Settings tiles, a Now Bar / Live Update shut-off countdown, and app
shortcuts Samsung Modes and Routines can trigger (Then → Open an app or
do an app action → Car Remote).

Package `com.raymondzook.carremote`, v4.0 (versionCode 22), phone

v4.0: (1) Wear Tile is now a shortcuts grid — the closest
third-party surface to Samsung's watch quick panel (system-only,
no API for apps to add quick-panel shortcuts). One-tap
Start/Extend, Stop (only while remote-started), Lock and Unlock
for the default remote-start-capable car, silhouette art +
state/countdown kept, capability gating identical to the watch
app (a lock-only car gets Lock/Unlock; manually-started hide
setting respected). No watch-face complication: the
androidx.wear.watchface complications library is not in the
vendored offline dependencies, and no new network dependency was
added. (2) Watch app command feedback moved inside the tapped
button: the separate spinner + "Sending to phone" text above the
buttons is gone; the tapped button shows a small spinning
indicator at its left edge while in flight, then a brief
check/cross in the same spot, with every other button
disabled/dimmed meanwhile so nothing double-fires (100 s
no-reply bound, same as the tile action). (3) Vibration: short
tick on every watch command tap (tile taps too), two ticks on
success, one longer buzz on failure, respecting the system
haptic setting (`VIBRATE` permission added to Wear only); phone
home-screen command buttons keep their haptic tick through the
shared send path, made slightly more feelable.

v3.9: (1) Wear APK uses the same icons as the phone APK — launcher
is the exact blue power symbol (`#4FC3F7` on `#10222E`, same path,
adaptive icon + round icon; was a generic white glyph), the Wear
tile shows Raymond's Escape/Mustang silhouette art (same processed
PNGs as the phone shortcuts, base64-committed for wear too) and
the watch app's car-art fallback is Ford image > silhouette >
sketch > traced vector, and the tile-picker/status icon is the
exact power silhouette (`ic_stat_power`, same as phone
notifications). (2) Hourly background refresh only: a persisted
periodic JobScheduler job (1 h period, network constraint,
exponential backoff, unique — platform equivalent of the
WorkManager brief with no new dependency, keeping the offline
vendored build offline) fetches both cars once an hour and
redraws widgets/QS tiles/Now Bar + publishes to Wear, coalescing
single-flight with any refresh already in flight and skipping
quietly when signed out. No more frequent background polling.
Refresh-on-open, manual refresh and command confirmation are
unchanged. Settings page switch "Hourly background refresh"
(default ON) turns it off.

v3.8: assistant-agnostic command surface — not just Gemini, any
digital assistant / automation on the phone. Three routes, all
funneling into the same command engine (capability gating,
confirmation notifications, and the v3.7 manually-started
Stop/Extend guard — now enforced in the engine, so assistant and
deep-link triggers are refused with an explanation too):

1. **App Actions custom intents** (Gemini / Google Assistant),
   `res/xml/shortcuts.xml`: `custom.actions.intent.START_CAR`,
   `STOP_CAR`, `EXTEND_CAR`, `LOCK_CAR`, `UNLOCK_CAR`,
   `CAR_STATUS` (en-US), each with query patterns and a `car`
   parameter (schema.org Text) guided by inline inventory
   (Escape / Mustang + synonyms). Fulfillment is a deep link into
   `ActionActivity`. Phrases to try (explicit invocation):
   "Hey Google, open Car Remote and start my Escape",
   "…and remote start the Escape", "…and stop my car",
   "…and extend my Escape", "…and lock the Mustang",
   "…and unlock my Mustang", "…and is my Escape running".
   **Honest caveat:** Google registers App Actions capabilities
   when a release is uploaded to Play Console, so a sideloaded
   build may not be picked up by Gemini/Assistant until/unless
   the app is Play-listed. Routes 2 and 3 work regardless.
2. **Static app shortcuts** with clear labels — "Start Escape",
   "Stop Escape", "Lock Mustang", "Unlock Mustang" — invocable
   by name from launchers, Samsung Modes and Routines
   (Then → Open an app or do an app action → Car Remote), and
   Bixby routines. The capability-gated dynamic shortcuts remain;
   publishing now respects the per-activity shortcut cap minus
   the four static ones (Extend gets the first dynamic slot).
   **Bixby voice:** native Bixby capsules require Samsung's
   Bixby Marketplace, which a sideloaded app can't join; the
   workaround is a Modes and Routines / Bixby routine that runs
   one of these shortcuts (or opens a deep link below) — Bixby
   voice launching an app shortcut by name works on some One UI
   builds but isn't guaranteed.
3. **Exported deep links** any assistant/automation app
   (Tasker, MacroDroid, routines, other assistants) can fire:
   `carremote://command/start?car=escape`,
   `carremote://command/stop?car=escape`,
   `carremote://command/extend?car=escape`,
   `carremote://command/lock?car=mustang`,
   `carremote://command/unlock?car=mustang`,
   `carremote://command/status?car=escape`
   (`car` optional = default car for that command; status with
   no car reports both, posts a status notification with fresh
   state, and opens the app). **Security note:** these links are
   exported, so any app on the phone can fire them — including
   unlock. That's the trade-off that makes assistant/automation
   access work; every command still posts a result notification.

v3.7: settings page (⚙ gear on the main screen, liquid-glass
charcoal) with a switch "Hide Stop/Extend when manually started"
(default ON). Ford's cancelRemoteStart only cancels a remote-start
session — it cannot shut off a car started manually with the
key/push-button, and Extend does nothing then either. Manual start
= ignition ON/START with no remote-start session
(`CarState.manuallyStarted`; remote-started detection unchanged).
With the switch on, a manually started car shows "Manually
started" and Stop/Extend are hidden in the app, all widgets
(small/garage/quick fall back to Lock/Unlock or Open), QS tiles
(tap becomes lock toggle), the Now Bar notification (cancelled,
no Extend/Stop actions), and Wear app + tile (setting synced from
phone on /carremote/state). Switch off = previous behavior,
buttons remain. The remote-start timer duration (5/10/15) and
Now Bar guidance moved from the main screen onto the settings
page. Toggling refreshes every surface immediately.

v3.6: notification small icon is now the exact round power button
as a white monochrome silhouette (`ic_stat_power`, same 108-unit
path as the launcher foreground; Android tints the alpha mask in
the status bar) on all notifications — live countdown, turned-off,
command results/failures, and the foreground progress notice.
Previously a generic power glyph. Nothing else changes.

v3.5: widget alignment polish, all buckets. Status pill text
centered (gravity center, symmetric padding, font padding trimmed);
refresh glyph centered in its pill the same way. Car-widget action
pills are a uniform grid: both rows equal weight/min-height/text
size, gaps via marginTop (paddingTop was shrinking one row), and
symmetric side margins on every button so columns align flush
across rows even when Start/Extend swap visibility (the old
marginLeft-only-on-right-buttons shifted the top row). Garage rows
equalized top padding. Nothing else changes.

v3.4: live notification shows exactly one timer. Title is now
"<Car> is on" (was "turns off in mm:ss", which duplicated the
system chronometer beside it); the system chronometer countdown
stays as the single timer, with the depleting progress bar,
"Off at … · tap Extend for more time" subtext, and Extend/Stop
actions. ProgressStyle/short-critical (Now Bar pill) path
unchanged. Nothing else changes.

v3.3: thin subtle lighter liquid-glass rim on the widget frosted
edge (pale ice at the light-catching corner + 1dp hairline, fading
darker; neutral-cool, not warm) — liquid glass preset update,
widgets only; charcoal less-blue body unchanged. App cards unchanged.

v3.2: already-running detection however the car was started (this
app, Ford app, key fob). During a remote start Ford's
`ignitionStatus` normally stays OFF — remotely started is not
ignition-started — so v3.1's ignition-gated countdown discarded the
live timer and an already-running car opened as "Off". Now
`remoteStartCountdownTimer` / `remoteStartStatus` are the primary
signals (searched across metrics/customMetrics/states/commands/
configurations and the legacy vehiclestatus shape), shutoff =
metric updateTime + countdown (stale leftovers compute to the past
and are discarded, never resurrected), external stop clears
Running/Now Bar on next refresh, and a first-seen external start
with no Ford countdown gets a labeled first-seen+setting estimate.
Confirmation accepts countdown/status as proof and requires Ford's
explicit inactive signal for Stop. Triple review fixes: parallel
per-car refresh on open, Now Bar sync cancels stale countdowns
after process restart, "turned off" notice no longer killed by
sync, stale widget feedback phases expire, QS tile/shortcut car
lookup survives renames, sign-out clears cached state/diag. In-app
Start has no confirmation popup and command taps give a gentle
haptic tick (Unlock confirm stays).

v3.1: fix "Couldn't add widget" — v2.9's `<Space>` spacers are not
RemoteViews-legal and the launcher host rejected those layouts;
spacers are weighted LinearLayouts, widget updates fall back
full → small → minimal layout, and size-map bitmap caps are smaller.
QS tiles use the owner's silhouette art as white-on-alpha icons under
new resource names (`tile_*_v31`, cache-busting) and re-listen on
tile add / every app open. Also: command-confirmation polling uses
the same 502 fallback chain as refresh (it previously POSTed only the
502-prone `:query` endpoint, so starts worked but never confirmed)
and accepts ignition/lock/shutoff state as proof; Ford's countdown
timer is sanity-validated (stale leftovers discarded, never
resurrected) with a labeled confirmation+setting estimate otherwise.
minSdk 29, Wear minSdk 30.

## Building

Requirements: JDK 17, Android SDK (platform 35, build-tools 35.0.0),
Gradle 8.9 (AGP 8.7.3, Kotlin 2.0.21).

```sh
./build.sh
```

build.sh builds phone + Wear release APKs and echoes BUILD_OK. It
expects `JAVA_HOME`/`ANDROID_HOME` for the local toolchain — adjust the
paths at the top of the script for your machine. Dependencies
(play-services-wearable 18.2.0, androidx.wear.tiles 1.4.0,
androidx.wear 1.2.0 + transitives) resolve from `google()` /
`mavenCentral()` on a clean checkout. Offline builds: artifacts can be
vendored into a `local-maven/` directory in Maven layout (gitignored,
not committed); `settings.gradle.kts` lists it first and the build
works whether or not it exists.

## Signing

Phone and Wear must sign with the **same** key. Generate your own
keystore and create a gitignored `signing.properties` in the project
root (never commit the keystore or this file):

```sh
keytool -genkeypair -v -keystore car-remote-release.jks -alias carremote \
  -keyalg RSA -keysize 2048 -validity 10000
```

```properties
# signing.properties (gitignored)
storeFile=car-remote-release.jks
storePassword=<your store password>
keyAlias=carremote
keyPassword=<your key password>
```

Keep the keystore backed up: losing it means updates can't install
over existing installs.

## Car art

The blue Escape / red Mustang side-profile artwork is AI-generated
sketch illustration (not Ford photography), background-removed and
cropped by `art/process_art.py` into transparent WebP assets in
`res/drawable-nodpi/` (`car_escape_art`, `car_mustang_art`). It is
used on widgets/watch only: all widgets, the widget car picker, and
Wear. The launcher app icon is the old blue power symbol
(`ic_launcher_foreground`), and the in-app UI uses Ford's server
image (traced-vector fallback). Dynamic shortcut icons use Raymond's
own black silhouette line-art (front 3/4 Mustang + Escape;
`art/car-silhouettes.zip` separate images preferred, else cropped
from `art/shortcut-source.jpg`, processed by `art/process_shortcuts.py`
in build.sh): white background removed, silhouette recolored
ice-white with transparent detail lines on a dark frosted-ring disc
(black-on-dark wouldn't read at shortcut size); processed PNGs are
committed base64 in `art/base64/` like the other art, with the
traced vectors as fallback if absent. Quick Settings tiles keep
white silhouette vectors. Runtime art is looked up by resource name,
so a checkout without the binary assets still builds and falls back
to the traced vectors.

**Ford server images are the primary external art (v2.6).** The garage
payload's `profile.vehicleImage` URL is downloaded and cached per VIN
on sign-in / garage refresh, on every app open, and in the background
when a widget updates and the image is missing/stale (>7 days or URL
changed; failed attempts retry at most every 6 h, single-flight,
widget rendering never blocks on network). Downloads are validated as
decodable images and written atomically. For display the image is
downscaled (≤480 px widgets, ≤360 px watch — full-size Ford renders
can exceed the RemoteViews bitmap budget) and a near-white studio
backdrop is flood-filled to transparent from the edges, so the car
sits directly on the liquid-glass widget body instead of a white
rectangle; already-transparent Ford PNGs pass through, and enclosed
white bodywork is preserved. Fallback order on widgets, the widget
car picker, and the Wear app: **Ford image > generated sketch >
traced vector**. The phone also syncs each Ford image to the watch as
a Data Layer Asset (`img_<vinLast6>`, processed PNG) on
`/carremote/state`; the Wear tile stays text/button (no image) for
glanceability.

## What's new in v2.0

- **Car current state** per car: running/off (+ remote-start shut-off
  countdown), locked/unlocked/partly, fuel % + range, odometer, 12V
  battery V/%, tire pressures FL/FR/RL/RR, doors/hood/windows ajar
  warnings, outside temp, oil life if Ford reports it, last-updated age.
- **Animations / pretty UI**: dark gradient theme, custom Canvas Escape
  SUV vs Mustang coupe silhouettes, pulsing status pill, animated fuel
  arc, odometer count-up, staggered card entrance, press-scale buttons,
  Start progress ring with real phases (Sending → Waiting for car →
  Confirmed/failed), success check draw-on, failure shake, lock icon
  crossfade, shimmer skeleton, animated background. Respects the system
  animator-duration scale (off = no animation). State is never shown by
  color alone.
- **Extend remote start**: while a car is remote-started, Extend adds
  another run period (Ford allows extend once, ~30–35 min max total;
  Ford's refusal is surfaced plainly). Available in-app, on widgets,
  Wear, QS tile (tap while running), Now Bar action, and as a dynamic
  shortcut when the 4-shortcut budget allows (see below).
- **Now Bar shut-off timer**: ongoing Live Update notification
  "Escape turns off in 12:34 / Off at 5:42 PM" with depleting progress
  and Extend/Stop actions, updated locally every second (no Ford
  polling). On expiry/Stop: "turned off" notice, then dismisses.
- **4 widgets** (below) with tap feedback + animated progress.
- **Wear OS app + tile** (below).
- **Capability gating everywhere** (below).
- **Dynamic QS tiles**: silhouette icon, vehicle name, live subtitle
  ("Running · off in 12:34 · tap to extend", "Off · Locked · tap to
  start"). Tap = Start when off, Extend when running; Stop via Now
  Bar/widget/app. A car without remote start gets a lock/unlock tile
  (lock icon) if it can lock, else an unavailable tile explaining why.
  Cache-only on panel open — no Ford fetch.

## Capability gating ("if remote start isn't available, don't show it")

Ford's garage `capabilities` decide: `remoteStart`/`remoteLock` must be
`Display`/`true`; missing/ambiguous counts as **not available**.
Unsupported actions are hidden on every surface:

- **In-app**: no Start/Extend/Stop (or Lock/Unlock) buttons; small note
  "Remote start not available for this car". Neither capability →
  state only + note.
- **Dynamic shortcuts** (cap 4): both cars startable → Start/Stop ×2;
  one startable → Start/Extend/Stop for it + Lock for the other car;
  none startable → Lock/Unlock per lockable car; neither → "Open Car
  Remote". Pinned shortcuts for unsupported actions are disabled with
  an explanation. Pre-login placeholders (Start/Stop Escape/Mustang)
  remain so Routines can see the app; once the garage is known they are
  replaced/disabled to match capabilities. Garage refresh after
  activating the Mustang restores its controls automatically.
- **QS tiles**: no start tile for an unsupported car — repurposed to
  lock/unlock, or UNAVAILABLE with explanation (tiles can't be removed
  programmatically).
- **Widgets**: no Start/Extend/Stop (or Lock/Unlock) tap targets; the
  widget shows state + supported actions + note. Quick-start defaults
  to a supported car.
- **Wear + tile**: unsupported controls hidden; tile offers no start
  (state + open-app instead).
- **Engine**: the command service still refuses unsupported commands
  with a notification (defense in depth against stale surfaces).

## State, telemetry, refresh policy

Snapshot: `POST https://api.autonomic.ai/v1beta/telemetry/sources/fordpass/vehicles/{vin}:query`
(Bearer TMC) with body
`{"includeMetrics":["metrics","customMetrics","configurations","states","events","commands","messages"]}`.
Field names/units verified against **marq24/ha-fordpass** source
(cloned Dec 24, 2026): root `metrics`, each metric
`{"value":…, "updateTime":…}` or an array with `vehicleDoor` /
`vehicleWheel`. Parsed: `ignitionStatus`, `remoteStartCountdownTimer`
(seconds remaining; shut-off = metric `updateTime` + value, as
ha-fordpass computes), `doorLockStatus[]` (ALL_DOORS wins, else
aggregate → locked/partly/unlocked), `doorStatus[]`, `hoodStatus`,
`windowStatus[]` (`value.doubleRange.upperBound > 0` = open),
`fuelLevel` %, `fuelRange` km→mi, `odometer` km→mi, `batteryVoltage`
(preferring `vehicleBattery=primary_battery`), `batteryStateOfCharge`
%, `tirePressure[]` kPa→psi, `ambientTemp` °C→°F, `alarmStatus`,
`parkingBrakeStatus`, and `oilLife`/`oilLifeRemaining` defensively if
present (not in ha-fordpass's current handler; omitted when absent).
Everything parses defensively: missing = "—", never fabricated.

Refresh (minimal Ford traffic — **hourly background refresh only**
since v3.9, account-lock risk): cache-first rendering with age label (stale styling
after 30 min); **every time the phone app opens/foregrounds** (all cars,
3 s debounce + in-flight guard only); manual ⟳ forces;
after every command (the confirmation polling snapshots already update
the cache, plus one final snapshot); widget ⟳ throttled to 30 s/car;
watch app opening likewise requests a fresh fetch from the phone
(same 3 s debounce). Widgets use
`updatePeriodMillis=0` and redraw from cache on state/command changes
and a 30 s countdown tick while a car is remote-started.

Shut-off time: Ford's `remoteStartCountdownTimer` when present. If
Ford doesn't send it, the app estimates confirmation time + the
duration setting (5/10/15 min in-app, default 15 — match the car's
SYNC Remote Start Setup) and labels it **(estimated)** everywhere.

## Now Bar / Live Updates

compileSdk is 35 (only android-35 in the toolchain), so the API 36
Live Update APIs (`Notification.ProgressStyle`, `setShortCriticalText`
countdown, `setRequestPromotedOngoing`) are called reflectively when
the phone's OS supports them, plus the promoted-ongoing extra and the
`POST_PROMOTED_NOTIFICATIONS` permission declaration. Otherwise it
degrades to an ongoing notification with a system chronometer counting
down to shut-off + progress bar. No Samsung private extras.

**Samsung gate:** on some One UI builds, third-party Live Updates only
reach the Now Bar pill with **Settings → Developer options → "Live
notifications for all apps"** enabled (secure setting
`enable_notification_nowbar_test`). The app detects that setting and
shows guidance in the timer settings card only when relevant;
otherwise you still get the prominent lock-screen/shade notification.

Refresh resilience: Ford gateway 502/503/504 and network errors on
garage/telemetry reads retry up to 3 times (1s/3s/7s backoff +
jitter); a 401 forces one token refresh + retry. Requests match
ha-fordpass 2026.12.6 byte-for-byte (okhttp/5.3.2 UA, gzip,
countryCode/locale on garage, no Application-Id/Accept on Autonomic
telemetry). Upstream documents the v1beta telemetry :query itself
returning 502 "A TMC service returned an invalid response" for some
vehicles, so on a persistent 502 the app runs the Ford app's
inventory pre-check (GET /v1/inventory/vehicles:getByVin), retries
:query once, then falls back once to the legacy GET /v1 telemetry
path. Refresh triggers (app open, manual, widget, watch) coalesce
single-flight per car, and token mint/refresh is serialized, so
parallel duplicate calls can't provoke the gateway. The diagnostic
line includes a sanitized snippet of Ford's error body. Commands are never
auto-retried. Failures keep cached state and show a plain message;
each car card shows Ford-image status and a last-refresh diagnostic
line (result, endpoint, time — no tokens/VINs). "Refresh Ford
images" re-fetches the garage and force-downloads Ford's images.

## Widgets

Long-press home screen → Widgets → Car Remote:

1. **Escape control** / 2. **Mustang control** — silhouette, state
   pill, fuel bar, countdown, Start/Extend/Stop + Lock/Unlock
   (capability-gated), ⟳ refresh.
3. **Garage overview** — both cars, pills, fuel; tap a car to open the
   app, tap its button to start/stop (or lock/unlock if no start).
4. **Quick-start** — one big Start (Extend while running) for a chosen
   car (configure screen on placement; defaults to first
   remote-start-capable car), last-result line.

Theme (v2.7, kept in v2.8; widget bodies shifted to neutral
charcoal / much less blue in v3.0): **liquid glass black and blue** in the widgets *and
the phone app itself* — black textured backdrop (woven dot grid,
drifting blue glows, glossy bubbles), translucent black-blue glass
cards/widgets with **dim frosted ice edges** (low-alpha blue rim, little white — toned down in v2.8)
that reflects what's below, brighter top edge, inner hairline), top
gloss + bubble highlights, glass pill buttons, white/ice text with
shadows. No bronze anywhere. Wear gets frosted-edge translucent
buttons + ice text (ambient mode stays dim/static). In-app car
imagery is Ford's server image when cached (traced vector fallback
only; generated sketch art never appears in the app); launcher is the
exact original v1.0 blue power symbol; shortcut icons are the car
vectors on dark discs with frosted rings. Widget bodies are
semi-transparent black-blue glass (wallpaper shows through;
~40-55% opacity). RemoteViews cannot do real backdrop blur, so
layered alpha gradients simulate it. Car imagery is Ford's server
image first (see Car art).

Resizable (v2.8): all 4 widgets resize horizontally and vertically
(long-press → resize handles on One UI), from small (car/quick
110dp wide, car 40dp tall; garage 110×80dp) up to 600×600dp.
Layouts adapt by size bucket — small: Ford image + name/status +
one primary button; medium: the standard layout; large: bigger
Ford image, full state detail (odometer, 12V, oil, tires, alarm),
bigger buttons. Defaults: car widgets 4×3 cells, Garage 4×2,
Quick-start 3×2. On Android 12+ the launcher picks the bucket via
the RemoteViews size map; older versions rebuild on resize.

Feedback: tap → immediate "Sending…" pill; while in flight the widget
redraws ~every 700 ms with a rotating-arc bitmap (RemoteViews can't
animate natively); success = green check + pill flips; failure = red +
short reason; settles to normal after ~4 s. Failures also post the
usual notification. Duplicate commands are refused by the engine.

## Wear OS

Same package + signing key, `standalone=false` (companion app; the
phone does all Ford work — tokens never leave the phone).

Install: with the watch paired, use the Wear OS / Galaxy Wearable app's
app list if it offers Car Remote, or sideload:
`adb connect <watch-ip>:5555` (watch Developer options → Wireless
debugging) then `adb install -r v2.0carremote-wear.apk`. Then add the
**Car Remote tile** from the watch's tile editor.

Watch app: car picker, state (running/locked/fuel + age + shut-off
countdown) synced from the phone, big Start/Extend/Stop and
Lock/Unlock (capability-gated), animated sending ring, success check /
failure shake, ambient-mode dim static state, rotary-crown scrolling.
Relay: watch → `/carremote/command` {vin, command}; phone executes and
replies `/carremote/result`; phone publishes vehicles + capabilities +
state on `/carremote/state` (DataClient) on change/refresh and on watch
`/carremote/sync`. Clear messages for phone unreachable / signed out /
unsupported car. Tile (v4.0 shortcuts grid): one-tap Start/Extend,
Stop while remote-started, Lock and Unlock for the default supported
car + silhouette/state/countdown; tap launches a watch activity that
messages the phone through the same relay and shows the result.

## How it works (unofficial Ford API)

Ford has no public API for this. The protocol follows the open-source
implementations **marq24/ha-fordpass** (Home Assistant integration,
actively maintained, v2026.x) and **tatsh/pyfordpass**:

1. Azure AD B2C authorize with PKCE:
   `https://login.ford.com/{tenant}/B2C_1A_SignInSignUp_en-US/oauth2/v2.0/authorize`
   client_id `09852200-05fd-41f6-8c21-d36d3497dc64`,
   redirect `fordapp://userauthorized`, scope `{client_id} openid`,
   plus `ford_application_id`, `country_code=USA`, `language_code=en-US`.
   Login happens in a WebView on Ford's own page; the redirect code is
   intercepted. Credentials never touch our UI.
2. Code exchange at `.../oauth2/v2.0/token` → B2C access token.
3. CAT mint: `POST https://api.foundational.ford.com/api/token/v2/cat-with-b2c-access-token`
   body `{"idpToken": ...}`, header `application-id: BFE8C5ED-D687-4C19-A5DD-F92CDFC4503A`
   → CAT `access_token` (~30 min) + `refresh_token` (~6 months).
4. CAT refresh: `POST .../api/token/v2/cat-with-refresh-token`
   body `{"refresh_token": ...}` (rotates).
5. TMC bearer: RFC 8693 token exchange
   `POST https://accounts.autonomic.ai/v1/auth/oidc/token`,
   `client_id=fordpass-prod`, `subject_issuer=fordpass`,
   `subject_token` = CAT refresh token.
6. Garage: `GET https://api.vehicle.ford.com/api/fpcpl-user-garage-service/v1/user/garage`
   headers `auth-token: <CAT>`, `application-id`, `country-code: USA`,
   `locale: en-US`. Response carries vin, nickName, profile
   (year/make/model), capabilities (remoteStart/remoteLock as
   Display/NoDisplay), userAuthStatus.
7. Commands: `POST https://api.autonomic.ai/v1/command/vehicles/{vin}/commands`
   `Authorization: Bearer <TMC>`, body
   `{"properties":{},"tags":{},"type":"remoteStart|cancelRemoteStart|lock|unlock","wakeUp":true}`.
   **Extend is the same `remoteStart` wire command** — verified in
   ha-fordpass (`extend_remote_start()` literally calls
   `vehicle.remote_start()`) and pyfordpass docs; Ford's server
   distinguishes start vs extend from current vehicle state.
8. Confirmation + state: poll the telemetry snapshot (above) every 5 s
   up to 90 s for the command state (`<type>Command` →
   `value.toState` = SUCCESS / COMMAND_SUCCEEDED_ON_DEVICE /
   COMMAND_FAILED_ON_DEVICE / EXPIRED / …), with `ignitionStatus` as a
   secondary start signal. ha-fordpass waits on a websocket for the
   same state; **this REST-snapshot confirmation remains the least
   certain step** — if the snapshot doesn't include command states, the
   app reports "sent but not confirmed" rather than false success.

Tokens are stored AES-256-GCM encrypted with an Android Keystore key.
No background polling: Ford is only contacted on tap/shortcut/refresh.

## Account-lock risk — use a secondary account

Unofficial clients can trigger temporary Ford account locks (both
source projects warn about this). Recommended setup:

1. Create a second Ford account with a spare email.
2. In the Ford app on your main account, invite that email as an
   additional driver for both cars.
3. Accept the invites (sign into the Ford app / web as the second
   account once), confirm both cars show as authorized.
4. Sign into Car Remote with the second account.

## Mustang not starting in the Ford app

As of Dec 24, 2026 only the Escape remote-starts in the Ford app. The
app shows whatever capability Ford reports for the Mustang and hides
Start everywhere if unsupported. To try enabling:

1. Ford app → add vehicle by VIN (2020 Mustang GT Premium).
2. In the car, accept the FordPass Connect activation prompt on the
   SYNC screen (car must be on, in coverage).
3. Enable remote features in the Ford app / vehicle settings.
4. If the Mustang is a manual transmission, it can never remote-start
   (Ford only offers it on automatics) — lock/unlock may still work.
5. Then Refresh garage in Car Remote — controls reappear automatically.

## Safety

Remote-start only in ventilated areas, never an enclosed garage.
Check local idling laws. In-app Unlock asks for confirmation
(Start doesn't, since v3.2); shortcut/routine/widget/watch/tile/
assistant/deep-link triggers execute immediately (that's their
purpose) and always post a result notification.

## First test (v2.0)

1. Install `v2.0carremote.apk` over v1.0 — sign-in should persist.
2. Open the app: both cars show state (compare fuel/lock/odometer
   against the Ford app). Mustang shows **no Start** if Ford still
   reports no remote start.
3. Standing where you can see/hear the Escape: Start in-app, watch
   Sending → Waiting for car → checkmark; countdown ring + Now Bar
   notification appear with off time. Tap **Extend** (in-app or Now
   Bar) and confirm the off time moves; then Stop.
4. If the countdown doesn't reach the Now Bar pill: Developer options
   → "Live notifications for all apps" on, start again.
5. Add all 4 widgets; tap Start on the Escape widget and watch the
   Sending spinner → check; check the Mustang widget hides Start.
6. Add/refresh the QS tiles: Escape tile shows state, tap starts, tap
   again while running extends. Mustang tile is lock/unlock or
   unavailable.
7. Install `v2.0carremote-wear.apk` on the watch, open it (state
   syncs from phone), Start the Escape from the watch; add the tile
   and tap Start/Extend there.
8. Run your existing Modes and Routines routine — it should still
   work, and the shortcut list should now match capabilities
   (Start/Extend/Stop Escape + Lock Mustang if Mustang can't start).

## v3.0 note

Shortcut icons are Raymond's black silhouette line-art (Mustang top,
Escape bottom) recolored ice-white on dark discs; widget glass
bodies are neutral charcoal translucent (much less blue), frosted
edges dim ice, app cards dialed down to match.

## v2.9 note

Widget layout fix: medium/large buckets use compact headers,
single-line ellipsized state/detail, and weighted button rows, with
honest bucket thresholds (car large ≥330×300dp, medium ≥250×200dp;
garage large ≥330×270dp; quick large ≥250×250dp) — all buttons,
including the bottom Lock/Unlock row, fit at every widget size.

## Disclaimer

Unofficial project, not affiliated with Ford Motor Company. It uses
Ford's undocumented cloud API, which Ford may change or block at any
time; use at your own risk (see account-lock warning above).

## License

MIT — see [LICENSE](LICENSE).
