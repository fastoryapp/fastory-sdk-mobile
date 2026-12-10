# Changelog

All notable changes to the Fastory Mobile SDK are documented in this file.
Format: [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) · Versioning: [SemVer](https://semver.org),
tags `sdk-vX.Y.Z`.

## 0.6.1

A fan you identified with a host token now stays signed in when your provider or our servers cannot
answer right now: your provider can say so, and the SDK tries again later on a growing delay. On
Android, `FastoryFanId` refuses at once an application id the sign-in cannot return to; the iOS SDK
ships its own privacy manifest; and the integration guide gains a store submission checklist.

### Added

- **A store submission checklist in the integration guide.** *Store submission checklist* in
  `README.md` at the repository root lists what the SDK brings to your app's review on the App Store
  and Google Play: the data it handles, for your privacy label and data safety form, what its
  privacy manifest declares, its permissions and network hosts, the sign-in redirect, its WebViews
  and cookies, and its R8 rule.
- **A privacy manifest in the iOS SDK.** The SDK now ships its own `PrivacyInfo.xcprivacy`, through
  Swift Package Manager and CocoaPods alike: your app's privacy manifest no longer needs to declare
  the SDK's use of `UserDefaults`; keep any entry your app needs for its own use. The manifest
  declares that API with the reason `CA92.1`, and two collected data types linked to the fan, for
  your app's functionality and not for tracking: a user ID and product interaction. The data you
  put in an activity's metadata and the claims your host token carries, such as a verified email,
  stay yours to declare.
- **A host token provider can say it cannot answer right now.** `setHostTokenResultProvider`
  registers a provider that answers with a `FastoryHostTokenResult`: a token, `unavailable` when it
  cannot get one right now (no network, your backend down), or `refused` when the fan is no longer
  signed in to your app. `unavailable` keeps a fan you identified with a host token signed in, with
  their activities queued, emits nothing, and the SDK asks again later; `refused` signs the fan out
  with `identityRevoked` and the reason `expired`. It shares the slot of `setHostTokenProvider`:
  registering either replaces the other. A printed answer names its case, never the token.

### Changed

- **A renewal that the server or your provider could not answer now backs off.** When a fan's
  session could not be renewed because our servers did not answer, answered the sign-in exchange
  with a `429` or a `5xx`, or answered the exchange of your publishable key with a `5xx`, or your
  provider answered `unavailable`, the SDK tries again after 30 seconds, then twice as long after
  each attempt that fails the same way, up to 5 minutes, and not before a `Retry-After` of up to an
  hour the server sent. Before, it tried again every 30 seconds whatever the server
  answered. Many devices behind one network address, as in a stadium, no longer come back
  together.
- **A host token provider that throws or times out no longer signs the fan out.** A provider that
  throws before answering (Android, Flutter), and on Flutter a provider whose answer fails to cross
  to the native side or does not arrive within 15 seconds, now answers `unavailable`: the fan stays
  signed in and the SDK asks again later. Only a provider's first answer counts. Before, on Flutter each
  signed the fan out with the reason `expired` and erased their queued activities, and on Android an
  exception a provider threw synchronously crashed the app. A provider that means "this fan is
  signed out" must return `null` from `setHostTokenProvider`, or `refused` from
  `setHostTokenResultProvider`.
- **On iOS, a revocation under way when you call `logout()`, `identify` or `configure()` is still
  reported.** When the SDK revoked a fan's session and your app called `logout()`, `identify`, or
  `configure()` with a different configuration, before the SDK had finished erasing that fan's web
  data, the host never got `identityRevoked`. It now arrives, once, before anything that call
  announces, as on Android. `logout()` itself still emits nothing.
- **On Android, `FastoryFanId` now fails at once when the sign-in could not come back to your app**,
  with the new code `invalid_application_id`, before any browser opens; the fan you had stays signed
  in, or anonymous, as before the call. Until now the sign-in opened and never came back: the browser
  stayed on its loading screen, and `identify` ended with `login_cancelled` minutes later. Your
  application id is the sign-in's return scheme, which the sign-in page lowercases and cannot use at
  all with an underscore (`_`):
  - with an underscore, use an application id without one to sign fans in with `FastoryFanId`.
    `flutter create` gives one to every project whose name has one, for example `com.example.my_app`.
    Support for such ids is planned;
  - otherwise, declare the `appAuthRedirectScheme` placeholder as the lowercased id each build runs
    under, its `applicationIdSuffix` included: *Requirements* in `README.md` has the Gradle block.
    An uppercase letter left as it is, or a debug build's `.debug` missing from a placeholder set in
    `defaultConfig`, now gets this error instead of a sign-in that never returns. If your
    placeholder already matched, nothing changes for you.

  The error message says which case applies. The other modes, and iOS, are not affected.

- **On Android, an answer with no body to a sign-in exchange is read from its status, as on iOS.**
  A `4xx` other than `429` with no body to a host token renewal now signs the fan out with the reason
  `rejected`, and `identify`, with a host token or with `FastoryFanId()`, now fails with
  `identify_rejected` on any answer other than a `2xx`, body or not. Before, such an answer read as a
  network failure.

### Fixed

- **Install steps in the integration guide.** The Swift Package Manager manifest example now names
  the `FastorySDK` product in your target, without which `import FastorySDK` does not resolve, and
  declares iOS 15; the Flutter install now says that Android needs the `appAuthRedirectScheme`
  placeholder before the app builds; and the method table and the plugin's channel list now include
  `trackActivity`.
- **A `hostToken` fan is no longer signed out when the server is briefly busy.** When the SDK
  renewed the session of a fan you identified with a host token and the server answered `429` or a
  `5xx` to the exchange of your provider's token, the fan was signed out, with an `identityRevoked`
  event whose reason was `rejected`, and the activities they had declared were erased. Such an
  answer now keeps the fan identified and their activities queued, emits nothing, and the SDK tries
  again later, as it already did when the exchange got no answer, and for a fan signed in with
  `fanId`. Any other `4xx` still revokes the fan as before.
- **A `hostToken` fan restored at launch is no longer signed out when the server is busy.** Before
  renewing that fan's session, the SDK exchanges your publishable key for its workspace. When that
  exchange got a `5xx` or a `429`, the fan was signed out with the reason `rejected` and
  their activities were erased; and when it got no answer, the SDK kept the fan but reused that
  failure until the next launch, so their session never came back meanwhile. A `5xx` or no answer
  now keeps the fan identified with their activities queued, and the SDK exchanges the key again at
  its next try in the same launch. A `429` keeps the fan and their activities too, and the SDK does
  not retry it on its own before the next launch. A key the server refuses still signs the fan out.
- **A `hostToken` fan is no longer signed out offline because the provider cannot reach your
  backend.** When the SDK asked your provider for a fresh token while the device was offline, a
  provider that could not mint one could only return `null` or, on Flutter, throw or answer too
  late, and each signed the fan out and erased the activities they had declared offline. Answer `unavailable` from
  `setHostTokenResultProvider`, or, on Android and Flutter, let the provider throw, and the fan stays
  signed in until the network is back.
- **On iOS, the same fan identified again while the SDK revokes them is announced.** When the SDK
  revoked a fan's session and your app identified the same fan again before the SDK had finished
  erasing that fan's web data, neither `identityRevoked` nor `identityResolved` arrived. You now get
  `identityRevoked`, then `identityResolved` for the fan identified again, in that order, as on
  Android.
- **On iOS, a session renewed while `logout()` erases no longer outlives the signed-out fan.** It
  stayed behind, ready to be served to a game or restored at the next launch.
- **The integration guide now names both ways the Flutter plugin's iOS side takes AppAuth.** Each
  comes with its own version constraint: `AppAuth-iOS` up to the next minor from 1.7.5 through Swift
  Package Manager, and the `AppAuth` pod `~> 1.7` through CocoaPods. It used to name the pod only.
- **A hub or a panel on screen reloads when the same fan signs in another way.** When a fan you
  identified with a host token signed in with `fanId`, or the reverse, the SDK cleared the page's
  cookies but did not reload it, so the page stayed on screen without the fan's session. It now
  reloads once, signed in as that fan, as it does for a change of fan. On iOS, the same fan
  identified again while a lapsed session was being cleared now reloads the page once too, as on
  Android.
- **A `hostToken` fan is no longer signed out when the refresh of their session meets a busy server
  and your app registered no provider.** Shortly before a fan's session expires, the SDK refreshes
  it. When that refresh got no answer, a `429` or a `5xx`, and your app had registered no host token
  provider, the fan was signed out at once, with an `identityRevoked` event whose reason was
  `expired`, and the activities they had declared were erased, although their session was still
  valid. The SDK now keeps the fan identified with their activities queued, emits nothing, and
  refreshes again after 30 seconds, then on the same growing delay as its other renewals, and not
  before a `Retry-After` of up to an hour the server sent. With a provider registered, or for a fan
  signed in with `fanId`, nothing changes: the SDK goes on to your provider, or to the fan's refresh
  token, at once. A session that does expire with no provider still ends with `expired`, when the
  server refuses its refresh: until the server refuses it, the fan stays identified.

## 0.6.0

Your app can now declare its fan's activities on all three channels, for Fastory to credit even
offline; the Flutter plugin resolves through Swift Package Manager and leaves its Kotlin to your
build; and the last `identify`, `logout()` or `configure` you call now decides which fan is
identified.

### Breaking

- **The plugin needs Flutter 3.44 or later (Dart 3.12), up from 3.10 (Dart 3.0).** On an older
  Flutter, `flutter pub get` refuses this version: upgrade Flutter, or stay on the previous release
  until you can. Flutter 3.44 is the first release whose Gradle plugin applies the Kotlin Gradle
  plugin for a plugin that does not apply it itself — what this plugin now relies on, see *Fixed*.
  The native iOS and Android channels are not concerned.
- **Dart: `FastoryEvent` gains `FastoryActivityNotCredited`.** `FastoryEvent` is sealed, so an
  exhaustive `switch` over it with no `default:` stops compiling until you add a case for the new
  event, or a `default:`. Nothing you already call changes.

### Added

- **Native iOS: your app can declare its fan's activities, to be credited even offline.**
  `Fastory.trackActivity(_:metadata:)` declares one activity of the identified fan — an article
  read, a video watched, a presence at the stadium — and returns at once. The SDK keeps up to 100 of
  them for 7 days on the device, for that fan, and sends each one with the fan's session as soon as
  it can: after each call, when the app becomes active, and on a timer from 30 seconds to 15
  minutes, with no connectivity watching and no new permission. An activity sent twice is credited
  once. A refused call throws a `FastoryActivityError` carrying its `code`; an activity that leaves
  without a star — a daily cap, no season in progress, a refusal, a full queue, 7 days without
  being sent — is reported once through `fastoryActivityNotCredited(_:)`, a new
  `FastoryEventsDelegate` method with an empty default, so your delegate keeps compiling.
  `logout()` and a change of fan erase the queue without reporting it (spec § 14).
- **Flutter: `Fastory.trackActivity(type, metadata: …)` declares an activity of the identified fan
  for Fastory to credit, network or not.** It completes at once; the SDK keeps the activity on the
  device for that fan — at most 100 activities, each for 7 days — and sends it while the app is in
  the foreground, retrying on a timer, with no network watching and no new permission. A refusal is
  a `PlatformException` carrying `not_configured`, `fan_not_identified`, `invalid_activity_type` or
  `invalid_activity_metadata`. `FastoryActivityNotCredited` reports each activity that earned no
  star, with its `FastoryActivityNotCreditedReason`: a daily cap, no season in progress, a refusal,
  a full queue or an activity that waited too long. See *Activities* in the plugin README.
- **The plugin resolves through Swift Package Manager on iOS.** `flutter build ios` no longer prints
  *"The following plugins do not support Swift Package Manager for ios"* for `fastory_sdk`, nor
  announces that it will become an error, and the plugin no longer needs CocoaPods: an app on Swift
  Package Manager — Flutter's default since 3.44 — whose other plugins do not need it either builds
  without CocoaPods installed. Nothing to change on your side: Flutter picks the
  plugin's package up at the next build, and an app that resolved it through CocoaPods is switched
  over by that build. CocoaPods remains supported: with Swift Package Manager disabled, the podspec
  resolves as before.
- **Native Android: `Fastory.trackActivity(type, metadata)` declares your fan's activities, and
  Fastory credits them, network or not.** The call returns at once; the SDK keeps up to 100
  activities for 7 days on the device, across app restarts, and sends each one as soon as your fan's
  session and the network allow — with no new permission and no connectivity watching — under an
  identifier of its own, so an activity sent again is credited once. Your
  `FastoryEventsListener.onActivityNotCredited` hears of each activity that earned no star, with its
  reason. A refused call throws `FastoryActivityException` carrying its `code`. See the integration
  guide's *Activities* section (spec § 14).

### Changed

- **On iOS the membership panel runs to the bottom edge of the screen, like the hub.** It used to
  end above the home indicator, on a plain band — black in dark mode, white in light mode — that
  showed under the panel's page. The panel now reaches the bottom edge, its page keeping its last
  content clear of the indicator itself, and its error view reaches that edge too, its message and
  Retry still centred in the safe area. The top and the sides do not change (spec § 8). Nothing
  changes in your code.
- **On iOS the band under the status bar takes the page's colour.** On the hub and the membership
  panel, the strip behind the time and the battery was white in light mode and black in dark mode,
  whatever the page's colours. It now takes the colour the page declares as its theme colour — the
  club's colour at the top of the panel — and the status bar text turns light or dark to stay
  legible over it. A page that declares no colour keeps the plain band, and an app that sets the
  status bar style itself keeps the band it had (spec § 8). Nothing changes in your code.

### Fixed

- **A game left open no longer stays anonymous, or keeps a session our servers refuse, after you
  identify the same fan again.** A game reads the fan's session when it loads, and the SDK told it to
  read it again when you identified a different fan, never the same one. So a game opened while your
  fan had no session — restored at launch with a session that never came back, or after you cleared
  the bridge answer with `setBridgeReply` — stayed anonymous after you identified them again. And a
  game opened before a new `FastoryFanId()` sign-in of the same fan kept the session it had read,
  which that sign-in ends on our servers. Every `identify` that gives the fan a session now tells the
  open games to read it again, whether or not the fan changed (spec § 13.9.2), so a game opened
  anonymous turns signed in without being reopened. Everything else a same-fan `identify` does is
  unchanged: no open hub or panel reloads, and `identityResolved` arrives exactly as before. If you
  call `identify` for the same fan repeatedly, each open game asks for its session again each time.
  Nothing changes in your code.
- **Building an Android host no longer warns about the plugin's Kotlin setup.** `flutter build apk`
  printed *"Your app uses the following plugins that apply Kotlin Gradle Plugin (KGP): fastory_sdk"*,
  a deprecation Flutter has announced will become a build failure, and an app that turned
  `android.builtInKotlin` on failed to build with the plugin. The plugin now leaves its Kotlin to your
  build — Flutter's Gradle plugin, or AGP's built-in Kotlin — so the warning is gone, both settings
  build, and the build keeps working once Flutter makes the warning an error. Nothing to change in
  your Gradle files.
- **On iOS, a fan you identify right after `logout()` stays identified.** `logout()` completes once
  it has erased the fan's web data, which can take a moment. An `identify` that resolved within that
  moment reported success, and then the sign-out's end left no fan identified: `Fastory.identity`
  read `nil`, no event said so, and the fan's activities waited without being sent. An `identify`
  you call after `logout()` now decides: the fan it identified stays identified, and a hub or
  membership panel on screen reloads signed in as that fan (spec § 2.6.1). Android was not
  affected. Nothing changes in your code.
- **An `identify` answer that arrives after a later call no longer changes the fan identified.**
  When an `identify` was still waiting for our servers, or for the system browser, and you called
  `logout()`, `identify` again or `configure` with another configuration, its late answer still
  applied: a success could sign back in the fan you had just signed out, with its session and an
  `identityResolved`, and a failure could sign out the fan you identified after it. The last call now
  decides: the late answer changes nothing and emits no event, and its completion still reports that
  call's own outcome — so read the identity in force from `Fastory.identity` on iOS and Android once
  your latest call has completed, or from that call. The fan that late answer was replacing may stay
  signed out until you identify it again, and an `identify` refused before it starts supersedes
  nothing. On iOS, a fan you identify again right after `logout()` is announced with
  `identityResolved`, as on Android (spec § 2.6.1), and so is an anonymous `identify` right after a
  `logout()` from anonymous. Nothing changes in your code.
- **A hub or membership panel on screen reloads once, after the last identity change.** When
  identity calls overlapped, the surface on screen could reload while another call was still
  clearing the fan's web data — on Android, a fan identified right after `logout()` did — and lose
  the session the page had just adopted. It now reloads once, as the fan in force, when the last
  clearing completes; a clearing still running after 10 seconds stops delaying the reload another
  change owes (spec § 7). Nothing changes in your code.

### Known limitation

- **On Android, the `fanId` sign-in never completes when your `applicationId` contains an
  underscore (`_`).** `flutter create` gives one to every project whose name has one, for example
  `com.example.my_app`. The return address of the sign-in is built from your application id, and a
  URL scheme cannot contain `_`, so the browser's sign-in page never hands the fan back to your app:
  it stays on its loading screen, and `identify` ends with `login_cancelled` minutes later. Until a
  later version handles it, sign fans in with `fanId` only from an Android app whose
  application id has no underscore. The other identification modes, and iOS, are not affected: a
  bundle identifier cannot contain `_`.

## 0.5.2

A game on screen now follows the fan when an `identify` fails, and a renewal of the previous fan
no longer lands on the fan you just identified. On iOS, a `FastoryHostToken` fan restored at launch
gets their session back from a provider you register after `configure`, as on Android. A game link
keeps its own parameters as written on iOS, and on Android a game opened from another game is loaded
and attributed like one opened from the hub. Nothing you call changes signature, and nothing in your
code has to change; on Android, a provider you register after `configure` is now asked right away —
see *Changed*.

### Changed

- **On Android, registering a provider after `configure` asks it right after, on the next turn of
  the main thread, for a `FastoryHostToken` fan restored without a session**, rather than at the next
  opening of the hub or the panel. A provider that answers `null` then drops the fan to anonymous
  with `FastoryIdentityRevoked(reason: expired)` at its registration instead of at that opening. Until a
  provider is registered, nothing changes on either platform: the fan stays identified without a
  session, the surfaces show them anonymous, and no `FastoryIdentityRevoked` is emitted.

### Fixed

- **A game on screen no longer keeps the session of a fan whose `identify` just failed.** When an
  `identify` failed after it had started resolving the fan — `login_cancelled`, `identify_rejected`
  or `identify_network_error` — the SDK signed the previous fan out and stopped handing their session
  to the games, but a game already open was not told and went on as that fan. It is now told the way
  it is after `logout()`: it asks for the session again, learns there is none, and carries on
  anonymous. A failure while no fan was signed in and no `setBridgeReply` value was set leaves an open
  game as it was, and a call refused before anything was attempted — `not_configured`,
  `invalid_host_token`, `identify_mode_unavailable` — still changes nothing, for your fan or the
  games. Nothing to change in your code.
- **iOS: the parameters a game link carries now reach the game exactly as written.** When it added
  its own parameters to a game's address (`embed`, `utm_source`, `consent`, and the `locale`, `theme`
  and `hostLogin` your configuration adds), the SDK on iOS rewrote the encoding of those the link
  already carried: an encoded `+` (`%2B`) arrived as a bare `+`, which the game reads as a space, so
  a value carrying one — a code, a token — reached the game altered, and other encoded characters
  such as `%2F` were rewritten too, while Android kept them. The link's own parameters now arrive
  untouched, on both platforms; only the ones the SDK adds or replaces change (spec § 3.3).
