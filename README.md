# Fastory Mobile SDK — Integration Guide

Audience: host app engineering teams integrating the SDK.
Scope: Fastory Mobile SDK v0.6.1 (ultra-light, WebView-based).

Three ways to consume it, same behavior and same version:

| Channel | For | How |
|---|---|---|
| **Flutter plugin** | Flutter apps | git dependency on this repo, `path: flutter/fastory_sdk` |
| **Swift package** | Native iOS apps | Swift Package Manager, this repo's root package |
| **Android library** | Native Android apps | Gradle dependency on `io.fastory:fastory-sdk`, from Maven Central |

The real logic is native in every channel — the Flutter plugin is a thin bridge over the same Swift
and Kotlin cores, and the Android library is the Kotlin core itself.

## Overview

The SDK opens the Fastory games hub of your Fanzone inside your app, in five steps:

1. Your app calls `Fastory.openGames()` (e.g. from your footer tab).
2. The SDK presents a full-screen native view containing **WebView A**, which loads the hub — a hidden tab of your Fanzone: `https://fanzone.me/your-fanzone?tab=games&chrome=0&consent=0`.
3. The user taps a game image. The hub triggers `window.open(url)`; the SDK intercepts the navigation natively.
4. The SDK presents a native bottom sheet ("toaster") containing **WebView B**, which loads the game: `https://fanzone.me/s/{slug}?embed=1&utm_source=sdk&consent=0`. `utm_source=sdk` replaces the `utm_source` the link carries, so every game the SDK opens is counted as SDK traffic — from the hub, or from another game already in the sheet; the link's other parameters reach the game exactly as written.
5. Any navigation to an origin other than `fanzone.me` opens in the system browser — except a `/s/` link on a Fastory stories domain, which is a game and opens in the sheet like step 4 (see *URL interception* below). Closing the sheet returns to the hub; closing the hub returns to your app.

```
+---------------------------------------------------------------+
|                           Your app                            |
|                                                               |
|   footer tap --> Fastory.openGames()                          |
|                        |                                      |
|                        v                                      |
|   +-------------------------------------------------------+   |
|   |            Full-screen native view                    |   |
|   |   WebView A (hub)                                     |   |
|   |   fanzone.me/your-fanzone?tab=games&chrome=0          |   |
|   |                                                       |   |
|   |   tap game image (window.open)                        |   |
|   |            |                                          |   |
|   |            |  intercepted natively (URLPolicy)        |   |
|   |            v                                          |   |
|   |   +-----------------------------------------------+   |   |
|   |   |   Native bottom sheet ("toaster")             |   |   |
|   |   |   WebView B (game)                            |   |   |
|   |   |   fanzone.me/s/{slug}?embed=1&utm_source=sdk  |   |   |
|   |   +-----------------------------------------------+   |   |
|   +-------------------------------------------------------+   |
|                                                               |
|   any non-fanzone.me origin ------> system browser            |
+---------------------------------------------------------------+
```

## Prerequisites

- iOS 15.0+ (deployment target)
- Android minSdk 24
- Flutter >= 3.44.0 (Dart >= 3.12) — Flutter channel only. The plugin applies no Kotlin Gradle plugin
  of its own: your Android build compiles its Kotlin, through Flutter's Gradle plugin from 3.44, or
  through AGP's built-in Kotlin once you turn `android.builtInKotlin` on. Nothing to add to your
  Gradle files.
- Android Gradle Plugin 8.2+, Kotlin 1.9+, a JDK 17 toolchain and `compileSdk` 34+ — native Android
  channel only; the versions the library is built and tested with, and the `compileSdk` its AndroidX
  dependencies require of the app that consumes them

## Install

### Flutter

Add the SDK as a git dependency in your `pubspec.yaml`, pinned to a release tag:

```yaml
dependencies:
  fastory_sdk:
    git:
      url: https://github.com/fastoryapp/fastory-sdk-mobile
      path: flutter/fastory_sdk
      ref: sdk-v0.6.1
```

Then:

```sh
flutter pub get
```

On iOS, Flutter resolves the plugin through whichever dependency manager your app uses, and there is
nothing to add for either:

- **Swift Package Manager**, Flutter's default since 3.44: the plugin is a Swift package and needs no
  CocoaPods — nor does your app, unless another of its plugins does. If your app resolved the plugin
  through CocoaPods before, Flutter
  switches it over at the next build; once no plugin of your app needs CocoaPods any more, it prints
  the steps to remove CocoaPods from the project — optional, and only worth it if no other part of
  your app needs it.
- **CocoaPods**, when Swift Package Manager is disabled: the plugin's podspec resolves as before,
  with the platform pinned in your `Podfile` — `platform :ios, '15.0'`.

On Android, the plugin asks for one line in your app's Gradle build before it builds at all — see
*Every channel* at the end of *Install*.

### Native iOS (Swift Package Manager)

In Xcode: *File > Add Package Dependencies…*, enter `https://github.com/fastoryapp/fastory-sdk-mobile`, pick **Up to Next Minor Version**, and add the `FastorySDK` library to your app target. Or declare it in your own `Package.swift`, and name the product in the target that imports it:

```swift
platforms: [.iOS(.v15)],
dependencies: [
    .package(url: "https://github.com/fastoryapp/fastory-sdk-mobile.git", .upToNextMinor(from: "0.6.1"))
],
targets: [
    .target(
        name: "YourApp",
        dependencies: [.product(name: "FastorySDK", package: "fastory-sdk-mobile")]
    )
]
```

**Pick the minor rule, not *Up to Next Major Version*, for the whole 0.x line.** SwiftPM's `from:` means *at least this version, and anything below 1.0.0* — it gives a leading zero no special meaning, unlike Cargo's or npm's caret, so it is a range across every future minor. This SDK ships source breaks in minors while it is on 0.x: *Upgrading from 0.3.0* below lists three that arrived in 0.4.0, one of which deletes a configuration field your code passes. *Up to Next Major Version* accepts all of that without asking you. The minor rule accepts patch releases — fixes, and no change to the API the SPEC declares — and stops there. *Upgrading from 0.5.0* below lists the one exception a patch has made: names that were public without ever being declared.

The Flutter and Swift channels are not identical on this point, and it is worth knowing which you have: the Flutter snippet above pins one immutable tag, so it never moves until you edit it, while the rule here still takes a patch release on its own. If you want the Swift channel to behave exactly like the Flutter one, use SwiftPM's `exact:` requirement with the same version, or *Exact Version* in Xcode.

Each release carries two tags on the same commit: the bare version, which is the only form SwiftPM resolves, and `sdk-v<version>`, the name the Flutter channel uses.

### Native Android (Maven Central)

Add the library to your app module's `build.gradle.kts`, pinned to an exact version:

```kotlin
dependencies {
    implementation("io.fastory:fastory-sdk:0.6.1")
}
```

It resolves from `mavenCentral()`, which a new Android project already lists among its repositories. Pin the exact version, as the Flutter channel pins its tag: on the 0.x line a minor release may break source, and Gradle moves an exact version only when you edit it. Every release publishes the library at the same version as the two tags above.

The library brings its own dependencies (see *What does the SDK add to app size?*) and its own R8 keep rule. Beyond the prerequisites above, your app declares one thing, the `appAuthRedirectScheme` manifest placeholder, without which the manifest merge fails — see *Setting up `fanId`*.

A Flutter app already embeds this library through the plugin: add one channel or the other, never both, or the build fails on duplicate classes.

### Every channel

Beyond the minimum OS versions above (iOS deployment target 15.0 in your Podfile/Xcode project, `minSdkVersion 24` in your Android Gradle config), one native step is required, on Android: the `appAuthRedirectScheme` manifest placeholder, set to your application id in lowercase. **Your Android build fails at manifest merge without it**, whether or not you ever call `fanId` — *Setting up `fanId`* below has the line, and the URL scheme iOS needs once you adopt that mode.

## Upgrading from 0.5.0: names that were never part of the API

Every name the SDK declares keeps working, unchanged. What 0.5.1 removes is a set of names the native code made public without the SPEC ever declaring them — internal machinery an integrator had no reason to call, and which would otherwise have become a contract with the Android core's first publication on Maven Central, in this same release.

**Swift** — `URLPolicy` and `NavigationDecision`, the key-exchange error type `FastoryBootstrapError` (a refused key always reached you as `FastoryLoadFailure.code` or `FastoryIdentifyError.rejected(code:)`, and still does), `FastoryEnvironment.baseURL`, the two publishable-key prefix constants, the static `FastoryConfig.validate(fanzoneSlug:hubTabSlug:)` (call `validate()` on the configuration instead) and `FastoryIdentity.mode`.

**Kotlin** — `UrlPolicy` and its decision enum `NavigationDecision`, the bridge object `FastoryBridge`, the hub `Activity` `FastoryHubActivity`, the game sheet `GameBottomSheet`, `FastoryConfig.baseUrl`, its URL builders (`hubUrl`, `membershipUrl`, `staticHubUrl`) and its publishable-key prefix constants, and the `wireName` of `FastorySurface` and `FastoryLoadFailureReason`. The library's Android theme and ids become private too; the six strings you may redefine (see *Offline*) stay public.

If your code names none of these, there is nothing to do. A Flutter app is concerned only if its own Swift or Kotlin code imports the plugin's native classes, which the plugin never asked of it. If you used one, write the value yourself: the surface and failure-reason names are the lowercase strings of SPEC § 5.3 and § 9.1, the prefixes are `fpk_live_` and `fpk_test_`, and the base URLs are the table in SPEC § 3.1.

## Upgrading from 0.4.x: five source breaks and one Android build line

0.5.0 adds `openMembership()` with its own pair of events, and `FastoryIdentityRevoked`. No method you already call moves or changes signature, and nothing is removed — but two public types gain cases, four in all, and an exhaustive `switch` over either stops compiling until you add them; and on Swift one error case changes the type of the value it carries. Five source breaks in all, though no host meets every one: a Flutter host meets the four new cases, a Swift host `FastorySurface` and that error case, a Kotlin host `FastorySurface` alone. On Android your build also needs one line it did not need before.

**1. `FastorySurface` gains `membership`, on all three channels.** Read this one first: it is a plain public enum on Swift and Kotlin as well as in Dart, so a `switch` or a `when` used as an expression that already covers `hub` and `game` stops compiling there too — this minor is *not* additive for a native host. Add the case, or an `else` / `default:` branch. You meet this type on one event only, `FastorySurfaceLoadFailed`, which now also reports a membership panel that did not load; a host that never inspects a failed load has nothing to change.

**2. Dart: `FastoryEvent` gains `FastoryMembershipOpened` and `FastoryMembershipClosed`.** Same `sealed` rule as 0.4.0, two cases this time. The two native listeners stay additive — each new callback has a no-op default, so an existing delegate or listener keeps compiling.

**3. Dart: `FastoryEvent` also gains `FastoryIdentityRevoked`.** It tells you that a fan you identified lapsed to anonymous, and why (see *Identity*). It is a third new case of the same `sealed` type, so an exhaustive `switch` needs it as well. The native listeners stay additive here too: the new callback has a no-op default.

**4. Swift: `FastoryIdentifyError.rejected` now carries `code: String?`.** It carried a `String`: the API's code is now `nil` when a refusal named none. A `case .rejected(let code)` that hands `code` on as a `String` stops compiling until you unwrap it. Kotlin's `FastoryIdentifyException` gains it as `detailsCode`, a nullable property with a default, and the Flutter channel reads it from `PlatformException.details`, so neither is affected.

**And one build line, on Android: declare the `appAuthRedirectScheme` manifest placeholder.** 0.5.0 brings AppAuth, the OpenID library the `fanId` login runs through, and its manifest reads that placeholder: set it to your application id, as *Setting up `fanId`* shows. Without it your build fails at manifest merge, whether or not you ever call `fanId`. It is a build line, not a source break; iOS needs nothing until you adopt `fanId`.

**Nothing else asks anything of you.** `openMembership()` is a call you add when you want the panel, not a migration: it needs the publishable key you already configure with. If you add it, consider adding `membership` to `prewarm` too, so its first opening is as instant as the hub's — the SDK prepares the hub alone unless told otherwise (see *Preparing the panel ahead of time*).

## Upgrading from 0.3.0: three source breaks

Everything specified since 0.3.0 ships as 0.4.0, so all three arrive in one upgrade. Nothing else in this release asks anything of you.

**1. Dart: `FastoryEvent` gains three subtypes.** It is `sealed`, so an exhaustive `switch` with **no** `default:` stops compiling until you add a case for **all three** — `FastoryBridgeMessage`, `FastoryIdentityResolved` and `FastorySurfaceLoadFailed`. See *Events* below. The two native API surfaces are unaffected by this break — each new callback has a no-op default, so an existing delegate or listener keeps compiling. (0.5.0 is where a native host does have something to add: see the section above.)

