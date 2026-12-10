import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import 'package:flutter/widgets.dart';

enum FastoryEnvironment { production, staging, development }

/// Appearance the host app asks the web surfaces to render in. Forwarded as a
/// `theme` query parameter; the web side does not read it yet, so setting it is
/// inert until it ships there.
enum FastoryTheme { light, dark }

class FastoryConfig {
  /// Publishable key prefixes, one per environment. A `live` key belongs to
  /// production, a `test` key to everything else.
  static const String livePublishableKeyPrefix = 'fpk_live_';
  static const String testPublishableKeyPrefix = 'fpk_test_';
  static const String _malformedPublishableKey =
      'publishableKey must start with $livePublishableKeyPrefix '
      'or $testPublishableKeyPrefix, followed by the key itself';

  /// Pass exactly one identifier: a [publishableKey] created in the workspace
  /// settings (preferred), or the deprecated [fanzoneSlug].
  ///
  /// Both are optional so that an app written against 0.1 keeps compiling — the
  /// "exactly one" rule is enforced by [validate], which [Fastory.configure]
  /// always calls.
  const FastoryConfig({
    this.publishableKey,
    // ignore: deprecated_member_use_from_same_package
    this.fanzoneSlug,
    this.environment = FastoryEnvironment.production,
    this.hubTabSlug = 'games',
    this.locale,
    this.theme,
    this.developmentBaseUrl,
    this.prewarm = const <FastorySurface>{FastorySurface.hub},
    this.handlesLoginRequests = false,
  });

  /// Non-null only when configured by publishable key.
  final String? publishableKey;

  /// Non-null only when configured by the deprecated slug path.
  ///
  /// Dart cannot deprecate a single constructor parameter, so the annotation
  /// sits on the field: reading it warns, passing it does not.
  @Deprecated(
    'Configure with a publishableKey instead. Create one in the workspace settings. '
    'The fanzone slug keeps working for the whole 0.x window; it will be removed in 1.0.',
  )
  final String? fanzoneSlug;

  final FastoryEnvironment environment;
  final String hubTabSlug;
  final String? locale;
  final FastoryTheme? theme;
  final String? developmentBaseUrl;

  /// The surfaces the SDK prepares before their first opening (SPEC §2.1) — the
  /// hub alone unless you ask for more.
  ///
  /// A prepared surface opens already rendered, and it keeps a WebView resident
  /// from the moment it is prepared. Add [FastorySurface.membership] when your app
  /// opens the membership panel; left out, the panel's first opening loads when
  /// it is asked for, and its page is kept after it closes like any other. An
  /// empty set prepares nothing ahead of time. [FastorySurface.game] has no effect
  /// of its own: games are preloaded from the hub's page, so they follow
  /// [FastorySurface.hub]. The deprecated slug path resolves no workspace, so it
  /// has no panel to prepare and ignores [FastorySurface.membership].
  final Set<FastorySurface> prewarm;

  /// Whether your app signs the fan in and out when a Fastory page asks it to (SPEC §2.6).
  ///
  /// No page the SDK presents ever shows a login form of its own, nor signs the fan out on its
  /// own. Declared, the hub, the membership panel and the games keep their sign-in and sign-out
  /// entries, and a fan's tap on one reaches [Fastory.events] as a [FastoryBridgeMessage]:
  /// - `fastory:login-requested`: sign the fan in your own way, then call [Fastory.identify].
  /// - `fastory:logout-requested`: ask the fan to confirm, then call [Fastory.logout]. Never
  ///   sign the fan out on the message alone — a page can post it without the fan's tap.
  ///
  /// Left `false`, the pages show no sign-in or sign-out entry at all. Declare it only if you
  /// handle both messages — otherwise each of those entries becomes a control that does nothing.
  final bool handlesLoginRequests;

  /// Every rule the three platforms enforce identically. Called by [Fastory.configure]
  /// before the platform channel, so a bad configuration throws in Dart instead of
  /// coming back as an opaque `invalid_config` from the native side.
  void validate() {
    if (hubTabSlug.trim().isEmpty) {
      throw ArgumentError.value(hubTabSlug, 'hubTabSlug', 'must not be blank');
    }
    // ignore: deprecated_member_use_from_same_package
    if (publishableKey == null && fanzoneSlug == null) {
      throw ArgumentError('configure with either a publishableKey or a fanzoneSlug');
    }
    // ignore: deprecated_member_use_from_same_package
    if (publishableKey != null && fanzoneSlug != null) {
      throw ArgumentError(
        'configure with a publishableKey or a fanzoneSlug, not both',
      );
    }
    // ignore: deprecated_member_use_from_same_package
    final String? slug = fanzoneSlug;
    if (slug != null && slug.trim().isEmpty) {
      throw ArgumentError.value(slug, 'fanzoneSlug', 'must not be blank');
    }
    final String? key = publishableKey;
    if (key != null) {
      _validatePublishableKey(key);
    }
    if (environment == FastoryEnvironment.development &&
        (developmentBaseUrl == null || developmentBaseUrl!.trim().isEmpty)) {
      throw ArgumentError(
        'developmentBaseUrl is required when environment is development',
      );
    }
  }

