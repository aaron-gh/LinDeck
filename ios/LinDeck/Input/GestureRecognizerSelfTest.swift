#if DEBUG
import Foundation

/// Gesture recognizer tests with synthetic touch tracks and a fake clock. Returns the failures. On
/// the Mac, with a main.swift that prints the result of GestureRecognizerSelfTest.run():
/// swiftc -swift-version 6 -D DEBUG KeyCodes.swift KeyProfile.swift StockProfiles.swift
///   GestureRecognizer.swift GestureRecognizerSelfTest.swift main.swift -o gesture-test
enum GestureRecognizerSelfTest {
    /// Feeds touches as GesturePadUIView does: ticks run when the fake clock reaches the time the
    /// recognizer asked for.
    final class Rig {
        let recognizer = GestureRecognizer()
        private(set) var now = 0
        private var wake: Int?
        private var out: [String] = []
        /// Added to event times: each check's times start after the last check's deadlines.
        private var base = 0

        func advance(to t: Int) {
            while let w = wake, w <= t {
                now = w
                deliver(recognizer.tick(now: w))
            }
            now = max(now, t)
        }

        func event(_ touches: [GestureTouch], at time: Int) {
            let t = base + time
            advance(to: t)
            deliver(recognizer.touch(touches, now: t))
        }

        private func deliver(_ g: [String]) {
            out += g
            wake = recognizer.wakeIn(now: now).map { now + max(1, $0) }
        }

        /// The gestures so far, after every deadline has passed.
        func take() -> [String] {
            advance(to: now + 5000)
            return taken()
        }

        /// The gestures so far, without waiting for deadlines.
        func taken() -> [String] {
            base = now + 1000
            defer { out.removeAll() }
            return out
        }

        // Fingers are numbered 1, 2, ... in each touch; finger n starts 40 points right of finger 1.

        /// Fingers put down one after another (10 ms apart), held still for [holdMs], lifted.
        func tap(_ fingers: Int = 1, at t: Int, holdMs: Int = 60) {
            var down: [GestureTouch] = []
            for f in 1...fingers {
                down.append(GestureTouch(id: f, x: 100 + Double(f - 1) * 40, y: 300, down: true))
                event(down, at: t + (f - 1) * 10)
            }
            let end = t + (fingers - 1) * 10 + holdMs
            for f in 1...fingers {
                let rest = down.map { GestureTouch(id: $0.id, x: $0.x, y: $0.y, down: $0.id > f) }
                event(rest.filter { $0.id >= f }, at: end + (f - 1) * 10)
            }
        }

        /// Every finger moves along [path] (offsets from its start, in points) at 1 point per ms,
        /// with a touch event every 8 points. [wobble]: sideways jitter of each event, in points.
        func swipe(_ path: [(Double, Double)], at t: Int, wobble: Double = 0) {
            swipe(1, path, at: t, wobble: wobble)
        }

        /// [other]: finger 2's path instead, its end reached in as many events as [path] takes.
        func swipe(_ fingers: Int, _ path: [(Double, Double)], at t: Int, wobble: Double = 0,
                   other: [(Double, Double)]? = nil) {
            var samples: [(Double, Double)] = [(0, 0)]
            var from = (0.0, 0.0)
            for to in path {
                let d = hypot(to.0 - from.0, to.1 - from.1)
                let n = max(1, Int((d / 8).rounded(.up)))
                for i in 1...n {
                    let k = Double(i) / Double(n)
                    samples.append((from.0 + (to.0 - from.0) * k, from.1 + (to.1 - from.1) * k))
                }
                from = to
            }
            var otherSamples: [(Double, Double)]?
            if let other, let end = other.last {
                otherSamples = (0..<samples.count).map { i in
                    let k = Double(i) / Double(samples.count - 1)
                    return (end.0 * k, end.1 * k)
                }
            }
            func touches(_ i: Int, down: Bool) -> [GestureTouch] {
                (1...fingers).map { f in
                    var s = samples[i]
                    if f == 2, let o = otherSamples { s = o[i] }
                    let jitter = wobble == 0 ? 0 : (i % 2 == 0 ? wobble : -wobble)
                    return GestureTouch(id: f, x: 100 + Double(f - 1) * 40 + s.0 + jitter,
                                        y: 300 + s.1 + jitter, down: down)
                }
            }
            for f in 1...fingers {
                event(Array(touches(0, down: true).prefix(f)), at: t + (f - 1) * 5)
            }
            var time = t + (fingers - 1) * 5
            for i in 1..<samples.count {
                time += 8
                event(touches(i, down: true), at: time)
            }
            time += 8
            event(touches(samples.count - 1, down: false), at: time)
        }
    }

