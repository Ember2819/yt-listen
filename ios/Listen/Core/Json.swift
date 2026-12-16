import Foundation

/// Lenient read-only JSON access over JSONSerialization output, mirroring the Android `JsonObject.str/long/...` helpers.
/// Every accessor returns nil (never throws) when a key is missing or has another type.
struct JSON {
    let raw: Any?

    init(_ raw: Any?) { self.raw = raw }

    static func parse(_ data: Data) -> JSON? {
        guard let any = try? JSONSerialization.jsonObject(with: data, options: [.fragmentsAllowed]) else { return nil }
        return JSON(any)
    }

    static func parse(_ text: String) -> JSON? {
        guard let data = text.data(using: .utf8) else { return nil }
        return parse(data)
    }

    var object: [String: Any]? { raw as? [String: Any] }
    var array: [JSON]? { (raw as? [Any])?.map { JSON($0) } }
    var isNull: Bool { raw == nil || raw is NSNull }

    subscript(key: String) -> JSON { JSON(object?[key]) }
    subscript(index: Int) -> JSON {
        guard let a = raw as? [Any], index >= 0, index < a.count else { return JSON(nil) }
        return JSON(a[index])
    }

    /// Follows a path of keys and indices: `json.at("a", 0, "b")`.
    func at(_ path: Any...) -> JSON {
        var cur = self
        for p in path {
            if let k = p as? String { cur = cur[k] } else if let i = p as? Int { cur = cur[i] } else { return JSON(nil) }
        }
        return cur
    }

    /// Non-blank string; numbers are rendered as text.
    var string: String? {
        if let s = raw as? String { return s.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : s }
        if let n = raw as? NSNumber, !isBool(n) { return n.stringValue }
        return nil
    }

    var int64: Int64? {
        if let n = raw as? NSNumber, !isBool(n) { return n.int64Value }
        if let s = raw as? String { return Int64(s.trimmingCharacters(in: .whitespaces)) ?? Double(s).map { Int64($0) } }
        return nil
    }

    var int: Int? { int64.map { Int($0) } }

    var double: Double? {
        if let n = raw as? NSNumber, !isBool(n) { return n.doubleValue }
        if let s = raw as? String { return Double(s.trimmingCharacters(in: .whitespaces)) }
        return nil
    }

    var bool: Bool? {
        if let b = raw as? Bool, JSON.isBoolean(raw as Any) { return b }
        if let n = raw as? NSNumber, isBool(n) { return n.boolValue }
        if let s = raw as? String { return s == "true" ? true : (s == "false" ? false : nil) }
        return nil
    }

    private func isBool(_ n: NSNumber) -> Bool { JSON.isBoolean(n) }

    static func isBoolean(_ v: Any) -> Bool {
        #if canImport(ObjectiveC)
        if let n = v as? NSNumber { return CFGetTypeID(n) == CFBooleanGetTypeID() }
        return false
        #else
        return String(describing: type(of: v)).contains("Boolean")
        #endif
    }

    /// YouTube text objects: `{"simpleText": …}`, `{"runs": [{"text": …}]}` or `{"content": …}`.
    var text: String? {
        if let s = self["simpleText"].string { return s }
        if let runs = self["runs"].array {
            let joined = runs.compactMap { $0["text"].raw as? String }.joined()
            return joined.isEmpty ? nil : joined
        }
        if let s = self["content"].string { return s }
        return string
    }

    /// Depth-first search for every value stored under [key], up to [limit] hits.
    func findAll(_ key: String, limit: Int = .max) -> [JSON] {
        var out: [JSON] = []
        func walk(_ v: Any?) {
            if out.count >= limit { return }
            if let d = v as? [String: Any] {
                for (k, child) in d {
                    if k == key { out.append(JSON(child)); if out.count >= limit { return } }
                    walk(child)
                }
            } else if let a = v as? [Any] {
                for child in a { walk(child); if out.count >= limit { return } }
            }
        }
        walk(raw)
        return out
    }

    func first(_ key: String) -> JSON? { findAll(key, limit: 1).first }

    /// Depth-first search that keeps document order (dictionaries are unordered, so only arrays keep order;
    /// for YouTube result lists order lives in arrays, which is what matters).
    func findOrdered(_ keys: Set<String>) -> [(String, JSON)] {
        var out: [(String, JSON)] = []
        func walk(_ v: Any?) {
            if let d = v as? [String: Any] {
                var matched = false
                for k in keys where d[k] != nil {
                    out.append((k, JSON(d[k]))); matched = true
                }
                if matched { return }
                for (_, child) in d { walk(child) }
            } else if let a = v as? [Any] {
                for child in a { walk(child) }
            }
        }
        walk(raw)
        return out
    }
}