  /// Names the rule, never the value. `ArgumentError.value` would put the whole key in
  /// `toString()`, and logging a failed `configure` is the ordinary thing for a host to do — so
  /// the key would reach their crash reporter and their log aggregator for nothing. A publishable
  /// key is not a credential (SPEC.md § 2.5), so this buys no secrecy; it removes a value a third
  /// party has no use for, and matches what the Swift and Kotlin guards already say.
  void _validatePublishableKey(String key) {
    final bool isLive = key.startsWith(livePublishableKeyPrefix);
    final bool isTest = key.startsWith(testPublishableKeyPrefix);
    if (!isLive && !isTest) {
      throw ArgumentError(_malformedPublishableKey);
    }
    // A prefix alone is not a key: reject `fpk_live_` with nothing after it.
    final String prefix =
        isLive ? livePublishableKeyPrefix : testPublishableKeyPrefix;
    if (key.length <= prefix.length) {
      throw ArgumentError(_malformedPublishableKey);
    }
    final String expected = environment == FastoryEnvironment.production
        ? livePublishableKeyPrefix
        : testPublishableKeyPrefix;
    if (prefix != expected) {
      throw ArgumentError(
        'publishableKey does not belong to the ${environment.name} environment: '
        'it expects a key prefixed $expected',
      );
    }
  }

  Map<String, Object?> _toMap() => <String, Object?>{
        'publishableKey': publishableKey,
        // ignore: deprecated_member_use_from_same_package
        'fanzoneSlug': fanzoneSlug,
        'environment': environment.name,
        'hubTabSlug': hubTabSlug,
        'locale': locale,
        'theme': theme?.name,
        'developmentBaseUrl': developmentBaseUrl,
        // A list, since the codec has no set; in declaration order, so one configuration always
        // crosses the channel as one payload.
        'prewarm': <String>[
          for (final FastorySurface surface in FastorySurface.values)
            if (prewarm.contains(surface)) surface.name,
        ],
        'handlesLoginRequests': handlesLoginRequests,
      };
}

sealed class FastoryEvent {
  const FastoryEvent();
}

class FastoryHubOpened extends FastoryEvent {
  const FastoryHubOpened(this.fanzoneSlug);

  final String fanzoneSlug;

  @override
  String toString() => 'FastoryHubOpened(fanzoneSlug: $fanzoneSlug)';
}

class FastoryHubClosed extends FastoryEvent {
  const FastoryHubClosed();

  @override
  String toString() => 'FastoryHubClosed()';
}

/// The membership panel reached the screen with its page loaded (SPEC §5.3).
class FastoryMembershipOpened extends FastoryEvent {
  const FastoryMembershipOpened();

  @override
  String toString() => 'FastoryMembershipOpened()';
}

/// The membership panel was dismissed (SPEC §5.3). Emitted once per presentation,
/// and only for a panel that opened.
class FastoryMembershipClosed extends FastoryEvent {
  const FastoryMembershipClosed();

  @override
  String toString() => 'FastoryMembershipClosed()';
}

class FastoryGameOpened extends FastoryEvent {
  const FastoryGameOpened(this.slug);

  final String slug;

  @override
  String toString() => 'FastoryGameOpened(slug: $slug)';
}

class FastoryGameClosed extends FastoryEvent {
  const FastoryGameClosed();

  @override
  String toString() => 'FastoryGameClosed()';
}

class FastoryExternalLink extends FastoryEvent {
  const FastoryExternalLink(this.url);

  final String url;

  @override
  String toString() => 'FastoryExternalLink(url: $url)';
}

/// A message the Fastory web surface posted through the versioned bridge envelope
/// `{v, type, payload}` (SPEC §13).
///
/// The native side validates the envelope and only forwards types in [knownTypes], so a web
/// release that introduces a new type is dropped by an older SDK rather than breaking it.
///
/// Under [FastoryConfig.handlesLoginRequests], `fastory:login-requested` (empty payload) means a
/// fan tapped a sign-in entry on a page: sign the fan in your own way, then call
/// [Fastory.identify]. `fastory:logout-requested` (empty payload) means a fan tapped a sign-out
/// entry: the SDK signs nobody out on it, so ask the fan to confirm, then call [Fastory.logout].
/// Never sign the fan out on receipt — the message is a request, not proof that the fan tapped.
class FastoryBridgeMessage extends FastoryEvent {
  const FastoryBridgeMessage(this.type, this.payload);

  /// The allow-list, mirrored from the native cores. Re-applied here because a host can drive
  /// the event channel directly — the same reason the native side re-checks `configure`.
  static const Set<String> knownTypes = <String>{
    'fastory:ready',
    'fastory:login-requested',
    'fastory:logout-requested',
  };

  final String type;
  final Map<String, Object?> payload;

  @override
  String toString() => 'FastoryBridgeMessage(type: $type, payload: $payload)';
}

/// Which Fastory surface a load failure is about (SPEC §9.1).
enum FastorySurface { hub, game, membership }