- **Android: a game opened from another game is now loaded and attributed like one opened from the
  hub.** A game your fan opened from a game already in the sheet — by a link, or by a window that
  game opens — loaded on the bare address it was given: without `embed`, `consent`, your `locale`,
  `theme` and `hostLogin`, and counted under whatever `utm_source` its link carried rather than `sdk`.
  It now carries the same parameters as on iOS, `utm_source=sdk` included, so such games now show up
  as SDK traffic in your statistics (spec § 3.3, § 4.2).
- **On iOS, a `FastoryHostToken` fan restored at launch gets their session back from a provider you
  register after `configure`.** The SDK asked your provider for that fan only when `configure` ran,
  so a provider registered later went unasked until the next launch, and the hub, the panel and the
  games showed the fan anonymous meanwhile. It is now asked right after you register it, on the next
  turn of the main thread, and at each opening of the hub or the panel while the fan still has no
  session, as on Android. It is never asked for a fan who has a session, a `FastoryFanId` fan or an
  anonymous SDK, nor twice at once.
  Registering the provider before `configure` stays the way to have the session back soonest.
  Nothing to change in your code.
- **A fan you identify no longer gets the previous fan's session.** A renewal of the previous fan
  still in flight when your `identify` resolved was applied to the fan you had just identified: on
  both platforms, a background refresh of the previous fan's session replaced theirs, and the
  previous `FastoryFanId` fan's stored token could be presented in their place; on iOS, a renewal
  that switched fans could put the previous fan back; and on Android, opening the hub or the panel
  during the `identify` could have the `FastoryHostToken` fan restored at launch take their place.
  Such an answer is now ignored once the `identify` has resolved or failed, whatever it says, and a
  renewal the fan you identified needs meanwhile still takes place once that answer is in. Nothing to
  change in your code.

## 0.5.1

A page's request to sign the fan out joins its request to sign them in, under the same declaration,
the membership panel shows the fan you identified and follows them as the hub does, and a fan who
signed in with `FastoryFanId` stays signed in from one launch of your app to the next; alongside, a
game opened from the hub is now counted as SDK traffic. A native Android app gets a channel of its
own: the Kotlin core, on Maven Central — see *Added*. Nothing you call changes signature, and no
name the specification declares moves; native names it never declared are withdrawn — see
*Breaking*. **If you declare `handlesLoginRequests`, listen for `fastory:logout-requested` too**, and
**if you declare the data your app stores on the device, add the identifier the SDK now keeps for a
`FastoryFanId` fan** — see *Changed*. A fan who signed in with `FastoryFanId` under 0.5.0 is signed
out once by the update.

### Breaking

- **Native: names that were public without being part of the API are withdrawn.** Every name the SDK
  declares keeps working, unchanged; what goes is a set of names the Swift and Kotlin code made
  public without the specification ever declaring them, before the Android core's first publication
  on Maven Central — in this same release — where a version cannot be withdrawn.
  On Swift: `URLPolicy`, `NavigationDecision`, the key-exchange error type `FastoryBootstrapError`,
  `FastoryEnvironment.baseURL`, the publishable-key prefix constants, the static
  `FastoryConfig.validate(fanzoneSlug:hubTabSlug:)` and `FastoryIdentity.mode`. On Kotlin: `UrlPolicy`
  and its decision enum `NavigationDecision`, the bridge object `FastoryBridge`, the hub `Activity`
  `FastoryHubActivity`, the game sheet `GameBottomSheet`, `FastoryConfig.baseUrl`, its URL builders
  (`hubUrl`, `membershipUrl`, `staticHubUrl`) and key-prefix constants, and
  the `wireName` of `FastorySurface` and `FastoryLoadFailureReason`; the library's Android theme and
  ids become private too, while the six strings an app may redefine stay public. Your Dart code is
  not concerned, and neither is native code that only calls the documented API. If your own Swift or
  Kotlin code named one of these, write the value yourself — the README's *Upgrading from 0.5.0*
  gives each. The specification now states that its § 2 blocks are the whole public surface, and the
  0.5.0 identity-renewal names that were public but missing from them are declared there.

### Added

- **Android library on Maven Central** — native Android apps no longer need Flutter to embed the SDK.
  Add `implementation("io.fastory:fastory-sdk:<version>")`, pinned to this release's exact version,
  declare the `appAuthRedirectScheme` manifest placeholder every Android build of the SDK needs, and
  call `Fastory.configure(context, config)` then `Fastory.openGames(context)`. The library is the
  Kotlin core the plugin bundles, with the public names the specification's § 2.3 declares and its R8
  keep rule included. Every release now publishes the three channels at the same version: the two
  tags for Flutter and SwiftPM, and the library on Central. A Flutter app keeps the plugin — adding
  the library as well fails its build on duplicate classes.
- **`fastory:logout-requested`, the counterpart of `fastory:login-requested`** (spec § 13.3),
  delivered the same way with an empty payload when a fan taps a sign-out entry, once per tap. The fan
  stays signed in until you answer. **Ask the fan to confirm, then call `logout()`** — never on the
  message alone: on Android a frame embedded inside a game can post it without the fan's tap, and
  calling `logout()` on receipt would let that frame sign your fan out behind their back. The SDK
  signs nobody out on the message itself. `FastoryBridgeMessage.knownTypes` now holds three types.

### Changed

- **A `FastoryFanId` fan stays signed in across launches** (spec § 2.6.3). A relaunched app used to
  find the fan identified while the hub, the membership panel and the games were anonymous until the
  next `identify`. The login now also returns a refresh token, which the SDK presents at launch for a
  new session, with no browser and no call to your code: the three surfaces open signed in as that
  fan from the first screen. A page asking for the fan during that renewal waits for it, and so does
  the hub's opening, 3 seconds at most. Each renewal replaces the token; a fan who opens your app at
  least once every 90 days stays signed in for a year from their login, then signs in again in the
  system browser. A launch with no network keeps the fan signed in. `setHostTokenProvider` is never
  called for this fan.
- **Updating from 0.5.0 signs a `FastoryFanId` fan out once.** 0.5.0 kept that fan's identity across
  launches but no refresh token, so the first launch of your app on this version finds nothing to
  renew it with: the fan is anonymous, with no event, and signs in again in the system browser. From
  then on they stay signed in. A `FastoryHostToken` fan is unaffected.
- **The SDK now stores an identifier on the device for a `FastoryFanId` fan: the refresh token**
  (spec § 7.5). On iOS it is a Keychain item under the SDK's own service, readable once the device
  has been unlocked after a restart, on this device only and never synchronised to iCloud — in your
  app's **default access group**, since the SDK sets none, so apps of your team that share that
  group can read it. On Android it is a file of your app's no-backup files directory, encrypted with a
  key held in the Android Keystore. It never reaches a page, a URL or a log, and it is never restored
  to another device. If you declare the data your app stores, declare this one too. A
  `FastoryHostToken` fan still has no token stored.
- **`logout()` also revokes a `FastoryFanId` fan's session on our servers**, best effort: it still
  erases everything on the device at once, never waits for that request and never fails, and offline
  the token it could not revoke expires on its own. Identifying another fan, or the same fan again,
  revokes the previous session the same way. Signing in on one device signs the fan out of none of
  their others.
- **`FastoryIdentityRevoked` can arrive shortly after launch for a `FastoryFanId` fan**, with the same
  two reasons: `expired` when the sign-in aged out — 90 days without opening your app, or a year since
  the login — and `rejected`, with the API's `code`, when the launch renewal was refused: a revoked or
  deleted publishable key, an application identifier removed from it, or the same token presented
  twice (`refresh_token_reused`), which ends the session for every holder. Long past its lifetime, a
  token our servers no longer know comes back `rejected` with `refresh_token_invalid`. The fan is then
  anonymous; `identify(FastoryFanId())` signs them in again.
- **Four things sign a `FastoryFanId` fan out on the device, with no event**: a reinstall of your
  app, a restore onto another device (on Android, any restore from a backup), a Keystore key Android
  invalidated, and a version of your app configured with another environment or a regenerated
  publishable key. The fan is anonymous and signs in again.
- **`FastoryConfig.handlesLoginRequests` covers sign-out entries too** (spec § 2.1–2.4, § 2.6).
  Declared, it also says that your app listens for `fastory:logout-requested` and signs the fan out
  itself once they confirm: the sign-out entries of the hub, the panel and the games stay, and no page
  signs the fan out at a tap on its own entry — it sends you the message. Left `false`, an entry whose
  only job is to sign in or out is hidden. **Declare the field only if you listen for both
  messages**: declared and unheard, every sign-in and sign-out entry is a button that does nothing.
- **The panel shows the fan you identified**, signed in, as the hub does — whether you identified
  them with `FastoryHostToken` or `FastoryFanId`, before the panel opened or while it is on screen
  (spec § 3.5). With `FastoryHostToken`, the games and the membership panel receive the session over
  the bridge, and the hub adopts it.
- **The hub or the panel on screen follows the signed-in fan** (spec § 2.6.1, § 7). When `identify`
  signs in a fan or a different one, and when `logout()` or a lapsed session drops one, an open hub
  or panel reloads — signed in as the new fan, or anonymous. A panel reloads on the screen it was
  opened on, the `sequenceId` you named included. Identifying the same fan again, a background
  renewal, and an anonymous `identify` while no fan is signed in reload nothing. The reload emits no
  opening or closing event — no `hubOpened` or `hubClosed`, no `membershipOpened` or
  `membershipClosed` — and does not keep the fan's scroll position. The panel reloaded after your
  fan's identity changes is covered as the hub is, so the previous fan's screen is not shown while
  the new one loads.
- **A game opened from a tile of the hub is counted as SDK traffic.** The fanzone's tiles link
  their games with `utm_source=fanzone`, and the SDK kept a parameter the link already carried, so
  the most common way into a game reached your statistics as fanzone traffic. A game opened from the
  hub now always loads with `utm_source=sdk`, in place of the value the link carried (spec § 3.3); every
  other parameter of the link is kept as before. Nothing changes in your code; a dashboard that
  splits game traffic by source sees these games move from `fanzone` to `sdk`.

### Fixed

