package com.moonreader.app.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.isSpecified
import coil3.compose.AsyncImage
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import kotlin.math.roundToInt

// =====================================================================================
//  CSS (work skins)
// =====================================================================================

/** The subset of CSS MoonReader understands. Null = "not set". */
data class CssStyle(
    val color: Color? = null,
    val background: Color? = null,
    val sizeRel: Float? = null,      // multiply the inherited size (%, em, larger, smaller)
    val sizeAbs: Float? = null,      // absolute, relative to the normal text size (px, pt, keywords)
    val bold: Boolean? = null,
    val italic: Boolean? = null,
    val underline: Boolean? = null,
    val strike: Boolean? = null,
    val align: TextAlign? = null,
    val family: FontFamily? = null,
    val hidden: Boolean? = null,
    val transform: Int? = null,      // 0 none, 1 uppercase, 2 lowercase
) {
    fun merge(o: CssStyle) = CssStyle(
        o.color ?: color, o.background ?: background, o.sizeRel ?: sizeRel, o.sizeAbs ?: sizeAbs,
        o.bold ?: bold, o.italic ?: italic, o.underline ?: underline, o.strike ?: strike,
        o.align ?: align, o.family ?: family, o.hidden ?: hidden, o.transform ?: transform,
    )
}

object Css {
    private val NAMED = mapOf(
        "black" to 0x000000, "white" to 0xFFFFFF, "red" to 0xFF0000, "green" to 0x008000, "blue" to 0x0000FF,
        "yellow" to 0xFFFF00, "orange" to 0xFFA500, "purple" to 0x800080, "pink" to 0xFFC0CB, "gray" to 0x808080,
        "grey" to 0x808080, "silver" to 0xC0C0C0, "maroon" to 0x800000, "navy" to 0x000080, "teal" to 0x008080,
        "olive" to 0x808000, "lime" to 0x00FF00, "aqua" to 0x00FFFF, "cyan" to 0x00FFFF, "fuchsia" to 0xFF00FF,
        "magenta" to 0xFF00FF, "brown" to 0xA52A2A, "gold" to 0xFFD700, "indigo" to 0x4B0082, "violet" to 0xEE82EE,
        "crimson" to 0xDC143C, "darkred" to 0x8B0000, "darkblue" to 0x00008B, "darkgreen" to 0x006400,
        "darkgray" to 0xA9A9A9, "darkgrey" to 0xA9A9A9, "lightgray" to 0xD3D3D3, "lightgrey" to 0xD3D3D3,
        "dimgray" to 0x696969, "dimgrey" to 0x696969, "darkslategray" to 0x2F4F4F, "slategray" to 0x708090,
        "lightblue" to 0xADD8E6, "skyblue" to 0x87CEEB, "deepskyblue" to 0x00BFFF, "dodgerblue" to 0x1E90FF,
        "royalblue" to 0x4169E1, "steelblue" to 0x4682B4, "cornflowerblue" to 0x6495ED, "midnightblue" to 0x191970,
        "darkslateblue" to 0x483D8B, "slateblue" to 0x6A5ACD, "mediumpurple" to 0x9370DB, "darkviolet" to 0x9400D3,
        "darkorchid" to 0x9932CC, "orchid" to 0xDA70D6, "plum" to 0xDDA0DD, "lavender" to 0xE6E6FA,
        "hotpink" to 0xFF69B4, "deeppink" to 0xFF1493, "lightpink" to 0xFFB6C1, "salmon" to 0xFA8072,
        "coral" to 0xFF7F50, "tomato" to 0xFF6347, "orangered" to 0xFF4500, "darkorange" to 0xFF8C00,
        "firebrick" to 0xB22222, "indianred" to 0xCD5C5C, "chocolate" to 0xD2691E, "sienna" to 0xA0522D,
        "saddlebrown" to 0x8B4513, "tan" to 0xD2B48C, "beige" to 0xF5F5DC, "wheat" to 0xF5DEB3, "khaki" to 0xF0E68C,
        "darkkhaki" to 0xBDB76B, "goldenrod" to 0xDAA520, "darkgoldenrod" to 0xB8860B, "seagreen" to 0x2E8B57,
        "forestgreen" to 0x228B22, "limegreen" to 0x32CD32, "lightgreen" to 0x90EE90, "olivedrab" to 0x6B8E23,
        "darkolivegreen" to 0x556B2F, "mediumseagreen" to 0x3CB371, "springgreen" to 0x00FF7F,
        "turquoise" to 0x40E0D0, "darkturquoise" to 0x00CED1, "darkcyan" to 0x008B8B, "cadetblue" to 0x5F9EA0,
        "aquamarine" to 0x7FFFD4, "mintcream" to 0xF5FFFA, "ivory" to 0xFFFFF0, "snow" to 0xFFFAFA,
        "whitesmoke" to 0xF5F5F5, "gainsboro" to 0xDCDCDC, "linen" to 0xFAF0E6, "mistyrose" to 0xFFE4E1,
        "rebeccapurple" to 0x663399, "darkmagenta" to 0x8B008B, "mediumvioletred" to 0xC71585, "palevioletred" to 0xDB7093,
    )

