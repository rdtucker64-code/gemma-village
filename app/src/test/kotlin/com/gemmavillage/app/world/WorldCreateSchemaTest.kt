package com.gemmavillage.app.world

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WorldCreateSchemaTest {
    @Test
    fun oldV3FixtureGetsAdditiveCreateColumnsForBothKindsWithoutException() {
        val oldV3Columns = setOf(
            "id", "kind", "state_json", "created_at", "last_slot", "next_slot_due_ms", "model_id",
            "model_path", "temperature", "top_p", "top_k", "context_tokens", "thinking_budget",
            "action_max_output_tokens", "journal_max_output_tokens", "update_voice",
        )
        var columns = oldV3Columns
        val executed = ArrayList<String>()
        val db = object : CreateColumnDb {
            override fun tableColumns(table: String): Set<String> {
                assertEquals("world_meta", table)
                return columns
            }

            override fun execSql(sql: String) {
                executed += sql
                val column = sql.substringAfter("ADD COLUMN ").substringBefore(' ')
                columns = columns + column
            }
        }

        WorldCreateSchema.apply(db)
        assertEquals(
            listOf("ALTER TABLE world_meta ADD COLUMN reply_delay_ms INTEGER NOT NULL DEFAULT 5000"),
            executed,
        )
        assertTrue("reply_delay_ms" in columns)
        assertTrue("update_voice" in columns)

        // A fixture that lacks both create columns gets both, then a second call is a no-op.
        columns = oldV3Columns - "update_voice"
        executed.clear()
        WorldCreateSchema.apply(db)
        assertEquals(2, executed.size)
        assertTrue(executed.any { it.contains("reply_delay_ms") })
        assertTrue(executed.any { it.contains("update_voice") })
        executed.clear()
        WorldCreateSchema.apply(db)
        assertTrue("Second apply makes no changes", executed.isEmpty())
    }
}