- **The membership panel no longer opens anonymous for a fan you signed in.** A panel prepared ahead
  (`prewarm`), or left by a panel your fan closed before their session was in place, was reopened as
  it stood: its page reads the fan's session once, when it loads, so after your first `identify`, or
  once the session of a fan restored at launch was back, it still showed the fan anonymous. Such a
  page is now reopened only for the session it was loaded with; otherwise the panel loads again,
  signed in. A session renewed in the background for the same fan keeps the prepared panel, and so
  does a panel prepared while the SDK was restoring the session of a fan who signed in with
  `FastoryFanId`, when that session is back within the few seconds the SDK waits for it. Nothing
  changes in your code.
- **The upgrade notes for 0.5.0 list every break, and the line your Android build needs.** The
  integration guide and the plugin's README said 0.5.0 brought three source breaks and that nothing
  else asked anything of you, and the guide that no native setup was needed beyond the minimum OS
  versions. There are five, of which a Flutter host meets four: `FastoryIdentityRevoked` joined the
  sealed `FastoryEvent` too. The fifth is Swift's alone, and the 0.5.0 entry below did not name it:
  `FastoryIdentifyError.rejected` carries `code: String?` since 0.5.0, where it carried a `String`, so
  a `case .rejected(let code)` that hands `code` on as a `String` has to unwrap it. And your Android
  build fails at manifest merge without the `appAuthRedirectScheme` placeholder, whether or not you
  call `FastoryFanId`. The 0.5.0 entry below already said that and the new event; the guide and the
  README now say all of it. The guide's answer on app size now names AppAuth, a dependency of both
  channels since 0.5.0: the one the Swift package declares, and the sixth library of the Android
  module. And the guide, the README and the repository's `CLAUDE.md` no longer say or imply that the
  SDK never speaks to a page first: since 0.5.0 it sends the game pages one constant, payload-free
  session-change signal, and data still reaches a page only as the answer to its own request.
- **The guide and the README no longer say the panel opens already identified after a restart.**
  Both said so of a fan the SDK restores at launch. What the SDK restores at `configure` is the
  identity; the session behind it comes back in the background, and the hub, the panel and the games
  show the fan signed in once it has. For a `FastoryFanId` fan the hub's opening and a page asking for
  the fan wait for that renewal, 3 seconds at most. For a `FastoryHostToken` fan nothing waits: the
  session comes back once your provider has handed the SDK a fresh token, which it asks for when
  `configure` runs — on Android also at each opening of the hub or the panel while the fan has no
  session — so **register the provider before you call `configure`**. A hub or a panel that loads
  before the session is back shows the fan anonymous: a game picks the session up as soon as it is
  back and the hub and the panel at their next opening, but a panel already on screen is not
  reloaded for it.
  Without a provider a `FastoryHostToken` fan's session does not come back on its own: the surfaces
  show the fan anonymous, with no event, until you call `identify` again, or until the SDK next asks
  a provider you register later. This corrects the documents only: a `FastoryHostToken` fan has
  behaved this way since 0.5.0, and the `FastoryFanId` wait is the one *Changed* above brings.
- **The 0.5.0 entry below says the SDK renews a `FastoryHostToken` session.** Its *hostToken* notes
  said the SDK did not renew the session and that it lived for the token's lifetime, the opposite of
  its own *Session lifecycle* section and of what the SDK does: it refreshes the session ahead of its
  expiry, asking no one, calls your `setHostTokenProvider` provider when that refresh fails or the
  session has expired, and emits `FastoryIdentityRevoked` (`expired`) when nothing can renew it.
  *Session lifecycle* also said a fan restored at launch opened the panel already identified. Both
  bullets keep their text as the record of that release and carry a note. The specification's
  summary of 0.5.0 made the same claim about renewal, and called `FastoryHostToken`
  source-compatible on Swift; it now says what its § 2.6.3 requires, and names the Swift break above.
- **A bridge message whose characters alternate with nul characters is now ignored on iOS, as on
  Android.** iOS read such a text in another encoding: `{"v":1,…}` written with one or three nul
  characters after or before each character was read as UTF-16 or UTF-32, so it reached the host as
  a valid envelope, and a request written that way was answered with the value you set with
  `setBridgeReply()`. Android refused both, a nul character outside a string not being JSON. Both
  platforms now read a message as the text the page sent: ignored on the receive-only channel,
  answered `malformed` on the reply channel. `JSON.stringify` never writes a raw nul character — it
  escapes one inside a string as `\u0000`, which both platforms still read — so web content that
  builds its envelope with it is unaffected.
- **iOS: reopening a surface while another one leaves the screen now opens it.** An `openGames()` or
  `openMembership()` called right after `close()`, from the `hubClosed` or `membershipClosed`
  callback in native code, or from the completion of `identify(FastoryFanId())` while the sign-in
  browser sheet was still going away, did nothing on iOS: no surface, no event, nothing reported. On
  Android the same code opened the surface, so a host validated on Android saw nothing happen on
  iOS. The SDK now waits for the leaving surface or sheet to be gone, then opens what was asked for:
  the closing event comes first, then the opening event, with one surface on screen. Only the
  first call made during that departure counts, as while a surface is on screen, and a `close()`
  called after it cancels it. Nothing to change on your side — and if you worked around this by
  reopening from the closing event, or after a delay, that keeps working. One behaviour does
  change: a call iOS used to swallow now opens a surface.
- **The identity reference no longer calls `fanId` and `hostToken` reserved.** The Dart reference
  of `FastoryFanId`, `FastoryHostToken` and `identify`, and the package's `CLAUDE.md`, still
  described 0.4.x: only `FastoryAnonymous` resolving, the two identified modes failing with
  `identify_mode_unavailable`. All three resolve since 0.5.0; the two identified ones need a
  configuration by publishable key, and fail with `identify_mode_unavailable` only on a fanzone
  slug.
- **Android: a surface reopened right after it closed no longer shows a black screen first.** The
  hub or the membership panel, closed on a page that had loaded and opened again before Android had
  torn down the screen that showed it, loaded that page from scratch instead of reusing it: up to a
  second of black screen with only the close button and a progress bar (white in a light theme),
  then the page. It now reopens on that page at once, as after a longer pause and as on iOS. A hub
  opened for an identified fan still loads its page again on every opening, as it always has. The
  opening and closing events are unchanged, and nothing changes in your code.
- **The specification no longer contradicts itself on what a refused `identify` leaves.** One section
  said that any failed `identify` leaves the SDK anonymous; two others said that a call refused before
  anything is attempted leaves the current fan as they were, and listed different codes. The second
  reading is what the SDK has always done, and the specification and the integration guide now agree
  on it. Of the codes a Dart app can receive, `not_configured`, `invalid_host_token` and
  `identify_mode_unavailable` keep the fan you had, signed in or anonymous, while `login_cancelled`,
  `identify_rejected` and `identify_network_error` leave the SDK anonymous. A malformed or expired
  host token is one of the latter: it comes back as `identify_rejected`. `invalid_identity_mode`, as a
  Dart app receives it, is neither: it reports a defect in the plugin, after the call has resolved.
  Nothing changes in your code.
- **After `logout()`, a hub that had opened without its sign-in step no longer reopens on the
  previous fan's screen.** When the hub of a signed-in fan opened on its plain address — the fan had
  no session yet, or the sign-in token could not be obtained — and was closed while `logout()` was
  still clearing the fan's data, the next opening could show that page as it stood. A page loaded
  before the clearing finished is now never reused. Nothing changes in your code.
- **The guide and the README no longer say that every opening after `logout()` is cold.** One is
  not: a signed-in fan's hub still on screen once their data has been cleared reloads signed out,
  and once that page has loaded, it is kept when your fan closes it, like any hub, so the next
  `openGames()` shows it at once. That has been the behaviour since 0.5.0; the 0.4.5 and 0.4.0
  entries below say the first opening after a `logout()` loads cold. Either way nothing of the previous fan comes back, and nothing changes in your code.

## 0.5.0

The whole delegated-identity surface, the club's membership panel and a page's request to sign the
fan in: six capabilities released at once as one version. A fan is recognised across the app without
ever typing in a WebView — a host-signed assertion, a Fastory login in the system browser, or a
session that renews itself and announces its changes to the live games — `openMembership()` opens
the club's panel full-screen beside the hub, and a sign-in entry on a page asks your app to sign the
fan in. It arrives as one upgrade, but each capability breaks in its own place, so each keeps its own
section below, in that order; the Dart source breaks are called out where they land. Everything you
adopt, you read in one section — the rest asks nothing of you, exactly as 0.4.0 bundled its five
capabilities into one version. A layout change and fixes ride along, in the last two sections:
on iOS the hub now runs to the bottom of the screen, under the home indicator, while the panel and
the game sheet still end above it (*iOS hub layout*); on Android, a hub or a panel closed on its
error view without *Retry* no longer reopens on a black screen, and one rebuilt in place while that
view is up loads its page again; and on both platforms, games now receive the `locale` and `theme`
you configure (*Fixed*).

### fanId

A fan without a partner identity system can now sign in to their Fastory account from the host app:
`identify(fanId)` opens the Fastory login in the **system browser** — `ASWebAuthenticationSession` on
iOS, a Custom Tab on Android — and comes back resolved, with the hub and the games recognising the
fan exactly as a `hostToken` resolution does. No login form ever renders in a WebView: the system
browser is a platform rule, and the only path that reaches the device's password manager. A fan
already signed in on that browser is not asked to type again.

#### Added

- **`identify(fanId)` resolves** (spec § 2.6). The login runs through the platform's reference OpenID
  library (AppAuth): the browser returns a single-use code, and the SDK exchanges it — with PKCE, the
  publishable key and the application identifier — for the fan session. The mode requires a
  publishable-key configuration, like `hostToken`; on the deprecated slug path it answers
  `identify_mode_unavailable`. Dismissing the browser fails the call with `login_cancelled` and
  leaves the SDK anonymous — never the previously resolved fan, and never a half state.

#### Changed

- **New dependency on both native channels: AppAuth** (the `AppAuth` SwiftPM package / pod on iOS,
  `net.openid:appauth` on Android). It arrives transitively with the plugin and the Swift package;
  no host declares it by hand.
- **One integration step on each platform for hosts adopting `fanId`.** Android: declare the
  `appAuthRedirectScheme` manifest placeholder with your own application id — the build fails at
  manifest merge without it once the dependency is present, so every host needs it even before
  calling the mode. iOS: declare your bundle identifier as a URL scheme. The integration guide
  carries both snippets.
- **Spec version 0.5.0.** § 2.6 (`fanId` released; the browser leg's three normative properties —
  caller proven before the browser opens, redirect derived from the application identifier,
  dismissal landing on anonymous), § 5.4 (`identify_mode_unavailable` narrowed to the slug-path
  case).

#### Known limitation

- Signing out of the SDK does not sign the fan out of the system browser: that session belongs to
  the browser, which an app cannot erase. A later `identify(fanId)` on the same device may resolve
  without showing a login form. This matches "an open session is not asked for again" and is how
  every system-browser login behaves.

### Session-change signal

A game no longer runs a stale session to the end of its own lifetime: when the SDK renews, replaces
or revokes the fan session it hands to games over the bridge, it now signals the live game pages so
they re-read it immediately. Additive on every channel — no public name moves, no new event, nothing
to change in a host app. Pages that predate the signal keep their own expiry guard and behave exactly
as before.

#### Added

- **The session-change signal (spec § 13.9).** When the standing bridge answer changes — renewed
  ahead of expiry, populated by an `identify`, or revoked by `logout()`, an identity change or a
  failed renewal — the SDK dispatches a constant, payload-free `fastory:session-changed` event in the
  game WebViews it owns: the presented game sheet and the preloaded game pages. The page re-requests
  `fastory:user-token` over the reply channel and adopts the answer; `unavailable` tells it the fan is
  gone and it falls back to anonymous. The signal carries no data, deliberately: the spec's
  no-JavaScript rule gains a second, narrow exception for it (§ 12.1) — one byte-for-byte constant
  statement, nothing interpolated, nothing read back — and every value a page learns still travels on
  the reply path, origin-gated as every reply is.

#### Changed

- **Spec version 0.5.0.** § 12.1 (second bounded exception), § 13 (the native side may signal, never
  push data), § 13.9 (new — the signal's statement, triggers, targets and bounds), § 2.6.3 (a renewal
  or revocation announces itself to live game pages).

### Session lifecycle

A `FastoryHostToken` fan now stays signed in across the life of the app: the SDK renews the session
before it expires and drops it cleanly when it cannot. **Additive in behaviour, with one Dart source
break** — the new `FastoryIdentityRevoked` enters the sealed `FastoryEvent`, so an exhaustive `switch`
without a `default:` stops compiling until you add a case, exactly as the events added in 0.4.0
did. Not purely additive, and not a silent change either: a delegated session that used to lapse
quietly now ends in an announced return to anonymous.

#### Added

- **`Fastory.setHostTokenProvider(provider)` keeps a delegated fan signed in.** Register a
  `FastoryHostTokenProvider` — a `Future<String?> Function()` — and the SDK calls it back for a fresh
  host token whenever a delegated session needs renewing. It refreshes the session server-side while it
  is still valid (asking no one), and only falls back to your provider when that refresh is refused.
  Pass `null` to clear it. The call is non-blocking, and the SDK never inspects your token.
- **`FastoryIdentityRevoked(reason, code)` tells you when a delegated fan lapsed to anonymous.** A
  session that expired with nothing to renew it emits `reason == FastoryRevocationReason.expired`; a
  background renewal the server refused emits `reason == FastoryRevocationReason.rejected` with the
  server's `code`. `logout()` and a failed `identify()` never emit it — it is only for a drop the SDK
  performs on its own, so you can re-`identify` or let the fan continue anonymously rather than show a
  blank panel.

#### Changed

- **A verified delegated identity now survives between launches.** The SDK stores the fan's `mode` and
  `fanId` — never the host token, never the embed session — and rehydrates it on `configure`, so the
  panel opens already identified instead of re-verifying from scratch. The rehydrated identity is
  confirmed in the background and emits no `identityResolved` (it is restored, not resolved).

  **Corrected.** What survives is the identity, not the session, and the panel did not open
  identified: when this version shipped it showed no signed-in fan at all (*Membership panel* below).
  After a launch the hub and the games showed a `FastoryHostToken` fan signed in once the SDK had
  exchanged a fresh token from your provider in the background, and anonymous until then — or until
  the next `identify`, with no provider registered; a `FastoryFanId` fan stayed anonymous on every
  surface until the next `identify`.
- **A delegated session that cannot be renewed now ends in an announced return to anonymous** rather
  than lapsing silently. This is the one behaviour change to be aware of when upgrading from an SDK
  that resolved `hostToken` without a lifecycle.

### Membership panel