    fun color(raw: String): Color? {
        val v = raw.trim().lowercase().removeSuffix("!important").trim()
        return try {
            when {
                v.startsWith("#") -> {
                    val h = v.drop(1)
                    when (h.length) {
                        3 -> Color(0xFF000000 or (h.map { "$it$it" }.joinToString("").toLong(16)))
                        4 -> Color((h.take(3).map { "$it$it" }.joinToString("").toLong(16)) or ("${h[3]}${h[3]}".toLong(16) shl 24))
                        6 -> Color(0xFF000000 or h.toLong(16))
                        8 -> Color((h.take(6).toLong(16)) or (h.takeLast(2).toLong(16) shl 24))
                        else -> null
                    }
                }
                v.startsWith("rgb") -> {
                    val n = v.substringAfter('(').substringBefore(')').split(',', ' ', '/').filter { it.isNotBlank() }
                    fun ch(s: String) = if (s.endsWith("%")) (s.dropLast(1).toFloat() * 2.55f).roundToInt() else s.toFloat().roundToInt()
                    val a = n.getOrNull(3)?.let { if (it.endsWith("%")) it.dropLast(1).toFloat() / 100 else it.toFloat() } ?: 1f
                    Color(ch(n[0]).coerceIn(0, 255), ch(n[1]).coerceIn(0, 255), ch(n[2]).coerceIn(0, 255), (a * 255).roundToInt().coerceIn(0, 255))
                }
                v.startsWith("hsl") -> {
                    val n = v.substringAfter('(').substringBefore(')').split(',', ' ', '/').filter { it.isNotBlank() }
                    val h = n[0].removeSuffix("deg").toFloat()
                    val s = n[1].removeSuffix("%").toFloat() / 100
                    val l = n[2].removeSuffix("%").toFloat() / 100
                    val a = n.getOrNull(3)?.let { if (it.endsWith("%")) it.dropLast(1).toFloat() / 100 else it.toFloat() } ?: 1f
                    Color.hsl(((h % 360) + 360) % 360, s.coerceIn(0f, 1f), l.coerceIn(0f, 1f), a.coerceIn(0f, 1f))
                }
                v == "transparent" -> Color.Transparent
                else -> NAMED[v]?.let { Color(0xFF000000 or it.toLong()) }
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun size(raw: String): Pair<Float?, Float?> {
        val v = raw.trim().lowercase().removeSuffix("!important").trim()
        fun num(suffix: String) = v.removeSuffix(suffix).trim().toFloatOrNull()
        return when {
            v.endsWith("%") -> num("%")?.let { it / 100f } to null
            v.endsWith("rem") -> null to num("rem")
            v.endsWith("em") -> num("em") to null
            v.endsWith("px") -> null to num("px")?.let { it / 16f }
            v.endsWith("pt") -> null to num("pt")?.let { it * 4f / 3f / 16f }
            v == "xx-small" -> null to 0.6f
            v == "x-small" -> null to 0.75f
            v == "small" -> null to 0.89f
            v == "medium" -> null to 1f
            v == "large" -> null to 1.2f
            v == "x-large" -> null to 1.5f
            v == "xx-large" || v == "xxx-large" -> null to 2f
            v == "smaller" -> 0.83f to null
            v == "larger" -> 1.2f to null
            else -> null to null
        }
    }

    private fun align(v: String): TextAlign? = when (v.trim().lowercase().removeSuffix("!important").trim()) {
        "center" -> TextAlign.Center
        "right", "end" -> TextAlign.End
        "left", "start" -> TextAlign.Start
        "justify" -> TextAlign.Justify
        else -> null
    }

    /** Parses "prop: value; prop: value" declarations. */
    fun declarations(block: String): CssStyle {
        var st = CssStyle()
        for (decl in block.split(';')) {
            val prop = decl.substringBefore(':', "").trim().lowercase()
            val value = decl.substringAfter(':', "").trim()
            if (prop.isEmpty() || value.isEmpty()) continue
            val lv = value.lowercase()
            st = when (prop) {
                "color" -> st.copy(color = color(value))
                "background-color" -> st.copy(background = color(value))
                "background" -> color(value.split(' ').firstOrNull().orEmpty())?.let { st.copy(background = it) } ?: st
                "font-size" -> size(value).let { (r, a) -> st.copy(sizeRel = r, sizeAbs = a) }
                "font-weight" -> st.copy(bold = lv.startsWith("bold") || (lv.toIntOrNull() ?: 400) >= 600)
                "font-style" -> st.copy(italic = lv.startsWith("italic") || lv.startsWith("oblique"))
                "text-decoration", "text-decoration-line" -> st.copy(
                    underline = lv.contains("underline"), strike = lv.contains("line-through"),
                )
                "text-align" -> st.copy(align = align(value))
                "font-family" -> st.copy(
                    family = when {
                        lv.contains("mono") || lv.contains("courier") || lv.contains("consolas") -> FontFamily.Monospace
                        lv.contains("cursive") || lv.contains("comic") || lv.contains("script") -> FontFamily.Cursive
                        lv.contains("sans") || lv.contains("arial") || lv.contains("helvetica") || lv.contains("verdana") -> FontFamily.SansSerif
                        lv.contains("serif") || lv.contains("times") || lv.contains("georgia") -> FontFamily.Serif
                        else -> null
                    },
                )
                "display" -> if (lv.startsWith("none")) st.copy(hidden = true) else st
                "visibility" -> if (lv.startsWith("hidden")) st.copy(hidden = true) else st
                "text-transform" -> st.copy(transform = when { lv.startsWith("upper") -> 1; lv.startsWith("lower") -> 2; else -> 0 })
                else -> st
            }
        }
        return st
    }
}

/** A creator's work skin, reduced to rules MoonReader can apply (class / tag / id selectors). */
class WorkSkin private constructor(private val rules: List<Pair<Sel, CssStyle>>) {
    private data class Sel(val tag: String?, val classes: Set<String>, val id: String?)

    fun styleFor(el: Element): CssStyle? {
        if (rules.isEmpty()) return null
        val tag = el.tagName().lowercase()
        val classes = el.classNames()
        val id = el.id()
        var out: CssStyle? = null
        for ((sel, st) in rules) {
            if (sel.tag != null && sel.tag != tag) continue
            if (sel.id != null && sel.id != id) continue
            if (!classes.containsAll(sel.classes)) continue
            out = (out ?: CssStyle()).merge(st)
        }
        return out
    }

    companion object {
        val EMPTY = WorkSkin(emptyList())
        private val TAG_RE = Regex("^[a-zA-Z][a-zA-Z0-9]*")
        private val CLASS_RE = Regex("\\.([\\w-]+)")
        private val ID_RE = Regex("#([\\w-]+)")

        fun parse(css: String): WorkSkin {
            if (css.isBlank()) return EMPTY
            val clean = css.replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
            val rules = mutableListOf<Pair<Sel, CssStyle>>()
            for (chunk in clean.split('}')) {
                val selectors = chunk.substringBefore('{', "").trim()
                val body = chunk.substringAfter('{', "")
                if (selectors.isEmpty() || body.isBlank() || selectors.startsWith("@")) continue
                val style = Css.declarations(body)
                for (raw in selectors.split(',')) {
                    // the element the rule applies to is the last compound selector
                    val last = raw.trim().split(Regex("[\\s>+~]+")).lastOrNull()?.trim().orEmpty()
                    if (last.isEmpty() || last.contains(':') || last.contains('[') || last == "*") continue
                    val tag = TAG_RE.find(last)?.value?.lowercase()
                    val classes = CLASS_RE.findAll(last).map { it.groupValues[1] }.toSet()
                    val id = ID_RE.find(last)?.groupValues?.get(1)
                    if (id == "workskin" && tag == null && classes.isEmpty()) continue
                    rules += Sel(tag, classes, id) to style
                }
            }
            return WorkSkin(rules)
        }
    }
}

// =====================================================================================
//  HTML → blocks
// =====================================================================================

sealed interface RichBlock {
    data class Text(
        val text: AnnotatedString,
        val align: TextAlign,
        val sizeFactor: Float,
        val indent: Int,
        val quote: Boolean,
        val mono: Boolean,
    ) : RichBlock

    data class Image(val src: String, val alt: String, val widthPx: Int?) : RichBlock
    data object Rule : RichBlock
}

class RichOptions(
    val skin: WorkSkin,
    val linkColor: Color,
    val useColors: Boolean,
    val onLink: (String) -> Unit,
)

object HtmlRenderer {
    /** Text can be made smaller/larger by the work, but only within these bounds. */
    const val MIN_SIZE = 0.7f
    const val MAX_SIZE = 1.8f

    private val BLOCK = setOf(
        "p", "div", "center", "blockquote", "h1", "h2", "h3", "h4", "h5", "h6", "ul", "ol", "li", "dl", "dt", "dd",
        "pre", "table", "tr", "thead", "tbody", "tfoot", "caption", "address", "section", "article", "aside",
        "header", "footer", "figure", "figcaption", "details", "summary", "main", "nav",
    )
    private val HEADING_SIZE = mapOf("h1" to 1.6f, "h2" to 1.4f, "h3" to 1.25f, "h4" to 1.1f, "h5" to 1f, "h6" to 0.9f)
    private val FONT_SIZES = listOf(0.63f, 0.82f, 1f, 1.13f, 1.5f, 2f, 3f)

    private data class Ctx(
        val bold: Boolean = false,
        val italic: Boolean = false,
        val underline: Boolean = false,
        val strike: Boolean = false,
        val color: Color? = null,
        val background: Color? = null,
        val size: Float = 1f,
        val align: TextAlign = TextAlign.Start,
        val indent: Int = 0,
        val quote: Boolean = false,
        val mono: Boolean = false,
        val family: FontFamily? = null,
        val shift: BaselineShift? = null,
        val link: String? = null,
        val transform: Int = 0,
        val pre: Boolean = false,
    )

    fun render(html: String, opt: RichOptions): List<RichBlock> {
        val body = Jsoup.parseBodyFragment(html).body()
        return Walker(opt).apply { children(body, Ctx()) ; flush() }.out
    }

    private fun absolute(href: String) = when {
        href.startsWith("//") -> "https:$href"
        href.startsWith("/") -> "https://archiveofourown.org$href"
        else -> href
    }

    private class Walker(val opt: RichOptions) {
        val out = mutableListOf<RichBlock>()
        private var b = AnnotatedString.Builder()
        private var started = false
        private var pCtx = Ctx()
        private var lastC: Char? = null

        fun flush() {
            if (started) {
                val s = b.toAnnotatedString()
                var start = 0
                var end = s.length
                while (start < end && s[start].isWhitespace()) start++
                while (end > start && s[end - 1].isWhitespace()) end--
                if (end > start) {
                    out += RichBlock.Text(s.subSequence(start, end), pCtx.align, pCtx.size, pCtx.indent, pCtx.quote, pCtx.mono)
                }
            }
            b = AnnotatedString.Builder()
            started = false
            lastC = null
        }

        private fun append(raw: String, ctx: Ctx) {
            var t = when (ctx.transform) { 1 -> raw.uppercase(); 2 -> raw.lowercase(); else -> raw }
            if (!started) {
                if (!ctx.pre && t.isBlank()) return
                started = true
                pCtx = ctx
            }
            if (!ctx.pre) {
                val lc = lastC
                if (t.startsWith(" ") && (lc == null || lc == ' ' || lc == '\n')) t = t.trimStart(' ')
                if (t.isEmpty()) return
            }
            val rel = ctx.size / pCtx.size
            val style = SpanStyle(
                fontWeight = if (ctx.bold) FontWeight.Bold else null,
                fontStyle = if (ctx.italic) FontStyle.Italic else null,
                textDecoration = when {
                    ctx.underline && ctx.strike -> TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
                    ctx.underline -> TextDecoration.Underline
                    ctx.strike -> TextDecoration.LineThrough
                    else -> null
                },
                color = if (opt.useColors) ctx.color ?: Color.Unspecified else Color.Unspecified,
                background = if (opt.useColors) ctx.background ?: Color.Unspecified else Color.Unspecified,
                fontSize = if (rel in 0.98f..1.02f) androidx.compose.ui.unit.TextUnit.Unspecified else rel.em,
                baselineShift = ctx.shift,
                fontFamily = if (ctx.mono) FontFamily.Monospace else ctx.family,
            )
            lastC = t.last()
            val link = ctx.link
            if (link != null) {
                val ann = LinkAnnotation.Clickable(
                    tag = link,
                    styles = TextLinkStyles(SpanStyle(color = opt.linkColor, textDecoration = TextDecoration.Underline)),
                    linkInteractionListener = { opt.onLink(link) },
                )
                b.withLink(ann) { withStyle(style) { append(t) } }
            } else {
                b.withStyle(style) { append(t) }
            }
        }

        private fun applyCss(ctx: Ctx, st: CssStyle?): Ctx {
            if (st == null) return ctx
            var size = ctx.size
            st.sizeAbs?.let { size = it }
            st.sizeRel?.let { size *= it }
            return ctx.copy(
                bold = st.bold ?: ctx.bold,
                italic = st.italic ?: ctx.italic,
                underline = st.underline ?: ctx.underline,
                strike = st.strike ?: ctx.strike,
                color = st.color ?: ctx.color,
                background = st.background ?: ctx.background,
                size = size.coerceIn(MIN_SIZE, MAX_SIZE),
                align = st.align ?: ctx.align,
                family = st.family ?: ctx.family,
                transform = st.transform ?: ctx.transform,
            )
        }

        private fun derive(el: Element, tag: String, p: Ctx): Ctx? {
            var c = when (tag) {
                "b", "strong" -> p.copy(bold = true)
                "i", "em", "cite", "dfn", "var", "address" -> p.copy(italic = true)
                "u", "ins" -> p.copy(underline = true)
                "s", "strike", "del" -> p.copy(strike = true)
                "code", "tt", "kbd", "samp" -> p.copy(mono = true)
                "pre" -> p.copy(mono = true, pre = true)
                "sup" -> p.copy(shift = BaselineShift.Superscript, size = (p.size * 0.8f).coerceAtLeast(MIN_SIZE))
                "sub" -> p.copy(shift = BaselineShift.Subscript, size = (p.size * 0.8f).coerceAtLeast(MIN_SIZE))
                "small" -> p.copy(size = (p.size * 0.85f).coerceAtLeast(MIN_SIZE))
                "big" -> p.copy(size = (p.size * 1.2f).coerceAtMost(MAX_SIZE))
                "center" -> p.copy(align = TextAlign.Center)
                "blockquote" -> p.copy(quote = true, indent = p.indent + 1)
                "ul", "ol", "dd" -> p.copy(indent = p.indent + 1)
                "th", "dt", "summary", "caption" -> p.copy(bold = true)
                "a" -> el.attr("href").takeIf { it.isNotBlank() }?.let { p.copy(link = absolute(it)) } ?: p
                "font" -> {
                    var c2 = p
                    Css.color(el.attr("color"))?.let { c2 = c2.copy(color = it) }
                    el.attr("size").trim().takeIf { it.isNotEmpty() }?.let { s ->
                        val n = when {
                            s.startsWith("+") -> 3 + (s.drop(1).toIntOrNull() ?: 0)
                            s.startsWith("-") -> 3 - (s.drop(1).toIntOrNull() ?: 0)
                            else -> s.toIntOrNull() ?: 3
                        }.coerceIn(1, 7)
                        c2 = c2.copy(size = FONT_SIZES[n - 1].coerceIn(MIN_SIZE, MAX_SIZE))
                    }
                    c2
                }
                else -> HEADING_SIZE[tag]?.let { p.copy(bold = true, size = it.coerceIn(MIN_SIZE, MAX_SIZE)) } ?: p
            }
            // legacy align attribute (AO3 keeps it), then the work skin, then inline style
            el.attr("align").takeIf { it.isNotBlank() }?.let { a ->
                c = c.copy(align = when (a.lowercase()) { "center" -> TextAlign.Center; "right" -> TextAlign.End; "justify" -> TextAlign.Justify; else -> TextAlign.Start })
            }
            val skin = opt.skin.styleFor(el)
            val inline = el.attr("style").takeIf { it.isNotBlank() }?.let { Css.declarations(it) }
            val merged = when {
                skin != null && inline != null -> skin.merge(inline)
                else -> skin ?: inline
            }
            if (merged?.hidden == true) return null
            return applyCss(c, merged)
        }

        fun children(el: Element, ctx: Ctx) {
            for (n in el.childNodes()) node(n, ctx)
        }

        private fun node(n: Node, ctx: Ctx) {
            when (n) {
                is TextNode -> {
                    val text = if (ctx.pre) n.wholeText else n.wholeText.replace(Regex("\\s+"), " ")
                    if (text.isNotEmpty()) append(text, ctx)
                }
                is Element -> element(n, ctx)
            }
        }

        private fun element(el: Element, parent: Ctx) {
            val tag = el.tagName().lowercase()
            if (tag == "script" || tag == "style") return
            val ctx = derive(el, tag, parent) ?: return
            when (tag) {
                "br" -> {
                    if (!started) { started = true; pCtx = ctx }
                    b.append("\n")
                    lastC = '\n'
                }
                "hr" -> { flush(); out += RichBlock.Rule }
                "img" -> {
                    val src = el.attr("src")
                    if (src.isNotBlank()) {
                        flush()
                        out += RichBlock.Image(src, el.attr("alt"), el.attr("width").filter(Char::isDigit).toIntOrNull())
                    }
                }
                "li" -> {
                    flush()
                    val list = el.parent()
                    val prefix = if (list?.tagName()?.lowercase() == "ol") {
                        val start = list.attr("start").toIntOrNull() ?: 1
                        "${start + el.elementSiblingIndex()}. "
                    } else "• "
                    append(prefix, ctx)
                    children(el, ctx)
                    flush()
                }
                "td", "th" -> { children(el, ctx); append("   ", ctx) }
                in BLOCK -> { flush(); children(el, ctx); flush() }
                else -> children(el, ctx)
            }
        }
    }
}

// =====================================================================================
//  Composables
// =====================================================================================

/**
 * Renders one AO3 paragraph block. [baseStyle] carries the reader's font, size, colour and
 * line spacing; the work's own formatting is layered on top.
 */
@Composable
fun RichBlockView(
    block: RichBlock,
    baseStyle: TextStyle,
    paragraphSpacing: Dp,
    imageModel: suspend (String) -> Any?,
    modifier: Modifier = Modifier,
) {
    when (block) {
        is RichBlock.Rule -> HorizontalDivider(modifier.padding(vertical = paragraphSpacing), color = baseStyle.color.copy(alpha = 0.4f))
        is RichBlock.Image -> {
            val model by produceState<Any?>(null, block.src) { value = imageModel(block.src) }
            Box(modifier.fillMaxWidth().padding(bottom = paragraphSpacing), contentAlignment = Alignment.Center) {
                val small = block.widthPx != null && block.widthPx < 160
                AsyncImage(
                    model = model,
                    contentDescription = block.alt.ifBlank { null },
                    contentScale = if (small) ContentScale.Fit else ContentScale.FillWidth,
                    modifier = if (small) Modifier.width(block.widthPx!!.dp) else Modifier.fillMaxWidth().heightIn(min = 24.dp),
                )
            }
        }
        is RichBlock.Text -> {
            val f = block.sizeFactor
            val style = baseStyle.copy(
                textAlign = block.align,
                fontSize = baseStyle.fontSize * f,
                lineHeight = if (baseStyle.lineHeight.isSpecified) baseStyle.lineHeight * f else baseStyle.lineHeight,
                fontFamily = if (block.mono) FontFamily.Monospace else baseStyle.fontFamily,
            )
            val quoteColor = baseStyle.color.copy(alpha = 0.35f)
            var m = modifier.fillMaxWidth().padding(bottom = paragraphSpacing)
            if (block.indent > 0) m = m.padding(start = (block.indent * 14).dp)
            if (block.quote) {
                m = m.drawBehind { drawRect(quoteColor, topLeft = Offset(-8.dp.toPx(), 0f), size = Size(3.dp.toPx(), size.height)) }
            }
            Text(block.text, style = style, modifier = m)
        }
    }
}

/** Maps anchor ids/names (for footnote links like "#fn1") to the paragraph index that holds them. */
fun anchorIndex(paragraphs: List<String>): Map<String, Int> {
    val re = Regex("""(?:id|name)\s*=\s*["']([^"']+)["']""")
    val out = HashMap<String, Int>()
    paragraphs.forEachIndexed { i, p -> re.findAll(p).forEach { out.putIfAbsent(it.groupValues[1], i) } }
    return out
}
