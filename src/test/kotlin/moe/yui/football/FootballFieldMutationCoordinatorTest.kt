package moe.yui.football

import org.junit.jupiter.api.io.TempDir
import org.bukkit.configuration.file.YamlConfiguration
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FootballFieldMutationCoordinatorTest {
    @Test
    fun `runtime reconciliation cannot be overtaken by a later field commit`(@TempDir dir: Path) {
        val repository = FootballFieldRepository(dir.toFile())
        val firstReconcileEntered = CountDownLatch(1)
        val releaseFirstReconcile = CountDownLatch(1)
        val secondFinished = CountDownLatch(1)
        val reconciled = Collections.synchronizedList(mutableListOf<FootballField?>())
        val coordinator = FootballFieldMutationCoordinator(repository) { _, current ->
            reconciled += current
            if (current?.effects?.saturation == true && !current.buffs.blockBreakProtection) {
                firstReconcileEntered.countDown()
                assertTrue(releaseFirstReconcile.await(5, TimeUnit.SECONDS))
            }
        }
        val field = FootballModelsTest.field()
        coordinator.create(field).getOrThrow()

        val first = thread(start = true, name = "football-field-first-commit") {
            coordinator.update(field.id) {
                it.toggle(FootballEffect.SATURATION)
            }.getOrThrow()
        }
        assertTrue(firstReconcileEntered.await(5, TimeUnit.SECONDS))
        val second = thread(start = true, name = "football-field-second-commit") {
            coordinator.update(field.id) {
                it.toggle(FootballFieldBuff.BLOCK_BREAK_PROTECTION)
            }.getOrThrow()
            secondFinished.countDown()
        }

        assertFalse(secondFinished.await(150, TimeUnit.MILLISECONDS))
        releaseFirstReconcile.countDown()
        first.join(5_000)
        second.join(5_000)

        assertFalse(first.isAlive)
        assertFalse(second.isAlive)
        assertEquals(repository.get(field.id), reconciled.last())
        assertTrue(reconciled.last()!!.effects.saturation)
        assertTrue(reconciled.last()!!.buffs.blockBreakProtection)
    }

    @Test
    fun `archive reconciliation observes absence and later stale update fails`(@TempDir dir: Path) {
        val repository = FootballFieldRepository(dir.toFile())
        val reconciled = mutableListOf<FootballField?>()
        val coordinator = FootballFieldMutationCoordinator(repository) { _, current -> reconciled += current }
        val field = FootballModelsTest.field()
        coordinator.create(field).getOrThrow()

        coordinator.archive(field.id).getOrThrow()
        val staleUpdate = coordinator.update(field.id) {
            it.toggle(FootballFieldBuff.BLOCK_BREAK_PROTECTION)
        }

        assertNull(reconciled.last())
        assertTrue(staleUpdate.isFailure)
        assertNull(repository.get(field.id))
    }

    @Test
    fun `disable and archive is one serialized operation and stores a disabled file`(@TempDir dir: Path) {
        val repository = FootballFieldRepository(dir.toFile())
        val reconciled = mutableListOf<FootballField?>()
        val coordinator = FootballFieldMutationCoordinator(repository) { _, current -> reconciled += current }
        val field = FootballModelsTest.field().copy(enabled = true)
        coordinator.create(field).getOrThrow()

        val archived = coordinator.disableAndArchive(field.id).getOrThrow()

        assertNull(repository.get(field.id))
        assertFalse(YamlConfiguration.loadConfiguration(archived).getBoolean("enabled", true))
        assertFalse(reconciled[reconciled.lastIndex - 1]!!.enabled)
        assertNull(reconciled.last())
    }

    @Test
    fun `archive failure leaves the field durably disabled`(@TempDir dir: Path) {
        val repository = FootballFieldRepository(dir.toFile())
        val reconciled = mutableListOf<FootballField?>()
        val coordinator = FootballFieldMutationCoordinator(repository) { _, current -> reconciled += current }
        val field = FootballModelsTest.field().copy(enabled = true)
        coordinator.create(field).getOrThrow()
        val archive = dir.resolve("fields/archive")
        Files.deleteIfExists(archive)
        Files.writeString(archive, "not-a-directory")

        val result = coordinator.disableAndArchive(field.id)

        assertTrue(result.isFailure)
        assertFalse(repository.get(field.id)!!.enabled)
        assertFalse(YamlConfiguration.loadConfiguration(
            dir.resolve("fields/main.yml").toFile()
        ).getBoolean("enabled", true))
        assertEquals(listOf<FootballField?>(field, field.copy(enabled = false)), reconciled)
    }

    @Test
    fun `reconcile failure is contained after a durable commit and invokes recovery hook`(@TempDir dir: Path) {
        val repository = FootballFieldRepository(dir.toFile())
        val failures = mutableListOf<Pair<FootballFieldId, Throwable>>()
        val coordinator = FootballFieldMutationCoordinator(
            repository,
            reconcile = { _, _ -> error("runtime-sync-failed") },
            onReconcileFailure = { id, failure -> failures += id to failure }
        )
        val field = FootballModelsTest.field()

        val result = coordinator.create(field)

        assertTrue(result.isSuccess)
        assertEquals(field, repository.get(field.id))
        assertEquals(field.id, failures.single().first)
        assertEquals("runtime-sync-failed", failures.single().second.message)
    }
}
