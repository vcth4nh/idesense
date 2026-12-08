package com.github.vcth4nh.idesense.tools.models

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

// data_flow output: the tree of the IDE's "Analyze Data Flow to Here / from Here".
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class DataFlowResult(
    val direction: String,
    // The analysed element: the top row of the Dataflow window.
    val root: DataFlowNode,
    // The rows in the result.
    val nodeCount: Int,
    // True when a row has truncated=true.
    val truncated: Boolean,
    // Omitted from the JSON when null.
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val notes: List<String>? = null,
)

// One row of the Dataflow window. The marks and the children are omitted from the JSON when they
// have the default.
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class DataFlowNode(
    // The host file of the row (also for injected code); line and column are 1-based, and 0 when
    // the usage has no place in a text document.
    val file: String,
    val line: Int,
    val column: Int,
    // The row text of the IDE without the line number.
    val text: String,
    // The bold part of the row: the text of the usage range, to the end of its first line.
    val expression: String,
    // The hover text of the row, when it has one.
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val remark: String? = null,
    // Another row with the same file, line and column holds the children: the first such row in
    // breadth-first order, which can come later in the result.
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val duplicate: Boolean = false,
    // The children of the row are not computed, or only some of them are in the result (a limit,
    // or an exception of the analysis of the row).
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val truncated: Boolean = false,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val children: List<DataFlowNode>? = null,
)
