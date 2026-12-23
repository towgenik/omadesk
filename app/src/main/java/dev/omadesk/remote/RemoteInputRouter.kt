package dev.omadesk.remote

import dev.omadesk.shell.GamepadHub
import dev.omadesk.shell.ShellClient
import dev.omadesk.shell.ShellServer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * Host-side bridge between the remote protocol and [ShellClient]'s helper commands.
 *
 * All methods are safe to call from any thread and never throw for a missing or dead helper:
 * input is simply dropped and [onLinkLost]/[restartSlot] let the host recover every joined
 * player after a helper restart. Remote gamepad slots are 1..7 and never touch local slot 0.
 *
 * Every remote pad slot is owned through a [SlotLease]: a teardown from an old client can
 * only stop the slot while its lease is still the current owner, so a stale stop can never
 * cancel a pad that a newer client has since been given.
 */
object RemoteInputRouter {
    const val MIN_SLOT = GamepadHub.FIRST_REMOTE_SLOT
    const val MAX_SLOT = GamepadHub.MAX_SLOT

    /** Minimum gap between retries of a failed virtual-mouse start. */
    private const val POINTER_START_RETRY_MS = 2_000L

    /** One client's reservation of a remote pad slot; [epoch] identifies this owner. */
    data class SlotLease(val slot: Int, val epoch: Long)

    /** Result of starting (or restarting) a leased remote pad. */
    sealed interface StartOutcome {
        /** The helper pad is running and the local sender is ready for this lease. */
        data object Started : StartOutcome

        /** The helper link changed or another start is in flight; retry after the next reconnect. */
        data object Deferred : StartOutcome

        /** The slot is no longer owned by this lease. */
        data object Reassigned : StartOutcome

        /** A real failure while the helper was reachable; the lease is unchanged. */
        data class Failed(val message: String) : StartOutcome
    }

    private val lock = Any()

    // Slot ownership / start bookkeeping (all guarded by [lock]).
    private val owners = LongArray(GamepadHub.SLOT_COUNT) // 0 = unowned, else lease epoch
    private val activeSlots = BooleanArray(GamepadHub.SLOT_COUNT)
    private val startingToken = LongArray(GamepadHub.SLOT_COUNT) // 0 = no start in flight
    private var nextLease = 0L
    private var nextStartToken = 0L
    private var linkEpoch = 0L

    // Virtual mouse: one helper device shared by every pointer client, so button state is
    // tracked per client and the helper only sees the union (a release is sent only when no
    // client still holds that button).
    private val pressedPointerButtons = HashMap<Long, Int>()
    private var pointerStarted = false
    private var lastPointerAttemptMs = 0L

    /** Display the desktop lives on, mirroring the local gamepad association (`Desk.id`). */
    private fun targetDisplayId(): Int = try {
        dev.omadesk.DeskService.instance?.desk?.id ?: -1
    } catch (_: Throwable) {
        -1
    }

    // ---- slot ownership ----

    /**
     * Reserve [slot] for one client. Replaces any previous owner: the old lease immediately
     * stops matching, so its later stop/reset calls become no-ops.
     */
    fun newLease(slot: Int): SlotLease? {
        if (slot !in MIN_SLOT..MAX_SLOT) return null
        synchronized(lock) {
            nextLease++
            if (nextLease <= 0L) nextLease = 1L
            owners[slot] = nextLease
            activeSlots[slot] = false
            startingToken[slot] = 0L
            return SlotLease(slot, nextLease)
        }
    }

    /** True while [lease] is still the current owner of its slot. */
    fun isLeaseCurrent(lease: SlotLease): Boolean = synchronized(lock) {
        lease.slot in MIN_SLOT..MAX_SLOT && owners[lease.slot] == lease.epoch
    }

    fun isSlotActive(slot: Int): Boolean {
        if (slot !in MIN_SLOT..MAX_SLOT) return false
        synchronized(lock) { return activeSlots[slot] }
    }

