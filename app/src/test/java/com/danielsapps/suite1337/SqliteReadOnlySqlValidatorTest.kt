package com.danielsapps.suite1337

import com.danielsapps.suite1337.core.explorer.viewers.SqlValidationResult
import com.danielsapps.suite1337.core.explorer.viewers.SqliteObjectType
import com.danielsapps.suite1337.core.explorer.viewers.SqliteReadOnlySqlValidator
import com.danielsapps.suite1337.core.explorer.viewers.SqliteSchemaObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SqliteReadOnlySqlValidatorTest {

    @Test
    fun acceptsSingleReadOnlySelectWithAndExplainQueries() {
        assertTrue(SqliteReadOnlySqlValidator.validate("SELECT id, name FROM users LIMIT 10;") is SqlValidationResult.Valid)
        assertTrue(
            SqliteReadOnlySqlValidator.validate(
                "WITH top_u AS (SELECT id FROM users) SELECT * FROM top_u"
            ) is SqlValidationResult.Valid
        )
        assertTrue(
            SqliteReadOnlySqlValidator.validate("EXPLAIN QUERY PLAN SELECT * FROM users") is SqlValidationResult.Valid
        )
        // Forbidden keywords inside string literals MUST be allowed
        assertTrue(
            SqliteReadOnlySqlValidator.validate("SELECT * FROM logs WHERE action = 'DROP TABLE'") is SqlValidationResult.Valid
        )
    }

    @Test
    fun rejectsMutatingKeywordsAndMultiStatements() {
        val blocked = listOf(
            "DROP TABLE users",
            "UPDATE users SET admin = 1",
            "DELETE FROM users",
            "INSERT INTO users VALUES (1)",
            "ALTER TABLE users ADD COLUMN x TEXT",
            "ATTACH DATABASE '/tmp/x.db' AS x",
            "PRAGMA writable_schema = ON",
            "CREATE TABLE evil(a INT)",
            "VACUUM",
            "SELECT * FROM users; DROP TABLE users",
            "/* sneaky */ DELETE FROM users",
            "SELECT * FROM users -- ok\n; SELECT 1"
        )
        for (sql in blocked) {
            val res = SqliteReadOnlySqlValidator.validate(sql)
            assertTrue("Expected rejection for: $sql, got $res", res is SqlValidationResult.Rejected)
        }
    }

    @Test
    fun buildsSchemaOnlyDdlAndStripsMarkdownFences() {
        val objects = listOf(
            SqliteSchemaObject("users", SqliteObjectType.TABLE, "CREATE TABLE users(id INT, name TEXT)", 50L, emptyList()),
            SqliteSchemaObject("idx_u", SqliteObjectType.INDEX, "CREATE INDEX idx_u ON users(name)", null, emptyList())
        )
        val ddl = SqliteReadOnlySqlValidator.buildSchemaOnlyDdlPrompt(objects)
        assertTrue(ddl.contains("CREATE TABLE users"))
        assertFalse(ddl.contains("CREATE INDEX"))

        val extracted = SqliteReadOnlySqlValidator.extractSqlFromLlmResponse("```sql\nSELECT id FROM users;\n```")
        assertEquals("SELECT id FROM users;", extracted)
    }
}
