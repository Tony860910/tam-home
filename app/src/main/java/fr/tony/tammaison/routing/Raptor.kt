package fr.tony.tammaison.routing

/**
 * RAPTOR (Round-bAsed Public Transit Optimized Router, Delling et al.).
 * Chaque tour k ajoute une course : on obtient l'arrivée au plus tôt avec 0, 1, 2… correspondances.
 */
class Raptor(private val tt: Timetable, private val maxRounds: Int = 5) {

    class StopAccess(val stop: Int, val walkSec: Int)

    private companion object {
        const val INF = Int.MAX_VALUE / 2
        const val NONE: Byte = 0
        const val ACCESS: Byte = 1
        const val RIDE: Byte = 2
        const val WALK: Byte = 3
        const val CHANGE_SAME_STOP = 60
        const val CHANGE_AFTER_WALK = 30
    }

    /**
     * @param departSec heure à partir de laquelle on peut partir de l'origine
     * @param marginSec avance voulue à l'arrêt avant le premier véhicule
     * @return trajets Pareto-optimaux (arrivée, nb de correspondances), triés par nb de courses
     */
    fun search(access: List<StopAccess>, egress: List<StopAccess>, departSec: Int, marginSec: Int): List<Journey> {
        val n = tt.stopCount
        val k = maxRounds
        val arr = Array(k + 1) { IntArray(n) { INF } }
        val pType = Array(k + 1) { ByteArray(n) }
        val pA = Array(k + 1) { IntArray(n) } // pattern | arrêt d'origine de la marche | durée d'accès
        val pB = Array(k + 1) { IntArray(n) } // slot de la course
        val pC = Array(k + 1) { IntArray(n) } // position de montée
        val pD = Array(k + 1) { IntArray(n) } // position de descente
        val best = IntArray(n) { INF }

        var marked = BooleanArray(n)
        var anyMarked = false
        for (a in access) {
            val t = departSec + a.walkSec
            if (t < arr[0][a.stop]) {
                arr[0][a.stop] = t; pType[0][a.stop] = ACCESS; pA[0][a.stop] = a.walkSec
                if (t < best[a.stop]) best[a.stop] = t
                marked[a.stop] = true; anyMarked = true
            }
        }
        if (!anyMarked) return emptyList()

        var bestTarget = INF
        val roundBest = IntArray(k + 1) { INF }
        val roundStop = IntArray(k + 1) { -1 }
        val roundEgress = IntArray(k + 1)
        val patStart = IntArray(tt.patternCount) { -1 }
        val queue = ArrayList<Int>()

        for (round in 1..k) {
            queue.clear()
            for (s in 0 until n) {
                if (!marked[s]) continue
                for (p in tt.stopPatterns[s]) {
                    val pos = tt.positionOf(p, s)
                    if (patStart[p] < 0) { patStart[p] = pos; queue += p } else if (pos < patStart[p]) patStart[p] = pos
                }
            }
            val prev = arr[round - 1]
            val cur = arr[round]
            val newMarked = BooleanArray(n)
            anyMarked = false

            for (p in queue) {
                val start = patStart[p]; patStart[p] = -1
                val stops = tt.patternStops(p)
                val len = stops.size
                val times = tt.patTimes[p]
                val nTrips = tt.patTrips[p].size
                var trip = -1
                var boardPos = -1
                for (pos in start until len) {
                    val s = stops[pos]
                    if (trip >= 0) {
                        val t = times[trip * len + pos]
                        if (t < best[s] && t < bestTarget) {
                            cur[s] = t; best[s] = t
                            pType[round][s] = RIDE; pA[round][s] = p; pB[round][s] = trip
                            pC[round][s] = boardPos; pD[round][s] = pos
                            newMarked[s] = true; anyMarked = true
                        }
                    }
                    if (prev[s] < INF) {
                        val ready = prev[s] + changeDelay(pType[round - 1][s], marginSec)
                        if (trip < 0 || ready <= times[trip * len + pos]) {
                            var bestSlot = -1
                            var bestT = INF
                            for (slot in 0 until nTrips) {
                                val t = times[slot * len + pos]
                                if (t in ready until bestT) { bestT = t; bestSlot = slot }
                            }
                            if (bestSlot >= 0 && (trip < 0 || bestT < times[trip * len + pos])) {
                                trip = bestSlot; boardPos = pos
                            } else if (trip >= 0 && pType[round - 1][s] == ACCESS &&
                                pType[round - 1][stops[boardPos]] == ACCESS &&
                                times[trip * len + pos] - prev[s] > times[trip * len + boardPos] - prev[stops[boardPos]]
                            ) {
                                // Même course attrapable plus loin depuis le départ : on y monte si cela permet
                                // de partir plus tard (moins de marche ou moins d'attente sur le quai).
                                boardPos = pos
                            }
                        }
                    }
                }
            }

            // Correspondances à pied depuis les arrêts atteints en véhicule.
            val rideStops = ArrayList<Int>()
            val rideTimes = ArrayList<Int>()
            for (s in 0 until n) if (newMarked[s] && pType[round][s] == RIDE) { rideStops += s; rideTimes += cur[s] }
            for (i in rideStops.indices) {
                val s = rideStops[i]
                val to = tt.footTo[s]; val sec = tt.footSec[s]
                for (j in to.indices) {
                    val nb = to[j]
                    val t = rideTimes[i] + sec[j]
                    if (t < best[nb] && t < bestTarget) {
                        cur[nb] = t; best[nb] = t
                        pType[round][nb] = WALK; pA[round][nb] = s
                        newMarked[nb] = true; anyMarked = true
                    }
                }
            }

            for (e in egress) {
                val t = cur[e.stop]
                // On ne termine à pied que depuis un arrêt où l'on descend du véhicule (pas après une correspondance à pied).
                if (t >= INF || pType[round][e.stop] != RIDE) continue
                val a = t + e.walkSec
                if (a < bestTarget) {
                    bestTarget = a
                    roundBest[round] = a; roundStop[round] = e.stop; roundEgress[round] = e.walkSec
                }
            }

            marked = newMarked
            if (!anyMarked) break
        }

        val out = ArrayList<Journey>()
        for (round in 1..k) {
            if (roundStop[round] < 0) continue
            out += reconstruct(round, roundStop[round], roundEgress[round], arr, pType, pA, pB, pC, pD, marginSec)
        }
        return out
    }

