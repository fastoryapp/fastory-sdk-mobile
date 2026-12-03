import Foundation
import UIKit

/// The fan an activity is credited to, and the configuration it was declared under (SPEC § 14.1):
/// the identity's mode and `fanId`, the publishable key, and the environment as its base URL.
struct FastoryActivityOwner: Codable, Equatable {
    let mode: String
    let fanId: String
    let publishableKey: String
    let environment: String

    init(mode: String, fanId: String, publishableKey: String, environment: String) {
        self.mode = mode
        self.fanId = fanId
        self.publishableKey = publishableKey
        self.environment = environment
    }

    /// `nil` unless `identity` is an identified fan and `config` carries a publishable key.
    init?(identity: FastoryResolvedIdentity?, config: FastoryConfig?) {
        guard let identity, identity.mode != .anonymous, let fanId = identity.fanId,
              let config, let key = config.publishableKey else {
            return nil
        }
        self.init(
            mode: identity.mode.rawValue,
            fanId: fanId,
            publishableKey: key,
            environment: config.environment.baseURL.absoluteString
        )
    }

    func isConfigured(by config: FastoryConfig) -> Bool {
        publishableKey == config.publishableKey && environment == config.environment.baseURL.absoluteString
    }
}

/// One activity waiting in the queue (SPEC § 14.2). `metadata` is its canonical JSON text, and
/// `sequence` its order of acceptance.
struct FastoryQueuedActivity: Codable, Equatable {
    let id: String
    let type: String
    let metadata: String
    let occurredAt: Date
    let sequence: Int
}

/// What is stored on the device: the activities and the fan they belong to.
struct FastoryActivitySnapshot: Codable, Equatable {
    var owner: FastoryActivityOwner?
    var activities: [FastoryQueuedActivity]
}

enum FastoryActivityStoreRead: Equatable {
    case stored(FastoryActivitySnapshot)
    case empty
    /// Nothing could be read yet — the device has not been unlocked since it restarted.
    case unavailable
}

protocol FastoryActivityStoring: AnyObject {
    /// Delivers on the main thread.
    func read(_ completion: @escaping (FastoryActivityStoreRead) -> Void)
    /// Delivers on the main thread whether the snapshot was stored.
    func write(_ snapshot: FastoryActivitySnapshot, _ completion: @escaping (Bool) -> Void)
}

/// Keeps the queue in a file of the SDK's own under Application Support, out of device backups and
/// readable once the device has been unlocked after a restart — the rules the stored refresh token
/// follows (SPEC § 7.5). Every read and write runs on a serial queue of the store's own, in the order
/// they were asked for, never on the caller's thread.
final class FastoryActivityFileStore: FastoryActivityStoring {
    static let queue = DispatchQueue(label: "com.fastory.sdk.activity-store", qos: .utility)

    let fileURL: URL
    private let perform: (@escaping () -> Void) -> Void
    private let deliver: (@escaping () -> Void) -> Void

    /// `perform` and `deliver` are the two hops, onto the store's queue and back to the main thread.
    /// Replaceable so they can be driven explicitly rather than waited for.
    init(
        directory: URL? = nil,
        perform: @escaping (@escaping () -> Void) -> Void = { FastoryActivityFileStore.queue.async(execute: $0) },
        deliver: @escaping (@escaping () -> Void) -> Void = { DispatchQueue.main.async(execute: $0) }
    ) {
        let base = directory
            ?? (FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
                ?? FileManager.default.temporaryDirectory)
            .appendingPathComponent("com.fastory.sdk", isDirectory: true)
        fileURL = base.appendingPathComponent("activities.json")
        self.perform = perform
        self.deliver = deliver
    }

    func read(_ completion: @escaping (FastoryActivityStoreRead) -> Void) {
        let url = fileURL
        let deliver = deliver
        perform {
            let result: FastoryActivityStoreRead
            do {
                let data = try Data(contentsOf: url)
                result = (try? JSONDecoder().decode(FastoryActivitySnapshot.self, from: data)).map { .stored($0) } ?? .empty
            } catch CocoaError.fileReadNoSuchFile {
                result = .empty
            } catch {
                // A file protected until the first unlock answers this before it, and so does any
                // other failure to read one that exists: nothing is concluded, it is read again.
                result = .unavailable
            }
            deliver { completion(result) }
        }
    }

    func write(_ snapshot: FastoryActivitySnapshot, _ completion: @escaping (Bool) -> Void) {
        let url = fileURL
        let deliver = deliver
        perform {
            var stored = false
            do {
                var directory = url.deletingLastPathComponent()
                try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
                var excluded = URLResourceValues()
                excluded.isExcludedFromBackup = true
                try? directory.setResourceValues(excluded)
                try JSONEncoder().encode(snapshot)
                    .write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
                // An atomic write replaces the file, so the exclusion is set on each new one.
                var file = url
                try file.setResourceValues(excluded)
                stored = true
            } catch {
                stored = false
            }
            deliver { completion(stored) }
        }
    }
}

