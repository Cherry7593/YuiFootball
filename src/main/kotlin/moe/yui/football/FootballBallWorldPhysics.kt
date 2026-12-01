package moe.yui.football

import org.bukkit.Bukkit
import org.bukkit.World
import org.bukkit.util.BoundingBox
import org.bukkit.util.Vector
import kotlin.math.floor

internal object FootballBallWorldPhysics {
    private const val GROUND_PROBE = FootballGroundContactRules.PROBE

    fun step(world: World, state: FootballMotionState, settings: FootballBallSettings): FootballMotionState? {
        return trace(world, state, settings)?.state
    }

    fun trace(world: World, state: FootballMotionState, settings: FootballBallSettings): FootballWorldStep? =
        trace(world, state, settings, timeScale = 1.0, applyForces = true)

    fun continuePrepared(
        world: World,
        state: FootballMotionState,
        settings: FootballBallSettings,
        timeScale: Double
    ): FootballWorldStep? = trace(world, state, settings, timeScale.coerceIn(0.0, 1.0), applyForces = false)

    private fun trace(
        world: World,
        state: FootballMotionState,
        settings: FootballBallSettings,
        timeScale: Double,
        applyForces: Boolean
    ): FootballWorldStep? {
        val radius = settings.radius
        if (!worldBlocksAccessible(
                world,
                state.position,
                FootballWorldTraceBounds.initialReach(radius, settings.physics.maxStepDistance)
            )
        ) return null
        var grounded = state.grounded && FootballGroundContactRules.supported(
            groundTop(world, state.position, radius)?.let { top -> state.position.y - radius - top },
            state.velocity.y,
            settings.physics.restSpeed
        )
        var velocity = if (applyForces) {
            FootballBallPhysics.applyForces(state.velocity, grounded, settings.physics)
        } else state.velocity.clone()
        val preparedState = FootballMotionState(state.position, velocity.clone(), grounded, sleeping = false)
        val intendedDistance = velocity.length() * timeScale
        if (!worldBlocksAccessible(world, state.position, radius + intendedDistance + settings.physics.maxStepDistance)) return null
        var position = state.position
        val intendedVelocity = velocity.clone().multiply(timeScale)
        val steps = FootballBallPhysics.substeps(intendedVelocity, settings.physics.maxStepDistance)
        val segments = ArrayList<FootballMotionSegment>(steps)
        var delta = velocity.clone().multiply(timeScale / steps)

        repeat(steps) { index ->
            val start = position
            val segmentVelocity = velocity.clone()
            val intendedDisplacement = delta.clone()
            var rollingDisplacement = intendedDisplacement.clone()
            var candidate = FootballBallPhysics.move(position, intendedDisplacement)
            var remainingResolutions = 3
            while (remainingResolutions-- > 0) {
                if (!worldBlocksAccessible(world, candidate, radius)) return null
                val collision = collisionBoxes(world, candidate, radius)
                    .mapNotNull { FootballBallPhysics.sphereBoxCollision(candidate, radius, it) }
                    .maxByOrNull { it.penetration } ?: break
                rollingDisplacement = FootballRollingDisplacementRules.afterCollision(
                    rollingDisplacement,
                    collision.normal,
                    collision.penetration
                )
                candidate = FootballBallPhysics.move(candidate, collision.normal.clone().multiply(collision.penetration + 1.0e-4))
                velocity = FootballBallPhysics.reflect(velocity, collision.normal, settings.physics)
                if (collision.normal.y > 0.5) grounded = true
            }
            if (!worldBlocksAccessible(world, candidate, radius)) return null
            if (!FootballWorldPenetrationRules.clear(
                    candidate,
                    radius,
                    collisionBoxes(world, candidate, radius)
                )
            ) return null
            position = candidate
            segments += FootballMotionSegment(
                start,
                position,
                index.toDouble() / steps,
                (index + 1).toDouble() / steps,
                segmentVelocity,
                rollingDisplacement
            )
            delta = velocity.clone().multiply(timeScale / steps)
        }

        if (!worldBlocksAccessible(world, position, radius + GROUND_PROBE)) return null
        val top = groundTop(world, position, radius)
        if (top != null) {
            val gap = position.y - radius - top
            if (FootballGroundContactRules.supported(gap, velocity.y, settings.physics.restSpeed)) {
                position = position.copy(y = top + radius)
                velocity.y = 0.0
                grounded = true
            } else grounded = false
        } else grounded = false

        val sleeping = FootballBallPhysics.shouldSleep(velocity, grounded, settings.physics.restSpeed)
        if (sleeping) velocity = Vector()
        return FootballWorldStep(
            preparedState,
            FootballMotionState(position, velocity, grounded, sleeping),
            segments
        )
    }