    private fun changeDelay(prevType: Byte, marginSec: Int): Int = when (prevType) {
        ACCESS -> marginSec
        WALK -> CHANGE_AFTER_WALK
        else -> CHANGE_SAME_STOP
    }

    private fun reconstruct(
        round: Int, stop: Int, egressSec: Int,
        arr: Array<IntArray>, pType: Array<ByteArray>,
        pA: Array<IntArray>, pB: Array<IntArray>, pC: Array<IntArray>, pD: Array<IntArray>,
        marginSec: Int,
    ): Journey {
        val legs = ArrayList<Leg>()
        legs += WalkLeg(stop, -1, arr[round][stop], arr[round][stop] + egressSec)
        var s = stop
        var r = round
        loop@ while (true) {
            when (pType[r][s]) {
                RIDE -> {
                    val p = pA[r][s]; val slot = pB[r][s]; val bp = pC[r][s]; val ap = pD[r][s]
                    val stops = tt.patternStops(p)
                    val len = stops.size
                    val times = tt.patTimes[p]
                    val trip = tt.patTrips[p][slot]
                    legs += RideLeg(
                        route = tt.data.patternRoute[p],
                        trip = trip,
                        headsign = tt.data.tripHeadsigns[trip],
                        boardStop = stops[bp],
                        alightStop = stops[ap],
                        startSec = times[slot * len + bp],
                        endSec = times[slot * len + ap],
                        realtime = tt.patRealtime[p][slot],
                        scheduledStartSec = tt.scheduledTime(p, slot, bp),
                        stopCount = ap - bp,
                    )
                    s = stops[bp]; r -= 1
                }
                WALK -> {
                    val from = pA[r][s]
                    legs += WalkLeg(from, s, arr[r][from], arr[r][s])
                    s = from
                }
                ACCESS -> {
                    val walk = pA[r][s]
                    val firstRide = legs.last() as RideLeg
                    val start = firstRide.startSec - marginSec - walk
                    legs += WalkLeg(-1, s, start, start + walk)
                    break@loop
                }
                else -> error("Trajet incohérent (round=$r, stop=$s)")
            }
        }
        legs.reverse()
        return Journey(legs, tt.midnightEpoch)
    }
}