/// How a surface failed to load, as a host branches on it (SPEC §9.1).
///
/// Three cases rather than one per cause: the cause itself is in
/// [FastorySurfaceLoadFailed.code] and [FastorySurfaceLoadFailed.statusCode], and
/// a host that only needs "was anything reachable at all" must not have to
/// enumerate every future API code to answer it.
enum FastoryLoadFailureReason {
  /// Something answered and refused — a publishable key the API rejected, or a
  /// main document that came back with an error status.
  rejected,

  /// Nothing answered: no connection, DNS failure, timeout.
  network,

  /// Neither of the two above. The escape hatch that keeps them meaning exactly
  /// what they say, and the case a host maps to "log it and move on".
  unknown,
}

/// A hub or a game that did not load (SPEC §9.1).
///
/// The SDK reports and never retries on its own: the host is the only party that
/// can decide whether to log it, alert its team, or offer the fan something else.
/// No `FastoryHubOpened` or `FastoryGameOpened` is emitted for a surface that
/// failed, and none of the matching closing events either.
class FastorySurfaceLoadFailed extends FastoryEvent {
  const FastorySurfaceLoadFailed(
    this.surface,
    this.reason, {
    this.code,
    this.statusCode,
  });

  final FastorySurface surface;
  final FastoryLoadFailureReason reason;

  /// The API's machine-readable failure code (`sdk_key_revoked`,
  /// `sdk_application_not_allowed`, …), non-null only when the publishable-key
  /// exchange refused the configuration (SPEC §2.5). Branch on this, never on a
  /// message.
  final String? code;

  /// The HTTP status the surface's main document answered, non-null only when
  /// one did.
  final int? statusCode;

  @override
  String toString() => 'FastorySurfaceLoadFailed(surface: ${surface.name}, '
      'reason: ${reason.name}, code: $code, statusCode: $statusCode)';
}

/// What the web content may ask the native side to answer over the bridge (SPEC §13.8.3).
///
/// An enum rather than a free string, mirroring the native cores: the request registry is
/// the security boundary of § 13.8.4, so a host cannot name a type outside it.
enum FastoryBridgeRequestType {
  /// The stories-origin fan token a game asks its host page for. In an SDK WebView the
  /// game *is* the top-level document, so there is no host page and the native side
  /// answers in its place.
  userToken('fastory:user-token');

  const FastoryBridgeRequestType(this.wireValue);

  /// The registry string the three platforms share, and the value that crosses the
  /// platform channel — never the Dart enum name, which is not the contract.
  final String wireValue;
}

/// Emitted once per successful [Fastory.identify], before any hub or game opening
/// carrying that identity. A refused identification emits nothing — its error is
/// reported to the caller instead. See `SPEC.md` § 2.6.2.
class FastoryIdentityResolved extends FastoryEvent {
  const FastoryIdentityResolved(this.mode, this.fanId);

  final FastoryIdentityMode mode;

  /// Always null in [FastoryIdentityMode.anonymous]: the device visitor is minted
  /// per origin by the web page, so the native side never sees it.
  final String? fanId;

  @override
  String toString() => 'FastoryIdentityResolved(mode: ${mode.name}, fanId: $fanId)';
}

/// Why the SDK dropped an identified fan on its own (`SPEC.md` § 5.3).
enum FastoryRevocationReason {
  /// A background renewal was refused by the API — a host-token re-exchange, or the
  /// renewal of a [FastoryFanId] fan's stored session. Carries the API's own code
  /// when it named one.
  rejected,

  /// The session lapsed and could not be renewed — no host-token provider was
  /// registered, or a [FastoryFanId] fan's stored session outlived its lifetime.
  /// Carries no code.
  expired,
}

/// The SDK dropped an identified fan — [FastoryHostToken] or [FastoryFanId] — **on
/// its own** (`SPEC.md` § 5.3): a session that expired with no way to renew, or a
/// background renewal the API refused. For a [FastoryFanId] fan it often arrives
/// shortly after launch, when the SDK renews the stored session. The fan is now
/// anonymous. The host learns why through [reason] so it can re-`identify` or let
/// the fan continue anonymously — never a blank panel. A host-driven `logout()` is
/// not a revocation and never emits this.
class FastoryIdentityRevoked extends FastoryEvent {
  const FastoryIdentityRevoked(this.reason, this.code);

  final FastoryRevocationReason reason;

  /// The API's machine-readable reason, present only for
  /// [FastoryRevocationReason.rejected] and only when the refusal named one.
  final String? code;

  @override
  String toString() => 'FastoryIdentityRevoked(reason: ${reason.name}, code: $code)';
}

/// Why an activity declared with [Fastory.trackActivity] left the device without a star
/// (`SPEC.md` § 14.4). A closed list, and each reason is final for its activity: the same
/// declaration made again is a new activity, judged on its own.
enum FastoryActivityNotCreditedReason {
  /// The server recorded it with 0 stars: the fan reached today's cap for this type.
  typeCapReached('type_cap_reached'),

  /// The server recorded it with 0 stars: the fan reached today's cap on activities sent by the
  /// SDK, all types together.
  sdkCapReached('sdk_cap_reached'),

  /// The server recorded it with 0 stars: the workspace has no season in progress to credit.
  noCurrentSeason('no_current_season'),

  /// The server refused it for good. [FastoryActivityNotCredited.code] carries the API's code when
  /// the refusal named one.
  rejected('rejected'),

