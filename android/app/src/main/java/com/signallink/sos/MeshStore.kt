package com.signallink.sos

import kotlin.random.Random

/** Everything this phone knows about one person's SOS. Times are elapsedRealtime milliseconds. */
data class Found(
    val beacon: Beacon,
    /** When a phone last heard the person's own phone: this phone, or one further along the chain. */
    val heardAt: Long,
    /** Phones between them and us in the freshest copy. 0 means this phone heard them itself. */
    val hops: Int = 0,
    /** Only ever measured on the person's own signal, never on a relay's. */
    val signal: Signal? = null,
    val directAt: Long? = null,
    val near: Place? = null,
    /** Signal strength when this phone last set [near] itself. */
    val nearRssi: Int? = null,
    /** This phone last heard them on the long-range signal only, so they may be further away. */
    val longRange: Boolean = false,
    /** The freshest copy came as a Wi-Fi shout, see [WifiShout]. */
    val wifi: Boolean = false,
) {
    fun secondsSince(now: Long) = (now - heardAt).coerceAtLeast(0) / 1000
    fun inRange(now: Long) = directAt != null && now - directAt <= DIRECT_MS

    companion object {
        const val DIRECT_MS = 15_000L
        const val NORMAL_FIRST_MS = 3_000L
    }
}

/**
 * The mesh itself, without any Bluetooth in it so that it can be tested.
 *
 * Every phone keeps the freshest copy of each SOS and repeats it in turn. There are no routes,
 * no leaders and no replies, so phones can come, go and move freely, and a phone that walks away
 * carries its copies with it. Loops are harmless: a copy only replaces an older one, and age only
 * ever grows, so an SOS that nobody hears any more fades out everywhere.
 */
class MeshStore(private val random: Random = Random) {
    private val people = LinkedHashMap<Int, Found>()
    private val carriers = HashMap<Int, LinkedHashMap<String, Long>>()
    private val myIds = HashSet<Int>()
    private val queue = ArrayDeque<Int>()
    /** People this phone has only just learnt about. They must not wait behind a long queue. */
    private val news = ArrayDeque<Int>()
    private var newsTurn = false
    private var shouted = random.nextInt(MAX_RELAYED)
    private var pass = random.nextInt(QUIET_PASSES)

    /** When another phone was last heard passing on this phone's own SOS. */
    var echoAt: Long? = null
        private set

    val all: Collection<Found> get() = people.values

    /** Our own SOS must not come back to us as if it were someone else's. */
    fun setMine(id: Int) {
        myIds += id
        people -= id
        echoAt = null
    }

    fun hearDirect(beacon: Beacon, rssi: Int, now: Long, here: Place? = null, longRange: Boolean = false) {
        if (beacon.id in myIds) return
        val before = people[beacon.id]
        // The normal signal guides the search. Mixing in the other one would upset the bar and the trend.
        if (longRange && before?.directAt != null && !before.longRange && now - before.directAt < Found.NORMAL_FIRST_MS) return
        if (before == null && people.size >= MAX_PEOPLE) return
        if (before == null) repeat(NEWS_TURNS) { news += beacon.id }
        // They sent no position: the best guess is where we were when their signal was strongest.
        val closer = !beacon.hasLocation && here != null && (before?.nearRssi == null || rssi >= before.nearRssi)
        people[beacon.id] = Found(
            beacon = beacon.copy(details = beacon.details ?: before?.beacon?.details),
            heardAt = now,
            hops = 0,
            signal = before?.signal?.plus(rssi) ?: Signal(rssi),
            directAt = now,
            near = if (closer) here else before?.near,
            nearRssi = if (closer) rssi else before?.nearRssi,
            longRange = longRange,
        )
    }

