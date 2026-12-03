import Foundation

/// Why `Fastory.trackActivity` refused a call (SPEC § 14.1). A refused call never enters the queue.
public enum FastoryActivityError: Error, Equatable, Sendable {
    /// `configure` was never called.
    case notConfigured
    /// The SDK holds no identified fan.
    case fanNotIdentified
    /// The type is blank, longer than 255 UTF-16 code units, or holds U+0000 or an unpaired surrogate.
    case invalidType
    /// The metadata is not a JSON object the API can store, or its canonical text is longer than
    /// 4,096 bytes.
    case invalidMetadata

    /// The machine-readable code (SPEC § 14.1). Hosts branch on this, never on a message.
    public var code: String {
        switch self {
        case .notConfigured: return "not_configured"
        case .fanNotIdentified: return "fan_not_identified"
        case .invalidType: return "invalid_activity_type"
        case .invalidMetadata: return "invalid_activity_metadata"
        }
    }
}

/// Why an activity left the queue without a star (SPEC § 14.4). Raw values are the wire names.
public enum FastoryActivityNotCreditedReason: String, Equatable, Sendable {
    /// The fan reached today's cap for this type.
    case typeCapReached = "type_cap_reached"
    /// The fan reached today's cap on activities sent by the SDK, all types together.
    case sdkCapReached = "sdk_cap_reached"
    /// The workspace has no season in progress to credit.
    case noCurrentSeason = "no_current_season"
    /// The server refused the activity for good; `code` carries the API's code when it named one.
    case rejected
    /// It was the oldest activity not being sent of a full queue when another was accepted.
    case queueFull = "queue_full"
    /// It waited more than 7 days without being sent.
    case expired
}

/// The payload of `fastoryActivityNotCredited` (SPEC § 14.4): one activity that left the queue
/// without a star. `activityType` and `metadata` are the activity's, so the host can tell which of
/// its declarations it concerns — after a round trip through JSON, so key order and number types may
/// differ from what was passed. `code` is `nil` for every reason but `rejected`.
public struct FastoryActivityNotCredited: Equatable {
    public let activityType: String
    public let metadata: [String: Any]
    public let reason: FastoryActivityNotCreditedReason
    public let code: String?

    // So a host can build one to test its delegate.
    public init(
        activityType: String,
        metadata: [String: Any] = [:],
        reason: FastoryActivityNotCreditedReason,
        code: String? = nil
    ) {
        self.activityType = activityType
        self.metadata = metadata
        self.reason = reason
        self.code = code
    }

    public static func == (lhs: FastoryActivityNotCredited, rhs: FastoryActivityNotCredited) -> Bool {
        lhs.activityType == rhs.activityType
            && lhs.reason == rhs.reason
            && lhs.code == rhs.code
            && NSDictionary(dictionary: lhs.metadata).isEqual(to: rhs.metadata)
    }
}

/// The canonical JSON text of SPEC § 14.1 — what ECMAScript's `JSON.stringify` writes — which is
/// what the 4,096-byte limit measures and what the request carries, so the size the API measures is
/// the size the SDK measured. Foundation's encoder escapes `/` and writes `10000000.0`, so it is
/// used for neither.
enum FastoryActivityCanonicalJSON {
    /// The canonical text of `metadata`, or `nil` when it is not a JSON object the API can store: a
    /// key that is not a string, a value JSON cannot carry, U+0000 or an unpaired surrogate in a key
    /// or a string, a key `__proto__`, or a key `constructor` holding an object with a key
    /// `prototype`, at any depth. Keys are written in sorted order; the size does not depend on it.
    static func metadataText(_ metadata: Any) -> String? {
        guard let members = Self.object(metadata) else { return nil }
        var text = ""
        var path = Set<ObjectIdentifier>()
        if let container = reference(metadata) {
            path.insert(container)
        }
        guard write(object: members, into: &text, path: &path) else { return nil }
        return text
    }

    /// The identity of a container that is an object — an `NSArray` or an `NSDictionary`, which can
    /// hold themselves — `nil` for a Swift value, which cannot.
    private static func reference(_ value: Any) -> ObjectIdentifier? {
        guard type(of: value) is AnyClass else { return nil }
        return ObjectIdentifier(value as AnyObject)
    }

    /// Writing stops past this size: the text is refused beyond it anyway, and a value that contains
    /// itself would otherwise be written until the stack runs out.
    private static func fits(_ text: String) -> Bool {
        text.utf8.count <= FastoryActivityValidation.metadataMaxBytes
    }

    /// ECMAScript's `Number::toString` for a finite `value`: the shortest digits that read back as
    /// `value`, written as an integer up to 21 digits and in exponent form beyond.
    static func number(_ value: Double) -> String {
        if value == 0 { return "0" }
        if value < 0 { return "-" + number(-value) }
        // Swift's description already carries the shortest round-trip digits; only the layout
        // differs from ECMAScript's (`10000000.0`, `1e-07`, `1e+21`).
        let description = "\(value)"
        let parts = description.lowercased().split(separator: "e", maxSplits: 1)
        let mantissa = String(parts[0])
        let exponent = parts.count > 1 ? Int(parts[1]) ?? 0 : 0
        let pieces = mantissa.split(separator: ".", maxSplits: 1, omittingEmptySubsequences: false)
        let integer = String(pieces[0])
        let fraction = pieces.count > 1 ? String(pieces[1]) : ""
        var digits = Array(integer + fraction)
        var point = integer.count + exponent
        while digits.first == "0" {
            digits.removeFirst()
            point -= 1
        }
        while digits.last == "0" {
            digits.removeLast()
        }
        guard !digits.isEmpty else { return "0" }
        let k = digits.count
        let n = point
        let all = String(digits)
        if k <= n, n <= 21 {
            return all + String(repeating: "0", count: n - k)
        }
        if 0 < n, n <= 21 {
            return String(digits[..<n]) + "." + String(digits[n...])
        }
        if -6 < n, n <= 0 {
            return "0." + String(repeating: "0", count: -n) + all
        }
        let e = n - 1
        let sign = e < 0 ? "-" : "+"
        let head = k == 1 ? all : String(digits[0]) + "." + String(digits[1...])
        return head + "e" + sign + String(abs(e))
    }

