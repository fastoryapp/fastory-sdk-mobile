package com.fastory.sdk

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.MutableContextWrapper
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import java.lang.ref.WeakReference
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

public interface FastoryEventsListener {
    public fun onHubOpened(fanzoneSlug: String) {}
    public fun onHubClosed() {}
    public fun onGameOpened(slug: String) {}
    public fun onGameClosed() {}
    public fun onExternalLink(url: String) {}

    /**
     * A bridge message the web surface posted through the versioned envelope (SPEC §13). Only types
     * in the SDK's registry reach here; everything else is dropped.
     *
     * `fastory:login-requested` (empty payload) means a fan tapped a sign-in entry on a page. It is
     * posted only when [FastoryConfig.handlesLoginRequests] is declared: sign the fan in your own
     * way, then call [Fastory.identify], and the hub or panel on screen reloads signed in. Any
     * frame of a page can post it, so never treat it as proof of who tapped: offer a sign-in, never
     * grant one.
     *
     * `fastory:logout-requested` (empty payload) means a fan tapped a sign-out entry on a page, under
     * the same declaration. The SDK signs nobody out on it: ask the fan to confirm, then call
     * [Fastory.logout]. Never sign the fan out on receipt — any frame of a page can post it too, so
     * it is a request, not proof that the fan tapped.
     */
    public fun onBridgeMessage(type: String, payload: Map<String, Any?>) {}

    public fun onIdentityResolved(identity: FastoryResolvedIdentity) {}

    /**
     * The SDK dropped a delegated identity **on its own** (SPEC § 5.3): a session that expired with
     * no way to renew, or a background re-exchange the API refused. The fan is now anonymous. The
     * host learns why through [FastoryIdentityRevocation.reason] so it can re-`identify` with a fresh
     * token or let the fan continue anonymously — never a blank panel. A host-driven `logout()` is
     * not a revocation and never fires this.
     */
    public fun onIdentityRevoked(revocation: FastoryIdentityRevocation) {}

    /**
     * The membership panel is presented on a page that loaded (SPEC § 5.3). It carries nothing: the
     * panel opens the one page the workspace's publishable key resolves, so there is no identifier
     * the host could not already know.
     */
    public fun onMembershipOpened() {}

    /**
     * The membership panel is dismissed. Owed exactly once per panel that opened, and never for one
     * whose page did not load (SPEC § 9.1).
     */
    public fun onMembershipClosed() {}

    /**
     * A surface that did not load (SPEC § 9.1). The host is the only party that can decide what to
     * do about it — log it, alert its team, offer the fan something else — so the SDK reports and
     * never retries on its own.
     */
    public fun onSurfaceLoadFailed(failure: FastoryLoadFailure) {}

    /** An activity declared with [Fastory.trackActivity] left the queue without a star (SPEC § 14.4). */
    public fun onActivityNotCredited(notCredited: FastoryActivityNotCredited) {}
}

/**
 * Hands the SDK a fresh host assertion when it needs to renew a delegated session. Registered with
 * [Fastory.setHostTokenProvider], called on the main thread, and answered through `completion` — with
 * a new JWT, or null when the host no longer signs the fan in (the session then lapses to anonymous).
 * Asynchronous on purpose: fetching a token may itself be a round trip, and blocking the SDK on it
 * would violate § 2.7. A provider that throws an exception before answering could not answer: the fan stays identified and the SDK
 * asks again later. To say so without throwing, register a [FastoryHostTokenResultProvider] instead.
 */
public fun interface FastoryHostTokenProvider {
    public fun provideHostToken(completion: (String?) -> Unit)
}

/** What the host's provider answers when the SDK asks it for a fresh assertion (SPEC § 2.6.3). */
public sealed interface FastoryHostTokenResult {
    /** A fresh host JWT, which the SDK exchanges for a new session. A blank one reads as [Refused]. */
    public class Token(public val jwt: String) : FastoryHostTokenResult {
        override fun equals(other: Any?): Boolean = other is Token && other.jwt == jwt
        override fun hashCode(): Int = jwt.hashCode()
        override fun toString(): String = "Token"
    }

    /**
     * The host cannot mint an assertion right now — no network, its backend out of reach. The fan
     * stays identified, their activities stay queued, nothing is emitted, and the SDK asks again later.
     */
    public object Unavailable : FastoryHostTokenResult {
        override fun toString(): String = "Unavailable"
    }

    /**
     * The host no longer signs this fan in. The SDK signs the fan out with `identityRevoked`
     * (`reason: expired`) and erases their activities.
     */
    public object Refused : FastoryHostTokenResult {
        override fun toString(): String = "Refused"
    }
}

/**
 * Hands the SDK a fresh host assertion, or says why it cannot, when the SDK needs to renew a delegated
 * session. Registered with [Fastory.setHostTokenResultProvider], called on the main thread, and
 * answered once through `completion`. A provider that throws an exception before answering reads as
 * [FastoryHostTokenResult.Unavailable].
 */
public fun interface FastoryHostTokenResultProvider {
    public fun provideHostTokenResult(completion: (FastoryHostTokenResult) -> Unit)
}

public object Fastory {

    @Volatile
    internal var config: FastoryConfig? = null
        private set

    @Volatile
    private var listener: FastoryEventsListener? = null

    /**
     * The identity the SDK currently carries: null until the first successful [identify], and again
     * after [logout].
     */
    @Volatile
    public var identity: FastoryResolvedIdentity? = null
        private set(value) {
            val previous = field
            field = value
            FastoryActivities.identityChanged(previous, value)
        }

    /**
     * The embed session the last [identify] with [FastoryIdentity.HostToken] resolved, kept so the
     * hub can mint a fresh single-use handoff from it at load time. Cleared whenever the fan behind
     * it goes (logout, `identify(Anonymous)`, a failed resolution, a configuration that is replaced).
     * `@Volatile` like [identity]: written on the caller's thread, read on the UI thread when the hub
     * resolves.
     */
    @Volatile
    internal var delegatedSessionToken: String? = null
        private set

    /**
     * The origin the current delegated session is bound to. Renewal (`/embed/auth/refresh`) must
     * present the same one, and it is not recoverable from the token, so it is kept beside it.
     */
    @Volatile
    private var delegatedOrigin: String? = null

    /**
     * Registered by [setHostTokenProvider] or [setHostTokenResultProvider], which share it. `@Volatile`
     * — a host may set it from any thread (§ 2.7).
     */
    @Volatile
    private var hostTokenProvider: FastoryHostTokenResultProvider? = null

    /** Which delegated session the armed renewal belongs to, bumped on every adopt so a stale timer cannot fire against a newer session. UI-thread-confined. */
    private var renewalGeneration = 0

    /**
     * How long before a session's `exp` the SDK renews it, so the fan never meets a dead session in
     * the middle of a game or a purchase. A functional lead time, not a performance budget.
     */
    private const val RENEWAL_LEAD_MS = 120_000L

    private var renewalFailuresInARow = 0

    private val DEFAULT_SCHEDULE: (Long, Runnable) -> Unit = { delayMs, work ->
        Handler(Looper.getMainLooper()).postDelayed(work, delayMs)
    }

    private val DEFAULT_OFF_MAIN_THREAD: (String) -> Unit = { function ->
        val app = FastoryAppContext.application
        if (app != null && app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            throw IllegalStateException("Fastory.$function ran off the main thread")
        }
    }

    /** Schedules the renewal work. Seam for tests: a suite replaces it so no timer fires mid-run. */
    internal var renewalSchedule: (Long, Runnable) -> Unit = DEFAULT_SCHEDULE

    internal var renewalJitterUnit: () -> Double = { Math.random() }

    /** Schedules the bound on the launch wait. Seam for tests, like [renewalSchedule]. */
    internal var launchBoundSchedule: (Long, Runnable) -> Unit = DEFAULT_SCHEDULE

    /**
     * How long an erasure holds back the reload of the surface on screen. Past it, the erasure stops
     * counting, so one that never completes cannot keep every later reload from happening; the
     * transition's own reload still waits for it to complete.
     */
    private const val ERASURE_BOUND_MS = 10_000L

    /** Schedules the bound on an erasure. Seam for tests, like [renewalSchedule]. */
    internal var erasureBoundSchedule: (Long, Runnable) -> Unit = DEFAULT_SCHEDULE

    /**
     * Advanced by every `logout()`, `identify` and replacing `configure` (SPEC § 2.6.3): a renewal
     * answer or a stored-token read that returns under an older generation is ignored. Atomic, since a
     * replacing `configure` advances it on the caller's thread.
     */
    private val sessionGeneration = AtomicInteger()

    /**
     * A `FanId` fan's refresh token as last read or stored, with the account and the configuration it
     * belongs to — so letting it go erases and revokes the right one even once that configuration has
     * been replaced. A restored fan's token is held unread until the launch read lands, so letting it
     * go before then still revokes what the store holds.
     */
    private var heldRefreshToken: HeldRefreshToken? = null

    /** [token] is null while the token is in the store and has not been read yet. */
    private class HeldRefreshToken(val token: String?, val account: String, val config: FastoryConfig)

    private val refreshTokenLock = Any()

    /** Hands back the refresh token held until now, so the caller decides whether letting it go revokes it. */
    private fun swapRefreshToken(token: HeldRefreshToken?): HeldRefreshToken? =
        synchronized(refreshTokenLock) {
            heldRefreshToken.also { heldRefreshToken = token }
        }

    private fun currentRefreshToken(): HeldRefreshToken? = synchronized(refreshTokenLock) { heldRefreshToken }

    /** Holds the token stored for [config] as unread, unless one is already held. */
    private fun holdUnreadRefreshToken(config: FastoryConfig) {
        val unread = HeldRefreshToken(null, FastoryIdentityPersistence.stamp(config), config)
        synchronized(refreshTokenLock) {
            if (heldRefreshToken == null) heldRefreshToken = unread
        }
    }

    private var installedRefreshTokenStore: RefreshTokenStore? = null

    /**
     * Where a `FanId` fan's refresh token is kept, built on the application context the first time it
     * is needed. Seam for tests, which substitute a store over an in-memory key.
     */
    internal var refreshTokenStore: RefreshTokenStore
        get() = checkNotNull(availableRefreshTokenStore()) { "no application context yet" }
        set(value) {
            synchronized(refreshTokenLock) { installedRefreshTokenStore = value }
        }

    private fun availableRefreshTokenStore(): RefreshTokenStore? = synchronized(refreshTokenLock) {
        installedRefreshTokenStore ?: FastoryAppContext.application
            ?.let { RefreshTokenStore(it) }
            ?.also { installedRefreshTokenStore = it }
    }

    /**
     * Registers the closure the SDK calls to obtain a fresh host assertion when a delegated session
     * must be renewed (SPEC § 2.6.3). Callable from any thread; null clears it. A `HostToken` fan
     * restored without a session is re-exchanged through it on the next main-thread turn, right after
     * the registration; otherwise it is consulted the next time a session nears expiry or a refresh
     * is refused. A null answer signs the fan out. It replaces any provider registered with
     * [setHostTokenResultProvider].
     */
    public fun setHostTokenProvider(provider: FastoryHostTokenProvider?) {
        setHostTokenResultProvider(
            provider?.let { tokenProvider ->
                FastoryHostTokenResultProvider { completion ->
                    tokenProvider.provideHostToken { token ->
                        completion(if (token == null) FastoryHostTokenResult.Refused else FastoryHostTokenResult.Token(token))
                    }
                }
            },
        )
    }

    /**
     * Registers the closure the SDK calls to obtain a fresh host assertion when a delegated session
     * must be renewed (SPEC § 2.6.3), answering a token, `Unavailable` or `Refused`. Callable from any
     * thread; null clears it. It replaces any provider registered with [setHostTokenProvider], and is
     * consulted at the same moments.
     */
    public fun setHostTokenResultProvider(provider: FastoryHostTokenResultProvider?) {
        hostTokenProvider = provider
        if (provider == null) return
        val generation = sessionGeneration.get()
        Handler(Looper.getMainLooper()).post {
            if (generation == sessionGeneration.get()) reexchangeSessionlessHostTokenFan()
        }
    }

    private fun reexchangeSessionlessHostTokenFan() {
        if (config != null &&
            identity?.mode == FastoryIdentityMode.HOST_TOKEN &&
            delegatedSessionToken == null &&
            hostTokenProvider != null
        ) {
            renewDelegatedSessionNow(null)
        }
    }

    /**
     * Only ever read and written on the UI thread — from [configure]'s hop, from the two openings
     * and the hop in [close], from the container Activity, and from the trim callbacks, which
     * register on the main looper. That confinement is why these are not `@Volatile` while [config]
     * and [identity] are: those two are written from whatever thread the host called [configure] on
     * (SPEC § 2.7), these are not written off it at all.
     *
     * The two openings are the writers that do not hop, and they do not need to: they are the
     * methods SPEC § 2.7 keeps main-thread-only, because they take the host's own UI object. [close]
     * may be called from anywhere and writes only inside its hop — [surfaceLaunch] is the one field
     * it reads outside, and that one is `@Volatile`.
     *
     * One reference rather than one per kind: what both openings have to answer is "is anything of
     * the SDK's up?", and the container itself carries which surface it stands on.
     */
    private var presentedSurfaceRef: WeakReference<Activity>? = null

    /**
     * Whether a surface is on screen **or on its way to it**, whichever of the two it is.
     *
     * iOS presents synchronously and guards its openings on the view controller itself, so the
     * object it holds is the answer. `startActivity()` returns long before the Activity exists, so
     * [presentedSurfaceRef] answers "nothing up" for the whole launch window — and that window is
     * exactly where a double tap lands. Reserving at the *request* rather than at the arrival is
     * what makes the guarantee the same on both platforms (SPEC § 2.1).
     *
     * Read across both surfaces rather than per kind: one stacked over the other would give the host
     * two openings for one screen, and leave [close] returning the fan to the surface underneath
     * instead of to the application.
     */
    private var surfaceIsPresentedOrLaunching = false

    /**
     * A [close] that arrived while a surface was still launching. There is no Activity to finish
     * yet, so the one on its way reads this in [claimHubPresentation] and finishes itself —
     * otherwise a surface the host asked to be rid of appears a frame after the request.
     */
    private var closeRequestedWhileLaunching = false

