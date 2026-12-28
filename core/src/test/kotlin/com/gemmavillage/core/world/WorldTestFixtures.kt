package com.gemmavillage.core.world

/** Test-only fit: move a generated resource beside the resident for tests of other rules. */
fun WorldState.withNearbyResource(id: String, dx: Int, dy: Int = 0): WorldState {
    val x = resident.x + dx
    val y = resident.y + dy
    return copy(
        nodes = nodes.map { if (it.id == id) it.copy(x = x, y = y) else it },
        placed = placed.map { if (it.id == id) it.copy(x = x, y = y) else it },
    )
}

fun WorldState.withNearbyBush(): WorldState = withNearbyResource("berry_bush_1", 1)

fun WorldState.withNearbyRock(): WorldState = withNearbyResource("rock_1", -1)

fun WorldState.withNearbyStarterResources(): WorldState =
    withNearbyBush()
        .withNearbyResource("fiber_plant_1", 0, 1)
        .withNearbyResource("loose_stone_1", 0, -1)
        .withNearbyResource("fallen_stick_1", -1, 0)
