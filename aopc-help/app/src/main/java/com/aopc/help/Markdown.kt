package com.aopc.help

/*
 * The guide's own Markdown reader.
 *
 * The articles are plain Markdown files in the APK's assets, and this is the whole
 * reader: no library, no dependency, nothing fetched. It knows the six constructs the
 * articles use -- a heading, a paragraph, a bullet list, a numbered list, a fenced
 * code block and a note -- and the four runs inside a line: bold, italic, code, plain
 * text.
 *
 * It is a small reader on purpose. A general Markdown parser is a large dependency
 * that would have to be fetched and pinned, and the guide is written by this tree's
 * own hand: the reader and the writer live in the same repository, so a construct the
 * reader does not know is a construct nobody writes.
 *
 * The parser never throws. An article that is malformed loses the malformed part and
 * keeps the rest, because a guide that shows half a page is more useful than a guide
 * that shows an error.
 */

/** One block of an article. */
sealed interface Block {
    /** A heading. Level 2 is the article's own sections, level 3 the sub-sections. */
    data class Heading(val level: Int, val text: String) : Block

    data class Paragraph(val text: String) : Block

    data class Bullets(val items: List<String>) : Block

    data class Numbered(val items: List<String>) : Block

    /** A fenced code block: the text between the fences, verbatim. */
    data class Code(val text: String) : Block

    /** A callout: a line that starts with a quote mark. */
    data class Note(val text: String) : Block
}

/** One run inside a line of text. */
sealed interface Inline {
    data class Text(val text: String) : Inline

    data class Bold(val text: String) : Inline

    data class Italic(val text: String) : Inline

    data class Code(val text: String) : Inline
}

object Markdown {

    /**
     * A numbered item: a number, a dot, and something after it.
     *
     * The pattern is written without escapes on purpose: a backslash inside a string
     * is a thing that has to survive the trip from here to the file, and this one does
     * not need it.
     */
    private val NUMBERED = Regex("^[0-9]+[.] .*")

    /**
     * Whether a line starts a block of its own, or continues the one above it.
     *
     * A wrapped list item is the writer's line that went over the margin: it is
     * still the item above it, and the reader joins it back.
     */
    private fun startsBlock(line: String): Boolean =
        line.startsWith(FENCE) ||
            line.startsWith("### ") ||
            line.startsWith("## ") ||
            line.startsWith("> ") ||
            line.startsWith("- ") ||
            NUMBERED.matches(line)