**2. Android: an `androidx.webkit` dependency and a WebView floor.** The reply channel needs the one Android API that reports which frame posted a message and from which origin, because a reply carries a fan credential. Below that API (Chrome 85, mid-2020) the reply channel is simply absent and the surface stays anonymous. Nothing to change in your code. See *Known limitations*.

**3. `workspaceId` is gone from the configuration.** Delete the argument if you pass it — there is nothing to replace it with. It was an optional cross-check against the workspace your publishable key resolves to, and a key resolves exactly one workspace, so it asked you to confirm what the key already settles. What stops a key opening a workspace it does not belong to is the exchange being bound to your application identifier, which the API refuses unless the owning workspace declared it on that key (`sdk_application_not_allowed`). That refusal is unconditional, so nothing the field protected is now unprotected.

## Integrate in 5 lines

Configure the SDK with the **publishable key** from your workspace settings. Create it with your iOS
bundle identifier and Android package name declared — the key only works for the applications it
lists, so a key created without them refuses every call.

> **The Mobile SDK add-on must be active on your workspace.** Without it the key screen presents the
> feature instead of listing your keys, and creating, listing or revoking one answers
> `403 sdk_addon_required`. Ask your Fastory contact to enable it. The add-on gates management only:
> a key already shipped in an app keeps resolving even if the add-on is later removed, so losing it
> never cuts an app in the field.

`fanzoneSlug` still works and will keep working for the whole 0.x line, but it is deprecated: prefer
the key.

> **Pair the key with its environment.** The exchange runs in production as well as on staging, so
> build on the key from the start — there is no staging-only window to plan around. Keys are minted
> per environment (`fpk_live_…` for production, `fpk_test_…` elsewhere) and `configure()` refuses a
> key that disagrees with the `environment` you pass, locally, before any network call. So the two
> always move together: changing one and not the other is the refusal described under *Configuration
> reference* below. If a live key of yours does not resolve, ask your Fastory contact whether its
> workspace is provisioned — the `code` on `FastorySurfaceLoadFailed` tells you which refusal you hit.

### Flutter

Configure once in `main()`, open from anywhere (e.g. your footer):

```dart
import 'package:fastory_sdk/fastory_sdk.dart';

void main() {
  WidgetsFlutterBinding.ensureInitialized();
  Fastory.configure(const FastoryConfig(
    publishableKey: 'fpk_test_...',
    environment: FastoryEnvironment.staging,   // pair the key with its environment
    theme: FastoryTheme.dark,   // optional
    locale: 'fr-FR',            // optional
  ));
  runApp(const MyApp());
}

// In your footer tap handler:
onTap: () => Fastory.openGames(),
```

The snippets on this page show a staging setup, because that is where most teams do their first
integration. Production is the same two lines with an `fpk_live_…` key and the production
environment (`FastoryEnvironment.production`, `.production` in Swift, `FastoryEnvironment.PRODUCTION`
in Kotlin), which is also the default when you pass no environment at all.

### Native iOS

Configure at launch, then present from the view controller of your choice:

```swift
import FastorySDK

// In your App / AppDelegate:
Fastory.configure(FastoryConfig(publishableKey: "fpk_test_...", environment: .staging, theme: .dark))

// From your games tab or button:
Fastory.openGames(from: presentingViewController)
```

The Swift API takes the presenter explicitly (`openGames(from:)`) and delivers lifecycle events through `Fastory.eventsDelegate`, a `FastoryEventsDelegate`. Each channel follows its own platform idiom rather than a lowest-common-denominator signature — the behavior behind them is identical.

Observed on iOS 26.5: opening the hub from a SwiftUI `TabView` entry — a selection binding that
refuses the tab and calls `openGames(from:)` instead — works, and the call alone logs nothing. If
the same tap also changes state that the view owning the `TabView` reads in its `body` — an
`@ObservedObject`, `@EnvironmentObject`, `@StateObject` or `@Observable` model you update from the
selection binding — that view re-renders mid-switch and UIKit logs `Unbalanced calls to begin/end
appearance transitions for <SwiftUI.TabHostingController: …>`. The hub still opens and your
selection stays put. To avoid the line, read that state in the tabs' content rather than in the
view that owns the `TabView`, or in any view above it; deferring the call by one runloop tick does
not remove it.

### Native Android

Configure in your `Application`, then open from any `Context`:

```kotlin
import com.fastory.sdk.Fastory
import com.fastory.sdk.FastoryConfig
import com.fastory.sdk.FastoryEnvironment
import com.fastory.sdk.FastoryTheme

// In your Application.onCreate():
Fastory.configure(this, FastoryConfig(publishableKey = "fpk_test_...", environment = FastoryEnvironment.STAGING, theme = FastoryTheme.DARK))

// From your games tab or button:
Fastory.openGames(context)
```

The Kotlin API takes a `Context` — `configure(context, config)` keeps the application one, `openGames(context)` presents from yours — and delivers lifecycle events through a `FastoryEventsListener`, the optional last argument of `configure`. The rest of this guide shows the Dart and Swift forms; `SPEC.md` § 2.3 gives every Kotlin signature, the listener's callbacks included.

## Configuration reference

`FastoryConfig`:

| Field | Type | Required | Description |
|---|---|---|---|
| `publishableKey` | `String` | one of the two | Your workspace publishable key, `fpk_live_…` in production, `fpk_test_…` elsewhere |
| `fanzoneSlug` | `String` | one of the two | **Deprecated.** Your Fanzone slug, e.g. `"your-fanzone"` — still accepted for the whole 0.x line |
| `theme` | `light` \| `dark` | no | Appearance hint forwarded to the hub and games. Not read by the web side yet |
| `environment` | `FastoryEnvironment` | no (default `production`) | `production` (`https://fanzone.me`), `staging` (`https://staging.fanzone.me`), or `development` (uses `developmentBaseUrl`) |
| `hubTabSlug` | `String` | no (default `"games"`) | The hidden hub tab slug |
| `locale` | `String?` | no | Forwarded to the hub and game URLs when provided, and the error view's fallback language (see *Offline*); unset, the web Fanzone resolves its own locale |
| `developmentBaseUrl` | `String?` | only when `environment == development` | Custom `https` base URL, for testing against a Fanzone you serve yourself. Flutter and Android: a `development` configuration without it is refused — by `configure` on Flutter, by `FastoryConfig`'s constructor on Android. On the Swift channel the field does not exist — `FastoryEnvironment.development(baseURL:)` carries the URL, so a development environment without one cannot be written |
| `prewarm` | `Set<FastorySurface>` | no (default: the hub alone) | The surfaces prepared before their first opening, so that opening shows them already rendered (since 0.5.0). Add `membership` if your app opens the membership panel — see *Preparing the panel ahead of time*. An empty set prepares nothing |
| `handlesLoginRequests` | `bool` | no (default `false`) | Declares that your app listens for `fastory:login-requested` and `fastory:logout-requested`, signs the fan in itself, and signs them out itself once they confirm (the sign-in request since 0.5.0). Set it and the sign-in and sign-out entries of the hub, the panel and the games ask your app; leave it `false` and the pages show neither — see *Signing the fan in and out from a page* |

Public methods:

| Method | Description |
|---|---|
| `Fastory.configure(FastoryConfig)` | Sets the configuration. Call once before anything else — except `setHostTokenProvider`, which an app using `FastoryHostToken` registers first, and listening to `Fastory.events`, which an app using `trackActivity` does first (see *Activities*). |
| `Fastory.openGames()` | Presents the full-screen hub view. Idempotent: a call while the hub is up does nothing. |
| `Fastory.openMembership({String? sequenceId})` | Presents the full-screen membership panel (since 0.5.0). Needs a publishable key. One surface at a time: a call while the hub or the panel is up does nothing. `sequenceId` opens the panel on one of the club's sequences; call it with no argument for the default screen — see *Opening the panel on a sequence*. |
| `Fastory.close()` | Programmatically dismisses whichever surface is presented (and any open game sheet). |
| `Fastory.identify(FastoryIdentity)` | Binds your user to a Fastory fan. See *Identity* below. |
| `Fastory.logout()` | Signs the fan out of Fastory and erases what the SDK stores for them. Never touches your own session. |
| `Fastory.setBridgeReply(type, payload)` | Declares what the SDK answers when an embedded surface asks. See *Answering the web content* below. |
| `Fastory.setHostTokenProvider(provider)` | Registers the closure the SDK calls back for a fresh host token when a delegated session needs renewing (since 0.5.0); `null` clears it. See *Identity* below. |
| `Fastory.setHostTokenResultProvider(provider)` | The same, with a provider that answers a token, `unavailable` or `refused` (since 0.6.1); either registration replaces the other, and `null` clears it. See *Identity* below. |
| `Fastory.trackActivity(type, {metadata})` | Declares an activity of the identified fan for Fastory to credit (since 0.6.0). Returns at once, network or not. See *Activities* below. |

**When `configure()` refuses your configuration.** A configuration is refused locally, before any
network call, when it supplies neither identifier or both, a blank `fanzoneSlug` or `hubTabSlug`, a
malformed `publishableKey`, or a key minted for another environment (`fpk_live_…` outside production,
or `fpk_test_…` in it). **The three channels do not react the same way, and the difference matters most
on a debug build.**

*On Flutter*, `Fastory.configure()` throws `ArgumentError` synchronously, before it reaches the
platform channel. Catch it, log it, show what you like. When the offending field is the publishable
key the message names the rule that was broken and the environment expected, and not your key.

*On native iOS*, `Fastory.configure(_:)` is **non-throwing and cannot throw** — its signature has no
`throws`, and neither do the initializers. On a **debug** build it trips an assertion, so **your app
terminates on the spot**, with a fatal error naming the SDK's own file and the rule that was broken.
On a **release** build it returns normally and nothing is stored. If you want to decide for yourself
what a bad configuration does, call `try config.validate()` first: it is public, it throws
`FastoryConfigError`, it applies the same rules, and it calls nothing. `FastoryConfigError` is a
`LocalizedError`, so `error.localizedDescription` names the rule that was broken — the same sentence
you get by interpolating the error. Branch on its six cases rather than on that sentence:
`missingIdentifier` (neither identifier), `conflictingIdentifier` (both), `blankFanzoneSlug`,
`blankHubTabSlug`, `malformedPublishableKey` and `publishableKeyEnvironmentMismatch`.

*On native Android*, the refusal comes one step earlier: `FastoryConfig` checks its own fields when
it is constructed, so building the configuration throws `IllegalArgumentException` and
`Fastory.configure()` is never reached — on a **debug** build and a **release** build alike. If you
build the configuration from values you do not control, construct it inside a `try`. The message names
the rule that was broken, never your key; unlike Flutter's, it does not name the environment expected.

**A refused `configure()` changes nothing — including nothing you had already set.** On every
channel the configuration already in force keeps applying. So the "nothing is stored" above is the
whole story only for your *first* call: refuse that one and you are simply unconfigured, and
`openGames()` says so. Refuse a *later* one — an environment switch, a re-`configure()` from a
failure handler — and the SDK keeps running on the previous configuration, and `openGames()` opens
**that** fanzone rather than reporting a problem. On a debug iOS build you will not get that far,
because the assertion fires first; on release, and on Flutter or Android if you swallow the exception, a refused
switch looks exactly like a switch that did not happen.

**An environment switch is the edit that hits this most easily.** Moving between staging and
production is a two-line change — the key and the environment — and changing one line and not the
other is exactly the refusal above, because a key is minted for one environment and `configure()`
checks the pair before it calls anything. On iOS, every debug build of your app then dies at launch;
on Flutter and Android you get an exception you can catch. Change both lines together, and if a debug build
starts dying at launch right after an environment switch, this is why.

**Threading (since 0.4.0).** Every method above may be called from any thread except `openGames()`,
which needs the main thread — it takes your own `UIViewController` / `Context` to present from, so
you are already in UI code when you call it. That it takes a platform object is not what makes it
main-thread-only; presenting is: on Android `configure(context, …)` takes a `Context` too, presents
nothing and keeps only the application context, so it stays callable from any thread. `configure()`
in particular is safe from a background bootstrap: it stores your configuration before returning and
schedules its own WebView work on the main thread. Every
callback and event still arrives on the main thread. `SPEC.md` § 2.7 is the normative table. From
Flutter this is nothing you have to think about: platform-channel calls already land on the platform
thread.

**Opening twice (since 0.4.0).** `openGames()` is idempotent: called while a hub is already on
screen it does nothing at all — no second hub, and no error to catch. You get one `hubOpened` and one
`hubClosed` per hub your fan actually sees, so a tab-bar entry a fan double-taps needs no debouncing
of its own. On Android this used to stack two hub `Activity` instances, which also made `close()`
return the fan to the hub underneath instead of to your app. `SPEC.md` § 2.1 is the normative rule.

