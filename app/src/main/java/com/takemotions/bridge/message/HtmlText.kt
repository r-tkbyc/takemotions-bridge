package com.takemotions.bridge.message

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.NodeTraversor
import org.jsoup.select.NodeVisitor

/**
 * HTML mail → plain text for a 26-column monochrome display: keep the words and the line
 * structure (paragraphs, line breaks, list items), drop everything visual (styles, images,
 * hidden pre-header text, tracking pixels). Link targets are dropped; their text stays.
 */
object HtmlText {

    private val BLOCK = setOf(
        "p", "div", "section", "article", "header", "footer", "main", "aside", "nav",
        "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "pre", "center", "address",
        "table", "tbody", "thead", "tfoot", "tr", "ul", "ol", "dl", "dt", "dd", "figure",
    )
    private val PARAGRAPH = setOf("p", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "table")

    fun toText(html: String): String {
        val doc = Jsoup.parse(html)
        doc.select("script, style, head, title, noscript, template, img, svg").remove()
        // Pre-header text and other tricks marketing mails hide from view.
        doc.allElements
            .filter { el ->
                el.hasAttr("hidden") ||
                    el.attr("style").filterNot { it.isWhitespace() }.contains("display:none", ignoreCase = true)
            }
            .forEach { it.remove() }

        val out = StringBuilder()
        val body = doc.body()
        NodeTraversor.traverse(object : NodeVisitor {
            override fun head(node: Node, depth: Int) {
                when (node) {
                    is TextNode -> appendWords(out, node.text())
                    is Element -> when (val tag = node.normalName()) {
                        "br" -> out.append('\n')
                        "li" -> {
                            newline(out)
                            out.append("・")
                        }
                        "td", "th" -> if (out.isNotEmpty() && !out.endsWith("\n")) out.append(' ')
                        "hr" -> {
                            newline(out)
                            out.append("────────\n")
                        }
                        else -> if (tag in BLOCK) newline(out)
                    }
                }
            }

            override fun tail(node: Node, depth: Int) {
                if (node !is Element) return
                val tag = node.normalName()
                if (tag in PARAGRAPH) blankLine(out)
                else if (tag in BLOCK || tag == "li") newline(out)
            }
        }, body)
        return MailParser.tidy(out.toString())
    }

    private fun appendWords(out: StringBuilder, raw: String) {
        val text = raw.replace(' ', ' ')
        if (text.isBlank()) {
            if (out.isNotEmpty() && !out.last().isWhitespace()) out.append(' ')
            return
        }
        // At the start of a line, drop the leading space the whitespace collapse left behind.
        if (out.isEmpty() || out.endsWith("\n")) out.append(text.trimStart()) else out.append(text)
    }

    private fun newline(out: StringBuilder) {
        while (out.endsWith(" ")) out.setLength(out.length - 1)
        if (out.isNotEmpty() && !out.endsWith("\n")) out.append('\n')
    }

    private fun blankLine(out: StringBuilder) {
        newline(out)
        if (out.isNotEmpty() && !out.endsWith("\n\n")) out.append('\n')
    }
}