/// What `activityNotCredited` reports for one activity (SPEC § 14.4).
struct FastoryActivityVerdict: Equatable {
    let reason: FastoryActivityNotCreditedReason
    let code: String?
}

/// What an answer to `POST /sdk/activities` means (SPEC § 14.3): one row of its table.
struct FastoryActivityAnswer: Equatable {
    let row: String
    /// Whether the activity leaves the queue.
    let leaves: Bool
    /// What the host is told when it leaves without a star.
    let verdict: FastoryActivityVerdict?
    let attemptContinues: Bool
    let renewsSession: Bool
    let holdsTriggers: Bool
}

enum FastoryActivityAnswerClassifier {
    /// `httpStatus` is `nil` when no answer arrived; `afterRenewal` when the request is the first sent
    /// after a renewal a `401` asked for.
    static func classify(httpStatus: Int?, body: Data?, sentId: String, afterRenewal: Bool) -> FastoryActivityAnswer {
        guard let status = httpStatus else { return networkError }
        switch status {
        case 200, 201:
            return recorded(body: body, sentId: sentId) ?? networkError
        case 401:
            // One renewal per 401, never two in a row: a session the server keeps refusing is paced
            // like a 5xx rather than renewed in a loop.
            return afterRenewal
                ? FastoryActivityAnswer(row: "session expired", leaves: false, verdict: nil,
                                        attemptContinues: false, renewsSession: false, holdsTriggers: true)
                : FastoryActivityAnswer(row: "session expired", leaves: false, verdict: nil,
                                        attemptContinues: false, renewsSession: true, holdsTriggers: false)
        case 429:
            return FastoryActivityAnswer(row: "rate limited", leaves: false, verdict: nil,
                                         attemptContinues: false, renewsSession: false, holdsTriggers: true)
        case 500...599:
            return FastoryActivityAnswer(row: "server error", leaves: false, verdict: nil,
                                         attemptContinues: false, renewsSession: false, holdsTriggers: true)
        case 404, 405, 408:
            // An API without the route, or no verdict: nothing of Fastory's reached the device.
            return networkError
        case 400...499:
            guard let error = apiError(body) else { return networkError }
            return FastoryActivityAnswer(
                row: "refused",
                leaves: true,
                verdict: FastoryActivityVerdict(reason: .rejected, code: error.code),
                attemptContinues: true,
                renewsSession: false,
                holdsTriggers: false
            )
        default:
            return networkError
        }
    }

    private static let networkError = FastoryActivityAnswer(
        row: "network error", leaves: false, verdict: nil,
        attemptContinues: false, renewsSession: false, holdsTriggers: false
    )

    private static let serverReasons: Set<FastoryActivityNotCreditedReason> = [
        .typeCapReached, .sdkCapReached, .noCurrentSeason,
    ]

    /// `{"id": <the identifier sent>, "stars": <integer ≥ 0>, "reason": <string, null or absent>}`, or
    /// `nil` when the body does not read so.
    private static func recorded(body: Data?, sentId: String) -> FastoryActivityAnswer? {
        guard let body,
              let object = (try? JSONSerialization.jsonObject(with: body)) as? [String: Any],
              object["id"] as? String == sentId,
              let stars = object["stars"] as? NSNumber,
              CFGetTypeID(stars) != CFBooleanGetTypeID(),
              stars.doubleValue.isFinite,
              stars.doubleValue >= 0,
              stars.doubleValue.rounded() == stars.doubleValue else {
            return nil
        }
        let reason: String?
        switch object["reason"] {
        case nil, is NSNull:
            reason = nil
        case let text as String:
            reason = text
        default:
            return nil
        }
        guard stars.doubleValue == 0 else {
            return FastoryActivityAnswer(row: "credited", leaves: true, verdict: nil,
                                         attemptContinues: true, renewsSession: false, holdsTriggers: false)
        }
        let verdict = reason
            .flatMap(FastoryActivityNotCreditedReason.init(rawValue:))
            .flatMap { serverReasons.contains($0) ? FastoryActivityVerdict(reason: $0, code: nil) : nil }
            ?? FastoryActivityVerdict(reason: .rejected, code: reason)
        return FastoryActivityAnswer(row: "credited 0", leaves: true, verdict: verdict,
                                     attemptContinues: true, renewsSession: false, holdsTriggers: false)
    }

