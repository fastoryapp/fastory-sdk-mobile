# fastory_sdk_example

The SDK's Flutter demo app: a dark club app whose bottom bar carries **Home · Calendar · Games ·
Members · SDK · Profile**. Home, Calendar and Profile are decorative — they exist so the SDK is
exercised inside something shaped like a real app rather than a button on a blank screen.

**Games and Members are actions, not destinations.** Tapping one opens its surface over the current
tab and the selection never moves, so there is no intermediate screen and closing lands back where
you were. They are the entries a fan would use; the *SDK* tab is the one a developer uses.

**The SDK tab is the reason the demo exists.** Every public method has a control in it and every
piece of state the SDK hands back is on screen, so the whole public API can be exercised without
editing a source file.

## The SDK tab

| Section | Holds | What to watch |
|---|---|---|
| **Runtime** | declared SDK version, environment, identifier in use, locale in force, the `prewarm` set, whether it declares `handlesLoginRequests`, configured yes/no | `identifier` says whether you are on a publishable key or the deprecated slug; `prewarm` is `hub,membership` here because the example opens both — the SDK's own default is the hub alone; `handlesLoginRequests` is declared here, where the SDK's default is `false`, under which the pages show no sign-in or sign-out entry |
| **Hub** | `openGames()`, `close()`, and a toggle that fires `close()` 3 s after opening | The hub covers the screen, so `close()` is only observable when armed first |
| **Membership** | `openMembership()`, the same call the Members entry makes, plus `openMembership(sequenceId)` on a named sequence | Both need a publishable key; the named-sequence control is disabled until `FASTORY_MEMBERSHIP_SEQUENCE_ID` is set, and `close()` in *Hub* dismisses whichever surface is showing |
| **Appearance** | the `theme` hint, switchable at runtime | Switching re-runs `configure()`; the web side does not read the hint yet |
| **Identity** | the three `identify` modes, `logout`, `setHostTokenProvider`, `setHostTokenResultProvider` (a provider answering unavailable) and `trackActivity` | All three modes are live. `anonymous` resolves at once. `fanId` opens the Fastory login in the system browser and comes back resolved, or with `login_cancelled` when the fan dismisses it — except on Android with the runner `flutter create` writes, whose application id `com.fastory.example.fastory_sdk_example` holds an underscore the login cannot return to: there `fanId` answers `invalid_application_id` at once, as it would in any app with such an id, and to try the sign-in you set, in `android/app/build.gradle`, an application id without an underscore that your publishable key allows; kill the app and launch it again, and Games and Members open signed in as that fan with no browser — the log shows no new `identityResolved`, since nothing was resolved again — until `logout` signs them out. `hostToken` sends a sample assertion signed by nobody, so the exchange refuses it with `identify_rejected`; an assertion your backend signs, set as `FASTORY_HOST_TOKEN`, resolves. `fanId` and `hostToken` need a publishable key: on the placeholder slug both answer `identify_mode_unavailable`. `trackActivity()` declares a sample activity, `article_read`, for the identified fan, and answers `fan_not_identified` while there is none; an activity that earns no star comes back as `FastoryActivityNotCredited`, logged with its reason |
| **Bridge reply** | the standing answer the SDK would give a game asking for the fan right now — the token `setBridgeReply` set, `fan session — set by the SDK` once `fanId` or `hostToken` resolves, or none — editable | Set it *before* opening the hub: the game asks while it boots. The SDK sets and drops it too — `logout()`, a change of fan, an `identify` that fails past its pre-flight checks, `FastoryIdentityRevoked` and a replacing `configure()` drop it — and nothing reads it back, so the row follows those points and the log shows each change. The SDK never hands the fan's session token to the host, so the row names it rather than shows it. Two changes it cannot follow: while a fan is signed in, each renewal of their session puts the session back without telling the host, so a value set or cleared here lasts only until the next one; and a fan restored at launch is not visible from Dart, so the row cannot show the session the SDK sets for them, nor that an anonymous `identify` signing them out drops a value set here |
| **Last message** | the most recent message received from web content | A Fanzone posting `fastory:ready` lands here. The example sets `handlesLoginRequests`, so a sign-in entry tapped in the hub, the panel or a game sends `fastory:login-requested`, and a sign-out entry `fastory:logout-requested`: both land here too. A Flutter dialog would draw under the hub or the panel, which are native screens, so the example first calls `close()`, then shows a dialog offering the `identify` modes of *Identity*, or asking to *Sign the fan out*, then reopens the surface the fan was on — the hub, or the panel on the same sequence. Pick a mode and the fan comes back signed in; only *Sign out* calls `logout()`, and they come back signed out; cancel and they come back as they were, with no `identify` or `logout()` |
| **Last error** | the most recent failure, as its machine-readable code | The code is what a host branches on, so the code is what is shown |
| **Activity** | the running log | The only place the *ordering* of calls, results and events is visible |

Activity glyphs: `→` call · `↩` result · `←` event · `✕` failure.

A refused call never takes the app down — it lands in *Last error* with its code and in the log
as a `✕` line.