  /// Never sent: it was the oldest activity of a full queue, not being sent, when another was
  /// declared.
  queueFull('queue_full'),

  /// Never sent: it waited more than 7 days on the device.
  expired('expired');

  const FastoryActivityNotCreditedReason(this.wireValue);

  /// The reason's name on the event channel, which is the contract — never the Dart case name.
  final String wireValue;
}

/// An activity declared with [Fastory.trackActivity] that left the device without earning a star
/// (`SPEC.md` § 14.4).
///
/// Emitted at most once per activity, once its removal is stored. Never for an activity credited
/// or still waiting to be sent, never for the activities a logout or a change of fan erases, and
/// never for a network error, which keeps the activity on the device to be sent again.
class FastoryActivityNotCredited extends FastoryEvent {
  const FastoryActivityNotCredited(
    this.activityType,
    this.metadata,
    this.reason,
    this.code,
  );

  /// The `type` passed to [Fastory.trackActivity].
  final String activityType;

  /// The `metadata` passed to [Fastory.trackActivity]. When the activity was stored on the device
  /// before being sent, it comes back from JSON: key order and number types may differ from what
  /// you passed.
  final Map<String, Object?> metadata;

  final FastoryActivityNotCreditedReason reason;

  /// The API's machine-readable code, present only for
  /// [FastoryActivityNotCreditedReason.rejected] and only when the refusal named one.
  final String? code;

  @override
  String toString() => 'FastoryActivityNotCredited(activityType: $activityType, '
      'metadata: $metadata, reason: ${reason.wireValue}, code: $code)';
}

/// The identity a host asks the SDK to resolve. See `SPEC.md` § 2.6.
///
/// [FastoryFanId] carries no argument on purpose — it is a Fastory *login* through
/// the system browser, not an identifier the host supplies. [FastoryHostToken] is
/// the opposite: the partner already authenticated the fan, so nothing is typed and
/// no browser opens.
///
/// Sealed, so a mode cannot be combined with another.
sealed class FastoryIdentity {
  const FastoryIdentity();

  Map<String, Object?> _toMap();
}

/// The v0.1 behaviour: each origin's web page mints or reuses its own device visitor.
/// Resolves on either configuration, publishable key or fanzone slug.
class FastoryAnonymous extends FastoryIdentity {
  const FastoryAnonymous();

  @override
  Map<String, Object?> _toMap() =>
      <String, Object?>{'mode': 'anonymous', 'jwt': null};
}

/// Fastory login through the system browser, since 0.5.0. Needs a configuration by
/// publishable key: configured by fanzone slug, it fails with
/// `identify_mode_unavailable`. On Android it fails with `invalid_application_id` when
/// the login cannot return to the app: an application id holding an underscore, or an
/// `appAuthRedirectScheme` placeholder that does not declare the lowercased id the build
/// runs under, suffix included.
class FastoryFanId extends FastoryIdentity {
  const FastoryFanId();

  @override
  Map<String, Object?> _toMap() => <String, Object?>{'mode': 'fanId', 'jwt': null};
}

/// Delegated identity: a JWT signed by the partner's backend, verified server-side,
/// since 0.5.0. Needs a configuration by publishable key: configured by fanzone slug,
/// it fails with `identify_mode_unavailable`.
class FastoryHostToken extends FastoryIdentity {
  const FastoryHostToken(this.jwt);

  final String jwt;

  @override
  Map<String, Object?> _toMap() =>
      <String, Object?>{'mode': 'hostToken', 'jwt': jwt};
}

enum FastoryIdentityMode { anonymous, fanId, hostToken }

/// Hands the SDK a fresh host assertion when it needs to renew a delegated session
/// (`SPEC.md` § 2.6.3). Registered with [Fastory.setHostTokenProvider] and awaited when
/// the SDK needs a token; returns a fresh JWT, or `null` when the host no longer signs
/// the fan in — in which case the session lapses and the fan becomes anonymous. A
/// provider that throws could not answer: the fan stays identified and the SDK asks
/// again later. To say so without throwing, register a [FastoryHostTokenResultProvider].
typedef FastoryHostTokenProvider = Future<String?> Function();

/// What the host's provider answers when the SDK asks it for a fresh assertion
/// (`SPEC.md` § 2.6.3): [FastoryHostTokenResult.token], [FastoryHostTokenResult.unavailable]
/// or [FastoryHostTokenResult.refused].
sealed class FastoryHostTokenResult {
  const FastoryHostTokenResult();

  /// A fresh host JWT, which the SDK exchanges for a new session. A blank one reads as
  /// [FastoryHostTokenResult.refused].
  const factory FastoryHostTokenResult.token(String jwt) = FastoryHostTokenResultToken;

  /// The host cannot mint an assertion right now — no network, its backend out of reach.
  /// The fan stays identified, their activities stay queued, nothing is emitted, and the
  /// SDK asks again later.
  const factory FastoryHostTokenResult.unavailable() = FastoryHostTokenResultUnavailable;

  /// The host no longer signs this fan in. The SDK signs the fan out with
  /// [FastoryIdentityRevoked] (`reason: expired`) and erases their activities.
  const factory FastoryHostTokenResult.refused() = FastoryHostTokenResultRefused;
}