    fun isClear(world: World, center: FootballLocation, radius: Double): Boolean? {
        if (!worldBlocksAccessible(world, center, radius)) return null
        return FootballBallHolding.releaseClear(center, radius, collisionBoxes(world, center, radius))
    }

    fun stopAtGround(world: World, state: FootballMotionState, settings: FootballBallSettings): FootballMotionState? {
        val radius = settings.radius
        if (!worldBlocksAccessible(world, state.position, radius)) return null
        val position = state.position
        val rows = FootballStoppingGround.scanRows(position.y, radius, settings.stopping.maxGroundDrop, world.minHeight, world.maxHeight)
        if (rows.isEmpty()) return null
        val boxes = collisionBoxes(
            world,
            floor(position.x - radius).toInt(), floor(position.x + radius).toInt(),
            rows.first, rows.last,
            floor(position.z - radius).toInt(), floor(position.z + radius).toInt()
        )
        return FootballStoppingGround.stopState(
            state, radius, settings.stopping.maxGroundDrop, boxes
        )
    }

    private fun collisionBoxes(world: World, center: FootballLocation, radius: Double): List<BoundingBox> =
        collisionBoxes(
            world,
            floor(center.x - radius).toInt(), floor(center.x + radius).toInt(),
            floor(center.y - radius).toInt(), floor(center.y + radius).toInt(),
            floor(center.z - radius).toInt(), floor(center.z + radius).toInt()
        )

    private fun collisionBoxes(
        world: World,
        minX: Int,
        maxX: Int,
        minY: Int,
        maxY: Int,
        minZ: Int,
        maxZ: Int
    ): List<BoundingBox> {
        val result = mutableListOf<BoundingBox>()
        for (x in minX..maxX) for (y in minY..maxY) for (z in minZ..maxZ) {
            val block = world.getBlockAt(x, y, z)
            block.collisionShape.boundingBoxes.forEach { result += FootballBallPlacement.worldBox(x, y, z, it) }
        }
        return result
    }

    private fun groundTop(world: World, center: FootballLocation, radius: Double): Double? =
        collisionBoxes(world, center.copy(y = center.y - GROUND_PROBE), radius + GROUND_PROBE)
            .asSequence()
            .filter { it.maxY <= center.y + 1.0e-6 }
            .filter { center.x + radius > it.minX && center.x - radius < it.maxX }
            .filter { center.z + radius > it.minZ && center.z - radius < it.maxZ }
            .map { it.maxY }
            .filter { center.y - radius - it in -0.02..GROUND_PROBE }
            .maxOrNull()

    private fun worldBlocksAccessible(world: World, center: FootballLocation, reach: Double): Boolean {
        val chunks = FootballWorldRegionGuard.chunkRectangle(center, reach)
        return FootballWorldRegionGuard.canReadBlocks(
            chunks,
            world::isChunkLoaded
        ) { rectangle ->
            Bukkit.isOwnedByCurrentRegion(
                world,
                rectangle.minChunkX,
                rectangle.minChunkZ,
                rectangle.maxChunkX,
                rectangle.maxChunkZ
            )
        }
    }
}

internal object FootballWorldPenetrationRules {
    fun clear(center: FootballLocation, radius: Double, boxes: Collection<BoundingBox>): Boolean =
        boxes.none { FootballBallPhysics.sphereBoxCollision(center, radius, it) != null }
}

internal data class FootballChunkRectangle(
    val minChunkX: Int,
    val minChunkZ: Int,
    val maxChunkX: Int,
    val maxChunkZ: Int
)

