package com.github.vcth4nh.idesense.constants

import junit.framework.TestCase

class ConstantsUnitTest : TestCase() {

    // ToolNames tests

    fun testToolNamesNavigationTools() {
        assertEquals("ide_find_usages", ToolNames.FIND_USAGES)
        assertEquals("ide_find_definition", ToolNames.FIND_DEFINITION)
        assertEquals("ide_type_hierarchy", ToolNames.TYPE_HIERARCHY)
        assertEquals("ide_call_hierarchy", ToolNames.CALL_HIERARCHY)
        assertEquals("ide_find_implementations", ToolNames.FIND_IMPLEMENTATIONS)
        assertEquals("ide_find_symbol", ToolNames.FIND_SYMBOL)
        assertEquals("ide_find_super_methods", ToolNames.FIND_SUPER_METHODS)
    }

    fun testToolNamesIntelligenceTools() {
        assertEquals("ide_diagnostics", ToolNames.DIAGNOSTICS)
        assertEquals("ide_explain_symbol", ToolNames.EXPLAIN_SYMBOL)
    }

    fun testToolNamesProjectTools() {
        assertEquals("ide_index_status", ToolNames.INDEX_STATUS)
        assertEquals("ide_install_plugin", ToolNames.INSTALL_PLUGIN)
        assertEquals("ide_restart", ToolNames.RESTART_IDE)
    }

    fun testToolNamesRefactoringTools() {
        assertEquals("ide_refactor_rename", ToolNames.REFACTOR_RENAME)
        assertEquals("ide_move_file", ToolNames.REFACTOR_MOVE)
    }

    fun testToolNamesHaveIdePrefix() {
        ToolNames.ALL.forEach { name ->
            assertTrue("Tool name '$name' should start with 'ide_'", name.startsWith("ide_"))
        }
    }

    fun testToolNamesAllContainsEveryConstant() {
        val expectedNames = listOf(
            ToolNames.FIND_USAGES,
            ToolNames.FIND_DEFINITION,
            ToolNames.TYPE_HIERARCHY,
            ToolNames.CALL_HIERARCHY,
            ToolNames.DATA_FLOW,
            ToolNames.FIND_IMPLEMENTATIONS,
            ToolNames.FIND_SYMBOL,
            ToolNames.FIND_SUPER_METHODS,
            ToolNames.FILE_STRUCTURE,
            ToolNames.FIND_CLASS,
            ToolNames.FIND_FILE,
            ToolNames.SEARCH_TEXT,
            ToolNames.READ_FILE,
            ToolNames.DIAGNOSTICS,
            ToolNames.EXPLAIN_SYMBOL,
            ToolNames.INDEX_STATUS,
            ToolNames.SYNC_FILES,
            ToolNames.INSTALL_PLUGIN,
            ToolNames.RESTART_IDE,
            ToolNames.REFACTOR_RENAME,
            ToolNames.REFACTOR_MOVE
        )

        for (name in expectedNames) {
            assertTrue("ToolNames.ALL should contain '$name'", ToolNames.ALL.contains(name))
        }
        assertEquals("ToolNames.ALL should have exactly ${expectedNames.size} entries",
            expectedNames.size, ToolNames.ALL.size)
    }

    fun testToolNamesAllIsSorted() {
        val sorted = ToolNames.ALL.sorted()
        assertEquals("ToolNames.ALL should be sorted alphabetically", sorted, ToolNames.ALL)
    }

    // JsonRpcMethods tests

    fun testJsonRpcMethodsValues() {
        assertEquals("initialize", JsonRpcMethods.INITIALIZE)
        assertEquals("notifications/initialized", JsonRpcMethods.NOTIFICATIONS_INITIALIZED)
        assertEquals("ping", JsonRpcMethods.PING)
        assertEquals("tools/list", JsonRpcMethods.TOOLS_LIST)
        assertEquals("tools/call", JsonRpcMethods.TOOLS_CALL)
    }

    // ParamNames tests

    fun testParamNamesCommon() {
        assertEquals("project_path", ParamNames.PROJECT_PATH)
        assertEquals("file", ParamNames.FILE)
        assertEquals("line", ParamNames.LINE)
        assertEquals("column", ParamNames.COLUMN)
        assertEquals("name", ParamNames.NAME)
        assertEquals("uri", ParamNames.URI)
        assertEquals("arguments", ParamNames.ARGUMENTS)
    }

    fun testParamNamesRefactoring() {
        assertEquals("destination", ParamNames.DESTINATION)
        assertEquals("newName", ParamNames.NEW_NAME)
        assertEquals("methodName", ParamNames.METHOD_NAME)
        assertEquals("variableName", ParamNames.VARIABLE_NAME)
        assertEquals("startLine", ParamNames.START_LINE)
        assertEquals("endLine", ParamNames.END_LINE)
    }

    fun testParamNamesNavigation() {
        assertEquals("className", ParamNames.CLASS_NAME)
        assertEquals("direction", ParamNames.DIRECTION)
        assertEquals("scope", ParamNames.SCOPE)
    }

    fun testParamNamesSymbolSearch() {
        assertEquals("query", ParamNames.QUERY)
        assertEquals("limit", ParamNames.LIMIT)
    }

    // UsageTypes tests

