package moe.yui.football

import org.bukkit.util.BoundingBox
import org.bukkit.util.Vector
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.sqrt

internal data class FootballMotionState(
    val position: FootballLocation,
    val velocity: Vector,
    val grounded: Boolean = false,
    val sleeping: Boolean = false
)

internal data class FootballCollision(val normal: Vector, val penetration: Double)

internal object FootballBallPhysics {
    private const val EPSILON = 1.0e-7

    fun applyForces(velocity: Vector, grounded: Boolean, settings: FootballPhysicsSettings): Vector {
        val next = velocity.clone()
        if (grounded) {
            val factor = (1.0 - settings.groundFriction).coerceIn(0.0, 1.0)
            next.x *= factor; next.z *= factor
            if (next.y < 0.0) next.y = 0.0
        } else {
            next.y -= settings.gravity
            val factor = (1.0 - settings.airDrag).coerceIn(0.0, 1.0)
            next.multiply(factor)
        }
        return clamp(next, settings)
    }

    fun addShot(
        velocity: Vector,
        yaw: Float,
        settings: FootballBallSettings,
        action: FootballKickAction = FootballKickAction.POWER_SHOT,
        hotbarSlot: Int = 0
    ): Vector {
        val impulse = shotImpulse(yaw, settings.shoot, action, hotbarSlot)
        if (impulse.lengthSquared() <= EPSILON * EPSILON) return velocity.clone()
        return addShotImpulse(velocity, impulse, settings.physics)
    }

    fun shotImpulse(
        yaw: Float,
        settings: FootballShootSettings,
        action: FootballKickAction = FootballKickAction.POWER_SHOT,
        hotbarSlot: Int = 0
    ): Vector {
        val radians = Math.toRadians(yaw.toDouble())
        val impulse = FootballKickImpulseRules.resolve(settings, action, hotbarSlot)
        if (impulse.horizontal <= EPSILON && impulse.vertical <= EPSILON) return Vector()
        return Vector(
            -kotlin.math.sin(radians) * impulse.horizontal,
            impulse.vertical,
            kotlin.math.cos(radians) * impulse.horizontal
        )
    }

    fun addShotImpulse(
        velocity: Vector,
        impulse: Vector,
        settings: FootballPhysicsSettings
    ): Vector = clamp(velocity.clone().add(impulse), settings)

    fun addHorizontalImpulse(velocity: Vector, direction: Vector, amount: Double, settings: FootballPhysicsSettings): Vector {
        val horizontal = Vector(direction.x, 0.0, direction.z)
        if (horizontal.lengthSquared() <= EPSILON || amount <= 0.0) return velocity.clone()
        return clamp(velocity.clone().add(horizontal.normalize().multiply(amount)), settings)
    }

    fun clamp(velocity: Vector, settings: FootballPhysicsSettings): Vector {
        val next = velocity.clone()
        if (next.y > settings.maxUpwardSpeed) next.y = settings.maxUpwardSpeed
        val length = next.length()
        if (length > settings.maxSpeed && length > EPSILON) next.multiply(settings.maxSpeed / length)
        return next
    }

    fun reflect(velocity: Vector, normal: Vector, settings: FootballPhysicsSettings): Vector {
        val dot = velocity.dot(normal)
        if (dot >= 0.0) return velocity.clone()
        val bounce = if (normal.y > 0.5) settings.groundBounce else settings.wallBounce
        val reflected = velocity.clone().subtract(normal.clone().multiply((1.0 + bounce) * dot))
        if (normal.y > 0.5 && reflected.y < settings.restSpeed * 4.0) reflected.y = 0.0
        return clamp(reflected, settings)
    }

    fun substeps(velocity: Vector, maxStepDistance: Double): Int =
        max(1, ceil(velocity.length() / maxStepDistance.coerceAtLeast(0.01)).toInt())

    fun shouldSleep(velocity: Vector, grounded: Boolean, restSpeed: Double): Boolean =
        grounded && velocity.lengthSquared() <= restSpeed * restSpeed

    fun sphereBoxCollision(center: FootballLocation, radius: Double, box: BoundingBox): FootballCollision? {
        val closestX = center.x.coerceIn(box.minX, box.maxX)
        val closestY = center.y.coerceIn(box.minY, box.maxY)
        val closestZ = center.z.coerceIn(box.minZ, box.maxZ)
        val dx = center.x - closestX; val dy = center.y - closestY; val dz = center.z - closestZ
        val distanceSquared = dx * dx + dy * dy + dz * dz
        if (distanceSquared >= radius * radius) return null
        if (distanceSquared > EPSILON) {
            val distance = sqrt(distanceSquared)
            return FootballCollision(Vector(dx / distance, dy / distance, dz / distance), radius - distance)
        }

        val faces = listOf(
            (center.x - box.minX) to Vector(-1.0, 0.0, 0.0),
            (box.maxX - center.x) to Vector(1.0, 0.0, 0.0),
            (center.y - box.minY) to Vector(0.0, -1.0, 0.0),
            (box.maxY - center.y) to Vector(0.0, 1.0, 0.0),
            (center.z - box.minZ) to Vector(0.0, 0.0, -1.0),
            (box.maxZ - center.z) to Vector(0.0, 0.0, 1.0)
        )
        val nearest = faces.minBy { it.first }
        return FootballCollision(nearest.second, radius + nearest.first)
    }

    fun move(position: FootballLocation, delta: Vector): FootballLocation = position.copy(
        x = position.x + delta.x,
        y = position.y + delta.y,
        z = position.z + delta.z
    )

    fun isFinite(position: FootballLocation, velocity: Vector): Boolean =
        position.isFinite() && velocity.x.isFinite() && velocity.y.isFinite() && velocity.z.isFinite()
}
