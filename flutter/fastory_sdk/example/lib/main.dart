import 'dart:async';

import 'package:fastory_sdk/fastory_sdk.dart';
// material_ui, which replaces this import, would be the example's only dependency besides the
// plugin, so it keeps Flutter's bundled Material library, which every Flutter the plugin supports
// still ships.
// ignore: deprecated_member_use
import 'package:flutter/material.dart';
import 'package:flutter/services.dart' show PlatformException;

// A club app shaped like a real one: six entries in the tab bar, two of which open an SDK surface,
// and a console whose sections follow the SDK surface in a fixed order.
const Color kClubNavy = Color(0xFF0D2147);
const Color kClubGreen = Color(0xFF29C770);
const Color kClubBar = Color(0xFF091834);
const Color kClubRed = Color(0xFFE5484D);

// Names the platform this build runs on, so a screenshot of the console is attributable.
const String kClubPlatform = 'Flutter';

// The SDK version this package ships, kept in step with the plugin's pubspec.yaml.
const String kDeclaredSdkVersion = '0.6.1';

// Pointing the demo at a real fanzone needs a real publishable key, and a key must
// never reach a commit. Run with `--dart-define-from-file=fastory.local.json` (that
// file is gitignored; copy `fastory.local.example.json`). Without it the demo still
// runs, on the placeholder slug — the pre-key behaviour.
const String kPlaceholderFanzoneSlug = 'your-fanzone';
const String kPublishableKey = String.fromEnvironment('FASTORY_PUBLISHABLE_KEY');
const String kEnvironmentName =
    String.fromEnvironment('FASTORY_ENVIRONMENT', defaultValue: 'staging');
const String kDevelopmentBaseUrl =
    String.fromEnvironment('FASTORY_DEVELOPMENT_BASE_URL');
const String kLocale = String.fromEnvironment('FASTORY_LOCALE');

// The sequence the console's second membership control opens, read from that same file. Empty is
// the ordinary case and not a failure: the panel's default screen is what the first control already
// opens, so the second one is disabled rather than sending a blank identifier that would land on
// the same screen and look like the argument was ignored.
const String kMembershipSequenceId =
    String.fromEnvironment('FASTORY_MEMBERSHIP_SEQUENCE_ID');

// Prefilled so the bridge control works without typing anything, and so does the hostToken mode:
// the point is to reach the SDK, not to hold a real credential. The jwt is shaped like one and
// signed by nobody, so the exchange refuses it — which is the reachable outcome to show.
const String kSampleFanToken = 'demo-fan-token';
const String kSampleHostTokenJwt =
    'eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJkZW1vLWZhbiJ9.not-a-real-signature';

const String kHostToken = String.fromEnvironment('FASTORY_HOST_TOKEN');
const String kHostTokenJwt = kHostToken == '' ? kSampleHostTokenJwt : kHostToken;

// The activity trackActivity() declares: a type of the host's choosing, with its metadata.
const String kSampleActivityType = 'article_read';
const Map<String, Object?> kSampleActivityMetadata = <String, Object?>{'articleId': 'a-123'};

// The hub covers the whole screen, so close() is unobservable unless it is armed beforehand.
const Duration kAutoCloseDelay = Duration(seconds: 3);

// Activity log glyphs.
const String kGlyphCall = '→';
const String kGlyphResult = '↩';
const String kGlyphEvent = '←';
const String kGlyphFailure = '✕';

const String kGlyphFontFamily = 'DemoGlyphs';

/// One `identify` mode as the console offers it. All three resolve: `fanId` opens the Fastory
/// login in the system browser, so tapping it hands the screen to a browser sheet and comes back
/// resolved or `login_cancelled`.
class IdentityModeOption {
  const IdentityModeOption({
    required this.identity,
    required this.label,
  });

  final FastoryIdentity identity;
  final String label;
}

const List<IdentityModeOption> kIdentityModes = <IdentityModeOption>[
  IdentityModeOption(identity: FastoryAnonymous(), label: 'anonymous'),
  IdentityModeOption(identity: FastoryFanId(), label: 'fanId'),
  IdentityModeOption(
    identity: FastoryHostToken(kHostTokenJwt),
    label: 'hostToken',
  ),
];

extension DemoLabel on FastoryResolvedIdentity {
  String get demoLabel => fanId == null ? mode.name : '${mode.name} · $fanId';

  bool get isIdentifiedFan => mode != FastoryIdentityMode.anonymous;
}

/// What the SDK answers a game asking for the fan right now (SPEC § 13.8.2), wherever it came from.
///
/// The SDK has no reader for it, deliberately (SPEC § 13.8.6), so the console derives it from the
/// calls it makes and the events it receives, at the points where the SDK sets or drops it.
sealed class DemoStandingAnswer {
  const DemoStandingAnswer();

  String get label;
}

class DemoStandingAnswerNone extends DemoStandingAnswer {
  const DemoStandingAnswerNone();

  @override
  String get label => 'none — answered `unavailable`';
}

/// Set by hand through `setBridgeReply`.
class DemoStandingAnswerToken extends DemoStandingAnswer {
  const DemoStandingAnswerToken(this.token);

  final String token;

  @override
  String get label => 'token=$token';
}

/// Set by the SDK to the session a resolved `fanId` or `hostToken` minted. The SDK never hands that
/// token to the host, so the console names it rather than shows it.
class DemoStandingAnswerFanSession extends DemoStandingAnswer {
  const DemoStandingAnswerFanSession();

  @override
  String get label => 'fan session — set by the SDK';
}

/// The `identify` failures decided before anything is attempted. They leave the identity and the
/// standing answer untouched; every other failure lands the SDK on no identity and drops the answer
/// (SPEC § 2.6.1, § 13.8.6).
const Set<String> kPreflightIdentifyCodes = <String>{
  'not_configured',
  'identify_mode_unavailable',
  'invalid_identity_mode',
  'invalid_host_token',
  'invalid_application_id',
};

/// One line of the activity log. The log is the only place where the ordering of calls, results and
/// events is visible.
class ActivityEntry {
  const ActivityEntry({
    required this.glyph,
    required this.at,
    required this.name,
    required this.detail,
  });

  final String glyph;
  final String at;
  final String name;
  final String detail;
}

/// The last refused call, kept as its machine-readable code — the code is what a host branches on,
/// so it is what the console shows.
class SdkFailure {
  const SdkFailure({required this.call, required this.code});

  final String call;
  final String code;
}

