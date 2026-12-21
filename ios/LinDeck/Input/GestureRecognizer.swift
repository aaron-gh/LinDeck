import Foundation

// Gesture recognition, a port of GestureRecognizer.kt on Android (from VoxDeck, itself ported from
// Portputer, Apache-2.0). No UIKit: GesturePadUIView feeds it touches, and the self-test feeds it
// synthetic ones on the Mac.
//
// Positions are in points (Android's dp, 1:1). Times are in milliseconds from any fixed starting point.

enum GestureDirection: String, CaseIterable, Sendable {
    case up, down, left, right

    var vertical: Bool { self == .up || self == .down }
}

/// Gesture IDs, as stored in gesture bindings (the same as Android's).
enum Gestures {
    static let maxFingers = 4

    private static func fingerPrefix(_ fingers: Int) -> String {
        switch fingers {
        case 2: return "two-finger-"
        case 3: return "three-finger-"
        case 4: return "four-finger-"
        default: return ""
        }
    }

    static func swipeID(_ fingers: Int, _ path: [GestureDirection]) -> String {
        "\(fingerPrefix(fingers))swipe-\(path.map(\.rawValue).joined(separator: "-"))"
    }

    static func tapID(_ fingers: Int, _ taps: Int) -> String {
        let kind: String
        switch taps {
        case 1: kind = "tap"
        case 2: kind = "double-tap"
        default: kind = "triple-tap"
        }
        return fingerPrefix(fingers) + kind
    }

    static func holdID(_ fingers: Int) -> String { "\(fingerPrefix(fingers))hold" }

    static func doubleTapHoldID(_ fingers: Int) -> String { "\(fingerPrefix(fingers))double-tap-hold" }

    /// A gesture's name, from its ID, such as "Two-finger swipe up then left".
    static func label(_ id: String) -> String {
        var fingers = ""
        var rest = id
        if let r = id.range(of: "-finger-"), r.lowerBound > id.startIndex {
            let tail = String(id[r.upperBound...])
            switch id[..<r.lowerBound] {
            case "two": fingers = "Two-finger "; rest = tail
            case "three": fingers = "Three-finger "; rest = tail
            case "four": fingers = "Four-finger "; rest = tail
            default: break
            }
        }
        let what: String
        switch rest {
        case "tap": what = "tap"
        case "double-tap": what = "double tap"
        case "triple-tap": what = "triple tap"
        case "hold": what = "touch and hold"
        case "double-tap-hold": what = "double tap and hold"
        default:
            if rest.hasPrefix("swipe-") {
                let parts = rest.dropFirst(6).split(separator: "-", maxSplits: 1, omittingEmptySubsequences: false)
                what = parts.count == 2 ? "swipe \(parts[0]) then \(parts[1])" : "swipe \(parts.first ?? "")"
            } else {
                what = rest
            }
        }
        return fingers.isEmpty ? what.prefix(1).uppercased() + what.dropFirst() : fingers + what
    }

    struct Group: Sendable {
        let title: String
        let gestures: [String]
    }

    /// Every gesture, for configuring them: for each number of fingers, the basic gestures, then
    /// back-and-forth swipes, then angle swipes.
    static let catalog: [Group] = {
        var groups: [Group] = []
        for fingers in 1...maxFingers {
            let title = ["One Finger", "Two Fingers", "Three Fingers", "Four Fingers"][fingers - 1]
            var basic = GestureDirection.allCases.map { swipeID(fingers, [$0]) }
            for taps in 1...3 { basic.append(tapID(fingers, taps)) }
            basic.append(holdID(fingers))
            basic.append(doubleTapHoldID(fingers))
            var backAndForth: [String] = []
            var angle: [String] = []
            for first in GestureDirection.allCases {
                for second in GestureDirection.allCases where first != second {
                    if first.vertical == second.vertical {
                        backAndForth.append(swipeID(fingers, [first, second]))
                    } else {
                        angle.append(swipeID(fingers, [first, second]))
                    }
                }
            }
            groups.append(Group(title: title, gestures: basic))
            groups.append(Group(title: "\(title) Back-and-Forth", gestures: backAndForth))
            groups.append(Group(title: "\(title) Angle", gestures: angle))
        }
        return groups
    }()

    static let all: Set<String> = Set(catalog.flatMap(\.gestures))