    /// The API's JSON error: an object with a numeric `statusCode`, and a `code` when it names one.
    private static func apiError(_ body: Data?) -> (code: String?, Void)? {
        guard let body,
              let object = (try? JSONSerialization.jsonObject(with: body)) as? [String: Any],
              let statusCode = object["statusCode"] as? NSNumber,
              CFGetTypeID(statusCode) != CFBooleanGetTypeID() else {
            return nil
        }
        return (object["code"] as? String, ())
    }
}

/// The timer's delays (SPEC § 14.3): 30 seconds after the first attempt that fails, doubled after each
/// one that fails again, never above 15 minutes, drawn within ±20 % so that devices that lost the
/// network together do not come back at the same second.
enum FastoryActivitySchedule {
    static let firstDelay: TimeInterval = 30
    static let factor: Double = 2
    static let maxDelay: TimeInterval = 900
    static let jitter: Double = 0.2

    static func nominalDelay(failuresInARow: Int) -> TimeInterval {
        var delay = firstDelay
        for _ in 1..<max(failuresInARow, 1) {
            delay *= factor
            if delay >= maxDelay { return maxDelay }
        }
        return min(delay, maxDelay)
    }

    /// `unit` is drawn in `0...1`; 0 gives the shortest delay, 1 the longest.
    static func drawnDelay(nominal: TimeInterval, unit: Double) -> TimeInterval {
        nominal * (1 - jitter + 2 * jitter * min(max(unit, 0), 1))
    }
}

/// Refuses every redirect: a redirect would carry the fan's session to another address (SPEC § 14.3).
/// The redirect's own answer is then read like any other.
final class FastoryActivityRedirectRefuser: NSObject, URLSessionTaskDelegate {
    func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest,
        completionHandler: @escaping (URLRequest?) -> Void
    ) {
        completionHandler(nil)
    }
}

/// The queue of the host's activities and its sending (SPEC § 14.2, § 14.3).
///
/// The queue in memory is the truth for this launch, guarded by `lock` because `trackActivity` adds
/// to it on whichever thread the host calls from. The store holds what survives the app: it is read
/// once, before anything is written to it, and written whole after every change. Sending is
/// main-thread work, one attempt at a time.
enum FastoryActivities {
    static let maxActivities = 100
    static let maxAge: TimeInterval = 7 * 24 * 60 * 60
    static let requestTimeout: TimeInterval = 15

    static let redirectRefuser = FastoryActivityRedirectRefuser()
    static let liveSession: URLSession = {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = requestTimeout
        configuration.waitsForConnectivity = false
        return URLSession(configuration: configuration, delegate: redirectRefuser, delegateQueue: nil)
    }()

    static let performLiveRequest: (URLRequest, @escaping (Data?, URLResponse?, Error?) -> Void) -> Void = {
        request, completion in
        liveSession.dataTask(with: request) { data, response, error in
            completion(data, response, error)
        }.resume()
    }

    static func newActivityId() -> String {
        UUID().uuidString.lowercased()
    }

    // MARK: Seams

    static var store: FastoryActivityStoring = FastoryActivityFileStore()
    static var performRequest = performLiveRequest
    static var now: () -> Date = Date.init
    static var random: () -> Double = { Double.random(in: 0...1) }
    static var makeId: () -> String = newActivityId
    static var scheduleRetry: (TimeInterval, DispatchWorkItem) -> Void = { delay, work in
        DispatchQueue.main.asyncAfter(deadline: .now() + delay, execute: work)
    }
    /// Read on the main thread.
    static var isInForeground: () -> Bool = { UIApplication.shared.applicationState != .background }
    /// Runs on the caller's thread between a call's read of its fan and its first `accept`, where a
    /// transition may begin. Seam for tests, which make one begin there.
    static var betweenReadAndAccept: () -> Void = {}

    // MARK: State under `lock`

    private enum Loading {
        case notStarted, reading, waitingForUnlock, loaded
    }

    private static let lock = NSLock()
    private static var queue = FastoryActivitySnapshot(owner: nil, activities: [])
    private static var loading = Loading.notStarted
    /// What happened before the stored queue was read, as tests on its owner: `true` drops it.
    private static var dropsStoredOwner: [(FastoryActivityOwner?) -> Bool] = []
    private static var sequence = 0
    private static var inFlight: String?
    /// Reported once the write that stores their removal lands.
    private static var unreported: [FastoryActivityNotCredited] = []
    /// From the call that starts an identity transition to the step that stores the identity it
    /// lands on, the owner it lands on — `.some(nil)` when no fan will be identified, `.none` with no
    /// transition under way. `Fastory.identity` still names the outgoing fan in that window, which
    /// the erasure of the fan's web data makes seconds long: the queue reads this instead, accepts
    /// no call for the outgoing fan, and sends nothing until the transition has landed.
    private static var landing: FastoryActivityOwner?? = .none
    private static var landingTransition = 0
    /// Moved by every transition that begins and every configuration about to change: a call that
    /// read its fan under another value is read again before it is queued.
    private static var epoch = 0
    /// Whether the launch has yet to decide if the fan it restored stays, and whether an expiry was
    /// held back meanwhile (SPEC § 14.2).
    private static var launchUndecided = false
    private static var expiryOwedAtLaunch = false
    /// Counts the launch runs, so that a settlement scheduled for one never ends the next.
    private static var launchRuns = 0

