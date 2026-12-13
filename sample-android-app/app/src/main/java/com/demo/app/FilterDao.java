package com.demo.app;

import androidx.room.Dao;
import androidx.room.Delete;
import androidx.room.Insert;
import androidx.room.Query;
import androidx.room.Update;
import java.util.List;

// Room DAO interface - Methods annotated with @Query, @Insert, @Update, @Delete
// are protected by RealR8 DependencyAnalyzer from dead code elimination
@Dao
public interface FilterDao {

    @Query("SELECT * FROM notification_filters")
    List<NotificationFilter> getAllFilters();

    @Insert
    void insertFilter(NotificationFilter filter);

    @Update
    void updateFilter(NotificationFilter filter);

    @Delete
    void deleteFilter(NotificationFilter filter);
}
