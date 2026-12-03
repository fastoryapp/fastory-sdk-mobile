package com.fastory.sdk

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.UserManager
import android.util.AtomicFile
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Who an activity belongs to (SPEC § 14.1): the identity in force when it was declared, and the
 * publishable key and environment of the configuration in force, as [FastoryIdentityPersistence.stamp]
 * writes them.
 */
internal data class ActivityOwner(val mode: FastoryIdentityMode, val fanId: String, val stamp: String) {
    fun isIdentity(identity: FastoryResolvedIdentity?): Boolean =
        identity != null && identity.mode == mode && identity.fanId == fanId
}

/** One declared activity, its metadata kept as the canonical JSON text it is sent as. */
internal data class QueuedActivity(
    val id: String,
    val type: String,
    val metadata: String,
    val occurredAtMs: Long,
)

internal data class StoredActivities(val owner: ActivityOwner?, val activities: List<QueuedActivity>) {
    companion object {
        val EMPTY = StoredActivities(null, emptyList())
    }
}

/** Where the queue is kept between launches. Both callbacks arrive on the main thread. */
internal interface ActivityQueueStore {
    /** What is stored, or null when it could not be read now and the read is to be tried again. */
    fun load(callback: (StoredActivities?) -> Unit)

    /** Replaces what is stored with [snapshot]; false when it could not be written. */
    fun save(snapshot: StoredActivities, callback: (Boolean) -> Unit)
}

/**
 * The queue on the device (SPEC § 14.2): one file in the app's no-backup files directory, so it is
 * never restored onto another device, written whole and atomically on a queue of its own, never on
 * the caller's thread. A file that does not parse reads as an empty queue; a read that fails
 * otherwise reads as nothing yet.
 */
internal class FileActivityQueueStore(
    context: Context,
    private val executor: Executor = sharedExecutor,
) : ActivityQueueStore {
    private val context: Context = context.applicationContext ?: context
    private val main = Handler(Looper.getMainLooper())

    val file: File get() = File(File(context.noBackupFilesDir, DIRECTORY), FILE_NAME)

    override fun load(callback: (StoredActivities?) -> Unit) {
        executor.execute {
            val stored = try {
                read()
            } catch (_: Exception) {
                null
            }
            main.post { callback(stored) }
        }
    }

    override fun save(snapshot: StoredActivities, callback: (Boolean) -> Unit) {
        executor.execute {
            val saved = try {
                write(snapshot)
                true
            } catch (_: Exception) {
                false
            }
            main.post { callback(saved) }
        }
    }

    private fun read(): StoredActivities {
        val bytes = try {
            AtomicFile(file).readFully()
        } catch (e: FileNotFoundException) {
            // Absent reads as empty; present yet unreadable is not known to be empty, and the
            // next write would put an empty queue over it.
            if (file.exists() || File(file.path + ".bak").exists()) throw e
            return StoredActivities.EMPTY
        }
        return try {
            decode(String(bytes, Charsets.UTF_8))
        } catch (_: Exception) {
            StoredActivities.EMPTY
        }
    }

    private fun write(snapshot: StoredActivities) {
        file.parentFile?.mkdirs()
        val atomic = AtomicFile(file)
        val stream = atomic.startWrite()
        try {
            stream.write(encode(snapshot).toByteArray(Charsets.UTF_8))
            atomic.finishWrite(stream)
        } catch (e: Exception) {
            atomic.failWrite(stream)
            throw e
        }
    }

    private fun encode(snapshot: StoredActivities): String {
        val owner = snapshot.owner?.let {
            JSONObject().put("mode", it.mode.wireName).put("fanId", it.fanId).put("stamp", it.stamp)
        }
        val activities = JSONArray()
        for (activity in snapshot.activities) {
            activities.put(
                JSONObject()
                    .put("id", activity.id)
                    .put("type", activity.type)
                    .put("metadata", activity.metadata)
                    .put("occurredAt", activity.occurredAtMs),
            )
        }
        return JSONObject()
            .put("version", FORMAT_VERSION)
            .put("owner", owner ?: JSONObject.NULL)
            .put("activities", activities)
            .toString()
    }

    private fun decode(text: String): StoredActivities {
        val json = JSONObject(text)
        if (json.optInt("version") != FORMAT_VERSION) return StoredActivities.EMPTY
        val ownerJson = json.optJSONObject("owner") ?: return StoredActivities.EMPTY
        val owner = ActivityOwner(
            mode = FastoryIdentityMode.fromWireName(ownerJson.getString("mode")) ?: return StoredActivities.EMPTY,
            fanId = ownerJson.getString("fanId"),
            stamp = ownerJson.getString("stamp"),
        )
        val array = json.getJSONArray("activities")
        val activities = (0 until array.length()).map { index ->
            val entry = array.getJSONObject(index)
            QueuedActivity(
                id = entry.getString("id"),
                type = entry.getString("type"),
                metadata = entry.getString("metadata"),
                occurredAtMs = entry.getLong("occurredAt"),
            )
        }
        return StoredActivities(owner, activities)
    }

    private companion object {
        const val DIRECTORY = "com.fastory.sdk.activities"
        const val FILE_NAME = "queue.json"
        const val FORMAT_VERSION = 1
        val sharedExecutor: Executor = Executors.newSingleThreadExecutor()
    }
}