    /// `value` quoted and escaped as `JSON.stringify` writes it, or `nil` when it holds U+0000 or an
    /// unpaired surrogate, which the API cannot store. Read code unit by code unit, since an
    /// `NSString` can carry an unpaired surrogate a Swift `String` would have repaired.
    static func string(_ value: NSString) -> String? {
        let length = value.length
        var units = [unichar](repeating: 0, count: length)
        value.getCharacters(&units, range: NSRange(location: 0, length: length))
        var text = "\""
        var index = 0
        while index < length {
            let unit = units[index]
            switch unit {
            case 0:
                return nil
            case 0x22:
                text += "\\\""
            case 0x5C:
                text += "\\\\"
            case 0x08:
                text += "\\b"
            case 0x0C:
                text += "\\f"
            case 0x0A:
                text += "\\n"
            case 0x0D:
                text += "\\r"
            case 0x09:
                text += "\\t"
            case 0x01...0x1F:
                text += String(format: "\\u%04x", unit)
            case 0xD800...0xDBFF:
                guard index + 1 < length, (0xDC00...0xDFFF).contains(units[index + 1]) else { return nil }
                let scalar = 0x10000 + ((UInt32(unit) - 0xD800) << 10) + (UInt32(units[index + 1]) - 0xDC00)
                guard let pair = Unicode.Scalar(scalar) else { return nil }
                text.unicodeScalars.append(pair)
                index += 1
            case 0xDC00...0xDFFF:
                return nil
            default:
                guard let scalar = Unicode.Scalar(unit) else { return nil }
                text.unicodeScalars.append(scalar)
            }
            index += 1
        }
        return text + "\""
    }

    /// The members of a JSON object, or `nil` when `value` is not one — a dictionary keyed by
    /// anything but strings included, which is refused rather than converted.
    private static func object(_ value: Any) -> [(key: String, value: Any)]? {
        if let object = value as? [String: Any] {
            return object.map { (key: $0.key, value: $0.value) }.sorted { $0.key < $1.key }
        }
        return nil
    }

    private static func write(
        object: [(key: String, value: Any)],
        into text: inout String,
        path: inout Set<ObjectIdentifier>
    ) -> Bool {
        text += "{"
        for (offset, member) in object.enumerated() {
            guard member.key != "__proto__",
                  !(member.key == "constructor" && Self.object(member.value)?.contains { $0.key == "prototype" } == true),
                  let key = string(member.key as NSString) else {
                return false
            }
            if offset > 0 { text += "," }
            text += key + ":"
            guard fits(text), write(value: member.value, into: &text, path: &path) else { return false }
        }
        text += "}"
        return fits(text)
    }

    /// `path` holds the containers being written around `value`: one met again contains itself,
    /// which JSON cannot carry, and is refused before the writer recurses into it.
    private static func write(value: Any, into text: inout String, path: inout Set<ObjectIdentifier>) -> Bool {
        let mirror = Mirror(reflecting: value)
        if mirror.displayStyle == .optional {
            guard let wrapped = mirror.children.first?.value else {
                text += "null"
                return true
            }
            return write(value: wrapped, into: &text, path: &path)
        }
        if value is NSNull {
            text += "null"
            return true
        }
        if let characters = value as? NSString {
            // Each code unit is at least one byte of UTF-8: a longer string cannot fit.
            guard characters.length <= FastoryActivityValidation.metadataMaxBytes,
                  let quoted = Self.string(characters) else { return false }
            text += quoted
            return fits(text)
        }
        if let number = value as? NSNumber {
            if CFGetTypeID(number) == CFBooleanGetTypeID() {
                text += number.boolValue ? "true" : "false"
                return true
            }
            let double = number.doubleValue
            guard double.isFinite else { return false }
            text += Self.number(double)
            return true
        }
        let container = reference(value)
        if let container {
            guard !path.contains(container) else { return false }
            path.insert(container)
        }
        defer {
            if let container { path.remove(container) }
        }
        if let members = Self.object(value) {
            return write(object: members, into: &text, path: &path)
        }
        if let array = value as? [Any] {
            text += "["
            for (offset, element) in array.enumerated() {
                if offset > 0 { text += "," }
                guard fits(text), write(value: element, into: &text, path: &path) else { return false }
            }
            text += "]"
            return fits(text)
        }
        return false
    }
}

/// The checks of SPEC § 14.1 that do not depend on the SDK's state.
enum FastoryActivityValidation {
    static let typeMaxUTF16Units = 255
    static let metadataMaxBytes = 4096

    /// Not blank — made of `White_Space` characters only, or empty — at most 255 UTF-16 code units,
    /// and free of U+0000 and of unpaired surrogates.
    static func isValid(type: String) -> Bool {
        guard type.utf16.count <= typeMaxUTF16Units,
              !type.unicodeScalars.allSatisfy({ $0.properties.isWhitespace }) else {
            return false
        }
        return FastoryActivityCanonicalJSON.string(type as NSString) != nil
    }

    /// The canonical text of `metadata` when it may be sent, `nil` when it is refused.
    static func metadataText(_ metadata: [String: Any]) -> String? {
        guard let text = FastoryActivityCanonicalJSON.metadataText(metadata),
              text.utf8.count <= metadataMaxBytes else {
            return nil
        }
        return text
    }
}
