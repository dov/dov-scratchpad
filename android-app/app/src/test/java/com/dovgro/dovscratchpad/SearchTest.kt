package com.dovgro.dovscratchpad

import com.dovgro.dovscratchpad.data.Item
import com.dovgro.dovscratchpad.data.matches
import com.dovgro.dovscratchpad.data.queryWords
import org.junit.Assert.*
import org.junit.Test

class SearchTest {
    private fun text(t: String) = Item(id = "i", kind = "text", text = t, createdAt = 0)
    private fun file(n: String, caption: String? = null) = Item(id = "i", kind = "file", name = n, text = caption, createdAt = 0)
    private fun hit(i: Item, q: String) = i.matches(queryWords(q))

    @Test fun emptyQueryMatchesEverything() {
        assertTrue(hit(text("a"), ""))
        assertTrue(hit(text("a"), "   "))
    }

    @Test fun caseInsensitiveSubstring() {
        assertTrue(hit(text("Hello World"), "hello"))
        assertTrue(hit(text("Hello World"), "LO WOR"))
        assertFalse(hit(text("Hello World"), "bye"))
    }

    @Test fun everyWordMustMatchInAnyOrder() {
        assertTrue(hit(text("Hello World"), "world hello"))
        assertFalse(hit(text("Hello World"), "hello cat"))
    }

    @Test fun searchesFileNamesAndCaptions() {
        assertTrue(hit(file("Vacation-Cat.png"), "vacation"))
        assertTrue(hit(file("a.png", "my holiday"), "holiday png"))
        assertFalse(hit(file("a.png"), "xyz"))
    }

    @Test fun ignoresAccentsAndNiqqud() {
        assertTrue(hit(text("Café au lait"), "cafe"))
        assertTrue(hit(text("שָׁלוֹם עולם"), "שלום"))
        assertTrue(hit(text("שלום עולם"), "שָׁלוֹם"))
    }

    @Test fun finalLettersAreNotConflated() {
        assertFalse(hit(text("שלום"), "שלומ"))
    }
}