FastoryEnvironment get kEnvironment {
  switch (kEnvironmentName.toLowerCase()) {
    case 'production':
      return FastoryEnvironment.production;
    case 'staging':
      return FastoryEnvironment.staging;
    case 'development':
      return FastoryEnvironment.development;
    // Failing here beats silently running against the wrong platform: a typo would otherwise look
    // like "the key is rejected" hours later. The console reports it as a refused configure()
    // rather than taking the app down.
    default:
      throw ArgumentError.value(
        kEnvironmentName,
        'FASTORY_ENVIRONMENT',
        "must be 'staging', 'production' or 'development'",
      );
  }
}

/// The demo opens both surfaces from its tab bar, so it asks for both to be prepared before
/// their first opening. A host that only opens the games keeps the SDK's default, the hub alone.
const Set<FastorySurface> kPrewarm = <FastorySurface>{
  FastorySurface.hub,
  FastorySurface.membership,
};

/// The example answers `fastory:login-requested` with a dialog and `fastory:logout-requested` with a
/// confirmation, so it declares that it does. The SDK's default is `false`, under which the pages
/// show no sign-in or sign-out entry at all.
const bool kHandlesLoginRequests = true;

/// Posted by a page when a fan taps one of its sign-in entries — only to a host that declared
/// `handlesLoginRequests`, which this example does. Spelled out because the SDK publishes no
/// constant for a bridge type.
const String kLoginRequestedType = 'fastory:login-requested';

/// Posted by a page when a fan taps one of its sign-out entries, under the same declaration.
const String kLogoutRequestedType = 'fastory:logout-requested';

const Duration kSurfaceClosedTimeout = Duration(seconds: 2);

/// The `identify` modes that sign a fan in, as the Identity section plays them. Anonymous is left
/// out: it is not an answer to a fan asking to sign in.
final List<IdentityModeOption> kSignInModes = <IdentityModeOption>[
  for (final IdentityModeOption mode in kIdentityModes)
    if (mode.identity is! FastoryAnonymous) mode,
];

typedef PresentedSurface = ({FastorySurface surface, String? sequenceId});

/// A set as the console shows it, in the order the SDK declares its surfaces.
String prewarmLabel(Set<FastorySurface> surfaces) {
  final List<String> names = <String>[
    for (final FastorySurface surface in FastorySurface.values)
      if (surfaces.contains(surface)) surface.name,
  ];
  return names.isEmpty ? 'none' : names.join(',');
}

// `configure` takes exactly one identifier and rejects both-or-neither, so the key and
// the placeholder slug are alternatives, never a pair. The same `prewarm` goes on both: on the
// slug path the SDK ignores `membership`, since there is no workspace to address the panel by.
FastoryConfig demoConfig({FastoryTheme? theme}) => kPublishableKey.isEmpty
    // ignore: deprecated_member_use
    ? FastoryConfig(
        fanzoneSlug: kPlaceholderFanzoneSlug,
        environment: kEnvironment,
        locale: kLocale.isEmpty ? null : kLocale,
        developmentBaseUrl:
            kDevelopmentBaseUrl.isEmpty ? null : kDevelopmentBaseUrl,
        theme: theme,
        prewarm: kPrewarm,
        handlesLoginRequests: kHandlesLoginRequests,
      )
    : FastoryConfig(
        publishableKey: kPublishableKey,
        environment: kEnvironment,
        locale: kLocale.isEmpty ? null : kLocale,
        developmentBaseUrl:
            kDevelopmentBaseUrl.isEmpty ? null : kDevelopmentBaseUrl,
        theme: theme,
        prewarm: kPrewarm,
        handlesLoginRequests: kHandlesLoginRequests,
      );

String get kIdentifierInUse {
  if (kPublishableKey.isEmpty) return 'fanzoneSlug $kPlaceholderFanzoneSlug';
  final String shown = kPublishableKey.length > 11
      ? kPublishableKey.substring(0, 11)
      : kPublishableKey;
  return 'publishableKey $shown…';
}

void main() {
  runApp(const ExampleApp());
}

class ExampleApp extends StatelessWidget {
  const ExampleApp({super.key});

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'Demo Club',
      debugShowCheckedModeBanner: false,
      theme: ThemeData(
        colorScheme: ColorScheme.fromSeed(
          seedColor: kClubGreen,
          brightness: Brightness.dark,
        ).copyWith(surface: kClubNavy),
        scaffoldBackgroundColor: kClubNavy,
        // Flutter's text engine hands every emoji-capable codepoint to the colour emoji font,
        // whatever its default presentation, so `↩` would render as an emoji tile instead of a
        // text arrow like its three neighbours. The bundled font carries that one glyph as text.
        fontFamilyFallback: const <String>[kGlyphFontFamily],
        useMaterial3: true,
      ),
      home: const HomeScreen(),
    );
  }
}

class HomeScreen extends StatefulWidget {
  const HomeScreen({super.key});

  @override
  State<HomeScreen> createState() => _HomeScreenState();
}

class _HomeScreenState extends State<HomeScreen> {
  // Four destinations and two actions. Games and Members sit between them because that is where a
  // fan looks for them, not because they are screens.
  static const int _gamesIndex = 2;
  static const int _membersIndex = 3;

  int _currentIndex = 0;
  final GlobalKey<SdkConsoleState> _console = GlobalKey<SdkConsoleState>();

  /// Games and Members are actions, not destinations: each surface opens over the current tab and
  /// the selection never moves, so there is no intermediate screen and closing lands back in place.
  /// The calls are routed through the console rather than straight to the SDK, so they reach the
  /// one log a tester reads.
  void _onItemTapped(int index) {
    if (index == _gamesIndex) {
      _console.currentState?.openHub();
      return;
    }
    if (index == _membersIndex) {
      _console.currentState?.openMembership();
      return;
    }
    setState(() => _currentIndex = index);
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      backgroundColor: kClubNavy,
      body: SafeArea(
        bottom: false,
        child: Column(
          children: <Widget>[
            const _ClubHeader(),
            Expanded(
              child: IndexedStack(
                index: _currentIndex,
                children: <Widget>[
                  const _HomeContent(),
                  const _CalendarContent(),
                  // The bar returns before the selection moves, so this slot is never shown; it
                  // exists to keep the indices aligned, and it is themed rather than empty because
                  // a platform whose bar switches first would otherwise flash white.
                  const ColoredBox(color: kClubNavy),
                  // Same reason as the slot above, for the second action.
                  const ColoredBox(color: kClubNavy),
                  SdkConsole(key: _console),
                  const _ProfileContent(),
                ],
              ),
            ),
          ],
        ),
      ),
      bottomNavigationBar: BottomNavigationBar(
        currentIndex: _currentIndex,
        onTap: _onItemTapped,
        type: BottomNavigationBarType.fixed,
        backgroundColor: kClubBar,
        selectedItemColor: kClubGreen,
        unselectedItemColor: Colors.white.withValues(alpha: 0.6),
        items: const <BottomNavigationBarItem>[
          BottomNavigationBarItem(icon: Icon(Icons.home), label: 'Home'),
          BottomNavigationBarItem(
            icon: Icon(Icons.calendar_month),
            label: 'Calendar',
          ),
          BottomNavigationBarItem(
            icon: Icon(Icons.sports_esports),
            label: 'Games',
          ),
          BottomNavigationBarItem(
            icon: Icon(Icons.groups),
            label: 'Members',
          ),
          BottomNavigationBarItem(
            icon: Icon(Icons.terminal),
            label: 'SDK',
          ),
          BottomNavigationBarItem(icon: Icon(Icons.person), label: 'Profile'),
        ],
      ),
    );
  }
}

