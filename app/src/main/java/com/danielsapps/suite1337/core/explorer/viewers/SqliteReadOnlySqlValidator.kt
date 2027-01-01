package com.danielsapps.suite1337.core.explorer.viewers

import java.util.Locale

sealed interface SqlValidationResult {
    data class Valid(val sql: String) : SqlValidationResult
    data class Rejected(val reason: String) : SqlValidationResult
}

/**
 * Pure-JVM lexical AST validator guaranteeing that AI-drafted SQLite queries are strictly
 * single-statement, read-only `SELECT` / `WITH ... SELECT` / `EXPLAIN [QUERY PLAN] SELECT`.
 */
object SqliteReadOnlySqlValidator {

    private val FORBIDDEN_KEYWORDS = setOf(
        "DROP", "UPDATE", "DELETE", "INSERT", "REPLACE", "ALTER",
        "ATTACH", "DETACH", "PRAGMA", "CREATE", "VACUUM", "REINDEX",
        "TRIGGER", "BEGIN", "COMMIT", "ROLLBACK", "SAVEPOINT", "RELEASE",
        "ANALYZE", "LOAD_EXTENSION"
    )

    private sealed class Token {
        data class Word(val upper: String) : Token()
        data object Semicolon : Token()
        data object Other : Token()
    }

    fun validate(rawSql: String): SqlValidationResult {
        val trimmed = rawSql.trim()
        if (trimmed.isEmpty()) {
            return SqlValidationResult.Rejected("Query is empty.")
        }
        val tokens = tokenize(trimmed)
            ?: return SqlValidationResult.Rejected("Unterminated SQL string or comment.")
        if (tokens.isEmpty()) {
            return SqlValidationResult.Rejected("Query contains only whitespace or comments.")
        }

        // Disallow multi-statements: `;` may appear ONLY at the very end.
        for (i in tokens.indices) {
            if (tokens[i] is Token.Semicolon && i != tokens.lastIndex) {
                return SqlValidationResult.Rejected("Multiple SQL statements are blocked.")
            }
        }
        val activeTokens = tokens.filterNot { it is Token.Semicolon }
        if (activeTokens.isEmpty()) {
            return SqlValidationResult.Rejected("Query is empty.")
        }

        val firstWord = (activeTokens.first() as? Token.Word)?.upper
            ?: return SqlValidationResult.Rejected("Query must start with SELECT or WITH.")

        val startsValid = when (firstWord) {
            "SELECT", "WITH" -> true
            "EXPLAIN" -> {
                val words = activeTokens.take(5).filterIsInstance<Token.Word>().map { it.upper }
                when {
                    words.getOrNull(1) in setOf("SELECT", "WITH") -> true
                    words.getOrNull(1) == "QUERY" && words.getOrNull(2) == "PLAN" &&
                        words.getOrNull(3) in setOf("SELECT", "WITH") -> true
                    else -> false
                }
            }
            else -> false
        }
        if (!startsValid) {
            return SqlValidationResult.Rejected("Only read-only SELECT / WITH queries are permitted.")
        }

        for (tok in activeTokens) {
            if (tok is Token.Word && tok.upper in FORBIDDEN_KEYWORDS) {
                return SqlValidationResult.Rejected("Disallowed keyword detected: ${tok.upper}")
            }
        }
        return SqlValidationResult.Valid(trimmed.trimEnd(';').trim())
    }

    /**
     * Filters SQLite metadata objects strictly to `CREATE TABLE` / `CREATE VIEW` DDL (zero row data).
     */
    fun buildSchemaOnlyDdlPrompt(schemaObjects: List<SqliteSchemaObject>): String =
        schemaObjects
            .filter { it.type == SqliteObjectType.TABLE || it.type == SqliteObjectType.VIEW }
            .mapNotNull { it.sql?.trim()?.takeIf { s -> s.isNotEmpty() } }
            .joinToString(";\n")
            .take(16_000)

    fun extractSqlFromLlmResponse(rawResponse: String): String {
        val fenced = Regex("""```(?:sql)?\s*(.*?)```""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(rawResponse)
        return (fenced?.groupValues?.get(1) ?: rawResponse).trim()
    }

    private fun tokenize(sql: String): List<Token>? {
        val out = mutableListOf<Token>()
        var i = 0
        val n = sql.length
        while (i < n) {
            val c = sql[i]
            when {
                c.isWhitespace() -> i++
                c == '-' && i + 1 < n && sql[i + 1] == '-' -> {
                    i += 2
                    while (i < n && sql[i] != '\n') i++
                }
                c == '/' && i + 1 < n && sql[i + 1] == '*' -> {
                    val end = sql.indexOf("*/", i + 2)
                    if (end < 0) return null
                    i = end + 2
                }
                c == '\'' || c == '"' || c == '`' -> {
                    val quote = c
                    i++
                    var closed = false
                    while (i < n) {
                        if (sql[i] == quote) {
                            if (i + 1 < n && sql[i + 1] == quote) {
                                i += 2
                            } else {
                                i++
                                closed = true
                                break
                            }
                        } else {
                            i++
                        }
                    }
                    if (!closed) return null
                    out += Token.Other
                }
                c == '[' -> {
                    val end = sql.indexOf(']', i + 1)
                    if (end < 0) return null
                    i = end + 1
                    out += Token.Other
                }
                c == ';' -> {
                    out += Token.Semicolon
                    i++
                }
                c.isLetter() || c == '_' -> {
                    val start = i
                    i++
                    while (i < n && (sql[i].isLetterOrDigit() || sql[i] == '_')) i++
                    out += Token.Word(sql.substring(start, i).uppercase(Locale.US))
                }
                else -> {
                    out += Token.Other
                    i++
                }
            }
        }
        return out
    }
}
