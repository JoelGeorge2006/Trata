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

/** Wake / cancel phrase matching on a short recognised segment (every command starts with "Trata"). */
object Commands {
    private val trata = listOf("त्राता", "ट्राटा", "त्राटा", "ट्राता", "त्रता", "ट्रटा", "त्राथा", "trata", "traata", "tratta")
    private val bachao = listOf("बचाओ", "बचाव", "बचा", "बचाओं", "bachao", "bachaao", "bachaw")
    private val stop = listOf("रुको", "रूको", "रुक", "स्टॉप", "स्टोप", "ruko", "rukho", "stop")

    enum class Command { WAKE, CANCEL }

    /** Returns WAKE / CANCEL if the segment holds "Trata" followed (within 2 words) by the action word. */
    fun match(text: String): Command? {
        val t = app.trata.core.text.TextNormalizer.tokenize(text)
        for (i in t.indices) {
            if (trata.none { t[i].startsWith(it) || it.startsWith(t[i]) && t[i].length >= 4 }) continue
            for (j in i + 1..minOf(i + 2, t.lastIndex)) {
                if (stop.any { t[j].startsWith(it) }) return Command.CANCEL
                if (bachao.any { t[j].startsWith(it) }) return Command.WAKE
            }
        }
        return null
    }
}
