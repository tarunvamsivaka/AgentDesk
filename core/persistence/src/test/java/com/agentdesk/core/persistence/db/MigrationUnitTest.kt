package com.agentdesk.core.persistence.db

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class MigrationUnitTest {

    @Test
    fun testAllMigrationsDefinedInSequence() {
        val migrations = Migrations.ALL_MIGRATIONS
        assertEquals(17, migrations.size)

        assertEquals(1, migrations[0].startVersion)
        assertEquals(2, migrations[0].endVersion)

        assertEquals(2, migrations[1].startVersion)
        assertEquals(3, migrations[1].endVersion)

        assertEquals(3, migrations[2].startVersion)
        assertEquals(4, migrations[2].endVersion)

        assertEquals(4, migrations[3].startVersion)
        assertEquals(5, migrations[3].endVersion)

        assertEquals(5, migrations[4].startVersion)
        assertEquals(6, migrations[4].endVersion)

        assertEquals(6, migrations[5].startVersion)
        assertEquals(7, migrations[5].endVersion)

        assertEquals(7, migrations[6].startVersion)
        assertEquals(14, migrations[6].endVersion)

        assertEquals(8, migrations[7].startVersion)
        assertEquals(14, migrations[7].endVersion)

        assertEquals(9, migrations[8].startVersion)
        assertEquals(14, migrations[8].endVersion)

        assertEquals(10, migrations[9].startVersion)
        assertEquals(14, migrations[9].endVersion)

        assertEquals(11, migrations[10].startVersion)
        assertEquals(14, migrations[10].endVersion)

        assertEquals(12, migrations[11].startVersion)
        assertEquals(14, migrations[11].endVersion)

        assertEquals(13, migrations[12].startVersion)
        assertEquals(14, migrations[12].endVersion)

        assertEquals(7, migrations[13].startVersion)
        assertEquals(8, migrations[13].endVersion)

        assertEquals(8, migrations[14].startVersion)
        assertEquals(9, migrations[14].endVersion)

        assertEquals(9, migrations[15].startVersion)
        assertEquals(10, migrations[15].endVersion)

        assertEquals(7, migrations[16].startVersion)
        assertEquals(10, migrations[16].endVersion)
    }

    @Test
    fun testMigrationObjectsNotNull() {
        assertNotNull(Migrations.MIGRATION_1_2)
        assertNotNull(Migrations.MIGRATION_2_3)
        assertNotNull(Migrations.MIGRATION_3_4)
        assertNotNull(Migrations.MIGRATION_4_5)
        assertNotNull(Migrations.MIGRATION_5_6)
        assertNotNull(Migrations.MIGRATION_6_7)
        assertNotNull(Migrations.MIGRATION_7_14)
        assertNotNull(Migrations.MIGRATION_8_14)
        assertNotNull(Migrations.MIGRATION_9_14)
        assertNotNull(Migrations.MIGRATION_10_14)
        assertNotNull(Migrations.MIGRATION_11_14)
        assertNotNull(Migrations.MIGRATION_12_14)
        assertNotNull(Migrations.MIGRATION_13_14)
        assertNotNull(Migrations.MIGRATION_7_8)
        assertNotNull(Migrations.MIGRATION_8_9)
        assertNotNull(Migrations.MIGRATION_9_10)
        assertNotNull(Migrations.MIGRATION_7_10)
    }
}
