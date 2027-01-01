/*
 * SPDX-License-Identifier: Apache-2.0
 */
package co.aospa.xiaomiparts.charging

import co.aospa.xiaomiparts.charging.ChargeSpeed.Mode
import co.aospa.xiaomiparts.charging.ChargeSpeed.Snapshot
import co.aospa.xiaomiparts.charging.SmartCharge.State

/** Serialized with SmartCharge. A speed preference lives only for this cable session. */
internal class BypassSession(
    private val charge: SmartCharge,
    private val speed: (Mode?, () -> Boolean) -> Snapshot,
) {
    private class Paused(val mode: Mode, val sameCable: () -> Boolean)
    private var paused: Paused? = null

    private fun Snapshot.boost() = mode?.takeIf { it != Mode.STANDARD && allows(it) }

    // A recognized boost is a mode we can pause. Other smart_chg masks stay unavailable.
    fun display(state: State, snapshot: Snapshot): State =
        if (state == State.UNAVAILABLE && snapshot.boost() != null) State.OFF else state

    fun update(
        supported: Boolean,
        owned: Boolean,
        enable: Boolean?,
        disconnected: Boolean,
        sameCable: () -> Boolean,
        saveOwned: (Boolean) -> Boolean,
    ): State {
        if (disconnected || !supported || !sameCable()) paused = null
        if (enable == true && supported && !owned && !disconnected && sameCable()) {
            val previous = speed(null, sameCable).boost()
            if (previous != null) {
                // Clear sport first, then boost. Wait for both firmware readbacks.
                val cleared = speed(Mode.STANDARD, sameCable)
                if (cleared.mode != Mode.STANDARD || !sameCable()) return charge.state()
                paused = Paused(previous, sameCable)
            }
        }
        val request = enable?.takeIf { !disconnected && sameCable() }
        var pending = owned
        val result = charge.update(supported, owned, request, disconnected, sameCable) { value ->
            saveOwned(value).also { saved -> if (saved) pending = value }
        }
        if (result == State.ON && sameCable()) return result

        val previous = paused?.takeIf { it.sameCable() }?.mode
        paused = null
        // A rejected enable can leave us on Standard. Never restore during a late reply.
        val restore = (owned && request == false) || (!owned && request == true)
        if (previous != null && restore && !pending && result == State.OFF && sameCable()) {
            val current = speed(null, sameCable)
            // Never replay a boost after unplug, restart, a changed profile or loss of capability.
            if (current.mode == Mode.STANDARD && current.allows(previous) && sameCable()) {
                speed(previous, sameCable)
            }
        }
        return result
    }
}
