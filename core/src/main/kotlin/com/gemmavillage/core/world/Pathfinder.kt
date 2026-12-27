package com.gemmavillage.core.world

/** Grid pathfinding shared by walking, distance checks, and map rules. Uses 4-neighbour steps. */
object Pathfinder {
    private val DX = intArrayOf(0, 1, 0, -1)
    private val DY = intArrayOf(-1, 0, 1, 0)

    /** Shortest path from [from] to [to] including both ends, or null when unreachable. */
    fun find(map: WorldMap, from: TilePos, to: TilePos): List<TilePos>? {
        if (!from.inBounds() || !to.inBounds()) return null
        if (!map.isWalkable(from.x, from.y) || !map.isWalkable(to.x, to.y)) return null
        if (from == to) return listOf(from)

        val total = WORLD_SIZE * WORLD_SIZE
        val previous = IntArray(total) { -1 }
        val seen = BooleanArray(total)
        val start = from.y * WORLD_SIZE + from.x
        val goal = to.y * WORLD_SIZE + to.x
        val queue = ArrayDeque<Int>()
        seen[start] = true
        queue.addLast(start)

        var found = false
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (current == goal) {
                found = true
                break
            }
            val cx = current % WORLD_SIZE
            val cy = current / WORLD_SIZE
            for (i in 0 until 4) {
                val nx = cx + DX[i]
                val ny = cy + DY[i]
                if (nx !in 0 until WORLD_SIZE || ny !in 0 until WORLD_SIZE) continue
                if (!map.isWalkable(nx, ny)) continue
                val index = ny * WORLD_SIZE + nx
                if (seen[index]) continue
                seen[index] = true
                previous[index] = current
                queue.addLast(index)
            }
        }
        if (!found) return null

        val path = ArrayList<TilePos>()
        var current = goal
        while (true) {
            path.add(TilePos(current % WORLD_SIZE, current / WORLD_SIZE))
            if (current == start) break
            current = previous[current]
        }
        path.reverse()
        return path
    }
}
