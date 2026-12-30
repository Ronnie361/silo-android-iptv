package org.siloserver.silo.iptv.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Isolated Room database for Live TV / IPTV.
 *
 * Kept completely separate from [org.siloserver.silo.common.data.db.SiloDatabase]
 * so upstream Silo database schema versions and exported migration fixtures
 * never collide on merge.
 */
@Database(
    entities = [
        IptvAccountEntity::class,
        IptvCategoryEntity::class,
        IptvChannelEntity::class,
        IptvProgramEntity::class,
        IptvChannelPrefsEntity::class,
        IptvCustomGroupEntity::class,
        IptvReminderEntity::class,
        IptvRequestLogEntity::class,
    ],
    version = 2,
    exportSchema = false,
)
abstract class IptvDatabase : RoomDatabase() {
    abstract fun accountDao(): IptvAccountDao
    abstract fun categoryDao(): IptvCategoryDao
    abstract fun channelDao(): IptvChannelDao
    abstract fun programDao(): IptvProgramDao
    abstract fun channelPrefsDao(): IptvChannelPrefsDao
    abstract fun customGroupDao(): IptvCustomGroupDao
    abstract fun reminderDao(): IptvReminderDao
    abstract fun requestLogDao(): IptvRequestLogDao

    companion object {
        const val NAME = "silo_iptv.db"

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE iptv_accounts ADD COLUMN siloAccountKey TEXT NOT NULL DEFAULT ''")
            }
        }

        fun create(context: Context): IptvDatabase =
            Room.databaseBuilder(context.applicationContext, IptvDatabase::class.java, NAME)
                .addMigrations(MIGRATION_1_2)
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build()

        fun createInMemory(context: Context): IptvDatabase =
            Room.inMemoryDatabaseBuilder(context.applicationContext, IptvDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }
}
