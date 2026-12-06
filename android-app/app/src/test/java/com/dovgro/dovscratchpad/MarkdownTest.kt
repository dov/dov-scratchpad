package com.dovgro.dovscratchpad

import com.dovgro.dovscratchpad.data.*
import org.junit.Assert.*
import org.junit.Test

class MarkdownTest {
    private fun runs(s: String) = Markdown.inline(s)

    @Test fun plainTextIsOneRun() {
        assertEquals(listOf(Run("hello world")), runs("hello world"))
        assertFalse(Markdown.hasFormatting(Markdown.parse("just text\nmore text")))
    }

    @Test fun inlineStyles() {
        assertEquals(listOf(Run("a "), Run("b", bold = true), Run(" c")), runs("a **b** c"))
        assertEquals(listOf(Run("i", italic = true)), runs("*i*"))
        assertEquals(listOf(Run("i", italic = true)), runs("_i_"))
        assertEquals(listOf(Run("s", strike = true)), runs("~~s~~"))
        assertEquals(listOf(Run("u", underline = true)), runs("++u++"))
        assertEquals(listOf(Run("x", bold = true, italic = true)), runs("**_x_**"))
        assertEquals(listOf(Run("code", code = true)), runs("`code`"))
    }

    @Test fun codeIsLiteral() {
        assertEquals(listOf(Run("**not bold**", code = true)), runs("`**not bold**`"))
    }

    @Test fun unmatchedOrSpacedMarkersStayText() {
        assertEquals(listOf(Run("2 * 3 * 4")), runs("2 * 3 * 4"))
        assertEquals(listOf(Run("**open")), runs("**open"))
        assertEquals(listOf(Run("snake_case_name")), runs("snake_case_name"))
        assertEquals(listOf(Run("a ` b")), runs("a ` b"))
    }

    @Test fun escapes() {
        assertEquals(listOf(Run("*x*")), runs("\\*x\\*"))
    }

    @Test fun linksInPlainAndStyledText() {
        assertEquals(listOf(Run("see "), Run("https://a.b/c", url = "https://a.b/c")), runs("see https://a.b/c"))
        assertEquals(listOf(Run("https://a.b", bold = true, url = "https://a.b")), runs("**https://a.b**"))
    }

    @Test fun blocks() {
        val b = Markdown.parse("# Title\n- one\n* two\n1. first\n2) second\n\ntext")
        assertEquals(Block.Heading(1, listOf(Run("Title"))), b[0])
        assertEquals(Block.Bullet(listOf(Run("one"))), b[1])
        assertEquals(Block.Bullet(listOf(Run("two"))), b[2])
        assertEquals(Block.Numbered(1, listOf(Run("first"))), b[3])
        assertEquals(Block.Numbered(2, listOf(Run("second"))), b[4])
        assertEquals(Block.Para(emptyList()), b[5])
        assertEquals(Block.Para(listOf(Run("text"))), b[6])
    }

    @Test fun headerNeedsASpace() {
        assertEquals(listOf(Block.Para(listOf(Run("#hashtag")))), Markdown.parse("#hashtag"))
        assertEquals(Block.Heading(3, listOf(Run("x"))), Markdown.parse("### x")[0])
        assertTrue(Markdown.parse("####### x")[0] is Block.Para)       // seven #: not a header
    }

    @Test fun boldAtLineStartIsNotAList() {
        assertEquals(listOf(Block.Para(listOf(Run("b", bold = true)))), Markdown.parse("**b**"))
    }

    @Test fun fencedBlocks() {
        assertEquals(listOf(Block.Pre("a\n  **b**\nc")), Markdown.parse("```\na\n  **b**\nc\n```"))
        assertEquals(listOf(Block.Pre("x = 1")), Markdown.parse("```python\nx = 1\n```"))
        assertEquals(listOf(Block.Pre("one line")), Markdown.parse("```one line```"))
        assertEquals(listOf(Block.Pre("open\nended")), Markdown.parse("```\nopen\nended"))      // unclosed: to the end
        val mixed = Markdown.parse("before\n```\ncode\n```\nafter")
        assertEquals(listOf(Block.Para(listOf(Run("before"))), Block.Pre("code"), Block.Para(listOf(Run("after")))), mixed)
    }

    @Test fun html() {
        assertEquals("<h2>T</h2><p>a <strong>b</strong></p><ul><li>x</li><li><em>y</em></li></ul><ol start=\"3\"><li>z</li></ol>",
            Markdown.toHtml(Markdown.parse("## T\na **b**\n- x\n- _y_\n3. z")))
        assertEquals("<pre><code>&lt;b&gt; &amp;</code></pre>", Markdown.toHtml(Markdown.parse("```\n<b> &\n```")))
        assertEquals("<p><del>s</del><u>u</u><code>c</code></p>", Markdown.toHtml(Markdown.parse("~~s~~++u++`c`")))
        assertEquals("<p><a href=\"https://x.y/?a=1&amp;b=2\">https://x.y/?a=1&amp;b=2</a></p>", Markdown.toHtml(Markdown.parse("https://x.y/?a=1&b=2")))
    }

    @Test fun formattingDetection() {
        assertTrue(Markdown.hasFormatting(Markdown.parse("**x**")))
        assertTrue(Markdown.hasFormatting(Markdown.parse("- x")))
        assertTrue(Markdown.hasFormatting(Markdown.parse("see https://a.b")))
    }
}
