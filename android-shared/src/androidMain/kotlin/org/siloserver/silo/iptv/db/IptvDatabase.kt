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
        IptvVodCategoryEntity::class,
        IptvVodMovieEntity::class,
        IptvVodSeriesEntity::class,
        IptvVodProgressEntity::class,
    ],
    version = 3,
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
    abstract fun vodCategoryDao(): IptvVodCategoryDao
    abstract fun vodMovieDao(): IptvVodMovieDao
    abstract fun vodSeriesDao(): IptvVodSeriesDao
    abstract fun vodProgressDao(): IptvVodProgressDao

    companion object {
        const val NAME = "silo_iptv.db"

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE iptv_accounts ADD COLUMN siloAccountKey TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE iptv_accounts ADD COLUMN lastVodSyncMs INTEGER")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `iptv_vod_categories` (
                        `accountId` TEXT NOT NULL,
                        `kind` TEXT NOT NULL,
                        `categoryId` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `sortOrder` INTEGER NOT NULL,
                        `isAdult` INTEGER NOT NULL,
                        PRIMARY KEY(`accountId`, `kind`, `categoryId`)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_iptv_vod_categories_accountId_kind_sortOrder` ON `iptv_vod_categories` (`accountId`, `kind`, `sortOrder`)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `iptv_vod_movies` (
                        `accountId` TEXT NOT NULL,
                        `itemKey` TEXT NOT NULL,
                        `streamId` INTEGER NOT NULL,
                        `name` TEXT NOT NULL,
                        `categoryId` TEXT NOT NULL,
                        `containerExtension` TEXT NOT NULL,
                        `streamUrl` TEXT,
                        `posterUrl` TEXT,
                        `rating` TEXT,
                        `addedEpochMs` INTEGER,
                        `isAdult` INTEGER NOT NULL,
                        `userAgent` TEXT,
                        `referrer` TEXT,
                        `sortOrder` INTEGER NOT NULL,
                        PRIMARY KEY(`accountId`, `itemKey`)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_iptv_vod_movies_accountId_categoryId_sortOrder` ON `iptv_vod_movies` (`accountId`, `categoryId`, `sortOrder`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_iptv_vod_movies_accountId_addedEpochMs` ON `iptv_vod_movies` (`accountId`, `addedEpochMs`)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `iptv_vod_series` (
                        `accountId` TEXT NOT NULL,
                        `itemKey` TEXT NOT NULL,
                        `seriesId` INTEGER NOT NULL,
                        `name` TEXT NOT NULL,
                        `categoryId` TEXT NOT NULL,
                        `posterUrl` TEXT,
                        `backdropUrl` TEXT,
                        `plot` TEXT,
                        `genre` TEXT,
                        `releaseDate` TEXT,
                        `rating` TEXT,
                        `lastModifiedMs` INTEGER,
                        `isAdult` INTEGER NOT NULL,
                        `sortOrder` INTEGER NOT NULL,
                        PRIMARY KEY(`accountId`, `itemKey`)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_iptv_vod_series_accountId_categoryId_sortOrder` ON `iptv_vod_series` (`accountId`, `categoryId`, `sortOrder`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_iptv_vod_series_accountId_lastModifiedMs` ON `iptv_vod_series` (`accountId`, `lastModifiedMs`)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `iptv_vod_progress` (
                        `accountId` TEXT NOT NULL,
                        `contentKey` TEXT NOT NULL,
                        `positionMs` INTEGER NOT NULL,
                        `durationMs` INTEGER NOT NULL,
                        `updatedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`accountId`, `contentKey`)
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_iptv_vod_progress_updatedAtMs` ON `iptv_vod_progress` (`updatedAtMs`)")
            }
        }

        fun create(context: Context): IptvDatabase =
            Room.databaseBuilder(context.applicationContext, IptvDatabase::class.java, NAME)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .fallbackToDestructiveMigration(dropAllTables = true)
                .build()

        fun createInMemory(context: Context): IptvDatabase =
            Room.inMemoryDatabaseBuilder(context.applicationContext, IptvDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }
}