/// [FastoryHostTokenResult.token]: a fresh host JWT.
final class FastoryHostTokenResultToken extends FastoryHostTokenResult {
  const FastoryHostTokenResultToken(this.jwt);

  final String jwt;

  @override
  bool operator ==(Object other) =>
      other is FastoryHostTokenResultToken && other.jwt == jwt;

  @override
  int get hashCode => jwt.hashCode;

  @override
  String toString() => 'FastoryHostTokenResult.token';
}

/// [FastoryHostTokenResult.unavailable]: no assertion right now, ask again later.
final class FastoryHostTokenResultUnavailable extends FastoryHostTokenResult {
  const FastoryHostTokenResultUnavailable();

  @override
  bool operator ==(Object other) => other is FastoryHostTokenResultUnavailable;

  @override
  int get hashCode => (FastoryHostTokenResultUnavailable).hashCode;

  @override
  String toString() => 'FastoryHostTokenResult.unavailable';
}

/// [FastoryHostTokenResult.refused]: the host no longer signs this fan in.
final class FastoryHostTokenResultRefused extends FastoryHostTokenResult {
  const FastoryHostTokenResultRefused();

  @override
  bool operator ==(Object other) => other is FastoryHostTokenResultRefused;

  @override
  int get hashCode => (FastoryHostTokenResultRefused).hashCode;

  @override
  String toString() => 'FastoryHostTokenResult.refused';
}

/// Hands the SDK a fresh host assertion, or says why it cannot, when the SDK needs to
/// renew a delegated session (`SPEC.md` § 2.6.3). Registered with
/// [Fastory.setHostTokenResultProvider]. A provider that throws reads as
/// [FastoryHostTokenResult.unavailable].
typedef FastoryHostTokenResultProvider = Future<FastoryHostTokenResult> Function();

class FastoryResolvedIdentity {
  const FastoryResolvedIdentity(this.mode, this.fanId);

  final FastoryIdentityMode mode;
  final String? fanId;

  @override
  String toString() =>
      'FastoryResolvedIdentity(mode: ${mode.name}, fanId: $fanId)';

  @override
  bool operator ==(Object other) =>
      other is FastoryResolvedIdentity &&
      other.mode == mode &&
      other.fanId == fanId;

  @override
  int get hashCode => Object.hash(mode, fanId);
}

FastoryIdentityMode? _decodeIdentityMode(Object? raw) {
  // The registry is re-applied on the Dart side for the same reason the native side
  // re-checks configure: a host can drive the channel directly.
  for (final FastoryIdentityMode mode in FastoryIdentityMode.values) {
    if (mode.name == raw) return mode;
  }
  return null;
}

abstract final class Fastory {
  static const MethodChannel _methodChannel = MethodChannel('fastory_sdk');
  static const EventChannel _eventChannel = EventChannel('fastory_sdk/events');
  static Stream<FastoryEvent>? _events;

  static Stream<FastoryEvent> get events => _events ??= _eventChannel
      .receiveBroadcastStream()
      .map(_decodeEvent)
      .where((FastoryEvent? event) => event != null)
      .cast<FastoryEvent>();

  static Future<void> configure(FastoryConfig config) {
    // configure() is documented as callable straight from main(); make sure the platform
    // channel has a binding even when runApp() has not executed yet.
    WidgetsFlutterBinding.ensureInitialized();
    config.validate();
    return _methodChannel.invokeMethod<void>('configure', config._toMap());
  }

  static Future<void> openGames() =>
      _methodChannel.invokeMethod<void>('openGames');

  /// Opens the membership panel full-screen over the host app (`SPEC.md` § 3.5).
  ///
  /// [sequenceId] names one of the sequences the panel already owns and opens it
  /// on that one; naming none lands on the panel's default screen, which stays the
  /// club's setting. It needs a publishable key — a fanzone slug names a fanzone,
  /// not the workspace this surface is addressed by, and rejects with
  /// `publishable_key_required` on that path.
  ///
  /// One surface at a time: called while the hub or the panel is already up, it
  /// does nothing and completes normally. [close] dismisses whichever is showing.
  static Future<void> openMembership({String? sequenceId}) =>
      _methodChannel.invokeMethod<void>('openMembership', <String, Object?>{
        'sequenceId': sequenceId,
      });

  static Future<void> close() => _methodChannel.invokeMethod<void>('close');

  /// Binds the host app's user to a Fastory fan (`SPEC.md` § 2.6).
  ///
  /// [FastoryAnonymous] resolves at once, and calling it twice is a no-op that
  /// hands back the same fan. [FastoryHostToken] exchanges your backend's assertion
  /// with no screen; [FastoryFanId] opens the Fastory login in the system browser,
  /// and the SDK then keeps that fan signed in from one launch to the next. Both
  /// identified modes need a publishable key and reject with
  /// `identify_mode_unavailable` on the slug path.
  ///
  /// Rejects with a [PlatformException] carrying one of the § 5.4 codes; it never
  /// completes with a partially resolved identity.
  static Future<FastoryResolvedIdentity> identify(
    FastoryIdentity identity,
  ) async {
    final Map<Object?, Object?>? resolved = await _methodChannel
        .invokeMethod<Map<Object?, Object?>>('identify', identity._toMap());
    final FastoryIdentityMode? mode = _decodeIdentityMode(resolved?['mode']);
    if (mode == null) {
      throw PlatformException(
        code: 'invalid_identity_mode',
        message: 'the native side resolved an unknown mode: ${resolved?['mode']}',
      );
    }
    return FastoryResolvedIdentity(mode, resolved?['fanId'] as String?);
  }

