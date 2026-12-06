// From VoxDeck (app/gamenative/accessibility/gestures/GestureRecognizer.kt), itself ported from
// Portputer (Apache-2.0). Package changed; otherwise unmodified.
package io.github.aaron_gh.lindeck

import kotlin.math.abs
import kotlin.math.hypot

/*
 * Gesture recognition ported from Portputer (crates/portputer-core/src/gestures.rs).
 *
 * Positions are in dp. Times are in milliseconds from any fixed starting point.
 */

const val MAX_FINGERS = 4

/** Movement past this makes a touch a swipe rather than a tap or a hold. */
internal const val MOVE_SLOP = 20f

/** The shortest path that counts as a swipe. */
internal const val SWIPE_MIN = 36f

/** Path is measured in pieces of about this length. */
private const val STEP = 12f

/** The shortest part of an angle or back-and-forth swipe. */
private const val PART_MIN = 32f

/** The longest time between the taps of a double or triple tap. */
internal const val TAP_GAP_MS = 300L

/** How long fingers stay still to make a hold. */
internal const val HOLD_MS = 600L

enum class Direction(val id: String) {
    UP("up"),
    DOWN("down"),
    LEFT("left"),
    RIGHT("right"),
    ;

    val vertical: Boolean get() = this == UP || this == DOWN
}

object Gestures {
    private fun fingerPrefix(fingers: Int) = when (fingers) {
        2 -> "two-finger-"
        3 -> "three-finger-"
        4 -> "four-finger-"
        else -> ""
    }

    fun swipeId(fingers: Int, path: List<Direction>) =
        "${fingerPrefix(fingers)}swipe-${path.joinToString("-") { it.id }}"

    fun tapId(fingers: Int, taps: Int): String {
        val kind = when (taps) {
            1 -> "tap"
            2 -> "double-tap"
            else -> "triple-tap"
        }
        return "${fingerPrefix(fingers)}$kind"
    }

    fun holdId(fingers: Int) = "${fingerPrefix(fingers)}hold"

    fun doubleTapHoldId(fingers: Int) = "${fingerPrefix(fingers)}double-tap-hold"

    /** A gesture's name, from its ID, such as "Two-finger swipe up then left". */
    fun label(id: String): String {
        val split = id.indexOf("-finger-")
        val (fingers, rest) = if (split > 0) {
            when (id.substring(0, split)) {
                "two" -> "Two-finger " to id.substring(split + 8)
                "three" -> "Three-finger " to id.substring(split + 8)
                "four" -> "Four-finger " to id.substring(split + 8)
                else -> "" to id
            }
        } else {
            "" to id
        }
        val what = when (rest) {
            "tap" -> "tap"
            "double-tap" -> "double tap"
            "triple-tap" -> "triple tap"
            "hold" -> "touch and hold"
            "double-tap-hold" -> "double tap and hold"
            else -> {
                val dirs = rest.removePrefix("swipe-")
                if (dirs == rest) {
                    rest
                } else {
                    val parts = dirs.split("-", limit = 2)
                    if (parts.size == 2) "swipe ${parts[0]} then ${parts[1]}" else "swipe ${parts[0]}"
                }
            }
        }
        return if (fingers.isEmpty()) what.replaceFirstChar { it.uppercase() } else "$fingers$what"
    }

    data class Group(val title: String, val gestures: List<String>)

    /**
     * Every gesture, for configuring them: for each number of fingers, the
     * basic gestures, then back-and-forth swipes, then angle swipes.
     */
    val catalog: List<Group> by lazy {
        val groups = mutableListOf<Group>()
        for (fingers in 1..MAX_FINGERS) {
            val title = when (fingers) {
                1 -> "One Finger"
                2 -> "Two Fingers"
                3 -> "Three Fingers"
                else -> "Four Fingers"
            }
            val basic = Direction.entries.map { swipeId(fingers, listOf(it)) }.toMutableList()
            (1..3).forEach { basic.add(tapId(fingers, it)) }
            basic.add(holdId(fingers))
            basic.add(doubleTapHoldId(fingers))
            val backAndForth = mutableListOf<String>()
            val angle = mutableListOf<String>()
            for (first in Direction.entries) {
                for (second in Direction.entries) {
                    if (first != second) {
                        val list = if (first.vertical == second.vertical) backAndForth else angle
                        list.add(swipeId(fingers, listOf(first, second)))
                    }
                }
            }
            groups.add(Group(title, basic))
            groups.add(Group("$title Back-and-Forth", backAndForth))
            groups.add(Group("$title Angle", angle))
        }
        groups
    }

