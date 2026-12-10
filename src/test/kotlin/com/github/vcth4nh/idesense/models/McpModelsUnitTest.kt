package com.github.vcth4nh.idesense.models

import com.github.vcth4nh.idesense.server.models.*
import junit.framework.TestCase
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

class McpModelsUnitTest : TestCase() {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    // ContentBlock serialization tests

    fun testTextContentBlockSerialization() {
        val textBlock = ContentBlock.Text("Hello, World!")

        val serialized = json.encodeToString<ContentBlock>(textBlock)
        val deserialized = json.decodeFromString<ContentBlock>(serialized)

        assertTrue("Should deserialize to Text block", deserialized is ContentBlock.Text)
        assertEquals("Hello, World!", (deserialized as ContentBlock.Text).text)
        assertTrue("Serialized should contain type discriminator", serialized.contains("\"type\":\"text\""))
    }

    fun testImageContentBlockSerialization() {
        val imageBlock = ContentBlock.Image("base64data==", "image/png")

        val serialized = json.encodeToString<ContentBlock>(imageBlock)
        val deserialized = json.decodeFromString<ContentBlock>(serialized)

        assertTrue("Should deserialize to Image block", deserialized is ContentBlock.Image)
        val image = deserialized as ContentBlock.Image
        assertEquals("base64data==", image.data)
        assertEquals("image/png", image.mimeType)
        assertTrue("Serialized should contain type discriminator", serialized.contains("\"type\":\"image\""))
    }

    fun testContentBlockPolymorphicDeserialization() {
        val textJson = """{"type":"text","text":"test content"}"""
        val imageJson = """{"type":"image","data":"abc123","mimeType":"image/jpeg"}"""

        val textBlock = json.decodeFromString<ContentBlock>(textJson)
        val imageBlock = json.decodeFromString<ContentBlock>(imageJson)

        assertTrue("Text JSON should deserialize to Text", textBlock is ContentBlock.Text)
        assertTrue("Image JSON should deserialize to Image", imageBlock is ContentBlock.Image)
    }

    // ToolCallResult tests

    fun testToolCallResultWithTextContent() {
        val result = ToolCallResult(
            content = listOf(ContentBlock.Text("Result text")),
            isError = false
        )

        val serialized = json.encodeToString(result)
        val deserialized = json.decodeFromString<ToolCallResult>(serialized)

        assertFalse("isError should be false", deserialized.isError)
        assertEquals(1, deserialized.content.size)
        assertTrue(deserialized.content[0] is ContentBlock.Text)
    }

    fun testToolCallResultWithError() {
        val result = ToolCallResult(
            content = listOf(ContentBlock.Text("Error message")),
            isError = true
        )

        val serialized = json.encodeToString(result)
        val deserialized = json.decodeFromString<ToolCallResult>(serialized)

        assertTrue("isError should be true", deserialized.isError)
    }

    fun testToolCallResultWithMultipleContentBlocks() {
        val result = ToolCallResult(
            content = listOf(
                ContentBlock.Text("Text content"),
                ContentBlock.Image("imagedata", "image/png")
            ),
            isError = false
        )

        val serialized = json.encodeToString(result)
        val deserialized = json.decodeFromString<ToolCallResult>(serialized)

        assertEquals(2, deserialized.content.size)
        assertTrue(deserialized.content[0] is ContentBlock.Text)
        assertTrue(deserialized.content[1] is ContentBlock.Image)
    }

    // ToolDefinition tests