    // MARK: Main-thread state

    private enum Attempt {
        case sending
        case renewing
    }

    private static var attempt: Attempt?
    /// Advanced by every transition that changes the identity in force or erases the queue: an
    /// answer or a renewal that comes back under another one is ignored.
    private static var attemptGeneration = 0
    private static var failuresInARow = 0
    private static var holdUntil: Date?
    private static var timer: DispatchWorkItem?
    private static var nextRequestFollowsRenewal = false
    private static var triggeredBeforeLoading = false
    private static var writing = false
    private static var writeAgain = false
    private static var sessionArrivals = 0
    private static var observers: [NSObjectProtocol] = []

    private static func locked<T>(_ work: () -> T) -> T {
        lock.lock()
        defer { lock.unlock() }
        return work()
    }

    private static func onMain(_ work: @escaping () -> Void) {
        if Thread.isMainThread {
            work()
        } else {
            DispatchQueue.main.async(execute: work)
        }
    }

    // MARK: - Accepting

    /// Adds an activity the host declared, before `trackActivity` returns (SPEC § 14.1). Storing and
    /// sending it are done after, on the main thread. `false` when a transition began since `owner`
    /// was read with `transition` — under way or already landed — and the call is then refused: the
    /// owner it was read for may be gone.
    static func accept(type: String, metadata: String, owner: FastoryActivityOwner, transition: Int) -> Bool {
        let accepted = now()
        let id = makeId()
        let added: Bool = locked {
            guard transition == epoch else { return false }
            if queue.owner != owner {
                if !queue.activities.isEmpty || queue.owner != nil {
                    queue.activities.removeAll()
                }
                if loading != .loaded {
                    dropsStoredOwner.append { $0 != nil && $0 != owner }
                }
                queue.owner = owner
            }
            removeExpiredLocked()
            sequence += 1
            queue.activities.append(FastoryQueuedActivity(
                id: id, type: type, metadata: metadata, occurredAt: accepted, sequence: sequence
            ))
            removeOverflowLocked()
            return true
        }
        guard added else { return false }
        DispatchQueue.main.async {
            persist()
            trigger(.call)
        }
        return true
    }

    /// The owner a call made now belongs to: the one a transition under way lands on, else
    /// `computed`, read from the identity in force.
    static func owner(ofCallFrom computed: FastoryActivityOwner?) -> FastoryActivityOwner? {
        locked { landing ?? computed }
    }

    /// What `accept` compares a call against: read before anything else the call reads.
    static var transitionCounter: Int {
        locked { epoch }
    }

    /// Read by a call before the configuration and the identity, in one step: the counter, and the
    /// owner a transition under way lands on. A window that lands between this read and the identity
    /// read still gives the call the fan it landed on, never the one it replaced.
    static func readForCall() -> (transition: Int, landing: FastoryActivityOwner??) {
        locked { (epoch, landing) }
    }

    /// The configuration is about to change: a call that read its fan before is read again.
    static func configurationWillChange() {
        locked { epoch += 1 }
    }

    /// A revocation the host is told of, or a fan signed out for a lost token, whose renewal step
    /// gave way to a transition under way: the fan's activities still go when the queue is theirs,
    /// reported to no one, with no window of their own.
    static func erase(ownedBy owner: FastoryActivityOwner?) {
        guard let owner else { return }
        let erased: Bool = locked {
            if loading != .loaded {
                dropsStoredOwner.append { $0 == owner }
            }
            guard queue.owner == owner else { return false }
            queue = FastoryActivitySnapshot(owner: nil, activities: [])
            return true
        }
        startReadingIfNeeded()
        guard erased else { return }
        onMain {
            endAttempt(resettingPace: true)
            persist()
        }
    }

    /// What a renewal step's hook hands back when it gave way: never a transition's own value, so
    /// `transitionLanded` ignores it.
    static let gaveWay = Int.min

    /// A renewal step through the fan's own credential — a session re-exchanged, a refusal, a fan
    /// whose token is gone — lands while a transition is under way: the renewal began before that
    /// transition and answers for the fan it is replacing, so it gives way, erasing nothing and
    /// opening no window of its own. With none under way it is the transition it reports.
    static func renewalResolved(_ identity: FastoryResolvedIdentity, config: FastoryConfig) -> Int {
        guard locked({ landing == nil }) else { return gaveWay }
        return identityResolved(identity, config: config)
    }