  /// Signs the fan out of Fastory only — the host app's own session is never
  /// touched. Idempotent, and never fails.
  ///
  /// Everything the SDK holds for the fan is erased at once, the refresh token it
  /// stores for a [FastoryFanId] fan included (`SPEC.md` § 7.5); the server is then
  /// asked to revoke that token, best effort — `logout()` never waits for it.
  static Future<void> logout() => _methodChannel.invokeMethod<void>('logout');

  /// Declares one activity of the identified fan — an article read, a video watched, a presence
  /// at the stadium — for Fastory to credit (`SPEC.md` § 14).
  ///
  /// Completes at once, network or not: the SDK keeps the activity on the device for that fan and
  /// sends it as soon as it can, without watching the network or asking for any permission. A
  /// declaration that earns no star is reported later by a [FastoryActivityNotCredited] event.
  ///
  /// [type] is yours to choose, such as `article_read`, and is sent exactly as given: not blank, at
  /// most 255 UTF-16 code units, with no U+0000 and no unpaired surrogate. [metadata] is an
  /// optional JSON object — string keys at every level; strings, finite numbers, booleans, null,
  /// lists and maps as values — of at most 4,096 bytes as compact JSON text.
  ///
  /// Rejects with a [PlatformException], and keeps nothing, when the call is refused:
  /// `not_configured` before [configure], `fan_not_identified` while no fan is identified, then
  /// `invalid_activity_type` or `invalid_activity_metadata`. A string holding an unpaired
  /// surrogate, or metadata the platform channel cannot carry such as a [DateTime], is refused
  /// before it reaches the platform, so those two refusals can come before the others. On iOS, so
  /// is a type, a metadata key or a metadata string that starts with U+FEFF: the platform channel
  /// drops that leading character there, and the activity would be sent without it.
  static Future<void> trackActivity(
    String type, {
    Map<String, Object?> metadata = const <String, Object?>{},
  }) async {
    if (_rewrittenByTheChannel(type)) {
      throw PlatformException(
        code: 'invalid_activity_type',
        message: 'the activity type holds a character the platform channel would not carry',
      );
    }
    if (!_channelCarries(metadata) || _rewrittenByTheChannel(metadata)) {
      throw PlatformException(
        code: 'invalid_activity_metadata',
        message: 'the activity metadata holds a value the platform channel cannot carry',
      );
    }
    try {
      await _methodChannel.invokeMethod<void>('trackActivity', <String, Object?>{
        'type': type,
        'metadata': metadata,
      });
    } on StackOverflowError {
      // The send encodes from a few frames deeper than the check did: a nesting at the very edge
      // can pass the one and exhaust the stack in the other.
      throw PlatformException(
        code: 'invalid_activity_metadata',
        message: 'the activity metadata is nested too deep for the platform channel',
      );
    }
  }

  /// The standard codec throws on a value it has no encoding for — a [DateTime], a [Set], any
  /// object of the host's — rather than letting it reach the platform side. It has no guard against
  /// a map or a list that contains itself, nor against a nesting deep enough to exhaust the stack:
  /// both overflow the stack, and both are metadata no platform accepts either.
  static bool _channelCarries(Object? value) {
    try {
      const StandardMessageCodec().encodeMessage(value);
      return true;
    } on ArgumentError {
      return false;
    } on StackOverflowError {
      return false;
    }
  }

  /// The codec writes strings as UTF-8, which replaces an unpaired surrogate with U+FFFD, and the iOS
  /// side reads that UTF-8 dropping a leading U+FEFF: either way the platform side would judge, and
  /// send, another string than the one passed.
  ///
  /// Searched with a list of its own rather than by recursion: the codec has already accepted the
  /// value, and a search taking more stack per level than its encoding would overflow where it did
  /// not.
  static bool _rewrittenByTheChannel(Object? value) {
    final List<Object?> pending = <Object?>[value];
    while (pending.isNotEmpty) {
      switch (pending.removeLast()) {
        case final String text:
          if (_holdsUnpairedSurrogate(text) ||
              (defaultTargetPlatform == TargetPlatform.iOS && text.startsWith('\uFEFF'))) {
            return true;
          }
        case final Map<Object?, Object?> map:
          for (final MapEntry<Object?, Object?> entry in map.entries) {
            pending
              ..add(entry.key)
              ..add(entry.value);
          }
        case final List<Object?> list:
          pending.addAll(list);
      }
    }
    return false;
  }

  static bool _holdsUnpairedSurrogate(String text) {
    for (int i = 0; i < text.length; i++) {
      final int unit = text.codeUnitAt(i);
      if (unit < 0xD800 || unit > 0xDFFF) continue;
      final bool pairsWithNext = unit <= 0xDBFF &&
          i + 1 < text.length &&
          text.codeUnitAt(i + 1) >= 0xDC00 &&
          text.codeUnitAt(i + 1) <= 0xDFFF;
      if (!pairsWithNext) return true;
      i++;
    }
    return false;
  }