**Reopening while a surface leaves (since 0.5.1).** `close()` returns before the surface has left the
screen. An `openGames()` or `openMembership()` you call in that window — right after `close()`, from
the closing event, or from the completion of `identify` with `fanId` while the sign-in sheet is still
going away — opens the surface once the other one has gone: the closing event first, then the opening
event, and one surface on screen, on iOS and Android alike. Only the first call made during the
departure counts, and a `close()` made after it cancels it. Before 0.5.1, iOS dropped that call
without a word. `SPEC.md` § 2.1 is the normative rule.

**Startup cost (since 0.4.0).** `configure()` no longer builds the hub WebView while your app is
drawing its first screen — it waits for the first frame, and warms nothing at all on a background
launch. Opening the hub is as fast as before, on both paths: configured by slug the page is prepared
right after that first frame, and configured by key it is prepared as soon as the
exchange resolves, so the first tap finds it ready like every later one.

**Preparing the panel ahead of time (since 0.5.0).** By default the SDK prepares the hub alone. A
prepared surface opens already rendered, and it costs a WebView kept in memory from launch on — a
renderer process on Android — plus the requests its page makes, whether your fan opens it or not.
So the membership panel is prepared only if you ask for it, with `prewarm`:

```dart
Fastory.configure(const FastoryConfig(
  publishableKey: 'fpk_test_...',
  environment: FastoryEnvironment.staging,
  prewarm: {FastorySurface.hub, FastorySurface.membership},
));
```

```swift
Fastory.configure(FastoryConfig(
    publishableKey: "fpk_test_...",
    environment: .staging,
    prewarm: [.hub, .membership]
))
```

- **Leave it out and the panel still works.** `openMembership()` needs nothing from `prewarm`: its
  first opening loads while your fan waits, under a loading indicator, and once that page has loaded
  it is kept when the panel closes, so every later opening is instant. A panel closed on its error
  view keeps nothing, and its next opening loads again. The same holds for the hub if you remove it
  from the set.
- **`prewarm: {}` prepares nothing ahead of time.** The key exchange still starts at `configure()`,
  so a first opening never waits for it to begin.
- **`game` changes nothing on its own.** Games are preloaded from the hub's page, so they follow
  `hub`.
- **On the deprecated `fanzoneSlug` path `membership` is ignored**: that path names no workspace, so
  there is no panel to prepare — or to open.
- **Changing the set is changing the configuration.** A `configure()` with a different `prewarm`
  drops what is warm and prepares again, like any other change; the same set again keeps it.

**Opening the panel on a sequence (since 0.5.0).** `openMembership()` opens the panel's default
screen, which is the club's own setting. Pass a sequence identifier and it opens there instead:

```dart
await Fastory.openMembership(sequenceId: '2f8a1c64-5b3e-4d71-9a02-7c1e5d3b8f40');
```

```swift
let sequenceId = "2f8a1c64-5b3e-4d71-9a02-7c1e5d3b8f40"
Fastory.openMembership(from: presentingViewController, sequenceId: sequenceId)
```

Four things to know, and the last one is the one that costs you a measurement if nobody tells you:

- **The argument is `sequenceId`; the URL parameter it becomes is `sequence`.** One name reads as
  what you hold, the other is what the page reads. `SPEC.md` § 3.5 is where both are written down.
- **Pass the identifier exactly as you hold it.** The SDK escapes it for the URL, so encoding it
  yourself is how it reaches the panel with `%` sequences in it.
- **An empty or blank identifier names no sequence**, and one the club does not carry opens the
  default screen. Neither is an error and no event tells them apart from a good one, so validate an
  identifier where it comes from rather than expecting the SDK to refuse it.
- **A named opening is slower than a bare one.** The panel is prepared ahead of the first tap on one
  address only — the default screen, since the SDK cannot guess which sequence you will ask for — so
  naming one loads the page at the moment you ask for it, while the bare call presents a page that
  is already there. On a slow network the difference is visible. It is not a defect to report: it is
  the preparation that makes the bare call instant — and that preparation happens only when
  `prewarm` names the panel (see above).

Under the hood the plugin uses a `MethodChannel` named `fastory_sdk` (`configure`, `openGames`, `openMembership`, `close`, `identify`, `logout`, `setBridgeReply`, `setHostTokenProvider`, `trackActivity` — plus `requestHostToken` the other way, when the SDK asks your provider for a fresh token) and an `EventChannel` named `fastory_sdk/events`.

## Identity

One method, three mutually-exclusive modes, plus a sign-out. **This API is final**, and since 0.5.0
all three modes resolve.

| Mode | What your user does | Available |
|---|---|---|
| `FastoryAnonymous()` | nothing; they are not recognised | **now** |
| `FastoryFanId()` | signs in to Fastory, in the **system browser** (never in a WebView) | **now** |
| `FastoryHostToken(jwt)` | nothing — your backend asserts the identity it already authenticated | **now** |

```dart
await Fastory.identify(const FastoryAnonymous());

// No identity system of your own? The user signs in to their Fastory account in the system browser:
final FastoryResolvedIdentity fan = await Fastory.identify(const FastoryFanId());

// Your backend already authenticated the user — pass the assertion it signed, no screen opens:
final FastoryResolvedIdentity fan =
    await Fastory.identify(FastoryHostToken(jwtFromYourBackend));

await Fastory.logout();
```

**The last call decides.** When an `identify` is still waiting for its answer and you call
`identify` again, `logout()`, or `configure` with another configuration, the earlier answer changes
nothing when it arrives: the SDK keeps the identity your later call decided, and emits no event for
it. An `identify` refused before it starts — no configuration, a blank token, a mode your
configuration does not offer — supersedes nothing. The earlier call's completion still reports that earlier call's own outcome — a fan or an error — so do not read
the identity in force from it: read `Fastory.identity` on iOS and Android once your latest call has
completed, or follow the completion and events of your latest call. A fan you identify again right
after `logout()` is announced with `identityResolved`, as any fan identified after a sign-out.

### Setting up `fanId` (one step per platform)

The login runs through AppAuth, the platform's reference OpenID library, which ships with the SDK —
you install nothing. What the platform needs from your app is the redirect back from the browser:
its scheme is **your application id** (bundle identifier on iOS, package name on Android), always —
the SDK derives it, and the server refuses a code minted for any other app.

**Android** — declare the placeholder in your app module's Gradle build (the build fails at manifest
merge without it once the SDK is present, even if you never call `fanId`). Derive it from each build
variant's own application id, lowercased: the id a variant runs under includes its build type's
`applicationIdSuffix`, which `applicationId` read inside `defaultConfig` does not, and the browser
comes back on a lowercased scheme.

```kotlin
// build.gradle.kts (app module)
import java.util.Locale

androidComponents {
  onVariants { variant ->
    variant.manifestPlaceholders.put(
      "appAuthRedirectScheme",
      variant.applicationId.map { it.lowercase(Locale.ROOT) },
    )
  }
}
```

```groovy
// build.gradle (app module)
androidComponents {
  onVariants(selector().all()) { variant ->
    variant.manifestPlaceholders.put(
      "appAuthRedirectScheme",
      variant.applicationId.map { it.toLowerCase(Locale.ROOT) }
    )
  }
}
```

With this block, drop any `appAuthRedirectScheme` you set in `defaultConfig`. An app with a single
application id, all lowercase and with no suffix on any build type, can keep the one line
`manifestPlaceholders["appAuthRedirectScheme"] = "com.example.yourapp"` in `defaultConfig` instead.

**On Android, `fanId` signs a fan in only when the browser can come back to your app.** Your
application id is the redirect's scheme: the sign-in page lowercases that scheme on its way back, and
cannot use one holding `_` at all, while Android matches the scheme case by case.

- **An underscore (`_`)**: the browser can never hand the fan back to your app. `flutter create`
  gives one to every project whose name has one, for example `com.example.my_app`. With such an id,
  `identify(fanId)` fails at once with `invalid_application_id`; to sign fans in with `fanId`, use an
  application id without one (`com.example.myapp`). Support for such ids is planned.
- **Any other id** comes back on its lowercased form, which the block above declares for every
  variant. When your app does not declare it — a placeholder set once in `defaultConfig` that misses
  a debug build's `.debug` suffix, or an id with an uppercase letter left as it is —
  `identify(fanId)` fails at once with `invalid_application_id`, its message giving the value to
  declare.

Either refusal comes before any browser opens, leaves the fan you had as they were, and says in its
message which case applies; the build and every other mode work as usual.

**iOS** — declare your bundle identifier as a URL scheme in `Info.plist`:

```xml
<key>CFBundleURLTypes</key>
<array>
  <dict>
    <key>CFBundleURLSchemes</key>
    <array><string>your.bundle.identifier</string></array>
  </dict>
</array>
```

What is worth knowing before you wire it up:

- **`identify(anonymous)` is idempotent.** Calling it twice, or on every app launch, gives you the
  same fan — it is a no-op when the SDK is already anonymous. Calling it is safe anywhere.
- **You do not have to call it at all.** An app that never calls `identify` behaves exactly as it did
  before 0.4.0.