    static func renewalErased() -> Int {
        guard locked({ landing == nil }) else { return gaveWay }
        return erase()
    }

    private static func beginLandingLocked(_ owner: FastoryActivityOwner?) -> Int {
        landingTransition += 1
        epoch += 1
        landing = .some(owner)
        return landingTransition
    }

    /// The transition a hook of this file handed back `transition` for has stored the identity it
    /// lands on. A later transition's hook supersedes it, so only the latest one ends the window.
    static func transitionLanded(_ transition: Int) {
        let landed: Bool = locked {
            guard transition == landingTransition else { return false }
            landing = .none
            return true
        }
        guard landed else { return }
        onMain { trigger(.session) }
    }

    /// Removes what is older than seven days, never the activity in flight. An age below 0 counts as 0.
    /// While the launch has yet to decide whether the fan it restored stays, nothing is removed: the
    /// launch may still let them go, which erases the queue unreported (SPEC § 14.2).
    @discardableResult
    private static func removeExpiredLocked() -> Bool {
        guard !launchUndecided else {
            expiryOwedAtLaunch = true
            return false
        }
        return removeExpiredNowLocked()
    }

    private static func removeExpiredNowLocked() -> Bool {
        let limit = now().addingTimeInterval(-maxAge)
        let expired = queue.activities.filter { $0.occurredAt < limit && $0.id != inFlight }
        guard !expired.isEmpty else { return false }
        let ids = Set(expired.map(\.id))
        queue.activities.removeAll { ids.contains($0.id) }
        unreported += expired.map { notCredited($0, FastoryActivityVerdict(reason: .expired, code: nil)) }
        return true
    }

    /// Removes the oldest activities beyond the cap, never the one in flight: the next one goes in
    /// its place.
    private static func removeOverflowLocked() {
        while queue.activities.count > maxActivities,
              let index = queue.activities.firstIndex(where: { $0.id != inFlight }) {
            let dropped = queue.activities.remove(at: index)
            unreported.append(notCredited(dropped, FastoryActivityVerdict(reason: .queueFull, code: nil)))
        }
    }

    private static func notCredited(
        _ activity: FastoryQueuedActivity,
        _ verdict: FastoryActivityVerdict
    ) -> FastoryActivityNotCredited {
        let metadata = (try? JSONSerialization.jsonObject(with: Data(activity.metadata.utf8))) as? [String: Any]
        return FastoryActivityNotCredited(
            activityType: activity.type,
            metadata: metadata ?? [:],
            reason: verdict.reason,
            code: verdict.reason == .rejected ? verdict.code : nil
        )
    }

    // MARK: - Transitions (SPEC § 14.2)

    /// A fan was restored at launch, and the launch has yet to decide whether they stay.
    static func launchDecisionBegan() {
        locked {
            launchUndecided = true
            launchRuns += 1
        }
    }

    /// The launch has decided whether the fan it restored stays: the expiry held back meanwhile runs
    /// on the next turn of the main thread, so that a transition settling it in this turn — a
    /// `logout()`, a revocation — lands first, and a queue it erases reports nothing.
    static func launchSettled() {
        let run: Int? = locked { launchUndecided ? launchRuns : nil }
        guard let run else { return }
        DispatchQueue.main.async {
            let expired: Bool = locked {
                guard launchUndecided, launchRuns == run else { return false }
                launchUndecided = false
                guard expiryOwedAtLaunch else { return false }
                expiryOwedAtLaunch = false
                return removeExpiredLocked()
            }
            if expired {
                persist()
            }
        }
    }

    /// A `configure`: a queue owned under another publishable key or environment is erased, at launch
    /// as at any later call. One that replaces the configuration in force drops the identity, which
    /// ends an attempt without erasing what waits for its owner.
    static func configured(_ config: FastoryConfig, replacesConfiguration: Bool) {
        let erases: Bool = locked {
            if replacesConfiguration {
                // The identity was dropped on the caller's thread: there is no window to wait for.
                landingTransition += 1
                epoch += 1
                landing = .none
            }
            if loading != .loaded {
                dropsStoredOwner.append { owner in owner.map { !$0.isConfigured(by: config) } ?? false }
            }
            guard let owner = queue.owner, !owner.isConfigured(by: config) else { return false }
            queue = FastoryActivitySnapshot(owner: nil, activities: [])
            return true
        }
        startReadingIfNeeded()
        onMain {
            observeTheApplicationOnce()
            if erases {
                endAttempt(resettingPace: true)
                persist()
            } else if replacesConfiguration {
                endAttempt(resettingPace: false)
            }
        }
    }