    val all: Set<String> by lazy { catalog.flatMap { it.gestures }.toSet() }

    /** A straight swipe with one or more fingers, such as "two-finger-swipe-up". */
    fun straightSwipe(id: String): Pair<Int, Direction>? {
        for (fingers in 1..MAX_FINGERS) {
            for (direction in Direction.entries) {
                if (swipeId(fingers, listOf(direction)) == id) return fingers to direction
            }
        }
        return null
    }
}

/** A finger's position and whether it is on the screen. */
data class Touch(val id: Long, val x: Float, val y: Float, val down: Boolean)

private data class Point(val x: Float, val y: Float)

private fun distance(a: Point, b: Point): Float = hypot(b.x - a.x, b.y - a.y)

internal fun directionBetween(dx: Float, dy: Float): Direction =
    if (abs(dx) > abs(dy)) {
        if (dx > 0f) Direction.RIGHT else Direction.LEFT
    } else if (dy > 0f) {
        Direction.DOWN
    } else {
        Direction.UP
    }

private fun directionBetween(a: Point, b: Point) = directionBetween(b.x - a.x, b.y - a.y)

/**
 * The directions a finger's path went in: one for a straight swipe, two for
 * an angle or back-and-forth swipe, none when it isn't any of these.
 */
private fun directions(path: List<Point>): List<Direction> {
    val first = path.firstOrNull() ?: return emptyList()
    val last = path.last()
    val runs = mutableListOf<Pair<Direction, Float>>()
    fun add(direction: Direction, length: Float) {
        val tail = runs.lastOrNull()
        if (tail != null && tail.first == direction) {
            runs[runs.lastIndex] = direction to tail.second + length
        } else {
            runs.add(direction to length)
        }
    }
    var anchor = first
    for (point in path) {
        val length = distance(anchor, point)
        if (length >= STEP) {
            add(directionBetween(anchor, point), length)
            anchor = point
        }
    }
    val rest = distance(anchor, last)
    if (rest > 0f) add(directionBetween(anchor, last), rest)
    val total = runs.sumOf { it.second.toDouble() }.toFloat()
    if (total < SWIPE_MIN) return emptyList()
    // Short runs are wobble: removed, shortest first. The length is absolute
    // so that a long swipe can end in a short turn.
    while (true) {
        var i = 1
        while (i < runs.size) {
            if (runs[i - 1].first == runs[i].first) {
                runs[i - 1] = runs[i - 1].first to runs[i - 1].second + runs[i].second
                runs.removeAt(i)
            } else {
                i++
            }
        }
        val shortest = runs.withIndex().filter { it.value.second < PART_MIN }.minByOrNull { it.value.second }?.index
        if (shortest == null) break
        runs.removeAt(shortest)
    }
    if (runs.size == 1 || runs.size == 2) return runs.map { it.first }
    // Too many corners for an angle swipe: a straight swipe if it mostly
    // went one way.
    return if (distance(first, last) >= total * 0.5f) listOf(directionBetween(first, last)) else emptyList()
}

private class Finger(touch: Touch) {
    val id: Long = touch.id
    var down: Boolean = true
    val path: MutableList<Point> = mutableListOf(Point(touch.x, touch.y))

    fun travelled(): Float = if (path.isEmpty()) 0f else distance(path.first(), path.last())

    fun length(): Float = path.zipWithNext { a, b -> distance(a, b) }.sum()
}

/** Turns touches into gesture IDs. */
class GestureRecognizer {
    /** The fingers of the touch in progress: from the first finger down to the last finger up. */
    private val fingers = mutableListOf<Finger>()

    /** The most fingers down at once. */
    private var most = 0
    private var moved = false
    private var holdFired = false
    private var holdAt: Long? = null

    /** Taps made so far, waiting to see if another follows. */
    private var taps = 0
    private var tapFingers = 0
    private var tapWaitUntil: Long? = null