    /**
     * Start remote pad [lease] through the helper and wait up to [timeoutMs] for its reply.
     * Repeated calls for the same lease are safe: an in-flight start is reported as
     * [StartOutcome.Deferred] and an already active pad as [StartOutcome.Started].
     */
    fun startSlot(lease: SlotLease, timeoutMs: Long = 4_000L): StartOutcome {
        val slot = lease.slot
        if (slot !in MIN_SLOT..MAX_SLOT) return StartOutcome.Reassigned
        val token: Long
        val startLinkEpoch: Long
        synchronized(lock) {
            if (owners[slot] != lease.epoch) return StartOutcome.Reassigned
            if (activeSlots[slot]) return StartOutcome.Started
            if (startingToken[slot] != 0L) return StartOutcome.Deferred
            nextStartToken++
            if (nextStartToken <= 0L) nextStartToken = 1L
            token = nextStartToken
            startingToken[slot] = token
            startLinkEpoch = linkEpoch
        }
        try {
            if (!ShellClient.connected) return StartOutcome.Deferred
            val reply = CompletableFuture<String?>()
            try {
                ShellClient.startRemoteSlot(slot, targetDisplayId(), cb = { r ->
                    reply.complete(r ?: "")
                })
            } catch (_: Throwable) {
                return StartOutcome.Deferred
            }
            val raw = try {
                reply.get(timeoutMs.coerceIn(250L, 10_000L), TimeUnit.MILLISECONDS)
            } catch (_: java.util.concurrent.TimeoutException) {
                return StartOutcome.Failed("Timed out starting the remote gamepad.")
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return StartOutcome.Failed("Could not start the remote gamepad.")
            } catch (_: Throwable) {
                return StartOutcome.Failed("Could not start the remote gamepad.")
            }
            val ok = raw != null && raw.startsWith("ok")
            synchronized(lock) {
                if (startingToken[slot] != token) return StartOutcome.Reassigned
                if (owners[slot] != lease.epoch) return StartOutcome.Reassigned
                if (linkEpoch != startLinkEpoch) return StartOutcome.Deferred
                if (ok) {
                    // A slot may still be running from its previous owner (its stale stop was
                    // correctly skipped); start with a neutral pad before this client's frames.
                    try {
                        ShellClient.remoteSlotReset(slot)
                    } catch (_: Throwable) {
                    }
                    activeSlots[slot] = true
                    return StartOutcome.Started
                }
            }
            val msg = raw?.trim().orEmpty()
            return when {
                msg.isEmpty() && !ShellClient.connected -> StartOutcome.Deferred
                msg.isEmpty() -> StartOutcome.Failed("Could not start the remote gamepad.")
                else -> StartOutcome.Failed("Could not start the remote gamepad: " + msg.take(120))
            }
        } finally {
            synchronized(lock) {
                if (startingToken[slot] == token) startingToken[slot] = 0L
            }
        }
    }

    /**
     * Re-associate a joined client's pad after the helper reattaches: forget the cached
     * "active" bit and start again (the helper's start is idempotent). Returns
     * [StartOutcome.Deferred] when another start for the same slot is still in flight.
     */
    fun restartSlot(lease: SlotLease): StartOutcome {
        if (lease.slot !in MIN_SLOT..MAX_SLOT) return StartOutcome.Reassigned
        synchronized(lock) {
            if (owners[lease.slot] != lease.epoch) return StartOutcome.Reassigned
            if (startingToken[lease.slot] != 0L) return StartOutcome.Deferred
            activeSlots[lease.slot] = false
        }
        return startSlot(lease)
    }

    /** Stop remote pad [lease] and its uinput process; ignored when the lease is stale. */
    fun stopSlot(lease: SlotLease) {
        val slot = lease.slot
        if (slot !in MIN_SLOT..MAX_SLOT) return
        // Hold the ownership lock across the helper call: clearing ownership first and queueing
        // the stop afterwards would let a new owner reserve the slot, queue its start, and then
        // receive this stale stop after it (helper commands run in FIFO order on ShellClient's
        // single io thread), killing the new pad.
        synchronized(lock) {
            if (owners[slot] != lease.epoch) return
            owners[slot] = 0L
            activeSlots[slot] = false
            startingToken[slot] = 0L
            try {
                ShellClient.stopRemoteSlot(slot)
            } catch (_: Throwable) {
            }
        }
    }

    /** Stop every remote pad slot; best effort. Local slot 0 is untouched. */
    fun stopAllSlots() {
        // Same lock-over-queue ordering as [stopSlot]: no start may slip between the ownership
        // reset and the queued stop-all.
        synchronized(lock) {
            owners.fill(0L)
            activeSlots.fill(false)
            startingToken.fill(0L)
            try {
                ShellClient.stopAllRemoteSlots()
            } catch (_: Throwable) {
            }
        }
    }

    /** Center sticks/triggers/buttons on [lease] without tearing down the uinput device. */
    fun resetSlot(lease: SlotLease) {
        val slot = lease.slot
        if (slot !in MIN_SLOT..MAX_SLOT) return
        synchronized(lock) {
            if (owners[slot] != lease.epoch) return
            try {
                ShellClient.remoteSlotReset(slot)
            } catch (_: Throwable) {
            }
        }
    }

    /** Feed one already-validated HID frame to remote pad [lease]; dropped when stale. */
    fun gamepad(
        lease: SlotLease,
        buttons: Int, hat: Int,
        lx: Int, ly: Int, rx: Int, ry: Int, lt: Int, rt: Int,
    ): Boolean {
        val slot = lease.slot
        if (slot !in MIN_SLOT..MAX_SLOT) return false
        // Hold the ownership lock across the (non-blocking) sender call so a stop for a new
        // owner cannot interleave between the check and the frame.
        synchronized(lock) {
            if (owners[slot] != lease.epoch) return false
            return try {
                ShellClient.remoteSlotGamepad(slot, buttons, hat, lx, ly, rx, ry, lt, rt)
                true
            } catch (_: Throwable) {
                false
            }
        }
    }