    /// `logout()`, a revocation, a stored identity let go: every activity goes, reported to no one,
    /// stored ones included even when nothing has configured the SDK yet. Returns the transition to
    /// report as landed once the identity is stored.
    @discardableResult
    static func erase() -> Int {
        let (transition, erased): (Int, Bool) = locked {
            let erased = queue.owner != nil || !queue.activities.isEmpty
            queue = FastoryActivitySnapshot(owner: nil, activities: [])
            if loading != .loaded {
                dropsStoredOwner.append { _ in true }
            }
            return (beginLandingLocked(nil), erased)
        }
        startReadingIfNeeded()
        onMain {
            endAttempt(resettingPace: true)
            if erased {
                persist()
            }
        }
        return transition
    }

    /// An `identify` resolved `identity`: the queue is erased unless it is its owner's — `anonymous`
    /// included, even when the SDK was already anonymous.
    @discardableResult
    static func identityResolved(_ identity: FastoryResolvedIdentity, config: FastoryConfig) -> Int {
        let resolved = FastoryActivityOwner(identity: identity, config: config)
        let (transition, erases): (Int, Bool) = locked {
            if loading != .loaded {
                dropsStoredOwner.append { $0 != nil && $0 != resolved }
            }
            let transition = beginLandingLocked(resolved)
            guard let owner = queue.owner, owner != resolved else { return (transition, false) }
            queue = FastoryActivitySnapshot(owner: nil, activities: [])
            return (transition, true)
        }
        if erases {
            onMain {
                endAttempt(resettingPace: true)
                persist()
            }
        }
        return transition
    }

    /// The identity in force went without the queue being erased — an `identify` that failed past
    /// its pre-flight, a configuration replaced under the same key and environment: the attempt
    /// ends, and the activities wait for their owner.
    @discardableResult
    static func identityLeft() -> Int {
        let transition = locked { beginLandingLocked(nil) }
        onMain { endAttempt(resettingPace: false) }
        return transition
    }

    /// The fan's embed session was set: a resolution, a renewal that landed.
    static func sessionBecameAvailable() {
        onMain {
            sessionArrivals += 1
            trigger(.session)
        }
    }

    private static func endAttempt(resettingPace: Bool) {
        attemptGeneration += 1
        attempt = nil
        nextRequestFollowsRenewal = false
        locked { inFlight = nil }
        timer?.cancel()
        timer = nil
        if resettingPace {
            failuresInARow = 0
            holdUntil = nil
        }
    }

    // MARK: - Reading back

    private static func startReadingIfNeeded() {
        let starts: Bool = locked {
            guard loading == .notStarted || loading == .waitingForUnlock else { return false }
            loading = .reading
            return true
        }
        guard starts else { return }
        store.read { result in
            onMain { finishReading(result) }
        }
    }

    private static func finishReading(_ result: FastoryActivityStoreRead) {
        let stored: FastoryActivitySnapshot?
        switch result {
        case .unavailable:
            locked { loading = .waitingForUnlock }
            return
        case .empty:
            stored = nil
        case .stored(let snapshot):
            stored = snapshot
        }
        let config = Fastory.config
        let changed: Bool = locked {
            var kept = stored
            if let owner = kept?.owner,
               dropsStoredOwner.contains(where: { $0(owner) }) || config.map({ !owner.isConfigured(by: $0) }) == true {
                kept = nil
            }
            dropsStoredOwner = []
            let early = queue.activities
            let earlyIds = Set(early.map(\.id))
            var merged = (kept?.activities ?? []).filter { !earlyIds.contains($0.id) } + early
            for index in merged.indices {
                let activity = merged[index]
                merged[index] = FastoryQueuedActivity(
                    id: activity.id, type: activity.type, metadata: activity.metadata,
                    occurredAt: activity.occurredAt, sequence: index + 1
                )
            }
            sequence = merged.count
            queue = FastoryActivitySnapshot(owner: queue.owner ?? kept?.owner, activities: merged)
            loading = .loaded
            removeExpiredLocked()
            removeOverflowLocked()
            return queue != (stored ?? FastoryActivitySnapshot(owner: nil, activities: [])) || !unreported.isEmpty
        }
        if changed {
            persist()
        }
        if triggeredBeforeLoading {
            triggeredBeforeLoading = false
            trigger(.session)
        }
    }

    private static func observeTheApplicationOnce() {
        guard observers.isEmpty else { return }
        let center = NotificationCenter.default
        observers = [
            center.addObserver(forName: UIApplication.didBecomeActiveNotification, object: nil, queue: .main) { _ in
                startReadingIfNeeded()
                trigger(.foreground)
            },
            center.addObserver(forName: UIApplication.protectedDataDidBecomeAvailableNotification, object: nil, queue: .main) { _ in
                startReadingIfNeeded()
            },
        ]
    }

