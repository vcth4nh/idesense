package com.github.vcth4nh.idesense.util

import com.github.vcth4nh.idesense.tools.models.StructureNode

/**
 * Renders a tree of [StructureNode]s as a 2-space-indented text tree.
 *
 * Per-line format: `<modifiers...> <name>[ <signature>] (line N)[ [children cut]]`.
 * Empty fields are silently omitted; the order is preserved for readability.
 */
object TreeFormatter {

    /**
     * The end of the line of a node whose children the node limit cut, some or all of them (#150).
     * The first line, the file name, gets it when the limit cut the top level.
     */
    const val CHILDREN_CUT_MARK = "[children cut]"

    fun format(nodes: List<StructureNode>, fileName: String, topLevelCut: Boolean = false): String {
        val lines = mutableListOf<String>()
        lines.add(if (topLevelCut) "$fileName $CHILDREN_CUT_MARK" else fileName)
        lines.add("")
        nodes.forEach { formatNode(it, indent = 0, output = lines) }
        return lines.joinToString("\n")
    }

    private fun formatNode(node: StructureNode, indent: Int, output: MutableList<String>) {
        val indentStr = "  ".repeat(indent)
        val parts = mutableListOf<String>()
        parts.addAll(node.modifiers)
        parts.add(node.name)
        node.signature?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
        val mark = if (node.childrenCut) " $CHILDREN_CUT_MARK" else ""
        output.add("$indentStr${parts.joinToString(" ")} (line ${node.line})$mark")
        node.children.forEach { formatNode(it, indent + 1, output) }
    }
}