**One new surface and one new option.** `openMembership()` opens the club's membership panel
full-screen over your app, and announces itself on the event stream; `FastoryConfig.prewarm` chooses
which surfaces are prepared before their first opening — the hub alone unless you add the panel. No
existing name moves and nothing you already call changes signature — but **Dart hosts have three
source breaks to absorb**, as in 0.4.0: `FastoryEvent` gains `FastoryMembershipOpened` and
`FastoryMembershipClosed`, and `FastorySurface` gains `membership`, so an exhaustive `switch` with
no `default:` stops compiling until you add the cases. **The third of those is not Dart-only:**
`FastorySurface` is a plain public enum on iOS and Android too, so a Swift `switch` or a Kotlin
`when` used as an expression that already covers `hub` and `game` stops compiling on the native
channel the same way — add the `membership` case (or fall back to a `default:`/`else` branch) there
as well. **Read `Breaking` and you are done**; the rest asks nothing of you.

#### Breaking

- **Dart: `FastoryEvent` gains two subtypes** — `FastoryMembershipOpened` and
  `FastoryMembershipClosed`. It is a `sealed` class, so an exhaustive `switch` with no `default:`
  stops compiling until both cases exist. The analyzer points at each.
- **All three channels: `FastorySurface` gains `membership`.** This one is not Dart-only, which is
  why it is worth reading twice: `FastorySurface` is a plain public enum on Swift and Kotlin as
  well, so a `switch` or a `when` used as an expression that covers `hub` and `game` exhaustively
  stops compiling there too. Add the case, or an `else` / `default:` branch. You only meet this type
  on `FastorySurfaceLoadFailed`, so a host that never inspects a failed load has nothing to change.
- Deliberate, under SemVer § 4 — anything may change in a `0.y.z` line, and this SDK ships source
  breaks in minors while it is on 0.x. Pin `.upToNextMinor(from:)` on the Swift channel and an
  immutable `ref:` on the Flutter one if you would rather choose when you take them.

#### Added

- **`openMembership()` opens the club's membership panel over your app.** Full-screen, with a close
  control of its own, on the same model as `openGames()`: the entry that opens it is an action, not
  a destination, so your own tab selection never moves and dismissing lands the fan back exactly
  where they were. Called with no argument it opens the panel's default screen, which is the club's
  setting and not yours. Its first opening loads while your fan waits unless you ask for the panel
  to be prepared (`prewarm`, below); once its page has loaded, that page is kept, so every later
  opening is instant.
  - **You can open the panel on one of the club's sequences, by name** — `sequenceId` on Flutter
    (`Fastory.openMembership(sequenceId: '2f8a1c64-…')`) and on Swift
    (`Fastory.openMembership(from: presenter, sequenceId: "2f8a1c64-…")`). Pass the identifier
    exactly as you hold it: the SDK escapes it for the URL, so you never encode it yourself. An
    identifier that is empty or only spaces counts as naming none, and one the club does not carry
    opens the default screen — neither is an error, and no event tells them apart, so check an
    identifier where it comes from rather than through the SDK.
  - **Naming a sequence is slower than not naming one, and that is worth knowing before you time
    it.** The panel is prepared ahead of your fan's first tap on **one** address, the default screen
    — the SDK cannot guess which sequence you will ask for — so an opening that names a sequence
    loads at the moment you ask for it, while the bare call presents a page that is already there.
    The difference is the cost of that load, and it is most visible on a slow network. Nothing to
    work around: it is the preparation that makes the bare call instant — and that preparation
    happens only when `prewarm` names the panel.
  - It **needs a publishable key**. A fanzone slug names a fanzone, never the workspace this surface
    is addressed by, so a configuration on the deprecated slug path rejects with
    `publishable_key_required`.
  - **One surface at a time.** Called while the hub or the panel is already up, it does nothing and
    completes normally — a double tap on a tab-bar entry is the ordinary way to reach this.
    `close()` dismisses whichever surface is showing.
  - **`membershipOpened` and `membershipClosed`** bracket every presentation, exactly once each, and
    only for a panel whose page loaded. A panel that failed to load emits `surfaceLoadFailed`
    carrying the new `membership` surface, and owes no closing event.
  - **It behaves as the hub does wherever the two could differ, bar one on iOS**, since it is shown
    in the same full-screen container: the same error view and Retry, whose wait is spoken to VoiceOver and
    TalkBack; on iOS the same band under the status bar, though the panel, unlike the hub, still
    ends above the home indicator (see *iOS hub layout* below); and a `close()` with a game open
    emits `gameClosed` before `membershipClosed`. A panel Android rebuilds in place — a language or
    display-size change, *Don't keep activities* — emits neither of its events again.
  - **On Android, back walks only what your fan did since the panel's page was last loaded**, then
    closes the panel. An opening that loads its page — a named sequence, or the default screen after
    one — starts with no history behind it, and back closes it while that page is still loading; a
    panel reopened as your fan left it has not been loaded again and keeps the way they came. The hub
    of a fan you identified follows the same rule, since its address changes at every opening.
  - **An opening that loads its page never shows the screen an earlier opening ended on.** The
    panel opened on a named sequence after a bare opening, and the hub of a fan you identified,
    come up on a blank page under the loading indicator until the new page has drawn its first
    content, on both platforms; screen readers do not read the earlier screen meanwhile. The hub
    reloaded after your fan's identity changes is covered the same way, so the previous fan's hub is
    not shown while the new one loads. A panel or hub reopened on the page your fan left is still shown at once, as it stands, and a first opening
    while the page is still being prepared shows it as it loads, as before. The opening events are
    unchanged. To know when the new page has drawn, the SDK asks it one read-only question — whether
    it has painted content yet — every 50 ms for at most two seconds while the cover is up: the
    spec's no-JavaScript rule gains a third, narrow exception for it (§ 12.1), nothing written,
    nothing registered in the page.
  - The panel does not show a signed-in fan in this version: a fan you identified stays anonymous
    there (see *Sign-in request* below). A club whose panel is not enabled gets an explanatory page,
    which the SDK reports as opened like any other — there is no separate signal for it.

    **Partly fixed since.** A panel you open after identifying the fan now shows them signed in,
    with no SDK update — see the *Sign-in request* limitation below.
- **`FastoryConfig.prewarm` chooses which surfaces are prepared before their first opening.** A
  prepared surface opens already rendered, and it costs a WebView kept in memory from launch on — a
  renderer process on Android — plus the requests its page makes, whether your fan opens it or not.
  The default is the hub alone, so a configuration that sets nothing prepares exactly what it did
  before; add the panel when your app opens it — `prewarm: {FastorySurface.hub,
  FastorySurface.membership}` on Flutter, `prewarm: [.hub, .membership]` on Swift. Additive on
  every channel: a defaulted field and a defaulted initializer parameter, nothing to change.
  - `openMembership()` needs nothing from it. Left out, the panel's first opening loads while your
    fan waits and the page is kept once it closes, provided it loaded; the same goes for the hub if
    you remove it.
  - An empty set prepares nothing ahead of time; the key exchange still starts at `configure()`.
    `FastorySurface.game` changes nothing on its own — games are preloaded from the hub's page. On
    the deprecated `fanzoneSlug` path `membership` is ignored, since that path names no workspace.
  - It is part of the configuration: a `configure()` with a different set drops what is warm and
    prepares again, and the same set again keeps it.

### hostToken

The `FastoryHostToken` identity mode now resolves. **No public name moves and no call signature
changes** — the mode and its errors shipped frozen in 0.4.0, so this is additive.

#### Added

- **`identify(FastoryHostToken(jwt))` signs a fan in with no screen.** When your backend has already
  authenticated the user, pass the assertion it signed: the SDK exchanges it for a Fastory session
  server-side (it never validates the JWT itself), the games receive it over the bridge, and the hub
  adopts it — no browser, no WebView, nothing typed. The resolved identity carries a stable `fanId`.
  Asking for the same user again is idempotent; a different user replaces the session and leaves no
  trace of the previous fan; a refused or unreachable exchange lands the SDK on anonymous.

#### Notes

- **`hostToken` requires configuring with a publishable key.** The exchange is bound to the workspace
  your key resolves, so on the deprecated `fanzoneSlug` path `hostToken` rejects with
  `identify_mode_unavailable`.
- **A refused assertion surfaces as `identify_rejected`,** carrying the API's own code in
  `PlatformException.details['code']`. `invalid_host_token` now covers only a blank or absent JWT — a
  malformed or expired one is the server's verdict, not a local one.
- The SDK does not renew the session; it lives for the token's lifetime.

  **Corrected.** It does renew it, as *Session lifecycle* above says: ahead of its expiry, server-side
  and asking no one, then through the provider you register with `setHostTokenProvider` when that
  refresh fails or the session has expired. A session nothing can renew ends with `FastoryIdentityRevoked`,
  `reason == FastoryRevocationReason.expired`.

### Sign-in request

A sign-in entry on a page the SDK shows — the hub, the membership panel or a game — now asks your app
to sign the fan in, and no page ever shows a login form of its own. **Additive on every channel**:
one defaulted configuration field and one new bridge message type, nothing to change in a host that
adopts neither. Without the field, the pages show no sign-in entry at all.

#### Added

- **`FastoryConfig.handlesLoginRequests`** (default `false`) declares that your app listens for
  `fastory:login-requested` and signs the fan in itself. Declared, the SDK passes it to the hub, the
  panel and the games by adding `hostLogin=1` to their URLs, and their sign-in entries stay. A
  defaulted field on Flutter, a defaulted last initializer parameter on Swift: an existing
  configuration compiles unchanged. A `configure()` that changes it is a different configuration, and
  drops what is warm like any other change.
- **`fastory:login-requested`, the bridge's second message type** (spec § 13.3) — a
  `FastoryBridgeMessage` on Flutter, `fastoryBridgeMessage(type:payload:)` on Swift, with an empty
  payload. It is sent when a fan taps a sign-in entry, once per tap, and never because a page loaded
  or a game ended. Answer it by signing the fan in your own way, then calling `identify` —
  `FastoryHostToken(jwt)` after your own sign-in, or `FastoryFanId()` for the Fastory login in the
  system browser. There is no reply on the bridge, and the SDK opens nothing on the message itself.
  `FastoryBridgeMessage.knownTypes` now holds both types.

#### Changed

- **No page the SDK shows ever displays a login form.** With the field declared, a sign-in entry
  sends you the message; without it, an entry whose only job is to sign in is hidden, and content
  that needs a signed-in fan reads *Sign in from the app to continue*, with no button. **Declare the
  field only if you listen for the message**: declared and unheard, every sign-in entry is a button
  that does nothing.

  **Note.** If your app declares `handlesLoginRequests`, pages now also send
  `fastory:logout-requested` when a fan taps a sign-out entry. 0.5.0 does not deliver that message,
  so the sign-out entry does nothing until you update the SDK to the version above. If your app does
  not declare the field, pages no longer show a sign-out entry at all: sign the fan out with
  `logout()`.
- **The hub on screen follows the signed-in fan.** When `identify` signs in a fan or a different one,
  and when `logout()` or a lapsed session drops one, an open hub reloads — signed in as the new fan,
  or anonymous. Identifying the same fan again, a background renewal, and an anonymous `identify`
  while no fan is signed in reload nothing. The reload emits no `hubOpened` or `hubClosed`, and does
  not keep the fan's scroll position. Games learn of the change without reloading, as before.
- **Spec version 0.5.0.** § 2.1–2.4 (`handlesLoginRequests`), § 2.6 (a page's sign-in entries ask
  the host or are not shown), § 2.6.1 and § 7 (the presented hub reloads when the signed-in fan
  changes), § 3.2, § 3.3 and § 3.5 (`hostLogin`), § 5.2 (the `configure` key, read as `false` when
  unreadable), § 13 and § 13.3 (the second message type, delivered and nothing else), § 13.7 (an
  Android sub-frame can post it).

#### Known limitation

- **The membership panel does not show the signed-in fan yet.** A sign-in entry there sends you the
  message like anywhere else, but once you have signed the fan in the panel still shows them as
  anonymous — the *Membership panel* section above says the same. The hub and the games do show the
  fan. A fix is planned on our side.

  **Partly fixed since.** A panel you open after identifying the fan now shows them signed in: the
  fix is on our servers, so it needs no SDK update. A panel already on screen when the fan changes
  still keeps the session it opened with on 0.5.0; following that change takes the version above.
- **On Android a frame embedded inside a game can post `fastory:login-requested` too.** It carries
  nothing, so the worst it can do is show your sign-in when the fan did not ask: offer a sign-in on
  it, never decide anything that matters.

### iOS hub layout

On iOS the hub now runs to the bottom of the screen, under the home indicator, as it already did on
Android. No public name moves, nothing you call changes, and there is nothing to change in your app.

#### Changed

- **iOS: the hub's page runs to the bottom edge of the screen** (spec § 8). Since 0.4.5 the hub
  ended above the home indicator, on a plain band in the system background colour. Its page now
  continues under the indicator, with no band there, and keeps its last content clear of the
  indicator itself. The top and the sides stay inside the safe area, on the band under the status
  bar, which still follows a status bar style your app forces. The hub's error view covers the
  screen down to the bottom edge, its message and *Retry* centred clear of the indicator. The same
  holds in landscape and on iPad.
- **The membership panel and the game sheet do not follow.** Both still end above the home
  indicator, on a plain band: the panel's page does not make room for the indicator, and the game
  sheet is unchanged.
