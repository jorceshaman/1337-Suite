package com.danielsapps.suite1337.core.documents.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownKnowledgeBaseEngineTest {

    @Test
    fun `parses YAML frontmatter title tags aliases and inline tags while skipping headings and code`() {
        val md = """
            ---
            title: "Project Atlas"
            tags: [architecture, knowledge-base]
            aliases:
              - Atlas Hub
              - Main Spec
            ---
            # NotATag Heading
            Summary with #android and #kotlin/compose tags.
            Ignore inline `#not_a_tag` and URL https://example.com/#fragment.
            ```kotlin
            val code = "#inside_fence"
            ```
            Also see #final-tag.
        """.trimIndent()

        val meta = MarkdownKnowledgeBaseEngine.parseFrontmatterAndTags(md)
        assertEquals("Project Atlas", meta.frontmatter.title)
        assertEquals(listOf("architecture", "knowledge-base"), meta.frontmatter.tags)
        assertEquals(listOf("Atlas Hub", "Main Spec"), meta.frontmatter.aliases)
        assertEquals(listOf("android", "kotlin/compose", "final-tag"), meta.inlineTags)
        assertEquals(
            listOf("architecture", "knowledge-base", "android", "kotlin/compose", "final-tag"),
            meta.allTags
        )
    }

    @Test
    fun `extracts wikilinks with alias and heading while ignoring fenced and inline code`() {
        val md = """
            See [[Design Notes]] and [[Roadmap#Q4|Fourth Quarter]].
            Ignore `[[InlineCode]]` and ![[embedded_image.png]].
            ```md
            [[FencedNote]]
            ```
            Final link to [[Atlas Hub#Overview|Atlas]].
        """.trimIndent()

        val links = MarkdownKnowledgeBaseEngine.extractWikiLinks(md)
        assertEquals(3, links.size)
        assertEquals("Design Notes", links[0].targetNote)
        assertNull(links[0].headingAnchor)
        assertEquals("Design Notes", links[0].displayAlias)
        assertEquals(1, links[0].lineNumber)

        assertEquals("Roadmap", links[1].targetNote)
        assertEquals("Q4", links[1].headingAnchor)
        assertEquals("Fourth Quarter", links[1].displayAlias)

        assertEquals("Atlas Hub", links[2].targetNote)
        assertEquals("Overview", links[2].headingAnchor)
        assertEquals("Atlas", links[2].displayAlias)
    }

    @Test
    fun `builds folder wiki graph resolving paths stems titles aliases and incoming backlinks`() {
        val notes = listOf(
            MarkdownNoteInput(
                id = "/vault/atlas.md",
                path = "/vault/atlas.md",
                fileName = "atlas.md",
                content = "---\ntitle: Project Atlas\naliases: [Atlas Hub]\n---\nWelcome home."
            ),
            MarkdownNoteInput(
                id = "/vault/notes/daily.md",
                path = "/vault/notes/daily.md",
                fileName = "daily.md",
                content = "Line one\nLinked to [[atlas]] here.\nAnd via alias [[Atlas Hub#Goals|Goals]]."
            ),
            MarkdownNoteInput(
                id = "/vault/sub/plan.md",
                path = "/vault/sub/plan.md",
                fileName = "plan.md",
                content = "Cross-ref [[Project Atlas]] and [[missing-note]]."
            )
        )

        val graph = MarkdownWikiGraphIndex.buildFromNotes(notes)
        assertEquals("/vault/atlas.md", graph.resolveWikiLink("atlas")?.id)
        assertEquals("/vault/atlas.md", graph.resolveWikiLink("Atlas Hub")?.id)
        assertEquals("/vault/atlas.md", graph.resolveWikiLink("Project Atlas")?.id)
        assertEquals("/vault/notes/daily.md", graph.resolveWikiLink("notes/daily")?.id)
        assertNull(graph.resolveWikiLink("nonexistent"))

        val backlinks = graph.backlinksFor("/vault/atlas.md")
        assertEquals(3, backlinks.size)
        val first = backlinks.first { it.sourcePath.endsWith("daily.md") }
        assertNotNull(first)
        assertEquals(2, first.lineNumber)
        assertTrue(first.contextSnippet.contains("[[atlas]]"))
    }

    @Test
    fun `toggles task checkbox preserving indentation list marker and CRLF endings`() {
        val lf = "Header\n  - [ ] First task\n    * [x] Done task\n1. [ ] Numbered\n"
        val toggled1 = MarkdownKnowledgeBaseEngine.toggleTaskCheckboxAtLine(lf, 1)
        assertEquals("Header\n  - [x] First task\n    * [x] Done task\n1. [ ] Numbered\n", toggled1)
        val toggled2 = MarkdownKnowledgeBaseEngine.toggleTaskCheckboxAtLine(toggled1, 2)
        assertEquals("Header\n  - [x] First task\n    * [ ] Done task\n1. [ ] Numbered\n", toggled2)

        val crlf = "- [ ] Alpha\r\n- [x] Beta\r\n"
        val toggledCrlf = MarkdownKnowledgeBaseEngine.toggleTaskCheckboxAtLine(crlf, 0)
        assertEquals("- [x] Alpha\r\n- [x] Beta\r\n", toggledCrlf)
        // Non-task line stays untouched
        assertEquals(lf, MarkdownKnowledgeBaseEngine.toggleTaskCheckboxAtLine(lf, 0))
    }
}
