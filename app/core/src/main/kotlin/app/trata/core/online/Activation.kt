package app.trata.core.online

/**
 * Activation rules (online spec §2), as a pure state machine with explicit times (ms):
 *
 * | Event | Result |
 * |---|---|
 * | "Trata bachao" heard / on-screen SOS | 10 s countdown with sound and a large Cancel |
 * | "Trata ruko" / "Trata stop" / Cancel button during countdown | Cancel, nothing is sent |
 * | Power press during countdown, or together with the wake phrase | Start now |
 * | Countdown ends | Start now |
 * | Power press alone | Nothing |
 */
class Activation(private val countdownMs: Long = COUNTDOWN_MS, private val togetherMs: Long = TOGETHER_MS) {
    sealed interface State {
        data object Idle : State
        data class Countdown(val endsAt: Long, val trigger: String) : State
        data object Running : State
    }

    sealed interface Action {
        data class StartCountdown(val endsAt: Long, val trigger: String) : Action
        data object Cancelled : Action
        data class StartSos(val trigger: String) : Action
    }

    var state: State = State.Idle
        private set
    private var lastPowerAt: Long? = null
    private var lastWakeAt: Long? = null

    fun wakePhrase(now: Long): Action? {
        lastWakeAt = now
        return when (state) {
            State.Idle -> if (recent(lastPowerAt, now)) start("wake_phrase") else countdown(now, "wake_phrase")
            else -> null
        }
    }

    fun screenButton(now: Long): Action? = if (state == State.Idle) countdown(now, "screen_button") else null

    fun powerPress(now: Long): Action? {
        lastPowerAt = now
        return when (val s = state) {
            is State.Countdown -> start("power_button")
            State.Idle -> if (recent(lastWakeAt, now)) start("wake_phrase") else null // a power press alone does nothing
            State.Running -> null
        }
    }

    fun cancel(): Action? {
        if (state !is State.Countdown) return null
        state = State.Idle
        lastWakeAt = null // a power press right after a cancel must not restart it
        lastPowerAt = null
        return Action.Cancelled
    }

    fun tick(now: Long): Action? {
        val s = state
        return if (s is State.Countdown && now >= s.endsAt) start(s.trigger) else null
    }

    /** Call when the SOS conversation has finished, so a new activation is possible. */
    fun finished() {
        state = State.Idle
        lastPowerAt = null
        lastWakeAt = null
    }

    private fun recent(t: Long?, now: Long) = t != null && now - t in 0..togetherMs

    private fun countdown(now: Long, trigger: String): Action {
        val endsAt = now + countdownMs
        state = State.Countdown(endsAt, trigger)
        return Action.StartCountdown(endsAt, trigger)
    }

    private fun start(trigger: String): Action {
        state = State.Running
        return Action.StartSos(trigger)
    }

    companion object {
        const val COUNTDOWN_MS = 10_000L
        /** "Together": power press and wake phrase within 3 s of each other. */
        const val TOGETHER_MS = 3_000L
    }
}

/**
 * Wake / cancel phrase matching on a short recognised segment (≤ 3 s).
 *
 * IndicConformer writes "Trata" inconsistently ("्राता बचाओ", "त्राता", "ट्राटा", "जाता रुको"), so:
 * - WAKE: a Trata-like word followed (within 2 words) by "bachao", or "bachao" said twice ("बचाओ बचाओ").
 * - CANCEL: "ruko" / "roko" / "stop" anywhere in the segment. Cancel only acts during the countdown, so it doesn't
 *   need "Trata" (a missed cancel would send an SOS the user didn't want).
 */
object Commands {
    // NOT "बचाव" (rescue): the phone's own status speech says "बचाव दल" and must never wake it.
    private val bachao = listOf("बचाओ", "बचओ", "बचाओं", "बचाउ", "बच्चाओ", "पचाओ", "बजाओ", "bachao", "bachaao", "bachau", "bachaw")
    private val bachaoExact = setOf("बचा", "bacha")
    private val stop = listOf(
        "कैंसल", "कैंसिल", "केंसल", "कैन्सल", "कैंसेल", "कैन्सिल", "केन्सल", "कैंस", "cancel", "cancal", "kansal",
        "रुको", "रूको", "रुकिए", "रोको", "स्टॉप", "स्टोप", "ruko", "rukho", "roko", "stop",
    )
    private val trataParts = listOf("त्रात", "त्राट", "ट्राट", "ट्रात", "राता", "राटा", "्राता", "्राटा", "trat", "traat", "tratt")
    private const val TRATA = "त्राता"

    enum class Command { WAKE, WAKE_NOW, CANCEL }

    private val now = listOf(
        "तुरंत", "तुरन्त", "फौरन", "फ़ौरन", "इमीडि", "इमिडि", "इम्मीडि", "इम्मिडि", "इमेडि", "इमीजि",
        "immedi", "imedi", "immidi", "turant", "turnt", "foran", "fauran",
    )

    /** "immediately" / "turant" anywhere in the text. Heard during the 10 s recording, it ends the recording early. */
    fun isUrgent(text: String): Boolean =
        app.trata.core.text.TextNormalizer.tokenize(text).any { w -> now.any { w.startsWith(it) } }

    private fun isBachao(t: String) = t in bachaoExact || bachao.any { t.startsWith(it) }

    fun isTrataLike(t: String): Boolean {
        if (isBachao(t)) return false
        if (trataParts.any { t.contains(it) }) return true
        return t.codePointCount(0, t.length) >= 4 && levenshtein(t.trimStart('\u094D'), TRATA) <= 2
    }

    fun match(text: String): Command? {
        val t = app.trata.core.text.TextNormalizer.tokenize(text)
        if (t.isEmpty()) return null
        if (t.any { w -> stop.any { w.startsWith(it) } }) return Command.CANCEL
        // Reliability first (the user's priority): any "bachao" in a short segment wakes Trata. A false wake is
        // harmless: the bubble shows Cancel and nothing is sent for 10 s. "Trata" alone (well recognised) also wakes.
        val urgent = t.any { w -> now.any { w.startsWith(it) } }
        if (t.any(::isBachao)) return if (urgent) Command.WAKE_NOW else Command.WAKE
        if (urgent && t.any(::isTrataLike)) return Command.WAKE_NOW
        if (t.count(::isTrataLike) >= 1 && t.size <= 3) return Command.WAKE
        return null
    }

    private fun levenshtein(a: String, b: String): Int {
        val d = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = d[0]; d[0] = i
            for (j in 1..b.length) { val tmp = d[j]; d[j] = minOf(d[j] + 1, d[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1); prev = tmp }
        }
        return d[b.length]
    }
}