    // MARK: - Storing, then reporting

    /// Writes the queue whole. The events of the removals it carries are emitted once it is stored,
    /// so an app killed in between does not report the same activity twice; a write that fails keeps
    /// them for the next one, and keeps every activity in memory to be sent during this launch.
    private static func persist() {
        guard locked({ loading == .loaded }) else { return }
        guard !writing else {
            writeAgain = true
            return
        }
        writing = true
        let (snapshot, events): (FastoryActivitySnapshot, [FastoryActivityNotCredited]) = locked {
            defer { unreported = [] }
            return (queue, unreported)
        }
        store.write(snapshot) { stored in
            onMain {
                writing = false
                if stored {
                    for event in events {
                        Fastory.eventsDelegate?.fastoryActivityNotCredited(event)
                    }
                } else {
                    locked { unreported = events + unreported }
                }
                if writeAgain {
                    writeAgain = false
                    persist()
                }
            }
        }
    }

    // MARK: - Sending (SPEC § 14.3)

    private enum Trigger {
        case call, foreground, session, timer
    }

    private static func trigger(_ trigger: Trigger) {
        guard locked({ loading == .loaded }) else {
            triggeredBeforeLoading = true
            return
        }
        // A transition under way starts nothing; its landing triggers the next attempt.
        guard locked({ landing == nil }) else { return }
        guard attempt == nil, isInForeground() else { return }
        if trigger != .timer, let holdUntil, now() < holdUntil {
            return
        }
        startAttempt()
    }

    /// The owner of activities the identity in force may send.
    private static var currentOwner: FastoryActivityOwner? {
        owner(ofCallFrom: FastoryActivityOwner(identity: Fastory.identity, config: Fastory.config))
    }

    private static func startAttempt() {
        holdUntil = nil
        attempt = .sending
        sendNext(generation: attemptGeneration)
    }

    private static func sendNext(generation: Int) {
        guard generation == attemptGeneration else { return }
        // Nothing is sent in the background: the attempt stops here, with no failure counted, and
        // the application's return to the foreground starts the next one.
        guard isInForeground(), locked({ landing == nil }) else {
            attempt = nil
            return
        }
        let owner = currentOwner
        // A session in force means the launch has kept the fan it restored: the expiry runs before
        // the request whatever the launch has yet to settle, so an expired activity is never sent.
        let holdsSession = Fastory.delegatedSessionToken != nil
        let (next, expired): (FastoryQueuedActivity?, Bool) = locked {
            let expired = holdsSession ? removeExpiredNowLocked() : removeExpiredLocked()
            guard owner != nil, queue.owner == owner else { return (nil, expired) }
            return (queue.activities.first, expired)
        }
        if expired {
            persist()
        }
        guard let next else {
            // Nothing of the identity in force is left to send.
            attempt = nil
            if owner != nil, locked({ queue.owner == owner }) {
                failuresInARow = 0
                timer?.cancel()
                timer = nil
            }
            return
        }
        guard let session = Fastory.delegatedSessionToken, let config = Fastory.config else {
            askForSession(after401: false, generation: generation)
            return
        }
        let followsRenewal = nextRequestFollowsRenewal
        nextRequestFollowsRenewal = false
        locked { inFlight = next.id }
        attempt = .sending
        performRequest(request(for: next, sessionToken: session, environment: config.environment)) { data, response, error in
            let status = error == nil ? (response as? HTTPURLResponse)?.statusCode : nil
            DispatchQueue.main.async {
                answered(next, status: status, body: data, followsRenewal: followsRenewal, generation: generation)
            }
        }
    }

    private static func answered(
        _ activity: FastoryQueuedActivity,
        status: Int?,
        body: Data?,
        followsRenewal: Bool,
        generation: Int
    ) {
        guard generation == attemptGeneration, locked({ inFlight == activity.id }) else { return }
        let answer = FastoryActivityAnswerClassifier.classify(
            httpStatus: status, body: body, sentId: activity.id, afterRenewal: followsRenewal
        )
        let stillQueued: Bool = locked {
            inFlight = nil
            guard queue.activities.contains(where: { $0.id == activity.id }) else { return false }
            if answer.leaves {
                queue.activities.removeAll { $0.id == activity.id }
                if let verdict = answer.verdict {
                    unreported.append(notCredited(activity, verdict))
                }
            }
            return true
        }
        guard stillQueued else {
            attempt = nil
            return
        }
        if answer.leaves {
            persist()
        }
        if answer.attemptContinues {
            sendNext(generation: generation)
            return
        }
        if answer.renewsSession {
            askForSession(after401: true, generation: generation)
            return
        }
        attemptFailed(holdsTriggers: answer.holdsTriggers)
    }