/// The SDK tab, and the reason the demo exists: every public method has a control here and every
/// piece of state the SDK hands back is on screen, never only in the platform log. Sections keep a
/// fixed order, so a control stays where it was found.
///
/// It owns the SDK interaction as well as the display, so a call, its outcome and its failure all
/// land in the one log a tester reads. A real host app configures once from `main()` instead — see
/// the integration guide.
class SdkConsole extends StatefulWidget {
  const SdkConsole({super.key});

  @override
  SdkConsoleState createState() => SdkConsoleState();
}

/// Public so the club shell can reach [openHub] through a [GlobalKey] — the Games entry has to open
/// the hub through the console, not behind its back.
class SdkConsoleState extends State<SdkConsole> {
  static const int _activityLimit = 25;

  StreamSubscription<FastoryEvent>? _eventsSubscription;
  Timer? _autoCloseTimer;

  final TextEditingController _replyController =
      TextEditingController(text: kSampleFanToken);

  bool _configured = false;
  bool _busy = false;
  bool _autoClose = false;
  FastoryTheme? _theme;
  FastoryResolvedIdentity? _identity;
  DemoStandingAnswer _standingAnswer = const DemoStandingAnswerNone();
  bool _hostTokenProviderSet = false;
  String? _lastMessage;
  SdkFailure? _lastFailure;
  bool _requestDialogShowing = false;
  PresentedSurface? _presented;
  String? _requestedSequenceId;
  final List<ActivityEntry> _activity = <ActivityEntry>[];

  @override
  void initState() {
    super.initState();
    // onError matters as much as the data: an error on the event channel is a failure of a public
    // part of the surface, and without it that failure would surface as an unhandled zone error —
    // invisible in the console, which is the one place a tester looks. Listening comes before
    // configure: an activity reported as the SDK reads its queue back is not sent twice.
    _eventsSubscription = Fastory.events.listen(
      _onEvent,
      onError: (Object error) => _fail('events', _codeOf(error)),
    );
    // Configured through the same path as every control, so a bad FASTORY_ENVIRONMENT shows up in
    // the console instead of killing the app.
    unawaited(_configure(null));
  }

  @override
  void dispose() {
    _autoCloseTimer?.cancel();
    _eventsSubscription?.cancel();
    _replyController.dispose();
    super.dispose();
  }

  void _onEvent(FastoryEvent event) {
    final ({String name, String detail}) described = _describe(event);
    _log(kGlyphEvent, described.name, described.detail);
    if (!mounted) return;
    setState(() {
      switch (event) {
        // The event is the SDK's own account of the resolution, so it — not identify()'s return
        // value — is what the identity line reflects once it arrives.
        case FastoryIdentityResolved(:final mode, :final fanId):
          _identity = FastoryResolvedIdentity(mode, fanId);
        case FastoryBridgeMessage():
          _lastMessage = described.detail;
        case FastoryHubOpened():
          _presented = (surface: FastorySurface.hub, sequenceId: null);
        case FastoryMembershipOpened():
          _presented = (
            surface: FastorySurface.membership,
            sequenceId: _requestedSequenceId,
          );
        case FastoryHubClosed() || FastoryMembershipClosed():
          _presented = null;
        // A surface that did not load lands in Last error with a machine-readable code, which is
        // the whole point of the event: before 0.4.0 a revoked key, an undeclared application
        // identifier and a phone in a tunnel all produced the same native error view and left that
        // section at `none`. It stays logged with the event glyph: `✕` is reserved for a *call or
        // result* that failed.
        case FastorySurfaceLoadFailed(:final surface):
          _lastFailure = SdkFailure(
            call: '${surface.name} load',
            code: _failureCode(event),
          );
        // The SDK dropped the delegated fan on its own: the identity line returns to anonymous and
        // the reason is what the host would branch on to re-identify or stay anonymous.
        case FastoryIdentityRevoked(:final reason, :final code):
          _identity = null;
          _lastFailure = SdkFailure(
            call: 'identity revoked',
            code: code ?? reason.name,
          );
        default:
          break;
      }
    });
    if (event is FastoryIdentityRevoked) {
      _noteStandingAnswerRevoked('identityRevoked', glyph: kGlyphEvent);
    }
    switch (event) {
      case FastoryBridgeMessage(type: kLoginRequestedType):
        unawaited(_answerLoginRequest());
      case FastoryBridgeMessage(type: kLogoutRequestedType):
        unawaited(_answerLogoutRequest());
      default:
        break;
    }
  }

  /// Declaring the capability and not answering would leave every sign-in entry on the page a
  /// control that does nothing.
  Future<void> _answerLoginRequest() => _answerOffTheSurface<IdentityModeOption>(
        dialogName: 'sign-in dialog',
        dialog: const _LoginRequestDialog(),
        onAnswer: _identify,
      );

  /// Asks before signing anyone out: on Android any frame of a page can post this type without a
  /// fan's tap (SPEC § 13.7), so a host calling `logout()` on receipt would let a page sign the fan
  /// out behind their back. Only confirming calls it.
  Future<void> _answerLogoutRequest() => _answerOffTheSurface<bool>(
        dialogName: 'sign-out dialog',
        dialog: const _LogoutRequestDialog(),
        onAnswer: (bool _) => _logout(),
      );

  /// A Flutter dialog draws under the surfaces the SDK presents natively, so the surface is closed
  /// first, then reopened where the fan was once the dialog is answered — whatever the answer, so
  /// Cancel brings the fan back as they were.
  Future<void> _answerOffTheSurface<T>({
    required String dialogName,
    required Widget dialog,
    required Future<void> Function(T answer) onAnswer,
  }) async {
    // A second request while a dialog is up has nothing new to ask.
    if (_requestDialogShowing || !mounted) return;
    _requestDialogShowing = true;
    final PresentedSurface? origin = _presented;
    final T? answer;
    try {
      final Future<void> leftScreen = origin == null
          ? Future<void>.value()
          : Fastory.events
              .firstWhere(
                (FastoryEvent event) =>
                    event is FastoryHubClosed ||
                    event is FastoryMembershipClosed,
              )
              .then<void>((_) {}, onError: (Object _) {});
      await _call('close', 'before the $dialogName', Fastory.close);
      await leftScreen.timeout(kSurfaceClosedTimeout, onTimeout: () {});
      if (!mounted) return;
      answer = await showDialog<T>(
        context: context,
        builder: (BuildContext context) => dialog,
      );
    } finally {
      _requestDialogShowing = false;
    }
    if (!mounted) return;
    if (answer != null) await onAnswer(answer);
    if (origin != null) await _reopen(origin);
  }

