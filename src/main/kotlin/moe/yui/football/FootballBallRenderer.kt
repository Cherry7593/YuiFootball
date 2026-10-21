package moe.yui.football

import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.entity.Display
import org.bukkit.entity.Entity
import org.bukkit.entity.ItemDisplay
import org.bukkit.entity.Interaction
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.SkullMeta
import org.bukkit.persistence.PersistentDataType
import org.bukkit.profile.PlayerProfile
import org.bukkit.util.Transformation
import org.joml.Quaternionf
import org.joml.Vector3f
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal data class FootballBallEntities(
    val visual: ItemDisplay,
    val hitbox: Interaction,
    val hitboxHalfHeight: Double,
    val itemScale: Float
)

internal class FootballBallRenderer(private val module: FootballModule) {
    private enum class RenderEntityKind { VISUAL, HITBOX }

    private data class EntityRenderRequest(
        val kind: RenderEntityKind,
        val entities: FootballBallEntities,
        val frame: FootballRenderFrame,
        val location: Location,
        val guard: () -> Boolean,
        val onPublished: () -> Boolean,
        val onFailure: () -> Unit
    )

    private val markerKey = NamespacedKey(module.plugin(), "football_entity")
    private val fieldKey = NamespacedKey(module.plugin(), "football_field")
    private val roleKey = NamespacedKey(module.plugin(), "football_role")
    private val textureUrlPattern = Regex("\"url\"\\s*:\\s*\"([^\"]+)\"")
    private val lanes = ConcurrentHashMap<String, FootballRenderLane<EntityRenderRequest>>()

    fun spawn(
        location: Location,
        fieldId: FootballFieldId,
        settings: FootballBallSettings,
        fieldSkin: FootballFieldSkinOverride? = null,
        profileOverride: PlayerProfile? = null
    ): FootballBallEntities {
        val visual = location.world.spawn(location, ItemDisplay::class.java) { display ->
            display.isPersistent = false
            display.itemDisplayTransform = ItemDisplay.ItemDisplayTransform.FIXED
            display.billboard = Display.Billboard.FIXED
            display.viewRange = settings.viewRange
            display.shadowRadius = 0.0f
            display.shadowStrength = 0.0f
            display.displayWidth = settings.visualDiameter.toFloat()
            display.displayHeight = settings.visualDiameter.toFloat()
            display.interpolationDuration = 1
            display.teleportDuration = 1
            display.setItemStack(createBallItem(settings, fieldSkin, profileOverride))
            val scale = (settings.visualDiameter / FIXED_ITEM_BASE_DIAMETER).toFloat()
            display.transformation = Transformation(Vector3f(), Quaternionf(), Vector3f(scale), Quaternionf())
            mark(display, fieldId, VISUAL_ROLE)
        }
        val hitboxLocation = location.clone().subtract(0.0, settings.shoot.hitboxHeight / 2.0, 0.0)
        val hitbox = runCatching {
            location.world.spawn(hitboxLocation, Interaction::class.java) { interaction ->
                interaction.isPersistent = false
                interaction.interactionWidth = settings.shoot.hitboxWidth
                interaction.interactionHeight = settings.shoot.hitboxHeight
                interaction.isResponsive = true
                mark(interaction, fieldId, HITBOX_ROLE)
            }
        }.getOrElse { visual.remove(); throw it }
        val scale = (settings.visualDiameter / FIXED_ITEM_BASE_DIAMETER).toFloat()
        return FootballBallEntities(visual, hitbox, settings.shoot.hitboxHeight / 2.0, scale)
    }

    fun updateSkin(
        entities: FootballBallEntities,
        settings: FootballBallSettings,
        fieldSkin: FootballFieldSkinOverride?,
        guard: () -> Boolean,
        onFailure: () -> Unit
    ) {
        val task = module.runBallEntity(entities.visual, guard) { current ->
            val visual = current as? ItemDisplay
            val updated = runCatching {
                visual?.setItemStack(createBallItem(settings, fieldSkin, null))
                visual != null
            }.getOrDefault(false)
            if (!updated && guard()) {
                module.reportBallEntityFailure { if (guard()) onFailure() }
            }
        }
        if (task == null) module.reportBallEntityFailure { if (guard()) onFailure() }
    }

    internal fun update(
        entities: FootballBallEntities,
        frame: FootballRenderFrame,
        world: org.bukkit.World,
        guard: () -> Boolean = { true },
        onPublished: () -> Boolean = { true },
        onFailure: () -> Unit = {}
    ) {
        val center = frame.center
        val location = Location(world, center.x, center.y, center.z)
        offer(EntityRenderRequest(
            RenderEntityKind.HITBOX,
            entities,
            frame,
            location.clone().subtract(0.0, entities.hitboxHalfHeight, 0.0),
            guard,
            onPublished,
            onFailure
        ))
        offer(EntityRenderRequest(
            RenderEntityKind.VISUAL,
            entities,
            frame,
            location,
            guard,
            { true },
            onFailure
        ))
    }

    fun clear(entities: FootballBallEntities) {
        listOf(
            laneKey(entities.visual.uniqueId, RenderEntityKind.VISUAL),
            laneKey(entities.hitbox.uniqueId, RenderEntityKind.HITBOX)
        ).forEach { key ->
            lanes.remove(key)?.clear()
        }
    }

