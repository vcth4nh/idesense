package com.github.vcth4nh.idesense.constants

object SchemaConstants {
    // Schema structure keys
    const val TYPE = "type"
    const val DESCRIPTION = "description"
    const val PROPERTIES = "properties"
    const val REQUIRED = "required"
    const val ITEMS = "items"
    const val ENUM = "enum"

    // Schema types
    const val TYPE_OBJECT = "object"
    const val TYPE_STRING = "string"
    const val TYPE_INTEGER = "integer"
    const val TYPE_BOOLEAN = "boolean"
    const val TYPE_ARRAY = "array"

    // Common parameter descriptions
    const val DESC_PROJECT_PATH = "Absolute path to the project root. Required only when multiple projects are open."
    const val DESC_FILE = "Path to the file relative to project root"
    const val DESC_SCOPE = "Search scope. Default: project_files. project_production_files covers the non-test source roots and project_test_files the test source roots; in a project without such roots the tool returns a scope_matches_no_files error, not an empty result."
    const val DESC_LINE = "1-based line number"
    const val DESC_COLUMN = "1-based column number — point it at the symbol's name, not whitespace or punctuation. For a dotted expression like json.dumps(), put it on the member token (dumps) to resolve the member rather than the receiver."
    const val DESC_START_LINE = "1-based start line number"
    const val DESC_END_LINE = "1-based end line number"
    const val DESC_START_COLUMN = "1-based start column number"
    const val DESC_END_COLUMN = "1-based end column number"
    const val DESC_NEW_NAME = "The new name for the symbol"
    const val DESC_METHOD_NAME = "Name for the extracted method"
    const val DESC_VARIABLE_NAME = "Name for the extracted variable"
    const val DESC_TARGET_PACKAGE = "Target package for the move operation"
    const val DESC_DIRECTION = "Direction for hierarchy traversal"
    const val DESC_MAX_RESULTS = "Maximum number of results to return"
    const val DESC_JAVA_OVERLOAD = "For Java overloads in project files, omit the parameter list to get candidates. " +
        "Use the chosen candidate's file/line/column or copy its qualifiedName exactly, including type arguments " +
        "and the comma and space between parameters (e.g. demo.Quirks#parse(java.lang.String, int)). " +
        "For a library overload, pass its exact qualifiedName or declaration position."
    const val DESC_SYMBOL = "Symbol name or qualified name (e.g. UserService or demo.UserService). " +
        "A member name has the form of the qualifiedName that the tools return for it " +
        "(e.g. demo.UserService#authenticate for a Java method). " +
        DESC_JAVA_OVERLOAD
    const val DESC_LANGUAGE = "Language of the symbol. Required when using 'symbol' parameter."
}
