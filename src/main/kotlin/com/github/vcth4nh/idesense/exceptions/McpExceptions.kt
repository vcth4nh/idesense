package com.github.vcth4nh.idesense.exceptions

import com.github.vcth4nh.idesense.server.models.JsonRpcErrorCodes

sealed class McpException(
    message: String,
    val errorCode: Int,
    val errorType: String
) : Exception(message)

class ParseErrorException(message: String) :
    McpException(message, JsonRpcErrorCodes.PARSE_ERROR, "parse_error")

class InvalidRequestException(message: String) :
    McpException(message, JsonRpcErrorCodes.INVALID_REQUEST, "invalid_request")

class MethodNotFoundException(method: String) :
    McpException("Method not found: $method", JsonRpcErrorCodes.METHOD_NOT_FOUND, "method_not_found")

class InvalidParamsException(message: String) :
    McpException(message, JsonRpcErrorCodes.INVALID_PARAMS, "invalid_params")

class InternalErrorException(message: String) :
    McpException(message, JsonRpcErrorCodes.INTERNAL_ERROR, "internal_error")

/** A tool could not answer a valid analysis request (the same wire error as createErrorResult). */
class ToolAnalysisException(message: String) :
    McpException(message, JsonRpcErrorCodes.INTERNAL_ERROR, "tool_error")

class IndexNotReadyException(message: String) :
    McpException(message, JsonRpcErrorCodes.INDEX_NOT_READY, "index_not_ready")

class SymbolNotFoundException(message: String) :
    McpException(message, JsonRpcErrorCodes.SYMBOL_NOT_FOUND, "symbol_not_found")

class RefactoringConflictException(message: String) :
    McpException(message, JsonRpcErrorCodes.REFACTORING_CONFLICT, "refactoring_conflict")

/** The target of a search is gone; a later page of a cursor gives the text "Search context invalidated". */
class SearchTargetInvalidatedException :
    RuntimeException("Target element no longer valid")

/** A search that the IDE cancelled before its end; a later page of a cursor gives its text. */
class SearchCancelledException(message: String) :
    McpException(message, JsonRpcErrorCodes.INTERNAL_ERROR, "tool_error")