    /**
     * [from] tells relays apart; it is their random Bluetooth address and is never stored or sent.
     * It is null for a long-range or Wi-Fi copy, which must not count towards a crowd: most phones
     * cannot hear it, so somebody still has to repeat the SOS on the normal signal.
     */
    fun hearRelay(relay: Relay, from: String?, now: Long, wifi: Boolean = false) {
        val id = relay.beacon.id
        if (id in myIds) {
            echoAt = now
            return
        }
        val heardAt = now - relay.ageSeconds * 1000L
        val before = people[id]
        if (before == null && people.size >= MAX_PEOPLE) return
        if (from != null && (before == null || heardAt >= before.heardAt - SAME_NEWS_MS)) {
            val recent = carriers.getOrPut(id) { LinkedHashMap() }
            recent -= from
            recent[from] = now
            if (recent.size > CROWD) recent.remove(recent.keys.first())
        }
        if (before != null && heardAt <= before.heardAt) return
        if (before == null) repeat(NEWS_TURNS) { news += id }
        people[id] = Found(
            beacon = relay.beacon.copy(details = merge(relay.beacon.details, before?.beacon?.details)),
            heardAt = heardAt,
            hops = relay.hops,
            signal = before?.signal,
            directAt = before?.directAt,
            near = relay.near ?: before?.near,
            nearRssi = if (relay.near == null) before?.nearRssi else null,
            longRange = before?.longRange ?: false,
            wifi = wifi,
        )
    }

    /** Relays have room for less of the name, so a longer one we already know is kept. */
    private fun merge(new: Beacon.Details?, old: Beacon.Details?) = when {
        new == null -> old
        old != null && old.name.startsWith(new.name) -> new.copy(name = old.name)
        else -> new
    }

    fun carrying(now: Long): Int = people.values.count { fresh(it, now) }.coerceAtMost(MAX_RELAYED)

    /**
     * The next SOS to repeat, or null to stay quiet for one turn. Each call is one turn of
     * [TURN_MS]. In a crowd, where others are already repeating an SOS, this phone repeats it less
     * often. It never stops completely, because it may be the only link to someone further away.
     * Someone new gets every second turn until they have been sent a few times.
     */
    fun next(now: Long): Relay? {
        newsTurn = !newsTurn
        if (newsTurn) news.removeFirstOrNull()?.let(people::get)?.takeIf { fresh(it, now) }?.let { return relay(it, now) }
        if (queue.isEmpty()) {
            pass = (pass + 1) % QUIET_PASSES
            people.values.filter { fresh(it, now) }
                .sortedByDescending { it.heardAt }
                .take(MAX_RELAYED)
                .filter { pass == 0 || !crowded(it.beacon.id, now) }
                .mapTo(queue) { it.beacon.id }
        }
        return queue.removeFirstOrNull()?.let(people::get)?.let { relay(it, now) }
    }

    /**
     * The SOS this phone should shout over Wi-Fi in this slot, if any. Half the slots are for
     * listening only, because a phone may not hear others while it shouts.
     */
    fun shout(now: Long, onAirMs: Long): Relay? {
        val carried = people.values.filter { fresh(it, now) && !crowded(it.beacon.id, now) }
            .sortedByDescending { it.heardAt }.take(MAX_RELAYED)
        if (carried.isEmpty() || random.nextBoolean()) return null
        return relay(carried[shouted++ % carried.size], now, onAirMs)
    }

    private fun relay(found: Found, now: Long, onAirMs: Long = 2 * TURN_MS) = Relay(
        beacon = found.beacon,
        hops = (found.hops + 1).coerceAtMost(Relay.MAX_HOPS),
        // The same packet stays on the air for a while, so it is dated past the end of that.
        ageSeconds = ((now - found.heardAt + onAirMs + 999) / 1000).toInt(),
        near = found.near.takeIf { !found.beacon.hasLocation },
    )

    private fun fresh(found: Found, now: Long) = found.secondsSince(now) < Relay.MAX_AGE_SECONDS

    private fun crowded(id: Int, now: Long): Boolean {
        val recent = carriers[id] ?: return false
        return recent.size >= CROWD && recent.values.all { now - it < CROWD_MS }
    }

    companion object {
        const val TURN_MS = 1500L
        const val MAX_RELAYED = 60
        private const val MAX_PEOPLE = 2000 // so a prankster inventing ids cannot exhaust the memory
        private const val CROWD = 4
        private const val CROWD_MS = 30_000L
        private const val SAME_NEWS_MS = 60_000L
        private const val QUIET_PASSES = 4
        private const val NEWS_TURNS = 3
    }
}