- **Spec version 0.5.0.** § 8 (the hub's bottom edge on iOS; the panel kept inside the safe area).

#### Known limitation

- **A control the hub's page pins to the very bottom of the screen without allowing for the home
  indicator** — a floating button, the foot of a drawer — can now sit behind the indicator on iOS,
  as it already could behind the gesture bar on Android. It is the page's to correct, and nothing in
  your app changes it; tell your Fastory contact where you see one.

### Fixed

- **Android: a hub closed on its error view no longer reopens on a black screen.** When the hub did
  not load — no connection, for the page or for the publishable-key exchange, or an error status,
  even after an earlier page of the same hub had loaded — and your fan closed it with the close
  button or the back gesture without pressing *Retry*, a later `openGames()` showed a black screen
  with only the close button, while your app received `hubOpened`, then `hubClosed`, for a hub your
  fan never saw. Every opening after it did the same, typically until the app was restarted. The
  next opening now starts over on a page your fan can see: once the connection is back it opens, and
  `hubOpened` is emitted when the page has loaded; still offline, the error view comes back with a
  new `surfaceLoadFailed` and no opening event. When it was the publishable-key exchange that failed,
  the first opening back online can still show the error view — it may be answered from the failed
  exchange while a new one goes out — and the opening after it, or *Retry*, opens the hub. The
  membership panel behaves the same, with `membershipOpened`. A hub that *Retry* brought
  back is kept like any hub that loaded, so its next opening is still instant. If you count
  `hubOpened` as a session, you stop receiving sessions for hubs that never loaded. Present since
  0.4.5; iOS was not affected. Nothing to change on your side.
- **Android: a hub rebuilt while it shows its error view loads its page again.** When the system
  rebuilds the screen in place — a language or display-size change, *Don't keep activities* —
  while the error view is up, the rebuilt hub now loads the page as its first opening did: online it
  opens, emitting `hubOpened` unless that hub had already announced itself before failing; offline
  you receive one more `surfaceLoadFailed`. A rebuild does not run the publishable-key exchange
  again, so when that exchange is what failed the error view can stay up until your fan presses
  *Retry*. It used to stand on the page that had failed, blank, and announce itself open. Like the
  game sheet's reload with a rebuilt screen, this load starts without your fan pressing *Retry*;
  any other retry policy is still yours to implement. The
  membership panel behaves the same.
- **The `locale` and `theme` you configure now reach the games.** They were documented as forwarded
  to the hub and to games, but only the hub received them: a game opened from the hub or prepared
  ahead of time loaded with neither, on iOS and Android alike, so a game whose page picks its own
  language could play in another one than your app. Those games now carry them after `embed`,
  `utm_source` and `consent` — and on iOS, so does a game opened from another game. A value the
  fanzone already put on the game's link is kept as it is, never overwritten nor repeated. Present
  since 0.3.0. Nothing to change on your side.
- **The guide quotes Flutter's Swift Package Manager warning as Flutter prints it.** *Known
  limitations* quoted only a line Flutter prints when the plugin is a local path dependency, which an
  app depending on it from git does not see; it now quotes *"The following plugins do not support
  Swift Package Manager for ios"* first, says Flutter announces it will become an error, and that
  Swift Package Manager support for the plugin is planned on our side. The build still succeeds
  through CocoaPods. Nothing to change on your side.
- **A publishable key reduced to its prefix is refused with a message that names the rule it
  breaks.** `configure()` with `fpk_live_` or `fpk_test_` and nothing after it — typically an empty
  variable appended to the prefix — was refused with *"publishableKey must start with fpk_live_ or
  fpk_test_"*, a rule that key respects. A malformed key is now refused, on all three channels, with
  *"publishableKey must start with fpk_live_ or fpk_test_, followed by the key itself"*. The error is
  the same one as before — `FastoryConfigError.malformedPublishableKey` on native iOS — and the old
  sentence still begins the new one. Nothing to change on your side.

## 0.4.5

Twenty-one fixes and seven changes: fifteen fixes and three changes in what the SDK does, and a
documentation pass. No public name moves and nothing you call changes signature. Behaviours you may
have worked around do change: a single `close()` on iOS returns the fan to your app even with a game
open, `close()` on Android reports the game's closing before the hub's, `openGames()` on Android
works again right after a close, a hub Android rebuilds in place no longer reports a close and a
reopen, nor does a game open on it, a refusal whose body is
not JSON now carries its status, the native error view speaks the fan's language and the wait after
its *Retry* is spoken to a screen reader, a hub configured by key is ready before the first tap, a native Android app calls
`Fastory.configure(context, config, listener)`, a bridge message that is not strict JSON is ignored
on Android as it is on iOS, a bridge message that repeats a name, holds `-1e309` in an object, holds
a number iOS cannot read or spells one name two ways reads the same on both platforms, the Android
keep rules protect the bridge on their own, and on iOS the
hub and the game sheet keep clear of the status bar and the home indicator. The rest is what the
documentation tells you, corrected in ten places where it said something wrong, incomplete or
contradictory, found by reading it the way an integrator does.

### Fixed

- **Configured by key, the first opening of the hub is now as fast as the second.** Until now only
  the deprecated `fanzoneSlug` path prepared the hub ahead of time; a hub configured by
  `publishableKey` had no page to prepare until the exchange answered, and nothing was prepared once
  it had. Your fan's first tap therefore always loaded the hub cold, under a loading indicator, while
  every later tap found it ready. The SDK now prepares the page as soon as the exchange resolves,
  behind the same gate as before — never while your app is drawing its first screen, never on a
  background launch — so the first tap finds it ready too. A failed exchange prepares nothing and
  tells you nothing new: the first tap loads cold and reports `FastorySurfaceLoadFailed` for itself,
  exactly as it did. An `identify()` or `logout()` that lands before the page is ready cancels it,
  and one that lands after drops it, so a fan never sees a page rendered for a previous session.
  Nothing prepares a new page after that transition — the SDK subscribes to the exchange once, at
  `configure` — so the first opening after a `logout()` loads cold, as it always has, on both paths.
  Nothing to change on your side.
- **A prepared page that failed to load can no longer be presented.** A prepared page whose load
  failed was already discarded, but a turn late — and a tap landing in that turn presented an empty
  view under a loading indicator that never went away. The page now leaves the slot the instant the
  failure is observed, so that tap loads cold like any other.
- **A refusal whose body is not JSON now reaches your app with its status.** When something in front
  of our API — a proxy, typically — answered the publishable-key exchange with an error page instead
  of JSON, `surfaceLoadFailed` reported `reason: unknown` with a null `code` and a null `statusCode`:
  your app learned neither the status nor that anything had answered and refused. The guide has
  promised `http_<status>` for exactly that case since 0.4.0, and the fallback existed in the code; it
  sat behind a check that required the body to be JSON, so the one answer it was written for could
  never reach it. Both platforms now read the status before they require the body to parse: a 502
  HTML page, an empty body and a response with no body at all are all `reason: rejected` with
  `code: http_<status>`, on iOS and Android alike. A refusal whose JSON body carries an empty `code`
  also falls back to the status now on iOS, as it already did on Android. A successful status whose
  body cannot be read is still `unknown` — that is a response the SDK cannot use, not a refusal — and
  on Android a successful status with no body at all moves from `network` to that same `unknown`,
  matching iOS. If you alert on `code`, expect `http_<status>` values you were not receiving before,
  in situations where you used to see `unknown` (or, on Android for a refusal with no body at all,
  `network`).
- **On iOS, `error.localizedDescription` now names the rule a refused configuration broke.**
  `FastoryConfigError`, thrown by `try config.validate()`, described itself only through
  interpolation, so the idiomatic `catch { log(error.localizedDescription) }` printed "The operation
  couldn't be completed." followed by a case number. It now conforms to `LocalizedError`, and
  `localizedDescription`, `"\(error)"` and `description` all return the same sentence — for example
  `publishableKey does not belong to this environment`. Nothing changes for Flutter, whose
  `ArgumentError` already carried the rule.
- **Android: reopening the games right after closing them works again.** Calling `openGames()` in
  the seconds after the hub was closed — by `close()`, by the close button or by the back gesture —
  did nothing until the platform had finished destroying the previous hub, which can take several
  seconds: no hub, no event, nothing reported to the host. The hub now hands its slot back the moment
  it is dismissed, so the next `openGames()` opens a hub immediately, and `hubClosed` is emitted at
  that moment rather than when the Activity is destroyed — calling `openGames()` from the `hubClosed`
  callback opens a new hub. Two consequences follow. A hub that has been dismissed emits nothing
  further: a page that fails, or finishes loading, while the hub leaves the screen produces no
  `surfaceLoadFailed` and no `hubOpened`. And a hub reopened before the platform destroyed the
  previous one starts from a cold page; the one after it is warm again. A second `openGames()` while
  a hub is still launching is still absorbed, as before. iOS was not affected.

  **Corrected.** iOS was affected, differently: an `openGames()` called while the hub was still
  animating out did nothing, and only one called from the `hubClosed` callback in Flutter reopened
  it. Fixed in the release after 0.5.0.
- **iOS: one `close()` now returns the fan to your app even while a game is open.** With a game sheet
  on screen, a single `close()` used to dismiss the sheet only: the hub stayed up, `hubClosed` was
  never emitted, and a second call was needed — a workaround no document described, and one that
  closed the hub by mistake whenever no game was open. `close()` now dismisses the game sheet and then
  the hub, emitting `gameClosed` then `hubClosed`, as the specification always required. A `close()`
  that lands while the sheet is still animating in is honoured too, once the animation ends. With the
  hub alone on screen, nothing changes. If you had added a second `close()` to work around this,
  remove it.
- **Android: `close()` with a game open now emits `gameClosed` before `hubClosed`.** The hub was
  finished with the game sheet still up, so `hubClosed` went out at once and `gameClosed` only when
  the platform tore the sheet down with the hub, seconds later on a slow device — the reverse of the
  order the specification requires, and of what iOS emits. One `close()` now dismisses the sheet and
  then the hub, so `gameClosed` and `hubClosed` leave in that order, one right after the other.
  With the hub alone on screen, and on the back gesture, nothing changes. If your app reconciles its
  own state on `hubClosed` and was tolerating a `gameClosed` arriving after it, that tolerance is no
  longer needed.
- **Android: a hub the system rebuilds in place no longer reports a close and a reopen.** When
  Android destroyed and rebuilt the hub's screen without the fan leaving it — a change of device
  language or display size, or the *Don't keep activities* developer option; rotation was never
  affected — your app received `hubClosed` immediately followed by `hubOpened`, for one hub that
  never left the screen. The rebuilt hub now continues the same presentation and emits neither event;
  an `openGames()` called while the system has not rebuilt it yet asks for that hub again. A game
  open on the hub at that moment is covered by the next entry. Closing the hub afterwards — `close()`, the close button or the back gesture —
  emits one `hubClosed`, as for any hub, including a `close()` that arrives while your app is in the
  background and the system has not rebuilt the hub yet. If you counted openings, or discarded the extra pair,
  that correction is no longer needed. iOS was not affected.
- **Android: a game open on a hub the system rebuilds in place no longer reports a close and a
  reopen.** The game sheet was rebuilt with the hub, and your app received `gameClosed` immediately
  followed by `gameOpened` for a game the fan never left. The rebuilt sheet now continues the same
  game and emits neither event. Its page still reloads with the screen, so the fan's progress in the
  game starts over, as before; a reload that fails reports `surfaceLoadFailed`. Ending the game
  afterwards — its close button, the back gesture, a swipe down, or `close()` — emits one
  `gameClosed`, before `hubClosed` when the hub closes with it; a `close()` that arrives while your
  app is in the background and the system has not rebuilt the hub yet emits `gameClosed` then
  `hubClosed` too. If you discarded the extra pair, that correction is no longer needed. iOS was not
  affected.
- **Android: the SDK's R8 rules now keep the annotation the bridge needs, not only the method.**
  `addJavascriptInterface` exposes a method only while its `@JavascriptInterface` annotation is still
  visible at runtime. The SDK's consumer rules kept the method and left the `RuntimeVisibleAnnotations`
  attribute to your own configuration: with AGP's default rules, or with any dependency that keeps
  annotation attributes, nothing was lost — but a host whose hand-written R8 configuration keeps no
  annotation attributes had a silent bridge in release, the method present and unreachable from the
  page. The SDK now ships `-keepattributes RuntimeVisibleAnnotations` with its rules; nothing to change
  on your side, and the FAQ's answer that you need no keep rule of your own now holds for that case
  too.
- **The wait after *Retry* is now spoken by a screen reader, on the hub and in the game sheet.** When
  the hub could not open and the fan pressed *Retry* on the native error view, that view disappeared
  — and VoiceOver's or TalkBack's focus with it — while a loading indicator with no label took its
  place for as long as the exchange ran; nothing was said when the hub finally opened or when the
  error view came back, and on Android the focus fell on a close button that had no label. The game
  sheet, which shows the same error view when a game cannot load, was as silent, with no indicator
  at all while the game reloaded. Pressing *Retry* now announces *Loading…* on either surface — the
  game sheet gains a loading indicator for that wait, and only for it — the indicator carries that
  label for the whole wait, and the end of the wait is announced too — *Content loaded.* when the
  hub or the game opens, the error message when it does not. On both platforms the screen reader's
  focus moves onto the indicator when the wait begins; when it ends, VoiceOver starts the screen
  over and TalkBack hears the announcement where it stands. The hub's close button on Android now
  carries the same *Close* label and button role as the game sheet's, so a focus that lands on it
  reads as one. The texts, and the game sheet's *Close* label on Android, follow the error view's
  language rule — the fan's device language among English, French and Spanish, then your configured
  `locale`, then English. On Android they are two
  new string resources, `fastory_sdk_loading` and `fastory_sdk_loaded`, which your app may redefine
  under the same rule as the four existing ones. Nothing to change in your code.
- **Android: a bridge message that is not strict JSON is now ignored, as it is on iOS.** The
  Android parser read a little more than JSON: a version written `01`, `0x1` or `+1` was accepted as
  `1`, and a comment, an `=` in place of a `:`, an unquoted value or text after the closing brace
  were read past; so were an escaped lone surrogate, a positive number too large to be finite and
  nesting deeper than 512 levels, all three refused on iOS. So a message iOS ignores as malformed
  reached an Android host as `bridgeMessage`, and the same request on the reply channel was answered
  instead of refused as `malformed`. Both channels now judge the text by the JSON grammar before
  reading it, so the two platforms decide every one of these forms the same way: the version is an
  integer as JSON writes one, and the document is JSON and nothing else. A leading byte order mark
  is still skipped, as on iOS. Every envelope `JSON.stringify` produces from a well-formed string,
  nested no more than 512 levels deep, is unaffected. If your web content builds the envelope by
  hand and leaned on that leniency, Android now gives it the silence iOS always did — correct the
  envelope, which iOS already required.
- **A bridge message that repeats a name, or holds a negative number too large to be finite, now
  reads the same on Android and iOS.** Both forms are valid JSON and the two platforms read them
  differently. A name repeated within one object, as in `{"v":1,"v":2,…}`, was read at its first
  occurrence on iOS and at its last on Android, so the version, the `type`, the `requestId` or a
  payload value could differ by platform and a message one of them ignored reached the host on the
  other. Android now keeps the first occurrence, as iOS always did. A number such as `-1e309` held
  by an object member was refused on Android and reached an iOS host as negative infinity; iOS now
  refuses it too: ignored on the receive-only channel, answered `malformed` on the reply channel.
  As an array element it is still read on both. `JSON.stringify` writes neither form, so web
  content that builds its envelope with it is unaffected.
- **Two more bridge messages read the same on Android and iOS: a number iOS cannot read, and two
  names that differ only in how a character is encoded.** iOS refuses some numbers that are valid
  JSON and that Android read: an integer written in full past about 3.4 × 10^165, such as a `1`
  followed by 166 zeros, positive or negative; a number written with more than 17 digits whose scale
  iOS cannot hold, such as `0.` followed by 128 zeros and a `1`; and a number whose exponent
  takes more than four characters, sign included, such as `1e-0001`. Such a message was ignored on
  iOS, or answered `malformed` on the reply channel, and reached the host on Android; Android now
  refuses it too, wherever the number stands. The same value written with a short exponent, such as
  `1e166`, is read on both. Separately, two names of one object that are the same text written
  differently — `é` as one character and as `e` followed by a combining accent, or the Kelvin sign
  and the letter `K` — were two keys on Android and one on iOS, holding either value from one
  message to the next. Both platforms now read them as one name repeated: the first occurrence wins,
  spelling included, as it already did for a name repeated letter for letter. Names that are only
  compatible, such as the ligature `ﬁ` and `fi`, stay two. `JSON.stringify` writes none of these
  numbers; it does write both spellings of a name when your object holds both, and the first one it
  writes is the one your host now receives on both platforms.
- **A game page does read and write storage — its own.** The guide, the specification and the notes
  on 0.4.0 said a game loaded with `embed=1` "reads no storage at all". Measured on the published
  package, it does what any page does: it reads and writes its own cookies and web storage, on its
  own site. What it does *not* read there is a session — it asks its host page for one, and in an
  SDK WebView it has no host page — so the hub and the game still know nothing about each other, and
  the isolation the earlier releases established holds. If you declare the data your app stores,
  count the game's own cookies and web storage as well as the hub's.
- **"Once per configuration" is only true of a key exchange that succeeded.** The guide said the API
  host was reached "once per configuration". A failed exchange is not remembered as final, and the
  guide now says how each platform re-runs it: on Android the next `openGames()` asks again by itself,
  so a network incident at configuration time costs a second request with no tap; on iOS the hub shows
  the error view from the remembered failure and the second request leaves on the fan's Retry. Only a
  configuration whose exchange succeeded sends nothing more until you configure again. The behaviour
  is unchanged and intended; the sentence was too absolute for anyone sizing their calls or reading
  their own logs.
- **The specification dates the staging stories host to the version that shipped it.** It dated the
  switch to `https://staging.story.tl` to a 0.1.5 that never existed — the tags go from 0.1.4 to
  0.2.0 — while the note added to the 0.1.1 entry below said 0.2.0. The specification now says 0.2.0
  as well.
- **The 0.2.0 entry below now says its install instruction was replaced.** It still tells you to add
  the package with `from:`, the range 0.4.1 asked you to leave because it spans every 0.x minor and
  this line ships source breaks in minors. Its text stays as the record of that release and carries a
  note pointing at the 0.4.1 instruction — it was the one entry that still gave the old instruction in
  the clear.
- **The 0.4.4 entry below says where its four corrections actually were.** It announced them as "the
  availability note, both quickstart snippets and the configuration reference". Three are in the root
  `README.md` — the availability note, the Flutter quickstart's comment and the configuration
  reference — and the fourth is in the Flutter plugin's own `README.md`; the Swift quickstart never
  carried the note. A reader who re-checked one file saw three of the four.
- **The specification's Kotlin signatures describe the Kotlin that ships.** `SPEC.md` § 2.3 declared
  `FastoryEnvironment` as a sealed class whose `Development` case carried the base URL. The shipped
  type is an enum — `PRODUCTION`, `STAGING`, `DEVELOPMENT` — and the URL travels as
  `developmentBaseUrl` on `FastoryConfig`, as the same section's `FastoryConfig` and the
  configuration table already said; code written from the old block did not compile. § 2.2 also
  names `invalidIdentityMode`, a case `FastoryIdentifyError` has always had on Swift and whose code
  § 5.4 already listed. Three smaller corrections travel with it: `locale` is documented as
  forwarded to the game URLs as well as the hub's, and as the error view's fallback language; the
  plugin's iOS notes say the error view follows the fan's device languages, then your configured
  `locale` — not the language your app runs in; and the demo's notes name the back-office tab that
  holds the publishable keys, *Mobile SDK*, rather than a tab that does not exist.
- **iOS: the hub and the game sheet keep clear of the status bar and the home indicator on every
  iPhone.** On an iPhone with a notch or a Dynamic Island, the hub's first frame — the top of
  whichever tab it opened on — was painted under the status bar, and could stay there until the fan
  scrolled; the game sheet's bottom edge, a game's main button typically, sat under the home
  indicator. The page was left to pad itself from the insets WebKit reports, and WebKit reports them
  to a page only after its first layout when the load began off screen, which is always the case
  for the page the SDK prepares ahead of the tap. Both surfaces are now laid out inside the safe
  area natively: the page starts below the status bar and ends above the home indicator, and the
  system bars sit on a plain band in the system background colour rather than on the Fanzone's own
  background. On the hub that band follows your status bar when your app sets its style itself
  rather than per view controller: black under light text, white under dark text. A phone without a
  notch gets the same band under its 20 pt status bar, and in landscape or on iPad the band runs
  along every edge the system reserves. Android is unchanged. Nothing to change on your side.

### Changed

- **Android: call `Fastory.configure(context, config, listener)`.** A native Kotlin host used to
  call `configure(config, listener)`, and without a `Context` the SDK could neither name your
  application for the key exchange — so the exchange waited for your first `openGames(context)` —
  nor watch your process lifecycle, so it never prepared the hub ahead of that first open on either
  path. The new form does both: the exchange starts at `configure`, and the hub is prepared once your
  app is on screen, at once on the slug path and once the exchange resolves on the key path. Pass any
  `Context`; only its application context is kept, and it stays callable from any thread. The
  context-less form is `@Deprecated`, keeps working exactly as before for the whole 0.x line, and
  goes away in 1.0.
- **The Android module now depends on `androidx.lifecycle:lifecycle-process`.** It is how the SDK
  knows whether your app is on screen before it has an Activity of its own. Nothing to change in a
  Flutter app — the plugin declares it — and nothing to change in a native app that already resolves
  the module's dependencies through Gradle.
- **The native error view speaks the fan's language, and tells a lost connection from any other
  failure.** Until now the screen shown when the hub or a game could not load was English on every
  device, with one message whatever had failed, and the two platforms did not even show the same
  words. Both platforms now read their texts from a table per language — English, French and Spanish,
  the languages the Fanzone web surfaces serve, English for any other device language — and show *No
  internet connection.* when nothing answered, *Something went wrong.* otherwise. The message follows
  the fan's device language; when none of the device's languages is one the SDK carries, the `locale`
  you pass in the configuration is used if it is one, English otherwise. On Android the texts are
  ordinary string resources (`fastory_sdk_error_message`, `fastory_sdk_error_no_connection`,
  `fastory_sdk_retry`, `fastory_sdk_close`): your app may redefine them, provided it does so for
  every language it ships — a redefinition in `values/` alone leaves the SDK's French and Spanish
  tables in force on those devices. The Swift channel offers no override. Nothing to change in your
  code.
- **A native Android app now has an answer.** The guide only said a Kotlin artifact on Maven Central
  "follows". It now says what holds today — the Kotlin core reaches an app only inside the Flutter
  plugin, for a Flutter app, and no other path is supported until the artifact ships — and lists the
  missing artifact among the known limitations, with no date attached and an invitation to ask.
- **The plugin's error table lists the codes a Dart app can actually receive.** It listed eleven, and
  five of them cannot reach you in this version: the Dart types rule them out, no platform raises
  them, or the mode that raises them is reserved. Two it did not list can — `no_activity` and
  `no_view_controller`, which `openGames()` answers when the plugin has no activity or no view
  controller to present from. What every listed code means is unchanged. The channel contract stays in
  `SPEC.md` § 5.2 and § 5.4.
- **The specification no longer illustrates pinning with the range the guide tells you to avoid.** It
  said a host pinning `ref: sdk-vX.Y.Z` and a host pinning `from: "X.Y.Z"` are on the same code — true,
  and it normalised the form 0.4.1 asked you to drop. It says the same thing without it.
- **The iOS console warning on a SwiftUI tab entry is no longer listed as an SDK limitation.** The
  guide said `openGames(from:)` called from a SwiftUI tab-bar action logs *"Unbalanced calls to
  begin/end appearance transitions"*, and that deferring the call by one runloop tick avoids it. Both
  were wrong: on iOS 26.5 the call alone logs nothing, and the deferral changes nothing. The line
  comes from the host side — the view owning the `TabView` re-rendering in the same tap, because it
  reads state that tap changes. The *Integrate in 5 lines › Native iOS* section now says so and how to
  avoid it. Nothing in the SDK changed.

## 0.4.4

Documentation only. The sole change to the shipped Swift and Kotlin is comments — no public name
moves, no behaviour changes, and upgrading changes nothing your app does. What changes is what the
documentation tells you, and one of those things was wrong in a way that could have cost you a
planning decision.

### Fixed

- **The guide no longer tells you the publishable-key exchange is staging-only.** It said the
  endpoint was live on staging and would reach production later, and advised shipping to production
  on the deprecated `fanzoneSlug` path until it deployed. That has not been true for some time: the
  exchange answers in production, verified end to end with a live key. If you deferred the key path
  or built a fallback because of that note, you need neither. Four places carried it — the
  availability note, both quickstart snippets and the configuration reference — and all four now say
  the same thing: keys are minted per environment (`fpk_live_…` for production, `fpk_test_…`
  elsewhere), and `configure()` refuses a pair that disagrees before any network call, so move the
  key and the `environment` together. A live key that still does not resolve is a workspace
  provisioning question for your Fastory contact, and the `code` on `FastorySurfaceLoadFailed` names
  which refusal you hit.

  **Corrected.** Three of those four places are in the root `README.md` — the availability note, the
  Flutter quickstart's comment and the configuration reference — and the fourth is in the Flutter
  plugin's own `README.md`. The Swift quickstart never carried the note.
- **Three entries below now say when they stopped being true.** A changelog is usually read by
  landing in the middle of it, and three notes described a state of the world that has since changed:
  0.4.0's workaround for Retry after a refused key, which 0.4.3 made unnecessary; 0.3.0's warning
  that live keys would not resolve, superseded by the deployment above; and the staging host named in
  0.1.1, which became `https://staging.story.tl` in 0.2.0. Each keeps its original text as the record
  of the release that shipped it, and carries a note saying what superseded it.

### Changed

- **The failure-code reference lists only codes you can actually receive.** It used to name two that
  never reach a host and explain why they were absent — which put them in the list. If you see
  `sdk_application_id_required`, it is always the SDK refusing before it forms a request, never an
  answer from our API; a missing or malformed key never leaves the device either. Every code you can
  observe, and the behaviour behind it, is unchanged.
- **Two long entries below are easier to read.** The 0.4.0 notes on the Retry limitation and on
  `configure()` threading each said in one paragraph what four short ones say better. Nothing was
  removed but repetition.
- **Comments in the shipped Swift and Kotlin describe the code, not our test arrangement.** Four of
  them explained which of our own test classes needed a member to be visible. They now say what a
  reader of the source needs — why a member is reachable inside the module rather than private —
  which is the part that stays true when our tests are rearranged.

## 0.4.3

One defect, on the path every new integration takes. **No public name moves and nothing you call
changes** — the fix is behind the error view's own button.

### Fixed

- **Retry now recovers a hub that failed because the publishable-key exchange failed.** A fan who
  opened the games while their connection was down got our error screen, and the Retry button under
  it did nothing they could see: it reloaded the page that had failed, and a hub configured by key
  has no page yet — the fanzone to open comes back from `/sdk/auth/bootstrap`, and that call had not
  succeeded. The refusal was remembered for as long as the app lived, so every later tap re-showed
  the same screen without asking us again, and the fan was stuck until they killed the app. Retry
  re-runs the exchange now. **Nothing to change on your side, and one thing you can stop doing:** the
  workaround we documented — calling `configure()` again from your `FastorySurfaceLoadFailed(surface:
  hub)` handler — still works and is no longer needed.
- **What Retry still cannot do, stated because it is the half worth knowing.** `sdk_key_unknown`, a
  key we have revoked, and an application identifier the key does not declare refuse the second
  exchange exactly as they refused the first: the request goes out, comes back refused with the same
  `code`, and the error screen stays. Retry recovers a bad minute on the network, never a
  configuration we refuse — those codes are still the ones worth alerting on.
- **`sdk_rate_limited` is the one code Retry does not even re-ask on.** The error screen stays and no
  request leaves the device. That sanction counts requests from your users' *address* rather than from
  your key, and a third one blocks that address with no expiry — everyone behind one carrier NAT or
  one venue's wifi shares it. A button that re-asked would make us the looping client we tell you not
  to be.

### Changed

- **On iOS the key exchange now gives up after 15 seconds instead of 60 — an alignment on Android, not
  a new limit.** Android has always declared 15 seconds; iOS declared nothing and inherited
  `URLSession`'s 60-second default. The same dead network therefore kept a fan waiting four times
  longer depending on the phone they held, and an exchange slower than 15 seconds was already failing
  for every Android user. 15 seconds was the de facto contract; iOS now honours it too.
  **What that changes for you:** on a congested or 2G connection, an exchange that used to complete
  after 20-40 seconds on iOS now surfaces `FastorySurfaceLoadFailed` with `reason=network` instead. If
  you alert on that event, expect more of it from iOS on very slow networks — and note that those
  fans were already failing on Android. The fan's Retry recovers it. One asymmetry remains: iOS
  applies a single inactivity budget where Android applies a connect budget plus a read budget, so
  read 15 seconds as the shared budget without progress, not as a guaranteed ceiling.

## 0.4.2

### Changed

- **The published documentation now addresses only you.** Wording that only meant something inside
  Fastory — issue identifiers, repository paths, build-tool names — told you nothing you could act
  on, and every one of them is out of the files this release publishes. No public name moves and no
  behaviour changes.
- **Known limitations are still documented, in the terms you meet them in**: what you observe, what it
  costs you, the workaround when there is one, and whether a fix is planned.
- **`QA_CHECKLIST.md` is no longer published.** Nothing in it described SDK behaviour that
  `README.md` and `SPEC.md` do not already carry. A link to it on the default branch now answers 404.
- **The `android/` and `ios/` README files inside the plugin now say what each directory holds** — the
  SDK's native implementation, compiled into your app — instead of how those sources are maintained.

## 0.4.1

A correction release. **No public name moves and no behaviour you depend on changes** — five defects
found by consuming the published 0.4.0 packages from outside our own repository, four of which are
things we told you that were not true. Nothing here asks you to change code, with one exception
called out below: the iOS install instruction, which you should update in your own project.

### Fixed

- **Android: the SDK's R8 keep rule is now actually handed to your application.** The rule that keeps
  the bridge's JavaScript entry point alive under shrinking has shipped with the Android module since
  the bridge did — but no Gradle file declared `consumerProguardFiles`, which is the only thing that
  passes a library's rule to the app consuming it, so R8 never read ours. **Nothing broke, and it
  matters that you know why:** Flutter's Gradle plugin adds AGP's default rule file to every shrinking
  release build, and that file carries an equivalent rule, so the bridge survived whatever your own R8
  configuration said. If you read the FAQ's *Do we need ProGuard / R8 rules?* and wrote no keep rule
  of your own, you were protected by your build chain rather than by us. You are now protected by us,
  which is what that FAQ answer has always claimed. Nothing to change on your side.
- **iOS: the install instructions now pin up to the next *minor*, and you should follow them again.**
  They previously told you to pick *Up to Next Major Version*, or `from:` in your `Package.swift`.
  Both mean `>= 0.4.0, < 1.0.0`: Swift Package Manager gives a leading zero no special meaning, unlike
  the caret in some other ecosystems, so that range spans every future 0.x minor. This SDK ships
  source breaks in minors while it is on 0.x — *Upgrading from 0.3.0* in the README lists three —
  which made the recommended range one a future release could stop compiling in, without you asking
  for it. **Change your dependency to *Up to Next Minor Version*, or `.upToNextMinor(from:)` in your
  manifest.** If you want the Swift channel to be as immovable as the Flutter one, which pins a tag,
  use SwiftPM's `exact:` requirement instead. The demo project we ship as "resolve it exactly as an
  integrator does" carried the old range too, and now carries the new one.
- **The README now says what `configure()` does with a configuration it refuses, on each channel.**
  It said nothing at all, while its configuration table claimed `configure` *throws* when
  `developmentBaseUrl` is missing in development — which describes the Flutter channel and cannot
  describe the Swift one, where neither the initializers nor `configure(_:)` are declared to throw.
  The behaviour is unchanged and deliberate; only the silence about it is fixed. On Flutter,
  `configure()` throws a catchable `ArgumentError` before it reaches the platform channel. On native
  iOS, `configure(_:)` cannot throw: a **debug** build trips an assertion and terminates, and a
  release build returns having changed nothing. A Swift host that would rather handle it calls
  `try config.validate()` first. **The same section also states what a refusal is not**: it is not a
  rollback. The configuration already in force keeps applying on both channels, so only a host whose
  *first* `configure()` is refused ends up unconfigured — refuse a later one and `openGames()` opens
  the previous fanzone as though nothing had happened. The README's new *When `configure()` refuses
  your configuration* carries both channels side by side, because the mistake this catches — a
  publishable key and an environment that disagree — is exactly the one the staging-to-production
  move makes easy.
- **Flutter: a refused publishable key no longer appears in the exception message.** `configure()`
  still throws `ArgumentError` for the same reasons; the message now names the rule that was broken
  and the environment expected, instead of quoting your key at the end of the sentence. Logging a
  failed `configure()` is the ordinary thing to do, and it was sending the key to your crash reporter
  and your log aggregator for no purpose. A publishable key is not a credential — `SPEC.md` § 2.5 —
  so nothing was exposed by this; the value was simply useless in a third party's logs, and the Swift
  guard never did it. **If you match on the message text of this exception, it has changed** — and so
  have its `name` and `invalidValue` properties, which are now null for this one field, because
  `invalidValue` is where the key used to sit. The `ArgumentError` type itself, and every
  configuration this refuses, are unchanged. The other fields `configure()` refuses — a blank
  `fanzoneSlug` or `hubTabSlug` — still carry the offending value, deliberately: they are identifiers
  you chose, and seeing which one was blank is the point.
- **`SPEC.md` no longer points you at files this repository does not contain.** Four of its lines
  named files you have no way to open, and one of them made such a file *the* authority — § 9.1 told
  you to treat any unlisted failure `code` as a defect to report, and then said the closed list was
  that file. **The table in § 9.1 is the closed list**, and it always held the same values; a
  specification you hold now says so itself.

## 0.4.0

Everything specified since 0.3.0, released at once: a message bridge between your app and the web
content the SDK hosts, the identity API, the bridge's reply channel, a surface that fails to load
now telling your app so, and four defects a pre-release audit found. Plus one removal,
`workspaceId`.

It arrives as one upgrade, but it is five separate capabilities and they break in different places —
so each has its own section below, in that order, and the three source breaks are listed first.
**Read `Breaking` and you are done**: nothing else here asks anything of you.

### Breaking

- **Dart: `FastoryEvent` gains three subtypes.** It is a `sealed` class, so an exhaustive `switch` with
  no `default:` stops compiling until you add a case for **all three** — `FastoryBridgeMessage` (the
  bridge), `FastoryIdentityResolved` (the identity API) and `FastorySurfaceLoadFailed` (a hub or
  game that did not load). The analyzer points at each. Deliberate, under SemVer § 4 (anything may
  change in a `0.y.z` line), and the last such break planned before 1.0. The two native channels are
  purely additive: each new callback is defaulted to a no-op, so an existing delegate or listener
  keeps compiling untouched.
- **Android: the reply channel adds a dependency and a WebView floor.** The SDK now depends on
  `androidx.webkit`, because the reply channel needs the one Android API that reports which frame
  posted a message and from which origin — `addJavascriptInterface`, which the receive-only channel
  uses, reports neither. A reply carries a credential, so answering the wrong frame is not an
  acceptable failure: an `<iframe>` inside a game must not be able to read it. On a device whose
  WebView predates that API (Chrome 85, mid-2020) **the reply channel is simply absent** and the
  surface falls back to anonymous — everything else works as before.
- **`workspaceId` is gone from `FastoryConfig`**, on all three platforms. If you pass it, delete the
  argument; there is nothing to replace it with, and nothing it protected is now unprotected. It was
  an optional cross-check against the workspace your publishable key resolves to — but a key resolves
  exactly one workspace, so it was asking you to confirm something the key already settles. What
  actually stops a key opening a workspace it does not belong to is the exchange being bound to your
  application identifier, which the API refuses unless the owning workspace declared it on that key
  (`sdk_application_not_allowed`). That refusal is unconditional and happens on the side that holds
  the truth; the field was an opt-in copy of it, and could only ever be weaker.

### Added — the JS ↔ native bridge

The web content the SDK hosts can talk to your app, through a versioned message envelope.

- A Fastory web surface (the hub, or a game) can post `{"v": 1, "type": "…", "payload": {…}}` and your
  app receives it as a **sixth event**: `FastoryBridgeMessage` on `Fastory.events` (Flutter),
  `onBridgeMessage` (Android), `fastoryBridgeMessage(type:payload:)` (iOS). The callback is a no-op by
  default on every platform, so upgrading without touching your call site changes nothing.
- **Additive, and no part of navigation.** The hub, the games and the external-link routing behave
  exactly as they did in 0.3.0 whether or not the web side posts anything.
- **Versioned, with an allow-list.** Anything that is not envelope version `1` carrying a type the SDK
  knows is silently ignored — so a later web release can introduce a message type without breaking an
  app already in the stores. Malformed input never throws.
- **One type today:** `fastory:ready`, a liveness signal meaning the embedded Fastory surface has
  rendered and speaks this envelope. Do not depend on receiving it.
- **No JavaScript is injected.** The entry point exists by native registration alone
  (`window.webkit.messageHandlers.fastory` on iOS, `window.fastory` on Android).
- **Bounded input.** A message over 65 536 characters is refused before it is parsed, and every drop
  is traced at debug level with its reason (see `SPEC.md` § 13.6 for how to turn the diagnostics on —
  they are off in release builds, as an SDK inside your app should be).
- Full contract in `SPEC.md` § 13. It carries a ≤ 16 ms budget for decode plus delivery; treat that as
  a regression tripwire rather than a latency figure, since the real cost is microseconds.

### Added — the identity API

Tell the SDK who the fan is: one `identify` method with three modes, plus `logout`. Only the anonymous
mode resolves in this release; the other two are the final signatures, reserved.

- **`Fastory.identify(...)` and `Fastory.logout()`** — the whole identity API, and it is now
  frozen: three mutually-exclusive modes behind one method. `anonymous` is what the SDK has always
  done (each surface's web page mints its own device visitor) and it is the only one that resolves
  today. `fanId` (a Fastory login through the system browser) and `hostToken(jwt)` (your backend
  asserts an identity it already authenticated, so the fan types nothing) ship in later releases and
  reject with `identify_mode_unavailable` until then. They are declared now on purpose: adopting them
  later must not be a breaking change for you.
- **`identityResolved`** — emitted once per successful `identify`, before any hub or game opening
  carrying that identity, so you never attribute a session to the wrong fan. A refused identification
  emits nothing; its error comes back from the call.
- **Calling `identify(anonymous)` twice gives you the same fan.** Repeated calls — across app launches,
  or defensively before every `openGames()` — are a no-op, not a new visitor each time.
- **An app that never calls `identify` behaves exactly as it did in 0.3.0**, and an app that starts
  calling `identify(anonymous)` keeps the visitor it already had. Nothing about the hub, the games or
  the URLs moves.
- **`logout()` signs the fan out of Fastory only.** It clears the Fastory session on the fanzone and
  story domains and nothing else: your own session, your own cookies and your own web storage are
  never touched. Symmetrically, signing a user out of your app does not sign them out of Fastory —
  call `logout()` for that.
- **The documented promise that the hub and the game share a session was wrong, and is withdrawn.**
  `SPEC.md` § 7 said the two WebViews shared a cookie store *"so the game inherits any session state
  established in the hub"*. They cannot: the hub and the game are different sites, and the game (which
  loads with `embed=1`) reads no storage at all. If you read that paragraph as "games already know who
  the fan is", they do not: a game asks the SDK, and the only thing the SDK can answer with is the
  standing value you set with `setBridgeReply()`, new in this release. § 7 now describes what
  actually happens, and § 7.4 specifies what a sign-out erases.

  **Corrected.** "Reads no storage at all" was wrong: the game page reads and writes its own cookies
  and web storage on its own site, like any page. What it does not read there is a session — it asks
  its host page for one, and has none in an SDK WebView — so the rest of this entry stands.
- **The shared `WKProcessPool` is gone on iOS.** Deprecated since iOS 15 and documented by Apple as
  having no effect, so it produced a deprecation warning and nothing else. WebKit decides process
  sharing on its own at the SDK's iOS 15 floor. No behavior change; one less warning in your build.

### Added — the bridge's reply channel

The web can ask the SDK a question and get an answer. One method for you, `setBridgeReply` — and the
first thing it unlocks is a game knowing who the fan is.

- **`Fastory.setBridgeReply(type, payload)`** — declares what the SDK answers the next time an
  embedded surface asks for something. Today there is exactly one thing it can be asked
  (`FastoryBridgeRequestType.userToken`), and it exists because a game has no way to know the fan on
  its own: when it runs inside a page it asks that page, and inside the SDK there is no page to ask.
  Set the answer before opening a game and the SDK stands in for the missing host.
- **A request always gets a reply.** If you have set nothing, if the surface asks for something this
  SDK version does not know, or if the message is malformed, the page is told so explicitly — it is
  never left waiting. That is deliberate: silence is indistinguishable from a hung SDK.
- **The bridge is registered on every SDK WebView** — hub, game sheet and preloaded games — and still
  injects no JavaScript into your users' pages. The answer travels back on the channel the question
  arrived on, which is the platform's own return path.
- **"The bridge is receive-only" is not the right description of it.** The SDK never speaks to a page
  first, but it does answer one that asks. Pushing data into a page unprompted remains out of scope.
- An app that never calls `setBridgeReply` is unaffected by this capability.

### Added — a surface that does not load now tells your app

Until this release, a Fastory surface that failed to load showed the fan an error screen that does not
belong to your app, and told your app nothing at all. You could not log it, alert your team, or offer
the fan something else.

- **`FastorySurfaceLoadFailed`** on `Fastory.events` — `onSurfaceLoadFailed` on Android,
  `fastorySurfaceLoadFailed(_:)` on iOS. It carries which surface failed (`FastorySurface.hub` or
  `FastorySurface.game`), a `FastoryLoadFailureReason`, and the cause: the API's own `code` when the
  refusal came from your publishable key, the HTTP `statusCode` when it came from the page itself.
- **Branch on the reason, read the cause.** `FastoryLoadFailureReason.rejected` means something
  answered and refused — `code` or `statusCode` says what. `network` means nothing answered: no
  connection, DNS, timeout. `unknown` is everything else. Three cases, so a simple "is Fastory
  reachable?" check is one branch rather than a match over the codes below.
- **A revoked key is now distinguishable from a phone in a tunnel.** They were not: a revoked key, an
  application identifier your workspace never declared, and no network produced one identical screen
  and one identical silence. The API had been answering `sdk_key_unknown`, `sdk_key_revoked`,
  `sdk_application_not_allowed` and `sdk_rate_limited` all along; the SDK was discarding them. Read
  `sdk_rate_limited` as a signal to back off, not to retry: repeated sanctions escalate to an
  address block with no expiry that is lifted only on request — ask your Fastory contact. With
  the two the SDK mints itself — `http_<status>` and `sdk_application_id_required` — that is six
  things `code` can carry and no others: five names, plus the `http_<status>` family for a refusal
  that named no code of its own. Cover those and you have covered the field. `sdk_key_unknown`
  is the one worth reading twice: it means we know no such key, which covers a key **deleted** in the
  back-office and a workspace that no longer exists, not only a typo in a build you never shipped. An
  app already in the field can meet it.
- **The game sheet now has an error view too**, with Retry — a game that failed to load used to be a
  black sheet. The hub has had one since 0.1.
- **An opening event no longer fires on a surface that failed.** `hubOpened` used to go out while the
  screen showed the error view, so an app counting it counted hubs that never loaded. It now announces
  a surface whose page actually loaded — and a surface that never opened sends no closing event
  either, so `hubOpened` … `hubClosed` still pair up. A hub that was pre-warmed still announces itself
  the instant it appears; nothing about the fast path changed.
- **Nothing is retried for you, and nothing is reported twice.** The SDK reports; you decide. A single
  failed load produces exactly one event, cancellations the SDK causes itself when routing a game or
  an external link produce none, and a failed image or XHR inside a page produces none.
- **Known limitation: Retry does not recover a refused publishable key.** A fix is planned.
  - *What you see.* The hub fails on a refused key exchange, the fan taps Retry, and the same error
    screen comes back. No request leaves the device: Retry reloads the page that failed, and a hub
    configured by key never produced one — the exchange's outcome is remembered per configuration,
    failure included.
  - *What it costs you.* A fan whose exchange failed on a bad connection cannot retry their way out.
    Pages that failed on their own, and the deprecated `fanzoneSlug` path, reload on Retry as before.
  - *The workaround.* Call `configure()` again from your `FastorySurfaceLoadFailed(surface: hub)`
    handler — **any second call, on both platforms**, with the configuration already in force or a
    new one. On Android an equal `configure()` leaves the previous failure readable until the new
    exchange answers, so the recovery can land on the open after next.

  **No longer true.** It was accurate for 0.4.0 and is left as the record of that release: since
  0.4.3 Retry re-runs the exchange itself, and the `configure()` workaround above is no longer
  needed. Read the current guide, not this note.

### Fixed — four defects the pre-release audit found

One of them lets an identity outlive the fan it names.

- **`logout()` revokes the answer the SDK gives your games.** The value set through `setBridgeReply`
  had no end: signing a fan out erased their web session and dropped the warm hub, and the next game
  that asked for the fan's token was still handed the one you set for the fan who just left. The same
  value also survived a reconfiguration, so a token minted for production could be served to a staging
  page. It is dropped at three points — `logout()`, an `identify()` that resolves a *different* fan,
  and a `configure()` that replaces the configuration with a different one — and the next request is
  answered `unavailable` explicitly, never with silence.
  - **What you have to do:** if your app sets a standing answer, set it again after any of those three
    calls. The SDK does not announce the revocation, because all three are calls you just made.
  - **The rule is deliberately coarse on `configure()`:** *any* difference revokes, a `theme` switch
    included. Guessing which parts of a configuration a credential depends on would mean reading the
    credential, and being wrong in that direction is a leak.
  - `SPEC.md` § 13.8.6 is normative; § 2.6.1 and § 7.4 point at it. The example app's *SDK* tab shows
    the revocation on screen when it happens.
- **Android: opening the games twice in a row no longer stacks two hubs.** `openGames()` was not
  idempotent on this platform, and the hub `Activity` declared no launch mode — so a double tap on
  your own "Games" tab, the most ordinary gesture there is, opened a second hub over the first. Your
  app then received two `hubOpened` for one hub the fan could see, `close()` returned them to the hub
  underneath instead of to your app, and the page the hidden hub kept warm on its way out overwrote
  the other one without releasing it, leaking a WebView per stack. Asking for the games while a hub is
  up now does nothing at all, exactly as it always has on iOS.
  - **Nothing to change on your side**, and nothing new to catch: it is a silent no-op, not an error.
    If you were counting `hubOpened` to drive your own UI, the count is now the one you expected.
  - **A `close()` issued in the instant between `openGames()` and the hub appearing is honoured too** —
    the hub finishes on arrival rather than showing up after you asked for it to be gone.
  - `SPEC.md` § 2.1 states the rule for both platforms and § 2.3 the Android launch mode that backs it.
- **iOS: re-configuring no longer opens the previous configuration's fanzone.** A second `configure()`
  with a different configuration replaced the configuration but kept the hub page already warmed for
  the old one, so the next `openGames()` showed the wrong fanzone — a multi-club app opened the wrong
  club, a staging switch opened production. It escaped notice because the teardown sat behind the
  warm-up, which does nothing at all when the SDK is configured by key: the fanzone to open is not
  known until the API answers. So the path that never cleaned up was the publishable-key path — every
  integration configured by key rather than by fanzone slug. Android already behaved correctly;
  `SPEC.md` § 2.1 now states the rule for both, including that re-configuring with an *equal*
  configuration must keep the warm hub.
  - **A warm hub is only reused for the configuration its page was loaded under**, on both platforms.
    Dropping it at `configure()` time is not enough on its own: the hub is put back into the warm slot
    when it is closed, so closing it *after* a re-configure returned the previous club's page to the
    slot the teardown had just emptied. The same stamp applies to a cached publishable-key exchange, so
    a workspace resolved for one configuration can no longer answer for another.
  - **An equal `configure()` no longer costs you a cold hub open on iOS.** Warming up did not check
    whether anything was already warm, so a re-configure with the same configuration flushed every
    preloaded game and replaced the rendered page with one still loading. Android always had that
    guard. `SPEC.md` § 2.1 now binds the warm-up path as explicitly as the teardown.
- **`configure()` can be called from any thread, and no longer competes with your first screen.**
  Initialising the SDK from a background bootstrap used to crash the host app at launch: `configure()`
  allocated a WebView and loaded it on whichever thread you called it on. It now stores your
  configuration on your thread and schedules that work itself.
  - **The hub is warmed once your app is on screen, not during `configure()`.** Building the hub
    WebView at `configure()` competed with your app's first paint on every launch, for every
    integration on the deprecated `fanzoneSlug` path. It is deferred to the first frame, and a
    background launch warms nothing. Opening the hub is unchanged — a deferral, not a removal.
  - **`SPEC.md` § 2.7 is new** and states which thread each method may be called from. Only
    `openGames()` still requires the main thread: it takes your own `UIViewController` / `Context`, so
    you are already in UI code. Everything else is callable from anywhere, and every callback still
    arrives on the main thread as before.

### Fixed — elsewhere

- **`hubOpened` was missing on iOS whenever the hub had been pre-warmed** — which, configured by
  `fanzoneSlug`, is every opening that goes well. The event carries the slug of the fanzone being
  opened, and the SDK only looked that slug up on the path it skips when the page is already loaded, so
  the better the warm-up worked the more reliably the event went missing. It now fires on every
  presentation whose page loaded, warmed or not, and `hubOpened` … `hubClosed` pair up again — a hub
  that fails to load sends `FastorySurfaceLoadFailed` and neither of the pair (see *a surface that
  does not load* above). Android and Flutter on Android were never affected by the missing event.
- **The Android dependencies the plugin bundles can no longer come up short.** They are declared in
  two places and nothing held those equal, so a library added in one could be missing where your
  build reads it, and the failure would only appear at compile time. The two are kept equal now.

### Notes

- **Erasure is scoped, by name and by origin, never wholesale.** On both platforms the cookie and
  web-storage stores are shared with your app, so the SDK expires a declared list of Fastory cookies on
  the Fastory origins rather than calling any "clear everything" API. That is a hard rule, not a
  precaution: the convenient call would sign your users out of your own services.
- An identity change also drops the warm hub and the preloaded games — they were rendered for the
  previous fan. Expect the next `openGames()` after a `logout()` to be a cold open.
- `identify` never blocks and never throws across the bridge. Every failure carries a machine-readable
  code (`identify_mode_unavailable`, `invalid_host_token`, `not_configured`, …) and leaves the SDK in a
  clean anonymous state — never half-identified. Branch on the code, never on the message.

## 0.3.0

Configure the SDK with a workspace publishable key instead of a fanzone slug, and tell the web
surfaces which appearance to render in.

### Added

- **`configure` by publishable key** — create one in the workspace settings and pass it as
  `publishableKey`; the SDK exchanges it for the fanzone to open. Pass `workspaceId` too and a key
  belonging to a different workspace is rejected instead of silently opening someone else's
  fanzone. A malformed key, a bare prefix, or a key minted for another environment fails **at
  configure time**, with a typed error — not later at the first network call.
- **`theme`** — `light` or `dark`, forwarded to the hub and game URLs alongside the existing
  `locale`. The web side does not read it yet, so setting it is inert until it ships there. Neither
  value ever overwrites one the fanzone already put on its own game links.

### Deprecated

- **`fanzoneSlug`** — still accepted, and still behaving exactly as in 0.1, for the whole 0.x line.
  Upgrading without touching your call site does not break: nothing becomes a compile error before
  1.0. Each platform flags it the way its language allows.

### Notes

- **The key exchange is served on staging, not yet on production.** `environment: staging` with an
  `fpk_test_…` key works today; an `fpk_live_…` key against production resolves nothing until the
  endpoint deploys there, and `openGames()` shows the hub's error view. Production integrations stay
  on the deprecated `fanzoneSlug` until then — that path calls no endpoint and is unchanged by this
  release.
  **No longer true.** It was accurate for 0.3.0 and is left as the record of that release: the
  exchange has since been deployed, and live keys are no longer refused for want of the endpoint.
  Read the current guide, not this note.
- Configured by key, the hub cannot be warmed up before the exchange resolves — there is no URL to
  warm yet. The hub's existing loading state covers the round trip, and a rejected key lands on the
  existing native error view rather than a blank web view.
  **No longer true.** It was accurate for 0.3.0 and is left as the record of that release: the hub is now prepared as soon as the exchange resolves, so the first opening no longer pays
  for the round trip. Read the current guide, not this note.
- Errors carry the API's machine-readable code (`sdk_key_revoked`, `sdk_application_not_allowed`,
  `sdk_rate_limited`, …). Branch on the code, never on the message.
