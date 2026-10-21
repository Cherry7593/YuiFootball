package moe.yui.football

import org.bukkit.GameMode
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.BlockState
import org.bukkit.entity.Player
import org.bukkit.event.Cancellable
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockDamageEvent
import org.bukkit.event.block.BlockMultiPlaceEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class FootballBlockBreakProtectionTest {
    private val protectedField = FootballModelsTest.field().let { field ->
        field.copy(
        enabled = true,
        totalArea = field.totalArea.copy(minX = -6, minZ = -6, maxX = 26, maxZ = 16),
        buffs = FootballFieldBuffs(blockBreakProtection = true)
        )
    }

    @Test fun `enabled protection covers play goals and three block active margin`() {
        assertProtected(FootballBlockPoint("world", 10, 1, 5))
        assertProtected(FootballBlockPoint("world", -1, 1, 5))
        assertProtected(FootballBlockPoint("world", 21, 1, 5))
        assertProtected(FootballBlockPoint("world", -3, 1, -3))
        assertProtected(FootballBlockPoint("world", 23, 1, 13))
    }

    @Test fun `protection uses inclusive block boundaries`() {
        assertProtected(FootballBlockPoint("world", 0, 0, 0))
        assertProtected(FootballBlockPoint("world", 20, 5, 10))
        assertProtected(FootballBlockPoint("world", 20, 8, 10))
        assertProtected(FootballBlockPoint("world", 20, -1, 10))
        assertFalse(isProtected(FootballBlockPoint("world", 20, 9, 10)))
        assertFalse(isProtected(FootballBlockPoint("world", 20, -2, 10)))
    }

    @Test fun `spectator space outside targets and other worlds remain unprotected`() {
        assertFalse(isProtected(FootballBlockPoint("world", -4, 1, -4)))
        assertFalse(isProtected(FootballBlockPoint("world", 24, 1, 14)))
        assertFalse(isProtected(FootballBlockPoint("world", 27, 1, 5)))
        assertFalse(isProtected(FootballBlockPoint("world_nether", 10, 1, 5)))
    }

    @Test fun `disabled field or disabled buff never protects`() {
        val target = FootballBlockPoint("world", 10, 1, 5)
        assertFalse(FootballBlockBreakProtectionPolicy.isProtected(
            listOf(protectedField.copy(enabled = false)),
            target
        ))
        assertFalse(FootballBlockBreakProtectionPolicy.isProtected(
            listOf(protectedField.copy(buffs = FootballFieldBuffs())),
            target
        ))
        assertFalse(FootballBlockBreakProtectionPolicy.isProtected(emptyList(), target))
    }

    @Test fun `field buff toggles independently from potion effects`() {
        val withEffects = FootballModelsTest.field().copy(
            enabled = true,
            effects = FootballEffects(saturation = true)
        )
        val enabled = withEffects.toggle(FootballFieldBuff.BLOCK_BREAK_PROTECTION)
        val disabled = enabled.toggle(FootballFieldBuff.BLOCK_BREAK_PROTECTION)

        assertTrue(enabled.buffs.blockBreakProtection)
        assertFalse(disabled.buffs.blockBreakProtection)
        assertEquals(withEffects.effects, enabled.effects)
        assertTrue(FootballEffectRefreshPlan.activeFields(listOf(enabled)).contains(enabled))
        assertTrue(FootballEffectRefreshPlan.activeFields(listOf(
            protectedField.copy(effects = FootballEffects())
        )).isEmpty())
    }

    @Test fun `any protected field rejects an overlapping candidate target`() {
        val target = FootballBlockPoint("world", 10, 1, 5)
        val unprotected = protectedField.copy(
            id = FootballFieldId("unprotected"),
            buffs = FootballFieldBuffs()
        )
        assertTrue(FootballBlockBreakProtectionPolicy.isProtected(listOf(unprotected, protectedField), target))
        assertFalse(FootballBlockBreakProtectionPolicy.isProtected(listOf(unprotected), target))
    }

    @Test fun `field policy depends only on enabled field and target geometry`() {
        val insideTarget = FootballBlockPoint("world", 10, 1, 5)
        val outsideTarget = FootballBlockPoint("world", -6, 1, -6)
        assertTrue(FootballBlockBreakProtectionPolicy.isProtected(protectedField, insideTarget))
        assertFalse(FootballBlockBreakProtectionPolicy.isProtected(protectedField, outsideTarget))
    }

    @Test fun `protection pre cancels and guards again before ball wake monitors`() {
        listOf(
            BlockDamageEvent::class.java,
            BlockBreakEvent::class.java,
            BlockPlaceEvent::class.java
        ).forEach { eventType ->
            val handlers = eventHandlers(FootballBlockBreakProtectionService::class.java, eventType)
                .sortedBy { it.priority.ordinal }
            assertEquals(listOf(EventPriority.LOWEST, EventPriority.HIGHEST), handlers.map { it.priority })
            assertTrue(handlers.none { it.ignoreCancelled })
        }

        listOf(BlockBreakEvent::class.java, BlockPlaceEvent::class.java).forEach { eventType ->
            val wakeHandler = eventHandler(FootballBallListener::class.java, eventType)
            assertEquals(EventPriority.MONITOR, wakeHandler.priority)
            assertTrue(wakeHandler.ignoreCancelled)
        }
    }

    @Test fun `service cancels protected damage break and placement for every non creative mode`() {
        val service = FootballBlockBreakProtectionService { listOf(protectedField) }
        val protectedBlock = block("world", 10, 1, 5)
        val outsideBlock = block("world", -6, 1, -6)

        GameMode.entries.filterNot { it == GameMode.CREATIVE }.forEach { gameMode ->
            val player = player(gameMode)
            val damage = blockDamage(player, protectedBlock)
            val breakEvent = BlockBreakEvent(protectedBlock, player)
            val place = blockPlace(player, protectedBlock, outsideBlock)

            dispatchProtection(service, damage)
            dispatchProtection(service, breakEvent)
            dispatchProtection(service, place)

            assertTrue(damage.isCancelled, "$gameMode block damage should be cancelled")
            assertTrue(breakEvent.isCancelled, "$gameMode block break should be cancelled")
            assertTrue(place.isCancelled, "$gameMode block placement should be cancelled")
        }
    }

    @Test fun `creative players bypass every protected action without reading field snapshots`() {
        val service = FootballBlockBreakProtectionService {
            error("creative bypass must not read the field supplier")
        }
        val player = player(GameMode.CREATIVE)
        val protectedBlock = block("world", 10, 1, 5)
        val outsideBlock = block("world", -6, 1, -6)
        val damage = blockDamage(player, protectedBlock)
        val breakEvent = BlockBreakEvent(protectedBlock, player)
        val place = blockPlace(player, protectedBlock, outsideBlock)

        dispatchProtection(service, damage)
        dispatchProtection(service, breakEvent)
        dispatchProtection(service, place)

        assertFalse(damage.isCancelled)
        assertFalse(breakEvent.isCancelled)
        assertFalse(place.isCancelled)

        place.isCancelled = true
        dispatchProtection(service, place)
        assertTrue(place.isCancelled, "creative bypass must not undo another listener's cancellation")
    }

    @Test fun `highest guard restores every protected mutation after an intermediate listener uncancels it`() {
        val service = FootballBlockBreakProtectionService { listOf(protectedField) }
        val player = player(GameMode.SURVIVAL)
        val protectedBlock = block("world", 10, 1, 5)
        val outsideBlock = block("world", -6, 1, -6)
        val mutations = listOf<Cancellable>(
            blockDamage(player, protectedBlock),
            BlockBreakEvent(protectedBlock, player),
            blockPlace(player, protectedBlock, outsideBlock),
            blockMultiPlace(player, listOf(outsideBlock, protectedBlock), outsideBlock)
        )

        mutations.forEach { event ->
            invokeProtection(service, event, EventPriority.LOWEST)
            assertTrue(event.isCancelled, "LOWEST must protect ${event.javaClass.simpleName} before HIGH side effects")

            event.isCancelled = false
            invokeProtection(service, event, EventPriority.HIGHEST)
            assertTrue(
                event.isCancelled,
                "HIGHEST must restore ${event.javaClass.simpleName} after an intermediate uncancel"
            )
        }
    }

    @Test fun `operator and broad permissions do not bypass protection outside creative mode`() {
        val service = FootballBlockBreakProtectionService { listOf(protectedField) }
        val player = player(GameMode.SURVIVAL, operator = true, hasPermission = true)
        val protectedBlock = block("world", 10, 1, 5)
        val outsideBlock = block("world", -6, 1, -6)
        val damage = blockDamage(player, protectedBlock)
        val breakEvent = BlockBreakEvent(protectedBlock, player)
        val place = blockPlace(player, protectedBlock, outsideBlock)

        dispatchProtection(service, damage)
        dispatchProtection(service, breakEvent)
        dispatchProtection(service, place)

        assertTrue(damage.isCancelled)
        assertTrue(breakEvent.isCancelled)
        assertTrue(place.isCancelled)
    }

    @Test fun `placement protection evaluates placed block rather than adjacent block`() {
        val service = FootballBlockBreakProtectionService { listOf(protectedField) }
        val player = player(GameMode.SURVIVAL)
        val protectedBlock = block("world", 10, 1, 5)
        val outsideBlock = block("world", -6, 1, -6)
        val placedInsideAgainstOutside = blockPlace(player, protectedBlock, outsideBlock)
        val placedOutsideAgainstInside = blockPlace(player, outsideBlock, protectedBlock)

        dispatchProtection(service, placedInsideAgainstOutside)
        dispatchProtection(service, placedOutsideAgainstInside)

        assertTrue(placedInsideAgainstOutside.isCancelled)
        assertFalse(placedOutsideAgainstInside.isCancelled)
    }

    @Test fun `multi placement checks every replaced block and keeps creative bypass snapshot free`() {
        val protectedBlock = block("world", -1, 1, 5)
        val outsideFirst = block("world", -5, 1, 5)
        val outsideSecond = block("world", -6, 1, 5)
        val survival = player(GameMode.SURVIVAL)
        val activeService = FootballBlockBreakProtectionService { listOf(protectedField) }
        val crossingBoundary = blockMultiPlace(
            survival,
            placed = listOf(outsideFirst, protectedBlock),
            against = outsideFirst
        )
        val allOutside = blockMultiPlace(
            survival,
            placed = listOf(outsideFirst, outsideSecond),
            against = protectedBlock
        )

        dispatchProtection(activeService, crossingBoundary)
        dispatchProtection(activeService, allOutside)

        assertTrue(crossingBoundary.isCancelled, "a protected secondary block must cancel the entire placement")
        assertFalse(allOutside.isCancelled, "the adjacent protected block is not a placement target")

        val creativeService = FootballBlockBreakProtectionService {
            error("creative multi placement must not read the field supplier")
        }
        val creativePlacement = blockMultiPlace(
            player(GameMode.CREATIVE),
            placed = listOf(outsideFirst, protectedBlock),
            against = outsideFirst
        )
        dispatchProtection(creativeService, creativePlacement)
        assertFalse(creativePlacement.isCancelled)
    }

    @Test fun `outside and disabled protection leave actions unchanged and never uncancel prior decisions`() {
        val activeService = FootballBlockBreakProtectionService { listOf(protectedField) }
        val disabledService = FootballBlockBreakProtectionService {
            listOf(protectedField.copy(buffs = FootballFieldBuffs()))
        }
        val player = player(GameMode.SURVIVAL)
        val protectedBlock = block("world", 10, 1, 5)
        val outsideBlock = block("world", -6, 1, -6)

        assertUnchanged(activeService, blockDamage(player, outsideBlock), "outside damage")
        assertUnchanged(activeService, BlockBreakEvent(outsideBlock, player), "outside break")
        assertUnchanged(
            activeService,
            blockPlace(player, outsideBlock, protectedBlock),
            "outside placement"
        )
        assertUnchanged(disabledService, blockDamage(player, protectedBlock), "disabled damage")
        assertUnchanged(disabledService, BlockBreakEvent(protectedBlock, player), "disabled break")
        assertUnchanged(
            disabledService,
            blockPlace(player, protectedBlock, outsideBlock),
            "disabled placement"
        )
    }

    private fun assertProtected(target: FootballBlockPoint) = assertTrue(isProtected(target))

    private fun isProtected(target: FootballBlockPoint): Boolean =
        FootballBlockBreakProtectionPolicy.isProtected(listOf(protectedField), target)

    private fun eventHandler(owner: Class<*>, eventType: Class<*>): EventHandler {
        return assertNotNull(eventHandlers(owner, eventType).singleOrNull())
    }

    private fun eventHandlers(owner: Class<*>, eventType: Class<*>): List<EventHandler> =
        owner.declaredMethods.mapNotNull { method ->
            if (!method.parameterTypes.contentEquals(arrayOf(eventType))) return@mapNotNull null
            method.getAnnotation(EventHandler::class.java)
        }

    private fun dispatchProtection(service: FootballBlockBreakProtectionService, event: Cancellable) {
        service.javaClass.declaredMethods
            .mapNotNull { method ->
                val parameterType = method.parameterTypes.singleOrNull() ?: return@mapNotNull null
                if (!parameterType.isAssignableFrom(event.javaClass)) return@mapNotNull null
                val handler = method.getAnnotation(EventHandler::class.java) ?: return@mapNotNull null
                Triple(handler.priority.ordinal, handler, method)
            }
            .sortedBy { it.first }
            .forEach { (_, handler, method) ->
                if (!event.isCancelled || !handler.ignoreCancelled) method.invoke(service, event)
            }
    }

    private fun invokeProtection(
        service: FootballBlockBreakProtectionService,
        event: Cancellable,
        priority: EventPriority
    ) {
        val handlers = service.javaClass.declaredMethods.mapNotNull { method ->
            val parameterType = method.parameterTypes.singleOrNull() ?: return@mapNotNull null
            if (!parameterType.isAssignableFrom(event.javaClass)) return@mapNotNull null
            val handler = method.getAnnotation(EventHandler::class.java) ?: return@mapNotNull null
            if (handler.priority != priority) return@mapNotNull null
            handler to method
        }
        assertEquals(1, handlers.size, "expected one $priority protection handler for ${event.javaClass.simpleName}")
        handlers.forEach { (handler, method) ->
            if (!event.isCancelled || !handler.ignoreCancelled) method.invoke(service, event)
        }
    }

    private fun <T : Cancellable> assertUnchanged(
        service: FootballBlockBreakProtectionService,
        event: T,
        description: String
    ) {
        dispatchProtection(service, event)
        assertFalse(event.isCancelled, "$description should remain allowed")
        event.isCancelled = true
        dispatchProtection(service, event)
        assertTrue(event.isCancelled, "$description must not be uncancelled")
    }

    private fun block(worldName: String, x: Int, y: Int, z: Int): Block {
        val world = proxy<World> { method -> if (method.name == "getName") worldName else null }
        return proxy { method ->
            when (method.name) {
                "getWorld" -> world
                "getX" -> x
                "getY" -> y
                "getZ" -> z
                else -> null
            }
        }
    }

    private fun player(
        gameMode: GameMode,
        operator: Boolean = false,
        hasPermission: Boolean = false
    ): Player = proxy { method ->
        when (method.name) {
            "getGameMode" -> gameMode
            "isOp" -> operator
            "hasPermission" -> hasPermission
            else -> null
        }
    }

    /** The handler never reads the held item; reflection lets this unit test avoid Paper's server-only ItemStack registry. */
    @Suppress("DEPRECATION")
    private fun blockDamage(player: Player, block: Block): BlockDamageEvent =
        BlockDamageEvent::class.java
            .getConstructor(Player::class.java, Block::class.java, ItemStack::class.java, Boolean::class.javaPrimitiveType)
            .newInstance(player, block, null, false)

    /** The handler reads only player, blockPlaced and coordinates, so registry-backed item data is unnecessary here. */
    private fun blockPlace(player: Player, placed: Block, against: Block): BlockPlaceEvent =
        BlockPlaceEvent::class.java
            .getConstructor(
                Block::class.java,
                BlockState::class.java,
                Block::class.java,
                ItemStack::class.java,
                Player::class.java,
                Boolean::class.javaPrimitiveType,
                EquipmentSlot::class.java
            )
            .newInstance(placed, proxy<BlockState> { null }, against, null, player, true, EquipmentSlot.HAND)

    private fun blockMultiPlace(player: Player, placed: List<Block>, against: Block): BlockMultiPlaceEvent =
        BlockMultiPlaceEvent::class.java
            .getConstructor(
                List::class.java,
                Block::class.java,
                ItemStack::class.java,
                Player::class.java,
                Boolean::class.javaPrimitiveType,
                EquipmentSlot::class.java
            )
            .newInstance(
                placed.map(::blockState),
                against,
                null,
                player,
                true,
                EquipmentSlot.HAND
            )

    private fun blockState(block: Block): BlockState = proxy { method ->
        when (method.name) {
            "getBlock" -> block
            "getWorld" -> block.world
            "getX" -> block.x
            "getY" -> block.y
            "getZ" -> block.z
            else -> null
        }
    }

    private inline fun <reified T> proxy(crossinline value: (java.lang.reflect.Method) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            value(method) ?: primitiveDefault(method.returnType)
        } as T

    private fun primitiveDefault(type: Class<*>): Any? = when (type) {
        java.lang.Boolean.TYPE -> false
        java.lang.Byte.TYPE -> 0.toByte()
        java.lang.Short.TYPE -> 0.toShort()
        java.lang.Integer.TYPE -> 0
        java.lang.Long.TYPE -> 0L
        java.lang.Float.TYPE -> 0f
        java.lang.Double.TYPE -> 0.0
        java.lang.Character.TYPE -> '\u0000'
        else -> null
    }
}
