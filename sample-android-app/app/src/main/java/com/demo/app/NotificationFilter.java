package com.demo.app;

import androidx.room.Entity;
import androidx.room.PrimaryKey;

// Room Entity - Protected by RealR8 DependencyAnalyzer from Tree Shaking
@Entity(tableName = "notification_filters")
public class NotificationFilter {

    @PrimaryKey(autoGenerate = true)
    public int id;

    public String filterKeyword;

    public NotificationFilter(String filterKeyword) {
        this.filterKeyword = filterKeyword;
    }

    public String getFilterKeyword() {
        return filterKeyword;
    }
}
