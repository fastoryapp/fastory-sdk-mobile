package com.fastory.sdk

import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebStorage

/**
 * The identity a host asks the SDK to resolve. See `SPEC.md` § 2.6.
 *
 * [FanId] carries no argument on purpose — it is a Fastory *login* through the system browser, not
 * an identifier the host supplies. [HostToken] is the opposite: the partner already authenticated
 * the fan, so nothing is typed and no browser opens.
 *
 * A sealed class rather than a flag bag, so constructing more than one mode is impossible by
 * construction instead of rejected at runtime.
 */
public sealed class FastoryIdentity {
    public object Anonymous : FastoryIdentity()

    public object FanId : FastoryIdentity()

    public data class HostToken(val jwt: String) : FastoryIdentity()

    internal val mode: FastoryIdentityMode
        get() = when (this) {
            is Anonymous -> FastoryIdentityMode.ANONYMOUS
            is FanId -> FastoryIdentityMode.FAN_ID
            is HostToken -> FastoryIdentityMode.HOST_TOKEN
        }
}

/** [wireName] is the string that crosses the platform channel (SPEC § 5.2). */
public enum class FastoryIdentityMode(internal val wireName: String) {
    ANONYMOUS("anonymous"),
    FAN_ID("fanId"),
    HOST_TOKEN("hostToken"),
    ;

    internal companion object {
        fun fromWireName(value: String?): FastoryIdentityMode? =
            entries.firstOrNull { it.wireName == value }
    }
}

/**
 * @property fanId always null for [FastoryIdentityMode.ANONYMOUS]: the device visitor is minted per
 * origin by the web page, so the native side never sees it (SPEC § 2.6.2).
 */
public data class FastoryResolvedIdentity(
    val mode: FastoryIdentityMode,
    val fanId: String? = null,
) {
    internal companion object {
        val ANONYMOUS = FastoryResolvedIdentity(FastoryIdentityMode.ANONYMOUS, null)
    }
}

/**
 * Every identify failure of SPEC § 5.4, carried as its machine-readable [code].
 *
 * @property detailsCode the API's own code when the failure is a refusal that named one
 * (`identify_rejected`); null otherwise. It crosses the channel as `details.code` so a host branches
 * on the API's reason without parsing a message.
 */
public class FastoryIdentifyException(
    public val code: String,
    message: String? = null,
    public val detailsCode: String? = null,
) : Exception(message ?: code) {

    /** The status the server answered the exchange with, when it answered one. */
    internal var httpStatus: Int? = null

    internal var retryAfterSeconds: Long? = null

    internal companion object {
        const val MODE_UNAVAILABLE = "identify_mode_unavailable"
        const val INVALID_IDENTITY_MODE = "invalid_identity_mode"
        const val INVALID_HOST_TOKEN = "invalid_host_token"
        const val INVALID_APPLICATION_ID = "invalid_application_id"
        const val LOGIN_CANCELLED = "login_cancelled"
        const val REJECTED = "identify_rejected"
        const val NETWORK_ERROR = "identify_network_error"
    }
}

/**
 * Why the SDK dropped a delegated identity **on its own** — the payload of the `identityRevoked`
 * event (SPEC § 5.3). A host-driven drop (`logout()`, a replacing `configure()`) is never a
 * revocation: the host already knows, so it gets no event.
 */
public enum class FastoryRevocationReason(internal val wireName: String) {
    /**
     * A background renewal was refused by the API — a host-token re-exchange, or the renewal of a
     * `FanId` fan's stored session. Carries the API's own code when it named one.
     */
    REJECTED("rejected"),

    /**
     * The session lapsed and could not be renewed: no host-token provider was registered, or a
     * `FanId` fan's stored session outlived its lifetime. Carries no code.
     */
    EXPIRED("expired"),
}

/**
 * The `identityRevoked` event's payload. [code] is the API's machine-readable reason, present only
 * for [FastoryRevocationReason.REJECTED] and only when the refusal named one (SPEC § 5.3, § 5.4).
 */
public data class FastoryIdentityRevocation(
    val reason: FastoryRevocationReason,
    val code: String? = null,
)