/**
 * `POST {apiBase}/sdk/activities` (SPEC § 14.3) over [HttpURLConnection], the dependency every other
 * request of the SDK uses. A redirect is never followed — it would carry the fan's session to another
 * address — and is handed back as the status it is.
 */
internal object FastoryActivitySender {
    data class Request(val url: String, val headers: Map<String, String>, val body: String)

    /** [status] is null when no answer arrived. */
    data class Answer(val status: Int?, val body: String?)

    /** One thread per request in flight, so a request the network left hanging delays no other. */
    private val executor = Executors.newCachedThreadPool()
    private val main = Handler(Looper.getMainLooper())

    fun send(request: Request, callback: (Answer) -> Unit) {
        executor.execute {
            val answer = httpPost(request)
            main.post { callback(answer) }
        }
    }

    fun httpPost(request: Request): Answer {
        val connection = try {
            URL(request.url).openConnection() as HttpURLConnection
        } catch (_: Exception) {
            return Answer(null, null)
        }
        return try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.requestMethod = "POST"
            connection.connectTimeout = FastoryActivityRules.REQUEST_TIMEOUT_MS.toInt()
            connection.readTimeout = FastoryActivityRules.REQUEST_TIMEOUT_MS.toInt()
            for ((name, value) in request.headers) {
                connection.setRequestProperty(name, value)
            }
            connection.doOutput = true
            connection.outputStream.use { it.write(request.body.toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            Answer(status, stream?.bufferedReader()?.use { it.readText() })
        } catch (_: Exception) {
            Answer(null, null)
        } finally {
            connection.disconnect()
        }
    }
}

/**
 * The activities the host declared, kept and sent for the fan who owns them (SPEC § 14.2, § 14.3).
 *
 * The queue itself is guarded by [lock], since a call adds to it on the caller's thread before
 * returning; everything about sending is confined to the main thread, like the identity it reads.
 */
internal object FastoryActivities {

    private val DEFAULT_SCHEDULE: (Long, Runnable) -> Unit = { delayMs, work ->
        Handler(Looper.getMainLooper()).postDelayed(work, delayMs)
    }

    private val DEFAULT_SEND: (FastoryActivitySender.Request, (FastoryActivitySender.Answer) -> Unit) -> Unit =
        { request, callback -> FastoryActivitySender.send(request, callback) }