    /** The blocks of one article. */
    fun parse(source: String): List<Block> {
        // String.lines() splits on every line ending the file can have, which is one
        // less escape than writing the split by hand.
        val lines = source.lines()
        val blocks = mutableListOf<Block>()
        val paragraph = StringBuilder()
        var i = 0

        fun flushParagraph() {
            val text = paragraph.toString().trim()
            if (text.isNotEmpty()) {
                blocks += Block.Paragraph(text)
            }
            paragraph.setLength(0)
        }

        while (i < lines.size) {
            val line = lines[i].trim()
            when {
                line.startsWith(FENCE) -> {
                    flushParagraph()
                    val code = StringBuilder()
                    i++
                    while (i < lines.size && !lines[i].trim().startsWith(FENCE)) {
                        code.appendLine(lines[i])
                        i++
                    }
                    // The closing fence, if the article has one.
                    if (i < lines.size) {
                        i++
                    }
                    blocks += Block.Code(code.toString().trimEnd())
                }

                line.startsWith("### ") -> {
                    flushParagraph()
                    blocks += Block.Heading(3, line.removePrefix("### ").trim())
                    i++
                }

                line.startsWith("## ") -> {
                    flushParagraph()
                    blocks += Block.Heading(2, line.removePrefix("## ").trim())
                    i++
                }

                line.startsWith("> ") -> {
                    flushParagraph()
                    val note = StringBuilder()
                    while (i < lines.size && lines[i].trim().startsWith("> ")) {
                        if (note.isNotEmpty()) {
                            note.append(' ')
                        }
                        note.append(lines[i].trim().removePrefix("> ").trim())
                        i++
                    }
                    blocks += Block.Note(note.toString())
                }

                line.startsWith("- ") -> {
                    flushParagraph()
                    val items = mutableListOf<String>()
                    while (i < lines.size) {
                        val trimmed = lines[i].trim()
                        if (trimmed.startsWith("- ")) {
                            items += trimmed.removePrefix("- ").trim()
                            i++
                        } else if (items.isNotEmpty() && trimmed.isNotEmpty() && !startsBlock(trimmed)) {
                            // A line that is not a block of its own continues the item
                            // above it: the writer wrapped it, and the reader joins it
                            // back. Without this a wrapped bullet is a bullet and a
                            // stray paragraph, and the page reads as two thoughts.
                            items[items.lastIndex] = items.last() + " " + trimmed
                            i++
                        } else {
                            break
                        }
                    }
                    blocks += Block.Bullets(items)
                }

                NUMBERED.matches(line) -> {
                    flushParagraph()
                    val items = mutableListOf<String>()
                    while (i < lines.size) {
                        val trimmed = lines[i].trim()
                        if (NUMBERED.matches(trimmed)) {
                            items += trimmed.substringAfter(". ").trim()
                            i++
                        } else if (items.isNotEmpty() && trimmed.isNotEmpty() && !startsBlock(trimmed)) {
                            // The same rule as a bullet: a wrapped item is one item.
                            items[items.lastIndex] = items.last() + " " + trimmed
                            i++
                        } else {
                            break
                        }
                    }
                    blocks += Block.Numbered(items)
                }

                line.isEmpty() -> {
                    flushParagraph()
                    i++
                }

                else -> {
                    // A paragraph: the lines of it are joined with a space, because a
                    // source file wraps at whatever width the author had.
                    if (paragraph.isNotEmpty()) {
                        paragraph.append(' ')
                    }
                    paragraph.append(line)
                    i++
                }
            }
        }
        flushParagraph()
        return blocks
    }

    /** The runs of one line of text. */
    fun inline(text: String): List<Inline> {
        val runs = mutableListOf<Inline>()
        val plain = StringBuilder()
        var i = 0

        fun flushPlain() {
            if (plain.isNotEmpty()) {
                runs += Inline.Text(plain.toString())
                plain.setLength(0)
            }
        }

        while (i < text.length) {
            val c = text[i]
            if (c == '*' && i + 1 < text.length && text[i + 1] == '*') {
                val end = text.indexOf("**", i + 2)
                if (end > 0) {
                    flushPlain()
                    runs += Inline.Bold(text.substring(i + 2, end))
                    i = end + 2
                    continue
                }
            }
            // An italic run is one star on each side. The bold run above is
            // checked first, so two stars are bold and one star is italic.
            if (c == '*') {
                val end = text.indexOf('*', i + 1)
                if (end > i + 1) {
                    flushPlain()
                    runs += Inline.Italic(text.substring(i + 1, end))
                    i = end + 1
                    continue
                }
            }
            if (c == TICK) {
                val end = text.indexOf(TICK, i + 1)
                if (end > 0) {
                    flushPlain()
                    runs += Inline.Code(text.substring(i + 1, end))
                    i = end + 1
                    continue
                }
            }
            plain.append(c)
            i++
        }
        flushPlain()
        return runs
    }

    /**
     * The tick of an inline code run, and the fence of a code block.
     *
     * They are built from the character rather than written out: a backtick inside a
     * Kotlin string is legal but it is also a character that has to survive every
     * step between the editor and the file, and the character number is the one form
     * of it that cannot be mangled on the way.
     */
    private const val TICK = 96.toChar()
    private val FENCE = TICK.toString().repeat(3)
}