/**
 * The identity-bearing web state an identity transition must erase, and where.
 *
 * The names are declared rather than discovered because they cannot all be discovered:
 * `CookieManager.getCookie(url)` returns only the JS-readable cookies, and the fan session cookie
 * is `httpOnly`. Erasing by name is the only way to reach it — which is also why iOS keeps the same
 * declared list, so the two platforms behave identically.
 *
 * Both platforms declare the same list — a name one platform expires and the other does not is a
 * fan who survives a logout on one of them.
 */
internal object FastoryIdentityStorage {
    val cookieNames: List<String> = listOf(
        "fst-visitor",
        "__Secure-next-auth.session-token-v2",
        "next-auth.session-token",
        "__Secure-next-auth.callback-url-v2",
        "next-auth.pkce.code_verifier-v2",
        "__Host-next-auth.csrf-token",
        "fst-session",
    )

    /**
     * Both surfaces: the hub session lives on the fanzone origin and the game visitor on the
     * stories origin, so erasing one leaves half the fan behind. Development has no known stories
     * origin, exactly as in game-URL construction.
     */
    fun origins(config: FastoryConfig): List<String> =
        listOfNotNull(config.baseUrl.trimEnd('/'), config.environment.storiesOrigin)
}

/**
 * Erases the declared state ([FastoryIdentityStorage]) from the SDK's own origins only.
 *
 * Never call an all-origins API here. `CookieManager` and `WebStorage` are process-global and
 * shared with the host app, so `removeAllCookies()` or `deleteAllData()` would sign the partner out
 * of their own services (SPEC § 7.4).
 *
 * Main thread only: `WebStorage` is bound to it, and the cookie store answers on the calling
 * thread's looper.
 *
 * [completion] runs once the cookie store has applied every expiry. `WebStorage.deleteOrigin`
 * reports no completion of its own, so each origin's deletion is issued before it.
 */
internal object FastoryWebsiteDataEraser {

    fun erase(origins: List<String>, completion: () -> Unit) {
        val cookies = CookieManager.getInstance()
        val storage = WebStorage.getInstance()
        var pending = 1
        fun settle() {
            if (--pending > 0) return
            cookies.flush()
            completion()
        }
        for (origin in origins) {
            for (name in FastoryIdentityStorage.cookieNames) {
                pending++
                cookies.setCookie(origin, expiryDirective(name, origin, withDomain = false)) { settle() }
                // A cookie set for `.fanzone.me` is not overwritten by a host-only one, so expire
                // both forms. `__Host-` cookies reject a Domain attribute outright, which is
                // precisely the guarantee that they are host-only and need no second pass.
                if (!name.startsWith("__Host-") && registrableDomain(origin) != null) {
                    pending++
                    cookies.setCookie(origin, expiryDirective(name, origin, withDomain = true)) { settle() }
                }
            }
            storage.deleteOrigin(origin)
        }
        settle()
    }

    private fun expiryDirective(name: String, origin: String, withDomain: Boolean): String =
        buildString {
            append(name).append("=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/")
            if (withDomain) {
                registrableDomain(origin)?.let { append("; Domain=").append(it) }
            }
            // `__Secure-` and `__Host-` prefixed cookies are only accepted — and therefore only
            // overwritten — on a secure origin with the Secure attribute set.
            if (origin.startsWith("https://")) append("; Secure")
        }

    private fun registrableDomain(origin: String): String? {
        val host = Uri.parse(origin).host ?: return null
        val labels = host.split('.')
        return if (labels.size >= 2) labels.takeLast(2).joinToString(".") else null
    }
}

/**
 * What `identify` / `logout` must do, decided before anything is touched.
 *
 * Pure by design: every rule of SPEC § 2.6.1 is decidable without a WebView, a cookie store or a
 * network, so the rules can be reasoned about on their own.
 *
 * @property resolved null when the call fails.
 */
internal data class FastoryIdentityTransition(
    val resolved: FastoryResolvedIdentity?,
    val errorCode: String?,
    val erasesStorage: Boolean,
    val emitsIdentityResolved: Boolean,
    /**
     * Whether the standing bridge answers die with this transition (SPEC § 13.8.2). Not derived from
     * [erasesStorage]: a host may set a standing answer without ever calling `identify`, so
     * `logout()` has to revoke even when it has no session to erase.
     */
    val revokesBridgeReplies: Boolean,
) {
    /**
     * A transition that erases also has to drop the warm hub and the preloaded games: both were
     * built before the transition and hold the previous fan's rendered page (SPEC § 7.4).
     */
    val discardsWarmSurfaces: Boolean get() = erasesStorage
}

