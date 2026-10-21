package moe.yui.football

import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FootballFieldRepositoryTest {
    @Test fun `schema one round trip preserves complete field`(@TempDir dir: Path) {
        val repository = FootballFieldRepository(dir.toFile())
        val field = FootballModelsTest.field().copy(
            effects = FootballEffects(true, true, false),
            buffs = FootballFieldBuffs(blockBreakProtection = true)
        )
        assertTrue(repository.create(field).isSuccess)
        val loaded = FootballFieldRepository(dir.toFile()).reload()[field.id]
        assertEquals(field, loaded)
        val text = Files.readString(dir.resolve("fields/main.yml"))
        assertTrue(text.contains("schema-version: 1"))
        assertTrue(text.contains("block-break-protection: true"))
        assertFalse(text.contains("display-name"))
    }

    @Test fun `schema one round trip preserves optional field skin and reset removes it`(@TempDir dir: Path) {
        val repository = FootballFieldRepository(dir.toFile())
        val skin = FootballFieldSkinOverride(
            UUID.fromString("00000000-0000-0000-0000-000000000001"),
            "Player_1",
            "https://textures.minecraft.net/texture/abcdef"
        )
        val field = FootballModelsTest.field().copy(ballSkin = skin)
        repository.create(field).getOrThrow()

        val path = dir.resolve("fields/main.yml")
        assertEquals(field, FootballFieldRepository(dir.toFile()).reload()[field.id])
        assertTrue(Files.readString(path).contains("ball-skin:"))

        repository.update(field.id) { it.copy(ballSkin = null) }.getOrThrow()
        assertFalse(Files.readString(path).contains("ball-skin:"))
        assertNull(FootballFieldRepository(dir.toFile()).reload()[field.id]?.ballSkin)
    }

    @Test fun `invalid optional field skin warns and falls back without rejecting field`(@TempDir dir: Path) {
        val repository = FootballFieldRepository(dir.toFile())
        val field = FootballModelsTest.field()
        repository.create(field).getOrThrow()
        val path = dir.resolve("fields/main.yml")
        Files.writeString(
            path,
            Files.readString(path) +
                "ball-skin:\n" +
                "  player-uuid: 00000000-0000-0000-0000-000000000001\n" +
                "  player-name: Player_1\n" +
                "  texture-url: https://example.com/texture/abcdef\n"
        )
        val warnings = mutableListOf<String>()
        val loaded = FootballFieldRepository(dir.toFile(), warnings::add).reload()[field.id]

        assertNotNull(loaded)
        assertNull(loaded.ballSkin)
        assertTrue(warnings.any { it.contains("invalid football field skin override") })
    }

    @Test fun `legacy ready areas are ignored and removed on next save`(@TempDir dir: Path) {
        val repository = FootballFieldRepository(dir.toFile())
        val field = FootballModelsTest.field()
        repository.create(field).getOrThrow()
        val path = dir.resolve("fields/main.yml")
        Files.writeString(path, Files.readString(path) + "ready-areas:\n  red:\n    world: world\n  blue:\n    world: world\n")
        val reloaded = FootballFieldRepository(dir.toFile())
        assertEquals(field, reloaded.reload()[field.id])
        reloaded.update(field.id) { it.copy(enabled = true) }.getOrThrow()
        assertFalse(Files.readString(path).contains("ready-areas:"))
    }

    @Test fun `schema one field without buffs defaults protection off`(@TempDir dir: Path) {
        val repository = FootballFieldRepository(dir.toFile())
        val field = FootballModelsTest.field()
        repository.create(field.copy(buffs = FootballFieldBuffs(blockBreakProtection = true))).getOrThrow()
        val path = dir.resolve("fields/main.yml")
        val legacy = Files.readString(path).lineSequence()
            .filterNot { it.trimStart().startsWith("buffs:") || it.trimStart().startsWith("block-break-protection:") }
            .joinToString("\n", postfix = "\n")
        Files.writeString(path, legacy)

        val loaded = FootballFieldRepository(dir.toFile()).reload()[field.id]
        assertNotNull(loaded)
        assertFalse(loaded.buffs.blockBreakProtection)
        assertEquals(FootballFieldRepository.SCHEMA_VERSION, 1)
    }

    @Test fun `legacy match blocks are ignored and never written back`(@TempDir dir: Path) {
        val repository = FootballFieldRepository(dir.toFile())
        val field = FootballModelsTest.field()
        repository.create(field).getOrThrow()
        val path = dir.resolve("fields/main.yml")
        Files.writeString(path, Files.readString(path) + "match:\n  score: 9\nsettings:\n  match:\n    duration: 60\n")

        val loaded = assertNotNull(FootballFieldRepository(dir.toFile()).reload()[field.id])
        val rewritten = FootballFieldRepository(dir.toFile())
        rewritten.reload()
        rewritten.update(field.id) { loaded.copy(enabled = !loaded.enabled) }.getOrThrow()
        val text = Files.readString(path)
        assertFalse(text.lineSequence().any { it.trim() == "match:" })
        assertFalse(text.contains("score: 9"))
        assertFalse(text.contains("duration: 60"))
    }

    @Test fun `protection off round trip remains off after an enabled value`(@TempDir dir: Path) {
        val repository = FootballFieldRepository(dir.toFile())
        val field = FootballModelsTest.field().copy(
            buffs = FootballFieldBuffs(blockBreakProtection = true)
        )
        repository.create(field).getOrThrow()
        repository.update(field.id) {
            it.copy(buffs = it.buffs.copy(blockBreakProtection = false))
        }.getOrThrow()

        val loaded = FootballFieldRepository(dir.toFile()).reload()[field.id]
        assertNotNull(loaded)
        assertFalse(loaded.buffs.blockBreakProtection)
    }

    @Test fun `invalid update preserves file and memory`(@TempDir dir: Path) {
        val repository = FootballFieldRepository(dir.toFile())
        val field = FootballModelsTest.field()
        repository.create(field).getOrThrow()
        val path = dir.resolve("fields/main.yml")
        val before = Files.readString(path)
        val result = repository.update(field.id) { it.copy(ballSpawn = FootballLocation("world", 999.0, 1.0, 1.0)) }
        assertTrue(result.isFailure)
        assertEquals(field, repository.get(field.id)); assertEquals(before, Files.readString(path))
    }

    @Test fun `unsupported files are skipped and archive moves valid files`(@TempDir dir: Path) {
        val fields = dir.resolve("fields"); Files.createDirectories(fields)
        Files.writeString(fields.resolve("old.yml"), "enabled: true\n")
        val warnings = mutableListOf<String>()
        val repository = FootballFieldRepository(dir.toFile(), warnings::add)
        assertTrue(repository.reload().isEmpty()); assertTrue(warnings.any { it.contains("unsupported-schema") })
        val field = FootballModelsTest.field(); repository.create(field).getOrThrow()
        val archived = repository.archive(field.id).getOrThrow()
        assertTrue(archived.exists()); assertNotNull(archived.parentFile); assertFalse(repository.exists(field.id))
    }

    @Test fun `reload preserves current snapshot when fields directory cannot be listed`(@TempDir dir: Path) {
        val warnings = mutableListOf<String>()
        val repository = FootballFieldRepository(dir.toFile(), warnings::add)
        val field = FootballModelsTest.field()
        repository.create(field).getOrThrow()
        val fields = dir.resolve("fields")
        Files.move(fields, dir.resolve("fields-backup"))
        Files.writeString(fields, "not-a-directory")

        val reloaded = repository.reload()

        assertEquals(field, reloaded[field.id])
        assertTrue(warnings.any { it.contains("Failed to access football fields directory") })
    }

    @Test fun `update after archive cannot recreate a stale gui snapshot`(@TempDir dir: Path) {
        val repository = FootballFieldRepository(dir.toFile())
        val field = FootballModelsTest.field()
        repository.create(field).getOrThrow()
        repository.archive(field.id).getOrThrow()

        val staleUpdate = repository.update(field.id) {
            it.toggle(FootballFieldBuff.BLOCK_BREAK_PROTECTION)
        }

        assertTrue(staleUpdate.isFailure)
        assertFalse(dir.resolve("fields/main.yml").toFile().exists())
        assertFalse(repository.exists(field.id))
    }

    @Test fun `concurrent gui style toggles transform the latest field without lost updates`(@TempDir dir: Path) {
        val repository = FootballFieldRepository(dir.toFile())
        val field = FootballModelsTest.field()
        repository.create(field).getOrThrow()
        val start = CountDownLatch(1)
        val finished = CountDownLatch(2)
        val results = arrayOfNulls<Result<FootballField>>(2)
        val workers = List(2) { index ->
            thread(start = true, name = "football-field-toggle-$index") {
                start.await()
                results[index] = repository.update(field.id) {
                    it.toggle(FootballFieldBuff.BLOCK_BREAK_PROTECTION)
                }
                finished.countDown()
            }
        }

        start.countDown()
        assertTrue(finished.await(5, TimeUnit.SECONDS))
        workers.forEach { it.join(5_000) }

        assertTrue(results.all { it?.isSuccess == true })
        assertFalse(repository.get(field.id)!!.buffs.blockBreakProtection)
    }

    @Test fun `failed atomic replacement removes temporary yaml`(@TempDir dir: Path) {
        val repository = FootballFieldRepository(dir.toFile())
        val field = FootballModelsTest.field()
        repository.create(field).getOrThrow()
        val target = dir.resolve("fields/main.yml")
        Files.delete(target)
        Files.createDirectory(target)

        val result = repository.update(field.id) {
            it.toggle(FootballFieldBuff.BLOCK_BREAK_PROTECTION)
        }

        assertTrue(result.isFailure)
        val fields = target.parent.toFile().listFiles().orEmpty()
        assertTrue(fields.none { it.name.endsWith(".tmp") })
        assertEquals(field, repository.get(field.id))
    }
}
