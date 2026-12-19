package com.github.vcth4nh.idesense.constants

fun String.toArgumentFailure(): Result<Nothing> = Result.failure(IllegalArgumentException(this))

object ErrorMessages {
    // Parameter validation errors
    fun missingRequiredParam(param: String) = "Missing required parameter: $param"

    // File errors
    fun fileNotFound(path: String) = "File not found: $path"
    /** A file of the project that is on the disk and that the IDE does not know yet (#314). */
    fun fileNotKnownYet(path: String) =
        "File not found: $path. The file is on the disk, but the IDE does not know it yet: " +
            "call ${ToolNames.SYNC_FILES}, then call again."
    const val DOCUMENT_NOT_FOUND = "Could not get document for file"
    const val DEFINITION_FILE_NOT_FOUND = "Definition file not found"

    // Symbol/element errors
    fun noElementAtPosition(file: String, line: Int, column: Int) =
        "No element found at position $file:$line:$column"
    const val SYMBOL_NOT_RESOLVED = "Could not resolve symbol definition"
    const val NO_NAMED_ELEMENT = "No named element at position"
    const val COULD_NOT_RESOLVE_SYMBOL = "Could not resolve symbol"
    const val DEFINITION_DOCUMENT_NOT_FOUND = "Could not get document for definition"
    /** The error of [tool] for the code of a [language] that only a backend adapter of another tool analyses. */
    fun noLanguageSupport(tool: String, language: String) = "$tool has no $language support."

    // Symbol resolution errors
    fun symbolNotFound(symbol: String): String {
        val message = "Symbol not found in project files: '$symbol'."
        val method = symbol.substringBefore('(')
        if (method != symbol && method.indexOf('#') in 1 until method.lastIndex) {
            return "$message For a method in project files, try '$method' without the parameter list. If it returns candidates, " +
                "copy the chosen candidate's qualifiedName exactly. For a library overload, pass its exact qualifiedName " +
                "or its declaration file, line and column."
        }
        return "$message Try a qualified name, or ${ToolNames.FIND_SYMBOL} with fuzzySearch=true."
    }
    /** [nameThatSelectsNoCandidate]: a qualifiedName of the candidates that gives this list again (#448). */
    fun ambiguousSymbol(symbol: String, matchCount: String, nameThatSelectsNoCandidate: String?): String {
        val message = "Ambiguous symbol '$symbol': $matchCount. Pass the qualifiedName of one candidate, or its file/line/column position."
        if (nameThatSelectsNoCandidate == null) return message
        val position = "$message The qualifiedName '$nameThatSelectsNoCandidate' does not select one candidate: pass the position " +
            "of the chosen candidate"
        // Only a Java or Kotlin member prints with '#', and only such a name takes a parameter list.
        if ('#' !in nameThatSelectsNoCandidate) return "$position."
        return "$position, or for a Java or Kotlin method its name with the Java parameter types " +
            "(e.g. demo.Quirks#parse(java.lang.String, int); a method with no parameters ends with ())."
    }
    const val SYMBOL_AND_POSITION_EXCLUSIVE =
        "Cannot specify both language+symbol and file+line+column. Use one or the other."
    const val SYMBOL_OR_POSITION_REQUIRED =
        "Must specify either file+line+column or language+symbol to identify the target element."
    fun missingParamForSymbol(param: String) =
        "Missing required parameter: $param (required when using symbol)"
    fun missingParamForPosition(param: String, others: String) =
        "Missing required parameter: $param (required when using $others)"
    fun noSymbolReferenceHandler(language: String, supported: List<String>): String {
        val supportedList = supported.distinct().sorted()
        return if (supportedList.isEmpty()) {
            "Unsupported language for symbol references: $language. No symbol reference handlers are available in this IDE session. Use file+line+column instead."
        } else {
            "Unsupported language for symbol references: $language. Use file+line+column instead. Currently supported languages: ${supportedList.joinToString(", ")}"
        }
    }
    fun invalidSymbolFormat(symbol: String, examples: List<String>) =
        "Symbol '$symbol' does not match expected format. Examples: ${examples.joinToString(", ")}"
    fun typeNotFound(typeFqn: String, projectName: String) =
        "Type '$typeFqn' not found in project '$projectName'"
    fun memberNotFoundInType(memberName: String, typeFqn: String) =
        "No member '$memberName' found in type '$typeFqn'"
    fun noMethodsMatch(memberPart: String, typeFqn: String, signatures: List<String>) =
        "No methods match $memberPart in type $typeFqn.\nAvailable overloads:\n${signatures.joinToString(";\n")}"
    fun multipleMethodsMatch(memberPart: String, typeFqn: String, signatures: List<String>) =
        "Multiple methods match $memberPart in type $typeFqn.\nAvailable overloads:\n${signatures.joinToString(";\n")}"

    // Project resolution errors (used as error codes in JSON)
    const val ERROR_NO_PROJECT_OPEN = "no_project_open"
    const val ERROR_PROJECT_NOT_FOUND = "project_not_found"
    const val ERROR_MULTIPLE_PROJECTS = "multiple_projects_open"

    // Project resolution messages
    const val MSG_NO_PROJECT_OPEN = "No project is currently open in the IDE."
    fun msgProjectNotFound(path: String) = "No open project matches the specified path: $path"
    const val MSG_MULTIPLE_PROJECTS = "Multiple projects are open. Please specify 'project_path' parameter with one of the available project paths. For workspace projects, use the sub-project path."

    // Index errors
    const val INDEX_NOT_READY = "IDE is in dumb mode, indexes not available. Wait for the end of the indexing " +
        "(${ToolNames.INDEX_STATUS} shows isDumbMode: false), then call again."

    /** The text of `index_not_ready` when the C/C++ engine of CLion Nova still loads the symbols of the project. */
    fun cppSymbolsNotLoaded(waitSeconds: Long) =
        "The call waited $waitSeconds seconds for the C/C++ engine of the IDE, which still loads the symbols of " +
            "the project. A search before the end of this load can miss symbols or usages. ${ToolNames.INDEX_STATUS} " +
            "can show isDumbMode: false during this load. Try again later."

    // Tool/method errors
    fun toolNotFound(name: String) = "Tool not found: $name"
    fun toolDisabled(name: String) = "Tool disabled by user settings: $name. It can be enabled under Settings → Tools → IdeSense."
    fun resourceNotFound(uri: String) = "Resource not found: $uri"
    fun methodNotFound(method: String) = "Method not found: $method"

    // JSON-RPC errors
    const val PARSE_ERROR = "Failed to parse JSON-RPC request"
    const val MISSING_PARAMS = "Missing params"
    const val MISSING_TOOL_NAME = "Missing tool name"
    const val MISSING_RESOURCE_URI = "Missing resource URI"
    const val UNKNOWN_ERROR = "Unknown error"
}
