package com.aopc.help

/*
 * The guide's Markdown reader, on the host.
 *
 * The reader is the app's only real logic and it is a parser: a construct it does
 * not know renders as the markup the writer wrote. It had that bug once already --
 * the whole article came out as one paragraph -- and nothing in the tree would have
 * said so.
 *
 * It has no Android in it at all: no imports, no framework, no Compose. So it runs
 * on the host JVM, the way the Games Manager's model tests run. The runner is
 * tools/test-help-markdown.sh.
 */

import org.junit.Assert.assertEquals
import org.junit.Test

/** The end of a line, written as a character so the file carries no escape. */
private const val NL = 10.toChar()

/** The tick of an inline code run. */
private val TICK = 96.toChar()

/** The fence of a code block. */
private val FENCE = TICK.toString().repeat(3)

/** An article, the way a file's lines are. */
private fun article(vararg lines: String): String = lines.joinToString(NL.toString())

class MarkdownTest {

    @Test
    fun aHeadingIsItsOwnBlock() {
        val blocks = Markdown.parse(article("## A section", "### A sub-section"))
        assertEquals(2, blocks.size)
        assertEquals(Block.Heading(2, "A section"), blocks[0])
        assertEquals(Block.Heading(3, "A sub-section"), blocks[1])
    }

    @Test
    fun aParagraphIsTheLinesOfIt() {
        val blocks = Markdown.parse(article("one line", "the next line"))
        assertEquals(1, blocks.size)
        assertEquals(Block.Paragraph("one line the next line"), blocks[0])
    }

    @Test
    fun aBulletListIsItsOwnBlock() {
        val blocks = Markdown.parse(article("- first", "- second"))
        assertEquals(Block.Bullets(listOf("first", "second")), blocks[0])
    }

    @Test
    fun aNumberedListIsItsOwnBlock() {
        val blocks = Markdown.parse(article("1. first", "2. second"))
        assertEquals(Block.Numbered(listOf("first", "second")), blocks[0])
    }

    @Test
    fun aWrappedBulletIsOneItem() {
        val blocks = Markdown.parse(article("- first part", "  the rest of it", "- second"))
        assertEquals(Block.Bullets(listOf("first part the rest of it", "second")), blocks[0])
    }

    @Test
    fun aWrappedNumberedItemIsOneItem() {
        val blocks = Markdown.parse(article("1. first part", "   the rest of it", "2. second"))
        assertEquals(Block.Numbered(listOf("first part the rest of it", "second")), blocks[0])
    }

    @Test
    fun aCodeBlockKeepsItsLinesAndItsMarkup() {
        val blocks = Markdown.parse(article(FENCE, "- not a bullet", FENCE))
        assertEquals(Block.Code("- not a bullet"), blocks[0])
    }

    @Test
    fun aNoteIsItsOwnBlock() {
        val blocks = Markdown.parse(article("> one", "> two"))
        assertEquals(Block.Note("one two"), blocks[0])
    }

    @Test
    fun anEmptyArticleHasNoBlocks() {
        assertEquals(0, Markdown.parse("").size)
    }

    @Test
    fun aBoldRunIsItsOwnRun() {
        val runs = Markdown.inline("a **b** c")
        assertEquals(listOf(Inline.Text("a "), Inline.Bold("b"), Inline.Text(" c")), runs)
    }

    @Test
    fun anItalicRunIsItsOwnRun() {
        val runs = Markdown.inline("a *b* c")
        assertEquals(listOf(Inline.Text("a "), Inline.Italic("b"), Inline.Text(" c")), runs)
    }

    @Test
    fun twoStarsAreBoldAndNotItalic() {
        val runs = Markdown.inline("**b**")
        assertEquals(listOf(Inline.Bold("b")), runs)
    }

    @Test
    fun aCodeRunIsItsOwnRun() {
        val runs = Markdown.inline("a " + TICK + "b" + TICK + " c")
        assertEquals(listOf(Inline.Text("a "), Inline.Code("b"), Inline.Text(" c")), runs)
    }

    @Test
    fun anUnclosedStarIsPlainText() {
        val runs = Markdown.inline("2 * 3")
        assertEquals(listOf(Inline.Text("2 * 3")), runs)
    }
}