## Version

The version in `pubspec.yaml` and the `kDeclaredSdkVersion` constant shown in *Runtime* always match
the version this package ships, so the console never reports a stale one.

## Requirements

- Flutter on the stable channel. The iOS build resolves the plugin through Swift Package Manager,
  Flutter's default, and needs nothing else; CocoaPods only if you disable Swift Package Manager.
- **The JDK Flutter builds Android with.** When Android Studio is installed, Flutter picks the JDK
  bundled with it before `JAVA_HOME`; `flutter config --jdk-dir=<path>` points Flutter at the one
  you want. That setting is global to Flutter on the machine, not to this project.
  `flutter doctor -v` shows the JDK in use under *Java binary at*.
- An iOS simulator, and an Android emulator or device (API 24 or newer). On an Apple Silicon Mac the
  emulator needs an `arm64-v8a` system image.

Two things about the first Android run. It downloads about 3 GB — the NDK and the latest SDK
platform the generated runner requires — so the app appears only once that download is done: a
long wait, not a hang, and later runs skip it. And `flutter doctor` may report *Android
license status unknown* with the licences accepted, because recent Android command-line tools
replaced the command it queries: if the Gradle build runs, the licences are fine.

## Unversioned native runners

Only `pubspec.yaml`, `lib/main.dart`, `fonts/` and this README are versioned.
`fonts/DemoGlyphs.ttf` is a one-glyph subset of Noto Sans Math (SIL Open Font License, see
`fonts/OFL.txt`) that renders the `↩` result glyph as text; Flutter would otherwise draw it with the
colour emoji font. The `android/` and `ios/` runners are regenerated by `flutter create .`:

```bash
flutter create --org com.fastory.example --platforms android,ios .
```

Then three mandatory tweaks — the second one only with CocoaPods:

1. **Android** — in `android/app/build.gradle` (or `.kts`), replace the default `minSdk` and declare
   the redirect placeholder the system-browser login needs (the build fails at manifest merge
   without it):

   ```
   minSdk = 24
   ```

   and, at the end of the file, the placeholder derived from each build's application id:

   ```groovy
   androidComponents {
     onVariants(selector().all()) { variant ->
       variant.manifestPlaceholders.put(
         "appAuthRedirectScheme",
         variant.applicationId.map { it.toLowerCase(Locale.ROOT) }
       )
     }
   }
   ```

   In `build.gradle.kts`, add `import java.util.Locale` and write `it.lowercase(Locale.ROOT)`.

2. **iOS, with CocoaPods** — with Swift Package Manager disabled, Flutter writes an `ios/Podfile`:
   uncomment and pin the platform. With Swift Package Manager there is no Podfile and nothing to
   pin.

   ```ruby
   platform :ios, '15.0'
   ```

3. **iOS** — in `ios/Runner/Info.plist`, declare the bundle identifier as a URL scheme so the
   `fanId` login can return to the app:

   ```xml
   <key>CFBundleURLTypes</key>
   <array>
     <dict>
       <key>CFBundleURLSchemes</key>
       <array><string>com.fastory.example.example</string></array>
     </dict>
   </array>
   ```

   and align `IPHONEOS_DEPLOYMENT_TARGET` to `15.0` in Xcode if needed.

## Configure (optional)

Without any configuration the demo runs on the placeholder fanzone slug — it builds and launches,
but the hub has nothing real to show. To point it at a real fanzone, give it a publishable key:

```bash
cp fastory.local.example.json fastory.local.json
# fill in FASTORY_PUBLISHABLE_KEY, keep FASTORY_ENVIRONMENT on staging
```

`fastory.local.json` is gitignored — a publishable key must never reach a commit. Create the key in
the back-office under **Fanzone > Settings > Mobile SDK**: staging mints `fpk_test_` keys, production
mints `fpk_live_` ones, and `configure` rejects a key from the other environment before any network
call.

Two more fields, both optional. `FASTORY_ENVIRONMENT` set to `development` with
`FASTORY_DEVELOPMENT_BASE_URL` naming the https base URL the SDK targets — the key exchange then goes
to `/sdk/auth/bootstrap` under that base URL. `FASTORY_LOCALE` is forwarded to `FastoryConfig` as is
and shown in *Runtime*. `development` without a URL is a configuration `configure()` refuses, and the
console shows the refusal instead of crashing.

`FASTORY_MEMBERSHIP_SEQUENCE_ID` is optional too. Name one of the workspace sequences and the
*Membership* section gains a control that opens the panel on it; leave it empty and that control
stays disabled, saying so on its own label. The panel's default screen is what the plain
`openMembership` control opens either way.

`FASTORY_HOST_TOKEN` is optional as well. It holds an assertion your backend signed, which the
console's `hostToken` controls send instead of the unsigned sample, so the exchange can resolve a
fan. It is single-use and short-lived: sign it just before running.

## Run

```bash
flutter pub get
flutter run                                          # placeholder slug
flutter run --dart-define-from-file=fastory.local.json   # real fanzone
```