    /// Asks for the owner's session as § 2.6.3 renews it, one renewal at a time. Its return starts
    /// the next attempt; a renewal the server answered with a 429 or a 5xx paces the triggers like
    /// the same answer to a request, and one that got no answer does not.
    private static func askForSession(after401: Bool, generation: Int) {
        attempt = .renewing
        let arrivals = sessionArrivals
        Fastory.renewForActivities { paced in
            guard generation == attemptGeneration else { return }
            attempt = nil
            if sessionArrivals != arrivals, Fastory.delegatedSessionToken != nil {
                nextRequestFollowsRenewal = after401
                trigger(.session)
            } else {
                attemptFailed(holdsTriggers: paced)
            }
        }
    }

    private static func attemptFailed(holdsTriggers: Bool) {
        attempt = nil
        failuresInARow += 1
        let delay = FastoryActivitySchedule.drawnDelay(
            nominal: FastoryActivitySchedule.nominalDelay(failuresInARow: failuresInARow),
            unit: random()
        )
        holdUntil = holdsTriggers ? now().addingTimeInterval(delay) : nil
        timer?.cancel()
        let generation = attemptGeneration
        let work = DispatchWorkItem {
            guard generation == attemptGeneration else { return }
            timer = nil
            trigger(.timer)
        }
        timer = work
        scheduleRetry(delay, work)
    }

    /// `POST {apiBase}/sdk/activities` with the owner's embed session; the body is canonical JSON.
    static func request(
        for activity: FastoryQueuedActivity,
        sessionToken: String,
        environment: FastoryEnvironment
    ) -> URLRequest {
        var request = URLRequest(url: environment.apiBaseURL.appendingPathComponent("sdk/activities"))
        request.httpMethod = "POST"
        request.timeoutInterval = requestTimeout
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue("Bearer \(sessionToken)", forHTTPHeaderField: "Authorization")
        let quote = { (text: String) in FastoryActivityCanonicalJSON.string(text as NSString) ?? "\"\"" }
        let body = "{\"id\":\(quote(activity.id)),\"type\":\(quote(activity.type)),"
            + "\"metadata\":\(activity.metadata),\"occurredAt\":\(quote(timestamp(activity.occurredAt)))}"
        request.httpBody = Data(body.utf8)
        return request
    }

    /// ISO 8601 in UTC, with milliseconds.
    private static func timestamp(_ date: Date) -> String {
        let milliseconds = Int64((date.timeIntervalSince1970 * 1000).rounded(.down))
        let seconds = Date(timeIntervalSince1970: TimeInterval(milliseconds.quotientAndRemainder(dividingBy: 1000).quotient))
        let remainder = Int((milliseconds % 1000 + 1000) % 1000)
        return timestampFormatter.string(from: seconds) + String(format: ".%03dZ", remainder)
    }

    private static let timestampFormatter: DateFormatter = {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = TimeZone(identifier: "UTC")
        formatter.calendar = Calendar(identifier: .gregorian)
        formatter.dateFormat = "yyyy-MM-dd'T'HH:mm:ss"
        return formatter
    }()

    // MARK: - Tests

    static var queuedForTesting: [FastoryQueuedActivity] { locked { queue.activities } }

    static var isSendableForTesting: Bool {
        let owner = currentOwner
        return locked { owner != nil && queue.owner == owner }
    }

    static var inFlightForTesting: String? { locked { inFlight } }

    static var holdsTriggersForTesting: Bool { holdUntil.map { now() < $0 } ?? false }

    /// Forgets the queue in memory and restores every seam. What is stored stays stored, as it would
    /// for a new process.
    static func reset() {
        for observer in observers {
            NotificationCenter.default.removeObserver(observer)
        }
        observers = []
        locked {
            queue = FastoryActivitySnapshot(owner: nil, activities: [])
            loading = .notStarted
            dropsStoredOwner = []
            sequence = 0
            inFlight = nil
            unreported = []
            landing = .none
            landingTransition += 1
            epoch += 1
            launchUndecided = false
            expiryOwedAtLaunch = false
        }
        attempt = nil
        attemptGeneration += 1
        failuresInARow = 0
        holdUntil = nil
        timer?.cancel()
        timer = nil
        nextRequestFollowsRenewal = false
        triggeredBeforeLoading = false
        writing = false
        writeAgain = false
        store = FastoryActivityFileStore()
        performRequest = performLiveRequest
        now = Date.init
        random = { Double.random(in: 0...1) }
        makeId = newActivityId
        scheduleRetry = { delay, work in
            DispatchQueue.main.asyncAfter(deadline: .now() + delay, execute: work)
        }
        isInForeground = { UIApplication.shared.applicationState != .background }
        betweenReadAndAccept = {}
    }
}