    /**
     * Which launch the current reservation belongs to, bumped by every opening that takes one.
     *
     * It exists so a decision taken about one presentation cannot land on the next. [close] is
     * callable from any thread and therefore hops, and in the turns it waits the surface it meant to
     * close can be destroyed and another launch started — without this, that stale request would
     * withdraw the *new* launch and the fan's tap would silently open nothing. The lost-launch
     * watchdog reads it for the same reason, in the other direction.
     *
     * The one presentation field that is `@Volatile`: [close] reads it before its hop, off whatever
     * thread the host called from. It is never reset — a counter that went backwards would let a
     * stale decision match a future launch, which is the whole thing it prevents.
     */
    @Volatile
    private var surfaceLaunch = 0

    /**
     * The launch that last opened each surface — what [stashWebView] reads, never [surfaceLaunch].
     * The reservation is shared, the warm slots are not: opening the games moves the counter while
     * the panel's page is still waiting for the platform to destroy its Activity, and reading the
     * shared counter there threw away a page nothing had replaced. Never reset, for the same reason
     * the counter is not.
     */
    private val latestLaunchBySurface = mutableMapOf<FastorySurface, Int>()

    /**
     * The container each surface's page is still inside once its presentation is over. Android
     * destroys a finishing Activity only after the one beneath it settles, and the page goes back to
     * its slot only then: an opening in between found the slot empty and loaded from scratch, over a
     * black container, the page that was about to be kept warm. [obtainWebView] asks this container
     * for its page instead of waiting for its destruction.
     */
    private val warmPageHolders = mutableMapOf<FastorySurface, WeakReference<FastoryHubActivity>>()

    /**
     * A presentation whose Activity the platform destroyed without dismissing it, which surface it
     * stood on, and whether the host has heard its opening event — and the `gameOpened` of a game
     * sheet torn down with it. The fan never saw the surface leave, so it stays reserved and nothing
     * is emitted; the instance the platform rebuilds resumes it, a [close] arriving before that
     * instance exists ends it here, and an opening meanwhile asks for it again (SPEC § 5.3). A record
     * that leaves its task with no callback is only noticed by the next opening or [close], which is
     * when its closing event goes out.
     */
    private var suspendedPresentation: SuspendedPresentation? = null

    private class SuspendedPresentation(
        val launch: Int,
        val surface: FastorySurface,
        val opened: Boolean,
    ) {
        var gameOpened = false
    }

    private const val LOST_LAUNCH_TIMEOUT_MS = 10_000L

    private var identityGeneration = 0

    /**
     * Bumped as an erasing transition starts and again when its erasure completes, and stamped on
     * each page as it starts loading: a page of another generation may hold the previous fan's
     * rendered screen, or have read their cookies while the erasure ran. Not [identityGeneration],
     * which the warm-up gates on and which moves only as a transition starts: a warm-up whose
     * `configure` came during an erasure must still be prepared (SPEC § 2.5).
     */
    private var pageGeneration = 0

    /** The erasures [applyTransition] started and that have not completed yet. Main-thread-only. */
    private var erasuresRunning = 0

    /**
     * Moved by every reset, so an erasure's bound or completion from before it counts nothing down
     * after it. Main-thread-only.
     */
    private var erasureEpoch = 0

    /** Taken by a replacing `configure` and by [storeAnswer], so the two never interleave. */
    private val answerLock = Any()

    /**
     * A reload of the surface on screen decided while an erasure still ran, done once the last one
     * ends: a page loaded inside an erasure's window would read the previous fan's cookies, or lose
     * the new fan's to it (SPEC § 7). Main-thread-only.
     */
    private var reloadOwed = false

    /** The reloads [reloadIfOwed] has done, so an erasure can tell whether one ran while it ran. */
    private var identityReloads = 0

    internal var eraseWebsiteData: (List<String>, () -> Unit) -> Unit = FastoryWebsiteDataEraser::erase

    /**
     * Runs on the main thread as an `identify` answer is about to be stored. Seam for tests: a
     * replacing `configure` called on another thread at that moment.
     */
    internal var answerWillLand: () -> Unit = {}

    /**
     * What a debuggable host does when state only the main thread may touch is reached from another
     * thread. Seam for tests, which record it instead of throwing.
     */
    internal var offMainThread: (String) -> Unit = DEFAULT_OFF_MAIN_THREAD

    public fun configure(context: Context, config: FastoryConfig, listener: FastoryEventsListener? = null) {
        val appContext = context.applicationContext
        WorkspaceResolver.applicationId = appContext.packageName
        FastoryAppContext.application = appContext
        applyConfiguration(config, listener) {
            registerTrimCallbacksOnce(appContext)
            // configure(context) is the Flutter channel's warm-up entry and owns a Context, so this
            // is where a persisted delegated fan is restored before the hub renders (SPEC § 2.6.3). A
            // replacing configure purged persistence just above, so it self-no-ops there.
            rehydratePersistedIdentity(context)
            warmUpOnceTheHostIsOnScreen(appContext)
        }
    }

    @Deprecated(
        "Configure with a Context: Fastory.configure(context, config, listener). The context-less " +
            "form keeps working for the whole 0.x window; it will be removed in 1.0.",
    )
    public fun configure(config: FastoryConfig, listener: FastoryEventsListener? = null) {
        applyConfiguration(config, listener, prepare = null)
    }

    private fun applyConfiguration(
        config: FastoryConfig,
        listener: FastoryEventsListener?,
        prepare: (() -> Unit)?,
    ) {
        val previous = this.config
        val configChanged = previous != config
        val replacesConfiguration = previous != null && configChanged
        this.config = config
        this.listener = listener
        // A configure that *replaces* a configuration invalidates what the previous one justified:
        // the standing bridge answer was minted for its environment and its workspace, so serving it
        // under the next one hands a production token to a staging page (SPEC § 13.8.6). Nothing to
        // invalidate on the first call — and a host may legitimately set the answer before
        // configuring, so revoking there would drop a value it never got to use.
        if (replacesConfiguration) {
            // The session was minted against the previous environment and workspace, so it must not
            // survive into the next one — same reason the standing answer it fed is revoked here. The
            // persisted identity and the refresh token were stamped under the previous configuration
            // too, so they go with it. Under the lock [storeAnswer] takes: an answer this supersedes,
            // stored on the main thread, is either refused or dropped here.
            synchronized(answerLock) {
                sessionGeneration.incrementAndGet()
                FastoryBridgeResponder.revokeAll()
                identity = null
                delegatedSessionToken = null
                delegatedOrigin = null
            }
            FastoryIdentityPersistence.purge()
            letGoOfRefreshToken(previous)
            // The activities wait for their owner across a configure under the same key and
            // environment, whatever it does to the identity; another key or environment erases them
            // (SPEC § 14.2).
            if (FastoryIdentityPersistence.stamp(previous!!) != FastoryIdentityPersistence.stamp(config)) {
                FastoryActivities.erase()
            }
        }
        // On the UI thread, all of it. discardWarmPages() calls WebView.destroy() and flushes the
        // preloader, which Android answers with `A WebView method was called on thread …` off the UI
        // thread; and the resolver's waiter list is mutated here and again from its own callback,
        // which lands on the main looper. Confining both to one thread is the synchronisation.
        onMainThread {
            // Discarding before preparing anything new is SPEC § 2.1: the warm hub renders the
            // previous fanzone, so keeping it makes the next openGames() present the old
            // configuration's page under the new one. This is the half iOS did not have until
            // 0.4.0 — wider than the revocation above only because it is a no-op on the first
            // configure.
            if (configChanged) {
                discardWarmPages()
                WorkspaceResolver.reset()
            }
            if (replacesConfiguration) {
                resetRenewalBackoff()
                renewalGeneration++
                abandonRenewals()
                endLaunchWait()
            }
            // Configured by key, neither the fanzone nor the workspace is known until the API
            // answers. Start the exchange now so a presentation usually finds it already resolved.
            WorkspaceResolver.resolve(config)
            if (prepare != null) {
                prepare()
            } else {
                FastoryAppContext.application?.let { rehydratePersistedIdentity(it) }
            }
            FastoryActivities.trigger()
        }
    }

    /**
     * The fan asked again from the error view (SPEC § 9). Kept apart from [resolveHub] so that only
     * this caller can discard a remembered failure — [WorkspaceResolver.rearmAfterFailure] carries
     * why that separation matters. A no-op on the deprecated slug path, where nothing is exchanged.
     */
    internal fun retryHubResolution() {
        WorkspaceResolver.rearmAfterFailure()
    }

    /**
     * Resolves the hub URL and the fanzone slug — [FastoryEventsListener.onHubOpened] carries it.
     * Immediate on the deprecated slug path; on the publishable key path it waits for
     * `/sdk/auth/bootstrap`, which [configure] already started.
     */
    internal fun resolveHub(callback: (Result<Pair<String, String?>>) -> Unit) {
        val config = config
        if (config == null) {
            callback(Result.failure(IllegalStateException("not configured")))
            return
        }
        // A resolved slug becomes the hub URL, then adopts the fan's session through a handoff when
        // one exists. The slug path never carries a session — HostToken needs a publishable key — so
        // it is the plain hub URL, exactly as before.
        fun deliver(slug: String) {
            hubUrlAdoptingSession(config.hubUrl(slug), config) { finalUrl ->
                callback(Result.success(finalUrl to slug))
            }
        }
        @Suppress("DEPRECATION")
        val slug = config.fanzoneSlug
        if (slug != null) {
            deliver(slug)
            return
        }
        WorkspaceResolver.whenResolved(config) { outcome ->
            when (outcome) {
                is WorkspaceResolver.Outcome.Success -> deliver(outcome.workspace.slug)
                is WorkspaceResolver.Outcome.Failure ->
                    callback(Result.failure(FastoryBootstrapException(outcome.code)))
            }
        }
    }

    /**
     * Turns a plain hub URL into one that adopts the current delegated session, by minting a
     * single-use handoff token at load time (its window is short, so it is minted now, not at
     * [identify]). A failed mint falls back to the plain URL: an anonymous hub is better than a hub
     * that does not open. No session means the URL is unchanged.
     *
     * While a `FanId` fan's launch renewal is in flight there is no session yet, so the opening waits
     * for it, at most [LAUNCH_WAIT_MS], and the hub opens signed in (SPEC § 13.8.2).
     */
    private fun hubUrlAdoptingSession(
        hubUrl: String,
        config: FastoryConfig,
        callback: (String) -> Unit,
    ) {
        if (launchWaitPending) {
            launchHubWaiters += { hubUrlAdoptingSession(hubUrl, config, callback) }
            return
        }
        val sessionToken = delegatedSessionToken
        if (sessionToken == null) {
            callback(hubUrl)
            return
        }
        DelegatedSessionClient.mintHandoff(sessionToken, config) { handoff ->
            if (handoff == null) callback(hubUrl) else callback(handoffUrl(config.baseUrl, handoff, hubUrl))
        }
    }

    /**
     * Resolves the membership panel's address (SPEC § 3.5). It is built on the workspace identifier
     * the key exchange already returned, so this waits on that exchange and sends nothing of its
     * own; the deprecated slug path resolves no workspace and therefore no panel.
     *
     * The panel announces itself with no identifier of its own, hence the null slug.
     */
    internal fun resolveMembership(
        sequenceId: String?,
        callback: (Result<Pair<String, String?>>) -> Unit,
    ) {
        val config = config
        if (config?.publishableKey == null) {
            callback(Result.failure(IllegalStateException("not configured")))
            return
        }
        WorkspaceResolver.whenResolved(config) { outcome ->
            when (outcome) {
                is WorkspaceResolver.Outcome.Success ->
                    callback(
                        Result.success(
                            config.membershipUrl(outcome.workspace.id, sequenceId) to null
                        )
                    )
                is WorkspaceResolver.Outcome.Failure ->
                    callback(Result.failure(FastoryBootstrapException(outcome.code)))
            }
        }
    }

    /**
     * The handoff URL a hub loads to adopt a session: `/auth/handoff` on the fanzone origin, carrying
     * the single-use token and the hub path to land on once the session cookie is set. `callbackUrl`
     * is kept relative — the route resolves it against its own origin and refuses anything that is
     * not same-origin.
     */
    internal fun handoffUrl(base: String, handoff: String, callback: String): String {
        val origin = base.trimEnd('/')
        val relative = if (callback.startsWith(origin)) {
            callback.substring(origin.length).ifEmpty { "/" }
        } else {
            callback
        }
        val token = URLEncoder.encode(handoff, "UTF-8")
        val callbackUrl = URLEncoder.encode(relative, "UTF-8")
        return "$origin/auth/handoff?token=$token&callbackUrl=$callbackUrl"
    }

    /**
     * The one method that MUST be called on the UI thread (SPEC § 2.7), and the only one that can say
     * so honestly: it takes the host's own [Context] to start an Activity from, so a caller holding
     * one is already in UI code.
     */
    public fun openGames(context: Context) {
        val config = checkNotNull(config) { "Fastory.configure() must be called before openGames()" }
        // Idempotent, as on iOS: asking for the games while a surface is already up — or already on
        // its way up — does nothing at all. Without it a double tap on the host's own tab bar stacks
        // two Activities, close() finishes only the one on top, and the page each stashes on its way
        // out overwrites the other in the warm slot.
        if (surfaceIsPresentedOrLaunching && suspendedPresentation == null) return
        WorkspaceResolver.applicationId = context.applicationContext.packageName
        FastoryAppContext.application = context.applicationContext
        WorkspaceResolver.resolve(config)
        // First point a standalone host hands the SDK a Context: restore a persisted fan so the hub
        // opens already identified, then confirm it in the background (SPEC § 2.6.3).
        rehydratePersistedIdentity(context, opening = true)
        present(context, FastorySurface.HUB)
    }