- The key only bootstraps for the application identifiers declared on it — your iOS bundle
  identifier and Android package name. Create the key with them, or every call is refused.

## 0.2.0

Native iOS apps can now consume the SDK as a Swift package, and heavy games get the whole device
budget while they are on screen.

### Added

- **Swift package (SwiftPM)** — native iOS apps no longer need Flutter to embed the SDK. Add
  `https://github.com/KrashStudio/fastory-sdk-mobile` in Xcode, or `from: "0.2.0"` in your own
  `Package.swift`, and call `Fastory.configure(_:)` then `Fastory.openGames(from:)`. The Flutter
  plugin is unchanged and keeps its own install path. Every release now publishes both channels
  from the same commit: `sdk-vX.Y.Z` for Flutter, the bare `X.Y.Z` tag that SwiftPM resolves.

  **Superseded.** `from: "0.2.0"` accepts every later 0.x minor, and this line ships source breaks in
  minors. Since 0.4.1 the install instruction is *Up to Next Minor Version* in Xcode, or
  `.upToNextMinor(from:)` in your manifest — the 0.4.1 entry says why.

### Fixed

- **Heavy games no longer share the device with the games waiting behind them** — up to three
  preloaded games stayed fully resident while another was being played. Set aside, their timers
  are throttled, but they keep their page, their textures and their graphics contexts, and every
  web view shares one content process and therefore one memory budget. Presenting a game now
  releases the others and abandons the preload in flight; closing rebuilds them, the game just
  closed first. Opening from the hub stays instant. Reopening a *different* game in the seconds
  after a close may be a cold open — deliberate: a smooth game on screen comes first.
