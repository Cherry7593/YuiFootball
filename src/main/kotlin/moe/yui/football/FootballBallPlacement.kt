package moe.yui.football

import org.bukkit.block.Block
import org.bukkit.util.BoundingBox

internal object FootballBallPlacement {
    private const val EPSILON = 1.0e-6

    fun onSurface(block: Block, diameter: Double): FootballLocation? {
        val x = block.x + 0.5
        val z = block.z + 0.5
        val top = surfaceTopY(block.x, block.y, block.z, x, z, block.collisionShape.boundingBoxes) ?: return null
        return FootballLocation(block.world.name, x, centerY(top, diameter), z)
    }

    fun centerY(surfaceTop: Double, diameter: Double): Double = surfaceTop + diameter / 2.0

    fun surfaceTopY(
        blockX: Int,
        blockY: Int,
        blockZ: Int,
        centerX: Double,
        centerZ: Double,
        boxes: Collection<BoundingBox>
    ): Double? = boxes.asSequence()
        .map { worldBox(blockX, blockY, blockZ, it) }
        .filter { centerX >= it.minX - EPSILON && centerX <= it.maxX + EPSILON }
        .filter { centerZ >= it.minZ - EPSILON && centerZ <= it.maxZ + EPSILON }
        .maxOfOrNull { it.maxY }

    internal fun worldBox(blockX: Int, blockY: Int, blockZ: Int, box: BoundingBox): BoundingBox {
        val local = box.minX >= -EPSILON && box.maxX <= 1.0 + EPSILON &&
            box.minY >= -EPSILON && box.maxY <= 1.0 + EPSILON &&
            box.minZ >= -EPSILON && box.maxZ <= 1.0 + EPSILON
        if (!local) return box
        return BoundingBox(
            blockX + box.minX, blockY + box.minY, blockZ + box.minZ,
            blockX + box.maxX, blockY + box.maxY, blockZ + box.maxZ
        )
    }
}