    /**
     * Presents the workspace's membership panel — its bot, full-screen, with the host owning
     * dismissal (SPEC § 3.5). UI thread, for the reason [openGames] is.
     *
     * Two call sites have nothing to open and are programmer errors, so each throws: an unconfigured
     * SDK, and one configured with the deprecated fanzone slug, which names a fanzone and never the
     * workspace this page is addressed by. A surface already presented is neither — it returns
     * silently, which is the guarantee [openGames] carries, read across both surfaces rather than
     * per kind, since a double tap on a tab bar is the ordinary way to reach it.
     *
     * [sequenceId] opens the panel on one of the workspace's sequences; naming none, or naming a
     * blank one, opens it on its default screen.
     */
    public fun openMembership(context: Context, sequenceId: String? = null) {
        val config = checkNotNull(config) {
            "Fastory.configure() must be called before openMembership()"
        }
        checkNotNull(config.publishableKey) {
            "openMembership() needs a publishable key: a fanzone slug names a fanzone, never the " +
                "workspace this surface is addressed by"
        }
        if (surfaceIsPresentedOrLaunching && suspendedPresentation == null) return
        WorkspaceResolver.applicationId = context.applicationContext.packageName
        FastoryAppContext.application = context.applicationContext
        WorkspaceResolver.resolve(config)
        // A membership-only host hands the SDK a Context here first, so this is where its persisted
        // fan is restored — the panel opens identified, then a background re-exchange confirms it.
        rehydratePersistedIdentity(context, opening = true)
        present(context, FastorySurface.MEMBERSHIP, sequenceId)
    }

    /**
     * Takes the reservation and starts the shared container on [surface].
     *
     * The container is what resolves the address, so [sequenceId] travels with the launch rather
     * than being held here — a container the platform recreates reads it back from the same Intent.
     */
    private fun present(context: Context, surface: FastorySurface, sequenceId: String? = null) {
        val intent = Intent(context, FastoryHubActivity::class.java)
            .putExtra(FastoryHubActivity.EXTRA_SURFACE, surface.wireName)
        sequenceId?.let { intent.putExtra(FastoryHubActivity.EXTRA_SEQUENCE, it) }
        if (context !is Activity) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (suspendedPresentation != null) {
            // The destroyed surface may never come back on its own — its record can leave the task
            // with no callback — so this asks for it rather than doing nothing. Still on top of its
            // task, singleTop rebuilds that record and it resumes its presentation; gone, a new
            // instance arrives with no saved state and claimHubPresentation ends the lost one first.
            context.startActivity(intent)
            return
        }
        surfaceIsPresentedOrLaunching = true
        val launch = ++surfaceLaunch
        try {
            context.startActivity(intent)
        } catch (error: RuntimeException) {
            // A reservation outliving a launch that never happened would turn every later opening
            // into a silent no-op — a worse failure than the one being reported.
            surfaceIsPresentedOrLaunching = false
            throw error
        }
        latestLaunchBySurface[surface] = launch
        releaseTheReservationIfTheLaunchIsLost(launch)
    }

    /**
     * Gives the reservation back when the Activity never arrives.
     *
     * `startActivity` is not a promise and the `catch` above cannot make it one: since Android 10 a
     * start from the background is refused with a logcat line and **no exception**, and the two
     * entry points take a plain [Context] precisely so a native host can call them from one. Left
     * alone that reservation outlives a launch that never happened, and every later opening is a
     * silent no-op for the life of the process — a worse failure than the stacking the reservation
     * exists to prevent, and an unrecoverable one, since only an Activity that was created can
     * release it.
     *
     * The window is deliberately far longer than any launch: an Activity that has not reached
     * `onCreate` in ten seconds is not coming, while the double tap this all exists for lands three
     * orders of magnitude inside it. [surfaceLaunch] is what keeps a late watchdog off a surface
     * that is genuinely up — it only ever frees the launch it was armed for.
     */
    private fun releaseTheReservationIfTheLaunchIsLost(launch: Int) {
        Handler(Looper.getMainLooper()).postDelayed({
            if (surfaceLaunch != launch ||
                !surfaceIsPresentedOrLaunching ||
                presentedSurfaceRef?.get() != null ||
                suspendedPresentation != null
            ) {
                return@postDelayed
            }
            surfaceIsPresentedOrLaunching = false
            closeRequestedWhileLaunching = false
        }, LOST_LAUNCH_TIMEOUT_MS)
    }

    /** Ends whichever of the two surfaces is presented. */
    public fun close() {
        // Read before the hop, on the caller's own thread: by the time the block below runs, the
        // surface this call was aimed at may already be gone and another one launching. Withdrawing
        // that one would turn a stale close() into a tap that opens nothing.
        val launch = surfaceLaunch
        // Callable from any thread, unlike the two openings: a host closing a surface is often doing
        // it from a callback it does not control the thread of, and the presentation state is
        // UI-thread-confined.
        onMainThread {
            val presented = presentedSurfaceRef?.get()
            when {
                presented != null -> presented.finish()
                // Destroyed by the platform and not rebuilt yet: there is no Activity to finish,
                // and the record that comes back will find its presentation over.
                suspendedPresentation?.launch == launch -> endSuspendedPresentation()
                // Nothing to finish yet: the Activity is still on its way. Swallowing the request
                // here is how a surface ends up appearing after the host asked for it to be gone —
                // but only for the launch this call was actually aimed at.
                surfaceIsPresentedOrLaunching && surfaceLaunch == launch ->
                    closeRequestedWhileLaunching = true
            }
        }
    }

    /**
     * Binds the host app's user to a Fastory fan. See `SPEC.md` § 2.6.
     *
     * Non-blocking: every outcome arrives in [callback], on the main thread.
     * [FastoryIdentity.Anonymous] resolves synchronously, [FastoryIdentity.HostToken] resolves
     * through a server-side exchange with no browser and no form, and [FastoryIdentity.FanId] signs
     * the fan in through the system browser — never a WebView — then exchanges the returned code for
     * the same session (SPEC § 2.6).
     *
     * [FastoryIdentity.Anonymous] over an identified fan drops that fan the way [logout] does —
     * session, renewal, and the identity kept across launches — and the hub or panel on screen
     * reloads anonymous (SPEC § 7). Over an SDK already anonymous it does nothing.
     *
     * Called before [configure] it throws the same [IllegalStateException] as [openGames], not a
     * new error shape.
     */
    public fun identify(
        identity: FastoryIdentity,
        callback: ((Result<FastoryResolvedIdentity>) -> Unit)? = null,
    ) {
        checkNotNull(config) { "Fastory.configure() must be called before identify()" }
        onMainThread {
            val config = Fastory.config ?: return@onMainThread
            if (identity is FastoryIdentity.HostToken) {
                identifyHostToken(identity.jwt, config, callback)
                return@onMainThread
            }
            if (identity is FastoryIdentity.FanId) {
                identifyFanId(config, callback)
                return@onMainThread
            }
            val transition = FastoryIdentityRules.transition(identity, Fastory.identity)
            val errorCode = transition.errorCode
            if (errorCode != null) {
                callback?.invoke(Result.failure(FastoryIdentifyException(errorCode)))
                return@onMainThread
            }
            val resolved = transition.resolved ?: return@onMainThread
            // An anonymous identity is never the activities' owner, so they go, even when the SDK
            // was already anonymous (SPEC § 14.2).
            FastoryActivities.erase()
            startNewGeneration()
            applyTransition(transition, config) {
                // Set before notifying, so a listener reading Fastory.identity sees the new fan.
                Fastory.identity = resolved
                // A resolved change that revokes the standing answer — `identify(anonymous)` over a
                // delegated fan — is a different identity, so a live game re-asks and gets
                // `unavailable` (SPEC § 13.9.2). An idempotent same-identity call does not revoke and
                // stays silent.
                if (transition.revokesBridgeReplies) {
                    FastorySessionPush.broadcast()
                }
                if (transition.emitsIdentityResolved) {
                    listener?.onIdentityResolved(resolved)
                }
                callback?.invoke(Result.success(resolved))
            }
        }
    }

    /**
     * Resolves [identify] with [FastoryIdentity.HostToken] — the partner already authenticated the
     * fan, so the JWT is forwarded for server-side verification and nothing is typed or opened
     * (SPEC § 2.6, § 12).
     *
     * Two pre-flight rejections come first and leave the current identity untouched (SPEC § 2.6.1): a
     * blank JWT, and a slug configuration, which carries no workspace to exchange against — the mode
     * is unavailable until the host configures by publishable key. Everything after the exchange is a
     * resolution outcome, so a failure lands the SDK on anonymous rather than on the previous fan.
     */
    private fun identifyHostToken(
        jwt: String,
        config: FastoryConfig,
        callback: ((Result<FastoryResolvedIdentity>) -> Unit)?,
    ) {
        if (jwt.isBlank()) {
            callback?.invoke(
                Result.failure(FastoryIdentifyException(FastoryIdentifyException.INVALID_HOST_TOKEN)),
            )
            return
        }
        if (config.publishableKey == null) {
            callback?.invoke(
                Result.failure(FastoryIdentifyException(FastoryIdentifyException.MODE_UNAVAILABLE)),
            )
            return
        }
        val generation = startNewGeneration()
        val origin = sessionOrigin(config)
        WorkspaceResolver.whenResolved(config) { outcome ->
            when (outcome) {
                is WorkspaceResolver.Outcome.Failure ->
                    failIdentifiedResolution(
                        FastoryIdentityExchangeClassifier.error(outcome.code),
                        config,
                        generation,
                        callback,
                    )
                is WorkspaceResolver.Outcome.Success ->
                    DelegatedSessionClient.exchange(
                        jwt = jwt,
                        workspaceId = outcome.workspace.id,
                        origin = origin,
                        config = config,
                    ) { result ->
                        result.fold(
                            onSuccess = { session ->
                                resolveIdentifiedFan(
                                    session,
                                    FastoryIdentityMode.HOST_TOKEN,
                                    origin,
                                    config,
                                    generation,
                                    callback,
                                )
                            },
                            onFailure = { error ->
                                failIdentifiedResolution(
                                    error as FastoryIdentifyException,
                                    config,
                                    generation,
                                    callback,
                                )
                            },
                        )
                    }
            }
        }
    }