    /**
     * For each finger count, the taps after which no longer gesture is
     * possible, so the gesture is reported at once.
     */
    private var tapDepth = IntArray(MAX_FINGERS) { 3 }

    /** Every finger's state, as a touch changes. Returns gestures completed. */
    fun touch(touches: List<Touch>, now: Long): List<String> {
        val out = expire(now)
        var landed = false
        for (touch in touches) {
            val index = fingers.indexOfFirst { it.id == touch.id }
            val finger = fingers.getOrNull(index)
            when {
                // The same pointer ID, put down again within the touch.
                finger != null && touch.down && !finger.down -> {
                    fingers[index] = Finger(touch)
                    landed = true
                }
                finger != null && finger.down -> {
                    finger.path.add(Point(touch.x, touch.y))
                    finger.down = touch.down
                }
                finger != null -> Unit
                touch.down -> {
                    fingers.add(Finger(touch))
                    landed = true
                }
            }
        }
        if (landed) {
            tapWaitUntil = null
            if (!moved && !holdFired) holdAt = now + HOLD_MS
        }
        val down = fingers.count { it.down }
        most = maxOf(most, down)
        if (!moved && !holdFired && fingers.any { it.travelled() > MOVE_SLOP }) {
            moved = true
            holdAt = null
            flushTaps(out)
        }
        if (down == 0 && fingers.isNotEmpty()) finish(now, out)
        return out
    }

    /** When a deadline passes with no touch: the end of a tap series, or a hold reached. */
    fun tick(now: Long): List<String> {
        val out = expire(now)
        val at = holdAt
        if (at != null && at <= now) {
            holdAt = null
            holdFired = true
            val count = most
            if (count <= MAX_FINGERS) {
                if (taps == 1 && tapFingers == count) {
                    out.add(Gestures.doubleTapHoldId(count))
                    taps = 0
                } else {
                    flushTaps(out)
                    out.add(Gestures.holdId(count))
                }
            }
            taps = 0
        }
        return out
    }

    /** Milliseconds until [tick] has something to do. */
    fun wakeIn(now: Long): Long? =
        listOfNotNull(tapWaitUntil, holdAt).minOrNull()?.let { maxOf(0L, it - now) }

    /** Forgets the touch in progress and any taps waiting. */
    fun reset() {
        clearTouch()
        taps = 0
        tapWaitUntil = null
    }

    fun setTapDepth(depth: IntArray) {
        tapDepth = depth.copyOf()
    }

    private fun clearTouch() {
        fingers.clear()
        most = 0
        moved = false
        holdFired = false
        holdAt = null
    }

    private fun expire(now: Long): MutableList<String> {
        val out = mutableListOf<String>()
        val until = tapWaitUntil
        if (fingers.isEmpty() && until != null && until <= now) flushTaps(out)
        return out
    }

    private fun flushTaps(out: MutableList<String>) {
        if (taps > 0) out.add(Gestures.tapId(tapFingers, taps))
        taps = 0
        tapWaitUntil = null
    }

    private fun finish(now: Long, out: MutableList<String>) {
        val count = most
        val wasMoved = moved
        val wasHeld = holdFired
        val swipe = if (wasMoved && count <= MAX_FINGERS) swipe() else null
        clearTouch()
        if (wasHeld) return
        if (count > MAX_FINGERS) {
            taps = 0
            return
        }
        if (wasMoved) {
            swipe?.let { out.add(Gestures.swipeId(count, it)) }
            return
        }
        if (taps > 0 && tapFingers != count) flushTaps(out)
        taps++
        tapFingers = count
        val depth = tapDepth[maxOf(count, 1) - 1]
        if (taps >= depth) {
            flushTaps(out)
        } else {
            tapWaitUntil = now + TAP_GAP_MS
        }
    }

    /** The directions of the touch's longest path, if every finger that moved set off the same way. */
    private fun swipe(): List<Direction>? {
        val longest = fingers.maxByOrNull { it.length() } ?: return null
        val path = directions(longest.path)
        val first = path.firstOrNull() ?: return null
        val agree = fingers.all { f -> directions(f.path).firstOrNull().let { it == null || it == first } }
        return if (agree) path else null
    }
}