  Future<void> _reopen(PresentedSurface origin) =>
      origin.surface == FastorySurface.membership
          ? _openMembership(origin.sequenceId)
          : _openHub();

  /// The API's own code when there is one, the reason otherwise. Both are machine-readable, which
  /// is what Last error carries — never a sentence.
  static String _failureCode(FastorySurfaceLoadFailed event) =>
      event.code ?? event.reason.name;

  /// Exhaustive on purpose, with no `default:`. `FastoryEvent` is sealed, so a release that adds an
  /// event stops this file from compiling — the demo noticing before a human has to.
  static ({String name, String detail}) _describe(FastoryEvent event) {
    return switch (event) {
      FastoryHubOpened(:final fanzoneSlug) => (
          name: 'hubOpened',
          detail: 'fanzone: $fanzoneSlug',
        ),
      FastoryHubClosed() => (name: 'hubClosed', detail: '—'),
      FastoryMembershipOpened() => (name: 'membershipOpened', detail: '—'),
      FastoryMembershipClosed() => (name: 'membershipClosed', detail: '—'),
      FastoryGameOpened(:final slug) => (name: 'gameOpened', detail: 'slug: $slug'),
      FastoryGameClosed() => (name: 'gameClosed', detail: '—'),
      FastoryExternalLink(:final url) => (name: 'externalLink', detail: url),
      FastoryBridgeMessage(:final type, :final payload) => (
          name: 'bridgeMessage',
          detail: '$type $payload',
        ),
      FastoryIdentityResolved(:final mode, :final fanId) => (
          name: 'identityResolved',
          detail: 'mode: ${mode.name} · fanId: ${fanId ?? '—'}',
        ),
      FastorySurfaceLoadFailed(
        :final surface,
        :final reason,
        :final code,
        :final statusCode
      ) =>
        (
          name: 'surfaceLoadFailed',
          detail: <String>[
            'surface=${surface.name}',
            'reason=${reason.name}',
            if (code != null) 'code=$code',
            if (statusCode != null) 'status=$statusCode',
          ].join(' · '),
        ),
      FastoryIdentityRevoked(:final reason, :final code) => (
          name: 'identityRevoked',
          detail: 'reason=${reason.name}${code != null ? ' · code=$code' : ''}',
        ),
      FastoryActivityNotCredited(:final activityType, :final reason, :final code) => (
          name: 'activityNotCredited',
          detail: 'activityType=$activityType · reason=${reason.wireValue}'
              '${code != null ? ' · code=$code' : ''}',
        ),
    };
  }

  void _log(String glyph, String name, String detail) {
    debugPrint('fastory demo $glyph $name — $detail');
    if (!mounted) return;
    setState(() {
      _activity.insert(
        0,
        ActivityEntry(glyph: glyph, at: _stamp(), name: name, detail: detail),
      );
      if (_activity.length > _activityLimit) _activity.removeLast();
    });
  }

  static String _stamp() {
    final DateTime now = DateTime.now();
    String two(int value) => value.toString().padLeft(2, '0');
    return '${two(now.hour)}:${two(now.minute)}:${two(now.second)}'
        '.${now.millisecond.toString().padLeft(3, '0')}';
  }

  /// Every SDK call goes through here: a refused call answers a code the console has to show, and
  /// an unguarded rejection would take the demo down with it. Returns whether the call went
  /// through, so no line on screen states an intent the SDK rejected.
  Future<bool> _call(
    String name,
    String detail,
    Future<void> Function() action, {
    String Function()? result,
  }) async {
    _log(kGlyphCall, name, detail);
    setState(() => _busy = true);
    try {
      await action();
      _log(kGlyphResult, name, result?.call() ?? 'ok');
      return true;
    } catch (error) {
      _fail(name, _codeOf(error));
    } finally {
      if (mounted) setState(() => _busy = false);
    }
    return false;
  }

  /// The machine-readable code the console shows. A `PlatformException` carries one; nothing else
  /// does, so the type name stands in — a `MissingPluginException` on an unsupported platform has to
  /// be readable too, and catching only the typed cases let everything else escape into an
  /// unawaited future and take the demo down.
  static String _codeOf(Object error) => switch (error) {
        PlatformException(:final String code) => code,
        // configure() validates in Dart before the platform channel, so its rejections carry no
        // platform code.
        ArgumentError() => 'argument_error',
        _ => error.runtimeType.toString(),
      };

  void _fail(String name, String code) {
    _log(kGlyphFailure, name, 'code: $code');
    if (mounted) {
      setState(() => _lastFailure = SdkFailure(call: name, code: code));
    }
  }

  Future<void> _configure(FastoryTheme? theme) async {
    final bool wasConfigured = _configured;
    final FastoryTheme? previousTheme = _theme;
    final bool ok = await _call(
      'configure',
      'theme: ${theme?.name ?? 'none'} · $kIdentifierInUse · prewarm: ${prewarmLabel(kPrewarm)}'
          ' · handlesLoginRequests: $kHandlesLoginRequests',
      () => Fastory.configure(demoConfig(theme: theme)),
    );
    if (!mounted) return;
    setState(() {
      _configured = _configured || ok;
      if (ok) _theme = theme;
    });
    // A configure that replaces the configuration revokes the standing bridge answer
    // (SPEC § 13.8.6) — including a plain theme switch, which is the only thing that differs
    // between two of this demo's configurations, and is why the console says so on screen rather
    // than leaving the developer to notice the game went anonymous.
    if (ok && wasConfigured && previousTheme != theme) {
      // Switching the theme is the console's way to reach this path: it is a different
      // configuration, so the SDK drops what the previous one produced (SPEC § 2.1).
      _log(
        kGlyphResult,
        'configure',
        'configuration replaced — warm hub discarded, the next openGames() is a cold open',
      );
      setState(() => _identity = null);
      _noteStandingAnswerRevoked('configure');
    }
  }

  void openHub() => unawaited(_openHub());

  Future<void> _openHub() async {
    final bool ok = await _call(
      'openGames',
      'hub over the current tab',
      Fastory.openGames,
    );
    if (!ok || !_autoClose) return;
    _log(kGlyphCall, 'close', 'scheduled in ${kAutoCloseDelay.inSeconds} s');
    _autoCloseTimer?.cancel();
    _autoCloseTimer = Timer(kAutoCloseDelay, () {
      unawaited(_call('close', 'from the console', Fastory.close));
    });
  }

