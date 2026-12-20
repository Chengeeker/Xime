package com.kingzcheung.xime.rime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * [RimeConfigHelper.isBrokenBuildArtifact] 单测：部署产物半成品检测。
 *
 * librime 的 prism/table 产物文件头（偏移 0）是 Metadata.format 字符串：
 * "Rime::Prism/4.0" / "Rime::Table/4.0"。部署进行中进程被杀会留下空文件或
 * 截断文件——这类产物 mtime 比源新，librime 增量维护会跳过重编，导致该方案
 * 查询永远零命中。
 */
class BuildArtifactIntegrityTest {

    private fun newDir(): File =
        File(System.getProperty("java.io.tmpdir"), "build-artifact-test-${System.nanoTime()}")
            .apply { mkdirs() }

    private fun write(dir: File, name: String, content: ByteArray): File =
        File(dir, name).apply { writeBytes(content) }

    private val prismMagic = "Rime::Prism/".toByteArray(Charsets.US_ASCII)
    private val tableMagic = "Rime::Table/".toByteArray(Charsets.US_ASCII)

    @Test
    fun `合法 prism 头不是损坏`() {
        val dir = newDir()
        val file = write(dir, "t9_pinyin.prism.bin", prismMagic + "4.0".toByteArray() + ByteArray(100))
        assertFalse(RimeConfigHelper.isBrokenBuildArtifact(file))
        dir.deleteRecursively()
    }

    @Test
    fun `合法 table 头不是损坏`() {
        val dir = newDir()
        val file = write(dir, "pinyin_simp.table.bin", tableMagic + "4.0".toByteArray() + ByteArray(100))
        assertFalse(RimeConfigHelper.isBrokenBuildArtifact(file))
        dir.deleteRecursively()
    }

    @Test
    fun `magic 错乱判损坏`() {
        val dir = newDir()
        val file = write(dir, "t9_pinyin.prism.bin", "GARBAGE-GARBAGE".toByteArray() + ByteArray(50))
        assertTrue(RimeConfigHelper.isBrokenBuildArtifact(file))
        dir.deleteRecursively()
    }

    @Test
    fun `空文件判损坏`() {
        val dir = newDir()
        val file = write(dir, "pinyin_simp.table.bin", ByteArray(0))
        assertTrue(RimeConfigHelper.isBrokenBuildArtifact(file))
        dir.deleteRecursively()
    }

    @Test
    fun `截断文件短于magic长度判损坏`() {
        val dir = newDir()
        val file = write(dir, "t9_pinyin.prism.bin", prismMagic.copyOf(5))
        assertTrue(RimeConfigHelper.isBrokenBuildArtifact(file))
        dir.deleteRecursively()
    }

    @Test
    fun `未知产物类型不做magic判定`() {
        val dir = newDir()
        val file = write(dir, "wubi86.reverse.bin", "whatever".toByteArray())
        assertFalse(RimeConfigHelper.isBrokenBuildArtifact(file))
        dir.deleteRecursively()
    }

    @Test
    fun `文件不存在判损坏`() {
        val dir = newDir()
        assertTrue(RimeConfigHelper.isBrokenBuildArtifact(File(dir, "missing.prism.bin")))
        dir.deleteRecursively()
    }

    // ---- missingCompiledSchemas：部署成功但方案未编译的如实校验 ----

    @Test
    fun `缺少产物的启用方案会被列出`() {
        val rimeDir = newDir()
        val buildDir = newDir()
        write(buildDir, "pinyin_simp.schema.yaml", "x".toByteArray())
        // t9_pinyin 只有源码、没有 build 产物（用户反馈的场景）
        write(rimeDir, "t9_pinyin.schema.yaml", "schema:\n  schema_id: t9_pinyin\n".toByteArray())
        assertEquals(
            listOf("t9_pinyin"),
            RimeConfigHelper.missingCompiledSchemas(
                enabled = listOf("pinyin_simp", "t9_pinyin"),
                buildDir = buildDir,
            ),
        )
        rimeDir.deleteRecursively()
        buildDir.deleteRecursively()
    }

    @Test
    fun `prism 或 schema_yaml 任一产物存在即算已编译`() {
        val buildDir = newDir()
        write(buildDir, "pinyin_simp.prism.bin", "x".toByteArray())
        write(buildDir, "t9_pinyin.schema.yaml", "x".toByteArray())
        assertTrue(
            RimeConfigHelper.missingCompiledSchemas(
                enabled = listOf("pinyin_simp", "t9_pinyin"),
                buildDir = buildDir,
            ).isEmpty()
        )
        buildDir.deleteRecursively()
    }

    @Test
    fun frostInvalidationOnlyTouchesGeneratedFilesForTheReplacedSchema() {
        val dir = newDir()
        val id = "rime_frost_mixed_flypy"
        val build = File(dir, "build").apply { mkdirs() }
        try {
            val config = write(build, "$id.schema.yaml", "old".toByteArray())
            val prism = write(build, "$id.prism.bin", prismMagic)
            val preserved = listOf(
                write(build, "rime_frost.table.bin", tableMagic),
                write(build, "rime_frost.prism.bin", prismMagic),
                write(dir, "$id.custom.yaml", "patch: {}".toByteArray()),
                write(dir, "rime_frost.userdb", "test".toByteArray()),
            )
            RimeConfigHelper.invalidateFrostBuild(dir, "lua/rime_frost_calculator.lua")
            RimeConfigHelper.invalidateFrostBuild(dir, "../$id.schema.yaml")
            assertTrue(config.isFile && prism.isFile)
            RimeConfigHelper.invalidateFrostBuild(dir, "$id.schema.yaml")
            RimeConfigHelper.invalidateFrostBuild(dir, "$id.schema.yaml")
            assertFalse(config.exists() || prism.exists())
            assertTrue(preserved.all { it.isFile })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun missingFrostSchemaPrismOrSharedTableNeedsMaintenanceButCustomNamesAreAllowed() {
        val dir = newDir()
        val id = "rime_frost_mixed_flypy"
        fun missing() = RimeConfigHelper.missingCompiledSchemas(listOf(id), dir, builtin = true)
        try {
            val table = write(dir, "rime_frost.table.bin", tableMagic)
            val prism = write(dir, "$id.prism.bin", prismMagic)
            assertEquals(listOf(id), missing())
            val schema = write(dir, "$id.schema.yaml", "translator:\n  dictionary: rime_frost\n  prism: $id\n".toByteArray())
            assertTrue(missing().isEmpty())
            assertTrue(prism.delete())
            assertEquals(listOf(id), missing())
            assertTrue(RimeConfigHelper.missingCompiledSchemas(listOf(id), dir, builtin = false).isEmpty())
            schema.writeText("translator:\n  dictionary: rime_frost\n  prism: \"custom_flypy\"\n")
            write(dir, "custom_flypy.prism.bin", prismMagic)
            assertTrue(missing().isEmpty())
            assertTrue(table.delete())
            assertEquals(listOf(id), missing())
        } finally {
            dir.deleteRecursively()
        }
    }
}