    static func run() -> [String] {
        var failures: [String] = []
        func check(_ name: String, _ got: [String], _ want: [String]) {
            if got != want { failures.append("\(name): got \(got), want \(want)") }
        }
        let r = Rig()

        // Taps.
        r.tap(at: 0)
        check("tap", r.take(), ["tap"])
        r.tap(at: 10_000); r.tap(at: 10_200)
        check("double tap", r.take(), ["double-tap"])
        r.tap(at: 20_000); r.tap(at: 20_200); r.tap(at: 20_400)
        check("triple tap: reported at the third tap", r.take(), ["triple-tap"])
        r.tap(at: 30_000); r.tap(at: 30_500)
        check("taps further apart than the tap gap", r.take(), ["tap", "tap"])
        r.tap(2, at: 40_000)
        check("two-finger tap", r.take(), ["two-finger-tap"])
        r.tap(2, at: 50_000); r.tap(2, at: 50_200)
        check("two-finger double tap", r.take(), ["two-finger-double-tap"])
        r.tap(3, at: 60_000)
        check("three-finger tap", r.take(), ["three-finger-tap"])
        r.tap(4, at: 70_000); r.tap(4, at: 70_200); r.tap(4, at: 70_400)
        check("four-finger triple tap", r.take(), ["four-finger-triple-tap"])
        r.tap(at: 80_000); r.tap(2, at: 80_200)
        check("one-finger tap then two-finger tap", r.take(), ["tap", "two-finger-tap"])
        r.tap(5, at: 90_000)
        check("five fingers: nothing", r.take(), [])

        // Holds.
        r.tap(at: 100_000, holdMs: 700)
        check("hold", r.take(), ["hold"])
        r.tap(2, at: 110_000, holdMs: 700)
        check("two-finger hold", r.take(), ["two-finger-hold"])
        r.tap(at: 120_000); r.tap(at: 120_200, holdMs: 700)
        check("double tap and hold", r.take(), ["double-tap-hold"])
        r.tap(3, at: 130_000); r.tap(3, at: 130_200, holdMs: 700)
        check("three-finger double tap and hold", r.take(), ["three-finger-double-tap-hold"])
        r.tap(at: 140_000); r.tap(2, at: 140_200, holdMs: 700)
        check("tap then two-finger hold", r.take(), ["tap", "two-finger-hold"])

        // Straight swipes.
        r.swipe([(120, 0)], at: 200_000)
        check("swipe right", r.take(), ["swipe-right"])
        r.swipe([(-120, 0)], at: 201_000)
        check("swipe left", r.take(), ["swipe-left"])
        r.swipe([(0, -120)], at: 202_000)
        check("swipe up", r.take(), ["swipe-up"])
        r.swipe([(0, 120)], at: 203_000)
        check("swipe down", r.take(), ["swipe-down"])
        r.swipe([(120, 10)], at: 204_000, wobble: 4)
        check("swipe right with wobble", r.take(), ["swipe-right"])
        r.swipe(2, [(0, -120)], at: 205_000)
        check("two-finger swipe up", r.take(), ["two-finger-swipe-up"])
        r.swipe(3, [(0, 120)], at: 206_000)
        check("three-finger swipe down", r.take(), ["three-finger-swipe-down"])
        r.swipe(4, [(-120, 0)], at: 207_000)
        check("four-finger swipe left", r.take(), ["four-finger-swipe-left"])
        r.swipe(5, [(120, 0)], at: 208_000)
        check("five-finger swipe: nothing", r.take(), [])

        // Angle and back-and-forth swipes.
        r.swipe([(100, 0), (100, 100)], at: 300_000)
        check("swipe right then down", r.take(), ["swipe-right-down"])
        r.swipe([(0, -100), (-100, -100)], at: 301_000)
        check("swipe up then left", r.take(), ["swipe-up-left"])
        r.swipe([(0, -100), (0, 0)], at: 302_000)
        check("swipe up then down", r.take(), ["swipe-up-down"])
        r.swipe([(100, 0), (0, 0)], at: 303_000)
        check("swipe right then left", r.take(), ["swipe-right-left"])
        r.swipe(2, [(0, 100), (100, 100)], at: 304_000)
        check("two-finger swipe down then right", r.take(), ["two-finger-swipe-down-right"])
        r.swipe([(200, 0), (200, 40)], at: 305_000)
        check("long swipe ending in a short turn", r.take(), ["swipe-right-down"])
        r.swipe([(200, 0), (200, 20)], at: 306_000)
        check("turn shorter than a part: straight", r.take(), ["swipe-right"])
        r.swipe([(100, 0), (100, 100), (200, 100)], at: 307_000)
        check("three parts, mostly one way: straight", r.take(), ["swipe-right"])
        r.swipe([(100, 0), (100, 100), (0, 100), (0, 0)], at: 308_000)
        check("a square: nothing", r.take(), [])

        // Movement that is not a swipe.
        r.swipe([(28, 0)], at: 400_000)
        check("past the slop, shorter than a swipe: nothing", r.take(), [])
        r.swipe([(10, 0)], at: 401_000)
        check("within the slop: a tap", r.take(), ["tap"])
        r.swipe(2, [(0, -120)], at: 402_000, other: [(0, 120)])
        check("fingers in opposite directions: nothing", r.take(), [])
        r.tap(at: 403_000); r.swipe([(120, 0)], at: 403_150)
        check("tap then swipe", r.take(), ["tap", "swipe-right"])
        r.tap(at: 404_000, holdMs: 700); r.swipe([(120, 0)], at: 405_000)
        check("hold then swipe", r.take(), ["hold", "swipe-right"])

        // Tap depth: one tap reported at once.
        r.recognizer.setTapDepth([1, 3, 3, 3])
        r.tap(at: 500_000)
        check("tap depth 1: reported without waiting", r.taken(), ["tap"])
        r.recognizer.setTapDepth([3, 3, 3, 3])

        // A pointer ID put down again within the touch (Android reuses IDs).
        r.event([GestureTouch(id: 1, x: 100, y: 300, down: true)], at: 600_000)
        r.event([GestureTouch(id: 1, x: 100, y: 300, down: true), GestureTouch(id: 2, x: 140, y: 300, down: true)], at: 600_010)
        r.event([GestureTouch(id: 1, x: 100, y: 300, down: true), GestureTouch(id: 2, x: 140, y: 300, down: false)], at: 600_040)
        r.event([GestureTouch(id: 1, x: 100, y: 300, down: true), GestureTouch(id: 2, x: 140, y: 300, down: true)], at: 600_060)
        r.event([GestureTouch(id: 1, x: 100, y: 300, down: false), GestureTouch(id: 2, x: 140, y: 300, down: false)], at: 600_100)
        check("finger lifted and put down again: one two-finger tap", r.take(), ["two-finger-tap"])

        // Reset forgets taps waiting.
        r.tap(at: 700_000)
        r.recognizer.reset()
        check("reset", r.take(), [])

        // Names.
        check("labels", ["two-finger-swipe-up-left", "double-tap-hold", "swipe-right", "four-finger-hold",
                         "three-finger-triple-tap", "tap"].map(Gestures.label),
              ["Two-finger swipe up then left", "Double tap and hold", "Swipe right", "Four-finger touch and hold",
               "Three-finger triple tap", "Tap"])
        check("catalog size", ["\(Gestures.all.count)", "\(Gestures.catalog.count)"], ["84", "12"])
        let unknown = StockProfiles.all().flatMap(\.bindings).filter { $0.isGesture && !Gestures.all.contains($0.gesture) }
        check("stock gesture bindings are known gestures", unknown.map(\.gesture), [])
        check("straight swipe", [Gestures.straightSwipe("three-finger-swipe-left").map { "\($0.fingers) \($0.direction)" } ?? "nil",
                                 Gestures.straightSwipe("swipe-up-left").map { "\($0.fingers)" } ?? "nil"],
              ["3 left", "nil"])
        return failures
    }
}
#endif
