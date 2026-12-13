package com.demo.ktapp

import androidx.compose.runtime.Composable
import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update

// Room @Entity + Kotlin data class: strictly protected from Tree Shaking
@Entity(tableName = "notification_rules")
data class NotificationRule(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val keyword: String,
    val enabled: Boolean = true
)

// Room @Dao interface: strictly protected from Tree Shaking
@Dao
interface NotificationRuleDao {
    @Query("SELECT * FROM notification_rules")
    fun getAllRules(): List<NotificationRule>

    @Insert
    fun insertRule(rule: NotificationRule)

    @Update
    fun updateRule(rule: NotificationRule)

    @Delete
    fun deleteRule(rule: NotificationRule)
}

// Jetpack Compose @Composable function: conservatively protected as safe root
@Composable
fun FilterStatusChip(activeCount: Int): String {
    return "Active rules: $activeCount"
}