- **`hostToken` opens no browser and no screen.** Your backend authenticated the user and signs an
  assertion; you pass that JWT and the SDK exchanges it for a Fastory session, which the games and the
  hub then carry. Fastory verifies the assertion server-side — the SDK never validates it. `fanId` is
  the opposite: a login, so it carries no argument and the credentials are typed in the system browser
  (the only path that reaches the device's password manager).
- **`fanId` costs one screen hand-off and comes back typed.** The browser sheet opens over your app;
  a user already signed in to Fastory on that browser round-trips without typing anything. Dismissing
  the sheet rejects with `login_cancelled` and leaves the SDK anonymous — never half-identified, and
  never the previously resolved fan. Signing out later (`logout()`) does not sign the user out of the
  system browser — that session belongs to the browser, which an app cannot erase — so a later
  `identify(FastoryFanId())` on the same device may resolve without showing a login form.
- **Both identified modes need a publishable key.** The exchange is bound to the workspace your key
  resolves, so `hostToken` and `fanId` alike on the deprecated `fanzoneSlug` path reject with
  `identify_mode_unavailable`.
- **A resolved fan carries an id and follows the user across surfaces.** `fan.fanId` is a stable
  identifier for the account; asking for the same user again is idempotent, and asking for a different
  one replaces the session with no trace of the previous fan.
- **The SDK keeps a `hostToken` fan signed in — give it a way to get a fresh token (since 0.5.0).**
  Register a provider once and the SDK renews the session before it expires, without a visible break:

  ```dart
  Fastory.setHostTokenResultProvider(() async {
    final String? jwt = await yourBackend.freshJwt(); // a throw reads as unavailable
    return jwt == null
        ? const FastoryHostTokenResult.refused()
        : FastoryHostTokenResult.token(jwt);
  });
  ```

  On iOS and Android, answer from your own call's outcome:

  ```swift
  Fastory.setHostTokenResultProvider { completion in
      yourBackend.freshJwt { result in
          switch result {
          case .success(let jwt): completion(.token(jwt))
          case .failure(.signedOut): completion(.refused)
          case .failure: completion(.unavailable)
          }
      }
  }
  ```

  ```kotlin
  Fastory.setHostTokenResultProvider { completion ->
      yourBackend.freshJwt(
          onToken = { jwt -> completion(FastoryHostTokenResult.Token(jwt)) },
          onSignedOut = { completion(FastoryHostTokenResult.Refused) },
          onNetworkError = { completion(FastoryHostTokenResult.Unavailable) },
      )
  }
  ```

  Your provider has three answers (since 0.6.1): a **token**, which the SDK exchanges; **unavailable**
  when you cannot get one right now — no network, your backend down — which keeps the fan identified
  with their activities, emits nothing, and has the SDK ask again later; and **refused** when the fan
  is no longer signed in to your app, which signs them out of Fastory with
  `FastoryIdentityRevoked(reason: expired)`. On Android and Flutter, a provider that throws before
  answering reads as unavailable. The 0.5.0 registration,
  `Fastory.setHostTokenProvider(() async => await yourBackend.freshJwt())`, still works and shares the
  same slot: its token is a token and its `null` a refusal, so **return `null` only to sign the fan
  out**. Since 0.6.1, on Android and Flutter, a throw before answering, and on Flutter an answer that
  does not arrive within 15 seconds, no longer sign the fan out: they read as unavailable.

  It refreshes the session server-side while it is still valid (asking no one), and calls your
  provider when that refresh fails or there is no session to refresh — once the session has expired,
  or for a fan restored without a session (below). The call is non-blocking and the SDK never inspects
  your token. Pass `null` to clear it. With no provider, a session simply lapses when it expires.
  Since 0.6.1, a refresh that gets no answer, a `429` or a `5xx` signs no one out for want of a
  provider: the fan stays identified until the server refuses a refresh, as it does once the session
  has expired, and the SDK refreshes again on the delay described below. A fan
  who signed in with `FastoryFanId()` needs no provider, and the SDK never calls yours for them: you
  did not sign them in. The SDK keeps that fan signed in on its own — see *What the SDK stores, and
  how a fan's session ends* below.
- **A session that cannot be renewed lapses to anonymous, and tells you why.** Listen for
  `FastoryIdentityRevoked` on the event stream: `reason == FastoryRevocationReason.expired` when
  nothing could renew it, `rejected` (with the server's `code`) when a renewal was refused. Re-`identify`
  with a fresh token, or let the fan continue anonymously — you are never left with a blank panel.
  `logout()` and a failed `identify()` never emit it. For a `fanId` fan it can arrive shortly after
  launch, and `identify(FastoryFanId())` is how they sign in again. When a renewal presents the fan's
  credential — your provider's token, or a `fanId` fan's stored refresh token — and the request that
  presents it gets no answer, a `429` or a `5xx`, nothing is refused: the fan stays identified, their
  activities are kept, no event is emitted, and the SDK retries the renewal on its own after 30
  seconds, then twice as long after each attempt that fails the same way, up to 5 minutes, and not
  before a `Retry-After` of up to an hour the server sent. The same holds for a
  `hostToken` fan when the exchange of your publishable key that the renewal needs first, as at
  launch, gets no answer or a `5xx`: the SDK exchanges the key again at its next try. When it gets a
  `429`, with or without `sdk_rate_limited`, the fan and their activities are kept too, but the SDK does not retry it
  on its own before the next launch. A key the server refuses still ends the session with `rejected` and the server's
  `code`.
- **A verified fan survives an app restart, and their session can come back in the background.** The
  SDK stores the identity and restores it at `configure`, with no `identityResolved` — it restores,
  it does not resolve. The session behind it is not stored, so the hub, the panel and the games show
  the fan signed in once the SDK has a new one. A `fanId` fan's is renewed at launch, and the hub's
  opening and a page asking for the fan wait for it, 3 seconds at most. A `hostToken` fan's comes
  from your provider, which the SDK asks while the fan has no session: when `configure` runs if the
  provider is registered by then, right after you register it if that comes after `configure` — on
  the next turn of the main thread — and at each opening of the hub or the panel — one call at a
  time, and never for a fan who has a session.
  Nothing waits for it, so **register the provider before you call `configure`**: the session then
  comes back soonest. A hub or a panel that loads before the session is back shows the fan anonymous:
  a game picks the session up as soon as it is back, and the hub and the panel at their next opening,
  but a panel already on screen is not reloaded for it. Until you register a provider, a `hostToken`
  fan's session does not come back: the fan stays identified and is restored again at the next launch,
  the surfaces show them anonymous, and your app receives nothing — no `FastoryIdentityRevoked`, no
  `FastoryIdentityResolved` — since a provider may still come. Register one and the SDK asks it right
  after, on the next turn of the main thread: a token for the same fan brings the session back with
  no event, `unavailable` leaves the fan as they are until the SDK asks again, and a refusal drops the
  fan to anonymous with `FastoryIdentityRevoked(reason: expired)`.
  Calling `identify` again works too, and an answer for the restored fan that comes back once
  `identify` has resolved or failed is ignored.
  Beside the identity the SDK stores **no token for a `hostToken` fan, and a refresh token for a
  `fanId` fan** — see *What the SDK stores, and how a fan's session ends* below.
- **Failures are typed and leave a clean state.** `identify` rejects with a `PlatformException` whose
  `code` you branch on. Four are refused before anything is attempted, and leave the fan you had
  exactly as they were, signed in or anonymous: `identify_mode_unavailable` for an identified mode on
  the slug path, `not_configured` if `configure` has not run, `invalid_host_token` for a blank
  JWT, and, on Android, `invalid_application_id` for `fanId` from an app the sign-in cannot return
  to: an underscore in its application id, or a scheme the app does not declare (see *Setting up
  `fanId`*). Three leave the SDK anonymous: `login_cancelled` for a dismissed browser,
  `identify_rejected` (with the API's own code in `details['code']`) when the assertion or the login
  code is refused — a malformed or expired JWT included — and `identify_network_error`. None leaves it
  half-identified.
- **`logout()` is Fastory-only, in both directions.** It clears the Fastory session on the Fastory
  domains, and what the SDK stores for the fan, and nothing else; and signing your user out of your
  own app does not sign them out of Fastory, so call `logout()` when that happens.
- An identity change drops the warm hub and the preloaded games, since they were rendered for the
  previous fan. After a `logout()`, the next `openGames()` is a cold open, with one exception: a
  signed-in fan's hub still on screen once their data has been cleared reloads signed out, and once
  that page has loaded, it is kept when your fan closes it, like any hub, so the next `openGames()`
  shows it at once. Either way, nothing of the previous fan comes back.
- **The hub and the membership panel show the signed-in fan (the hub since 0.5.0).** A panel opened while a
  fan is identified shows that fan signed in, as the hub does.
- **A hub or a panel on screen follows the signed-in fan (the hub since 0.5.0).** When an `identify` signs in
  a fan, or a different one, and when `logout()`, a lapsed session or a failed `identify` drops one,
  an open hub or panel reloads — signed in as the new fan, or anonymous. A panel reloads on the
  screen it was opened on, your `sequenceId` included. The same fan signing in another way — with a
  host token, then with `fanId`, or the reverse — reloads it too, signed in as that fan. Identifying
  the same fan again the same way, a background renewal, and `identify(FastoryAnonymous())` while no
  fan is signed in reload nothing, unless the fan's data was being cleared meanwhile, by `logout()`
  or a lapsed session: the page then reloads once, signed in as that fan. The reload
  does not keep the fan's scroll position, and it emits no opening or closing event — no `hubOpened`
  or `hubClosed`, no `membershipOpened` or `membershipClosed`. Games learn of the change without
  reloading.
- **A fan who taps a sign-in entry inside the hub, the panel or a game is asking your app to sign
  them in** — never a form in the page. A sign-out entry asks your app to sign them out, and the page
  ends no session on its own. See *Signing the fan in and out from a page* below.

### What the SDK stores, and how a fan's session ends

A fan you identified stays identified from one launch of your app to the next. What the SDK keeps on
the device for that depends on the mode. If you declare the data your app stores — an App Store
privacy label, a Google Play data safety form — this is the SDK's own part of it, beside what the
pages store on their own sites (see *Sessions and stored data*):

| Mode | What the SDK stores | What brings the session back at the next launch |
|---|---|---|
| `FastoryAnonymous()` | nothing | nothing to bring back: each page keeps its own visitor |
| `FastoryHostToken(jwt)` | the identity — its mode and the fan's `fanId`, an account identifier, not a credential — and **no token** | your provider (`setHostTokenProvider`, or `setHostTokenResultProvider` since 0.6.1), asked in the background while the fan has no session — at `configure`, at its registration if that comes later, and at each opening — so register it before `configure`. An answer of `unavailable` keeps the fan and their activities until the next attempt. With none, nothing until you register one or call `identify` again |
| `FastoryFanId()` | the identity, and the **refresh token** the fan's login returned | the SDK itself, at launch, with no browser and no call to your code |

*Store submission checklist* below gathers the rest of what a store review asks about the SDK.

The identity is kept in your app's ordinary preferences (`UserDefaults` on iOS, `SharedPreferences`
on Android), scoped to the environment and the publishable key it was resolved under. The refresh
token is a credential, so it is kept apart, and it never reaches a page — not in a URL, a script, a
bridge answer or a log:

- **iOS** — in the Keychain, as a generic password under a service of the SDK's own, readable once
  the device has been unlocked after a restart, on this device only, and never synchronised to
  iCloud Keychain. **The SDK sets no access group, so the item lands in your app's default access
  group**: if your app shares that group with other apps of your team, they can read the item too.
  The item is scoped to your app's bundle identifier, so the SDK in another app of that group never
  erases or revokes it. The SDK only ever reads or erases its own items, never a whole class of them.
- **Android** — in a file of your app's no-backup files directory, encrypted with an AES-GCM key
  held in the Android Keystore. It is excluded from backups, and the key never leaves the Keystore.

**A `fanId` fan stays signed in across launches.** At launch the SDK presents the stored refresh token
for a new session, so the hub, the membership panel and the games open signed in as that fan from
the first screen. A page that asks for the fan while that renewal is in flight waits for it, and so
does the hub's opening, 3 seconds at most. Each renewal replaces the stored token. A fan who opens
your app at least once every 90 days stays signed in for a year from their login, then signs in
again in the system browser. A launch with no network, or an answer from our servers that reached no
verdict, keeps the fan signed in, and the SDK tries again later. A launch after a restart, before
the device's first unlock, decides nothing either: the SDK waits for the unlock, and the fan is still
signed in then.

**Updating from 0.5.0 signs a `fanId` fan out once.** 0.5.0 kept that fan's identity across launches
but no refresh token, so the first launch of your app on this version finds the identity with nothing
to renew it: the fan is anonymous, with no event, and signs in again in the system browser. From then
on they stay signed in across launches. A `hostToken` fan is unaffected.

**How a `fanId` fan's session ends:**

| What happens | On the device | On our servers | Event |
|---|---|---|---|
| You call `logout()` | Everything the SDK holds for the fan is erased at once, the refresh token included | The session is revoked, best effort: `logout()` never waits for it and never fails. Offline, the token it could not revoke is already gone from the device, and expires on its own | None — you asked |
| You identify a different fan, the same fan again with `FastoryFanId()` or `FastoryHostToken(jwt)`, or `FastoryAnonymous()` | The previous token is replaced or erased | The previous session is revoked, best effort | `identityResolved` for a different fan, for `FastoryAnonymous()`, and for the same fan through `FastoryHostToken(jwt)`, which changes the identity's mode; none for the same fan through `FastoryFanId()` again, who is already the fan identified |
| The fan's sign-in ages out — 90 days without opening your app, or a year since the login | Erased; the fan is anonymous | — | `FastoryIdentityRevoked`, `expired`. A month or more past that lifetime our servers may no longer know the token, and the reason is then `rejected`, with `refresh_token_invalid` |
| A renewal is refused — your publishable key revoked or deleted, your application identifier removed from it, or the same token presented twice, which our servers treat as a copy and end for every holder | Erased; the fan is anonymous | The session has already ended | `FastoryIdentityRevoked`, `rejected`, with the API's `code` when it named one — for instance `refresh_token_reused`, `refresh_token_invalid` or `sdk_key_revoked` |
| The app is reinstalled, or restored onto another device — on Android, restored from any backup | Nothing usable is found: a token left without its identity beside it is erased | Revoked, best effort | None: the fan is anonymous and signs in again |
| On Android, the platform invalidates the Keystore key | The token no longer decrypts | — | None, as above |
| Your app configures another environment or publishable key — a regenerated key shipped in a new version of your app included | The token stored under the previous configuration is erased | Revoked, best effort | None, as above |

`FastoryIdentityRevoked` usually arrives shortly after a launch, since the launch renewal is where the
SDK learns that a session ended; whatever its reason, `identify(FastoryFanId())` signs the fan in
again. The SDK never signs the fan out for a failure that reached no verdict.

A fan can be signed in on several devices. Signing in on one does not sign the others out, and
neither does `logout()` on one.

## Activities (since 0.6.0)

Your app can declare what its fan did — an article read, a video watched, a presence at the
stadium — and the SDK carries it to Fastory, which credits the fan for it. The network is optional:
an activity declared offline waits on the device and is sent once the network is back, with no
connectivity watching and no new permission. The rules are in the spec, § 14.

### Native iOS

```swift
do {
    try Fastory.trackActivity("article_read", metadata: ["articleId": "a-123"])
} catch let error as FastoryActivityError {
    log("activity refused: \(error.code)")
}
```

`trackActivity(_:metadata:)` returns at once, from any thread. It throws a `FastoryActivityError`,
and nothing is queued, in this order:

| Case | `code` | When |
|---|---|---|
| `.notConfigured` | `not_configured` | `configure` was never called |
| `.fanNotIdentified` | `fan_not_identified` | No identified fan: never identified, signed out, revoked, or anonymous. A fan restored at launch counts as identified |
| `.invalidType` | `invalid_activity_type` | The type is blank, longer than 255 UTF-16 code units, or holds U+0000 |
| `.invalidMetadata` | `invalid_activity_metadata` | The metadata holds a value JSON cannot carry (a non-finite number, a `Date`, any other object), U+0000 or an unpaired surrogate in a key or a string, a dictionary keyed by anything but strings, a key `__proto__` or a key `constructor` holding a key `prototype`, or is longer than 4,096 bytes written as compact JSON |

The type is free text, sent as given. The metadata is a JSON object: `String` keys; strings,
numbers, booleans, `NSNull`, arrays and dictionaries of the same.

**The queue.** The SDK keeps at most 100 activities, each at most 7 days, for the fan who declared
them, in a file of its own that survives the app, stays out of device backups and is readable once
the device has been unlocked after a restart. It sends them oldest first, with that fan's session:
after each call, when the app becomes active, when the fan's session returns, and on a timer while
an attempt could not send — 30 seconds, doubled after each failure up to 15 minutes, ±20 %, and
only while the app is in the foreground. A busy server (429 or 5xx) sets the pace: nothing is sent
before the timer's delay has run. Each activity carries an identifier the SDK generates and sends
unchanged on every attempt, so an activity sent twice is credited once.

**What erases it.** `logout()`, an `identify` that resolves another fan (or the same fan through
another mode, or `anonymous`), `identityRevoked`, and a `configure` with another publishable key or
environment erase every queued activity, with no event. An `identify` that fails once past its
checks keeps them for the same fan: they wait until that fan is identified again. Identifying a fan
restored at launch again is not needed; doing it offline at the stadium makes the SDK anonymous
until it succeeds, and the calls made meanwhile are refused.

**Not credited.** `fastoryActivityNotCredited(_:)` on your `FastoryEventsDelegate` — defaulted to
a no-op — tells you, once per activity, of each one that left the queue without a star:

| `reason` | Meaning |
|---|---|
| `.typeCapReached` | The fan reached today's cap for this type |
| `.sdkCapReached` | The fan reached today's cap on activities sent by the SDK |
| `.noCurrentSeason` | The workspace has no season in progress |
| `.rejected` | The server refused it for good; `code` carries the server's code when it named one |
| `.queueFull` | It was the oldest of a full queue when another was accepted |
| `.expired` | It waited more than 7 days |

`activityType` and `metadata` are the activity's, after a round trip through JSON. A network error
is never reported: the activity stays and is tried again. A credited activity is not reported
either.

### Native Android

```kotlin
try {
    Fastory.trackActivity("article_read", mapOf("articleId" to "a-123"))
} catch (e: FastoryActivityException) {
    // e.code: fan_not_identified, invalid_activity_type or invalid_activity_metadata
}
```

- **It returns at once, from any thread.** It waits for no network: the activity is kept on the
  device and sent as soon as it can be — right away when your fan's session and the network allow,
  when your app comes back to the foreground, and on a timer that backs off from 30 seconds to 15
  minutes while it cannot. Nothing is sent while your app is in the background, and the SDK neither
  watches connectivity nor declares a new permission.
- **For the identified fan.** A `hostToken` or `fanId` fan, one restored at launch included, before
  their session is back. With no identified fan the call throws `FastoryActivityException` with
  `fan_not_identified`; before `configure` it throws the same `IllegalStateException` as
  `openGames`.
- **What a call carries.** `type` is free text of your choosing — not blank, at most 255 UTF-16 code
  units, without U+0000 or an unpaired surrogate — and is sent as given. `metadata` is a map with
  string keys whose values are strings, finite numbers, booleans, `null`, and lists and maps of the
  same, at most 4,096 bytes once written as JSON. No string, key or value, may hold U+0000 or an
  unpaired surrogate, and no level may hold a `__proto__` key, or a `constructor` key whose value has
  a `prototype` key. Anything else throws `invalid_activity_type` or `invalid_activity_metadata`, and
  nothing is kept.
- **The queue.** At most 100 activities, each kept at most 7 days: accepting a 101st drops the
  oldest, and an activity older than 7 days is dropped before it is sent. The queue survives your app
  being killed and stays out of device backups. It belongs to the fan who declared it: `logout()`,
  identifying another fan or the same fan through the other mode,
  `identify(FastoryIdentity.Anonymous)`, an `onIdentityRevoked`, and a `configure` with another key
  or environment erase it, and nothing of it is sent afterwards. An `identify` that fails, offline for
  instance, keeps it for that fan, to be sent once they are identified again; in between, new calls
  throw `fan_not_identified`. A fan restored at launch is already identified: you need not identify
  them again at every launch, and doing so offline makes that `identify` fail. A `hostToken` fan
  restored without a session gets it back only through your provider: one that answers unavailable
  offline keeps the fan and the queue, and is asked again at the next attempt; before 0.6.1, a
  provider that could not answer offline signed the fan out, which erased the queue.
- **Credited once.** Each activity carries an identifier the SDK generates and sends unchanged on
  every attempt, so an activity sent again after a lost answer is credited only once.
- **`onActivityNotCredited`.** What an activity earns is decided by Fastory — 1 star, and at most 10
  activities of one type and 10 activities sent by the SDK per fan and UTC day. Your
  `FastoryEventsListener` hears of each activity that earned no star, exactly once and on the main
  thread: `FastoryActivityNotCredited` carries its `activityType`, its `metadata`, a `reason` —
  `TYPE_CAP_REACHED`, `SDK_CAP_REACHED`, `NO_CURRENT_SEASON`, `REJECTED` with the server's `code`
  when it named one, `QUEUE_FULL` or `EXPIRED` — and `code`. A credited activity, one still waiting,
  and the ones an erasure removes report nothing; a network error never does.

### Flutter

```dart
try {
  await Fastory.trackActivity('article_read', metadata: {'articleId': 'a-123'});
} on PlatformException catch (error) {
  // not_configured, fan_not_identified, invalid_activity_type, invalid_activity_metadata
}

Fastory.events.listen((FastoryEvent event) {
  if (event case FastoryActivityNotCredited(:final activityType, :final reason, :final code)) {
    print('$activityType earned no star: ${reason.wireValue} ${code ?? ''}');
  }
});
```

A refusal is a `PlatformException` carrying its code, the first that holds of `not_configured`,
`fan_not_identified`, `invalid_activity_type` and `invalid_activity_metadata` — except that a string
holding an unpaired surrogate, or metadata the platform channel cannot carry such as a `DateTime`, is
refused in Dart before the call reaches the platform, ahead of the other codes. **A leading U+FEFF
(zero-width no-break space) does not cross the platform channel intact:** on iOS a type, a metadata
key or a metadata string starting with it is refused the same way, before the platform, rather than
sent without it, while Android accepts it; on both, an `activityType` or a metadata string of
`FastoryActivityNotCredited` that started with it reaches your app without it.

- **It completes at once**, network or not, and the queue is the native one of each platform: the
  same 100 activities for 7 days, sent oldest first with the fan's session while the app is in the
  foreground — after each call, when the app comes back, when the session returns, and on a timer
  from 30 seconds to 15 minutes — with no connectivity watching and no new permission. It survives
  the app being killed, and an activity sent twice is credited once.
- **For the identified fan** (`FastoryHostToken` or `FastoryFanId`, one restored at launch
  included). `logout()`, an `identify` resolving another fan or `FastoryAnonymous`, a
  `FastoryIdentityRevoked` and a `configure` with another key or environment erase the queue without
  reporting it; an `identify` that fails keeps it for that fan.
- **What a call carries.** `type` is free text, sent as given: not blank, at most 255 UTF-16 code
  units, without U+0000 or an unpaired surrogate. `metadata` is a JSON object of at most 4,096 bytes
  written as compact JSON: string keys; strings, finite numbers, booleans, `null`, lists and maps
  as values; no `__proto__` key, nor a `constructor` key holding `prototype`. A typed list such as
  `Uint8List` is refused: pass a plain `List`.
- **Listen to `Fastory.events` before calling `configure`.** An activity that waited too long is
  reported as early as the SDK reads its queue back, which `configure` starts, and an event emitted
  while nothing listens is not sent again.
- **`FastoryActivityNotCredited`** reports each activity that earned no star, once: Fastory credits
  1 star per activity, and at most 10 activities of one type and 10 sent by the SDK per fan and UTC day.
  Its `reason` is a `FastoryActivityNotCreditedReason` — `typeCapReached`, `sdkCapReached`,
  `noCurrentSeason`, `rejected` (with the server's `code` when it named one), `queueFull` or
  `expired` — and `reason.wireValue` its name on the channel, such as `type_cap_reached`. A credited
  activity, one still waiting, an erased one and a network error report nothing. `metadata` comes
  back after a round trip through JSON: key order and number types may differ from what you passed.

`FastoryEvent` is `sealed`, so an exhaustive `switch` with no `default:` stops compiling until it
handles the new event.

## Events

The SDK exposes a broadcast stream of lifecycle events:

| Event | Payload | Emitted when |
|---|---|---|
| `hubOpened` | `{fanzoneSlug}` | The hub view is presented |
| `hubClosed` | — | The hub view is dismissed |
| `membershipOpened` | — | The membership panel is presented (since 0.5.0) |
| `membershipClosed` | — | The membership panel is dismissed (since 0.5.0) |
| `gameOpened` | `{slug}` | A game sheet is presented |
| `gameClosed` | — | The game sheet is dismissed |
| `externalLink` | `{url}` | A non-fanzone link was handed off to the system browser |
| `bridgeMessage` | `{type, payload}` | A Fastory web surface posted a message through the bridge (see below) |
| `identityResolved` | `{mode, fanId}` | `identify` resolved an identity — once per resolution, before any hub or game opening carrying it. `fanId` is null when anonymous |
| `surfaceLoadFailed` | `{surface, reason, code, statusCode}` | A hub, a game or (since 0.5.0) the membership panel did not load (see below) |
| `activityNotCredited` | `{activityType, metadata, reason, code}` | An activity declared with `trackActivity` left the queue without a star, once per activity — on iOS `fastoryActivityNotCredited(_:)`, on Android `onActivityNotCredited`, on Flutter `FastoryActivityNotCredited` (since 0.6.0, see *Activities*) |
| `identityRevoked` | `{reason, code}` | The SDK dropped an identified fan — `hostToken` or `fanId` — on its own: the session expired unrenewably (`expired`) or a renewal was refused (`rejected`, with the server's `code`). For a `fanId` fan it can arrive shortly after launch. The revoked fan's session is gone; `logout()` never emits it, but a revocation already under way when you call `logout()`, `identify` or `configure` is still reported, once, before anything that call announces |

Events are Dart sealed classes — switch over the event instance:

```dart
Fastory.events.listen((FastoryEvent event) {
  switch (event) {
    case FastoryHubOpened(:final fanzoneSlug):
      analytics.track('Fastory Hub Opened', properties: {'fanzone': fanzoneSlug});
    case FastoryGameOpened(:final slug):
      analytics.track('Fastory Game Opened', properties: {'slug': slug});
    case FastoryExternalLink(:final url):
      analytics.track('Fastory External Link', properties: {'url': url});
    case FastoryIdentityResolved(:final mode, :final fanId):
      analytics.identify(fanId, properties: {'fastoryMode': mode.name});
    default:
      break;
  }
});
```

The SDK sends no analytics of its own — you own all tracking through this stream.

Each presentation is bracketed exactly once: `hubOpened` … `hubClosed` for the hub,
`membershipOpened` … `membershipClosed` for the membership panel, with `gameOpened` / `gameClosed`
nested inside whichever of the two the game was opened from — so a `close()` with a game open emits
`gameClosed` first, on both platforms. A hub or a panel that Android rebuilds in place (a language
or display-size change, *Don't keep activities*) is the same presentation: it emits neither its
closing nor its opening event again. Rebuilt while its error view is up, it loads its page again
and emits its opening event only if it had not emitted it yet — see *When a surface does not load*.

`FastoryEvent` is `sealed`, so an exhaustive `switch` with **no** `default:` stops compiling when a
release adds an event — 0.4.0 adds three, `FastoryBridgeMessage`, `FastoryIdentityResolved` and
`FastorySurfaceLoadFailed`. Keeping the `default: break;` above, as this example does, makes your
call site forward-compatible; dropping it means you get a compile error instead of silently ignoring
a new event. Both are reasonable; pick deliberately.

## When a surface does not load (since 0.4.0)

A fanzone that does not exist, a key you revoked, a game that was taken down, a fan in a tunnel: the
SDK shows its own error screen with a Retry button, and tells your app what happened.

```dart
Fastory.events.listen((FastoryEvent event) {
  if (event case FastorySurfaceLoadFailed(:final surface, :final reason, :final code)) {
    switch (reason) {
      case FastoryLoadFailureReason.network:
        // Nothing answered. Usually the fan's connection, not you.
        break;
      case FastoryLoadFailureReason.rejected:
        // Something answered and refused. `code` is the API's when your key was refused —
        // `sdk_key_unknown`, `sdk_key_revoked`, and the rest of the table below — and
        // `statusCode` is the page's HTTP status when the page itself failed.
        alerting.warn('Fastory refused ${surface.name}: ${code ?? 'HTTP error'}');
      case FastoryLoadFailureReason.unknown:
        break;
    }
  }
});
```

What to know:

- **`surface` is `FastorySurface.hub`, `FastorySurface.game` or, since 0.5.0, `FastorySurface.membership`** — which of the three did not load.
- **Branch on `reason`, read `code` and `statusCode` for the cause.** `rejected` means something
  answered and refused; `network` means nothing answered; `unknown` is everything else. Three cases
  on purpose, so "is Fastory reachable?" is one branch rather than a match over the codes below.
- **`code` appears only when your publishable key was refused**, and it is the one field worth
  alerting on: it means a configuration problem on your side or ours, not a flaky connection. Only
  six things can appear there: four names from our API, one the SDK mints, and the `http_<status>`
  family. Cover those and you have covered the field. The four from our API:

  | `code` | HTTP | What it means for you |
  |---|---|---|
  | `sdk_key_unknown` | 401 | We know no such key. Not only a typo in a build you never shipped: a key **deleted** in the back-office, and a workspace that no longer exists, both land here — so an app already in the field can meet it after a change it never saw. Ask us to re-issue a key; nothing in your app will fix it. |
  | `sdk_key_revoked` | 403 | The key existed and was withdrawn. A different back-office fact from the row above — keep them apart in your alerting, or a deleted key gets chased as a revoked one. |
  | `sdk_application_not_allowed` | 403 | The key is fine; this bundle identifier / package name is not declared on it. A debug build with an `applicationIdSuffix` is the usual cause. |
  | `sdk_rate_limited` | 429 | Too many exchanges from this key or this address. **Back off — do not retry in a loop.** A single burst clears on its own, but the third sanction adds your address to a block list **with no expiry**, and every later exchange from it answers this same code until the block is lifted, which you ask your Fastory contact for. Looping is what earns the permanent form. Surface it rather than absorb it. |

  **The other two the SDK mints itself**, so that a refusal is never reported as a blank:
  `http_<status>` when the refusal named no code of its own — whatever its body looked like: JSON
  without a `code`, an HTML error page from a proxy in front of our API, or nothing at all —
  and `sdk_application_id_required` when the SDK could not read your app's identifier at all and so
  had no well-formed request to send — iOS only in practice, since an Android package name always
  exists. Those six are the whole of it; treat anything else in `code` as a bug to report. When
  nothing answered at all, `code` is null and `reason` is what tells you — **an unknown key, a
  revoked key and a fan with no signal are three different situations**, and only the third is the
  fan's connection.
- **No opening event is emitted for a surface that failed**, and no closing event either. If you count
  `hubOpened` as a session, a failed hub is not one — and `hubOpened` … `hubClosed` still pair up.
- **A surface closed on its error view keeps nothing.** When your fan leaves a hub or a panel that
  did not load without pressing Retry, its next opening starts over instead of reusing what failed,
  and the opening event arrives only once a page has loaded — still offline, the error view and a
  new `FastorySurfaceLoadFailed` come back instead. After a failed publishable-key exchange, though,
  that next opening can show the error view even back online, answered from the exchange that
  failed: Retry opens it, and on Android so does the opening after.
- **The SDK never retries by itself**, save when Android rebuilds a screen in place (a language or
  display-size change, *Don't keep activities*): a game sheet reloads its game with the screen,
  error view or not, and a hub or a panel rebuilt while its error view is up loads its page again,
  as its first opening did — online it opens, offline you receive one more
  `FastorySurfaceLoadFailed`. A rebuild does not run the publishable-key exchange again, so when
  that exchange is what failed the error view can stay up until the fan presses Retry. Otherwise the
  fan has a Retry button; your app decides everything else.
- **Retry recovers a refused publishable key too**, since 0.4.3. It used to be the one place the
  button fell short: Retry reloaded the page that failed, a key we refused had never produced one,
  and the fan was stuck until they killed the app. The button now re-runs the key exchange, so a fan
  who lost signal at launch taps Retry and the hub opens — no `configure()` call from you, and no
  restart. A page that failed on its own (a 404, a connection dropped mid-load) still reloads, and so
  does everything on the deprecated `fanzoneSlug` path.
- **What that does not change: every code in the table above is still worth alerting on.**
  `sdk_key_unknown`, `sdk_key_revoked` and `sdk_application_not_allowed` refuse the second exchange
  exactly as they refused the first, so the fan can tap Retry all afternoon without getting in — the
  hub opens once one of us fixes the configuration, not because they persisted. Retry recovers a bad
  minute on the network, never a key we have refused.
- **`sdk_rate_limited` is the exception: Retry does not even ask us again.** The error view stays and
  no request leaves the device. That code's sanction counts requests from your users' **address**, not
  from your key — everyone behind one carrier NAT or one venue's wifi shares it, and a third sanction
  blocks that address with no expiry. A button that re-asked would make the SDK the looping client the
  table above tells you not to be. `SPEC.md` § 9 carries the normative version of all of this.
- **If you call `configure()` again anyway** — behind your own error UI, say — that still re-runs a
  failed exchange, on both platforms, with the configuration already in force. One caveat if you do:
  on Android the previous failure stays readable until the new answer lands, so an open that starts
  inside that window is answered from it and the recovery lands on the open after. Re-configure, then
  let the fan open again when they choose to.
- **You will not get noise.** A failed image or XHR inside a page is not reported, and neither are the
  navigation cancellations the SDK performs itself every time it routes a game or an external link.
  One failed load is one event.

## Bridge messages (since 0.4.0)

A Fastory web surface can send your app a typed message. You receive it as an event; you never have
to call anything to enable it.

```dart
Fastory.events.listen((FastoryEvent event) {
  if (event case FastoryBridgeMessage(:final type, :final payload)) {
    debugPrint('Fastory said $type with $payload');
  }
});
```

What to know before you build on it:

- **Three types exist today.**
  - `fastory:ready` — the embedded Fastory surface has rendered. It is a liveness signal, not a
    lifecycle event: `hubOpened` / `gameOpened` remain the source of truth for what is on screen, and
    you must not *require* `fastory:ready` to arrive, because the web side may be deployed at a
    version that never sends it. It is sent when the page's own render commits, not once the surface
    has painted — fonts, images and data-driven blocks may still be resolving — so dismissing a native
    splash screen on it can uncover a surface that is not finished drawing.
  - `fastory:login-requested` (since 0.5.0) — a fan tapped a sign-in entry on the hub, the membership
    panel or a game, and asks your app to sign them in. Sent only if you declared
    `handlesLoginRequests`; see *Signing the fan in and out from a page* below.
  - `fastory:logout-requested` — a fan tapped a sign-out entry on the same pages, and
    asks your app to sign them out. Sent under the same declaration. Ask the fan to confirm before
    you call `logout()` — never sign them out on the message alone; see the same section.
- **These messages travel web → app only.** They are notifications, and nothing you do makes one
  arrive. The other direction is *answering* — see the next section.
- **Unknown message types are dropped.** That is what lets us ship a new message type later without
  breaking an app already in the stores — your build keeps working, it just does not see it.
- **The bridge changes nothing about the games flow.** Games still open through native URL
  interception; external links still leave for the system browser. A message never substitutes for
  either.

The normative envelope, the type registry and the JavaScript entry points are in `SPEC.md` § 13.

### Signing the fan in and out from a page (signing in since 0.5.0)

Your fanzone's pages have sign-in entries of their own: a *Log in* button, a contest reserved to
signed-in fans, the end of a game offering to save the score. A signed-in fan also finds sign-out
entries: a *Log out* button, a sign-out link in a message. Inside your app none of them ever opens a
login form, and none signs the fan out of the page on its own — the fan's session is your app's job,
through `identify` and `logout()`. What they do instead depends on one configuration field:

- **You set `handlesLoginRequests: true`.** The entries stay. A tap on a sign-in entry sends your app
  `fastory:login-requested`; you sign the fan in your own way, then call `identify`. The hub or the
  panel on screen then reloads with the fan signed in. A tap on a sign-out entry sends your app
  `fastory:logout-requested`, and the fan stays signed in until you answer: you ask them to confirm,
  and call `logout()` only if they do. The hub or the panel then reloads signed out.
- **You leave it `false`, the default.** The pages show no sign-in entry and no sign-out entry at
  all: an entry whose only job is to sign in or out is hidden, and content that needs a signed-in fan
  reads *Sign in from the app to continue*, with no button. Your fan never meets a button that does
  nothing. A fan you signed in with `identify` is signed out by your own `logout()` call.

**Never sign the fan out on the message alone.** Ask first, in your own interface, and call
`logout()` only on the fan's yes. On Android a frame embedded inside a game can post
`fastory:logout-requested` without the fan touching anything; an app that called `logout()` on
receipt would let that frame sign your fan out behind their back. Asked first, the worst it can do is
show a confirmation the fan dismisses.

**On Flutter, close the surface before you show your sign-in or your confirmation.** The hub, the
panel and the game sheet are native screens presented above your Flutter view — full screen on iOS,
a separate Activity on Android — so a Flutter route or dialog draws beneath them, and your fan sees
it only once they are gone. Answer in four steps: `close()`, your sign-in or your confirmation,
`identify` or `logout()`, then reopen the surface your fan was on — `openGames()` for the hub or a
game, which reopens on the hub, or `openMembership()` with the same `sequenceId`. `close()` returns
before the surface has left the screen — on iOS it animates out — so show your screen once its
closing event arrives, `FastoryHubClosed` or `FastoryMembershipClosed`. Bound that wait: with nothing
on screen no closing event comes, so skip it, and a short timeout keeps your fan from waiting on an
event that never arrives. A refused or cancelled `identify` rejects with a `PlatformException`: catch
it, or it leaves your listener as an unhandled error. Reopen in a `finally`, so your fan gets the
surface back in every case — signed in, signed out, refused, cancelled, or after a sign-in of yours
that throws. And answer one request at a time — a fan who taps twice sends two. A native iOS host
presents its sign-in and its confirmation above the SDK's screens and keeps them open.

```dart
Fastory.configure(const FastoryConfig(
  publishableKey: 'fpk_live_...',
  handlesLoginRequests: true,
));

FastorySurface? onScreen;
bool answering = false;

Fastory.events.listen((FastoryEvent event) async {
  switch (event) {
    case FastoryHubOpened():
      onScreen = FastorySurface.hub;
    case FastoryMembershipOpened():
      onScreen = FastorySurface.membership;
    case FastoryHubClosed() || FastoryMembershipClosed():
      onScreen = null;
    case FastoryBridgeMessage(type: 'fastory:login-requested'):
      await answerOffTheSurface(() async {
        // Your own sign-in, then the assertion your backend signs for that user:
        final String? jwt = await yourApp.signIn();
        if (jwt != null) await Fastory.identify(FastoryHostToken(jwt));
        // No identity system of your own? Let the fan sign in to Fastory in the system browser:
        // await Fastory.identify(const FastoryFanId());
      });
    case FastoryBridgeMessage(type: 'fastory:logout-requested'):
      await answerOffTheSurface(() async {
        // Ask first: the message alone is not the fan's tap.
        final bool confirmed = await yourApp.confirmSignOut();
        if (confirmed) await Fastory.logout();
      });
    default:
      break;
  }
});

Future<void> answerOffTheSurface(Future<void> Function() answer) async {
  // One request at a time: a second tap asks nothing new.
  if (answering) return;
  answering = true;
  final FastorySurface? origin = onScreen;
  try {
    final Future<void> leftScreen = origin == null
        ? Future<void>.value()
        : Fastory.events
            .firstWhere((FastoryEvent e) =>
                e is FastoryHubClosed || e is FastoryMembershipClosed)
            .then((_) {});
    // First, and wait until the surface is gone, or your screen draws under it:
    await Fastory.close();
    await leftScreen.timeout(const Duration(seconds: 2), onTimeout: () {});
    await answer();
  } on PlatformException catch (refusedOrCancelled) {
    debugPrint('Sign-in not completed: ${refusedOrCancelled.code}');
  } finally {
    answering = false;
    // Back where the fan was, whatever happened above: signed in, signed out, as they were if
    // they cancelled, or as the failure left them:
    if (origin == FastorySurface.hub) await Fastory.openGames();
    if (origin == FastorySurface.membership) {
      await Fastory.openMembership(sequenceId: yourApp.panelSequenceId);
    }
  }
}
```

```swift
Fastory.configure(FastoryConfig(
    publishableKey: "fpk_live_...",
    handlesLoginRequests: true
))

// In your FastoryEventsDelegate:
func fastoryBridgeMessage(type: String, payload: [String: Any]) {
    switch type {
    case "fastory:login-requested":
        yourApp.signIn { jwt in
            guard let jwt else { return }
            Fastory.identify(.hostToken(jwt: jwt))
        }
    case "fastory:logout-requested":
        // Ask first: the message alone is not the fan's tap.
        let confirm = UIAlertController(title: "Sign out?", message: nil, preferredStyle: .alert)
        confirm.addAction(UIAlertAction(title: "Sign out", style: .destructive) { _ in
            Fastory.logout()
        })
        confirm.addAction(UIAlertAction(title: "Cancel", style: .cancel))
        // Above whatever the SDK presents — the hub, the panel or a game:
        yourApp.topmostViewController.present(confirm, animated: true)
    default:
        break
    }
}
```

What to know before you declare it:

- **Declare it only if you listen for both messages.** Declared and unheard, every sign-in and
  sign-out entry in the pages is a button that does nothing — and no event tells you so. The SDK does
  nothing with either message itself: it opens no screen, signs nobody out and changes no navigation.
- **The messages carry nothing.** Their `payload` is empty. They arrive on the main thread, once per
  tap, and only after a fan's tap — never because a page loaded or a game ended.
- **You answer with `identify` or `logout()`, not with a bridge reply.** There is no reply on the
  bridge. Once `identify` resolves a different fan, the hub or the panel on screen reloads signed in
  as that fan and the games pick the new session up on their own — see *Identity* above. Once
  `logout()` drops the fan, the hub or the panel on screen reloads signed out and the games learn it
  the same way. If your fan
  cancels your sign-in or your confirmation, a native host does nothing and the page stays as it was;
  a Flutter host reopens the surface it closed, without calling `identify` or `logout()`.
- **`logout()` signs the fan out of Fastory only.** Whether a sign-out entry in the page should also
  sign your user out of your own app is your decision — the SDK never touches your session.
- **On Android, a frame embedded inside a game can post either message too.** They carry nothing, so
  the worst it can do is show your sign-in, or your confirmation, when the fan did not ask. Never
  decide anything that matters on them: offer a sign-in, never grant one, and sign the fan out only
  once they have confirmed.
- **Changing it is changing the configuration**: a `configure()` that flips it drops what is warm and
  prepares again, like any other change.

## Answering the web content (since 0.4.0)

A Fastory web surface can also **ask** your app something, and the SDK answers on its behalf. You
declare the answer up front; nothing is asked of you at the moment the question arrives.

```dart
// Before opening a game — typically right after you have obtained the fan's token.
await Fastory.setBridgeReply(
  FastoryBridgeRequestType.userToken,
  <String, Object?>{'token': fanToken},
);

// Signing out? `logout()` already drops it — this is for the cases where you sign the fan out of
// Fastory without calling it.
await Fastory.setBridgeReply(FastoryBridgeRequestType.userToken, null);
```

Why this exists: a Fastory game normally asks the page that embeds it who the fan is. Opened through
the SDK there is no such page — the game *is* the top-level document — so without an answer every
game session is anonymous. `setBridgeReply` is how your app stands in for the missing page.

What to know before you build on it:

- **One request type exists today:** `FastoryBridgeRequestType.userToken`. It is an enum rather than a
  string on purpose — you cannot name a type the SDK does not serve.
- **A question always gets an answer.** If you have set nothing, the surface is told so explicitly and
  falls back to anonymous. It is never left waiting, and you never have to handle a timeout.
- **Set it before `openGames()`.** The game asks while it is loading, so an answer that arrives later
  arrives too late for that session.
- **The SDK drops it when the fan changes, and you have to set it again** (since 0.4.0). The value is
  a credential, so it does not outlive what justified it. Three calls revoke it:

  | Call | When it revokes |
  |---|---|
  | `Fastory.logout()` | Always — including when you never called `identify()` |
  | `Fastory.identify(…)` | Only when it resolves a **different** fan. Re-asserting the same one leaves it alone |
  | `Fastory.configure(…)` | When the configuration **differs** from the one in force. The first `configure()` never revokes, so you may set the answer before it |

  After any of those, the next question is answered `unavailable` until you call `setBridgeReply`
  again. The SDK emits no event for this: all three are calls you just made, so nothing has happened
  that you could not predict. `configure()` is deliberately coarse — *any* difference revokes, a
  `theme` switch included — because deciding which parts of a configuration your credential depends
  on would mean reading your credential.
- **The SDK does not read your payload**, and the web side verifies the token on our servers before
  trusting anything in it. Setting a reply is an assertion, not a login.
- **Still no data pushed into your users' pages.** The answer goes back through the platform's own
  return path for the message that asked: data reaches a page only as the answer to a request it just
  made. Since 0.5.0 the SDK speaks first in exactly one way — the session-change signal, a constant,
  payload-free event it dispatches in the game pages it owns when the answer they would get changes:
  a session renewed or revoked, a fan identified — a new one, or the same one again — or signed out,
  an `identify` that fails while a fan is signed in or a reply is set, a value you set or clear with
  `setBridgeReply`. It tells a game *that* the answer changed, never what it became: the game asks
  again and is answered on this same channel.

The normative request and reply envelopes, the registry and the origin rules are in `SPEC.md` § 13.8.

## Behavior details

### URL interception (URLPolicy)

Every navigation decision is made natively, per URL:

| Rule | Condition | Decision |
|---|---|---|
| 1 | Origin = Fanzone base **or** a Fastory stories domain (`https://story.tl` or `https://staging.story.tl` — both, whichever environment you configured) — **and**, in either case, path starts with `/s/` | Open the game bottom sheet (WebView B) |
| 2 | Origin = Fanzone base, any other path | Allow — navigate inside the current WebView |
| 3 | Any other `http(s)` origin | Open in the system browser |
| 4 | Non-`http(s)` scheme (`mailto:`, `tel:`, `intent:`, `market:`, …) | Hand off to the system (external) |

A game opened from a game already in the sheet — by a link, or by a window that game opens — replaces
it in the sheet, and loads with the same parameters as a game opened from the hub, `utm_source=sdk`
included. Whichever way a game is opened, the parameters its link already carries reach it exactly as
written, encoding included: only `embed`, `utm_source`, `consent` and the parameters your
configuration adds (`locale`, `theme`, `hostLogin`) are added or replaced.

### Consent

The hub and game URLs carry `consent=0`. The web player reads this as "the host app handles consent",
so it does not show its own cookie banner, and it does not assume analytics consent. The value is
fixed: the SDK always sends `consent=0`, and no configuration field changes it in this version.

### Sessions and stored data

The hub and the games are **different sites** (`fanzone.me` and `story.tl`), so they do not share a
session, and no store configuration can make them: the hub reads a cookie, and a game loaded with
`embed=1` takes its session from its host page, not from storage — and in an SDK WebView it has no
host page. Each page still reads and writes storage of its own: the game keeps its own cookies and
web storage on its own site, as any page does, so if you declare the data your app stores, count the
game's as well as the hub's — and the SDK's own, for an identified fan (see *What the SDK stores, and
how a fan's session ends* above). What never happens is a session crossing from one site to the
other.
Each surface keeps its own persisted state across `openGames()` sessions and app restarts.

Releases up to 0.3.0 documented the opposite — that the game inherited the hub's session through a
shared cookie store. That was wrong and is withdrawn in 0.4.0 (`SPEC.md` § 7, rewritten). If you read
it as "games already know who the fan is", use `Fastory.identify(...)` instead (see *Identity* above).

- iOS: both WebViews use `WKWebsiteDataStore.default()`. No shared `WKProcessPool` — it has had no
  effect since iOS 15.
- Android: the process-global `CookieManager`, with `acceptThirdPartyCookies` enabled on both WebViews.

Both of those stores are **shared with your app**, which is why the SDK never calls a "clear
everything" API. `logout()` expires a declared list of Fastory cookies on the Fastory origins and
deletes their web storage, erases what the SDK stores for the fan, and touches nothing else — see
`SPEC.md` § 7.4 and § 7.5.

### Android back button

Priority order:

1. If the game sheet is open, close the sheet.
2. Else if the presented surface's WebView `canGoBack`, `goBack()`.
3. Else close the full-screen view and return to the app.

The same order applies to the membership panel, and step 2 is why back behaves hierarchically there.
Each press first closes the sub-screen the fan has open (a reward's detail, for instance); else, when
the fan is no longer on the screen the panel opened on, it returns to that screen; else it closes the
panel. Switching tabs costs at most one press however many times the fan switches: back never walks
the tabs one by one, it returns straight to the opening screen. A sub-screen left open on a tab the
fan switches away from is closed at that moment, so no press is ever spent on a screen the fan cannot
see, and coming back to that tab shows its first screen again. Nothing is needed on your side.

Back only walks what the fan did since the SDK last loaded the page. An opening that loads its page
— the panel on a named sequence, or on its default screen after one, and the hub of a fan you
identified, whose address changes at every opening — starts with no history behind it, and back
closes it while that page is still loading. A surface reopened as the fan left it has not been
loaded again and keeps the way they came.

### Safe areas

On iOS the SDK keeps the top and the sides of its WebViews **inside the safe area**: the hub and the membership panel start below the status bar (notch and Dynamic Island included), which sits on a plain band. The band takes the colour the page declares as its theme colour — the club's colour at the top of the panel — and the status bar text turns light or dark to stay legible over it; until the page declares one, the band is in the system background colour. If your app sets the status bar style itself rather than per view controller (`UIViewControllerBasedStatusBarAppearance` set to `NO`), the band follows the style in force when the surface opens instead: black under light text, white under dark text. A phone without a notch shows no band beyond the status bar's, and in landscape the band also runs along the side edges the system reserves.

**At the bottom, the surfaces differ on iOS.** The **hub** and the **membership panel** **run to the bottom edge of the screen**, under the home indicator, with no band there: their page keeps its last content clear of the indicator itself, the way it already did on Android. The hub does since 0.5.0; up to 0.5.2 the panel ended above the home indicator, on a plain band. The **game sheet ends above the home indicator**, on a plain band, so a game's bottom button never sits under it. This holds in portrait, in landscape and on iPad alike.

On Android the WebViews are laid out **edge-to-edge** and the chromeless Fanzone pads its own content via `env(safe-area-inset-*)`, clear of the cutout and the gesture bar. Native close affordances (the ✕ button) are inset below the system bars on both platforms. You do not need to do anything on the app side.

One effect to expect on the hub, on both platforms: a control its page pins to the very bottom of the screen without allowing for that inset — a floating button, the foot of a drawer — can sit behind the home indicator on iOS, or the gesture bar on Android. It is the page's to correct, and nothing in your app changes it; tell your Fastory contact where you see one.

### Offline

If a surface fails to load (airplane mode, no network, a page that answers an error), the SDK shows a native error state with a retry action — no blank white WebView is left on screen, and none is kept for later: a surface closed on its error state starts over at its next opening. The message is localized — English, French and Spanish, following the fan's device language; when none of the device's languages is one of those, the `locale` you configured is used if it is one, English otherwise — and tells a lost connection (*No internet connection.*) from any other failure (*Something went wrong.*). With VoiceOver or TalkBack on, pressing Retry on any surface moves the focus onto a loading indicator labelled *Loading…*, and the end of the wait is spoken — *Content loaded.* when the page opens, the error message when it does not; the same language rule applies. On Android you may override the six string resources by redefining them, for every language you ship: a redefinition in `values/` alone leaves the SDK's French and Spanish tables in force on those devices. On iOS the texts cannot be overridden. **Since 0.4.0 the game sheet has the same error view**, and every surface reports the failure to your app as `FastorySurfaceLoadFailed` (see *When a surface does not load*).

## Store submission checklist

What the SDK brings to your app's review on the App Store and Google Play, item by item, for the
version this guide documents. Your own code, and what the pages of your Fanzone collect on their own
sites, are yours to declare beside it.

### On both stores

- [ ] **Minimum OS versions.** iOS 15.0 and Android `minSdk` 24: see *Prerequisites*. The SDK sets no
  `targetSdk`; yours applies.
- [ ] **Network.** The SDK reaches the hosts listed under *Which hosts does the SDK contact?* in the
  FAQ — in production and on staging, all over `https`. It adds no App Transport Security
  exception on iOS, and no cleartext permission or network security configuration on Android.
- [ ] **Permissions.** On Android the SDK's own manifest declares `INTERNET` and nothing else.
  AppAuth, which it brings, declares `INTERNET` too, plus a `<queries>` entry for browsable `https`
  intents, which lets the login find a browser. The AndroidX libraries it depends on add their usual
  entries, as in any app that uses them — `androidx.core`'s signature-level
  `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` among them. None of these declares location, camera,
  microphone, storage, notifications or the advertising ID. On iOS the SDK asks for no permission
  and needs no usage description in your `Info.plist`.
- [ ] **Camera and file pickers in a page.** The SDK does not handle a page's request for the camera
  or the microphone, or for a file picker: on Android its WebViews refuse the camera and the
  microphone and open no file picker; on iOS the SDK leaves them to WebKit and adds no usage
  description. If your Fanzone offers a game that uses the camera, try it on a device of each
  platform before you submit, and ask your Fastory contact if your app must support it.
- [ ] **No tracking.** The SDK reads no advertising identifier (IDFA or the Android advertising ID),
  links no AppTrackingTransparency or AdSupport framework, and bundles no analytics library. The pages
  it opens carry `consent=0`: the web player shows no cookie banner of its own and does not assume
  analytics consent (see *Consent*).
- [ ] **The data the SDK handles.** Declare it in your App Store privacy label and your Google Play
  data safety form, beside what the pages store on their own sites (see *Sessions and stored data*).
  Every row but the last travels over `https` to the API host of your environment. The bridge
  answer never leaves the device: the SDK hands it, inside your app, to the Fastory page (hub, panel
  or game) that asked for it:

  | Data | When | Kept on the device |
  |---|---|---|
  | Your publishable key and your app's identifier (bundle identifier, package name) | at `configure`, on the publishable-key path | they ship in your app |
  | The fan's `fanId`, an account identifier | once you identify a fan with `FastoryHostToken` or `FastoryFanId` | yes, in your app's preferences |
  | Your host token, the JWT your backend signs | at `identify` with `FastoryHostToken`, and from your provider | never |
  | The refresh token of a `fanId` fan, a credential | at the fan's login, at each renewal, and at `logout()` or a change of fan, to revoke it | yes: in the Keychain on iOS, encrypted in a no-backup file on Android |
  | Each activity you declare with `trackActivity`: its type, the metadata you pass, and when it occurred | as soon as the network and the fan's session allow | yes, until sent: at most 100, at most 7 days, out of device backups |
  | The bridge answer: for an identified fan, the Fastory session the SDK obtained for them, or what you set with `setBridgeReply` | when a page asks | no |

  Map each row to the store's categories by what it holds: `fanId` is a user identifier, and an
  activity holds what your app puts in it. *What the SDK stores, and how a fan's session ends* says
  where each item lives and when it is erased.
- [ ] **WebViews and cookies.** The SDK's WebViews run JavaScript and keep web storage. On Android
  they accept third-party cookies, in the process-wide `CookieManager` your app shares; on iOS they
  use the default website data store, shared with your app. `logout()` erases the Fastory cookies and
  storage only (see *Sessions and stored data*).
- [ ] **Sign-in, only if you offer `FastoryFanId()`.** The fan signs in to their Fastory account in
  the system browser — `ASWebAuthenticationSession` on iOS, a Custom Tab on Android — through
  AppAuth, never in a WebView. The browser returns to your app on a URL scheme equal to the
  identifier your app runs under. *Setting up `fanId`* has the declaration for each platform. On
  Android that identifier includes a build type's `applicationIdSuffix`, while `applicationId` read
  inside `defaultConfig` does not: derive `appAuthRedirectScheme` for each variant, as that section
  shows, or `identify(fanId)` fails on that build with `invalid_application_id`.
- [ ] **Account deletion.** The SDK creates no account in your app and has no account-deletion call.
  `logout()` signs the fan out of Fastory and erases what the SDK keeps on the device; it deletes
  nothing on our servers. Fastory keeps a record of each fan it has identified, and the activities
  credited to them. A `FastoryHostToken` fan is your user: call `logout()` when you delete their
  account, then ask your Fastory contact to delete what Fastory holds for that fan. A
  `FastoryFanId` fan's account is a Fastory account; if your review asks how it is deleted, ask your
  Fastory contact.

### App Store

- [ ] **Privacy manifest.** The SDK ships its own `PrivacyInfo.xcprivacy` in its resource bundle,
  through Swift Package Manager and CocoaPods alike, so your app's privacy manifest no longer needs
  to declare what the SDK does on its own. Keep any entry your app needs for its own use, such as
  `UserDefaults` read by your code or by another library. The SDK's manifest declares:

  - the one API it uses from Apple's list of APIs that need a declared reason: `UserDefaults`, your
    app's standard defaults, where it keeps the identified fan (`fanId` and mode), with the reason
    `CA92.1`;
  - two collected data types, both linked to the fan, used for your app's functionality and not
    for tracking: a user ID (`fanId`) and product interaction (the activities you declare with
    `trackActivity`);
  - no tracking and no tracking domain.

  What you hand the SDK beyond that stays yours to declare in your own manifest: the data you put
  in an activity's metadata, and the claims your host token carries about the fan besides its
  identifier. A verified `email` claim, for one, lets Fastory keep that address with the fan's
  account. AppAuth ships its own privacy manifest, which declares no collected data, no tracking and no API from that list.
  Xcode's privacy report, which the Organizer generates from an archive of your app, gathers the
  manifests your app bundles: check the SDK's declarations there beside your own.
- [ ] **Keychain.** A `fanId` fan's refresh token is a generic-password item in your app's default
  access group, readable after first unlock, on this device only, never synchronised to iCloud
  Keychain. If other apps of your team share that group, read *What the SDK stores, and how a fan's
  session ends*.
- [ ] **Encryption.** On iOS the SDK's own code calls no encryption API: its traffic is `https`
  through the system's URL loading, and its one secret is in the Keychain. AppAuth hashes the
  login's PKCE verifier with SHA-256.
- [ ] **URL scheme.** With `FastoryFanId()`, your bundle identifier is declared under
  `CFBundleURLTypes` (see *Setting up `fanId`*). Without it, declare nothing.
- [ ] **Review notes.** What the hub shows and how the login runs: see *Will this pass Apple App Store
  review / TestFlight?* in the FAQ.

### Google Play

- [ ] **The `appAuthRedirectScheme` placeholder** is set, or the build fails at manifest merge,
  whether or not you offer `FastoryFanId()` (see *Setting up `fanId`*).
- [ ] **Merged manifest.** The SDK adds two activities and a content provider, none of them
  exported. AppAuth adds an activity that is not exported, and `RedirectUriReceiverActivity`, which
  is exported, with an intent filter on your `appAuthRedirectScheme`: it is how the browser hands the
  fan back after the login. Through `androidx.lifecycle:lifecycle-process` your app also gets the
  `androidx.startup` provider; keep it (see *Known limitations*). Its other AndroidX libraries add
  their usual entries, as in any app that uses them.
- [ ] **R8 / ProGuard.** Nothing to add: the library ships its own keep rule, which R8 merges into
  your configuration (see *Do we need ProGuard / R8 rules?* in the FAQ). Open the hub once on a
  minified release build before you upload it.
- [ ] **Backups.** The refresh token and the activity queue sit in your app's no-backup files
  directory, so no backup carries them. The identity is in your app's preferences, in the
  preferences file `com.fastory.sdk.identity`, which your backup rules may exclude like any other.
- [ ] **Encryption.** On Android the SDK encrypts one item itself, the refresh token, with an AES-GCM
  key held in the Android Keystore; its traffic is `https`.

## FAQ

**Can we use our own in-app WebView policy / browser component?**
No — the two WebViews are owned and configured by the SDK (URL interception, safe areas, and the scoped session erasure of `logout()` all depend on it). External links respect the system default browser.

**Do we need ProGuard / R8 rules?**
No. The SDK's Android module declares its keep rule with `consumerProguardFiles`, which is what makes R8 merge that rule into your application's configuration when it shrinks — whether your R8 setup is hand-written or derived from AGP's defaults. The rule keeps the bridge's JavaScript entry point, the one member R8 finds no caller for, because the WebView reaches it by reflection. Everything else the SDK uses — the platform `android.webkit.WebView`, standard Flutter plugin registration — is covered by default Flutter/AGP rules. If your build uses aggressive custom shrinking and you still hit an issue, keep the `com.fastory.sdk` package and report it to us.

**What does the SDK add to app size?**
It is intentionally ultra-light: Dart plugin glue plus thin native view controllers around system WebViews. No bundled UI frameworks and no analytics libraries. Since 0.5.0 every channel depends on AppAuth, the reference OpenID library the `fanId` login runs through; it arrives with the SDK, and you never declare it yourself. The Swift package declares that one dependency, `AppAuth-iOS` up to the next minor from 1.7.5. The Flutter plugin's iOS side takes the same library through whichever dependency manager your app uses: with Swift Package Manager, the plugin's `Package.swift` declares `AppAuth-iOS` up to the next minor from 1.7.5, the same range as the Swift package; with CocoaPods, its podspec declares the `AppAuth` pod as `~> 1.7`. The Android library depends on six libraries — `androidx.core:core-ktx:1.13.1`, `androidx.appcompat:appcompat:1.7.0`, `com.google.android.material:material:1.12.0`, `androidx.webkit:webkit:1.11.0`, `androidx.lifecycle:lifecycle-process:2.6.1` and `net.openid:appauth:0.11.1` — the first five of which most Android apps already resolve; AppAuth is the one that asks for the manifest placeholder under *Setting up `fanId`*. A Gradle build lists all six in its dependency report. Expect a negligible footprint (well under 1 MB per platform).

**Will this pass Apple App Store review / TestFlight?**
The SDK displays the partner's own web content (your Fanzone) in a WebView, with no payments and no downloadable code beyond regular web pages, and no page it shows renders a login form. The one sign-in it can run, `FastoryFanId()`, is yours to offer or not: it opens the Fastory login in the system browser (`ASWebAuthenticationSession`, the platform's own sheet for signing in with an external account), never in a WebView. This is standard partner-content embedding. Prize-based games remain subject to the usual App Store Review Guidelines on contests (the contest organizer is the partner/Fastory, not Apple — state this in your contest rules as usual). Before you submit, go through *Store submission checklist* above.

**Which environments exist?**
Production (`https://fanzone.me`) and staging (`https://staging.fanzone.me`). A development environment takes a base URL of your own (`developmentBaseUrl`), for testing against a Fanzone you serve yourself.

**Which hosts does the SDK contact? (network allow-lists)**
Three kinds, and the API one is the one people miss:

| What | Production | Staging | `development` |
|---|---|---|---|
| Fanzone (the hub) | `https://fanzone.me` | `https://staging.fanzone.me` | your `developmentBaseUrl` |
| API (the publishable-key exchange, and an identified fan's session) | `https://api.fastory.io` | `https://api.staging.fastory.io` | your `developmentBaseUrl` |

Plus the two **stories** hosts the games are served from, `https://story.tl` and
`https://staging.story.tl` — a fixed pair rather than an environment split, in every environment,
because a game link is whatever the fanzone page put on the tile. That is also why a `/s/` link to
either one opens in the game sheet whichever environment you configured (`SPEC.md` § 4, rule 1).

The API host is reached **only** on the publishable-key path: at `POST /sdk/auth/bootstrap`, and for
an identified fan (below). "Once
per configuration" is true of an exchange that succeeded: it is not run again until you configure
again. A **failed** exchange is not remembered as final, and the two platforms re-run it differently:
on Android, `openGames()` asks the resolver again, so a second request leaves before the hub decides
what to show; on iOS, the hub shows the error view from the remembered failure and the second
request leaves when the fan taps Retry (never for `sdk_rate_limited` — see *When a surface does not
load*). So a configuration whose exchange failed costs **two requests on Android** before the fan
taps anything, and **one on iOS** until they tap Retry — plus one per Retry press on either — and
none of them is a retry loop: each is triggered by a call of yours or a tap of the fan's.
An identified fan adds requests to the same host, each the consequence of a call of yours or of the
session itself: the exchange behind `identify` with `FastoryHostToken` or `FastoryFanId`, the
handoff that carries the session into the hub when it opens, the renewals that keep that session
alive, the activities you declare with `trackActivity`, and, for a `fanId` fan, one at every launch
to renew the stored sign-in and one at `logout()` or at a change of fan to revoke it.
Configured with the deprecated `fanzoneSlug` the SDK calls no endpoint at all. Anything else your fan
reaches through a hub tile leaves for the system browser and is not the SDK's traffic.

## Known limitations

All of these hold for the version documented above. None has a committed release date — ask us if
one of them blocks you, rather than planning around a version number.

- **A club whose membership panel is not enabled shows an explanatory page, and the SDK reports that
  panel as opened.** The page answers normally, so there is no failure to observe and no event
  distinguishing it — `membershipOpened` fires as it would for any other page. If you need to know
  whether a given club has it, ask us rather than inferring it from the event stream.
- No SDK-side analytics — use the event stream and your own tracker.
- No JavaScript injection. The bridge carries three notification types and answers one question type —
  there is no API to *push* into the web content unprompted, and no haptics or share hooks.
- On Android the reply channel needs a WebView from Chrome 85 (mid-2020) or later. Below that it is
  simply absent and surfaces stay anonymous; nothing else about the SDK is affected.
- On Android the SDK learns that your app is on screen through `androidx.lifecycle:lifecycle-process`,
  which is initialised by the `InitializationProvider` that `androidx.startup` declares in its
  manifest. If your app removes that provider (`tools:node="remove"`), the SDK is never told you
  are on screen: nothing `prewarm` names is prepared ahead of its first opening and every opening loads cold,
  under a loading indicator — with no error and no event to tell you why. Keep the
  provider, or run `ProcessLifecycleInitializer` yourself through `AppInitializer` before the SDK
  needs it.
- The SDK never retries a failed load by itself — save, on Android, a hub, a panel or a game sheet
  the system rebuilds while its error view is up, which loads its page again (see *When a surface does not load*). It
  shows an error view with Retry and reports the failure (`FastorySurfaceLoadFailed`); any automatic
  retry policy is yours to implement. The fan's
  Retry does re-run a refused publishable-key exchange, since 0.4.3 — see *When a surface does not
  load* above for what it recovers and what it cannot.
- Portrait and landscape are supported, but the hub content is designed mobile-first (portrait).