    // ---- helper link state ----

    /**
     * The helper binder went away. Per-link caches (active pads, in-flight starts, the virtual
     * mouse) are forgotten while slot ownership is kept so joined clients can be restarted
     * after the helper reattaches. The helper process died with its uinput devices, so there
     * is nothing left to neutralize on the other side.
     */
    fun onLinkLost() {
        synchronized(lock) {
            linkEpoch++
            activeSlots.fill(false)
            startingToken.fill(0L)
            pointerStarted = false
            lastPointerAttemptMs = 0L
            pressedPointerButtons.clear()
        }
    }

    /**
     * The helper (re)attached. Its uinput devices are new, so the cached mouse handle and any
     * previously held buttons are forgotten; clients re-press on their next frame.
     */
    fun onLinkUp() {
        synchronized(lock) {
            pointerStarted = false
            lastPointerAttemptMs = 0L
            pressedPointerButtons.clear()
        }
    }

    // ---- pointer role (existing "Omadesk Touchpad" virtual mouse) ----

    /**
     * Make sure the helper's virtual mouse exists; best effort and asynchronous. Failed starts are
     * retried (rate-limited) from the next pointer frame instead of staying dead until reconnect.
     */
    fun ensurePointer() {
        if (!ShellClient.connected) return
        synchronized(lock) {
            if (pointerStarted) return
            val now = System.currentTimeMillis()
            if (now - lastPointerAttemptMs < POINTER_START_RETRY_MS) return
            lastPointerAttemptMs = now
            pointerStarted = true
        }
        try {
            ShellClient.request("pointer_start", targetDisplayId()) { r ->
                if (r == null) {
                    synchronized(lock) { pointerStarted = false }
                }
            }
        } catch (_: Throwable) {
            synchronized(lock) { pointerStarted = false }
        }
    }

    private fun pointerUnionLocked(): Int {
        var union = 0
        for (mask in pressedPointerButtons.values) union = union or mask
        return union
    }

    /** Must be called while holding [lock]; sends the transitions in a stable order. */
    private fun sendPointerButtonChangesLocked(changed: Int, nowDown: Int) {
        if (changed == 0) return
        for (bit in 0..2) {
            if ((changed and (1 shl bit)) == 0) continue
            val code = when (bit) {
                0 -> 272 // BTN_LEFT
                1 -> 273 // BTN_RIGHT
                else -> 274 // BTN_MIDDLE
            }
            try {
                ShellClient.pointer(
                    ShellServer.Pointer.BUTTON, code,
                    if ((nowDown and (1 shl bit)) != 0) 1 else 0,
                )
            } catch (_: Throwable) {
            }
        }
    }

    /**
     * Apply one pointer snapshot from [clientKey]: relative motion, optional wheel steps and
     * that client's current button bitmask (bit0 left, bit1 right, bit2 middle).
     *
     * Each client diffs its own buttons; the helper sees the union, so B releasing a button
     * never releases A's still-held click. Deltas are clamped again here.
     */
    fun pointer(clientKey: Long, dx: Int, dy: Int, wheel: Int, buttons: Int) {
        val mx = dx.coerceIn(-512, 512)
        val my = dy.coerceIn(-512, 512)
        val wh = wheel.coerceIn(-10, 10)
        val mask = buttons and 0x7
        var needPointer = false
        synchronized(lock) {
            if (!pointerStarted) needPointer = true
            val before = pointerUnionLocked()
            if (mask == 0) pressedPointerButtons.remove(clientKey)
            else pressedPointerButtons[clientKey] = mask
            val after = pointerUnionLocked()
            try {
                if (mx != 0 || my != 0) ShellClient.pointer(ShellServer.Pointer.MOVE, mx, my)
                if (wh != 0) ShellClient.pointer(ShellServer.Pointer.SCROLL, 0, wh)
            } catch (_: Throwable) {
                return
            }
            // Send while holding the lock so concurrent clients' press/release
            // transitions reach the helper in the same order they were computed.
            sendPointerButtonChangesLocked(before xor after, after)
        }
        if (needPointer) ensurePointer()
    }

    /** Release only [clientKey]'s held buttons (disconnect/lock/neutralize for that client). */
    fun releasePointer(clientKey: Long) {
        synchronized(lock) {
            if (!pressedPointerButtons.containsKey(clientKey)) return
            val before = pointerUnionLocked()
            pressedPointerButtons.remove(clientKey)
            val after = pointerUnionLocked()
            sendPointerButtonChangesLocked(before xor after, after)
        }
    }

    /** Release every held virtual mouse button (called on panic/stop). */
    fun resetPointer() {
        synchronized(lock) {
            val held = pointerUnionLocked()
            pressedPointerButtons.clear()
            sendPointerButtonChangesLocked(held, 0)
        }
    }

    /** Full host shutdown / panic cleanup: neutralize pads and pointer, stop remote pads. */
    fun stopAll() {
        stopAllSlots()
        resetPointer()
        synchronized(lock) { pointerStarted = false }
    }
}