    private val DEFAULT_OBSERVE_FOREGROUND: (() -> Unit) -> Unit = { callback ->
        ProcessLifecycleOwner.get().lifecycle.addObserver(
            LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_START) callback() },
        )
    }

    private val lock = Any()

    private var installedStore: ActivityQueueStore? = null

    /** Built on the application context the first time it is needed. Seam for tests. */
    var store: ActivityQueueStore?
        get() = synchronized(lock) {
            installedStore ?: FastoryAppContext.application
                ?.let { FileActivityQueueStore(it) }
                ?.also { installedStore = it }
        }
        set(value) {
            synchronized(lock) { installedStore = value }
        }

    var send = DEFAULT_SEND
    var retrySchedule = DEFAULT_SCHEDULE
    var requestTimeoutSchedule = DEFAULT_SCHEDULE
    var elapsedRealtime: () -> Long = { SystemClock.elapsedRealtime() }
    var currentTimeMillis: () -> Long = { System.currentTimeMillis() }
    var random: () -> Double = { Math.random() }
    var newId: () -> String = { UUID.randomUUID().toString() }
    var observeForeground = DEFAULT_OBSERVE_FOREGROUND

    // The queue, guarded by [lock].
    private var owner: ActivityOwner? = null
    private val entries = mutableListOf<QueuedActivity>()
    private var loaded = false
    private var storedDiscarded = false
    private val resolvedBeforeLoad = mutableSetOf<Pair<FastoryIdentityMode, String?>>()
    private var inFlightId: String? = null
    private var revision = 0
    private val unreported = mutableListOf<Pair<Int, FastoryActivityNotCredited>>()
    private var erasureCount = 0

    /** An expiry held back while the launch decides a restored fan (SPEC § 14.2). */
    private var expiryOwedAtLaunch = false

    /**
     * The fan a transition lets go — a sign-out, a revocation, another fan resolved — until the
     * identity in force is next written: a call that read that fan in between is queued for nobody
     * (SPEC § 14.2).
     */
    private var letGo: FastoryResolvedIdentity? = null

    /**
     * The metadata of the activities accepted during this launch, as the host passed them: an
     * event reports those values, and only an activity read back from storage is reported after a
     * round trip through JSON (SPEC § 14.4).
     */
    private val hostMetadata = mutableMapOf<String, Map<String, Any?>>()

    /**
     * Moved by every change of the identity in force and every erasure: an attempt, and the answer
     * to its request in flight, belong to the value it started under (SPEC § 14.3).
     */
    private val epoch = AtomicInteger()

    // Sending, confined to the main thread.
    private var memoryOnly = false
    private var loading = false
    private var foregroundObserved = false
    private var saving = false
    private var saveAgain = false
    private var attemptEpoch: Int? = null
    private var requestSerial = 0
    private var failuresInARow = 0
    private var timerSerial = 0
    private var timerDueAt = 0L
    private var holdUntil = Long.MIN_VALUE
    private var renewalPending = false
    private var renewalAskedBy401 = false
    private val main = Handler(Looper.getMainLooper())

    val queueOwner: ActivityOwner? get() = synchronized(lock) { owner }

    fun queued(): List<QueuedActivity> = synchronized(lock) { entries.toList() }

    /** Whether the device has been unlocked since it started, so that its protected files can be read. */
    fun protectedDataAvailable(): Boolean =
        FastoryAppContext.application?.getSystemService(UserManager::class.java)?.isUserUnlocked ?: true

    /**
     * How many erasures there have been, and fans let go: a call reads it before the identity it
     * is declared for, so that one moving in between refuses it.
     */
    fun erasures(): Int = synchronized(lock) { erasureCount }

    /**
     * Adds a call [Fastory.trackActivity] accepted, on the caller's thread, and sends from a later
     * turn of the main one — never inside the host's own call. False, and nothing added, when the
     * queue was erased since the call read its fan: an activity of the fan a sign-out or a change of
     * fan let go is not kept for them.
     */
    fun accept(
        owner: ActivityOwner,
        type: String,
        metadata: String,
        erasuresSeen: Int,
        hostValues: Map<String, Any?>? = null,
    ): Boolean {
        val now = currentTimeMillis()
        synchronized(lock) {
            if (erasureCount != erasuresSeen) return false
            if (this.owner != null && this.owner != owner) eraseLocked()
            this.owner = owner
            // A fan restored at launch may still be let go, which erases the queue unreported (SPEC
            // § 14.2): an acceptance meanwhile owes the expiry to the launch's decision.
            val removed = if (Fastory.launchDecisionPending) {
                expiryOwedAtLaunch = true
                mutableListOf()
            } else {
                expiredLocked(now)
            }
            val activity = QueuedActivity(newId(), type, metadata, now)
            entries += activity
            hostValues?.let { hostMetadata[activity.id] = copyOf(it) }
            removed += overCapacityLocked()
            commitLocked(removed)
        }
        main.post {
            start()
            persist()
            attempt()
        }
        return true
    }

    /** A trigger to send: the foreground, the session's return, a configuration. */
    fun trigger() {
        onMain {
            start()
            attempt()
        }
    }

    fun sessionBecameAvailable() = trigger()

    /**
     * Erases the whole queue and reports none of it (SPEC § 14.2). [leaving] is the fan the
     * transition lets go, by default the one in force: what a call queues for them before the
     * identity is written past them goes too.
     */
    fun erase(leaving: FastoryResolvedIdentity? = Fastory.identity?.takeIf { it.fanId != null }) {
        synchronized(lock) {
            eraseLocked()
            letGo = leaving
        }
        onMain {
            attemptEpoch = null
            failuresInARow = 0
            timerSerial++
            holdUntil = Long.MIN_VALUE
            renewalAskedBy401 = false
            persist()
        }
    }

    /**
     * Every write of the identity in force, a write that changes nothing included, ends the note of
     * the fan let go. Only a change ends the attempt under way, whose answer will be ignored, and a
     * fan let go then counts like an erasure for a call that read them before.
     */
    fun identityChanged(previous: FastoryResolvedIdentity?, current: FastoryResolvedIdentity?) {
        val dropped = synchronized(lock) {
            // Every write ends the transition the note was taken for, a write that changes nothing
            // included.
            val leaving = letGo
            letGo = null
            if (previous == current) return@synchronized false
            inFlightId = null
            epoch.incrementAndGet()
            if (previous?.fanId != null) erasureCount++
            val stale = leaving != null && leaving == previous && owner?.isIdentity(leaving) == true
            if (stale) eraseLocked()
            stale
        }
        if (dropped) onMain { persist() }
    }

    /** An `identify` resolved [resolved]: the queue of any other owner is erased (SPEC § 14.2). */
    fun identityResolved(resolved: FastoryResolvedIdentity, config: FastoryConfig) {
        val stamp = FastoryIdentityPersistence.stamp(config)
        // The fan this resolution replaces, whether or not anything is queued yet; never the one
        // who stays.
        val leaving = Fastory.identity?.takeIf { it.fanId != null && it != resolved }
        val erases = synchronized(lock) {
            if (!loaded) resolvedBeforeLoad += resolved.mode to resolved.fanId
            letGo = leaving
            val current = owner
            current != null && !(current.isIdentity(resolved) && current.stamp == stamp)
        }
        if (erases) erase(leaving)
    }

    private fun eraseLocked() {
        entries.clear()
        hostMetadata.clear()
        owner = null
        inFlightId = null
        erasureCount++
        if (!loaded) storedDiscarded = true
        epoch.incrementAndGet()
        revision++
    }

    // The queue's bounds (SPEC § 14.2)

    private fun expiredLocked(now: Long): MutableList<FastoryActivityNotCredited> {
        val removed = mutableListOf<FastoryActivityNotCredited>()
        val iterator = entries.iterator()
        while (iterator.hasNext()) {
            val activity = iterator.next()
            if (activity.id == inFlightId) continue
            val age = (now - activity.occurredAtMs).coerceAtLeast(0)
            if (age > FastoryActivityRules.QUEUE_MAX_AGE_MS) {
                iterator.remove()
                removed += notCredited(activity, FastoryActivityNotCreditedReason.EXPIRED, null)
            }
        }
        return removed
    }

    private fun overCapacityLocked(): List<FastoryActivityNotCredited> {
        val removed = mutableListOf<FastoryActivityNotCredited>()
        while (entries.size > FastoryActivityRules.QUEUE_MAX_ACTIVITIES) {
            val oldest = entries.firstOrNull { it.id != inFlightId } ?: break
            entries.remove(oldest)
            removed += notCredited(oldest, FastoryActivityNotCreditedReason.QUEUE_FULL, null)
        }
        return removed
    }

    /** A change of the queue, and the events it owes once it is stored. */
    private fun commitLocked(removed: List<FastoryActivityNotCredited>) {
        revision++
        removed.forEach { unreported += revision to it }
    }

    private fun notCredited(
        activity: QueuedActivity,
        reason: FastoryActivityNotCreditedReason,
        code: String?,
    ) = FastoryActivityNotCredited(
        activity.type,
        hostMetadata.remove(activity.id) ?: metadataOf(activity.metadata),
        reason,
        code,
    )

    private fun copyOf(map: Map<*, *>): Map<String, Any?> =
        map.entries.associate { (key, value) -> key as String to copyValue(value) }

    private fun copyValue(value: Any?): Any? = when (value) {
        is Map<*, *> -> copyOf(value)
        is List<*> -> value.map(::copyValue)
        is Array<*> -> value.map(::copyValue)
        else -> value
    }

    private fun metadataOf(text: String): Map<String, Any?> = try {
        @Suppress("UNCHECKED_CAST")
        hostValue(JSONObject(text)) as Map<String, Any?>
    } catch (_: Exception) {
        emptyMap()
    }

    private fun hostValue(value: Any?): Any? = when (value) {
        null, JSONObject.NULL -> null
        is JSONObject -> value.keys().asSequence().associateWith { hostValue(value.get(it)) }
        is JSONArray -> (0 until value.length()).map { hostValue(value.get(it)) }
        else -> value
    }

    // Reading back and storing (SPEC § 14.2)

    private fun start() {
        if (!foregroundObserved) {
            foregroundObserved = true
            observeForeground { trigger() }
        }
        if (loading || synchronized(lock) { loaded }) return
        if (Fastory.config == null) return
        val store = store
        if (store == null) {
            memoryOnly = true
            synchronized(lock) { loaded = true }
            return
        }
        if (!protectedDataAvailable()) return
        loading = true
        store.load { stored -> onLoaded(stored) }
    }

    /**
     * Merges what the previous launches stored ahead of what this one accepted. What a change of
     * fan, a sign-out or another configuration erased meanwhile is dropped unreported, and the expiry
     * runs only after that comparison, so an erased queue reports nothing.
     */
    private fun onLoaded(stored: StoredActivities?) {
        loading = false
        if (stored == null) return
        val stamp = Fastory.config?.let(FastoryIdentityPersistence::stamp)
        val now = currentTimeMillis()
        var changed: Boolean
        synchronized(lock) {
            if (loaded) return
            val pendingBeforeLoad = entries.isNotEmpty()
            val storedOwner = stored.owner
            val keep = !storedDiscarded &&
                storedOwner != null &&
                storedOwner.stamp == stamp &&
                (owner == null || owner == storedOwner) &&
                resolvedBeforeLoad.all { (mode, fanId) -> mode == storedOwner.mode && fanId == storedOwner.fanId }
            if (keep && storedOwner != null) {
                entries.addAll(0, stored.activities)
                owner = storedOwner
            }
            loaded = true
            storedDiscarded = false
            resolvedBeforeLoad.clear()
            // A fan restored at launch may still be let go once the launch has read their
            // credential, which erases the queue unreported (SPEC § 14.2): the expiry waits for that.
            val removed = if (Fastory.launchDecisionPending) {
                expiryOwedAtLaunch = true
                mutableListOf()
            } else {
                expiredLocked(now)
            }
            removed += overCapacityLocked()
            commitLocked(removed)
            changed = pendingBeforeLoad || removed.isNotEmpty() || (!keep && stored.activities.isNotEmpty())
        }
        if (changed) persist()
        attempt()
    }

    /** The launch has decided whether the restored fan stays: the expiry it held back runs now. */
    fun launchSettled() {
        onMain {
            val now = currentTimeMillis()
            val expired = synchronized(lock) {
                if (!expiryOwedAtLaunch) return@onMain
                expiryOwedAtLaunch = false
                val removed = expiredLocked(now)
                if (removed.isNotEmpty()) commitLocked(removed)
                removed.isNotEmpty()
            }
            if (expired) persist()
        }
    }

    /** Stores the queue as it stands; the events it owes go out once it is stored. */
    private fun persist() {
        if (memoryOnly) {
            report(synchronized(lock) { revision })
            return
        }
        if (!synchronized(lock) { loaded }) return
        val store = store ?: return
        if (saving) {
            saveAgain = true
            return
        }
        saving = true
        val (snapshot, savedRevision) = synchronized(lock) {
            StoredActivities(owner, entries.toList()) to revision
        }
        store.save(snapshot) { saved ->
            saving = false
            if (saved) report(savedRevision)
            if (saveAgain) {
                saveAgain = false
                persist()
            }
        }
    }

    private fun report(upTo: Int) {
        val due = synchronized(lock) {
            val ready = unreported.filter { it.first <= upTo }
            unreported.removeAll(ready)
            ready.map { it.second }
        }
        due.forEach { Fastory.notifyActivityNotCredited(it) }
    }

    // Sending (SPEC § 14.3)

    private fun attemptRunning(): Boolean = attemptEpoch != null && attemptEpoch == epoch.get()

    private fun attempt() {
        if (!synchronized(lock) { loaded }) return
        if (attemptRunning() || renewalPending) return
        if (!Fastory.hostIsOnScreen()) return
        if (elapsedRealtime() < holdUntil) return
        attemptEpoch = epoch.get()
        sendNext()
    }

    private fun sendNext() {
        val started = attemptEpoch ?: return
        if (started != epoch.get() || !Fastory.hostIsOnScreen()) {
            attemptEpoch = null
            return
        }
        val config = Fastory.config
        val identity = Fastory.identity
        val waiting = synchronized(lock) {
            val current = owner
            val sendable = current != null && config != null &&
                current.isIdentity(identity) && current.stamp == FastoryIdentityPersistence.stamp(config)
            sendable && entries.isNotEmpty()
        }
        if (!waiting || config == null) {
            attemptEpoch = null
            failuresInARow = 0
            timerSerial++
            return
        }
        val session = Fastory.delegatedSessionToken
        if (session == null) {
            failedAttempt()
            askForTheSession(after401 = false)
            return
        }
        // The expiry runs right before a request: an attempt that sends nothing — no session yet,
        // or a restored fan the launch may still let go — removes nothing either (SPEC § 14.2).
        val now = currentTimeMillis()
        var expired = false
        val next = synchronized(lock) {
            val removed = expiredLocked(now)
            if (removed.isNotEmpty()) {
                commitLocked(removed)
                expired = true
            }
            entries.firstOrNull()
        }
        if (expired) persist()
        if (next == null) {
            attemptEpoch = null
            failuresInARow = 0
            timerSerial++
            return
        }
        synchronized(lock) { inFlightId = next.id }
        val afterRenewal = renewalAskedBy401
        renewalAskedBy401 = false
        val serial = ++requestSerial
        val request = FastoryActivitySender.Request(
            url = "${config.apiBaseUrl.trimEnd('/')}/sdk/activities",
            headers = mapOf("Authorization" to "Bearer $session", "Content-Type" to "application/json"),
            body = requestBody(next),
        )
        requestTimeoutSchedule(FastoryActivityRules.REQUEST_TIMEOUT_MS) {
            onMain { answered(serial, started, next, afterRenewal, FastoryActivitySender.Answer(null, null)) }
        }
        send(request) { answer -> onMain { answered(serial, started, next, afterRenewal, answer) } }
    }

    private fun answered(
        serial: Int,
        started: Int,
        activity: QueuedActivity,
        afterRenewal: Boolean,
        answer: FastoryActivitySender.Answer,
    ) {
        if (serial != requestSerial) return
        requestSerial++
        if (started != epoch.get()) {
            synchronized(lock) { if (inFlightId == activity.id) inFlightId = null }
            if (attemptEpoch == started) attemptEpoch = null
            return
        }
        val verdict = FastoryActivityAnswers.classify(answer.status, answer.body, activity.id, afterRenewal)
        // Decided in one step with the in-flight mark still on, so no acceptance meanwhile can take
        // the activity away as full or expired and have it reported twice.
        val (stillQueued, removed) = synchronized(lock) {
            val queued = entries.any { it.id == activity.id }
            var left = false
            if (queued && verdict.leaves) {
                left = entries.removeAll { it.id == activity.id }
                val reason = verdict.notCredited
                commitLocked(if (left && reason != null) listOf(notCredited(activity, reason, verdict.code)) else emptyList())
                hostMetadata.remove(activity.id)
            }
            if (inFlightId == activity.id) inFlightId = null
            queued to left
        }
        if (!stillQueued) {
            sendNext()
            return
        }
        if (removed) persist()
        if (verdict.attemptContinues) {
            sendNext()
            return
        }
        failedAttempt()
        if (verdict.holdsTriggers) holdUntil = timerDueAt
        if (verdict.renewsSession) askForTheSession(after401 = true)
    }

    /** The attempt ends with an activity it could not send: the timer takes over. */
    private fun failedAttempt() {
        attemptEpoch = null
        failuresInARow++
        val delay = FastoryActivityRules.drawnRetryDelayMs(
            FastoryActivityRules.nominalRetryDelayMs(failuresInARow),
            random(),
        )
        timerDueAt = elapsedRealtime() + delay
        val serial = ++timerSerial
        retrySchedule(delay) {
            onMain { if (serial == timerSerial) attempt() }
        }
    }

    /**
     * Asks for the owner's session as SPEC § 2.6.3 renews it, one renewal at a time. Its return
     * starts the next attempt; a renewal the server answered with a `429` or a `5xx` holds the
     * triggers like the same answer to a request.
     */
    private fun askForTheSession(after401: Boolean) {
        if (renewalPending) return
        renewalPending = true
        val refused = Fastory.delegatedSessionToken
        val askedAt = epoch.get()
        Fastory.renewForActivities { paced ->
            renewalPending = false
            // Not once the fan or the queue moved on: the server's pace was for them.
            if (paced && epoch.get() == askedAt) holdUntil = maxOf(holdUntil, timerDueAt)
            val session = Fastory.delegatedSessionToken
            if (session != null && session != refused) {
                // Only a session the renewal brought makes the next request the first after a
                // renewal a 401 asked for; after a renewal that brought none, a 401 asks again.
                renewalAskedBy401 = after401
                attempt()
            }
        }
    }

    private fun requestBody(activity: QueuedActivity): String =
        "{\"id\":" + FastoryCanonicalJson.string(activity.id) +
            ",\"type\":" + FastoryCanonicalJson.string(activity.type) +
            ",\"metadata\":" + activity.metadata +
            ",\"occurredAt\":" + FastoryCanonicalJson.string(isoInstant(activity.occurredAtMs)) +
            "}"

    private fun isoInstant(epochMs: Long): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(Date(epochMs))

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            Handler(Looper.getMainLooper()).post(block)
        }
    }

    fun resetForTesting() {
        synchronized(lock) {
            installedStore = null
            owner = null
            entries.clear()
            loaded = false
            storedDiscarded = false
            resolvedBeforeLoad.clear()
            inFlightId = null
            revision = 0
            unreported.clear()
            erasureCount = 0
            hostMetadata.clear()
            letGo = null
            expiryOwedAtLaunch = false
        }
        epoch.incrementAndGet()
        send = DEFAULT_SEND
        retrySchedule = DEFAULT_SCHEDULE
        requestTimeoutSchedule = DEFAULT_SCHEDULE
        elapsedRealtime = { SystemClock.elapsedRealtime() }
        currentTimeMillis = { System.currentTimeMillis() }
        random = { Math.random() }
        newId = { UUID.randomUUID().toString() }
        observeForeground = DEFAULT_OBSERVE_FOREGROUND
        memoryOnly = false
        loading = false
        foregroundObserved = false
        saving = false
        saveAgain = false
        attemptEpoch = null
        requestSerial++
        failuresInARow = 0
        timerSerial++
        timerDueAt = 0L
        holdUntil = Long.MIN_VALUE
        renewalPending = false
        renewalAskedBy401 = false
    }
}