internal object FastoryIdentityRules {

    fun transition(
        requested: FastoryIdentity,
        current: FastoryResolvedIdentity?,
    ): FastoryIdentityTransition = when {
        requested is FastoryIdentity.HostToken && requested.jwt.isBlank() ->
            rejected(FastoryIdentifyException.INVALID_HOST_TOKEN)

        // A pre-flight refusal (SPEC § 2.6.1), so it never signs the current fan out.
        requested !is FastoryIdentity.Anonymous ->
            rejected(FastoryIdentifyException.MODE_UNAVAILABLE)

        else -> {
            val resolved = FastoryResolvedIdentity.ANONYMOUS
            // Erase only on a real change. Erasing on an already-anonymous call is what would break
            // idempotency: it forces the web to mint a new visitor, so each call would hand back a
            // different fan.
            val changed = current != resolved
            FastoryIdentityTransition(
                resolved = resolved,
                errorCode = null,
                erasesStorage = changed && current != null,
                emitsIdentityResolved = changed,
                // The same difference rule: a new fan must not inherit the previous one's answer,
                // while an idempotent call must leave a standing answer the host just set alone.
                revokesBridgeReplies = changed && current != null,
            )
        }
    }

    /**
     * What to do once an exchange has resolved a fan ([FastoryIdentity.HostToken]). The same
     * difference rule as anonymous: erase and re-announce only when the fan actually changed, so
     * resolving the same fan twice is idempotent — no erasure, no second `identityResolved`, and the
     * standing answer refreshed rather than revoked. A null [current] is the first identify ever,
     * which has nothing to erase but is still a change worth announcing.
     */
    fun afterResolution(
        resolved: FastoryResolvedIdentity,
        current: FastoryResolvedIdentity?,
    ): FastoryIdentityTransition {
        val changed = current != resolved
        return FastoryIdentityTransition(
            resolved = resolved,
            errorCode = null,
            erasesStorage = changed && current != null,
            emitsIdentityResolved = changed,
            revokesBridgeReplies = changed && current != null,
        )
    }

    /**
     * What to do when an exchange fails (SPEC § 2.6.1): the SDK must not keep the previous identity,
     * or a host that saw `identify` fail would still be serving the old fan. Erase what was there and
     * revoke the standing answer, landing on anonymous — the caller reports the error instead of
     * emitting `identityResolved`. A pre-flight rejection never reaches here.
     */
    fun afterResolutionFailure(current: FastoryResolvedIdentity?): FastoryIdentityTransition =
        logout(current)

    fun logout(current: FastoryResolvedIdentity?): FastoryIdentityTransition =
        FastoryIdentityTransition(
            resolved = null,
            errorCode = null,
            erasesStorage = current != null,
            emitsIdentityResolved = false,
            // Unconditional, unlike the erasure: the standing answer can be there because the host
            // put it there, with no identify() call anywhere in that story, as well as because a
            // delegated session set it. Gating this on `current != null` would make logout()
            // silently keep serving the fan it announces it signed out.
            revokesBridgeReplies = true,
        )

    private fun rejected(code: String): FastoryIdentityTransition =
        FastoryIdentityTransition(
            resolved = null,
            errorCode = code,
            erasesStorage = false,
            emitsIdentityResolved = false,
            // A pre-flight rejection touches nothing (SPEC § 2.6.1), the standing answer included.
            revokesBridgeReplies = false,
        )
}

/**
 * The observable effects of one lifecycle event, decided without any I/O so both platforms map the
 * same trigger to the same outcome — the renewal analogue of the exchange classifier.
 *
 * @property revocation the `identityRevoked` event to emit, or null. Only a background drop carries
 * one — a host-driven `logout`/`configReplaced` never surprises the host with news it already has.
 * @property serverRevocation whether the SDK asks the server to revoke the token family it held, best
 * effort and without waiting. A family the server refused is already over, so a refusal never asks
 * again.
 */
