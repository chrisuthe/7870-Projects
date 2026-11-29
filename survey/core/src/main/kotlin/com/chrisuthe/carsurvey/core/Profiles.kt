package com.chrisuthe.carsurvey.core

/** One button press the survey may try. [direction] is +1, -1, or 0 for a toggle. */
data class TouchTest(val key: String, val label: String, val n: Int, val code: Int, val undoN: Int, val direction: Int)

/** What to do when a live signal leaves [allowed]. */
enum class Veto { AUTO, FAN, TEMP, POWER }

data class Limit(val code: Int, val allowed: IntRange, val veto: Veto)

enum class StopReason { POWER, DEFROST, AUTO, WRONG_WAY }

enum class Confirm { PARKED, ENGINE_RUNNING, CLIMATE_ON, AUTO_OFF, FAN_MIDDLE, TEMP_MIDDLE }

/**
 * A set of CAN settings the tester is asked to capture. A run expects an id if it is in [ids], or if
 * [base] is set and the id carries it in the low 16 bits (a FYT CAN id is the base in the low 16 bits
 * and the variant in the high 16, on every car). [hint] helps to find its entry on the head unit.
 */
data class SuggestedRun(val key: String, val title: String, val ids: Set<Int>, val base: Int?, val hint: String = "") {
    fun expects(id: Int): Boolean = id in ids || (base != null && (id and 0xFFFF) == base)
}

data class CarProfile(
    val key: String,
    val name: String,
    val ids: Set<Int>,
    val command: Int,
    val touches: List<TouchTest>,
    val limits: List<Limit>,
    val speedCode: Int,
    val speedLimit: Int,
    val stopCodes: Map<Int, StopReason>,
    val sentinels: Set<Int>,
    val confirms: Set<Confirm>,
    val runs: List<SuggestedRun>,
) {
    /** Every N this profile may send: each touch's n and undoN. */
    val ns: Set<Int> = touches.flatMap { listOf(it.n, it.undoN) }.toSet()

    init {
        require(command in 0..999 && command != 6) { "command $command is not allowed" }
        val touchNs = touches.map { it.n }.toSet()
        require(touches.all { it.undoN in touchNs }) { "every undoN must be some touch's n" }
    }
}

/** Compiled-in profiles. Nothing here is read from a file or the network. */
object Profiles {
    private val CTS = CarProfile(
        key = "cts-bnr",
        name = "Cadillac CTS (BNR)",
        ids = setOf(1507707, 1573243),
        command = 10,
        touches = listOf(
            TouchTest("temp_up", "Temperature up", 3, 27, 2, +1),
            TouchTest("temp_down", "Temperature down", 2, 27, 3, -1),
            TouchTest("fan_up", "Fan up", 10, 21, 9, +1),
            TouchTest("fan_down", "Fan down", 9, 21, 10, -1),
            TouchTest("ac", "A/C", 23, 11, 23, 0),
            TouchTest("recirc", "Recirculation", 25, 12, 25, 0),
        ),
        limits = listOf(
            Limit(49, 0..0, Veto.AUTO),
            Limit(21, 2..5, Veto.FAN),
            Limit(27, 180..280, Veto.TEMP),
            Limit(10, 1..1, Veto.POWER),
        ),
        speedCode = 1031,
        speedLimit = 5,
        stopCodes = mapOf(
            10 to StopReason.POWER,
            15 to StopReason.DEFROST,
            16 to StopReason.DEFROST,
            65 to StopReason.DEFROST,
            49 to StopReason.AUTO,
        ),
        sentinels = setOf(-1, -2, -3),
        confirms = Confirm.entries.toSet(),
        runs = listOf(
            SuggestedRun(
                "cts_l", "CTS_L (BNR)", setOf(1507707), null,
                "In the list, look for the maker BNR and a Cadillac CTS entry, the low version (L). Names differ between units.",
            ),
            SuggestedRun(
                "cts_h", "CTS_H (BNR)", setOf(1573243), null,
                "In the list, look for the maker BNR and a Cadillac CTS entry, the high version (H). Names differ between units.",
            ),
            SuggestedRun(
                "xp", "XP", emptySet(), 25,
                "In the list, look for the maker XP and the GM entry you used before.",
            ),
        ),
    )

    /** What is chosen for a car that has no profile. */
    const val OTHER = "other"

    val ALL: List<CarProfile> = listOf(CTS)

    /** The chosen car is half of what a press needs: its key must be of one profile, and of none that is not one. */
    internal fun check(all: List<CarProfile>) {
        val keys = all.map { it.key }
        require(keys.size == keys.toSet().size) { "profiles may not share a key" }
        require(keys.none { it.isBlank() || it == OTHER }) { "a profile's key may not be blank, nor $OTHER" }
        val ids = all.flatMap { it.ids }
        require(ids.size == ids.toSet().size) { "profiles may not share an id" }
    }

    fun forId(id: Int): CarProfile? = ALL.firstOrNull { id in it.ids }

    init {
        check(ALL)
    }
}
