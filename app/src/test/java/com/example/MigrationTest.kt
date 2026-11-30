package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.WebSocketLogEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * F-12: upgrades a real version 1 database file (tables exactly as shipped in v1) with the
 * app's migrations, and checks Room's own schema validation and the committed schema export.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MigrationTest {

    private lateinit var context: Context
    private val dbName = "migration-test.db"

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(dbName)
    }

    @After
    fun tearDown() {
        context.deleteDatabase(dbName)
    }

    @Test
    fun `v1 database upgrades to v2 keeping users, chats and messages`() = runBlocking {
        createVersion1Database()

        val db = openWithMigrations()
        try {
            // Opening runs MIGRATION_1_2, then Room checks every table against the v2 entities
            // and throws if the migrated schema differs in any column, type or index.
            db.openHelper.writableDatabase

            val user = db.userDao().getUserByUsername("alice")
            assertEquals("usr_alice", user?.id)
            assertEquals("Bob", db.conversationDao().getConversationById("usr_alice__peer_bob")?.peerDisplayName)
            assertEquals(listOf("hi bob"), db.messageDao().observeMessages("usr_alice__peer_bob").first().map { it.body })

            // v1 wire logs were shared by every account and held message text: they are purged.
            assertEquals(emptyList<WebSocketLogEntity>(), db.webSocketLogDao().observeRecentLogs("").first())
            db.webSocketLogDao().insertLog(
                WebSocketLogEntity(ownerUserId = "usr_alice", direction = "SYSTEM", frameType = "CONNECT", payloadJson = "{}", statusNote = "")
            )
            assertEquals(1, db.webSocketLogDao().observeRecentLogs("usr_alice").first().size)
        } finally {
            db.close()
        }
    }

    @Test
    fun `a missing migration fails instead of wiping the database`() {
        createVersion1Database()

        val db = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        try {
            db.openHelper.writableDatabase
            fail("Opening a v1 database without a migration must throw")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message.orEmpty().contains("migration", ignoreCase = true))
        } finally {
            db.close()
        }
    }

    @Test
    fun `committed schema export matches the database the app builds`() {
        val schema = File("schemas/com.example.data.local.AppDatabase/2.json")
        assertTrue("Run a build to export ${schema.path} and commit it", schema.isFile)
        val exportedHash = JSONObject(schema.readText()).getJSONObject("database").getString("identityHash")

        val db = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        try {
            val actualHash = db.openHelper.readableDatabase
                .query("SELECT identity_hash FROM room_master_table WHERE id = 42")
                .use { cursor -> cursor.moveToFirst(); cursor.getString(0) }
            assertEquals(exportedHash, actualHash)
        } finally {
            db.close()
        }
    }

    private fun openWithMigrations(): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(*AppDatabase.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()

    /** The database exactly as version 1 of the app created it, with one row in each table. */
    private fun createVersion1Database() {
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    VERSION_1_SCHEMA.forEach(db::execSQL)
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        val helper = FrameworkSQLiteOpenHelperFactory().create(config)
        helper.writableDatabase.apply {
            execSQL(
                "INSERT INTO users VALUES ('usr_alice','alice','Alice','@alice','hash','salt','bio','Available',0,1,1)"
            )
            execSQL(
                "INSERT INTO conversations VALUES ('usr_alice__peer_bob','usr_alice','peer_bob','bob','Bob','','',0,'hi bob',2,0,0)"
            )
            execSQL(
                "INSERT INTO messages VALUES ('msg_1','usr_alice__peer_bob','usr_alice','peer_bob','hi bob',NULL,'{}','SENT_WS',2,1)"
            )
            execSQL(
                "INSERT INTO ws_logs (direction, frameType, payloadJson, statusNote, timestampMs) " +
                    "VALUES ('OUTBOUND','CHAT_MESSAGE','{\"body\":\"hi bob\"}','',2)"
            )
        }
        helper.close()
    }

    private companion object {
        /** CREATE statements Room generated for the v1 entities (ws_logs had no owner or index). */
        val VERSION_1_SCHEMA = listOf(
            "CREATE TABLE IF NOT EXISTS `users` (`id` TEXT NOT NULL, `username` TEXT NOT NULL, " +
                "`displayName` TEXT NOT NULL, `phoneNumber` TEXT NOT NULL, `passwordHash` TEXT NOT NULL, " +
                "`passwordSalt` TEXT NOT NULL, `bio` TEXT NOT NULL, `statusText` TEXT NOT NULL, " +
                "`avatarColorIndex` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, " +
                "`updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_users_username` ON `users` (`username`)",
            "CREATE TABLE IF NOT EXISTS `conversations` (`id` TEXT NOT NULL, `ownerUserId` TEXT NOT NULL, " +
                "`peerUserId` TEXT NOT NULL, `peerUsername` TEXT NOT NULL, `peerDisplayName` TEXT NOT NULL, " +
                "`peerPhone` TEXT NOT NULL, `peerBio` TEXT NOT NULL, `peerAvatarColorIndex` INTEGER NOT NULL, " +
                "`lastMessagePreview` TEXT NOT NULL, `lastMessageTimestamp` INTEGER NOT NULL, " +
                "`unreadCount` INTEGER NOT NULL, `isPinned` INTEGER NOT NULL, PRIMARY KEY(`id`))",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_conversations_ownerUserId_peerUserId` " +
                "ON `conversations` (`ownerUserId`, `peerUserId`)",
            "CREATE TABLE IF NOT EXISTS `messages` (`id` TEXT NOT NULL, `conversationId` TEXT NOT NULL, " +
                "`senderId` TEXT NOT NULL, `recipientId` TEXT NOT NULL, `body` TEXT NOT NULL, " +
                "`replyToBody` TEXT, `payloadJson` TEXT NOT NULL, `deliveryStatus` TEXT NOT NULL, " +
                "`timestampMs` INTEGER NOT NULL, `isOutgoing` INTEGER NOT NULL, PRIMARY KEY(`id`))",
            "CREATE INDEX IF NOT EXISTS `index_messages_conversationId_timestampMs` " +
                "ON `messages` (`conversationId`, `timestampMs`)",
            "CREATE TABLE IF NOT EXISTS `ws_logs` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`direction` TEXT NOT NULL, `frameType` TEXT NOT NULL, `payloadJson` TEXT NOT NULL, " +
                "`statusNote` TEXT NOT NULL, `timestampMs` INTEGER NOT NULL)",
        )
    }
}