    /**
     * Resolves [identify] with [FastoryIdentity.FanId] — the fan signs in to Fastory in the
     * **system browser** (SPEC § 2.6): the platform's reference OpenID client opens the login in a
     * Custom Tab, and the returned single-use code is exchanged server-side for the same session
     * `HostToken` gets. Nothing renders in a WebView, which is also the only path that reaches the
     * device's password manager.
     *
     * The pre-flight is the same as `HostToken`: a slug configuration carries no publishable key to
     * prove the caller with, so the mode is unavailable (SPEC § 2.6.1, identity untouched). So is an
     * application id the redirect cannot use as its scheme, refused before any browser opens. The
     * workspace is resolved first so a refused key fails before any browser opens. A dismissed
     * browser is `login_cancelled`; like every resolution failure, it lands the SDK on anonymous.
     */
    private fun identifyFanId(
        config: FastoryConfig,
        callback: ((Result<FastoryResolvedIdentity>) -> Unit)?,
    ) {
        val publishableKey = config.publishableKey
        if (publishableKey == null) {
            callback?.invoke(
                Result.failure(FastoryIdentifyException(FastoryIdentifyException.MODE_UNAVAILABLE)),
            )
            return
        }
        val declaredApplicationId =
            WorkspaceResolver.applicationId ?: FastoryAppContext.application?.packageName
        val redirectRefusal = declaredApplicationId?.let(FanLoginClient::redirectRefusal)
        if (redirectRefusal != null) {
            callback?.invoke(
                Result.failure(
                    FastoryIdentifyException(FastoryIdentifyException.INVALID_APPLICATION_ID, redirectRefusal),
                ),
            )
            return
        }
        val generation = startNewGeneration()
        val origin = sessionOrigin(config)
        WorkspaceResolver.whenResolved(config) { outcome ->
            when (outcome) {
                is WorkspaceResolver.Outcome.Failure ->
                    failIdentifiedResolution(
                        FastoryIdentityExchangeClassifier.error(outcome.code),
                        config,
                        generation,
                        callback,
                    )
                is WorkspaceResolver.Outcome.Success -> {
                    val applicationId = WorkspaceResolver.applicationId
                    if (applicationId.isNullOrBlank()) {
                        // The exchange would be refused without the identifier, so refuse in its
                        // place — the same code the key exchange uses for the same absence (§ 2.5).
                        failIdentifiedResolution(
                            FastoryIdentifyException(
                                FastoryIdentifyException.REJECTED,
                                detailsCode = "sdk_application_id_required",
                            ),
                            config,
                            generation,
                            callback,
                        )
                        return@whenResolved
                    }
                    FanLoginClient.performLogin(
                        FanLoginClient.request(config, applicationId),
                    ) { login ->
                        onMainThread {
                            login.fold(
                                onSuccess = { granted ->
                                    DelegatedSessionClient.exchangeLoginCode(
                                        code = granted.code,
                                        codeVerifier = granted.codeVerifier,
                                        publishableKey = publishableKey,
                                        applicationId = applicationId,
                                        config = config,
                                    ) { result ->
                                        result.fold(
                                            onSuccess = { session ->
                                                resolveIdentifiedFan(
                                                    session,
                                                    FastoryIdentityMode.FAN_ID,
                                                    origin,
                                                    config,
                                                    generation,
                                                    callback,
                                                )
                                            },
                                            onFailure = { error ->
                                                failIdentifiedResolution(
                                                    error as FastoryIdentifyException,
                                                    config,
                                                    generation,
                                                    callback,
                                                )
                                            },
                                        )
                                    }
                                },
                                onFailure = { failure ->
                                    val cancelled = (failure as? FanLoginException)?.cancelled == true
                                    failIdentifiedResolution(
                                        FastoryIdentifyException(
                                            if (cancelled) {
                                                FastoryIdentifyException.LOGIN_CANCELLED
                                            } else {
                                                FastoryIdentifyException.NETWORK_ERROR
                                            },
                                        ),
                                        config,
                                        generation,
                                        callback,
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    private fun resolveIdentifiedFan(
        session: FastoryDelegatedSession,
        mode: FastoryIdentityMode,
        origin: String,
        config: FastoryConfig,
        generation: Int,
        callback: ((Result<FastoryResolvedIdentity>) -> Unit)?,
    ) {
        val resolved = FastoryResolvedIdentity(mode, session.fanId)
        if (isSuperseded(generation)) {
            callback?.invoke(Result.success(resolved))
            return
        }
        val transition = FastoryIdentityRules.afterResolution(resolved, Fastory.identity)
        FastoryActivities.identityResolved(resolved, config)
        // applyTransition revokes the previous fan's standing answer when the fan changed; the fresh
        // token is set right after, so a different fan is revoke-then-populate and the same fan is a
        // refresh.
        applyTransition(transition, config) {
            answerWillLand()
            if (!storeAnswer(resolved, session, origin, generation)) {
                callback?.invoke(Result.success(resolved))
                return@applyTransition
            }
            adoptDelegatedSession(session, origin, config)
            // A fresh session stands behind the answer whether or not the fan changed, so a live game
            // re-reads it unconditionally (SPEC § 13.9.2).
            FastorySessionPush.broadcast()
            if (transition.emitsIdentityResolved) {
                listener?.onIdentityResolved(resolved)
            }
            callback?.invoke(Result.success(resolved))
        }
    }

    /**
     * Stores an answer's fan and its session in one locked section, unless a call made after the one
     * that started [generation] began: a replacing `configure` on another thread moves the generation
     * under the same lock, so an answer it superseded never lands after it. The standing answer is set
     * there too, so the `configure` revokes it whichever comes first.
     */
    private fun storeAnswer(
        resolved: FastoryResolvedIdentity,
        session: FastoryDelegatedSession,
        origin: String,
        generation: Int,
    ): Boolean = synchronized(answerLock) {
        if (generation != sessionGeneration.get()) return false
        Fastory.identity = resolved
        delegatedSessionToken = session.token
        delegatedOrigin = origin
        FastoryBridgeResponder.setReply(
            FastoryBridgeRequestType.USER_TOKEN,
            mapOf("token" to session.token),
        )
        true
    }

    /**
     * Records what hangs off a delegated session [storeAnswer] has just stored with its fan: the
     * identity kept across launches, a `FanId` fan's refresh token, and the renewal armed to fire
     * before it expires. A renewal and a first resolution both go through the two, so they leave the
     * SDK in the same state.
     */
    private fun adoptDelegatedSession(
        session: FastoryDelegatedSession,
        origin: String,
        config: FastoryConfig,
    ) {
        Fastory.identity?.let { FastoryIdentityPersistence.save(it, config) }
        keepRefreshToken(session, config)
        armDelegatedRenewal(session.token)
        FastoryActivities.sessionBecameAvailable()
    }

    /**
     * Stores the refresh token a `FanId` session came with, in place of the one held until now. A
     * token held until now and not spent by this session — a new login, of this fan or another — is
     * let go: its family is revoked, best effort (SPEC § 2.6.3). A rotation forgets the spent token
     * before it gets here, since revoking it would end its successor's family too.
     */
    private fun keepRefreshToken(session: FastoryDelegatedSession, config: FastoryConfig) {
        val account = FastoryIdentityPersistence.stamp(config)
        val incoming = if (identity?.mode == FastoryIdentityMode.FAN_ID) session.refreshToken else null
        val previous = swapRefreshToken(incoming?.let { HeldRefreshToken(it, account, config) })
        val store = availableRefreshTokenStore()
        if (previous != null) {
            val previousToken = previous.token
            if (previousToken == null) {
                store?.let { letGoOfUnreadRefreshToken(it, previous) }
            } else if (previousToken != incoming) {
                DelegatedSessionClient.revoke(previousToken, previous.config)
            }
        }
        if (store == null) return
        if (incoming != null) {
            store.write(incoming, account)
        } else if (previous != null) {
            store.erase(previous.account)
        }
    }

    /**
     * Lets go of a token held unread — a restored fan dropped before the launch read landed: one
     * queued read-then-erase, behind that read, and the family of what it read revoked, best effort.
     */
    private fun letGoOfUnreadRefreshToken(store: RefreshTokenStore, held: HeldRefreshToken) {
        store.take(held.account) { token ->
            token?.let { DelegatedSessionClient.revoke(it, held.config) }
        }
    }

    /**
     * The origin a delegated session is bound to: the games' stories origin, because the games are
     * what read its token over the bridge; the hub adopts the same session through a handoff instead.
     * Development has no stories origin, so it falls back to the base URL exactly as game-URL
     * construction does.
     */
    private fun sessionOrigin(config: FastoryConfig): String =
        config.environment.storiesOrigin ?: config.baseUrl

    /**
     * Whether a later `identify`, `logout()` or replacing `configure` began after the call that
     * started [generation]. The last call decides the identity (SPEC § 2.6.1), so the answer of an
     * earlier one changes nothing — no identity, no session, no event — and its callback reports only
     * its own outcome.
     */
    private fun isSuperseded(generation: Int): Boolean = generation != sessionGeneration.get()

    private fun failIdentifiedResolution(
        error: FastoryIdentifyException,
        config: FastoryConfig,
        generation: Int,
        callback: ((Result<FastoryResolvedIdentity>) -> Unit)?,
    ) {
        if (isSuperseded(generation)) {
            callback?.invoke(Result.failure(error))
            return
        }
        val transition = FastoryIdentityRules.afterResolutionFailure(Fastory.identity)
        // Read before applyTransition revokes the answer: with no fan and no answer standing, a live
        // game read `unavailable` and still does, so it is not signalled (SPEC § 13.9.2).
        val gamesHeldASession = Fastory.identity?.fanId != null ||
            FastoryBridgeResponder.standingReply(FastoryBridgeRequestType.USER_TOKEN) != null
        applyTransition(transition, config) {
            Fastory.identity = null
            if (gamesHeldASession) {
                FastorySessionPush.broadcast()
            }
            callback?.invoke(Result.failure(error))
        }
    }

    // Delegated session lifecycle (SPEC § 2.6.3, § 5.3)

    /**
     * Arms renewal to fire [RENEWAL_LEAD_MS] before the session's `exp`. A token with no readable
     * `exp` is treated as due now rather than trusted for an unknown lifetime. The generation stamp
     * keeps a stale timer — armed for a session already replaced — from firing against the new one.
     */
    private fun armDelegatedRenewal(token: String) {
        resetRenewalBackoff()
        val generation = ++renewalGeneration
        val expiry = DelegatedSessionClient.expiryEpochMillis(token) ?: System.currentTimeMillis()
        val delay = (expiry - RENEWAL_LEAD_MS - System.currentTimeMillis()).coerceAtLeast(0)
        renewalSchedule(delay) {
            if (renewalGeneration == generation) renewDelegatedSessionNow(null)
        }
    }

    /**
     * Re-arms a renewal when the last attempt reached no verdict, on the delay [FastoryRenewalBackoff]
     * draws for the failures in a row (SPEC § 2.6.3).
     * The generation stamp keeps a stale retry off a session already replaced, and
     * `renewDelegatedSessionNow` no-ops once the session is gone — so this is safe even after a logout
     * in the meantime.
     */
    private fun armDelegatedRenewalRetry(retryAfterSeconds: Long? = null) {
        renewalFailuresInARow++
        val delay = FastoryRenewalBackoff.delayMs(renewalFailuresInARow, retryAfterSeconds, renewalJitterUnit())
        val generation = ++renewalGeneration
        renewalSchedule(delay) {
            if (renewalGeneration == generation) renewDelegatedSessionNow(null)
        }
    }

    private fun resetRenewalBackoff() {
        renewalFailuresInARow = 0
    }

    /**
     * Renews the current delegated session (SPEC § 2.6.3). Tries the cheap path first —
     * `/embed/auth/refresh`, involving no one — and falls back to the mode's own credential only when
     * the refresh fails or there is no session to refresh: the stored refresh token for a `FanId`
     * fan, a fresh host assertion from the provider for a `HostToken` one — never the provider for a
     * `FanId` fan. A refresh that reached no verdict for a `HostToken` fan with no provider has no
     * credential to fall back to and refused nothing: the fan is kept and the retry armed.
     *
     * One renewal at a time: a call made while one is in flight waits for it, since rotation admits a
     * single successor and a second presentation would read as a replay.
     */
    internal fun renewDelegatedSessionNow(onDone: (() -> Unit)?) {
        val config = config
        if (config == null) {
            onDone?.invoke()
            return
        }
        val generation = sessionGeneration.get()
        if (renewalInFlight == generation) {
            if (renewalFan != identity) {
                renewalOwedToCurrentFan = true
                if (onDone == null) renewalOwedToLifecycle = true
            }
            if (onDone == null) renewalJoinedByLifecycle = true
            onDone?.let { renewalWaiters += it }
            return
        }
        val token = delegatedSessionToken
        val origin = delegatedOrigin
        if (token != null && origin != null) {
            beginRenewal(generation, onDone)
            DelegatedSessionClient.refresh(token, origin, config) { result ->
                if (!renewalStillCurrent(generation)) return@refresh
                result.fold(
                    onSuccess = { renewed ->
                        // The same session extended: identity and persistence untouched, only the
                        // token the games read is swapped and the renewal re-armed (fixture:
                        // session_expiring).
                        delegatedSessionToken = renewed
                        FastoryBridgeResponder.setReply(
                            FastoryBridgeRequestType.USER_TOKEN,
                            mapOf("token" to renewed),
                        )
                        // The standing answer changed under a live game — tell it to re-read (SPEC § 13.9).
                        FastorySessionPush.broadcast()
                        armDelegatedRenewal(renewed)
                        finishRenewal()
                        FastoryActivities.sessionBecameAvailable()
                    },
                    onFailure = { error ->
                        // A refresh the activities asked for, answered `429` or `5xx`, is paced
                        // there, before the mode's credential is tried (SPEC § 14.3).
                        val status = (error as? FastoryIdentifyException)?.httpStatus
                        val serverPaced = status == 429 || (status != null && status in 500..599)
                        val answer = RenewalAnswer.of(Result.failure<FastoryDelegatedSession>(error))
                        val nothingElseRenews = identity?.mode != FastoryIdentityMode.FAN_ID && hostTokenProvider == null
                        if (renewalAskedByActivities && serverPaced) {
                            renewalPacedForActivities = true
                            keepTheLifecyclesRetry((error as? FastoryIdentifyException)?.retryAfterSeconds)
                            finishRenewal()
                        } else if (nothingElseRenews && answer is RenewalAnswer.Transient) {
                            finishReexchange(answer, FastoryIdentityMode.HOST_TOKEN, origin, config, generation)
                        } else {
                            renewThroughModeCredential(config, generation)
                        }
                    },
                )
            }
            return
        }
        val mode = identity?.mode
        if (mode != FastoryIdentityMode.FAN_ID &&
            !(mode == FastoryIdentityMode.HOST_TOKEN && hostTokenProvider != null)
        ) {
            onDone?.invoke()
            return
        }
        beginRenewal(generation, onDone)
        renewThroughModeCredential(config, generation)
    }

    private fun renewThroughModeCredential(config: FastoryConfig, generation: Int) {
        if (identity?.mode == FastoryIdentityMode.FAN_ID) {
            renewFanIdSession(config, generation)
        } else {
            reexchangeThroughProvider(config, generation)
        }
    }

    /**
     * Presents a `FanId` fan's refresh token, read from storage when it is not already held. What the
     * read finds decides the rest ([FastoryIdentityPersistence.pairing]): a fan whose token is gone is
     * signed out with no event, and a read that reached no answer signs no one out.
     */
    private fun renewFanIdSession(config: FastoryConfig, generation: Int) {
        val account = FastoryIdentityPersistence.stamp(config)
        val heldToken = currentRefreshToken()?.takeIf { it.account == account }?.token
        if (heldToken != null) {
            presentRefreshToken(heldToken, config, generation)
            return
        }
        val store = availableRefreshTokenStore()
        if (store == null) {
            armDelegatedRenewalRetry()
            finishRenewal()
            return
        }
        store.read(account) { result ->
            if (!renewalStillCurrent(generation)) return@read
            when (val pairing = FastoryIdentityPersistence.pairing(identity, result)) {
                is FastoryIdentityPersistence.Pairing.Renew -> {
                    swapRefreshToken(HeldRefreshToken(pairing.token, account, config))
                    presentRefreshToken(pairing.token, config, generation)
                }
                FastoryIdentityPersistence.Pairing.SignOut -> signOutWithoutToken(config)
                FastoryIdentityPersistence.Pairing.RetryLater -> {
                    armDelegatedRenewalRetry()
                    finishRenewal()
                }
                is FastoryIdentityPersistence.Pairing.EraseToken,
                FastoryIdentityPersistence.Pairing.Unchanged,
                -> finishRenewal()
            }
        }
    }

    /**
     * Presents [token] for a new session. Without the application identifier the grant would be
     * refused, so the SDK refuses in its place, with the code the key exchange uses for the same
     * absence (SPEC § 2.5).
     */
    private fun presentRefreshToken(token: String, config: FastoryConfig, generation: Int) {
        val origin = sessionOrigin(config)
        val publishableKey = config.publishableKey
        val applicationId = WorkspaceResolver.applicationId?.takeIf { it.isNotBlank() }
            ?: FastoryAppContext.application?.packageName
        if (publishableKey == null || applicationId.isNullOrBlank()) {
            val revocation = FastoryIdentityRevocation(
                FastoryRevocationReason.REJECTED,
                "sdk_application_id_required",
            )
            finishReexchange(RenewalAnswer.Refused(revocation), FastoryIdentityMode.FAN_ID, origin, config, generation)
            return
        }
        DelegatedSessionClient.refreshGrant(token, publishableKey, applicationId, config) { result ->
            val answer = when (result) {
                is FastoryRefreshGrantResult.Renewed -> RenewalAnswer.Renewed(result.session)
                is FastoryRefreshGrantResult.Failed -> when (val outcome = result.outcome) {
                    FastoryRefreshGrantOutcome.Transient -> RenewalAnswer.Transient(result.httpStatus, result.retryAfterSeconds)
                    is FastoryRefreshGrantOutcome.Refused ->
                        RenewalAnswer.Refused(FastoryIdentityRevocation(outcome.reason, outcome.code), result.httpStatus)
                }
            }
            finishReexchange(answer, FastoryIdentityMode.FAN_ID, origin, config, generation)
        }
    }

    /**
     * The refresh was refused, or there is no session to refresh, so the session itself is no longer
     * renewable. Ask the host for a fresh assertion and re-exchange it (fixture: refresh_refused). No
     * provider, or a provider that refuses or hands back a blank token, means the session lapses —
     * revoked with `reason: expired`. A provider that cannot answer right now, or throws before it
     * answers, refused nothing; its first answer stands, and lands on a later turn of the main thread.
     */
    private fun reexchangeThroughProvider(config: FastoryConfig, generation: Int) {
        val origin = sessionOrigin(config)
        val lapsed = RenewalAnswer.Refused(FastoryIdentityRevocation(FastoryRevocationReason.EXPIRED))
        val provider = hostTokenProvider
        if (provider == null) {
            finishReexchange(lapsed, FastoryIdentityMode.HOST_TOKEN, origin, config, generation)
            return
        }
        val answered = AtomicBoolean(false)
        val answer = { providerAnswer: FastoryHostTokenResult ->
            if (answered.compareAndSet(false, true)) {
                Handler(Looper.getMainLooper()).post {
                    landProviderAnswer(providerAnswer, lapsed, origin, config, generation)
                }
            }
        }
        try {
            provider.provideHostTokenResult(answer)
        } catch (error: Exception) {
            answer(FastoryHostTokenResult.Unavailable)
        }
    }

    private fun landProviderAnswer(
        providerAnswer: FastoryHostTokenResult,
        lapsed: RenewalAnswer,
        origin: String,
        config: FastoryConfig,
        generation: Int,
    ) {
        if (generation != sessionGeneration.get()) return
        val jwt = when (providerAnswer) {
            FastoryHostTokenResult.Unavailable -> {
                finishReexchange(RenewalAnswer.Transient(), FastoryIdentityMode.HOST_TOKEN, origin, config, generation)
                return
            }
            FastoryHostTokenResult.Refused -> ""
            is FastoryHostTokenResult.Token -> providerAnswer.jwt.trim()
        }
        if (jwt.isEmpty()) {
            finishReexchange(lapsed, FastoryIdentityMode.HOST_TOKEN, origin, config, generation)
            return
        }
        WorkspaceResolver.rearmAfterNoVerdict()
        WorkspaceResolver.whenResolved(config) { outcome ->
            when (outcome) {
                is WorkspaceResolver.Outcome.Failure ->
                    finishReexchange(
                        RenewalAnswer.of(outcome),
                        FastoryIdentityMode.HOST_TOKEN, origin, config, generation,
                    )
                is WorkspaceResolver.Outcome.Success ->
                    DelegatedSessionClient.exchange(jwt, outcome.workspace.id, origin, config) { result ->
                        finishReexchange(
                            RenewalAnswer.of(result),
                            FastoryIdentityMode.HOST_TOKEN, origin, config, generation,
                        )
                    }
            }
        }
    }

    /**
     * What a renewal through the mode's own credential came back with, and the status the server
     * answered it with when it answered.
     */
    private sealed class RenewalAnswer {
        open val httpStatus: Int? get() = null
        open val retryAfterSeconds: Long? get() = null

        /** A `429` or a `5xx`: the server asked for time rather than refusing anything. */
        val serverPaced: Boolean get() = isServerPaced(httpStatus)

        class Renewed(val session: FastoryDelegatedSession) : RenewalAnswer()

        class Refused(
            val revocation: FastoryIdentityRevocation,
            override val httpStatus: Int? = null,
        ) : RenewalAnswer()

        /** No verdict was reached: nothing was refused. */
        class Transient(
            override val httpStatus: Int? = null,
            override val retryAfterSeconds: Long? = null,
        ) : RenewalAnswer()

        object Withheld : RenewalAnswer()

        companion object {
            fun isServerPaced(status: Int?): Boolean = status == 429 || (status != null && status in 500..599)

            /**
             * A re-exchange refused by the API is a refusal. One answered `429` or `5xx` reached no
             * verdict, like anything else it failed on, as a refresh grant's answer (SPEC § 2.6.3).
             */
            fun of(exchange: Result<FastoryDelegatedSession>): RenewalAnswer = exchange.fold(
                onSuccess = { Renewed(it) },
                onFailure = { error ->
                    val exception = error as? FastoryIdentifyException
                    if (exception?.code == FastoryIdentifyException.REJECTED && !isServerPaced(exception.httpStatus)) {
                        Refused(
                            FastoryIdentityRevocation(FastoryRevocationReason.REJECTED, exception.detailsCode),
                            exception.httpStatus,
                        )
                    } else {
                        Transient(exception?.httpStatus, exception?.retryAfterSeconds)
                    }
                },
            )

            fun of(bootstrap: WorkspaceResolver.Outcome.Failure): RenewalAnswer =
                if (bootstrap.reachedNoVerdict) {
                    Transient(bootstrap.httpStatus, bootstrap.retryAfterSeconds)
                } else if (bootstrap.code == FastoryLoadFailureClassifier.RATE_LIMITED_CODE || bootstrap.httpStatus == 429) {
                    Withheld
                } else {
                    of(Result.failure(FastoryIdentityExchangeClassifier.error(bootstrap.code)))
                }
        }
    }

    /**
     * Lands a renewal through the mode's own credential, in the mode the fan signed in with. An answer
     * that returns under an older generation is ignored: the fan it renews was signed out, replaced or
     * configured away in the meantime, and applying it would sign them back in. A renewal forgets the
     * token it presented rather than revoking it: that token is spent, and revoking it would end its
     * successor's family with it.
     */
    private fun finishReexchange(
        answer: RenewalAnswer,
        mode: FastoryIdentityMode,
        origin: String,
        config: FastoryConfig,
        generation: Int,
    ) {
        if (!renewalStillCurrent(generation)) return
        // A renewal an attempt to send activities asked for, which the server answered with a `429`
        // or a `5xx`, is paced like the same answer to that attempt's request: no one is signed out,
        // and the activities wait (SPEC § 14.3). Their own timer asks again once the server's delay
        // has run; a retry armed here would ask sooner. Every other renewal keeps its own reading.
        if (answer !is RenewalAnswer.Renewed && answer.serverPaced) {
            // The activities waiting on this renewal hold their triggers, whoever asked for it.
            renewalPacedForActivities = true
            if (renewalAskedByActivities) {
                keepTheLifecyclesRetry(answer.retryAfterSeconds)
                finishRenewal()
                return
            }
        }
        when (answer) {
            is RenewalAnswer.Renewed -> {
                val session = answer.session
                val resolved = FastoryResolvedIdentity(mode, session.fanId)
                val transition = FastoryIdentityRules.afterResolution(resolved, Fastory.identity)
                FastoryActivities.identityResolved(resolved, config)
                swapRefreshToken(null)
                applyTransition(transition, config) {
                    if (!storeAnswer(resolved, session, origin, generation)) return@applyTransition
                    adoptDelegatedSession(session, origin, config)
                    // A renewal through the credential is a fresh session whether or not the fan
                    // changed, so the live game re-reads it unconditionally (SPEC § 13.9).
                    FastorySessionPush.broadcast()
                    if (transition.emitsIdentityResolved) {
                        listener?.onIdentityResolved(resolved)
                    }
                    finishRenewal()
                }
            }
            is RenewalAnswer.Refused -> revokeDelegatedSession(answer.revocation, config) { finishRenewal() }
            RenewalAnswer.Withheld -> finishRenewal()
            is RenewalAnswer.Transient -> {
                // A failure that refused nothing keeps the identity and re-arms a bounded retry rather
                // than signing a fan out over a lost connection — the timer that fired this renewal is
                // spent, so without this the session would stay identified but never renew again.
                armDelegatedRenewalRetry(answer.retryAfterSeconds)
                finishRenewal()
            }
        }
    }

    /**
     * Drops a delegated session the SDK could not keep (SPEC § 5.3): erase, revoke the standing
     * answer, purge the persisted identity and the refresh token, land on anonymous, and tell the host
     * why. The one path that emits `onIdentityRevoked` — a host-driven `logout` never comes through
     * here. The refused token is erased and never revoked again: the server already ended its family.
     */
    private fun revokeDelegatedSession(
        revocation: FastoryIdentityRevocation,
        config: FastoryConfig,
        onDone: (() -> Unit)? = null,
    ) {
        val transition = FastoryIdentityRules.afterResolutionFailure(Fastory.identity)
        swapRefreshToken(null)
        FastoryActivities.erase()
        applyTransition(transition, config) {
            Fastory.identity = null
            // The standing answer was revoked, so a live game must re-ask and get `unavailable`,
            // which is how it learns the fan is gone (SPEC § 13.9).
            FastorySessionPush.broadcast()
            listener?.onIdentityRevoked(revocation)
            onDone?.invoke()
        }
    }

    /**
     * A `FanId` fan whose refresh token is gone — a reinstall, a restore — cannot be renewed: the fan
     * is signed out the way `logout()` does it, with no event, since nothing was refused and the host
     * signed no one out (SPEC § 2.6.3).
     */
    private fun signOutWithoutToken(config: FastoryConfig) {
        FastoryActivities.erase()
        applyTransition(FastoryIdentityRules.logout(Fastory.identity), config) {
            Fastory.identity = null
            FastorySessionPush.broadcast()
            finishRenewal()
        }
    }

    // One renewal at a time, under one generation

    /**
     * The generation the renewal in flight was started under, the fan it renews, and the callers
     * waiting for it. UI-thread-confined.
     */
    private var renewalInFlight: Int? = null
    private var renewalFan: FastoryResolvedIdentity? = null
    private var renewalOwedToCurrentFan = false
    private val renewalWaiters = mutableListOf<() -> Unit>()

    /** Whether an attempt to send activities asked for the renewal in flight, and whether the server paced it. */
    private var renewalAskedByActivities = false
    private var renewalPacedForActivities = false

    /** Whether one of the lifecycle's own renewals joined the renewal in flight rather than starting one. */
    private var renewalJoinedByLifecycle = false

    /** Whether the renewal owed to the fan who took over was asked for by the activities, and by the lifecycle. */
    private var renewalOwedToActivities = false
    private var renewalOwedToLifecycle = false

    /**
     * A renewal the activities paced arms no retry of its own; when the lifecycle wanted one
     * meanwhile and joined it, a retry is armed for the lifecycle, which then runs later under the
     * lifecycle's own reading.
     */
    private fun keepTheLifecyclesRetry(retryAfterSeconds: Long? = null) {
        if (renewalJoinedByLifecycle) armDelegatedRenewalRetry(retryAfterSeconds)
    }

    /**
     * Renews the session for an attempt to send activities that found none, or met a `401` (SPEC
     * § 14.3): the renewal § 2.6.3 describes, joined when one is already in flight. [onDone] learns
     * whether the server paced it with a `429` or a `5xx`.
     */
    internal fun renewForActivities(onDone: (paced: Boolean) -> Unit) {
        // A renewal already in flight was asked for by the lifecycle: joining it leaves its reading
        // of the answer as it was.
        if (renewalInFlight != sessionGeneration.get()) {
            renewalAskedByActivities = true
            renewalPacedForActivities = false
        } else if (renewalFan != identity) {
            // The activities asked for the fan now in force: the renewal owed to them is theirs.
            renewalOwedToActivities = true
        }
        renewDelegatedSessionNow {
            val paced = renewalPacedForActivities
            renewalPacedForActivities = false
            onDone(paced)
        }
        if (renewalInFlight == null) renewalAskedByActivities = false
    }

    private fun beginRenewal(generation: Int, onDone: (() -> Unit)?) {
        renewalPacedForActivities = false
        renewalJoinedByLifecycle = false
        renewalInFlight = generation
        renewalFan = identity
        onDone?.let { renewalWaiters += it }
    }

    private fun finishRenewal() {
        renewalInFlight = null
        renewalFan = null
        renewalOwedToCurrentFan = false
        renewalOwedToActivities = false
        renewalOwedToLifecycle = false
        renewalAskedByActivities = false
        renewalJoinedByLifecycle = false
        endLaunchWait()
        settleLaunchDecision()
        releaseRenewalWaiters()
    }

    /** The generation moved on: the renewal in flight answers into nothing, so nothing waits for it. */
    private fun abandonRenewals() {
        renewalInFlight = null
        renewalFan = null
        renewalOwedToCurrentFan = false
        renewalOwedToActivities = false
        renewalOwedToLifecycle = false
        renewalAskedByActivities = false
        renewalPacedForActivities = false
        renewalJoinedByLifecycle = false
        settleLaunchDecision()
        releaseRenewalWaiters()
    }

    /**
     * Asked by every step of a renewal before it writes anything. `identify` advances the generation
     * as it starts, not as it resolves: a renewal begun while it was in flight carries the current
     * generation, yet answers for the fan it replaced, so the fan is checked too. A renewal a newer
     * generation let go is already released; one a fan took over hands over to them.
     */
    private fun renewalStillCurrent(generation: Int): Boolean {
        if (generation != sessionGeneration.get()) return false
        if (identity != renewalFan) {
            renewTheFanWhoTookOver()
            return false
        }
        return true
    }

    /**
     * A renewal asked for the current fan while another fan's was in flight joined that one instead
     * of starting, and that one answered for nobody: it is still owed.
     */
    private fun renewTheFanWhoTookOver() {
        val owed = renewalOwedToCurrentFan
        val askedByActivities = renewalOwedToActivities
        val lifecycleAsked = renewalOwedToLifecycle
        val waiters = renewalWaiters.toList()
        renewalWaiters.clear()
        finishRenewal()
        if (!owed) {
            waiters.forEach { it() }
            return
        }
        if (askedByActivities) {
            renewalAskedByActivities = true
            renewalPacedForActivities = false
        }
        renewDelegatedSessionNow { waiters.forEach { it() } }
        if (renewalInFlight == null) renewalAskedByActivities = false
        // The lifecycle asked for that fan too: it joins the renewal owed to them.
        if (lifecycleAsked) renewDelegatedSessionNow(null)
    }

    private fun releaseRenewalWaiters() {
        val waiters = renewalWaiters.toList()
        renewalWaiters.clear()
        waiters.forEach { it() }
    }

    /** Every `logout()`, `identify` and replacing `configure` starts a new generation (SPEC § 2.6.3). */
    private fun startNewGeneration(): Int {
        val generation = sessionGeneration.incrementAndGet()
        abandonRenewals()
        endLaunchWait()
        return generation
    }

    // The launch wait (SPEC § 13.8.2)

    /** How long a token request and the hub's opening wait for a `FanId` fan's launch renewal. */
    private const val LAUNCH_WAIT_MS = 3_000L

    /** Whether a `FanId` fan's launch renewal is awaited. UI-thread-confined, like what follows. */
    private var launchWaitPending = false

    /**
     * Whether the launch has yet to decide if a restored `FanId` fan stays (SPEC § 14.2): its
     * renewal is in flight, however long it takes — the launch wait's 3 s bound does not decide it.
     * Written on the UI thread, read by an acceptance on the caller's.
     */
    @Volatile
    private var launchRenewalInFlight = false

    internal val launchDecisionPending: Boolean get() = launchRenewalInFlight

    private fun settleLaunchDecision() {
        if (!launchRenewalInFlight) return
        launchRenewalInFlight = false
        FastoryActivities.launchSettled()
    }
    private var launchBoundArmed = false
    private var launchBoundSerial = 0
    private val launchHubWaiters = mutableListOf<() -> Unit>()

    /** Numbers the launch waits begun, so a page loaded during one knows which answer it reads. */
    private var launchWait = 0

    /** The fan whose session each ended launch wait answered its held requests with, null with none. */
    private val launchWaitOutcomes = mutableMapOf<Int, String?>()

    /** From now on a page's request for the fan's token, and the hub's opening, wait for the launch renewal. */
    private fun beginLaunchWait() {
        if (!launchWaitPending) launchWait++
        launchWaitPending = true
        FastoryBridgeResponder.beginDeferringUserToken()
    }

    /** Bounds the launch wait to [LAUNCH_WAIT_MS], beginning it if it is not already pending. */
    private fun boundLaunchWait() {
        if (!launchWaitPending) beginLaunchWait()
        if (launchBoundArmed) return
        launchBoundArmed = true
        val serial = ++launchBoundSerial
        launchBoundSchedule(LAUNCH_WAIT_MS) {
            if (serial == launchBoundSerial) endLaunchWait()
        }
    }

    /**
     * Answers the waiting token requests with the answer in force now, and opens the waiting hubs on
     * the session in force now — signed in when the renewal landed, anonymous otherwise.
     */
    private fun endLaunchWait() {
        if (launchWaitPending) launchWaitOutcomes[launchWait] = currentSessionFan()
        launchWaitPending = false
        launchBoundArmed = false
        launchBoundSerial++
        FastoryBridgeResponder.endDeferringUserToken()
        val waiters = launchHubWaiters.toList()
        launchHubWaiters.clear()
        waiters.forEach { it() }
    }

    /**
     * Re-establishes what the stored identity and refresh token call for, on the UI thread: erases the
     * tokens stamped for another configuration, renews a rehydrated fan in the background — with its
     * refresh token for `FanId`, through the provider for `HostToken` — and erases a token that has no
     * `FanId` fan beside it (SPEC § 2.6.3, § 7.5).
     */
    private fun startLaunch(config: FastoryConfig, generation: Int) {
        if (generation != sessionGeneration.get() || config != Fastory.config || config.publishableKey == null) {
            endLaunchWait()
            return
        }
        sweepRefreshTokensOfOtherConfigurations(config, generation)
        val mode = identity?.mode
        if (mode == FastoryIdentityMode.FAN_ID && delegatedSessionToken == null) {
            boundLaunchWait()
            launchRenewalInFlight = true
            renewDelegatedSessionNow(null)
            if (renewalInFlight == null) settleLaunchDecision()
            return
        }
        endLaunchWait()
        reexchangeSessionlessHostTokenFan()
        if (mode != FastoryIdentityMode.FAN_ID) {
            eraseUnpairedRefreshToken(config, generation)
        }
    }

    private var sweptAccount: String? = null

    private fun sweepRefreshTokensOfOtherConfigurations(config: FastoryConfig, generation: Int) {
        val account = FastoryIdentityPersistence.stamp(config)
        if (sweptAccount == account) return
        val store = availableRefreshTokenStore() ?: return
        sweptAccount = account
        store.otherAccounts(keeping = account) { others ->
            if (generation != sessionGeneration.get() || config != Fastory.config) {
                if (sweptAccount == account) sweptAccount = null
                return@otherAccounts
            }
            for (other in others) {
                store.erase(other.account)
                FastoryIdentityPersistence.apiBaseUrlOfStamp(other.account)?.let { apiBaseUrl ->
                    DelegatedSessionClient.revoke(other.token, apiBaseUrl)
                }
            }
        }
    }

    /**
     * A token with no `FanId` fan beside it — the identity was lost to a reinstall, or the fan is a
     * `HostToken` one — renews no one: it is erased, and its family revoked.
     */
    private fun eraseUnpairedRefreshToken(config: FastoryConfig, generation: Int) {
        val account = FastoryIdentityPersistence.stamp(config)
        val store = availableRefreshTokenStore() ?: return
        store.read(account) { result ->
            if (generation != sessionGeneration.get()) return@read
            val pairing = FastoryIdentityPersistence.pairing(identity, result)
            if (pairing !is FastoryIdentityPersistence.Pairing.EraseToken) return@read
            store.erase(account)
            DelegatedSessionClient.revoke(pairing.token, config)
        }
    }

    /** Forgets everything tied to a delegated session and disarms its renewal. */
    private fun clearDelegatedSession(config: FastoryConfig?) {
        delegatedSessionToken = null
        delegatedOrigin = null
        FastoryIdentityPersistence.purge()
        letGoOfRefreshToken(config)
        // Bumping the generation is the disarm: the pending timer's guard no longer matches.
        resetRenewalBackoff()
        renewalGeneration++
    }

    /**
     * Erases the refresh token held and the one stored for [config], then revokes the family of the
     * one held, best effort and without waiting (SPEC § 2.6.3): the SDK is letting it go. A token held
     * unread is read and erased in one step on the store's executor, so what the launch read would
     * have found is revoked too. A token the server already ended is forgotten before this runs, so it
     * is never revoked twice.
     */
    private fun letGoOfRefreshToken(config: FastoryConfig?) {
        val held = swapRefreshToken(null)
        val configured = config?.takeIf { it.publishableKey != null }?.let(FastoryIdentityPersistence::stamp)
        availableRefreshTokenStore()?.let { store ->
            if (held != null && held.token == null) letGoOfUnreadRefreshToken(store, held)
            setOfNotNull(held?.account, configured).forEach { store.erase(it) }
        }
        held?.token?.let { DelegatedSessionClient.revoke(it, held.config) }
    }

    /** The configuration the launch last ran for. UI-thread-confined. */
    private var launchedConfig: FastoryConfig? = null

    /**
     * Restores a persisted delegated identity for this configuration once a [Context] is available,
     * then re-establishes the session behind it in the background. Called from [configure], [openGames]
     * and [openMembership]. No `onIdentityResolved` from the cache: it announces a resolution, and this
     * is a restoration. A `FanId` fan's token is awaited from here on, and held unread until the launch
     * read lands.
     *
     * An opening renews a `FanId` fan only when no launch has run for this configuration — a host
     * configured without a [Context] — or when it restored the fan itself: after a launch renewal that
     * failed on the network, the armed retry renews, never the opening. Every other opening runs the
     * launch, so a `HostToken` fan with no session re-exchanges through a provider registered since.
     */
    internal fun rehydratePersistedIdentity(context: Context, opening: Boolean = false) {
        if (FastoryAppContext.application == null) {
            FastoryAppContext.application = context.applicationContext
        }
        FastoryIdentityPersistence.attach(context)
        val config = config ?: return
        var restored = false
        if (identity == null) {
            FastoryIdentityPersistence.load(config)?.let { persisted ->
                identity = persisted
                restored = true
                if (persisted.mode == FastoryIdentityMode.FAN_ID) {
                    holdUnreadRefreshToken(config)
                    beginLaunchWait()
                }
            }
        }
        val alreadyLaunched = opening && !restored && launchedConfig == config
        if (alreadyLaunched && identity?.mode == FastoryIdentityMode.FAN_ID) return
        launchedConfig = config
        startLaunch(config, sessionGeneration.get())
    }

    /**
     * Declares one activity of the identified fan — an article read, a video watched, a presence at
     * the stadium — which Fastory credits the fan for (SPEC § 14). Returns at once, from any thread:
     * the activity waits on the device, at most 100 of them for at most 7 days, and is sent as soon
     * as it can be, network or not. An activity that earns no star is reported through
     * [FastoryEventsListener.onActivityNotCredited].
     *
     * [type] is free text, at most 255 UTF-16 code units, sent as given. [metadata] is a JSON
     * object — strings, finite numbers, booleans, null, lists and maps of the same, with string
     * keys — of at most 4,096 bytes once written as JSON.
     *
     * @throws IllegalStateException before [configure], as [openGames] does.
     * @throws FastoryActivityException with `fan_not_identified`, `invalid_activity_type` or
     * `invalid_activity_metadata`; nothing is queued then.
     */
    @Throws(FastoryActivityException::class)
    public fun trackActivity(type: String, metadata: Map<String, Any?> = emptyMap()) {
        val config = checkNotNull(config) { "Fastory.configure() must be called before trackActivity()" }
        // Read before the fan: a sign-out or a change of fan between the two refuses the call.
        val erasuresSeen = FastoryActivities.erasures()
        val fan = when (val current = identity) {
            null -> storedFanNotReadBackYet(config)
            else -> current
        }
        val fanId = fan?.fanId?.takeIf { fan.mode != FastoryIdentityMode.ANONYMOUS }
            ?: throw FastoryActivityException(FastoryActivityException.FAN_NOT_IDENTIFIED)
        if (!FastoryActivityRules.isValidType(type)) {
            throw FastoryActivityException(FastoryActivityException.INVALID_TYPE)
        }
        val canonical = FastoryActivityRules.canonicalMetadata(metadata)
            ?: throw FastoryActivityException(FastoryActivityException.INVALID_METADATA)
        val accepted = FastoryActivities.accept(
            ActivityOwner(fan.mode, fanId, FastoryIdentityPersistence.stamp(config)),
            type,
            canonical,
            erasuresSeen,
            metadata,
        )
        if (!accepted) throw FastoryActivityException(FastoryActivityException.FAN_NOT_IDENTIFIED)
    }

    /**
     * A fan stored by a previous launch, when the call comes before the SDK has read them back: the
     * call reads them itself rather than refusing (SPEC § 14.1). A read, never a write — and none at
     * all while the device has not been unlocked since it started.
     */
    private fun storedFanNotReadBackYet(config: FastoryConfig): FastoryResolvedIdentity? {
        if (!FastoryActivities.protectedDataAvailable()) return null
        FastoryAppContext.application?.let { FastoryIdentityPersistence.attach(it) }
        return FastoryIdentityPersistence.peek(config)
    }

    /**
     * Signs the fan out of Fastory only — the host application's own session is never touched.
     * Idempotent, and waits on no network call: a `FanId` fan's refresh token is erased at once and its
     * family revoked in the background, best effort. A renewal answer that lands after this call is
     * ignored rather than signing the fan back in.
     */
    public fun logout(callback: (() -> Unit)? = null) {
        onMainThread {
            // Before the renewals are let go: one an attempt was waiting for must find nothing to
            // send.
            FastoryActivities.erase()
            sessionGeneration.incrementAndGet()
            abandonRenewals()
            val transition = FastoryIdentityRules.logout(Fastory.identity)
            // A sign-out wins over a fanId login still in the system browser: answer it cancelled so
            // it cannot re-identify the fan after this logout has run.
            FanLoginClient.cancelPending()
            // Not `config?.let`: an unconfigured SDK still has a standing answer to revoke, and
            // gating the whole transition on a configuration is what let logout() keep it.
            applyTransition(transition, config) {
                Fastory.identity = null
                // logout() revoked the standing answer — a live game re-asks and gets `unavailable`
                // (SPEC § 13.9). The host gets no event: it made the call and already knows.
                FastorySessionPush.broadcast()
                callback?.invoke()
            }
            endLaunchWait()
        }
    }

    /**
     * [then] stores what the transition lands on — the identity, and the session the hub hands off.
     * The surface on screen reloads once [then] has run and the erasure has completed, so it loads
     * under that session, never under the previous fan's cookies (SPEC § 7).
     */
    internal fun applyTransition(
        transition: FastoryIdentityTransition,
        config: FastoryConfig?,
        then: () -> Unit,
    ) {
        // Before the erasure and outside its guard: revocation needs no configuration and no store,
        // and `logout()` revokes even when it has no session to erase (SPEC § 13.8.2).
        if (transition.revokesBridgeReplies) {
            FastoryBridgeResponder.revokeAll()
            clearDelegatedSession(config)
        }
        val fanBefore = identity?.fanId
        var pending = 1
        var erased = false
        fun settle() {
            if (--pending == 0) reloadPresentedSurface(fanBefore, erased)
        }
        if (transition.erasesStorage && config != null) {
            erased = true
            identityGeneration++
            pageGeneration++
            // All of them were built before this transition, so they hold the previous fan's
            // rendered page.
            discardWarmPages()
            pending++
            requireMainThread("applyTransition")
            // Counted once, by whichever ends it first, the erasure's completion or its bound; both
            // run on the main thread. A [Runnable] posted by [erasureBoundSchedule] cannot be
            // withdrawn, so a bound that comes after the completion, or after a reset, finds nothing
            // left to count.
            val epoch = erasureEpoch
            var counted = true
            fun stopCounting() {
                if (!counted || epoch != erasureEpoch) return
                counted = false
                erasuresRunning--
            }
            var reloadsAtBound: Int? = null
            erasuresRunning++
            erasureBoundSchedule(ERASURE_BOUND_MS) {
                if (epoch != erasureEpoch) return@erasureBoundSchedule
                reloadsAtBound = identityReloads
                stopCounting()
                reloadIfOwed()
            }
            eraseWebsiteData(FastoryIdentityStorage.origins(config)) {
                stopCounting()
                // Again once the erasure is done: a page that started loading while it ran may
                // have read the previous fan's cookies.
                pageGeneration++
                // A reload let through once the bound passed ran inside this erasure, which may
                // have removed the session that page adopted. The transition has already landed,
                // so with no fan in force `settle` sees no change and reloads nothing for it.
                if (reloadsAtBound.let { it != null && it != identityReloads }) reloadOwed = true
                settle()
            }
        }
        then()
        settle()
    }

    /**
     * The surface on screen, hub or panel, follows the identified fan (SPEC § 2.6.1, § 7): it
     * reloads when the transition changed *which* fan is identified, or when its erasure removed the
     * web data of a fan still identified once it ends, whatever the mode — the same fan reached in
     * another mode, or identified again while a sign-out erased — and only then: the hub through the
     * session handoff [resolveHub] mints, the panel on the address it was opened at, whose page asks
     * the bridge for the session again. Anonymous and not identified both carry no `fanId`, so
     * moving between them reloads nothing, and neither does the same fan identified again in the
     * same mode or renewed, which erase nothing. A game learns the change from the session-change
     * signal.
     *
     * A reload decided while another erasure still runs waits for it, and the surface reloads once,
     * when the last erasure ends.
     */
    private fun reloadPresentedSurface(fanBefore: String?, erased: Boolean) {
        if (identity?.fanId != fanBefore || (erased && identity?.fanId != null)) reloadOwed = true
        reloadIfOwed()
    }

    internal fun reloadIfOwed() {
        requireMainThread("reloadIfOwed")
        if (!reloadOwed || erasuresRunning > 0) return
        reloadOwed = false
        val surface = presentedSurfaceRef?.get() as? FastoryHubActivity ?: return
        identityReloads++
        surface.reloadAfterIdentityChange()
    }

    private fun requireMainThread(function: String) {
        if (Looper.myLooper() != Looper.getMainLooper()) offMainThread(function)
    }

    private fun onMainThread(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            Handler(Looper.getMainLooper()).post(block)
        }
    }

    /**
     * Called by the container Activity as it is created, before it builds anything — so a surface
     * the host has already asked to close never renders. Returns null when [close] arrived during
     * the launch, which is the Activity's cue to finish itself; otherwise the launch this
     * presentation answers for, which the Activity hands back to [releaseHubPresentation] when it is
     * over.
     *
     * A container the platform rebuilds does not come through here: it carries the launch it
     * continues and goes through [resumeHubPresentation], since the reservation never left it.
     *
     * [presentedSurfaceRef] is taken here rather than at [notifyHubOpened] because a surface
     * configured by key spends the whole `/sdk/auth/bootstrap` round trip on screen before it
     * opens — a `close()` in that window used to find nothing to finish.
     */
    internal fun claimHubPresentation(activity: Activity): Int? {
        // A container arriving with no saved state while another was suspended: the platform
        // dropped the record that would have resumed it, so that presentation is over before this
        // one begins — and gets a launch of its own, so a close() aimed at the lost one cannot reach
        // it.
        if (suspendedPresentation != null) {
            endSuspendedPresentation()
            ++surfaceLaunch
        }
        if (closeRequestedWhileLaunching) {
            closeRequestedWhileLaunching = false
            surfaceIsPresentedOrLaunching = false
            return null
        }
        surfaceIsPresentedOrLaunching = true
        presentedSurfaceRef = WeakReference(activity)
        return surfaceLaunch
    }

    /**
     * Frees the slot [claimHubPresentation] took, so the next opening is not a silent no-op.
     *
     * Keyed on the launch, not on the Activity. A surface gives its slot back the moment it is
     * dismissed, while the platform destroys it on its own schedule — seconds later when the host
     * beneath is slow to settle — and in between the fan may have asked for, and got, the next one.
     * A release matched on the Activity instance could not tell that late destruction from the live
     * surface's own; one matched on the launch ignores it, because the opening has moved the counter
     * on.
     */
    internal fun releaseHubPresentation(presentation: Int) {
        if (presentation != surfaceLaunch) return
        presentedSurfaceRef = null
        surfaceIsPresentedOrLaunching = false
    }

    internal fun suspendHubPresentation(presentation: Int, surface: FastorySurface, opened: Boolean) {
        if (presentation != surfaceLaunch) return
        presentedSurfaceRef = null
        suspendedPresentation = SuspendedPresentation(presentation, surface, opened)
    }

    /**
     * A game sheet whose `gameOpened` the host has heard, torn down with a surface the platform is
     * rebuilding: its `gameClosed` is owed by that presentation now — the sheet restored with the
     * surface takes it back, anything that ends the presentation first emits it, ahead of the
     * surface's own closing event. False when no presentation is suspended, and the sheet emits it
     * itself.
     */
    internal fun suspendGamePresentation(): Boolean {
        val suspended = suspendedPresentation ?: return false
        suspended.gameOpened = true
        return true
    }

    /**
     * Hands a rebuilt container the presentation its predecessor left: whether the host has already
     * heard it open, or null when that presentation is over and the instance must finish without a
     * word.
     */
    internal fun resumeHubPresentation(activity: Activity, presentation: Int): Boolean? {
        val suspended = suspendedPresentation
        if (suspended == null || suspended.launch != presentation || presentation != surfaceLaunch) {
            return null
        }
        suspendedPresentation = null
        presentedSurfaceRef = WeakReference(activity)
        return suspended.opened
    }

    private fun endSuspendedPresentation() {
        val suspended = suspendedPresentation ?: return
        suspendedPresentation = null
        if (suspended.gameOpened) notifyGameClosed()
        when {
            !suspended.opened -> releaseHubPresentation(suspended.launch)
            suspended.surface == FastorySurface.MEMBERSHIP ->
                notifyMembershipClosed(suspended.launch)
            else -> notifyHubClosed(suspended.launch)
        }
    }

    /// [fanzoneSlug] is the resolved one: configured by key, it is only known once the API answers.
    internal fun notifyHubOpened(activity: Activity, fanzoneSlug: String) {
        presentedSurfaceRef = WeakReference(activity)
        listener?.onHubOpened(fanzoneSlug)
    }

    internal fun notifyHubClosed(presentation: Int) {
        releaseHubPresentation(presentation)
        listener?.onHubClosed()
    }

    internal fun notifyMembershipOpened(activity: Activity) {
        presentedSurfaceRef = WeakReference(activity)
        listener?.onMembershipOpened()
    }

    /**
     * The reservation comes back **before** the host hears about the closing. Android destroys a
     * finishing Activity only once the one beneath it has settled, which can take seconds, and a
     * host reopening the panel from its own closing callback — the ordinary way to reach this —
     * must find the slot free, or its tap opens nothing at all.
     */
    internal fun notifyMembershipClosed(presentation: Int) {
        releaseHubPresentation(presentation)
        listener?.onMembershipClosed()
    }

    internal fun resetHubPresentationForTesting() {
        presentedSurfaceRef = null
        suspendedPresentation = null
        surfaceIsPresentedOrLaunching = false
        closeRequestedWhileLaunching = false
    }

    internal fun resetForTesting() {
        config = null
        listener = null
        identity = null
        delegatedSessionToken = null
        delegatedOrigin = null
        identityGeneration = 0
        pageGeneration = 0
        erasureEpoch++
        erasuresRunning = 0
        reloadOwed = false
        identityReloads = 0
        sessionGeneration.incrementAndGet()
        renewalGeneration++
        synchronized(refreshTokenLock) {
            heldRefreshToken = null
            installedRefreshTokenStore = null
        }
        sweptAccount = null
        launchedConfig = null
        renewalInFlight = null
        renewalFan = null
        renewalOwedToCurrentFan = false
        renewalOwedToActivities = false
        renewalOwedToLifecycle = false
        renewalWaiters.clear()
        renewalAskedByActivities = false
        renewalPacedForActivities = false
        renewalJoinedByLifecycle = false
        launchRenewalInFlight = false
        launchWaitPending = false
        launchWait = 0
        launchWaitOutcomes.clear()
        launchBoundArmed = false
        launchBoundSerial++
        launchHubWaiters.clear()
        renewalSchedule = DEFAULT_SCHEDULE
        renewalJitterUnit = { 0.0 }
        resetRenewalBackoff()
        launchBoundSchedule = DEFAULT_SCHEDULE
        erasureBoundSchedule = DEFAULT_SCHEDULE
        discardWarmPages()
        failedWarmWebViews.clear()
        // The registration below is made on one application context while the flag guarding it is
        // process-wide, so a reset that kept it armed would leave the next configuration listening
        // on a context that is gone.
        trimCallbacksRegistered = false
        resetHubPresentationForTesting()
        hostIsOnScreen = DEFAULT_HOST_IS_ON_SCREEN
        whenHostComesOnScreen = DEFAULT_WHEN_HOST_COMES_ON_SCREEN
        eraseWebsiteData = FastoryWebsiteDataEraser::erase
        answerWillLand = {}
        offMainThread = DEFAULT_OFF_MAIN_THREAD
        hostObserverArmed = false
        WorkspaceResolver.reset()
        WorkspaceResolver.performRequest = WorkspaceResolver.DEFAULT_PERFORM_REQUEST
        WorkspaceResolver.applicationId = null
        FastoryBridgeResponder.revokeAll()
        FastoryActivities.resetForTesting()
    }

    internal fun notifyGameOpened(slug: String) {
        listener?.onGameOpened(slug)
    }

    internal fun notifyGameClosed() {
        listener?.onGameClosed()
    }

    internal fun notifyBridgeMessage(type: String, payload: Map<String, Any?>) {
        listener?.onBridgeMessage(type, payload)
    }

    internal fun notifySurfaceLoadFailed(failure: FastoryLoadFailure) {
        listener?.onSurfaceLoadFailed(failure)
    }

    internal fun notifyActivityNotCredited(notCredited: FastoryActivityNotCredited) {
        listener?.onActivityNotCredited(notCredited)
    }

    /**
     * What the SDK answers the next time a web surface asks for [type] over the bridge (SPEC §13.8) —
     * the fan token a game requests from its host page, in the place of the host page it does not have.
     *
     * Standing rather than resolved on demand: the game asks while it boots, so an answer that had to
     * be fetched would stall its first paint, and §13.5 forbids network or disk on this path anyway.
     * Set it before opening a game; null clears it, and a cleared type is answered with an explicit
     * failure rather than with silence.
     *
     * A payload that cannot be encoded as JSON is refused and the current answer left as it was —
     * non-throwing, and traced at debug level.
     */
    public fun setBridgeReply(type: FastoryBridgeRequestType, payload: Map<String, Any?>?) {
        FastoryBridgeResponder.setReply(type, payload)
        // The host changed the answer by hand — set or cleared. A live game re-asks and adopts the
        // new value, or gets `unavailable` on a clear (SPEC § 13.9). No-op when no game is open.
        FastorySessionPush.broadcast()
    }

    internal fun openExternalBrowser(context: Context, url: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            listener?.onExternalLink(url)
        } catch (_: ActivityNotFoundException) {
        }
    }

    /**
     * One prepared page per surface, kept between presentations (SPEC § 2.1).
     *
     * Keyed rather than held in a field apiece: the hub's rules and the panel's are the same rules,
     * and the one thing that keeps two resident pages apart is which slot each is read from — a hub
     * handed the panel's page would open the workspace's bot under the games entry, and stash it
     * back over the hub's on the way out.
     */
    private val warmPages = mutableMapOf<FastorySurface, WarmPage>()

    /**
     * A page prepared ahead of a presentation, with everything that presentation needs to decide
     * whether it may use it.
     *
     * [config] is the configuration the page was loaded under — never the current one. A teardown at
     * [configure] time cannot be enough on its own: a page can be **re-stashed after it ran**, by an
     * Activity destroyed after a re-configure, and it comes back holding the previous workspace. The
     * stamp is what makes the check total — a page is reusable only for the configuration it was
     * rendered for, whenever it was put there.
     */
    private class WarmPage(
        val webView: WebView,
        /**
         * The address the page was **asked for** — never wherever it ended up, which the fan's own
         * navigation moves. A presentation reuses it only for the address it is asking for: the
         * same surface at two addresses is two documents, and the panel opened on a sequence is
         * exactly that.
         */
        val url: String?,
        val config: FastoryConfig,
        var loadStarted: Boolean,
        var didCommit: Boolean,
        /**
         * The session the page read, stamped when it started loading and carried with it like
         * [config] — never the one in force when it is put in the slot.
         *
         * The panel's page asks for the fan's session once, when it loads, and is reused on its
         * address alone: a page that read none would open the fan who has since signed in, or
         * whose session has since landed, as anonymous (SPEC § 3.5). Read at stash time instead, a
         * panel on screen while the same fan's session lands — which nothing reloads — would go
         * back stamped with a session its page never had. The hub reads only the stamp's
         * [PageSession.generation]: a fan with a session reopens it through a handoff address its
         * warm page never has, but one whose handoff could not be minted opens it on the plain
         * address, and that page must still not outlive an erasure.
         */
        val session: PageSession = currentPageSession(),
    )

    /** What a page's request for the fan's session reads (SPEC § 3.5, § 13.8.2). */
    internal sealed interface PageSession {
        /**
         * The [pageGeneration] when the page started loading. An erasure since then means the
         * page may hold the previous fan's rendered screen, even under an address an anonymous
         * opening asks for, so it is never presented again.
         */
        val generation: Int

        /** The fan whose session stood when the page started loading, null with none. */
        data class Read(val fan: String?, override val generation: Int) : PageSession

        /**
         * Loaded while a launch wait held those requests: the page reads whatever that wait ends
         * with, which is not known yet.
         */
        data class AwaitingLaunch(val wait: Int, override val generation: Int) : PageSession
    }

    /**
     * The fan whose session a page loaded now could read: the identified fan once a delegated
     * session stands for them, null before that. An identity without a `fanId` still has a
     * session, so it reads as an empty name rather than as none.
     */
    private fun currentSessionFan(): String? =
        if (delegatedSessionToken == null) null else (identity?.fanId ?: "")

    /** The stamp of a page that starts loading now. */
    internal fun currentPageSession(): PageSession =
        if (launchWaitPending) {
            PageSession.AwaitingLaunch(launchWait, pageGeneration)
        } else {
            PageSession.Read(currentSessionFan(), pageGeneration)
        }

    /**
     * Whether a page stamped [stamp] holds the session in force now. One whose launch wait is still
     * pending does: its request is held, and will be answered as a page loaded now would.
     */
    private fun readsCurrentSession(stamp: PageSession): Boolean = when (stamp) {
        is PageSession.Read -> stamp.fan == currentSessionFan()
        is PageSession.AwaitingLaunch ->
            !launchWaitOutcomes.containsKey(stamp.wait) ||
                launchWaitOutcomes[stamp.wait] == currentSessionFan()
    }

    private val failedWarmWebViews = mutableListOf<WebView>()
    private var trimCallbacksRegistered = false

    /**
     * A page handed to a presentation, with everything that presentation needs to decide whether to
     * put it on screen as it stands.
     */
    internal data class WarmSurfacePage(
        val webView: WebView,
        val url: String?,
        val hasCommitted: Boolean,
        val isLoading: Boolean,
        /** What the page read when it loaded, for the presentation to carry back to the slot. */
        val session: PageSession,
    ) {
        /**
         * Decided on the address, never on the arguments the opening carried: a page warm on the
         * panel's default screen is not the sequence the fan asked for, and one already warm on that
         * sequence is as reusable as the default is to a bare call. Stated this way, the next
         * parameter to reach one of these addresses is covered by it.
         *
         * The address joins the older rule rather than replacing it: a page with neither a commit
         * nor a load in flight is a blank WebView no callback will ever fire for, so a matching
         * address is not enough on its own.
         */
        fun isReusableFor(url: String): Boolean = (hasCommitted || isLoading) && this.url == url
    }

    private val DEFAULT_HOST_IS_ON_SCREEN: () -> Boolean = {
        ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    }

    private val DEFAULT_WHEN_HOST_COMES_ON_SCREEN: (() -> Unit) -> Unit = { callback ->
        val lifecycle = ProcessLifecycleOwner.get().lifecycle
        lifecycle.addObserver(object : LifecycleEventObserver {
            override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
                if (event != Lifecycle.Event.ON_START) return
                lifecycle.removeObserver(this)
                callback()
            }
        })
    }

    internal var hostIsOnScreen: () -> Boolean = DEFAULT_HOST_IS_ON_SCREEN

    internal var whenHostComesOnScreen: (() -> Unit) -> Unit = DEFAULT_WHEN_HOST_COMES_ON_SCREEN

    private var hostObserverArmed = false

    private fun warmUpOnceTheHostIsOnScreen(appContext: Context) {
        // Nothing asked for is nothing to wait for: no page, and no observer left armed for one.
        if (config?.surfacesToPrewarm.isNullOrEmpty()) return
        if (hostIsOnScreen()) {
            preloadSurfaces(appContext)
            return
        }
        if (hostObserverArmed) return
        hostObserverArmed = true
        whenHostComesOnScreen {
            if (!hostObserverArmed) return@whenHostComesOnScreen
            hostObserverArmed = false
            preloadSurfaces(appContext)
        }
    }

    /**
     * Prepares the surfaces the current configuration asks for, on the one trigger the hub has
     * always used — the host's first screen.
     *
     * The hub alone unless the host asks for more (SPEC § 2.1): a prepared page is a WebView and a
     * renderer process resident from launch on, with the requests its page makes, so a host that
     * never opens the panel must not pay for one.
     */
    internal fun preloadSurfaces(context: Context) {
        val config = config ?: return
        if (config.surfacesToPrewarm.isEmpty()) return
        if (surfaceIsPresentedOrLaunching || presentedSurfaceRef?.get() != null) return
        val appContext = context.applicationContext
        config.staticHubUrl?.let { hubUrl ->
            // The deprecated slug path names a fanzone and never a workspace, so the hub is all it
            // can have asked for (SPEC § 3.5).
            prepareWarmPage(FastorySurface.HUB, appContext, hubUrl, config)
            return
        }
        val generation = identityGeneration
        WorkspaceResolver.whenResolved(config) { outcome ->
            val workspace = (outcome as? WorkspaceResolver.Outcome.Success)?.workspace
                ?: return@whenResolved
            warmUpSurfaces(appContext, workspace, config, generation)
        }
    }

    private fun warmUpSurfaces(
        appContext: Context,
        workspace: WorkspaceResolver.Workspace,
        config: FastoryConfig,
        generation: Int,
    ) {
        if (config != Fastory.config ||
            surfaceIsPresentedOrLaunching || presentedSurfaceRef?.get() != null ||
            generation != identityGeneration
        ) {
            return
        }
        if (!hostIsOnScreen()) {
            warmUpOnceTheHostIsOnScreen(appContext)
            return
        }
        val surfaces = config.surfacesToPrewarm
        if (FastorySurface.HUB in surfaces) {
            prepareWarmPage(FastorySurface.HUB, appContext, config.hubUrl(workspace.slug), config)
        }
        if (FastorySurface.MEMBERSHIP in surfaces) {
            prepareWarmPage(
                FastorySurface.MEMBERSHIP,
                appContext,
                config.membershipUrl(workspace.id),
                config,
            )
        }
    }

    private fun prepareWarmPage(
        surface: FastorySurface,
        appContext: Context,
        url: String,
        config: FastoryConfig,
    ) {
        // Already warm — nothing to do, and doing it anyway is what SPEC § 2.1 forbids on an equal
        // re-configure: the rendered page would be replaced by one still loading, so a harmless call
        // would be paid for as a cold open.
        if (warmPages[surface] != null) return
        // A page still inside a finished container comes back to this slot, at the next opening or
        // at that container's destruction; one prepared now would take its place.
        if (warmPageHolders[surface]?.get() != null) return
        val webView = createWebView(MutableContextWrapper(appContext))
        // Kicks off game discovery as soon as the warm hub has rendered, and drops the page when the
        // warm-up failed (SPEC § 9.1).
        webView.webViewClient = FastoryWarmUpClient(surface)
        warmPages[surface] = WarmPage(webView, url, config, loadStarted = true, didCommit = false)
        webView.loadUrl(url)
    }

    internal fun obtainWebView(surface: FastorySurface, activity: Activity): WarmSurfacePage {
        if (warmPages[surface] == null) warmPageHolders.remove(surface)?.get()?.handOverPage()
        // Nothing warm is not a mismatch. Discarding on an empty slot would flush the preloader on
        // every cold open, throwing away the games discovered from the very hub that is opening —
        // this runs on presentation, when the slot has just been emptied or was never filled.
        val resident = warmPages[surface]
        if (resident != null && resident.config != config) {
            // Rendered for another configuration: presenting it under the current one is the
            // whole defect, so it is dropped rather than handed over (SPEC § 2.1).
            discardWarmPage(surface)
        } else if (resident != null && resident.session.generation != pageGeneration) {
            // Loaded before an erasure: a page stashed after the discard that erasure ran — closed
            // while it was still erasing — would bring the previous fan's screen back.
            discardWarmPage(surface)
        } else if (
            resident != null &&
            surface == FastorySurface.MEMBERSHIP &&
            !readsCurrentSession(resident.session)
        ) {
            discardWarmPage(surface)
        }
        warmPages.remove(surface)?.let { page ->
            (page.webView.context as MutableContextWrapper).baseContext = activity
            page.webView.onResume()
            return WarmSurfacePage(
                page.webView,
                url = page.url,
                hasCommitted = page.didCommit,
                isLoading = page.loadStarted && !page.didCommit,
                session = page.session,
            )
        }
        return WarmSurfacePage(
            createWebView(MutableContextWrapper(activity)),
            url = null,
            hasCommitted = false,
            isLoading = false,
            session = currentPageSession(),
        )
    }

    /**
     * [presentation] is the launch the page was presented for. A container is destroyed on the
     * platform's schedule, possibly after the fan has asked for — and got — the next one, and a page
     * that late must not enter the slot once its own surface has been opened again: it would replace
     * what the newer presentation put there, or be handed to the one after it in place of a fresher
     * page. The other surface opening in between touches another slot and supersedes nothing.
     */
    internal fun stashWebView(
        webView: WebView,
        surface: FastorySurface,
        url: String?,
        config: FastoryConfig,
        presentation: Int,
        hasCommitted: Boolean,
        session: PageSession = currentPageSession(),
    ) {
        if ((latestLaunchBySurface[surface] ?: presentation) > presentation) {
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.destroy()
            return
        }
        stashWebView(webView, surface, url, config, hasCommitted, session)
    }

    /**
     * [config] is the one the page was **loaded** under, which the caller holds and the SDK may no
     * longer have: an Activity destroyed after a re-configure is exactly the case this parameter
     * exists for, and reading [Fastory.config] here would bless the stale page instead of catching it.
     *
     * [surface] is the slot it goes back into. Stashed over the other's it would open under the
     * wrong entry point.
     *
     * [url] is the address the surface **asked for**, and it travels for a third reason of its own:
     * [WebView.getUrl] is wherever the page ended, which a fan browsing the hub moves at will. Read
     * off the page, the slot would come back stamped with a deep address no opening ever asks for,
     * and every reopening would reload a document already rendered.
     *
     * [session] is what the page read when it loaded, carried for the reason [config] is: the
     * session in force now may have landed after the page asked. It defaults to a page loaded now.
     */
    internal fun stashWebView(
        webView: WebView,
        surface: FastorySurface,
        url: String?,
        config: FastoryConfig,
        hasCommitted: Boolean,
        session: PageSession = currentPageSession(),
    ) {
        val wrapper = webView.context as? MutableContextWrapper ?: run {
            webView.destroy()
            return
        }
        (webView.parent as? ViewGroup)?.removeView(webView)
        // Drop the activity-bound clients so the stashed WebView cannot leak the Activity.
        webView.webViewClient = WebViewClient()
        webView.webChromeClient = null
        wrapper.baseContext = wrapper.baseContext.applicationContext
        webView.onPause()
        // A page pushed out of the slot is unreachable the instant the entry moves, and it keeps its
        // renderer process alive until destroy() — Swift's ARC releases the iOS equivalent for free,
        // which is why only this platform has ever leaked one here.
        val resident = warmPages[surface]?.webView
        if (resident !== webView) resident?.destroy()
        warmPages[surface] = WarmPage(
            webView,
            url = url,
            config = config,
            loadStarted = hasCommitted,
            didCommit = hasCommitted,
            session = session,
        )
    }

    internal fun holdWarmPage(surface: FastorySurface, container: FastoryHubActivity) {
        warmPageHolders[surface] = WeakReference(container)
    }

    internal fun forgetWarmPageHolder(container: FastoryHubActivity) {
        warmPageHolders.values.removeAll { it.get().let { held -> held == null || held === container } }
    }

    internal fun discardWarmPage(surface: FastorySurface) {
        emptyWarmSlot(surface)?.destroy()
    }

    private fun discardWarmPages() {
        discardWarmPage(FastorySurface.HUB)
        discardWarmPage(FastorySurface.MEMBERSHIP)
        // A finished container's page is as out of date as the slots', and the next opening would
        // be handed it.
        warmPageHolders.values.mapNotNull { it.get() }.forEach { it.discardPage() }
        warmPageHolders.clear()
    }

    internal fun warmPageDidFail(webView: WebView, surface: FastorySurface) {
        if (warmPages[surface]?.webView !== webView) return
        emptyWarmSlot(surface)
        failedWarmWebViews.add(webView)
    }

    internal fun releaseFailedWarmWebView(webView: WebView) {
        if (failedWarmWebViews.remove(webView)) webView.destroy()
    }

    internal fun warmPageDidCommit(webView: WebView, surface: FastorySurface) {
        val page = warmPages[surface] ?: return
        if (page.webView !== webView) return
        page.didCommit = true
    }

    /**
     * Empties one slot and hands back whatever was in it, so a caller that has to destroy the page
     * and one that has to keep it alive a turn longer share the same bookkeeping.
     *
     * The preloaded games were discovered from the hub's own page: losing it loses them. Nothing
     * hangs off the panel's, so emptying that slot must leave the pool alone — it would throw away
     * exactly what the fan is about to tap, for a surface that lists no games at all.
     */
    private fun emptyWarmSlot(surface: FastorySurface): WebView? {
        val page = warmPages.remove(surface)
        if (surface == FastorySurface.HUB) GamePreloader.flush()
        return page?.webView
    }

    // Warm game webviews live in GamePreloader: games are preloaded from the hub's own
    // game list, and a played game is rebuilt fresh right after its sheet closes.

    @SuppressLint("SetJavaScriptEnabled")
    internal fun createWebView(wrapper: MutableContextWrapper): WebView {
        val webView = WebView(wrapper)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
        }
        // Every SDK WebView speaks the bridge — hub, game sheet and preloaded games alike, since
        // all three are built here. Receive-only: it adds a channel, it changes no navigation.
        FastoryBridge.attach(webView)
        // Placeholder client keeps redirects in place while detached; the hub activity
        // installs the UrlPolicy-aware clients when it attaches the WebView.
        webView.webViewClient = WebViewClient()
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, true)
        }
        return webView
    }

    private fun registerTrimCallbacksOnce(appContext: Context) {
        if (trimCallbacksRegistered) return
        trimCallbacksRegistered = true
        appContext.registerComponentCallbacks(object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                if (level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE) {
                    // Every resident WebView is one to give back when the system asks.
                    discardWarmPages()
                }
            }

            override fun onConfigurationChanged(newConfig: Configuration) {}

            @Deprecated("Deprecated in ComponentCallbacks")
            override fun onLowMemory() {
                discardWarmPages()
            }
        })
    }
}

/**
 * The delays of a renewal retry (SPEC § 2.6.3): 30 seconds after the first attempt that reached no
 * verdict, doubled after each one that follows, never above 5 minutes, drawn up to a fifth shorter so
 * that devices behind one address do not come back at the same second. A `Retry-After` in seconds is
 * a floor, read up to an hour and drawn up to a fifth longer for the same reason.
 */
internal object FastoryRenewalBackoff {
    const val FIRST_DELAY_MS = 30_000L
    const val MAX_DELAY_MS = 300_000L
    const val MAX_RETRY_AFTER_SECONDS = 3_600L
    const val JITTER = 0.2

    /** [unit] is drawn in [0, 1]; 0 gives the delay itself, 1 the widest spread. */
    fun delayMs(failuresInARow: Int, retryAfterSeconds: Long?, unit: Double): Long {
        val spread = unit.coerceIn(0.0, 1.0)
        var nominal = FIRST_DELAY_MS
        repeat((failuresInARow - 1).coerceAtLeast(0)) {
            nominal = (nominal * 2).coerceAtMost(MAX_DELAY_MS)
        }
        val drawn = (nominal * (1 - JITTER * spread)).toLong()
        if (retryAfterSeconds == null) return drawn
        return maxOf(drawn, (retryAfterSeconds.coerceAtMost(MAX_RETRY_AFTER_SECONDS) * 1_000.0 * (1 + JITTER * spread)).toLong())
    }

    /** A `Retry-After` given in seconds. An HTTP date is not read: it would trust the device's clock. */
    fun seconds(header: String?): Long? = header?.trim()?.toLongOrNull()?.takeIf { it >= 0 }
}