    /// A straight swipe with one or more fingers, such as "two-finger-swipe-up".
    static func straightSwipe(_ id: String) -> (fingers: Int, direction: GestureDirection)? {
        for fingers in 1...maxFingers {
            for direction in GestureDirection.allCases where swipeID(fingers, [direction]) == id {
                return (fingers, direction)
            }
        }
        return nil
    }
}

/// A finger's position and whether it is on the screen.
struct GestureTouch: Sendable {
    let id: Int
    let x: Double
    let y: Double
    let down: Bool
}

/// Turns touches into gesture IDs.
final class GestureRecognizer {
    /// Movement past this makes a touch a swipe rather than a tap or a hold.
    static let moveSlop = 20.0
    /// The shortest path that counts as a swipe.
    static let swipeMin = 36.0
    /// Path is measured in pieces of about this length.
    static let step = 12.0
    /// The shortest part of an angle or back-and-forth swipe.
    static let partMin = 32.0
    /// The longest time between the taps of a double or triple tap.
    static let tapGapMs = 300
    /// How long fingers stay still to make a hold.
    static let holdMs = 600

    private struct Point {
        let x: Double
        let y: Double
    }

    private final class Finger {
        let id: Int
        var down = true
        var path: [Point]

        init(_ touch: GestureTouch) {
            id = touch.id
            path = [Point(x: touch.x, y: touch.y)]
        }

        func travelled() -> Double {
            guard let first = path.first, let last = path.last else { return 0 }
            return GestureRecognizer.distance(first, last)
        }

        func length() -> Double {
            zip(path, path.dropFirst()).reduce(0) { $0 + GestureRecognizer.distance($1.0, $1.1) }
        }
    }

    /// The fingers of the touch in progress: from the first finger down to the last finger up.
    private var fingers: [Finger] = []

    /// The most fingers down at once.
    private var most = 0
    private var moved = false
    private var holdFired = false
    private var holdAt: Int?

    /// Taps made so far, waiting to see if another follows.
    private var taps = 0
    private var tapFingers = 0
    private var tapWaitUntil: Int?

    /// For each finger count, the taps after which no longer gesture is possible, so the gesture is
    /// reported at once.
    private var tapDepth = Array(repeating: 3, count: Gestures.maxFingers)

    init() {}

    /// Every finger's state, as a touch changes. Returns gestures completed.
    func touch(_ touches: [GestureTouch], now: Int) -> [String] {
        var out = expire(now)
        var landed = false
        for touch in touches {
            let index = fingers.firstIndex { $0.id == touch.id }
            if let index {
                let finger = fingers[index]
                if touch.down && !finger.down {
                    // The same pointer ID, put down again within the touch.
                    fingers[index] = Finger(touch)
                    landed = true
                } else if finger.down {
                    finger.path.append(Point(x: touch.x, y: touch.y))
                    finger.down = touch.down
                }
            } else if touch.down {
                fingers.append(Finger(touch))
                landed = true
            }
        }
        if landed {
            tapWaitUntil = nil
            if !moved && !holdFired { holdAt = now + Self.holdMs }
        }
        let down = fingers.filter(\.down).count
        most = max(most, down)
        if !moved && !holdFired && fingers.contains(where: { $0.travelled() > Self.moveSlop }) {
            moved = true
            holdAt = nil
            flushTaps(&out)
        }
        if down == 0 && !fingers.isEmpty { finish(now, &out) }
        return out
    }

    /// When a deadline passes with no touch: the end of a tap series, or a hold reached.
    func tick(now: Int) -> [String] {
        var out = expire(now)
        if let at = holdAt, at <= now {
            holdAt = nil
            holdFired = true
            let count = most
            if count <= Gestures.maxFingers {
                if taps == 1 && tapFingers == count {
                    out.append(Gestures.doubleTapHoldID(count))
                    taps = 0
                } else {
                    flushTaps(&out)
                    out.append(Gestures.holdID(count))
                }
            }
            taps = 0
        }
        return out
    }

    /// Milliseconds until tick(now:) has something to do, or nil.
    func wakeIn(now: Int) -> Int? {
        [tapWaitUntil, holdAt].compactMap { $0 }.min().map { max(0, $0 - now) }
    }

    /// Forgets the touch in progress and any taps waiting.
    func reset() {
        clearTouch()
        taps = 0
        tapWaitUntil = nil
    }

