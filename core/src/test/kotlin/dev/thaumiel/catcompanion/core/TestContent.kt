package dev.thaumiel.catcompanion.core

import dev.thaumiel.catcompanion.core.content.Registry
import java.io.File
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** The built-in content, read from the repo's assets/ folder (Rust: Registry::builtin()). */
object TestContent {
    val assets: File = File(System.getProperty("cc.assets") ?: "../assets")
    val files by lazy { Registry.filesIn(assets) }
    val registry: Registry by lazy { builtin() }
    fun builtin(): Registry = Registry.fromFiles(files)
}

/** A local time, like the Rust tests' `Local.with_ymd_and_hms`. */
fun at(y: Int, m: Int, d: Int, h: Int): OffsetDateTime = ZonedDateTime.of(y, m, d, h, 0, 0, 0, ZoneId.systemDefault()).toOffsetDateTime()
