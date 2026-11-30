package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        UserProfileEntity::class,
        ConversationEntity::class,
        MessageEntity::class,
        WebSocketLogEntity::class,
    ],
    version = 2,
    // Schemas are written to app/schemas/ and committed, so every future version bump has a
    // reviewable diff and MigrationTest can check the migration against it (F-12).
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun userDao(): UserDao
    abstract fun conversationDao(): ConversationDao
    abstract fun messageDao(): MessageDao
    abstract fun webSocketLogDao(): WebSocketLogDao

    companion object {
        /**
         * v2 scopes the wire log to one account. Version 1 logs were shared by every local
         * account and held full message text, so they are purged rather than reassigned.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DELETE FROM ws_logs")
                db.execSQL("ALTER TABLE ws_logs ADD COLUMN ownerUserId TEXT NOT NULL DEFAULT ''")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_ws_logs_ownerUserId_timestampMs " +
                        "ON ws_logs (ownerUserId, timestampMs)"
                )
            }
        }

        /** Every migration, oldest first; tests open the database with exactly this list. */
        val ALL_MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2)

        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "pulsechat_sqlite.db"
                )
                    .addMigrations(*ALL_MIGRATIONS)
                    // Only a downgrade (installing an older build) may wipe data. A missing
                    // upgrade migration must fail loudly instead of silently erasing chats.
                    .fallbackToDestructiveMigrationOnDowngrade(dropAllTables = true)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