    func setTapDepth(_ depth: [Int]) {
        tapDepth = depth
    }

    private func clearTouch() {
        fingers.removeAll()
        most = 0
        moved = false
        holdFired = false
        holdAt = nil
    }

    private func expire(_ now: Int) -> [String] {
        var out: [String] = []
        if fingers.isEmpty, let until = tapWaitUntil, until <= now { flushTaps(&out) }
        return out
    }

    private func flushTaps(_ out: inout [String]) {
        if taps > 0 { out.append(Gestures.tapID(tapFingers, taps)) }
        taps = 0
        tapWaitUntil = nil
    }

    private func finish(_ now: Int, _ out: inout [String]) {
        let count = most
        let wasMoved = moved
        let wasHeld = holdFired
        let path = wasMoved && count <= Gestures.maxFingers ? swipe() : nil
        clearTouch()
        if wasHeld { return }
        if count > Gestures.maxFingers {
            taps = 0
            return
        }
        if wasMoved {
            if let path { out.append(Gestures.swipeID(count, path)) }
            return
        }
        if taps > 0 && tapFingers != count { flushTaps(&out) }
        taps += 1
        tapFingers = count
        let depth = tapDepth.indices.contains(max(count, 1) - 1) ? tapDepth[max(count, 1) - 1] : 3
        if taps >= depth {
            flushTaps(&out)
        } else {
            tapWaitUntil = now + Self.tapGapMs
        }
    }

    /// The directions of the touch's longest path, if every finger that moved set off the same way.
    private func swipe() -> [GestureDirection]? {
        // The first of the longest, as Kotlin's maxByOrNull.
        var longest: Finger?
        for f in fingers where longest == nil || f.length() > longest!.length() { longest = f }
        guard let longest else { return nil }
        let path = Self.directions(longest.path)
        guard let first = path.first else { return nil }
        let agree = fingers.allSatisfy { f in
            let d = Self.directions(f.path).first
            return d == nil || d == first
        }
        return agree ? path : nil
    }

    private static func distance(_ a: Point, _ b: Point) -> Double {
        hypot(b.x - a.x, b.y - a.y)
    }

    static func directionBetween(_ dx: Double, _ dy: Double) -> GestureDirection {
        if abs(dx) > abs(dy) { return dx > 0 ? .right : .left }
        return dy > 0 ? .down : .up
    }

    private static func directionBetween(_ a: Point, _ b: Point) -> GestureDirection {
        directionBetween(b.x - a.x, b.y - a.y)
    }

    /// The directions a finger's path went in: one for a straight swipe, two for an angle or
    /// back-and-forth swipe, none when it isn't any of these.
    private static func directions(_ path: [Point]) -> [GestureDirection] {
        guard let first = path.first, let last = path.last else { return [] }
        var runs: [(direction: GestureDirection, length: Double)] = []
        func add(_ direction: GestureDirection, _ length: Double) {
            if let tail = runs.last, tail.direction == direction {
                runs[runs.count - 1].length += length
            } else {
                runs.append((direction, length))
            }
        }
        var anchor = first
        for point in path {
            let length = distance(anchor, point)
            if length >= step {
                add(directionBetween(anchor, point), length)
                anchor = point
            }
        }
        let rest = distance(anchor, last)
        if rest > 0 { add(directionBetween(anchor, last), rest) }
        let total = runs.reduce(0) { $0 + $1.length }
        if total < swipeMin { return [] }
        // Short runs are wobble: removed, shortest first. The length is absolute so that a long swipe
        // can end in a short turn.
        while true {
            var i = 1
            while i < runs.count {
                if runs[i - 1].direction == runs[i].direction {
                    runs[i - 1].length += runs[i].length
                    runs.remove(at: i)
                } else {
                    i += 1
                }
            }
            var shortest: Int?
            for (j, r) in runs.enumerated() where r.length < partMin {
                if shortest == nil || r.length < runs[shortest!].length { shortest = j }
            }
            guard let shortest else { break }
            runs.remove(at: shortest)
        }
        if runs.count == 1 || runs.count == 2 { return runs.map(\.direction) }
        // Too many corners for an angle swipe: a straight swipe if it mostly went one way.
        return distance(first, last) >= total * 0.5 ? [directionBetween(first, last)] : []
    }
}
