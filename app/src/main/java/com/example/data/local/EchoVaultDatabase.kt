package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        ConversationEntity::class,
        MessageEntity::class,
        LocalModelEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class EchoVaultDatabase : RoomDatabase() {
    abstract fun echoVaultDao(): EchoVaultDao

    companion object {
        @Volatile
        private var INSTANCE: EchoVaultDatabase? = null

        fun getInstance(context: Context): EchoVaultDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    EchoVaultDatabase::class.java,
                    "echovault_offline.db"
                ).build()
                INSTANCE = instance
                instance
            }
        }
    }
}