  void openMembership({String? sequenceId}) =>
      unawaited(_openMembership(sequenceId));

  Future<void> _openMembership(String? sequenceId) async {
    _requestedSequenceId = sequenceId;
    await _call(
      'openMembership',
      sequenceId == null
          ? 'panel over the current tab'
          : 'panel over the current tab · sequenceId: $sequenceId',
      () => Fastory.openMembership(sequenceId: sequenceId),
    );
  }

  Future<void> _identify(IdentityModeOption mode) async {
    final FastoryResolvedIdentity? before = _identity;
    FastoryResolvedIdentity? resolved;
    String? refusedCode;
    final bool ok = await _call(
      'identify',
      'mode: ${mode.label}',
      () async {
        try {
          resolved = await Fastory.identify(mode.identity);
        } on PlatformException catch (error) {
          refusedCode = error.code;
          rethrow;
        }
      },
      result: () => 'resolved ${resolved?.demoLabel ?? '—'}',
    );
    final FastoryResolvedIdentity? landed = resolved;
    if (ok && landed != null) {
      if (mounted) setState(() => _identity = landed);
      _noteStandingAnswerAfterResolving(landed, before);
      return;
    }
    // A resolution failure lands the SDK on no identity and drops the standing answer; a pre-flight
    // refusal leaves both as they were (SPEC § 2.6.1, § 13.8.6).
    final String? code = refusedCode;
    if (code != null && !kPreflightIdentifyCodes.contains(code)) {
      if (mounted) setState(() => _identity = null);
      _noteStandingAnswerRevoked('identify');
    }
  }

  Future<void> _logout() async {
    final bool ok = await _call('logout', 'Fastory session only', Fastory.logout);
    if (ok && mounted) setState(() => _identity = null);
    if (ok) _noteStandingAnswerRevoked('logout');
  }

  /// Registers — or clears — the host-token provider the SDK calls back for a fresh assertion when a
  /// delegated session needs renewing. A real host returns a freshly minted JWT; the demo returns its
  /// sample one, or null to prove the "no provider" path lapses to anonymous.
  Future<void> _setHostTokenProvider(bool enabled) async {
    final bool ok = await _call(
      'setHostTokenProvider',
      enabled ? 'provider returning a fresh JWT' : 'cleared',
      () => Fastory.setHostTokenProvider(
        enabled ? () async => kHostTokenJwt : null,
      ),
    );
    if (ok && mounted) setState(() => _hostTokenProviderSet = enabled);
  }

  /// Registers a provider that answers it cannot get a token right now, as a host offline does: the
  /// SDK keeps the fan identified with their activities, and asks again later.
  Future<void> _setHostTokenResultProvider() async {
    final bool ok = await _call(
      'setHostTokenResultProvider',
      'provider answering unavailable',
      () => Fastory.setHostTokenResultProvider(
        () async => const FastoryHostTokenResult.unavailable(),
      ),
    );
    if (ok && mounted) setState(() => _hostTokenProviderSet = true);
  }

  /// Declares the sample activity for the identified fan. The call returns at once, network or
  /// not; an activity that earns no star comes back later as an activityNotCredited event.
  Future<void> _trackActivity() async {
    await _call(
      'trackActivity',
      '$kSampleActivityType · $kSampleActivityMetadata',
      () => Fastory.trackActivity(kSampleActivityType, metadata: kSampleActivityMetadata),
    );
  }

  /// A resolved `fanId` or `hostToken` sets the answer to the session it minted — over a hand-set
  /// value, and for the same fan again too. A resolved `anonymous` drops it when it replaces an
  /// identified fan, and leaves it alone otherwise: from no identity there is no previous fan for it
  /// to have belonged to (SPEC § 13.8.6). Driven by the call's result rather than by
  /// `FastoryIdentityResolved`, which a same-fan `identify` does not emit.
  void _noteStandingAnswerAfterResolving(
    FastoryResolvedIdentity resolved,
    FastoryResolvedIdentity? before,
  ) {
    if (!resolved.isIdentifiedFan) {
      if (before?.isIdentifiedFan ?? false) _noteStandingAnswerRevoked('identify');
      return;
    }
    if (_standingAnswer is! DemoStandingAnswerFanSession) {
      _log(
        kGlyphResult,
        'identify',
        "standing bridge answer set by the SDK — the fan's session (SPEC § 13.8.6)",
      );
      if (mounted) {
        setState(() => _standingAnswer = const DemoStandingAnswerFanSession());
      }
    } else if (before != resolved) {
      _log(
        kGlyphResult,
        'identify',
        "standing bridge answer replaced by the SDK — the new fan's session (SPEC § 13.8.6)",
      );
    }
  }

  /// The SDK dropped the standing answer, so the console stops claiming it has one.
  ///
  /// Mirrored rather than read back: there is no accessor for the standing answer and there is
  /// deliberately none (SPEC § 13.8.6). Logged under whatever caused it — the call that made the SDK
  /// drop it, or `identityRevoked`, the one drop no call of the host's preceded.
  void _noteStandingAnswerRevoked(String cause, {String glyph = kGlyphResult}) {
    if (_standingAnswer is DemoStandingAnswerNone) return;
    _log(
      glyph,
      cause,
      'standing bridge answer revoked (SPEC § 13.8.6) — the next request is answered `unavailable`',
    );
    if (mounted) {
      setState(() => _standingAnswer = const DemoStandingAnswerNone());
    }
  }

  /// An empty token is not an absent one: the web would be served it as an answer, where an unset
  /// type is answered `unavailable`. Refused here, before the SDK is asked anything.
  Future<void> _setUserToken() async {
    final String token = _replyController.text.trim();
    if (token.isEmpty) {
      _fail('setBridgeReply', 'empty_token');
      return;
    }
    await _setBridgeReply(token);
  }

  Future<void> _setBridgeReply(String? token) async {
    final String type = FastoryBridgeRequestType.userToken.wireValue;
    final bool ok = await _call(
      'setBridgeReply',
      token == null
          ? '$type cleared — next request answered `unavailable`'
          : '$type → { token=$token }',
      () => Fastory.setBridgeReply(
        FastoryBridgeRequestType.userToken,
        token == null ? null : <String, Object?>{'token': token},
      ),
    );
    if (ok && mounted) {
      setState(
        () => _standingAnswer = token == null
            ? const DemoStandingAnswerNone()
            : DemoStandingAnswerToken(token),
      );
    }
  }