internal data class FastoryLifecycleEffects(
    val identity: Identity,
    val standingAnswer: StandingAnswer,
    val revocation: FastoryIdentityRevocation?,
    val persistence: Persistence,
    val refreshToken: RefreshToken,
    val serverRevocation: Boolean,
) {
    /**
     * [REPLACED] is a different resolved identity taking over: another fan, or the same fan in
     * another mode.
     */
    enum class Identity(val wireName: String) {
        PRESERVED("preserved"), ANONYMOUS("anonymous"), REPLACED("replaced")
    }
    enum class StandingAnswer(val wireName: String) {
        PRESERVED("preserved"), REFRESHED("refreshed"), REVOKED("revoked")
    }
    enum class Persistence(val wireName: String) {
        UNCHANGED("unchanged"), WRITTEN("written"), READ("read"), PURGED("purged")
    }
    enum class RefreshToken(val wireName: String) {
        KEPT("kept"), STORED("stored"), ROTATED("rotated"), PURGED("purged")
    }
}

/**
 * Maps each lifecycle event to its effects. Pure and total, so every case is decidable the same way
 * on both platforms: the shared reference the renewal coordinators in [Fastory] are written against,
 * and what the cross-platform fixture pins so a case cannot drift between them.
 */
internal object FastoryHostTokenLifecycle {

    sealed class Trigger {
        /** The embed session is still valid but nearing expiry: refresh it, involving no one. */
        object SessionExpiring : Trigger()

        /**
         * `/embed/auth/refresh` refused, but a host-token provider is registered: a fresh assertion
         * re-exchanges into a new session for the same fan.
         */
        object RefreshRefused : Trigger()

        /** A background re-exchange was itself refused. The identity cannot be kept. */
        data class ExchangeRefused(val code: String?) : Trigger()

        /** The session expired and no provider is registered — nothing to re-exchange. */
        object SessionExpiredNoProvider : Trigger()

        /**
         * `configure` found a persisted identity for this workspace/environment: show it at once,
         * confirm it in the background.
         */
        object BootRehydration : Trigger()

        /** The host signed the fan out. Host-driven, so no event. */
        object Logout : Trigger()

        /** A replacing `configure` discards the previous configuration's identity. Host-driven. */
        object ConfigReplaced : Trigger()

        object FanIdLaunchRenewed : Trigger()
        data class FanIdLaunchRejected(val code: String?) : Trigger()
        object FanIdLaunchExpired : Trigger()
        object FanIdLaunchTransient : Trigger()
        object FanIdLaunchWithoutToken : Trigger()
        object FanIdLaunchProtectedDataUnavailable : Trigger()
        object FanIdLogout : Trigger()
        object FanChanged : Trigger()
        object SameFanReidentified : Trigger()
        object FanIdToHostToken : Trigger()
    }