    fun testToolDefinitionSerialization() {
        val schema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("file", buildJsonObject { put("type", "string") })
            })
        }

        val definition = ToolDefinition(
            name = "test_tool",
            description = "A test tool",
            inputSchema = schema
        )

        val serialized = json.encodeToString(definition)
        val deserialized = json.decodeFromString<ToolDefinition>(serialized)

        assertEquals("test_tool", deserialized.name)
        assertEquals("A test tool", deserialized.description)
        assertNotNull(deserialized.inputSchema)
    }

    // A tool that is not read-only gets no annotations key, also when the defaults are encoded (#449).
    fun testToolDefinitionHasAnnotationsOnlyForAReadOnlyTool() {
        val schema = buildJsonObject { put("type", "object") }

        val readOnly = json.encodeToString(ToolDefinition("t", "d", schema, ToolAnnotations(readOnlyHint = true)))
        val notReadOnly = json.encodeToString(ToolDefinition("t", "d", schema))

        assertEquals(
            """{"name":"t","description":"d","inputSchema":{"type":"object"},"annotations":{"readOnlyHint":true}}""",
            readOnly
        )
        assertEquals("""{"name":"t","description":"d","inputSchema":{"type":"object"}}""", notReadOnly)
    }

    // ServerInfo tests

    fun testServerInfoSerialization() {
        val info = ServerInfo(
            name = "idesense",
            version = "1.0.0",
            description = "IDE index MCP server"
        )

        val serialized = json.encodeToString(info)
        val deserialized = json.decodeFromString<ServerInfo>(serialized)

        assertEquals("idesense", deserialized.name)
        assertEquals("1.0.0", deserialized.version)
        assertEquals("IDE index MCP server", deserialized.description)
    }

    fun testServerInfoWithoutDescription() {
        val info = ServerInfo(
            name = "test-server",
            version = "0.1.0"
        )

        val serialized = json.encodeToString(info)
        val deserialized = json.decodeFromString<ServerInfo>(serialized)

        assertNull(deserialized.description)
    }

    // ServerCapabilities tests

    fun testServerCapabilitiesDefaults() {
        val capabilities = ServerCapabilities()

        val serialized = json.encodeToString(capabilities)
        val deserialized = json.decodeFromString<ServerCapabilities>(serialized)

        assertNotNull(deserialized.tools)
        assertFalse(deserialized.tools!!.listChanged)
    }

    // InitializeResult tests

    fun testInitializeResultSerialization() {
        val result = InitializeResult(
            protocolVersion = "2025-03-26",
            capabilities = ServerCapabilities(),
            serverInfo = ServerInfo("test", "1.0")
        )

        val serialized = json.encodeToString(result)
        val deserialized = json.decodeFromString<InitializeResult>(serialized)

        assertEquals("2025-03-26", deserialized.protocolVersion)
        assertNotNull(deserialized.capabilities)
        assertEquals("test", deserialized.serverInfo.name)
    }

    // ToolsListResult tests

    fun testToolsListResultSerialization() {
        val schema = buildJsonObject { put("type", "object") }
        val result = ToolsListResult(
            tools = listOf(
                ToolDefinition("tool1", "First tool", schema),
                ToolDefinition("tool2", "Second tool", schema)
            )
        )

        val serialized = json.encodeToString(result)
        val deserialized = json.decodeFromString<ToolsListResult>(serialized)

        assertEquals(2, deserialized.tools.size)
        assertEquals("tool1", deserialized.tools[0].name)
        assertEquals("tool2", deserialized.tools[1].name)
    }

    // ToolCallParams tests

    fun testToolCallParamsSerialization() {
        val params = ToolCallParams(
            name = "ide_find_usages",
            arguments = buildJsonObject {
                put("file", "src/Main.kt")
                put("line", 10)
                put("column", 5)
            }
        )

        val serialized = json.encodeToString(params)
        val deserialized = json.decodeFromString<ToolCallParams>(serialized)

        assertEquals("ide_find_usages", deserialized.name)
        assertNotNull(deserialized.arguments)
    }

    fun testToolCallParamsWithoutArguments() {
        val params = ToolCallParams(name = "ide_index_status")

        val serialized = json.encodeToString(params)
        val deserialized = json.decodeFromString<ToolCallParams>(serialized)

        assertEquals("ide_index_status", deserialized.name)
        assertNull(deserialized.arguments)
    }

    fun testToolCallResultOmitsStructuredContentWhenNull() {
        val result = ToolCallResult(content = listOf(ContentBlock.Text("hi")), isError = false)
        val encoded = json.encodeToString(ToolCallResult.serializer(), result)
        assertFalse("null structuredContent must be omitted", encoded.contains("structuredContent"))
    }

    fun testToolCallResultIncludesStructuredContentWhenPresent() {
        val body = buildJsonObject { put("error", "tool_error"); put("message", "boom") }
        val result = ToolCallResult(
            content = listOf(ContentBlock.Text(body.toString())),
            structuredContent = body,
            isError = true,
        )
        val encoded = json.encodeToString(ToolCallResult.serializer(), result)
        val decoded = json.decodeFromString(ToolCallResult.serializer(), encoded)
        assertEquals("tool_error", decoded.structuredContent!!["error"]!!.jsonPrimitive.content)
    }
}