    private fun offer(request: EntityRenderRequest) {
        val entityId = when (request.kind) {
            RenderEntityKind.VISUAL -> request.entities.visual.uniqueId
            RenderEntityKind.HITBOX -> request.entities.hitbox.uniqueId
        }
        val lane = lanes.computeIfAbsent(laneKey(entityId, request.kind)) {
            FootballRenderLane { it.frame.sequence }
        }
        lane.offer(request)?.let { dispatch(lane, it) }
    }

    private fun dispatch(
        lane: FootballRenderLane<EntityRenderRequest>,
        request: EntityRenderRequest
    ) {
        if (!request.guard()) {
            complete(lane, request)
            return
        }
        val entity = when (request.kind) {
            RenderEntityKind.VISUAL -> request.entities.visual
            RenderEntityKind.HITBOX -> request.entities.hitbox
        }
        val task = module.runBallEntity(entity) { current ->
            if (!request.guard()) {
                complete(lane, request)
                return@runBallEntity
            }
            val prepared = runCatching {
                when (request.kind) {
                    RenderEntityKind.VISUAL -> {
                        request.frame.pose?.let { pose ->
                            (current as? ItemDisplay)?.transformation = Transformation(
                                Vector3f(),
                                Quaternionf(pose.x.toFloat(), pose.y.toFloat(), pose.z.toFloat(), pose.w.toFloat()),
                                Vector3f(request.entities.itemScale),
                                Quaternionf()
                            )
                        }
                    }
                    RenderEntityKind.HITBOX -> {
                        (current as? Interaction)?.isResponsive = request.frame.responsive
                    }
                }
            }
            if (prepared.isFailure) {
                fail(request)
                complete(lane, request)
                return@runBallEntity
            }
            if (!request.onPublished()) {
                complete(lane, request)
                return@runBallEntity
            }
            val future = runCatching { current.teleportAsync(request.location) }.getOrElse {
                fail(request)
                complete(lane, request)
                return@runBallEntity
            }
            future.whenComplete { moved, error ->
                if ((error != null || moved != true) && request.guard()) fail(request)
                complete(lane, request)
            }
        }
        if (task == null) {
            fail(request)
            complete(lane, request)
        }
    }

    private fun complete(
        lane: FootballRenderLane<EntityRenderRequest>,
        request: EntityRenderRequest
    ) {
        lane.complete(request.frame.sequence)?.let { dispatch(lane, it) }
    }

    private fun fail(request: EntityRenderRequest) {
        module.reportBallEntityFailure {
            if (request.guard()) request.onFailure()
        }
    }

    fun isOwned(entity: Entity): Boolean =
        entity.persistentDataContainer.has(markerKey, PersistentDataType.BYTE)

    fun fieldId(entity: Entity): FootballFieldId? =
        entity.persistentDataContainer.get(fieldKey, PersistentDataType.STRING)?.let(FootballFieldId::parse)

    fun role(entity: Entity): String? = entity.persistentDataContainer.get(roleKey, PersistentDataType.STRING)

    fun isHitbox(entity: Entity): Boolean = isOwned(entity) && role(entity) == HITBOX_ROLE

    fun isUsable(entities: FootballBallEntities, world: org.bukkit.World): Boolean =
        entities.visual.isValid && entities.hitbox.isValid &&
            entities.visual.world.uid == world.uid && entities.hitbox.world.uid == world.uid

    private fun laneKey(entityId: UUID, kind: RenderEntityKind): String = "$entityId:${kind.name}"

    private fun mark(entity: Entity, fieldId: FootballFieldId, role: String) {
        entity.persistentDataContainer.set(markerKey, PersistentDataType.BYTE, 1)
        entity.persistentDataContainer.set(fieldKey, PersistentDataType.STRING, fieldId.value)
        entity.persistentDataContainer.set(roleKey, PersistentDataType.STRING, role)
    }

    internal fun createBallItem(
        settings: FootballBallSettings,
        fieldSkin: FootballFieldSkinOverride?,
        profileOverride: PlayerProfile?
    ): ItemStack {
        val material = Material.matchMaterial(settings.material) ?: Material.PLAYER_HEAD
        return ItemStack(material).also { item ->
            val meta = item.itemMeta
            if (meta is SkullMeta) {
                when {
                    profileOverride != null -> meta.setOwnerProfile(profileOverride.clone())
                    fieldSkin != null -> applySkinUrl(meta, fieldSkin.textureUrl)
                    else -> applySkin(meta, settings.skinBase64)
                }
            }
            item.itemMeta = meta
        }
    }

    private fun applySkin(meta: SkullMeta, base64: String) {
        val url = decodeSkinUrl(base64) ?: return
        applySkinUrl(meta, url)
    }

    private fun applySkinUrl(meta: SkullMeta, rawUrl: String) {
        val url = runCatching { URI(rawUrl).toURL() }.getOrNull() ?: return
        val profile = Bukkit.createPlayerProfile(UUID.nameUUIDFromBytes(url.toString().toByteArray(StandardCharsets.UTF_8)))
        profile.setTextures(profile.textures.also { it.setSkin(url) })
        meta.setOwnerProfile(profile)
    }

    private fun decodeSkinUrl(base64: String): String? = runCatching {
        val decoded = String(Base64.getDecoder().decode(base64), StandardCharsets.UTF_8)
        textureUrlPattern.find(decoded)?.groupValues?.getOrNull(1)
    }.getOrNull()

    companion object {
        private const val FIXED_ITEM_BASE_DIAMETER = 0.5
        private const val VISUAL_ROLE = "visual"
        const val HITBOX_ROLE = "hitbox"
    }
}
