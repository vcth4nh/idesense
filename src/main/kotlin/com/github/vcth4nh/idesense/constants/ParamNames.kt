package com.github.vcth4nh.idesense.constants

object ParamNames {
    // Common parameters
    const val PROJECT_PATH = "project_path"
    const val FILE = "file"
    const val LINE = "line"
    const val COLUMN = "column"
    const val NAME = "name"
    const val URI = "uri"
    const val ARGUMENTS = "arguments"

    // Refactoring parameters
    const val DESTINATION = "destination"
    const val NEW_NAME = "newName"
    const val METHOD_NAME = "methodName"
    const val VARIABLE_NAME = "variableName"
    const val START_LINE = "startLine"
    const val END_LINE = "endLine"
    const val START_COLUMN = "startColumn"
    const val END_COLUMN = "endColumn"
    const val TARGET_PACKAGE = "targetPackage"
    const val TARGET_CLASS = "targetClass"
    const val TARGET_DIRECTORY = "targetDirectory"
    const val REPLACE_ALL = "replaceAll"

    // Type hierarchy parameters
    const val CLASS_NAME = "className"
    const val SCOPE = "scope"

    // Other parameters
    const val DIRECTION = "direction"
    const val MAX_RESULTS = "maxResults"
    const val FIX_ID = "fixId"
    const val PATH = "path"
    const val FQN = "fqn"
    const val QUALIFIED_NAME = "qualifiedName"

    // Symbol reference parameter
    const val SYMBOL = "symbol"

    // Symbol search parameters
    const val QUERY = "query"
    const val LIMIT = "limit"
    const val CONTEXT = "context"
    const val CASE_SENSITIVE = "caseSensitive"

    // Preview parameters
    const val FULL_ELEMENT_PREVIEW = "fullElementPreview"
    const val MAX_PREVIEW_LINES = "maxPreviewLines"

    // Filter parameters
    const val LANGUAGE = "language"
    const val FUZZY_SEARCH = "fuzzySearch"

    // Lifecycle parameters (install plugin / restart IDE)
    const val DELAY_SECONDS = "delaySeconds"

    // Explain symbol parameters
    const val INCLUDE_DIAGNOSTICS = "includeDiagnostics"

    // Diagnostics parameters
    const val INCLUDE_BUILD_ERRORS = "includeBuildErrors"
    const val INCLUDE_TEST_RESULTS = "includeTestResults"
    const val SEVERITY = "severity"
    const val TEST_RESULT_FILTER = "testResultFilter"
    const val MAX_BUILD_ERRORS = "maxBuildErrors"
    const val MAX_TEST_RESULTS = "maxTestResults"

    // Data flow parameters
    const val INCLUDE_TESTS = "includeTests"
    const val SHOW_DEREFERENCES = "showDereferences"
    const val FILTER = "filter"
    const val MAX_DEPTH = "maxDepth"
    const val MAX_NODES = "maxNodes"
}