  static FastoryHostTokenResultProvider? _hostTokenProvider;
  static bool _requestHandlerInstalled = false;

  /// Registers the closure the SDK calls to obtain a fresh host assertion when a
  /// delegated session must be renewed (`SPEC.md` § 2.6.3). Pass `null` to clear it.
  ///
  /// The SDK calls back into Dart (`requestHostToken`) only when it needs a token;
  /// the provider returns a fresh JWT, or `null` when the host no longer signs the fan
  /// in — in which case the session lapses and the fan becomes anonymous. A provider
  /// that throws could not answer: the fan stays identified and the SDK asks again
  /// later. Setting the provider renews nothing for a fan who has a session, but a
  /// [FastoryHostToken] fan restored without one is re-exchanged through it right after,
  /// on the next turn of the main thread — register it before `configure` so that
  /// happens at launch. It replaces any provider registered with
  /// [setHostTokenResultProvider].
  static Future<void> setHostTokenProvider(
    FastoryHostTokenProvider? provider,
  ) {
    return setHostTokenResultProvider(
      provider == null
          ? null
          : () async {
              final String? token = await provider();
              return token == null
                  ? const FastoryHostTokenResult.refused()
                  : FastoryHostTokenResult.token(token);
            },
    );
  }

  /// Registers the closure the SDK calls to obtain a fresh host assertion when a
  /// delegated session must be renewed (`SPEC.md` § 2.6.3), answering
  /// [FastoryHostTokenResult.token], [FastoryHostTokenResult.unavailable] or
  /// [FastoryHostTokenResult.refused]. Pass `null` to clear it. It replaces any provider
  /// registered with [setHostTokenProvider], and is consulted at the same moments.
  static Future<void> setHostTokenResultProvider(
    FastoryHostTokenResultProvider? provider,
  ) {
    _hostTokenProvider = provider;
    if (!_requestHandlerInstalled) {
      _methodChannel.setMethodCallHandler(_handleMethodCall);
      _requestHandlerInstalled = true;
    }
    // Advertise whether a provider now exists so the native side knows to invoke — or not — when a
    // session needs renewing. The provider itself never crosses the channel; only its answers do.
    return _methodChannel.invokeMethod<void>(
      'setHostTokenProvider',
      <String, Object?>{'hasProvider': provider != null},
    );
  }

  /// Native → Dart calls land here. Only `requestHostToken` is expected: the native side needs a
  /// fresh assertion, and the registered provider's answer travels as the token, as `null` for a
  /// refusal, or as `{'unavailable': true}` when it could not answer.
  static Future<Object?> _handleMethodCall(MethodCall call) async {
    if (call.method != 'requestHostToken') return null;
    final FastoryHostTokenResultProvider? provider = _hostTokenProvider;
    if (provider == null) return null;
    try {
      return switch (await provider()) {
        FastoryHostTokenResultToken(:final String jwt) => jwt,
        FastoryHostTokenResultUnavailable() => _hostTokenUnavailable,
        FastoryHostTokenResultRefused() => null,
      };
    } catch (_) {
      return _hostTokenUnavailable;
    }
  }

  static const Map<String, Object?> _hostTokenUnavailable = <String, Object?>{'unavailable': true};

  /// What the SDK answers the next time a web surface asks for [type] over the bridge
  /// (`SPEC.md` § 13.8) — the fan token a game requests from its host page, in the place
  /// of the host page it does not have.
  ///
  /// Standing rather than resolved on demand: the game asks while it boots, so an answer
  /// that had to be fetched would stall its first paint, and § 13.5 forbids network or disk
  /// on that path anyway. Set it before opening a game. A null [payload] clears it, and a
  /// cleared type is answered with an explicit failure rather than with silence.
  ///
  /// This sets what a *request* gets. It never pushes anything into a page — the SDK
  /// answers, it does not speak first (§ 13).
  static Future<void> setBridgeReply(
    FastoryBridgeRequestType type,
    Map<String, Object?>? payload,
  ) =>
      _methodChannel.invokeMethod<void>('setBridgeReply', <String, Object?>{
        'type': type.wireValue,
        'payload': payload,
      });

  static FastoryEvent? _decodeEvent(Object? raw) {
    if (raw is! Map) {
      return null;
    }
    return switch (raw['type']) {
      'hubOpened' => FastoryHubOpened(raw['slug'] as String? ?? ''),
      'hubClosed' => const FastoryHubClosed(),
      'membershipOpened' => const FastoryMembershipOpened(),
      'membershipClosed' => const FastoryMembershipClosed(),
      'gameOpened' => FastoryGameOpened(raw['slug'] as String? ?? ''),
      'gameClosed' => const FastoryGameClosed(),
      'externalLink' => FastoryExternalLink(raw['url'] as String? ?? ''),
      'bridgeMessage' => _decodeBridgeMessage(raw),
      'identityResolved' => _decodeIdentityResolved(raw),
      'identityRevoked' => _decodeIdentityRevoked(raw),
      'surfaceLoadFailed' => _decodeSurfaceLoadFailed(raw),
      'activityNotCredited' => _decodeActivityNotCredited(raw),
      // 'identityRehydrated' and every other type fall here and are dropped: a restoration is not a
      // resolution, so it must never surface as one, and the host reads the rehydrated fan natively.
      _ => null,
    };
  }

