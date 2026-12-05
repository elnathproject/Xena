package com.ciccarelli.xena

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** values/strings.xml (English) and values-it/strings.xml must have the same keys and placeholders. */
class TranslationTest {
    private val placeholder = Regex("""%(\d+\$)?[sd]""")

    /** key → placeholders, for strings and for each plural quantity. */
    private fun read(path: String): Map<String, List<String>> {
        val f = File(path)
        assertTrue("missing $path (working directory: ${File(".").absolutePath})", f.exists())
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f).documentElement
        val out = mutableMapOf<String, List<String>>()
        val nodes = root.childNodes
        for (i in 0 until nodes.length) {
            val e = nodes.item(i) as? Element ?: continue
            if (e.getAttribute("translatable") == "false") continue
            val name = e.getAttribute("name")
            when (e.tagName) {
                "string" -> out[name] = placeholder.findAll(e.textContent).map { it.value }.toList()
                "plurals" -> {
                    val items = e.getElementsByTagName("item")
                    for (j in 0 until items.length) {
                        val item = items.item(j) as Element
                        out["$name/${item.getAttribute("quantity")}"] =
                            placeholder.findAll(item.textContent).map { it.value }.toList()
                    }
                }
            }
        }
        return out
    }

    @Test
    fun italianMatchesEnglish() {
        val en = read("src/main/res/values/strings.xml")
        val it = read("src/main/res/values-it/strings.xml")
        assertEquals("different keys", en.keys.sorted(), it.keys.sorted())
        for (k in en.keys) assertEquals("different placeholders in $k", en[k], it[k])
    }
}
