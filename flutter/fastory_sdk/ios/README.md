# fastory_sdk — iOS

The plugin's iOS side. A Flutter plugin ships its native code as sources, so this directory holds the
SDK's iOS implementation in Swift, compiled into your app like any other plugin — there is nothing
here to configure beyond the iOS 15 deployment target.

Flutter resolves it through whichever dependency manager your app uses, from the same sources:

- `fastory_sdk/Package.swift`: the Swift package Flutter adds to your app when Swift Package Manager
  is enabled — the default since Flutter 3.44; it needs Flutter 3.41 or later.
- `fastory_sdk.podspec`: the pod CocoaPods resolves when Swift Package Manager is disabled.

Both compile the same directory:

- `fastory_sdk/Sources/fastory_sdk/*.swift`: the SDK itself — the hub view controller, the game
  sheet, the URL policy and the message bridge — plus `FastorySdkPlugin.swift`, the bridge to Dart
  (MethodChannel `fastory_sdk`, EventChannel `fastory_sdk/events`).
- `fastory_sdk/Sources/fastory_sdk/Resources/*.lproj`: the string tables of the native error view,
  one per language. The view follows the first of the fan's device languages the SDK carries, then
  the `locale` you configured when it is one, and falls back to English.

**The SDK's public API is the Dart one.** Nothing in this directory is meant to be called from a host
app: see the plugin's `README.md` for the surface, and `SPEC.md` at the repository root for the
normative contract. Native iOS apps that are not Flutter consume the same code as a Swift package
from this repository's root instead: the package in this directory is the plugin's, and depends on
Flutter.