  @override
  Widget build(BuildContext context) {
    return ListView(
      padding: const EdgeInsets.fromLTRB(16, 0, 16, 24),
      children: <Widget>[
        _ConsoleSection(
          title: 'Runtime',
          children: <Widget>[
            const _ConsoleRow(label: 'sdk version', value: kDeclaredSdkVersion),
            const _ConsoleRow(label: 'environment', value: kEnvironmentName),
            _ConsoleRow(label: 'identifier', value: kIdentifierInUse),
            _ConsoleRow(label: 'locale', value: kLocale.isEmpty ? '—' : kLocale),
            _ConsoleRow(label: 'prewarm', value: prewarmLabel(kPrewarm)),
            const _ConsoleRow(
              label: 'handles login requests',
              value: kHandlesLoginRequests ? 'yes' : 'no',
            ),
            _ConsoleRow(label: 'configured', value: _configured ? 'yes' : 'no'),
            const _ActionRow(
              children: <Widget>[
                // Present and disabled with the reason on screen: an absent control reads as an
                // oversight, a disabled one reads as a decision.
                _ConsoleButton(label: 'configure() off the main thread', onPressed: null),
              ],
            ),
            const _Hint(
              'SPEC § 2.7 is a contract with the native cores, and there is no Dart side to it: a '
              'platform-channel call already arrives on the platform thread, and Dart has no host '
              'thread to call from. On a native host the same control is live.',
            ),
            const _Hint(
              'The example declares handlesLoginRequests and answers fastory:login-requested and '
              'fastory:logout-requested by closing the surface, showing a dialog, then reopening '
              "it; the SDK's default is false, under which the pages show no sign-in or sign-out "
              'entry at all.',
            ),
          ],
        ),
        _ConsoleSection(
          title: 'Hub',
          children: <Widget>[
            _ActionRow(
              children: <Widget>[
                _ConsoleButton(label: 'openGames()', onPressed: _busy ? null : openHub),
                _ConsoleButton(
                  label: 'close()',
                  onPressed: _busy
                      ? null
                      : () => unawaited(
                            _call('close', 'from the console', Fastory.close),
                          ),
                ),
              ],
            ),
            _Toggle(
              label: 'close() ${kAutoCloseDelay.inSeconds} s after openGames()',
              value: _autoClose,
              onChanged: (bool armed) => setState(() => _autoClose = armed),
            ),
            const _Hint(
              'The hub covers the screen, so close() is only observable when it is armed before '
              'opening. hubOpened fires on every opening whose page loaded, pre-warmed or not; '
              'one that does not load sends surfaceLoadFailed instead, and no hubClosed after it '
              '(SPEC § 9.1).',
            ),
          ],
        ),
        _ConsoleSection(
          title: 'Membership',
          children: <Widget>[
            _ConsoleRow(
              label: 'sequence',
              value: kMembershipSequenceId.isEmpty
                  ? 'none — set FASTORY_MEMBERSHIP_SEQUENCE_ID'
                  : kMembershipSequenceId,
            ),
            _ActionRow(
              children: <Widget>[
                _ConsoleButton(
                  label: 'openMembership()',
                  onPressed: _busy ? null : openMembership,
                ),
                _ConsoleButton(
                  // The reason is on the label rather than only in the hint below: a control that
                  // does nothing and says nothing reads as a broken demo.
                  label: kMembershipSequenceId.isEmpty
                      ? 'openMembership(sequenceId) · none configured'
                      : 'openMembership(sequenceId)',
                  onPressed: _busy || kMembershipSequenceId.isEmpty
                      ? null
                      : () => openMembership(sequenceId: kMembershipSequenceId),
                ),
              ],
            ),
            const _Hint(
              'The first control is the same call the Members entry makes, on the panel default '
              'screen. The second opens one of the workspace sequences by name, taking the '
              'identifier from fastory.local.json — there is nothing to type on screen, and with no '
              'identifier configured it is disabled rather than sending a blank one. Both need a '
              'publishable key: without one, this demo runs on the placeholder fanzone slug and the '
              'call refuses with publishable_key_required. The demo puts the panel in prewarm '
              '(Runtime above), so the bare opening is prepared from launch; the SDK default '
              'prepares the hub alone. One surface at a time — asking while the '
              'hub is up does nothing — and close() in the Hub section dismisses whichever one is '
              'showing.',
            ),
          ],
        ),
        _ConsoleSection(
          title: 'Appearance',
          children: <Widget>[
            _ConsoleRow(label: 'theme hint', value: _theme?.name ?? 'none'),
            _ActionRow(
              children: <Widget>[
                for (final FastoryTheme? option in <FastoryTheme?>[
                  null,
                  FastoryTheme.light,
                  FastoryTheme.dark,
                ])
                  _ConsoleButton(
                    label: option?.name ?? 'none',
                    selected: _theme == option,
                    onPressed:
                        _busy ? null : () => unawaited(_configure(option)),
                  ),
              ],
            ),
            const _Hint(
              'Forwarded as a `theme` query parameter and inert until the web reads it. Picking '
              'one re-runs configure() in full, so it is a real call and not a stored preference '
              '— and since the configuration differs, it also drops the warm hub and revokes the '
              'standing bridge answer (SPEC § 2.1, § 13.8.6). The activity log shows both.',
            ),
          ],
        ),
        _ConsoleSection(
          title: 'Identity',
          children: <Widget>[
            _ConsoleRow(
              label: 'resolved',
              value: _identity == null
                  ? 'none'
                  : '${_identity!.mode.name} · fanId: ${_identity!.fanId ?? '—'}',
            ),
            _ActionRow(
              children: <Widget>[
                for (final IdentityModeOption mode in kIdentityModes)
                  _ConsoleButton(
                    label: mode.label,
                    onPressed: _busy ? null : () => unawaited(_identify(mode)),
                  ),
                _ConsoleButton(
                  label: 'logout()',
                  onPressed: _busy ? null : () => unawaited(_logout()),
                ),
                _ConsoleButton(
                  label: _hostTokenProviderSet
                      ? 'clear setHostTokenProvider()'
                      : 'setHostTokenProvider()',
                  onPressed: _busy
                      ? null
                      : () => unawaited(
                            _setHostTokenProvider(!_hostTokenProviderSet),
                          ),
                ),
                _ConsoleButton(
                  label: 'setHostTokenResultProvider()',
                  onPressed: _busy ? null : () => unawaited(_setHostTokenResultProvider()),
                ),
                _ConsoleButton(
                  label: 'trackActivity()',
                  onPressed: _busy ? null : () => unawaited(_trackActivity()),
                ),
              ],
            ),
            _ConsoleRow(
              label: 'host-token provider',
              value: _hostTokenProviderSet ? 'registered' : 'none',
            ),
            const _Hint(
              'fanId opens the Fastory login in the system browser and comes back resolved, or '
              'with login_cancelled. hostToken sends a sample assertion signed by nobody, so the '
              'exchange refuses it with identify_rejected. Both need a publishable key: on the '
              'placeholder slug they answer identify_mode_unavailable. setHostTokenProvider registers the closure the SDK calls back to renew a delegated '
              'session; a FastoryIdentityRevoked event returns the fan to anonymous when it cannot. '
              'setHostTokenResultProvider registers one answering unavailable, as a host offline '
              'would: the fan stays identified, and the SDK asks again later. '
              'trackActivity() declares a sample activity, $kSampleActivityType, for the identified '
              'fan, and answers fan_not_identified when there is none; the SDK keeps it on the device '
              'until it can be sent, and one that earns no star comes back as a '
              'FastoryActivityNotCredited event with its reason.',
            ),
          ],
        ),
        _ConsoleSection(
          title: 'Bridge reply',
          children: <Widget>[
            _ConsoleRow(
              label: 'standing answer',
              value: _standingAnswer.label,
            ),
            _ConsoleField(
              controller: _replyController,
              label: '${FastoryBridgeRequestType.userToken.wireValue} token',
            ),
            _ActionRow(
              children: <Widget>[
                _ConsoleButton(
                  label: 'setBridgeReply()',
                  onPressed: _busy ? null : () => unawaited(_setUserToken()),
                ),
                _ConsoleButton(
                  label: 'clear',
                  onPressed:
                      _busy ? null : () => unawaited(_setBridgeReply(null)),
                ),
              ],
            ),
            const _Hint(
              'What the SDK answers a game asking for the fan right now. A resolved fanId or '
              "hostToken sets it to the fan's session, a token the SDK never hands the host, so it "
              'is named here rather than shown; logout(), a change of fan, an identify that fails '
              'past its pre-flight checks, identityRevoked and a replacing configure drop it. A fan '
              'restored at launch is not visible from Dart: this row cannot show the session the SDK '
              'sets for them, nor that an anonymous identify signing them out drops a value set '
              'here. You can also set or clear it here by hand, but while a fan is signed in, the '
              "SDK's next renewal of their session puts the session back, unannounced. Set it "
              'before opening the hub: the game asks while it boots, so a later answer misses that '
              'session.',
            ),
          ],
        ),
        _ConsoleSection(
          title: 'Last message',
          children: <Widget>[
            _ConsoleRow(
              label: 'from web',
              value: _lastMessage ?? 'nothing received yet',
            ),
            const _Hint(
              'A sign-in entry tapped on a page posts fastory:login-requested, which lands here. A '
              'Flutter dialog would draw under the hub or the panel, so the example closes the '
              'surface, shows the sign-in dialog, then reopens the hub, or the panel on the same '
              'sequence — signed in after a mode, as it was after Cancel. A sign-out entry posts '
              'fastory:logout-requested, answered the same way with a confirmation: only Sign out '
              'calls logout(), so the hub reopens signed out; Cancel leaves the fan signed in.',
            ),
          ],
        ),
        _ConsoleSection(
          title: 'Last error',
          children: <Widget>[
            _ConsoleRow(
              label: 'code',
              value: _lastFailure?.code ?? 'none',
              tone: _lastFailure == null ? null : kClubRed,
            ),
            _ConsoleRow(label: 'call', value: _lastFailure?.call ?? '—'),
          ],
        ),
        _ConsoleSection(
          title: 'Activity',
          children: <Widget>[
            if (_activity.isEmpty)
              const _ConsoleRow(label: 'log', value: 'nothing yet')
            else
              for (final ActivityEntry entry in _activity)
                _ConsoleRow(
                  label: '${entry.at} ${entry.glyph}',
                  value: '${entry.name} — ${entry.detail}',
                  tone: entry.glyph == kGlyphFailure ? kClubRed : null,
                  labelWidth: 128,
                ),
            const _Hint(
              '$kGlyphCall call · $kGlyphResult result · $kGlyphEvent event · '
              '$kGlyphFailure failure',
            ),
          ],
        ),
      ],
    );
  }
}