  /// An unknown `reason` drops the event rather than guessing: a host branches on
  /// [FastoryIdentityRevoked.reason], so an unrecognised word must not be forced into one of the two.
  static FastoryEvent? _decodeIdentityRevoked(Map<Object?, Object?> raw) {
    final Object? rawReason = raw['reason'];
    for (final FastoryRevocationReason reason in FastoryRevocationReason.values) {
      if (reason.name == rawReason) {
        return FastoryIdentityRevoked(reason, raw['code'] as String?);
      }
    }
    return null;
  }

  /// An unknown `reason` drops the event, as for [FastoryIdentityRevoked]: a host branches on
  /// [FastoryActivityNotCredited.reason], and the list is closed.
  static FastoryEvent? _decodeActivityNotCredited(Map<Object?, Object?> raw) {
    final Object? activityType = raw['activityType'];
    if (activityType is! String) return null;
    for (final FastoryActivityNotCreditedReason reason
        in FastoryActivityNotCreditedReason.values) {
      if (reason.wireValue == raw['reason']) {
        return FastoryActivityNotCredited(
          activityType,
          _plainMap(raw['metadata']),
          reason,
          raw['code'] as String?,
        );
      }
    }
    return null;
  }

  /// An unknown `surface` drops the event, exactly as an unknown identity mode
  /// does: a host must not be handed a surface it cannot switch over. An unknown
  /// `reason` does not, because [FastoryLoadFailureReason.unknown] is what that
  /// case means — dropping the whole failure to avoid one unrecognised word would
  /// re-create the silence this event exists to end.
  static FastoryEvent? _decodeSurfaceLoadFailed(Map<Object?, Object?> raw) {
    final Object? rawSurface = raw['surface'];
    for (final FastorySurface surface in FastorySurface.values) {
      if (surface.name == rawSurface) {
        return FastorySurfaceLoadFailed(
          surface,
          FastoryLoadFailureReason.values.firstWhere(
            (FastoryLoadFailureReason reason) => reason.name == raw['reason'],
            orElse: () => FastoryLoadFailureReason.unknown,
          ),
          code: raw['code'] as String?,
          statusCode: raw['statusCode'] as int?,
        );
      }
    }
    return null;
  }

  /// Fails closed like the native decoder: an unknown bridge type, or a payload that is not a
  /// map, is dropped rather than surfaced or thrown (SPEC §5.4, §13.4). `bridgeType` carries the
  /// envelope type because `type` is already the channel's own discriminator.
  static FastoryEvent? _decodeBridgeMessage(Map<Object?, Object?> raw) {
    final Object? type = raw['bridgeType'];
    if (type is! String || !FastoryBridgeMessage.knownTypes.contains(type)) {
      _traceIgnoredBridgeMessage('type outside the registry', raw);
      return null;
    }
    final Object? payload = raw['payload'];
    if (payload != null && payload is! Map) {
      _traceIgnoredBridgeMessage('payload is not a map', raw);
      return null;
    }
    return FastoryBridgeMessage(type, _plainMap(payload));
  }

  /// Debug builds only: an SDK shipping inside third-party apps must not print in production, and
  /// a dropped message is a normal outcome (the web side can be at any version), not an error.
  ///
  /// The event originates from web content, so it is flattened and truncated before printing —
  /// a forged newline would otherwise forge a whole log line.
  static void _traceIgnoredBridgeMessage(String reason, Map<Object?, Object?> raw) {
    if (kDebugMode) {
      final String flattened = raw.toString().replaceAll(RegExp(r'[\r\n]'), r'\n');
      final String excerpt =
          flattened.length <= 256 ? flattened : '${flattened.substring(0, 256)}…';
      debugPrint('fastory_sdk: ignored bridge message — $reason: $excerpt');
    }
  }

  /// The platform codec hands back `Map<Object?, Object?>` at every depth; re-key it so a host
  /// can read a nested payload without casting each level itself.
  static Map<String, Object?> _plainMap(Object? value) {
    if (value is! Map) {
      return const <String, Object?>{};
    }
    return <String, Object?>{
      for (final MapEntry<Object?, Object?> entry in value.entries)
        if (entry.key is String) entry.key! as String: _plainValue(entry.value),
    };
  }

  static Object? _plainValue(Object? value) => switch (value) {
        final Map<Object?, Object?> map => _plainMap(map),
        final List<Object?> list => list.map(_plainValue).toList(),
        _ => value,
      };

  static FastoryEvent? _decodeIdentityResolved(Map<Object?, Object?> raw) {
    final FastoryIdentityMode? mode = _decodeIdentityMode(raw['mode']);
    // An unknown mode is dropped rather than surfaced: the event stream is not an
    // error channel, and a host must not be handed a mode it cannot switch over.
    if (mode == null) return null;
    return FastoryIdentityResolved(mode, raw['fanId'] as String?);
  }
}