- **Games served from the staging environment open in the game sheet again** — the SDK expected a
  host the platform does not serve there, so a staging game was treated as an external link and
  handed to the system browser, losing the cookies shared with the hub and the `gameOpened` event.
  Production was never affected.

### Changed

- The package no longer ships its test suite. Nothing an integrator consumes changes.

## 0.1.4

Game preloading now also finds games referenced by direct link, not only by game components.

### Fixed

- **Games referenced by direct URL are preloaded again** — on hubs whose tiles are plain links
  (a button pointing straight at the game's `/s/…` URL) instead of game components, discovery
  found nothing, so no game was preloaded and every tap fell back to a cold load. Discovery now
  also collects direct game URLs from the hub page's embedded data (same read-only query, page
  behavior still never modified), so those hubs get warm, instant game opens too. Tiles linking
  to anything other than a game are unaffected: they still follow the URL policy and are never
  preloaded. (Spec §11.1, spec version 0.1.4.)

## 0.1.3

Games open instantly (hub-driven preloading) and closing a game now truly stops it.

### Changed

- **Closing a game actually ends it** — dismissing the game sheet pauses media playback right away
  and discards the played WebView: audio stops instantly and no game state survives the close.
  Previously the played page was kept and reloaded best-effort in the background, so a slow or
  failed reload could resurface the game mid-session, sometimes still playing sound.
