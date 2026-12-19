package com.example.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters

class ProxyTypeConverters {
    @TypeConverter
    fun fromTokenStatus(status: TokenStatus): String = status.name

    @TypeConverter
    fun toTokenStatus(value: String): TokenStatus =
        runCatching { TokenStatus.valueOf(value) }.getOrDefault(TokenStatus.ACTIVE)

    @TypeConverter
    fun fromLogLevel(level: LogLevel): String = level.name

    @TypeConverter
    fun toLogLevel(value: String): LogLevel =
        runCatching { LogLevel.valueOf(value) }.getOrDefault(LogLevel.INFO)
}

@Database(
    entities = [TokenEntity::class, ProxyLogEntity::class],
    version = 1,
    exportSchema = false
)
@TypeConverters(ProxyTypeConverters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun proxyDao(): ProxyDao

    companion object {
        @Volatile
        private var instance: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "workbuddy_proxy.db"
                ).fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