// Title plus the platform badge, which names the platform this build is running on.
class _ClubHeader extends StatelessWidget {
  const _ClubHeader();

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.only(left: 20, right: 20, top: 8, bottom: 16),
      child: Row(
        children: <Widget>[
          const Text(
            'Demo Club',
            style: TextStyle(
              fontSize: 22,
              fontWeight: FontWeight.bold,
              color: Colors.white,
            ),
          ),
          const Spacer(),
          Container(
            padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 5),
            decoration: BoxDecoration(
              color: kClubGreen.withValues(alpha: 0.15),
              borderRadius: BorderRadius.circular(50),
            ),
            child: const Text(
              kClubPlatform,
              style: TextStyle(
                fontSize: 11,
                fontWeight: FontWeight.w600,
                color: kClubGreen,
              ),
            ),
          ),
        ],
      ),
    );
  }
}

class _HomeContent extends StatelessWidget {
  const _HomeContent();

  @override
  Widget build(BuildContext context) {
    return _CenteredScreen(
      icon: Icons.sports_soccer,
      iconColor: kClubGreen,
      iconSize: 64,
      title: 'Welcome to the club',
      subtitle: 'News, matches and fan games in one place.',
    );
  }
}

class _ProfileContent extends StatelessWidget {
  const _ProfileContent();

  @override
  Widget build(BuildContext context) {
    return _CenteredScreen(
      icon: Icons.account_circle,
      iconColor: Colors.white.withValues(alpha: 0.85),
      iconSize: 72,
      title: 'Guest fan',
      subtitle: 'Season member since 2024',
    );
  }
}

class _CenteredScreen extends StatelessWidget {
  const _CenteredScreen({
    required this.icon,
    required this.iconColor,
    required this.iconSize,
    required this.title,
    required this.subtitle,
  });

  final IconData icon;
  final Color iconColor;
  final double iconSize;
  final String title;
  final String subtitle;

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.symmetric(horizontal: 24),
      child: Column(
        mainAxisAlignment: MainAxisAlignment.center,
        children: <Widget>[
          Icon(icon, size: iconSize, color: iconColor),
          const SizedBox(height: 16),
          Text(
            title,
            style: const TextStyle(
              fontSize: 20,
              fontWeight: FontWeight.bold,
              color: Colors.white,
            ),
          ),
          const SizedBox(height: 8),
          Text(
            subtitle,
            textAlign: TextAlign.center,
            style: TextStyle(color: Colors.white.withValues(alpha: 0.7)),
          ),
        ],
      ),
    );
  }
}

class _CalendarContent extends StatelessWidget {
  const _CalendarContent();