- **Games are preloaded from the hub** — once the hub has loaded, the SDK discovers the games of
  the hub tab (read-only query of the page's embedded data; the page's behavior is never modified)
  and warms them one at a time in background WebViews: up to 12 games are fetched (warming the
  HTTP cache for all of them) and the first 3 stay alive, so tapping a tile presents an
  already-rendered game. A closed game is re-warmed first, ahead of untouched games. Preloading
  never runs while a game is being played, and everything is dropped under memory pressure.
  (Spec §11, spec version 0.1.3.)

## 0.1.2

Reopening a game now starts fresh, and `configure()` is safe to call straight from `main()`.

### Changed

- The default `hubTabSlug` is now **`games`** (was `games-app`), matching the Fanzone hub tab
  convention. Hosts passing an explicit `hubTabSlug` are unaffected.
- **Games restart on reopen** — closing the game sheet reloads the game in the background in the
  retained WebView. Reopening the same game is still instant, but the player lands on the start
  screen instead of back in the middle of a session. Visitor session and consent are preserved (the
  reload reuses the shared cookie store); media autoplay stays gesture-gated, so nothing plays while
  the reload happens off-screen.

### Fixed

- `configure()` now calls `WidgetsFlutterBinding.ensureInitialized()` itself. Calling `configure()`
  from `main()` before `runApp()` previously failed silently (unawaited platform-channel call), and
  every later `openGames()` rejected with `not_configured`.

## 0.1.1

Faster opens (warm hub and game WebViews), stories-domain game links, and a corrected consent hint.

### Changed

- **Instant hub** — the hub WebView is created and loaded as soon as `configure()` is called, and
  kept warm across sessions: `openGames()` presents an already-rendered page instead of reloading
  every time, with the scroll position preserved.
- **Warm game sheet** — the game WebView is retained across opens: reopening the same game is
  instant with its state preserved; opening another game reuses the warm webview and renderer
  process. The game WebView is only ever created when the first game sheet opens, never
  preemptively.
- Warm WebViews are dropped when the configuration changes and under system memory pressure.
- **Consent hint is now `consent=0`** on both the hub and game URLs (was `consent=1` on the hub in
  0.1.0). The web still suppresses its cookie banner, but the SDK no longer asserts analytics
  consent the host app never collected. (Spec §3.2/§3.3.)

### Added

- Game links served from the Fastory stories domains (`https://story.tl`, `https://test.story.tl`)
  with an `/s/` path now open in the game sheet; any other stories-domain path still opens in the
  system browser. (Spec §4.)

  **No longer true.** The staging host named here is the one 0.1.1 shipped; it became
  `https://staging.story.tl` in 0.2.0.
- Game URLs now carry the `consent` hint like the hub, so the story player no longer shows its own
  cookie banner inside the game sheet.
- The `hubOpened` event now carries the `fanzoneSlug` (`FastoryHubOpened(fanzoneSlug)` /
  `fastoryHubOpened(fanzoneSlug:)` / `onHubOpened(fanzoneSlug)`), mirroring how `gameOpened` carries
  the game slug. (Spec §5.3, spec version 0.1.1.)

## 0.1.0

Initial release — the "ultra-light" SDK: a native WebView container with a strict URL-interception
policy. No authentication, no analytics, no JavaScript injection.

### Added

- **Flutter plugin `fastory_sdk`** — public API: `Fastory.configure(FastoryConfig)`,
  `Fastory.openGames()`, `Fastory.close()`, plus a broadcast `Fastory.events` stream emitting
  `FastoryHubOpened`, `FastoryHubClosed`, `FastoryGameOpened(slug)`, `FastoryGameClosed`,
  `FastoryExternalLink(url)`.
- **Games hub (WebView A)** — full-screen native view loading the Fanzone's hidden games tab
  chromeless (`?tab=…&chrome=0&consent=1`), edge-to-edge with a native close button; native
  loading indicator and an error view with retry on load failure (offline, DNS, HTTP ≥ 400).
- **Game sheet (WebView B)** — native bottom sheet opening any Fanzone game (`/s/{slug}`), URL
  augmented with `embed=1&utm_source=sdk`; edge-to-edge, dismissible by swipe (iOS) or back
  (Android); in-place game-to-game navigation with correct `gameClosed`/`gameOpened` bracketing.
- **URL interception policy** — every navigation (including `window.open`) is decided natively:
  same-origin `/s/` → game sheet; same-origin → in place; any other origin or non-http(s) scheme →
  system browser with an `externalLink` event.
- **Shared session** — both WebViews share cookies and web storage (single `WKProcessPool` +
  `WKWebsiteDataStore.default()` on iOS, global `CookieManager` on Android), so consent and visitor
  session survive between the hub and the games and across app restarts.
- **Android back handling** — back closes the sheet first, then navigates the hub history, then
  closes the hub.
- **Environments** — `production` (`fanzone.me`), `staging` (`staging.fanzone.me`) and
  `development` (integrator-provided base URL). Config defaults: `production`, hub tab `games-app`.
- **Example app** — Flutter demo of a host app embedding the SDK (bottom bar, Games entry).
- Platform floor: iOS 15.0, Android `minSdk 24`, Flutter ≥ 3.10 (Dart ≥ 3.0).
