package dev.thaumiel.catcompanion.core.render

import dev.thaumiel.catcompanion.core.TestContent
import dev.thaumiel.catcompanion.core.content.CatColors
import dev.thaumiel.catcompanion.core.content.Pose
import dev.thaumiel.catcompanion.core.content.Size
import dev.thaumiel.catcompanion.core.render.cat.CatImage
import dev.thaumiel.catcompanion.core.render.cat.PlacedAcc
import java.io.File
import kotlin.test.Test

/**
 * Writes build/cat-preview.html (every breed in every pose and size, plus
 * each accessory on a tabby) and build/cat-preview.txt (plain characters),
 * for looking at the art. `-PpreviewCats=tabby,calico` limits the breeds.
 */
class CatPreviewTest {
    private val reg = TestContent.registry

    private fun html(img: CatImage, out: StringBuilder) {
        out.append("<pre>")
        for (y in 0 until img.h) {
            for (x in 0 until img.w) {
                val i = y * img.w + x
                val ch = img.chars[i]
                if (ch == ' ') { out.append(' '); continue }
                val s = img.styles[i]
                val rgb = s.rgb ?: when (s.role) { Role.Dim -> dev.thaumiel.catcompanion.core.content.Rgb(0x80, 0x80, 0x88); Role.Base -> dev.thaumiel.catcompanion.core.content.Rgb(0xd8, 0xd8, 0xdc); else -> CatColors.DEFAULT_BODY }
                val esc = when (ch) { '<' -> "&lt;"; '>' -> "&gt;"; '&' -> "&amp;"; else -> ch.toString() }
                val op = if (s.dim) ";opacity:.55" else ""
                out.append("<span style=\"color:#%02x%02x%02x%s%s\">%s</span>".format(rgb.r, rgb.g, rgb.b, if (s.bold) ";font-weight:bold" else "", op, esc))
            }
            out.append('\n')
        }
        out.append("</pre>")
    }

    @Test fun writePreview() {
        val only = System.getProperty("cc.preview.cats")?.split(',')?.map { it.trim() }?.toSet()
        val cats = reg.cats.filter { only == null || it.meta.id in only }
        val out = StringBuilder()
        val txt = StringBuilder()
        out.append("<!DOCTYPE html><html><head><meta charset=utf-8><style>")
        out.append("body{background:#101012;color:#ccc;font-family:sans-serif}pre{font:15px/17.7px monospace;letter-spacing:0;margin:4px}")
        out.append(".row{display:flex;flex-wrap:wrap;align-items:flex-end;gap:12px}h3{margin:14px 4px 2px}")
        out.append("</style></head><body>")
        for (cat in cats) {
            out.append("<h3>${cat.meta.name}</h3><div class=row>")
            for (pose in Pose.entries) {
                val t = if (pose == Pose.Yawn) 1.0 else 0.0
                val c = catCanvas(cat.look, poseSpec(pose, t, t), Size.Large)
                html(paintLook(c, cat.look, t, Fx.Rgb), out)
                txt.append("== ${cat.meta.id} $pose\n").append(FineLayer(0, 0, paintLook(c, cat.look, t, Fx.Rgb))).append('\n')
                if (pose == Pose.Sit) {
                    txt.append("-- mask\n")
                    for (y in 0 until c.h) txt.append(String(CharArray(c.w) { x -> c.reg[c.idx(x, y)].let { ch -> if (ch == ' ') '.' else ch } })).append("   ").append((0 until c.w).joinToString("") { x -> c.group[c.idx(x, y)].toString().last().toString() }).append('\n')
                }
            }
            html(paintLook(catCanvas(cat.variant, poseSpec(Pose.Sit, 0.0), Size.Large), cat.variant, 0.0, Fx.Rgb), out)
            for (size in listOf(Size.Medium, Size.Small)) html(paintLook(catCanvas(cat.look, poseSpec(Pose.Sit, 0.0), size), cat.look, 0.0, Fx.Rgb), out)
            for (f in 1..3) html(paintLook(catCanvas(cat.look, poseSpec(Pose.Tail, f / 6.0), Size.Large, mirrored = f == 3), cat.look, 0.0, Fx.Rgb), out)
            out.append("</div>")
        }
        val tabby = reg.cat("tabby")!!.look
        out.append("<h3>Accessories</h3><div class=row>")
        for (a in reg.accessories) {
            val fine = a.fine ?: continue
            val acc = listOf(PlacedAcc(fine, a.slot.key, a.layer == dev.thaumiel.catcompanion.core.content.Layer.Behind))
            html(paintLook(catCanvas(tabby, poseSpec(Pose.Sit, 0.0), Size.Large, accs = acc), tabby, 0.0, Fx.Rgb), out)
            html(paintLook(catCanvas(tabby, poseSpec(Pose.Sit, 0.0), Size.Small, accs = acc), tabby, 0.0, Fx.Rgb), out)
            val c = catCanvas(tabby, poseSpec(Pose.Sit, 0.0), Size.Large, accs = acc)
            txt.append("== accessory ${a.meta.id}\n")
            for (y in 0 until c.h) txt.append(String(CharArray(c.w) { x -> val i = c.idx(x, y); if (c.acc[i] != null) c.reg[i].uppercaseChar() else if (c.reg[i] == ' ') ' ' else if (c.reg[i] in "eknc") c.reg[i] else '.' }).trimEnd()).append('\n')
        }
        out.append("</div><h3>Camos</h3><div class=row>")
        for (camo in reg.camos.take(12)) {
            val look = reg.cat("tabby")!!.camoLooks(camo.id)!!.first
            html(paintLook(catCanvas(look, poseSpec(Pose.Sit, 0.0), Size.Medium), look, 0.0, Fx.Rgb), out)
        }
        out.append("</div></body></html>")
        File("build").mkdirs()
        File("build/cat-preview.html").writeText(out.toString())
        File("build/cat-preview.txt").writeText(txt.toString())
    }
}