    fun effects(trigger: Trigger): FastoryLifecycleEffects = when (trigger) {
        is Trigger.SessionExpiring -> FastoryLifecycleEffects(
            FastoryLifecycleEffects.Identity.PRESERVED,
            FastoryLifecycleEffects.StandingAnswer.REFRESHED,
            revocation = null,
            FastoryLifecycleEffects.Persistence.UNCHANGED,
            FastoryLifecycleEffects.RefreshToken.KEPT,
            serverRevocation = false,
        )
        // The provider handed back a fresh assertion and the re-exchange resolved the same fan: the
        // new session's token replaces the standing answer, and persistence is re-stamped.
        is Trigger.RefreshRefused -> FastoryLifecycleEffects(
            FastoryLifecycleEffects.Identity.PRESERVED,
            FastoryLifecycleEffects.StandingAnswer.REFRESHED,
            revocation = null,
            FastoryLifecycleEffects.Persistence.WRITTEN,
            FastoryLifecycleEffects.RefreshToken.KEPT,
            serverRevocation = false,
        )
        is Trigger.ExchangeRefused ->
            revoked(FastoryIdentityRevocation(FastoryRevocationReason.REJECTED, trigger.code))
        is Trigger.SessionExpiredNoProvider ->
            revoked(FastoryIdentityRevocation(FastoryRevocationReason.EXPIRED, null))
        is Trigger.BootRehydration -> FastoryLifecycleEffects(
            FastoryLifecycleEffects.Identity.PRESERVED,
            FastoryLifecycleEffects.StandingAnswer.PRESERVED,
            revocation = null,
            FastoryLifecycleEffects.Persistence.READ,
            FastoryLifecycleEffects.RefreshToken.KEPT,
            serverRevocation = false,
        )
        // Host-driven: the fan is dropped and persistence purged, but no event — the host initiated
        // it. The standing answer is revoked so no game keeps the old token.
        is Trigger.Logout, is Trigger.ConfigReplaced -> signedOut(serverRevocation = false)
        is Trigger.FanIdLaunchRenewed -> FastoryLifecycleEffects(
            FastoryLifecycleEffects.Identity.PRESERVED,
            FastoryLifecycleEffects.StandingAnswer.REFRESHED,
            revocation = null,
            FastoryLifecycleEffects.Persistence.WRITTEN,
            FastoryLifecycleEffects.RefreshToken.ROTATED,
            serverRevocation = false,
        )
        is Trigger.FanIdLaunchRejected ->
            revoked(FastoryIdentityRevocation(FastoryRevocationReason.REJECTED, trigger.code))
        is Trigger.FanIdLaunchExpired ->
            revoked(FastoryIdentityRevocation(FastoryRevocationReason.EXPIRED, null))
        is Trigger.FanIdLaunchTransient, is Trigger.FanIdLaunchProtectedDataUnavailable ->
            FastoryLifecycleEffects(
                FastoryLifecycleEffects.Identity.PRESERVED,
                FastoryLifecycleEffects.StandingAnswer.PRESERVED,
                revocation = null,
                FastoryLifecycleEffects.Persistence.UNCHANGED,
                FastoryLifecycleEffects.RefreshToken.KEPT,
                serverRevocation = false,
            )
        is Trigger.FanIdLaunchWithoutToken -> signedOut(serverRevocation = false)
        is Trigger.FanIdLogout -> signedOut(serverRevocation = true)
        is Trigger.FanChanged -> FastoryLifecycleEffects(
            FastoryLifecycleEffects.Identity.REPLACED,
            FastoryLifecycleEffects.StandingAnswer.REVOKED,
            revocation = null,
            FastoryLifecycleEffects.Persistence.WRITTEN,
            FastoryLifecycleEffects.RefreshToken.STORED,
            serverRevocation = true,
        )
        is Trigger.SameFanReidentified -> FastoryLifecycleEffects(
            FastoryLifecycleEffects.Identity.PRESERVED,
            FastoryLifecycleEffects.StandingAnswer.REFRESHED,
            revocation = null,
            FastoryLifecycleEffects.Persistence.WRITTEN,
            FastoryLifecycleEffects.RefreshToken.STORED,
            serverRevocation = true,
        )
        is Trigger.FanIdToHostToken -> FastoryLifecycleEffects(
            FastoryLifecycleEffects.Identity.REPLACED,
            FastoryLifecycleEffects.StandingAnswer.REFRESHED,
            revocation = null,
            FastoryLifecycleEffects.Persistence.WRITTEN,
            FastoryLifecycleEffects.RefreshToken.PURGED,
            serverRevocation = true,
        )
    }

    private fun revoked(revocation: FastoryIdentityRevocation): FastoryLifecycleEffects =
        FastoryLifecycleEffects(
            FastoryLifecycleEffects.Identity.ANONYMOUS,
            FastoryLifecycleEffects.StandingAnswer.REVOKED,
            revocation,
            FastoryLifecycleEffects.Persistence.PURGED,
            FastoryLifecycleEffects.RefreshToken.PURGED,
            serverRevocation = false,
        )

    private fun signedOut(serverRevocation: Boolean): FastoryLifecycleEffects =
        FastoryLifecycleEffects(
            FastoryLifecycleEffects.Identity.ANONYMOUS,
            FastoryLifecycleEffects.StandingAnswer.REVOKED,
            revocation = null,
            FastoryLifecycleEffects.Persistence.PURGED,
            FastoryLifecycleEffects.RefreshToken.PURGED,
            serverRevocation,
        )
}