internal object FootballWorldRegionGuard {
    fun chunkRectangle(center: FootballLocation, reach: Double): FootballChunkRectangle = FootballChunkRectangle(
        minChunkX = floor(center.x - reach).toInt() shr 4,
        minChunkZ = floor(center.z - reach).toInt() shr 4,
        maxChunkX = floor(center.x + reach).toInt() shr 4,
        maxChunkZ = floor(center.z + reach).toInt() shr 4
    )

    fun canReadBlocks(
        chunks: FootballChunkRectangle,
        isChunkLoaded: (Int, Int) -> Boolean,
        isOwnedByCurrentRegion: (FootballChunkRectangle) -> Boolean
    ): Boolean {
        for (x in chunks.minChunkX..chunks.maxChunkX) {
            for (z in chunks.minChunkZ..chunks.maxChunkZ) {
                if (!isChunkLoaded(x, z)) return false
            }
        }
        return isOwnedByCurrentRegion(chunks)
    }
}

internal object FootballGroundContactRules {
    const val PROBE = 0.08
    private const val PENETRATION_TOLERANCE = -0.02

    fun supported(gap: Double?, verticalVelocity: Double, restSpeed: Double): Boolean =
        gap != null && gap in PENETRATION_TOLERANCE..PROBE && verticalVelocity <= restSpeed * 4.0
}

internal object FootballWorldTraceBounds {
    fun initialReach(radius: Double, maxStepDistance: Double): Double =
        radius + maxOf(maxStepDistance, FootballGroundContactRules.PROBE)
}

internal object FootballRollingDisplacementRules {
    fun afterCollision(displacement: Vector, normal: Vector, penetration: Double): Vector {
        val result = displacement.clone()
        if (!penetration.isFinite() || penetration <= 0.0 ||
            !normal.x.isFinite() || !normal.y.isFinite() || !normal.z.isFinite()
        ) return result
        val inwardDistance = -result.dot(normal)
        if (!inwardDistance.isFinite() || inwardDistance <= 0.0) return result
        return result.add(normal.clone().multiply(minOf(penetration, inwardDistance)))
    }
}

internal object FootballStoppingGround {
    private const val EPSILON = 1.0e-7

    // Include the block below the lowest ball bottom: its top face can be the support.
    fun scanRows(centerY: Double, radius: Double, maxDrop: Double, minHeight: Int, maxHeight: Int): IntRange =
        (floor(centerY - radius - maxDrop) - 1).toInt().coerceAtLeast(minHeight)..
            floor(centerY + radius).toInt().coerceAtMost(maxHeight - 1)

    fun stopState(
        state: FootballMotionState,
        radius: Double,
        maxGroundDrop: Double,
        boxes: Collection<BoundingBox>
    ): FootballMotionState? {
        val center = findCenter(state.position, radius, maxGroundDrop, boxes) ?: return null
        return FootballMotionState(center, Vector(), grounded = true, sleeping = true)
    }

    fun findCenter(
        position: FootballLocation,
        radius: Double,
        maxGroundDrop: Double,
        boxes: Collection<BoundingBox>
    ): FootballLocation? {
        val candidateYs = boxes.asSequence()
            .filter { position.x >= it.minX - EPSILON && position.x <= it.maxX + EPSILON }
            .filter { position.z >= it.minZ - EPSILON && position.z <= it.maxZ + EPSILON }
            .map { it.maxY + radius }
            .filter { it <= position.y + EPSILON }
            .filter { position.y - it <= maxGroundDrop + EPSILON }
            .distinct()
            .sortedDescending()

        candidateYs.forEach { candidateY ->
            val candidate = position.copy(y = candidateY)
            val collisionRadius = (radius - EPSILON).coerceAtLeast(0.0)
            if (boxes.none { FootballBallPhysics.sphereBoxCollision(candidate, collisionRadius, it) != null }) {
                return candidate
            }
        }
        return null
    }
}

internal object FootballBallBounds {
    fun intersectsTotal(field: FootballField, position: FootballLocation, radius: Double): Boolean =
        position.world == field.totalArea.world &&
            position.x + radius >= field.totalArea.minX && position.x - radius < field.totalArea.maxX + 1.0 &&
            position.y + radius >= field.totalArea.minY && position.y - radius < field.totalArea.maxY + 1.0 &&
            position.z + radius >= field.totalArea.minZ && position.z - radius < field.totalArea.maxZ + 1.0
}