  static const List<(String, String)> _fixtures = <(String, String)>[
    ('Demo FC — Rivertown', 'Sat 21:00'),
    ('Northside — Demo FC', 'Wed 19:45'),
    ('Demo FC — Old Harbour', 'Sun 17:30'),
  ];

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.symmetric(horizontal: 16),
      child: Column(
        children: <Widget>[
          for (final (String fixture, String time) in _fixtures)
            Container(
              margin: const EdgeInsets.only(bottom: 12),
              padding: const EdgeInsets.all(16),
              decoration: BoxDecoration(
                color: Colors.white.withValues(alpha: 0.08),
                borderRadius: BorderRadius.circular(12),
              ),
              child: Row(
                children: <Widget>[
                  Text(
                    fixture,
                    style: const TextStyle(color: Colors.white),
                  ),
                  const Spacer(),
                  Text(time, style: const TextStyle(color: kClubGreen)),
                ],
              ),
            ),
        ],
      ),
    );
  }
}

/// The example's answer to `fastory:login-requested`: the `identify` modes that sign a fan in, as
/// the Identity section plays them, plus Cancel, which signs nobody in. Pops the chosen mode, or
/// null.
class _LoginRequestDialog extends StatelessWidget {
  const _LoginRequestDialog();

  @override
  Widget build(BuildContext context) {
    return AlertDialog(
      title: const Text('Sign the fan in'),
      content: const Text('A page asked the app to sign the fan in. identify() with:'),
      actions: <Widget>[
        for (final IdentityModeOption mode in kSignInModes)
          TextButton(
            onPressed: () => Navigator.of(context).pop(mode),
            child: Text(mode.label),
          ),
        TextButton(
          onPressed: () => Navigator.of(context).pop(),
          child: const Text('Cancel'),
        ),
      ],
    );
  }
}

/// The example's answer to `fastory:logout-requested`: a confirmation, never the sign-out itself.
/// Pops `true` on Sign out, which calls `logout()` as the Identity section does, or null on Cancel,
/// which leaves the fan signed in.
class _LogoutRequestDialog extends StatelessWidget {
  const _LogoutRequestDialog();

  @override
  Widget build(BuildContext context) {
    return AlertDialog(
      title: const Text('Sign the fan out'),
      content: const Text('A page asked the app to sign the fan out. Call logout()?'),
      actions: <Widget>[
        TextButton(
          onPressed: () => Navigator.of(context).pop(true),
          child: const Text('Sign out'),
        ),
        TextButton(
          onPressed: () => Navigator.of(context).pop(),
          child: const Text('Cancel'),
        ),
      ],
    );
  }
}

class _ConsoleSection extends StatelessWidget {
  const _ConsoleSection({required this.title, required this.children});

  final String title;
  final List<Widget> children;

  @override
  Widget build(BuildContext context) {
    return Container(
      margin: const EdgeInsets.only(bottom: 12),
      padding: const EdgeInsets.all(14),
      decoration: BoxDecoration(
        color: Colors.white.withValues(alpha: 0.08),
        borderRadius: BorderRadius.circular(12),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: <Widget>[
          Text(
            title,
            style: const TextStyle(
              color: kClubGreen,
              fontWeight: FontWeight.w700,
              fontSize: 13,
              letterSpacing: 0.4,
            ),
          ),
          const SizedBox(height: 8),
          ...children,
        ],
      ),
    );
  }
}

class _ConsoleRow extends StatelessWidget {
  const _ConsoleRow({
    required this.label,
    required this.value,
    this.tone,
    this.labelWidth = 96,
  });

  final String label;
  final String value;
  final Color? tone;
  final double labelWidth;

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.only(bottom: 6),
      child: Row(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: <Widget>[
          SizedBox(
            width: labelWidth,
            child: Text(
              label,
              style: TextStyle(
                color: Colors.white.withValues(alpha: 0.5),
                fontSize: 12,
              ),
            ),
          ),
          Expanded(
            child: Text(
              value,
              style: TextStyle(
                color: tone ?? Colors.white,
                fontSize: 12,
                fontFamily: 'monospace',
              ),
            ),
          ),
        ],
      ),
    );
  }
}

class _ActionRow extends StatelessWidget {
  const _ActionRow({required this.children});

  final List<Widget> children;

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 4),
      child: Wrap(spacing: 8, runSpacing: 8, children: children),
    );
  }
}

class _ConsoleButton extends StatelessWidget {
  const _ConsoleButton({
    required this.label,
    required this.onPressed,
    this.selected = false,
  });

  final String label;
  final VoidCallback? onPressed;
  final bool selected;

  @override
  Widget build(BuildContext context) {
    return TextButton(
      onPressed: onPressed,
      style: TextButton.styleFrom(
        backgroundColor:
            selected ? kClubGreen : Colors.white.withValues(alpha: 0.10),
        foregroundColor: selected ? kClubBar : Colors.white,
        disabledForegroundColor: Colors.white.withValues(alpha: 0.35),
        padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 4),
        minimumSize: const Size(0, 34),
        textStyle: const TextStyle(fontSize: 12, fontWeight: FontWeight.w600),
      ),
      child: Text(label),
    );
  }
}

class _Toggle extends StatelessWidget {
  const _Toggle({
    required this.label,
    required this.value,
    required this.onChanged,
  });

  final String label;
  final bool value;
  final ValueChanged<bool> onChanged;

  @override
  Widget build(BuildContext context) {
    return Row(
      children: <Widget>[
        Expanded(
          child: Text(
            label,
            style: TextStyle(
              color: Colors.white.withValues(alpha: 0.7),
              fontSize: 12,
            ),
          ),
        ),
        Switch(
          value: value,
          onChanged: onChanged,
          activeTrackColor: kClubGreen,
        ),
      ],
    );
  }
}

class _ConsoleField extends StatelessWidget {
  const _ConsoleField({required this.controller, required this.label});

  final TextEditingController controller;
  final String label;

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.only(top: 4, bottom: 2),
      child: TextField(
        controller: controller,
        style: const TextStyle(
          color: Colors.white,
          fontSize: 12,
          fontFamily: 'monospace',
        ),
        decoration: InputDecoration(
          labelText: label,
          labelStyle: TextStyle(
            color: Colors.white.withValues(alpha: 0.5),
            fontSize: 12,
          ),
          isDense: true,
          enabledBorder: UnderlineInputBorder(
            borderSide: BorderSide(color: Colors.white.withValues(alpha: 0.2)),
          ),
          focusedBorder: const UnderlineInputBorder(
            borderSide: BorderSide(color: kClubGreen),
          ),
        ),
      ),
    );
  }
}

class _Hint extends StatelessWidget {
  const _Hint(this.text);

  final String text;

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.only(top: 6),
      child: Text(
        text,
        style: TextStyle(
          color: Colors.white.withValues(alpha: 0.45),
          fontSize: 11,
          height: 1.35,
        ),
      ),
    );
  }
}