    fun testUsageTypesValues() {
        assertEquals("METHOD_CALL", UsageTypes.METHOD_CALL)
        assertEquals("REFERENCE", UsageTypes.REFERENCE)
        assertEquals("FIELD_ACCESS", UsageTypes.FIELD_ACCESS)
        assertEquals("IMPORT", UsageTypes.IMPORT)
        assertEquals("PARAMETER", UsageTypes.PARAMETER)
        assertEquals("VARIABLE", UsageTypes.VARIABLE)
        assertEquals("COMMENT", UsageTypes.COMMENT)
    }

    // UsageMatch tests

    fun testUsageMatchValues() {
        assertEquals("BASE", UsageMatch.BASE)
        assertEquals("OVERRIDE", UsageMatch.OVERRIDE)
        assertEquals("DYNAMIC", UsageMatch.DYNAMIC)
    }

    fun testUsageDropValues() {
        assertEquals("GO_FIELD_KEY", UsageDrop.GO_FIELD_KEY)
        assertEquals("PHP_SELF_REFERENCE", UsageDrop.PHP_SELF_REFERENCE)
    }

    // ErrorMessages tests

    fun testErrorMessagesFileErrors() {
        assertTrue(ErrorMessages.DOCUMENT_NOT_FOUND.contains("document"))
        assertTrue(ErrorMessages.DEFINITION_FILE_NOT_FOUND.contains("file"))
    }

    // The text of index_not_ready tells the caller what to do: wait for the end of the indexing.
    fun testIndexNotReadyTellsTheCallerToWaitAndCallAgain() = assertEquals(
        "IDE is in dumb mode, indexes not available. Wait for the end of the indexing " +
            "(ide_index_status shows isDumbMode: false), then call again.",
        ErrorMessages.INDEX_NOT_READY,
    )

    fun testErrorMessagesSymbolErrors() {
        assertTrue(ErrorMessages.SYMBOL_NOT_RESOLVED.contains("symbol"))
        assertTrue(ErrorMessages.NO_NAMED_ELEMENT.contains("element"))
        assertTrue(ErrorMessages.COULD_NOT_RESOLVE_SYMBOL.contains("symbol"))
    }

    fun testErrorMessagesProjectErrors() {
        assertEquals("no_project_open", ErrorMessages.ERROR_NO_PROJECT_OPEN)
        assertEquals("project_not_found", ErrorMessages.ERROR_PROJECT_NOT_FOUND)
        assertEquals("multiple_projects_open", ErrorMessages.ERROR_MULTIPLE_PROJECTS)
    }

    fun testErrorMessagesProjectMessages() {
        assertTrue(ErrorMessages.MSG_NO_PROJECT_OPEN.contains("project"))
        assertTrue(ErrorMessages.MSG_MULTIPLE_PROJECTS.contains("project_path"))
    }

    fun testErrorMessagesJsonRpc() {
        assertTrue(ErrorMessages.PARSE_ERROR.contains("parse") || ErrorMessages.PARSE_ERROR.contains("JSON"))
        assertTrue(ErrorMessages.MISSING_PARAMS.contains("params"))
        assertTrue(ErrorMessages.MISSING_TOOL_NAME.contains("tool"))
        assertTrue(ErrorMessages.MISSING_RESOURCE_URI.contains("URI"))
    }

    fun testNoSymbolReferenceHandlerWithSupportedLanguages() {
        val message = ErrorMessages.noSymbolReferenceHandler("Python", listOf("Java", "Kotlin", "Java"))
        assertTrue(message.contains("Unsupported language for symbol references: Python"))
        assertTrue(message.contains("Use file+line+column instead"))
        assertTrue(message.contains("Currently supported languages: Java, Kotlin"))
    }

    fun testNoSymbolReferenceHandlerWithoutSupportedLanguages() {
        val message = ErrorMessages.noSymbolReferenceHandler("Python", emptyList())
        assertTrue(message.contains("Unsupported language for symbol references: Python"))
        assertTrue(message.contains("No symbol reference handlers are available in this IDE session"))
        assertTrue(message.contains("Use file+line+column instead"))
    }

    // SchemaConstants tests

    fun testSchemaConstantsKeys() {
        assertEquals("type", SchemaConstants.TYPE)
        assertEquals("description", SchemaConstants.DESCRIPTION)
        assertEquals("properties", SchemaConstants.PROPERTIES)
        assertEquals("required", SchemaConstants.REQUIRED)
        assertEquals("items", SchemaConstants.ITEMS)
        assertEquals("enum", SchemaConstants.ENUM)
    }

    fun testSchemaConstantsTypes() {
        assertEquals("object", SchemaConstants.TYPE_OBJECT)
        assertEquals("string", SchemaConstants.TYPE_STRING)
        assertEquals("integer", SchemaConstants.TYPE_INTEGER)
        assertEquals("boolean", SchemaConstants.TYPE_BOOLEAN)
        assertEquals("array", SchemaConstants.TYPE_ARRAY)
    }

    fun testSchemaConstantsDescriptions() {
        assertTrue(SchemaConstants.DESC_PROJECT_PATH.contains("project"))
        assertTrue(SchemaConstants.DESC_FILE.contains("file"))
        assertTrue(SchemaConstants.DESC_LINE.contains("line"))
        assertTrue(SchemaConstants.DESC_COLUMN.contains("column"))
    }
}
